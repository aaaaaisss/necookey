package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class TopicCueTest {
    // 2 次元だけ使う小さな表: 曲・アルバム・ライブ は軸 0、極・磁石 は軸 1、南極 は軸 1 寄り
    private val words = listOf("曲", "アルバム", "ライブ", "極", "磁石", "南極", "何曲")
    private fun row(a: Int, b: Int) = ByteArray(TopicCue.DIM).also { it[0] = a.toByte(); it[1] = b.toByte() }

    @Before
    fun setUp() {
        val v = listOf(row(127, 0), row(120, 10), row(110, 20), row(0, 127), row(10, 120), row(20, 110), row(127, 0)).reduce { a, b -> a + b }
        TopicCue.load(words.joinToString("\n").byteInputStream(), v.inputStream())
        TopicCue.weight = 6.0; TopicCue.margin = 0.5
    }

    @After
    fun tearDown() { TopicCue.data = null }

    private val rd = listOf("なんきょく", "ある", "の")

    @Test
    fun promotesKanjiCandidateNearTheContextTopic() {
        val sc = doubleArrayOf(1.0, 0.0)
        val k = TopicCue.promote(listOf(listOf("南極", "ある", "の"), listOf("何曲", "ある", "の")), listOf(rd, rd), sc, "ライブのアルバム", null)
        assertEquals(1, k)
        assertTrue(sc[1] > sc[0])
    }

    @Test
    fun noContextNoChange() {
        val sc = doubleArrayOf(1.0, 0.0)
        assertEquals(-1, TopicCue.promote(listOf(listOf("南極", "ある", "の"), listOf("何曲", "ある", "の")), listOf(rd, rd), sc, "", null))
    }

    @Test
    fun keepsTopWhenItsWordIsInTheContext() {
        val sc = doubleArrayOf(1.0, 0.0)
        assertEquals(-1, TopicCue.promote(listOf(listOf("南極", "ある", "の"), listOf("何曲", "ある", "の")), listOf(rd, rd), sc, "南極のアルバム", null))
    }

    @Test
    fun ignoresKanaAndProtectedCandidates() {
        val sc = doubleArrayOf(1.0, 0.0, -0.1)
        val toks = listOf(listOf("南極", "ある", "の"), listOf("なんきょく", "ある", "の"), listOf("何曲", "ある", "の"))
        assertEquals(-1, TopicCue.promote(toks, listOf(rd, rd, rd), sc, "ライブのアルバム", null) { it == 2 })
    }

    @Test
    fun coreNeedsKanjiOnBothSides() {
        assertTrue(TopicCue.core("過程", "課程"))
        assertFalse(TopicCue.core("盛りだくさん", "盛り沢山"))
    }
}
