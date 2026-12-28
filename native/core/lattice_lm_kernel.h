// LatticeLmCost.Table.correction の数値核（C++移植の第一段、2026-12-28）。
//
// 辺ごとにJNIを呼ぶと境界コストで負けるため、入口はバッチのみ。
// 表（開番地法の配列そのもの）は読み込み時に一度だけ渡し、以後は
// (hv, hw, wi, flags) の配列をまとめて補正値の配列に変換する。
// OOV分割見積もり（splitKnown）が要る辺は FALLBACK を返し、Kotlin側で計算する。
#pragma once
#include <cstdint>
#include <cstddef>
#include <cmath>

namespace nkcore {

constexpr int32_t kFallback = INT32_MIN;

struct LatticeLmTable {
    double lam = 0, mu = 0, omega = 0, qs = 1;
    int32_t lfloorQ = 0;
    const int32_t* wordKeys = nullptr;  // 開番地、0=空
    const int32_t* wordIdx = nullptr;
    size_t wordCap = 0;
    int32_t zeroWordIndex = -1;
    const int8_t* lp1 = nullptr;
    const int8_t* la = nullptr;
    const int32_t* pairKeys = nullptr;  // 開番地、0=空
    const int8_t* pairVals = nullptr;
    size_t pairCap = 0;
};

inline int32_t mix32(int32_t h) {
    uint32_t x = static_cast<uint32_t>(h) * 0x9E3779B9u;  // Kotlin: h * -0x61c88647
    x ^= x >> 15;
    return static_cast<int32_t>(x);
}

inline int32_t pairKey(int32_t hv, int32_t hw) {
    uint32_t x = static_cast<uint32_t>(hv) * 0x9E3779B1u + static_cast<uint32_t>(hw);
    x ^= x >> 16; x *= 0x85EBCA6Bu;
    x ^= x >> 13; x *= 0xC2B2AE35u;
    x ^= x >> 16;
    return x == 0 ? 1 : static_cast<int32_t>(x);
}

inline int32_t wordIndex(const LatticeLmTable& t, int32_t h) {
    if (h == 0) return t.zeroWordIndex;
    const size_t mask = t.wordCap - 1;
    size_t i = static_cast<size_t>(static_cast<uint32_t>(mix32(h))) & mask;
    while (true) {
        int32_t k = t.wordKeys[i];
        if (k == 0) return -1;
        if (k == h) return t.wordIdx[i];
        i = (i + 1) & mask;
    }
}

inline int32_t pairValue(const LatticeLmTable& t, int32_t fp) {
    const size_t mask = t.pairCap - 1;
    size_t i = static_cast<size_t>(static_cast<uint32_t>(mix32(fp))) & mask;
    while (true) {
        int32_t k = t.pairKeys[i];
        if (k == 0) return INT32_MIN;
        if (k == fp) return t.pairVals[i];
        i = (i + 1) & mask;
    }
}

// flags: bit0 = prevなし(BOSで左文脈なし), bit1 = OOV分割が要りうる(wi<0で長さ>=2かつ漢字含む等、Kotlin側で判定)
// uniBeta/muScale は既定(1,1)以外では Kotlin 側の式と一致させるため引数で受ける。
inline int32_t correctionOne(const LatticeLmTable& t, int32_t hv, int32_t hw, int32_t wi,
                             int32_t flags, double uniBeta, double muScale) {
    if (wi < 0 && (flags & 2)) return kFallback;  // splitKnown が要る
    const int32_t lp1w = wi >= 0 ? t.lp1[wi] : t.lfloorQ;
    int32_t lpq;
    if (flags & 1) {
        lpq = lp1w;
    } else {
        const int32_t vi = wordIndex(t, hv);
        int32_t p = INT32_MIN;
        if (wi >= 0 && vi >= 0) p = pairValue(t, pairKey(hv, hw));
        lpq = (p != INT32_MIN) ? p : ((vi >= 0 ? t.la[vi] : 0) + lp1w);
    }
    const double oov = wi >= 0 ? 0.0 : t.omega;
    if (uniBeta == 1.0 && muScale == 1.0) {
        return static_cast<int32_t>(std::rint(t.lam * (-lpq / t.qs) + t.mu + oov));
    }
    const double eff = lpq - (1.0 - uniBeta) * lp1w;
    return static_cast<int32_t>(std::rint(t.lam * (-eff / t.qs) + muScale * t.mu + uniBeta * oov));
}

inline void correctionBatch(const LatticeLmTable& t, const int32_t* hv, const int32_t* hw,
                            const int32_t* wi, const int32_t* flags, int32_t* out, size_t n,
                            double uniBeta, double muScale) {
    for (size_t i = 0; i < n; i++) out[i] = correctionOne(t, hv[i], hw[i], wi[i], flags[i], uniBeta, muScale);
}

}  // namespace nkcore
