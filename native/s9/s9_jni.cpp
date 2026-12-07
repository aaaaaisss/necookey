// necookey <-> S9 (shuntelligence kkc engine) JNI bridge. 2026-12-07
// Kotlin: com.kazumaproject.markdownhelperkeyboard.s9.S9Native (object, @JvmStatic external funs)
#include "engine.h"
#include <jni.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <unistd.h>
#include <mutex>
#include <vector>
#include <cstring>
#include <cstdio>
#include <string>

namespace {
struct Map { void* p = nullptr; size_t n = 0; };
struct Handle {
    kkc_engine* e = nullptr;
    Map lex, model;
    std::mutex mu;
};

bool map_file(const char* path, Map& m) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size <= 0) { close(fd); return false; }
    void* p = mmap(nullptr, size_t(st.st_size), PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (p == MAP_FAILED) return false;
    m.p = p; m.n = size_t(st.st_size);
    return true;
}
void unmap(Map& m) { if (m.p) munmap(m.p, m.n); m.p = nullptr; m.n = 0; }

std::vector<uint16_t> jstr16(JNIEnv* env, jstring s) {
    std::vector<uint16_t> v;
    if (!s) return v;
    const jsize n = env->GetStringLength(s);
    v.resize(size_t(n));
    if (n > 0) env->GetStringRegion(s, 0, n, reinterpret_cast<jchar*>(v.data()));
    return v;
}
}  // namespace

// Shared C entry points (also used by the Linux self-test, without JNI).
extern "C" __attribute__((visibility("default"))) void* s9_open(const char* lex, const char* model, int threads) {
    auto* h = new Handle();
    if (!map_file(lex, h->lex) || !map_file(model, h->model)) { unmap(h->lex); unmap(h->model); delete h; return nullptr; }
    h->e = kkc_open(h->lex.p, h->lex.n, h->model.p, h->model.n);
    if (!h->e) { unmap(h->lex); unmap(h->model); delete h; return nullptr; }
    kkc_set_threads(h->e, threads > 0 ? threads : 2);
    kkc_set_typo(h->e, 0, 0.0f);   // 打ち間違いの直しは切る（necookey では入力をそのまま変換。kkc_open は既定でオン）
    kkc_set_suggest(h->e, 1);   // typo fixes / dates / addresses go to kkc_last_suggest, not into the candidates
    return h;
}

extern "C" __attribute__((visibility("default"))) void s9_close(void* hp) {
    auto* h = static_cast<Handle*>(hp);
    if (!h) return;
    { std::lock_guard<std::mutex> lk(h->mu); if (h->e) kkc_close(h->e); h->e = nullptr; }
    unmap(h->lex); unmap(h->model);
    delete h;
}

// Converts; writes 0-separated candidates into out, top-path word ends/lens into ends/lens (count in *nseg).
extern "C" __attribute__((visibility("default"))) int s9_convert(void* hp, const uint16_t* ctx, int nctx, const uint16_t* kana, int nk,
                                                                 int maxout, uint16_t* out, int cap, int32_t* ends, int32_t* lens,
                                                                 int segcap, int* nseg) {
    auto* h = static_cast<Handle*>(hp);
    *nseg = 0;
    if (!h || !h->e || nk <= 0) return 0;
    std::lock_guard<std::mutex> lk(h->mu);
    const int r = kkc_convert(h->e, ctx, nctx, kana, nk, maxout, 2, out, cap);
    if (r > 0) {
        const int m = kkc_last_segments(h->e, ends, lens, segcap);
        *nseg = m > 0 ? m : 0;
    }
    return r;
}

// Top-k paths of the last-style conversion (2026-12-08, hybrid chunk selection): converts with the same staged scorer
// as s9_convert, then writes up to pmax paths. costs[p], counts[p]; per word: ends (reading end, UTF-16) and lens
// (surface length); surfaces concatenated in text. Returns the number of paths (0 on failure).
extern "C" __attribute__((visibility("default"))) int s9_convert_paths(void* hp, const uint16_t* ctx, int nctx, const uint16_t* kana, int nk,
                                                                       int pmax, double* costs, int32_t* counts, int32_t* ends, int32_t* lens,
                                                                       int wcap, uint16_t* text, int tcap, double* margin) {
    auto* h = static_cast<Handle*>(hp);
    if (margin) *margin = 0;
    if (!h || !h->e || nk <= 0 || pmax <= 0) return 0;
    std::lock_guard<std::mutex> lk(h->mu);
    std::vector<uint16_t> out(1 << 15);
    const int r = kkc_convert(h->e, ctx, nctx, kana, nk, pmax, 2, out.data(), int(out.size()));
    if (r <= 0) return 0;
    if (margin) *margin = kkc_last_margin(h->e);
    const int np = kkc_last_paths(h->e, pmax, costs, counts, ends, lens, wcap, text, tcap);
    return np > 0 ? np : 0;
}

extern "C" {

JNIEXPORT jlong JNICALL Java_com_kazumaproject_markdownhelperkeyboard_s9_S9Native_nativeOpen(
    JNIEnv* env, jclass, jstring lex, jstring model, jint threads) {
    const char* l = env->GetStringUTFChars(lex, nullptr);
    const char* m = env->GetStringUTFChars(model, nullptr);
    void* h = s9_open(l, m, threads);
    env->ReleaseStringUTFChars(lex, l);
    env->ReleaseStringUTFChars(model, m);
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT void JNICALL Java_com_kazumaproject_markdownhelperkeyboard_s9_S9Native_nativeClose(JNIEnv*, jclass, jlong h) {
    s9_close(reinterpret_cast<void*>(h));
}

// Returns String[]: candidates in order. segOut (int[2*64]) receives [ends..., lens...] of the top path; its
// first slot count is returned through segCount[0]. Null array on failure.
JNIEXPORT jobjectArray JNICALL Java_com_kazumaproject_markdownhelperkeyboard_s9_S9Native_nativeConvert(
    JNIEnv* env, jclass, jlong hp, jstring jctx, jstring jkana, jint maxout, jintArray segOut) {
    if (!hp) return nullptr;
    std::vector<uint16_t> ctx = jstr16(env, jctx), kana = jstr16(env, jkana);
    if (kana.empty()) return nullptr;
    std::vector<uint16_t> out(1 << 14);
    std::vector<int32_t> ends(256), lens(256);
    int nseg = 0;
    const int r = s9_convert(reinterpret_cast<void*>(hp), ctx.data(), int(ctx.size()), kana.data(), int(kana.size()),
                             maxout, out.data(), int(out.size()), ends.data(), lens.data(), 256, &nseg);
    if (r <= 0) return nullptr;
    jclass sc = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(r, sc, nullptr);
    size_t st = 0;
    for (int i = 0; i < r; i++) {
        size_t en = st;
        while (en < out.size() && out[en]) en++;
        jstring s = env->NewString(reinterpret_cast<const jchar*>(out.data() + st), jsize(en - st));
        env->SetObjectArrayElement(arr, i, s);
        env->DeleteLocalRef(s);
        st = en + 1;
    }
    if (segOut) {
        const jsize cap = env->GetArrayLength(segOut);   // layout: [count, ends..., lens...]
        const int half = int((cap - 1) / 2);
        const int n = nseg < half ? nseg : half;
        std::vector<jint> buf(size_t(cap), 0);
        buf[0] = n;
        for (int i = 0; i < n; i++) { buf[1 + i] = ends[i]; buf[1 + half + i] = lens[i]; }
        env->SetIntArrayRegion(segOut, 0, cap, buf.data());
    }
    return arr;
}


// Returns the top-k paths as one string: line 0 = margin; then one line per path:
// cost \t end:surface \x1f end:surface ...  Null on failure.
JNIEXPORT jstring JNICALL Java_com_kazumaproject_markdownhelperkeyboard_s9_S9Native_nativeConvertPaths(
    JNIEnv* env, jclass, jlong hp, jstring jctx, jstring jkana, jint pmax) {
    if (!hp || pmax <= 0) return nullptr;
    std::vector<uint16_t> ctx = jstr16(env, jctx), kana = jstr16(env, jkana);
    if (kana.empty()) return nullptr;
    const int pm = pmax > 32 ? 32 : int(pmax);
    std::vector<double> costs(static_cast<size_t>(pm));
    std::vector<int32_t> counts(static_cast<size_t>(pm)), ends(4096), lens(4096);
    std::vector<uint16_t> text(1 << 15);
    double margin = 0;
    const int np = s9_convert_paths(reinterpret_cast<void*>(hp), ctx.data(), int(ctx.size()), kana.data(), int(kana.size()), pm,
                                    costs.data(), counts.data(), ends.data(), lens.data(), int(ends.size()), text.data(),
                                    int(text.size()), &margin);
    if (np <= 0) return nullptr;
    std::u16string o;
    auto num = [&](double v) { char b[48]; snprintf(b, sizeof b, "%.3f", v); for (char* q = b; *q; q++) o.push_back(char16_t(*q)); };
    auto inum = [&](int v) { char b[16]; snprintf(b, sizeof b, "%d", v); for (char* q = b; *q; q++) o.push_back(char16_t(*q)); };
    num(margin);
    size_t w = 0, t = 0;
    for (int p = 0; p < np; p++) {
        o.push_back(u'\n');
        num(costs[size_t(p)]);
        o.push_back(u'\t');
        for (int k = 0; k < counts[size_t(p)]; k++) {
            if (w >= ends.size() || t + size_t(lens[w]) > text.size()) return nullptr;
            if (k) o.push_back(u'\x1f');
            inum(ends[w]);
            o.push_back(u':');
            for (int c = 0; c < lens[w]; c++) o.push_back(char16_t(text[t + size_t(c)]));
            t += size_t(lens[w]);
            w++;
        }
    }
    return env->NewString(reinterpret_cast<const jchar*>(o.data()), jsize(o.size()));
}

}  // extern "C"
