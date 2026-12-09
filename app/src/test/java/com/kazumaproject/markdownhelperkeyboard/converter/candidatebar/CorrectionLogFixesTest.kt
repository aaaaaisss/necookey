package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.graph.SystemDictionaryErrata
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2026-12-09 訂正ログ由来の修正（変な読みの歯止め・語幹の学習）。 */
class CorrectionLogFixesTest {
    @After
    fun tearDown() {
        SystemDictionaryErrata.oddPenalty = 0
        SystemDictionaryErrata.loadOdd("".byteInputStream())
    }

    @Test
    fun oddReadingIntroducedByRerankerIsRejected() {
        SystemDictionaryErrata.loadOdd("すなお\t木\nかざり\t文\n".byteInputStream())
        SystemDictionaryErrata.oddPenalty = 3000
        val tokens = listOf(listOf("素直", "！"), listOf("木", "！"), listOf("すなお", "！"))
        val readings = listOf(listOf("すなお", "！"), listOf("すなお", "！"), listOf("すなお", "！"))
        // 並べ替えの 1 位が 木（すなお）→ 持ち込まない最上位（ここでは 2 = すなお！ が先なのでそれ）
        assertEquals(listOf(2, 1, 0), SumireLmGate.avoidIntroducedOddReading(tokens, readings, listOf(1, 2, 0)))
        assertEquals(listOf(0, 1, 2), SumireLmGate.avoidIntroducedOddReading(tokens, readings, listOf(1, 0, 2)))
        // ラティス 1 位にもともとある変な読みの語は咎めない
        assertNull(SumireLmGate.avoidIntroducedOddReading(listOf(listOf("木"), listOf("木")), listOf(listOf("すなお"), listOf("すなお")), listOf(1, 0)))
        // 表が無ければ何もしない
        SystemDictionaryErrata.oddPenalty = 0
        assertNull(SumireLmGate.avoidIntroducedOddReading(tokens, readings, listOf(1, 2, 0)))
    }
}
