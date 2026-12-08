package com.kazumaproject.markdownhelperkeyboard.converter.hybrid

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import org.junit.Assert.assertEquals
import org.junit.Test

class LearnedSpanMatcherTest {
    private fun seg(s: Int, e: Int, o: String) = CandidateConversionSegment(inputStart = s, inputEnd = e, output = o)

    // あのきかいを（あの|機械|を）
    private val reading = "あのきかいを"
    private val segs = listOf(seg(0, 2, "あの"), seg(2, 4, "機械"), seg(4, 5, "を"))

    @Test
    fun wordLevelRowProtectsTheWord() {
        val learned = setOf("きかい" to "機械")
        val r = LearnedSpanMatcher.find("あのきかを", listOf(seg(0, 2, "あの"), seg(2, 4, "機械"), seg(4, 5, "を"))) { a, b -> (a to b) in learned }
        assertEquals(emptySet<Pair<Int, Int>>(), r) // 読み きか は きかい ではない
        val r2 = LearnedSpanMatcher.find("あのきかいを", listOf(seg(0, 2, "あの"), seg(2, 5, "機械"), seg(5, 6, "を"))) { a, b -> (a to b) in learned }
        assertEquals(setOf(2 to 5), r2)
    }

    @Test
    fun bunsetsuRowProtectsItsWords() {
        val segs = listOf(seg(0, 2, "あの"), seg(2, 5, "機械"), seg(5, 6, "を"))
        val learned = setOf("きかいを" to "機械を")
        val r = LearnedSpanMatcher.find(reading, segs) { a, b -> (a to b) in learned }
        assertEquals(setOf(2 to 5, 5 to 6), r)
    }

    @Test
    fun otherSpellingDoesNotProtect() {
        val segs = listOf(seg(0, 2, "あの"), seg(2, 5, "機会"), seg(5, 6, "を"))
        val learned = setOf("きかいを" to "機械を")
        assertEquals(emptySet<Pair<Int, Int>>(), LearnedSpanMatcher.find(reading, segs) { a, b -> (a to b) in learned })
    }

    @Test
    fun runIsCappedAtMaxWords() {
        val r = "abcde"
        val segs = (0 until 5).map { seg(it, it + 1, r[it].uppercase()) }
        val learned = setOf("abcde" to "ABCDE")
        assertEquals(emptySet<Pair<Int, Int>>(), LearnedSpanMatcher.find(r, segs, maxWords = 4) { a, b -> (a to b) in learned })
        assertEquals(5, LearnedSpanMatcher.find(r, segs, maxWords = 5) { a, b -> (a to b) in learned }.size)
    }
}
