package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 後段（画面文脈の同音の対）で替えた文節のチップは、替える前の表記を候補の 2 番目に必ず持つ（2026-12-08）。 */
class ChipClassicalSurfaceTest {

    private fun seg(s: Int, e: Int, o: String) = CandidateConversionSegment(inputStart = s, inputEnd = e, output = o)

    // このきかいを（この|機会|を ← 後段が替えた、替える前は この|機械|を）
    private val reading = "このきかいを"
    private val hybridSegs = listOf(seg(0, 2, "この"), seg(2, 5, "機会"), seg(5, 6, "を"))
    private val classicSegs = listOf(seg(0, 2, "この"), seg(2, 5, "機械"), seg(5, 6, "を"))
    private val hybrid = Candidate("この機会を", 1, 6u, 0, conversionSegments = hybridSegs)
    private val classic = Candidate("この機械を", 1, 6u, 0, conversionSegments = classicSegs)

    /** チップの読みだけの変換（文脈なし）は 機会 しか返さない、という最悪の場合。 */
    private val engine = ChipConverter { r, _ ->
        when (r) {
            "きかいを" -> ChipConversion(r, listOf(ChipPath("機会を", listOf(ChipWord(0, 3, "機会"), ChipWord(3, 4, "を")), emptyList())))
            else -> ChipConversion.unconverted(r)
        }
    }

    private fun state(fallback: Candidate?): Pair<ChipBarModel, ChipBarState> {
        val whole = ChipBarPresenter.wholeConversion(
            reading, hybrid, listOf(hybrid), emptyMap(), mapOf("この機会を" to listOf(2)), fallback,
        )
        val m = ChipBarModel(SeededChipConverter(whole, engine))
        return m to m.initial(reading)
    }

    @Test
    fun classicalSpellingIsSecondOnChangedChip() {
        val (m, s0) = state(classic)
        assertEquals(listOf("この", "機会を"), s0.chips.map { it.output })
        val s = m.tap(s0, 1)
        val row = m.lowerRow(s) as LowerRow.ChipCandidates
        assertEquals(listOf("機会を", "機械を"), row.candidates.take(2))
        val shown = ChipBarPresenter.lowerRow(s, row, emptyList()).map { it.string }
        assertEquals("機械を", shown[1])
        // 替えていないチップには足さない
        val r0 = m.lowerRow(m.tap(s0, 0)) as LowerRow.ChipCandidates
        assertNull(m.classicalSurface(s0, s0.chips[0]))
        assertEquals("この", r0.candidates.first())
    }

    @Test
    fun noFallbackNoChange() {
        val (m, s0) = state(null)
        assertNull(s0.whole.classical)
        val row = m.lowerRow(m.tap(s0, 1)) as LowerRow.ChipCandidates
        assertEquals(listOf("機会を"), row.candidates.filter { it.startsWith("機") })
    }

    @Test
    fun pickedChipKeepsItsOwnOrder() {
        val (m, s0) = state(classic)
        // 利用者が別の表記を選んだチップ（1 位経路の表記と違う）には差し込まない
        val picked = s0.copy(chips = listOf(s0.chips[0], s0.chips[1].copy(output = "きかいを", origin = Chip.Origin.PICKED)))
        assertNull(m.classicalSurface(picked, picked.chips[1]))
    }

    @Test
    fun plannerExposesFallbackOnlyWhenShown() {
        val bar = TwoRowCandidateBarPlanner.plan(
            input = reading,
            conversionCandidates = listOf(classic),
            analysis = null,
            primaryOverride = hybrid,
            predictionCandidates = emptyList(),
            primaryFallback = classic,
        )
        // analysis が無いと override は採られない → fallback も出さない
        assertNull(bar.fallback)
    }
}
