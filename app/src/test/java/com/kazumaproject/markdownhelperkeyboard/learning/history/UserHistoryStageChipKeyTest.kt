package com.kazumaproject.markdownhelperkeyboard.learning.history

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Seg
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * 学習はチップ（文節）の区切りで覚え、後段は語の区切りで比べる。食い違って見えるが、先頭の境目の組から覚えた読みを引く差し替え
 * （UserHistory.substitutions）で文節の項目に当たる（2026-12-11 確認、別の文の同じ文節に効く）。
 */
class UserHistoryStageChipKeyTest {
    private val savedClock = UserHistoryStage.clock

    @Before fun setUp() { UserHistoryStage.clear(); UserHistoryStage.clock = { 1_700_000_000_000L } }
    @After fun tearDown() { UserHistoryStage.clear(); UserHistoryStage.clock = savedClock }

    private fun c(s: String, n: Int) = Candidate(string = s, type = 1, length = n.toUByte(), score = 0)
    private fun w(vararg p: Triple<Int, Int, String>) = p.map { CandidateConversionSegment(it.first, it.second, it.third) }

    private val reading = "いってみたよね"
    private val words = mapOf(
        "行ってみたよね" to w(Triple(0, 2, "行っ"), Triple(2, 3, "て"), Triple(3, 4, "み"), Triple(4, 5, "た"), Triple(5, 6, "よ"), Triple(6, 7, "ね")),
        "言ってみたよね" to w(Triple(0, 2, "言っ"), Triple(2, 3, "て"), Triple(3, 4, "み"), Triple(4, 5, "た"), Triple(5, 6, "よ"), Triple(6, 7, "ね")),
    )
    private val ranked = listOf(c("行ってみたよね", 7), c("言ってみたよね", 7))

    private fun learnChip() {
        // チップで いって を 行って → 言って と直して確定（別の文 いってみたよ）
        UserHistoryStage.learn("いってみたよ", listOf(Seg(0, 3, "行って"), Seg(3, 6, "みたよ")), listOf(Seg(0, 3, "言って"), Seg(3, 6, "みたよ")))
    }

    @Test
    fun wordSegmentsStillFindTheLearnedChip() {
        learnChip()
        assertEquals("言ってみたよね", UserHistoryStage.rewrite(reading, ranked) { words.getValue(it.string) }?.string)
    }
}
