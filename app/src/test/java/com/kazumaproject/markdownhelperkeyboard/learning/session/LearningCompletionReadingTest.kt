package com.kazumaproject.markdownhelperkeyboard.learning.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 本家 #1673: 補完候補は補完後の読みで覚える。 */
class LearningCompletionReadingTest {
    @Test
    fun tailCompletionUsesCompletedReading() {
        assertEquals("ありがとう", LearningFragment.completionReading("あり", 2, "ありがとう"))
    }

    @Test
    fun ordinaryCandidateKeepsTypedReading() {
        assertNull(LearningFragment.completionReading("あり", 2, "あり"))
        assertNull(LearningFragment.completionReading("あり", 2, null))
        // 読みが打った読みの続きでない（訂正など）なら補完扱いしない。
        assertNull(LearningFragment.completionReading("あり", 2, "あるがとう"))
        // 候補の長さが打った読みと違うものは別の経路で扱う。
        assertNull(LearningFragment.completionReading("あり", 5, "ありがとう"))
    }

    @Test
    fun completedReadingIsLearnedWholeNotTypedPrefix() {
        val session = ConversionLearningSession()
        val reading = LearningFragment.completionReading("あり", 2, "ありがとう")!!
        session.beginIfNeeded(reading)
        session.record(LearningFragment(reading, "ありがとう", 40_000, 1, unsplitWhole = true))
        val entries = session.finish(learnFirstCandidate = false, timestamp = 1L)
        assertEquals(listOf("ありがとう"), entries.map { it.input }.distinct())
    }
}
