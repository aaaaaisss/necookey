package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
import com.kazumaproject.markdownhelperkeyboard.zeroquery.PackedZeroQueryNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.zeroquery.ZeroQueryNgramEntry
import com.kazumaproject.markdownhelperkeyboard.zeroquery.ZeroQueryNgramKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 本家 #1629 ZQNG: 学習した後続語の後・定番の前に入る。 */
class ZeroQueryNgramSuccessorTest {
    private val table = mapOf(
        "ありがとう" to listOf(
            ZeroQueryNgramEntry("ござい", 50, ZeroQueryNgramKind.Bigram),
            ZeroQueryNgramEntry("ございます", 90, ZeroQueryNgramKind.Bigram),
        ),
        "どうもありがとう" to listOf(ZeroQueryNgramEntry("ございました", 80, ZeroQueryNgramKind.Trigram)),
    )
    private val lookup: (String) -> List<ZeroQueryNgramEntry> = { table[it].orEmpty() }

    @Test
    fun ngramGoesAfterLearnedAndBeforeParticles() {
        val learned = NextWordEntity(
            context = "ありがとう", reading = "ね", output = "ね",
            usageCount = 1, lastUsedAt = System.currentTimeMillis(),
        )
        val plan = ZeroQuerySuccessorPolicy.plan("ありがとう", listOf(learned), ngram = lookup)
        assertEquals(listOf("ね", "ございます", "ござい"), plan.take(3).map { it.surface })
        assertTrue(plan[0].learned)
        assertFalse(plan[1].learned)
        assertTrue(plan[1].ngram && plan[2].ngram && !plan[0].ngram)
        assertTrue(plan.drop(3).none { it.ngram })
        assertTrue(plan.drop(3).any { it.surface == "は" })
        assertEquals(plan.size, plan.map { it.surface }.distinct().size)
    }

    @Test
    fun longestContextKeyWins() {
        assertEquals(listOf("ございました"), ZeroQuerySuccessorPolicy.ngramSuccessors("どうもありがとう", lookup))
        assertTrue(ZeroQuerySuccessorPolicy.plan("終わった。", emptyList(), ngram = lookup).isEmpty())
    }

    @Test
    fun bundledDictionaryLoads() {
        val file = File("src/main/assets/mozc/zero_query/zero_query_ngram.dat")
        val dict = PackedZeroQueryNgramDictionary.read(file.readBytes())
        assertFalse(dict.isEmpty)
        val keys = listOf("ありがとう", "今日", "私", "の", "は", "です")
        assertTrue(keys.any { dict.lookup(it).isNotEmpty() })
    }
}
