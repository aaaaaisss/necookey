package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZeroQuerySuccessorPolicyTest {

    private fun learned(reading: String, output: String, count: Int = 1, lastUsedAt: Long = System.currentTimeMillis()) =
        NextWordEntity(
            context = "ありがとう", reading = reading, output = output,
            usageCount = count, lastUsedAt = lastUsedAt,
        )

    @Test
    fun learnedSuccessorsComeFirstThenParticles() {
        val plan = ZeroQuerySuccessorPolicy.plan(
            leftContext = "ありがとう",
            learned = listOf(learned("ございます", "ございます"), learned("ね", "ね")),
        )
        assertEquals("ございます", plan[0].surface)
        assertTrue(plan[0].learned)
        assertEquals("ね", plan[1].surface)
        // 助詞の定番が後ろに続き、重複しない。
        assertTrue(plan.drop(2).any { it.surface == "は" && !it.learned })
        assertEquals(plan.size, plan.map { it.surface }.distinct().size)
    }

    @Test
    fun noSuccessorAtSentenceStartOrAfterSentenceEnd() {
        assertTrue(ZeroQuerySuccessorPolicy.plan("", emptyList()).isEmpty())
        assertTrue(ZeroQuerySuccessorPolicy.plan("終わった。", emptyList()).isEmpty())
        assertTrue(ZeroQuerySuccessorPolicy.plan("終わった ", emptyList()).isEmpty())
        assertTrue(ZeroQuerySuccessorPolicy.plan("一行目\n", emptyList()).isEmpty())
    }

    @Test
    fun fallbackParticlesShowWithoutLearning() {
        val plan = ZeroQuerySuccessorPolicy.plan("学校", emptyList())
        assertEquals(listOf("は", "が", "を"), plan.take(3).map { it.surface })
    }

    @Test
    fun afterParticleOnlySentenceFinalFallback() {
        val plan = ZeroQuerySuccessorPolicy.plan("学校は", emptyList())
        assertEquals(listOf("ね", "よ", "か", "、", "。"), plan.take(5).map { it.surface })
    }

    @Test
    fun frequentRecentAndPartnerNotationRankFirst() {
        val now = System.currentTimeMillis()
        val bank = ExpressionBank.fromTexts(listOf("ね"), ExpressionSource.PARTNER, now = now)
        val plan = ZeroQuerySuccessorPolicy.plan(
            leftContext = "ありがとう",
            learned = listOf(
                learned("ございます", "ございます", count = 1, lastUsedAt = now - 6L * 86_400_000L),
                learned("ね", "ね", count = 1, lastUsedAt = now),
            ),
            expressionBank = bank,
            now = now,
        )
        // 相手が「ね」と書いていて直近でも使った方が、古い1回だけの定型より上。
        assertEquals("ね", plan[0].surface)
    }

    @Test
    fun echoOfJustCommittedTextIsDropped() {
        val plan = ZeroQuerySuccessorPolicy.plan(
            leftContext = "ありがとうございます",
            learned = listOf(learned("ございます", "ございます")),
        )
        assertTrue(plan.none { it.surface == "ございます" })
    }
}
