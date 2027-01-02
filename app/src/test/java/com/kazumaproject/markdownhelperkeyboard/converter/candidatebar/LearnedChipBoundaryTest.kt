package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Seg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-31: チップを結合して確定した「s9」が次回も 1 チップで出る（区切りの学習）。 */
class LearnedChipBoundaryTest {
    private val t0 = 1_700_000_000_000L

    private fun seg(s: Int, e: Int, o: String) = CandidateConversionSegment(s, e, o)

    @Test
    fun mergedAsciiDigitChipComesBackMerged() {
        val h = UserHistory()
        // 最初に出したチップ s|9|の|もでる → 利用者が s と 9 を結合して確定（表記は同じ）。
        h.learn(
            "s9のもでる",
            listOf(Seg(0, 1, "s"), Seg(1, 2, "9"), Seg(2, 3, "の"), Seg(3, 6, "モデル")),
            listOf(Seg(0, 2, "s9"), Seg(2, 3, "の"), Seg(3, 6, "モデル")),
            t0,
        )
        // 次回、別の文でも同じ s|9 の並びは結合される。
        val reading = "s9をつかう"
        val c = Candidate("s9を使う", 1, reading.length.toUByte(), 0)
        val base = ChipSegmentation(
            segmentsByString = mapOf(c.string to listOf(seg(0, 1, "s"), seg(1, 2, "9"), seg(2, 3, "を"), seg(3, 6, "使う"))),
            splitPatternByCandidateString = mapOf(c.string to listOf(1, 2)),
        )
        val out = LearnedChipSplit.applyBoundaries(reading, listOf(c), base) { r, s -> h.refineBoundaries(r, s) }
        assertEquals(listOf(seg(0, 2, "s9"), seg(2, 3, "を"), seg(3, 6, "使う")), out.segmentsByString[c.string])
        assertEquals(listOf(2), out.splitPatternByCandidateString[c.string])
        val path = ChipConversion.fromEngine(reading, listOf(c), out.segmentsByString, out.splitPatternByCandidateString).primary!!
        assertEquals(listOf(2), path.bunsetsuSplits)
    }

    @Test
    fun splitChipComesBackSplitAndNothingLearnedKeepsSegmentation() {
        val h = UserHistory()
        // 1 チップ「東京都」を 東京|都 に分割して確定（表記は同じ）。
        h.learn("とうきょうと", listOf(Seg(0, 6, "東京都")), listOf(Seg(0, 5, "東京"), Seg(5, 6, "都")), t0)
        val reading = "とうきょうとに"
        val c = Candidate("東京都に", 1, reading.length.toUByte(), 0)
        val base = ChipSegmentation(
            segmentsByString = mapOf(c.string to listOf(seg(0, 6, "東京都"), seg(6, 7, "に"))),
            splitPatternByCandidateString = mapOf(c.string to emptyList()),
        )
        val out = LearnedChipSplit.applyBoundaries(reading, listOf(c), base) { r, s -> h.refineBoundaries(r, s) }
        assertEquals(listOf(seg(0, 5, "東京"), seg(5, 6, "都"), seg(6, 7, "に")), out.segmentsByString[c.string])
        assertEquals(listOf(5), out.splitPatternByCandidateString[c.string])
        // 何も覚えていなければそのまま（同じ物を返す）。
        val empty = UserHistory()
        assertSame(base, LearnedChipSplit.applyBoundaries(reading, listOf(c), base) { r, s -> empty.refineBoundaries(r, s) })
    }

    @Test
    fun longBunsetsuSplitsAtHiraganaIndependentWordByPos() {
        // 7字以上の文節を割るとき、品詞IDがあればひらがなの自立語の頭でも割れる。
        val words = listOf(
            ChipWord(0, 4, "ありがとう", leftId = 12),
            ChipWord(4, 6, "ござい", leftId = 600),
            ChipWord(6, 8, "ます", leftId = 100),
        )
        val groups = ChipBarModel.contentGroups(words)
        assertEquals(2, groups.size)
        assertEquals(listOf("ありがとう"), groups[0].map { it.output })
        // 品詞IDが無ければ従来どおり表記の見た目（ひらがなは割れない）。
        val noPos = words.map { it.copy(leftId = null) }
        assertEquals(1, ChipBarModel.contentGroups(noPos).size)
        assertTrue(ChipBarModel.isIndependentLeftId(1841))
    }
}
