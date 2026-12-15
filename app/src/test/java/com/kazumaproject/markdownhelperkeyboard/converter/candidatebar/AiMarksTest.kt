package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.s9.S9Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI（S9）の印: 読みでそろえる・自信のゲート・揺れ・守る語・チップへの写し方・1 タップで受け入れ（2026-12-15）。 */
class AiMarksTest {

    private fun words(wordReadings: String, outputs: String): List<ChipWord> {
        val rs = wordReadings.split('|')
        val os = outputs.split('|')
        require(rs.size == os.size)
        var p = 0
        return rs.zip(os).map { (r, o) -> ChipWord(p, p + r.length, o).also { p += r.length } }
    }

    private fun path(wr: String, out: String, splits: List<Int> = emptyList()): ChipPath {
        val w = words(wr, out)
        return ChipPath(w.joinToString("") { it.output }, w, splits)
    }

    // きかいをつかう: 古典 機会|を|使う、S9 機械|を|使う
    private val reading = "きかいをつかう"
    private val ours = words("きかい|を|つかう", "機会|を|使う")
    private val ai = AiTop(1200.0, words("きかい|を|つかう", "機械|を|使う"))

    @Test
    fun marksDifferingSpanWhenMarginPasses() {
        val m = AiMarks.compute(reading, ours, ai)
        assertEquals(listOf(AiMark(0, 3, "機械")), m)
    }

    @Test
    fun noMarkBelowMargin() {
        assertTrue(AiMarks.compute(reading, ours, ai.copy(margin = 499.0)).isEmpty())
        assertEquals(1, AiMarks.compute(reading, ours, ai.copy(margin = 500.0)).size)
    }

    @Test
    fun alignsOnCommonCutsWhenSegmentationDiffers() {
        // 古典 は|しる|ひと（走る人を はしる で 1 語にしない例）: S9 走る|人 → 共通の切れ目 0,3,5
        val r = "はしるひと"
        val o = words("は|しる|ひと", "葉|知る|人")
        val s = AiTop(900.0, words("はしる|ひと", "走る|人"))
        assertEquals(listOf(AiMark(0, 3, "走る")), AiMarks.compute(r, o, s))
    }

    @Test
    fun variantOnlyDifferencesAreNotMarked() {
        assertTrue(AiMarks.isVariant("分かる", "わかる"))
        assertTrue(AiMarks.isVariant("カバン", "かばん"))
        assertTrue(AiMarks.isVariant("三", "3"))
        assertTrue(AiMarks.isVariant("１", "1"))
        assertFalse(AiMarks.isVariant("機会", "機械"))
        val r = "わかる"
        assertTrue(AiMarks.compute(r, words("わかる", "分かる"), AiTop(5000.0, words("わかる", "わかる"))).isEmpty())
    }

    @Test
    fun protectedWordsAreNeverMarked() {
        val m = AiMarks.compute(reading, ours, ai) { it.output == "機会" }
        assertTrue(m.isEmpty())
    }

    @Test
    fun incompleteCoverageGivesNoMarks() {
        assertTrue(AiMarks.compute(reading, ours, AiTop(3000.0, words("きかい", "機械"))).isEmpty())
    }

    private fun state(): ChipBarState {
        val primary = path("きかい|を|つかう", "機会|を|使う", listOf(4))
        val whole = ChipConversion(reading, listOf(primary))
        val model = ChipBarModel(ChipConverter { r, _ -> if (r == reading) whole else ChipConversion.unconverted(r) })
        return model.initial(reading).copy(aiMarks = listOf(AiMark(0, 3, "機械")))
    }

    @Test
    fun chipGetsAiSurfaceAndMark() {
        val s = state()
        assertEquals(listOf("機会を", "使う"), s.chips.map { it.output })
        assertEquals("機械を", AiMarks.chipSurface(s, s.chips[0]))
        assertNull(AiMarks.chipSurface(s, s.chips[1]))
        val strip = ChipBarPresenter.strip(s)
        assertEquals(listOf(true, false), strip.items.map { it.marked })
        // 表記・確定は古典のまま
        assertEquals("機会を使う", s.text)
    }

    @Test
    fun aiSurfaceIsFirstCandidateAndTapAccepts() {
        val primary = path("きかい|を|つかう", "機会|を|使う", listOf(4))
        val whole = ChipConversion(reading, listOf(primary))
        val conv = ChipConverter { r, _ ->
            when (r) {
                reading -> whole
                "きかいを" -> ChipConversion(r, listOf(path("きかい|を", "機会|を"), path("きかい|を", "機械|を")))
                else -> ChipConversion.unconverted(r)
            }
        }
        val model = ChipBarModel(conv)
        val s = model.initial(reading).copy(aiMarks = listOf(AiMark(0, 3, "機械")))
        val row = model.lowerRow(s.copy(selected = 0)) as LowerRow.ChipCandidates
        assertEquals(listOf("機械を", "機会を"), row.candidates.take(2))
        assertTrue(model.hasAiMark(s, 0))
        val accepted = model.aiAccept(s, 0)
        assertNotNull(accepted)
        accepted!!
        assertEquals("機械を使う", accepted.text)
        assertEquals(0, accepted.selected)
        // 受け入れた後は印が消え、元の表記が 2 番目に残る（1 タップで戻せる）
        assertFalse(model.hasAiMark(accepted, 0))
        val row2 = model.lowerRow(accepted) as LowerRow.ChipCandidates
        assertEquals(listOf("機械を", "機会を"), row2.candidates.take(2))
        assertNull(model.aiAccept(s, 1))
    }

    @Test
    fun pickedChipLosesMark() {
        val s = state()
        val picked = s.copy(chips = s.chips.toMutableList().also { it[0] = it[0].copy(output = "きかいを", origin = Chip.Origin.PICKED) })
        assertNull(AiMarks.chipSurface(picked, picked.chips[0]))
    }

    @Test
    fun markCrossingChipBoundaryIsNotShown() {
        val s = state().copy(aiMarks = listOf(AiMark(0, 5, "機械をつ")))
        assertNull(AiMarks.chipSurface(s, s.chips[0]))
        assertNull(AiMarks.chipSurface(s, s.chips[1]))
    }

    @Test
    fun parsesNativeMarkString() {
        val top = S9Engine.parse("812.500\n3:機械\u001f4:を\u001f7:使う", 7)
        assertNotNull(top)
        assertEquals(812.5, top!!.margin, 1e-9)
        assertEquals(words("きかい|を|つかう", "機械|を|使う"), top.words)
        assertNull(S9Engine.parse("1.0\n3:機械", 7))
        assertNull(S9Engine.parse("x\n7:機械を使う", 7))
    }
}
