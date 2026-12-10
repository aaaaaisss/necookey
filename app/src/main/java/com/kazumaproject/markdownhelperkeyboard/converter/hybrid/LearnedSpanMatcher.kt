package com.kazumaproject.markdownhelperkeyboard.converter.hybrid

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment

/**
 * 古典の 1 位の語のうち、生きている学習の行（読み・表記とも同じ）に当たる語の区間（画面文脈の同音の対の段で替えない、
 * [ScreenPairSelector] の protect 用）。学習は文節単位（きかいを → 機械を）で入るが、古典の経路は語（機械|を）で持つことがあるので、続いた語の並び
 * （最大 [maxWords] 語）が学習の行に当たれば、その語を全部守る（2026-12-08、直しても後段が 機会 に戻す穴）。
 * [isLearned] は読みと表記で生きている学習の行があるか（呼び出し側で引く。同じ読みを何度も引かないようにキャッシュしてよい）。
 */
object LearnedSpanMatcher {
    const val MAX_WORDS = 4

    inline fun find(
        reading: String,
        segments: List<CandidateConversionSegment>,
        maxWords: Int = MAX_WORDS,
        isLearned: (reading: String, output: String) -> Boolean,
    ): Set<Pair<Int, Int>> {
        val valid = segments.filter { it.inputStart >= 0 && it.inputEnd <= reading.length && it.inputEnd > it.inputStart }
        val out = HashSet<Pair<Int, Int>>()
        for (seg in valid) {
            if (isLearned(reading.substring(seg.inputStart, seg.inputEnd), seg.output)) out += seg.inputStart to seg.inputEnd
        }
        for (i in valid.indices) {
            var end = valid[i].inputEnd
            val text = StringBuilder(valid[i].output)
            for (j in i + 1 until minOf(valid.size, i + maxWords)) {
                if (valid[j].inputStart != end) break
                end = valid[j].inputEnd
                text.append(valid[j].output)
                if (isLearned(reading.substring(valid[i].inputStart, end), text.toString())) {
                    for (k in i..j) out += valid[k].inputStart to valid[k].inputEnd
                }
            }
        }
        return out
    }
}
