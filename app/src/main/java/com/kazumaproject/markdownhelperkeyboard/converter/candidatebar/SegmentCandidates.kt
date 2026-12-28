package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment

/**
 * 区間候補の記録（最終案 段階2、2026-12-27）。挙動不変の影評価用。
 *
 * 文候補プールに現れた区間（読み範囲×表記）を集約し、出典・最良順位・h57点・
 * 同じ読み範囲の競合との差（区間マージンの代理）を記録できる形にする。
 * 全タイリングCRFではラティス全ノードが区間候補になるが、ここではまず
 * プール由来＋表現バンク一致を記録し、joint recall の測定に使う。
 */
data class SegmentCandidateRecord(
    val inputStart: Int,
    val inputEnd: Int,
    val reading: String,
    val surface: String,
    val sources: Set<String>,
    val bestPoolRank: Int,
    val bestScore: Double,
    val latticeCost: Int,
    val candidateType: Int,
    val expressionFeature: Double,
    /** 同じ読み範囲で競合する最良の別表記との h57 点差（正ならこの表記が優勢）。競合なしは null。 */
    val marginVsRival: Double?,
)

object SegmentCandidates {
    fun aggregate(
        input: String,
        pool: List<String>,
        segments: List<List<CandidateConversionSegment>>,
        scores: DoubleArray,
        latticeCosts: List<Int>,
        candidateTypes: List<Int>,
        expressionBank: ExpressionBank? = null,
        now: Long = System.currentTimeMillis(),
    ): List<SegmentCandidateRecord> {
        data class Acc(
            val start: Int, val end: Int, val surface: String,
            val sources: MutableSet<String> = LinkedHashSet(),
            var bestRank: Int = Int.MAX_VALUE,
            var bestScore: Double = Double.NEGATIVE_INFINITY,
            var latticeCost: Int = Int.MAX_VALUE,
            var type: Int = 1,
        )
        val map = LinkedHashMap<Triple<Int, Int, String>, Acc>()
        for (idx in pool.indices) {
            for (seg in segments.getOrElse(idx) { emptyList() }) {
                if (seg.inputStart < 0 || seg.inputEnd > input.length || seg.inputStart >= seg.inputEnd) continue
                val key = Triple(seg.inputStart, seg.inputEnd, seg.output)
                val acc = map.getOrPut(key) { Acc(seg.inputStart, seg.inputEnd, seg.output) }
                acc.sources += when (candidateTypes.getOrElse(idx) { 1 }) {
                    2 -> "user_dictionary"
                    3 -> "learned_dictionary"
                    else -> "lattice"
                }
                if (idx < acc.bestRank) acc.bestRank = idx
                val sc = scores.getOrElse(idx) { Double.NEGATIVE_INFINITY }
                if (sc > acc.bestScore) acc.bestScore = sc
                val cost = latticeCosts.getOrElse(idx) { Int.MAX_VALUE }
                if (cost < acc.latticeCost) acc.latticeCost = cost
                acc.type = candidateTypes.getOrElse(idx) { 1 }
                if (expressionBank != null && expressionBank.feature(seg.output, now) > 0.0) {
                    acc.sources += "expression_bank"
                }
            }
        }
        // 同じ読み範囲の競合との差
        val bySpan = map.values.groupBy { it.start to it.end }
        return map.values.map { acc ->
            val rivals = bySpan[acc.start to acc.end].orEmpty().filter { it.surface != acc.surface }
            val margin = rivals.maxOfOrNull { it.bestScore }?.let { acc.bestScore - it }
            SegmentCandidateRecord(
                inputStart = acc.start,
                inputEnd = acc.end,
                reading = input.substring(acc.start, acc.end),
                surface = acc.surface,
                sources = acc.sources.toSet(),
                bestPoolRank = acc.bestRank,
                bestScore = acc.bestScore,
                latticeCost = acc.latticeCost,
                candidateType = acc.type,
                expressionFeature = expressionBank?.feature(acc.surface, now) ?: 0.0,
                marginVsRival = margin,
            )
        }.sortedWith(compareBy({ it.inputStart }, { it.inputEnd }, { it.bestPoolRank }))
    }
}
