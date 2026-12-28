// libnkcore.so の JNI 入口。表は一度だけ複写して保持し、補正はバッチでのみ受ける。
#include <jni.h>
#include <cstring>
#include <memory>
#include <vector>
#include "lattice_lm_kernel.h"

namespace {
struct OwnedTable {
    nkcore::LatticeLmTable t;
    std::vector<int32_t> wordKeys, wordIdx, pairKeys;
    std::vector<int8_t> lp1, la, pairVals;
};
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_path_1algorithm_NativeLatticeLm_nativeLoad(
    JNIEnv* env, jobject, jdouble lam, jdouble mu, jdouble omega, jdouble qs, jint lfloorQ,
    jint zeroWordIndex, jintArray wordKeys, jintArray wordIdx, jbyteArray lp1, jbyteArray la,
    jintArray pairKeys, jbyteArray pairVals) {
    auto* o = new OwnedTable();
    auto copyInts = [&](jintArray a, std::vector<int32_t>& dst) {
        jsize n = env->GetArrayLength(a);
        dst.resize(n);
        env->GetIntArrayRegion(a, 0, n, dst.data());
    };
    auto copyBytes = [&](jbyteArray a, std::vector<int8_t>& dst) {
        jsize n = env->GetArrayLength(a);
        dst.resize(n);
        env->GetByteArrayRegion(a, 0, n, dst.data());
    };
    copyInts(wordKeys, o->wordKeys); copyInts(wordIdx, o->wordIdx);
    copyBytes(lp1, o->lp1); copyBytes(la, o->la);
    copyInts(pairKeys, o->pairKeys); copyBytes(pairVals, o->pairVals);
    o->t.lam = lam; o->t.mu = mu; o->t.omega = omega; o->t.qs = qs;
    o->t.lfloorQ = lfloorQ; o->t.zeroWordIndex = zeroWordIndex;
    o->t.wordKeys = o->wordKeys.data(); o->t.wordIdx = o->wordIdx.data();
    o->t.wordCap = o->wordKeys.size();
    o->t.lp1 = o->lp1.data(); o->t.la = o->la.data();
    o->t.pairKeys = o->pairKeys.data(); o->t.pairVals = o->pairVals.data();
    o->t.pairCap = o->pairKeys.size();
    return reinterpret_cast<jlong>(o);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_path_1algorithm_NativeLatticeLm_nativeFree(
    JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<OwnedTable*>(handle);
}

JNIEXPORT void JNICALL
Java_com_kazumaproject_markdownhelperkeyboard_converter_path_1algorithm_NativeLatticeLm_nativeBatch(
    JNIEnv* env, jobject, jlong handle, jintArray hv, jintArray hw, jintArray wi,
    jintArray flags, jintArray out, jint n, jdouble uniBeta, jdouble muScale) {
    auto* o = reinterpret_cast<OwnedTable*>(handle);
    if (!o || n <= 0) return;
    // GetPrimitiveArrayCritical は GC を止めるので、短いバッチ計算の間だけ使う。
    auto* phv = static_cast<int32_t*>(env->GetPrimitiveArrayCritical(hv, nullptr));
    auto* phw = static_cast<int32_t*>(env->GetPrimitiveArrayCritical(hw, nullptr));
    auto* pwi = static_cast<int32_t*>(env->GetPrimitiveArrayCritical(wi, nullptr));
    auto* pfl = static_cast<int32_t*>(env->GetPrimitiveArrayCritical(flags, nullptr));
    auto* pout = static_cast<int32_t*>(env->GetPrimitiveArrayCritical(out, nullptr));
    if (phv && phw && pwi && pfl && pout) {
        nkcore::correctionBatch(o->t, phv, phw, pwi, pfl, pout, static_cast<size_t>(n), uniBeta, muScale);
    }
    if (pout) env->ReleasePrimitiveArrayCritical(out, pout, 0);
    if (pfl) env->ReleasePrimitiveArrayCritical(flags, pfl, JNI_ABORT);
    if (pwi) env->ReleasePrimitiveArrayCritical(wi, pwi, JNI_ABORT);
    if (phw) env->ReleasePrimitiveArrayCritical(hw, phw, JNI_ABORT);
    if (phv) env->ReleasePrimitiveArrayCritical(hv, phv, JNI_ABORT);
}

}  // extern "C"
