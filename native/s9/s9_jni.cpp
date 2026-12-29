// necookey <-> S9 (shuntelligence kkc engine) JNI bridge. 2026-12-07; 2026-12-15 mark mode (s9_mark / nativeMark)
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
    kkc_set_latin(h->e, 0);     // 英語への変換（ローマ字で打った英単語）は切る (2026-12-16 user)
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

// Mark mode (2026-12-15, "AI on top of classical"): always-model conversion (kkc_convert mode 1, like the offline
// measurement h1215/s9), top-k paths. Writes the top path (word reading ends / surface lengths, surfaces concatenated in text)
// and *margin = cost(path 2) - cost(path 1) (1e9 when there is only one path). Returns the number of words of the top path.
extern "C" __attribute__((visibility("default"))) int s9_mark(void* hp, const uint16_t* ctx, int nctx, const uint16_t* kana, int nk,
                                                              int k, int32_t* ends, int32_t* lens, int wcap, uint16_t* text, int tcap,
                                                              double* margin) {
    auto* h = static_cast<Handle*>(hp);
    if (margin) *margin = 0;
    if (!h || !h->e || nk <= 0 || k <= 0) return 0;
    std::lock_guard<std::mutex> lk(h->mu);
    std::vector<uint16_t> out(1 << 16);
    const int r = kkc_convert(h->e, ctx, nctx, kana, nk, k, 1, out.data(), int(out.size()));
    if (r <= 0) return 0;
    std::vector<double> costs(static_cast<size_t>(k));
    std::vector<int32_t> counts(static_cast<size_t>(k));
    std::vector<int32_t> e2(static_cast<size_t>(1) << 14), l2(static_cast<size_t>(1) << 14);
    std::vector<uint16_t> t2(static_cast<size_t>(1) << 16);
    const int np = kkc_last_paths(h->e, k, costs.data(), counts.data(), e2.data(), l2.data(), int(e2.size()), t2.data(), int(t2.size()));
    if (np <= 0) return 0;
    if (margin) *margin = np > 1 ? costs[1] - costs[0] : 1e9;
    const int n = counts[0];
    if (n <= 0 || n > wcap) return 0;
    int tl = 0;
    for (int i = 0; i < n; i++) { ends[i] = e2[size_t(i)]; lens[i] = l2[size_t(i)]; tl += l2[size_t(i)]; }
    if (tl > tcap) return 0;
    std::memcpy(text, t2.data(), size_t(tl) * sizeof(uint16_t));
    return n;
}


// Per-span margin mode: keeps s9_mark ABI intact and additionally computes spanMargins[i] =
// min_{p in 1..np-1: path p does not contain exact same (start, end, surface) word as top path[i]} (costs[p] - costs[0]).
// Prevents a harmless variant tie at one span in a long sentence from collapsing margins on unrelated spans.
extern "C" __attribute__((visibility("default"))) int s9_mark_spans(void* hp, const uint16_t* ctx, int nctx, const uint16_t* kana, int nk,
                                                                    int k, int32_t* ends, int32_t* lens, int wcap, uint16_t* text, int tcap,
                                                                    double* margin, double* spanMargins) {
    auto* h = static_cast<Handle*>(hp);
    if (margin) *margin = 0;
    if (!h || !h->e || nk <= 0 || k <= 0) return 0;
    std::lock_guard<std::mutex> lk(h->mu);
    std::vector<uint16_t> out(1 << 16);
    const int r = kkc_convert(h->e, ctx, nctx, kana, nk, k, 1, out.data(), int(out.size()));
    if (r <= 0) return 0;
    std::vector<double> costs(static_cast<size_t>(k));
    std::vector<int32_t> counts(static_cast<size_t>(k));
    std::vector<int32_t> e2(static_cast<size_t>(1) << 14), l2(static_cast<size_t>(1) << 14);
    std::vector<uint16_t> t2(static_cast<size_t>(1) << 16);
    const int np = kkc_last_paths(h->e, k, costs.data(), counts.data(), e2.data(), l2.data(), int(e2.size()), t2.data(), int(t2.size()));
    if (np <= 0) return 0;
    if (margin) *margin = np > 1 ? costs[1] - costs[0] : 1e9;
    const int n = counts[0];
    if (n <= 0 || n > wcap) return 0;
    int tl = 0;
    std::vector<int32_t> topStart(static_cast<size_t>(n)), topOff(static_cast<size_t>(n));
    for (int i = 0; i < n; i++) {
        topStart[size_t(i)] = (i == 0) ? 0 : e2[size_t(i - 1)];
        topOff[size_t(i)] = tl;
        ends[i] = e2[size_t(i)];
        lens[i] = l2[size_t(i)];
        tl += l2[size_t(i)];
    }
    if (tl > tcap) return 0;
    std::memcpy(text, t2.data(), size_t(tl) * sizeof(uint16_t));
    if (spanMargins) {
        for (int i = 0; i < n; i++) spanMargins[i] = 1e9;
        int wp = counts[0];
        int tp = tl;
        for (int p = 1; p < np; p++) {
            const double diff = costs[size_t(p)] - costs[0];
            const int pc = counts[size_t(p)];
            for (int i = 0; i < n; i++) {
                if (diff >= spanMargins[i]) continue;
                bool matched = false;
                int curT = tp;
                for (int j = 0; j < pc; j++) {
                    const int ps = (j == 0) ? 0 : e2[size_t(wp + j - 1)];
                    const int pe = e2[size_t(wp + j)];
                    const int pl = l2[size_t(wp + j)];
                    if (ps == topStart[size_t(i)] && pe == ends[i] && pl == lens[i] &&
                        std::memcmp(t2.data() + curT, t2.data() + topOff[size_t(i)], size_t(pl) * sizeof(uint16_t)) == 0) {
                        matched = true;
                        break;
                    }
                    curT += pl;
                }
                if (!matched) spanMargins[i] = diff;
            }
            for (int j = 0; j < pc; j++) tp += l2[size_t(wp + j)];
            wp += pc;
        }
    }
    return n;
}

// 判定口（s9_judge.cpp）。古典の文 text を S9 のラティスでたどり、語ごとの margin を出す。
extern "C" int s9_judge_engine(kkc_engine* e, const uint16_t* ctx, int nctx, const uint16_t* kana, int nk,
                               const uint16_t* text, int nt, int32_t* ends, double* margins, int cap);

extern "C" __attribute__((visibility("default"))) int s9_judge(void* hp, const uint16_t* ctx, int nctx, const uint16_t* kana, int nk,
                                                               const uint16_t* text, int nt, int32_t* ends, double* margins, int cap) {
    auto* h = static_cast<Handle*>(hp);
    if (!h || !h->e) return -1;
    std::lock_guard<std::mutex> lk(h->mu);
    return s9_judge_engine(h->e, ctx, nctx, kana, nk, text, nt, ends, margins, cap);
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


// Mark mode: returns "margin,spanMargin0,spanMargin1,...\nend:surface\x1fend:surface..." (top path of the
// always-model conversion), null on failure. The header line is a comma-separated list of numbers only
// (whole-sentence margin first, then one per-span margin per word, in word order), so surfaces -- which may
// contain ':' or ',' -- never collide with the span-margin encoding. The old header ("margin" alone, no
// commas) is still accepted by the Kotlin parser (spanMargins = null there).
JNIEXPORT jstring JNICALL Java_com_kazumaproject_markdownhelperkeyboard_s9_S9Native_nativeMark(
    JNIEnv* env, jclass, jlong hp, jstring jctx, jstring jkana, jint k) {
    if (!hp || k <= 0) return nullptr;
    std::vector<uint16_t> ctx = jstr16(env, jctx), kana = jstr16(env, jkana);
    if (kana.empty()) return nullptr;
    std::vector<int32_t> ends(512), lens(512);
    std::vector<uint16_t> text(4096);
    std::vector<double> spanMargins(512);
    double margin = 0;
    const int n = s9_mark_spans(reinterpret_cast<void*>(hp), ctx.data(), int(ctx.size()), kana.data(), int(kana.size()), k > 64 ? 64 : int(k),
                                ends.data(), lens.data(), int(ends.size()), text.data(), int(text.size()), &margin, spanMargins.data());
    if (n <= 0) return nullptr;
    std::u16string o;
    auto push = [&](const char* b) { for (const char* q = b; *q; q++) o.push_back(char16_t(*q)); };
    char b[48];
    snprintf(b, sizeof b, "%.3f", margin);
    push(b);
    for (int i = 0; i < n; i++) {
        o.push_back(u',');
        snprintf(b, sizeof b, "%.3f", spanMargins[size_t(i)]);
        push(b);
    }
    o.push_back(u'\n');
    size_t t = 0;
    for (int i = 0; i < n; i++) {
        if (i) o.push_back(u'\x1f');
        snprintf(b, sizeof b, "%d", ends[size_t(i)]);
        push(b);
        o.push_back(u':');
        for (int c = 0; c < lens[size_t(i)]; c++) o.push_back(char16_t(text[t + size_t(c)]));
        t += size_t(lens[size_t(i)]);
    }
    return env->NewString(reinterpret_cast<const jchar*>(o.data()), jsize(o.size()));
}

// User dictionary words ("reading\tword\n"...): kkc_user_clear, then each word placed like the noun 名前 (bonus 0:
// only so the judge can trace sentences containing them, not to favour them). Returns how many were placed.
JNIEXPORT jint JNICALL Java_com_kazumaproject_markdownhelperkeyboard_s9_S9Native_nativeUserWords(
    JNIEnv* env, jclass, jlong hp, jstring jtsv) {
    auto* h = reinterpret_cast<Handle*>(hp);
    if (!h || !h->e) return 0;
    std::vector<uint16_t> t = jstr16(env, jtsv);
    static const uint16_t TR[] = {0x306A, 0x307E, 0x3048};   // なまえ
    static const uint16_t TS[] = {0x540D, 0x524D};           // 名前
    std::lock_guard<std::mutex> lk(h->mu);
    kkc_user_clear(h->e);
    int placed = 0;
    size_t i = 0;
    while (i < t.size()) {
        size_t tab = i;
        while (tab < t.size() && t[tab] != u'\t' && t[tab] != u'\n') tab++;
        if (tab >= t.size() || t[tab] != u'\t') { while (i < t.size() && t[i] != u'\n') i++; i++; continue; }
        size_t nl = tab + 1;
        while (nl < t.size() && t[nl] != u'\n') nl++;
        if (tab > i && nl > tab + 1)
            placed += kkc_user_add_like(h->e, t.data() + i, int(tab - i), t.data() + tab + 1, int(nl - tab - 1), TR, 3, TS, 2, 0) > 0 ? 1 : 0;
        i = nl + 1;
    }
    return placed;
}

// Judge mode: "end:margin\x1fend:margin..." for the words of [text] traced on S9's lattice, null when the text
// cannot be traced (a word S9's dictionary lacks) or on failure.
JNIEXPORT jstring JNICALL Java_com_kazumaproject_markdownhelperkeyboard_s9_S9Native_nativeJudge(
    JNIEnv* env, jclass, jlong hp, jstring jctx, jstring jkana, jstring jtext) {
    if (!hp) return nullptr;
    std::vector<uint16_t> ctx = jstr16(env, jctx), kana = jstr16(env, jkana), text = jstr16(env, jtext);
    if (kana.empty() || text.empty()) return nullptr;
    std::vector<int32_t> ends(512);
    std::vector<double> margins(512);
    const int n = s9_judge(reinterpret_cast<void*>(hp), ctx.data(), int(ctx.size()), kana.data(), int(kana.size()),
                           text.data(), int(text.size()), ends.data(), margins.data(), int(ends.size()));
    if (n <= 0) return nullptr;
    std::u16string o;
    char b[64];
    for (int i = 0; i < n; i++) {
        if (i) o.push_back(u'\x1f');
        snprintf(b, sizeof b, "%d:%.3f", ends[size_t(i)], margins[size_t(i)]);
        for (const char* q = b; *q; q++) o.push_back(char16_t(*q));
    }
    return env->NewString(reinterpret_cast<const jchar*>(o.data()), jsize(o.size()));
}

}  // extern "C"
