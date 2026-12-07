package com.kazumaproject.markdownhelperkeyboard.converter.hybrid

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment

/**
 * 画面文脈の「同音の対」だけに効かせる段（2026-12-08）。
 *
 * 古典の最終の 1 位（並べ替え・S9 の選び分けの後）の語 t（読みの区間 [s, e)）について、
 *  - t 自身は文脈の語でなく、
 *  - 古典のプール（n=50）に、同じ区間を同じ区切りで別の表記 u（文脈の語）で持つ候補があり、
 *  - その候補のコストと 1 位のコストの差が [slack] 以内
 * なら t を u に替える（区間の外は 1 位のまま）。ラティスの文脈ノード加点（ContextLexicon、−1000）では動かなかった
 * 公園→講演・強化→教科・過程→課程・41分→41文 を、画面にその語があるときだけ直す。画面の文を S9 の左文脈に丸ごと
 * 渡す案は無関係な画面の文でも S9 の判断が揺れたので採らない（overnight_1208.md 02:22）。ここで動くのは
 * 「画面にある語そのもの」が同じ読みの別候補としてプールにあるときだけなので、無関係な画面の文では何も起きない。
 *
 * 守り: t がひらがなだけ（わざとのかな・ツギハギ修復）なら替えない。[protect]（学習辞書の語など）に当たる区間は替えない。
 * 別の変換器（S9、左文脈なし）が u を t より [DEFAULT_OTHER_MARGIN] 以上嫌うときは替えない（画面の語が無関係なとき: 講演で遊ぼう）。
 * 1 字の漢字は文脈の文で独立して出てきたものだけ、数字の後なら数字ごと（41文。3時 の 時 で 字 を替えない）。
 * 評価（eval/sets/screen1208.tsv、/workspace/work/scr/evpair.py、MM=2000・SLACK=3000）: 関係ある画面 22 文で 11→17 正、
 * 無関係な画面 68 文の変化 0、画面の語が対の片方だが意図は別（adv、20 文）で新たな誤り 0。
 */
object ScreenPairSelector {
    const val DEFAULT_SLACK = 3000

    /** 別の変換器（S9、左文脈なし）が u を t よりこれ以上嫌っていれば替えない（講演で遊ぼう・箸を渡る を止める）。 */
    const val DEFAULT_OTHER_MARGIN = 2000.0

    data class Replaced(val start: Int, val end: Int, val from: String, val to: String)

    data class Result(val string: String, val segments: List<CandidateConversionSegment>, val replaced: List<Replaced>)

    private fun isHiraganaOnly(s: String) = s.isNotEmpty() && s.all { it in '\u3041'..'\u3096' || it == 'ー' }

    private fun isDigits(s: String) = s.isNotEmpty() && s.all { it in '0'..'9' || it in '０'..'９' }

    /**
     * 別の変換器の上位経路 [paths] で、区間 [a, b) が u の最良の経路と t の最良の経路のコスト差（u が無ければ無限大、
     * t が無ければ 1 位のコストを基準）。
     */
    fun otherDelta(paths: List<ScoredPath>, a: Int, b: Int, t: String, u: String): Double {
        fun has(p: ScoredPath, w: String): Boolean {
            var st = 0
            for (seg in p.segments) {
                if (st == a && seg.readingEnd == b && seg.surface == w) return true
                st = seg.readingEnd
            }
            return false
        }
        val cu = paths.filter { has(it, u) }.minOfOrNull { it.cost } ?: return Double.POSITIVE_INFINITY
        val ct = paths.filter { has(it, t) }.minOfOrNull { it.cost } ?: paths.minOfOrNull { it.cost } ?: return Double.POSITIVE_INFINITY
        return cu - ct
    }

    /**
     * [topSegments] = 1 位の語分割（読み全体を覆う）、[topCost] = 1 位のプールでのコスト（プールに無ければ null =
     * プールの先頭のコスト）、[pool] = 古典のプール、[isContextToken] = (語, 直前の語) が文脈の語か
     * （ContextLexicon.pairToken）、[paths] = 別の変換器（S9）の上位経路（左文脈なし）。
     */
    fun select(
        topSegments: List<CandidateConversionSegment>,
        topCost: Int?,
        pool: List<HybridChunkSelector.PoolEntry>,
        isContextToken: (token: String, prev: String) -> Boolean,
        paths: List<ScoredPath>,
        slack: Int = DEFAULT_SLACK,
        otherMargin: Double = DEFAULT_OTHER_MARGIN,
        protect: ((start: Int, end: Int, surface: String) -> Boolean)? = null,
    ): Result? {
        if (topSegments.isEmpty() || pool.isEmpty() || paths.isEmpty()) return null
        val base = topCost ?: pool.first().cost
        val out = topSegments.toMutableList()
        val replaced = ArrayList<Replaced>()
        for ((k, seg) in topSegments.withIndex()) {
            val t = seg.output
            if (t.isEmpty() || isHiraganaOnly(t)) continue
            val prevT = if (k > 0) topSegments[k - 1].output else ""
            if (isContextToken(t, prevT)) continue
            if (protect != null && protect(seg.inputStart, seg.inputEnd, t)) continue
            var bestCost = Int.MAX_VALUE
            var best: String? = null
            for (e in pool) {
                if (e.cost - base > slack || e.cost >= bestCost) continue
                for ((q, s) in e.segments.withIndex()) {
                    if (s.inputStart != seg.inputStart || s.inputEnd != seg.inputEnd) continue
                    val u = s.output
                    if (u.isEmpty() || u == t) continue
                    val prevU = if (q > 0) e.segments[q - 1].output else ""
                    if (!isContextToken(u, if (isDigits(prevU)) prevU else "")) continue
                    if (otherDelta(paths, seg.inputStart, seg.inputEnd, t, u) > otherMargin) continue
                    bestCost = e.cost
                    best = u
                    break
                }
            }
            if (best != null) {
                out[k] = CandidateConversionSegment(seg.inputStart, seg.inputEnd, best)
                replaced += Replaced(seg.inputStart, seg.inputEnd, t, best)
            }
        }
        if (replaced.isEmpty()) return null
        return Result(out.joinToString("") { it.output }, out, replaced)
    }
}
