package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.HomophoneHiragana
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomophoneHiraganaTest {
    private val strings = listOf("規約に則り公開", "規約に乗っ取り公開", "規約にのっとり公開", "期約に則り公開")
    private val toks = listOf(listOf("規約", "に", "則り", "公開"), listOf("規約", "に", "乗っ取り", "公開"), listOf("規約", "に", "のっとり", "公開"), listOf("期約", "に", "則り", "公開"))
    private val reads = listOf(listOf("きやく", "に", "のっとり", "こうかい"), listOf("きやく", "に", "のっとり", "こうかい"), listOf("きやく", "に", "のっとり", "こうかい"), listOf("きやく", "に", "のっとり", "こうかい"))

    @After fun reset() { HomophoneHiragana.enabled = false; HomophoneHiragana.margin = 0.25 }

    @Test
    fun offByDefault() {
        assertNull(HomophoneHiragana.apply(strings, toks, reads, doubleArrayOf(5.0, 4.9, 3.0, 1.0), listOf(0, 1, 2, 3)))
    }

    @Test
    fun promotesKanaWhenHomophoneIsClose() {
        HomophoneHiragana.enabled = true
        assertEquals(listOf(2, 0, 1, 3), HomophoneHiragana.apply(strings, toks, reads, doubleArrayOf(5.0, 4.9, 3.0, 1.0), listOf(0, 1, 2, 3)))
    }

    @Test
    fun keepsTopWhenMarginIsWideOrProtected() {
        HomophoneHiragana.enabled = true
        assertNull(HomophoneHiragana.apply(strings, toks, reads, doubleArrayOf(5.0, 4.0, 3.0, 1.0), listOf(0, 1, 2, 3)))
        assertNull(HomophoneHiragana.apply(strings, toks, reads, doubleArrayOf(5.0, 4.9, 3.0, 1.0), listOf(0, 1, 2, 3)) { it == 0 })
    }

    @Test
    fun noKanaCandidateInPoolDoesNothing() {
        HomophoneHiragana.enabled = true
        val s = strings.take(2); val t = toks.take(2); val r = reads.take(2)
        assertNull(HomophoneHiragana.apply(s, t, r, doubleArrayOf(5.0, 4.9), listOf(0, 1)))
    }
}
