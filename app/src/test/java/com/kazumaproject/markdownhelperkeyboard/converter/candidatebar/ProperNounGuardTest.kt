package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ProperNounSpans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProperNounGuardTest {
    private fun n(s: Int, y: String, t: String, l: Short, src: CandidateSource = CandidateSource.SYSTEM) =
        Node(l = l, r = l, score = 0, f = 0, tango = t, len = y.length.toShort(), yomiUsed = y, sPos = s, candidateSource = src)

    private val input = "とばにいく"
    private fun record(vararg extra: Node) {
        val nodes = listOf(n(0, "とば", "鳥羽", 1924), n(0, "とば", "賭場", 1851), n(0, "とば", "とば", 1851), n(2, "に", "に", 300), n(3, "いく", "行く", 600)) + extra
        ProperNounSpans.record(input, nodes.groupBy { it.sPos + it.len })
    }
    private val toks = listOf(listOf("賭場", "に", "行く"), listOf("鳥羽", "に", "行く"), listOf("とば", "に", "行く"))
    private val reads = listOf(listOf("とば", "に", "いく"), listOf("とば", "に", "いく"), listOf("とば", "に", "いく"))

    @Test
    fun blocksNewProperNoun() {
        record()
        assertEquals(listOf(0, 1, 2), SumireLmGate.avoidIntroducedProperNoun(input, toks, reads, listOf(1, 0, 2), null))
    }

    @Test
    fun allowsContextWordAndLatticeTop() {
        record()
        assertNull(SumireLmGate.avoidIntroducedProperNoun(input, toks, reads, listOf(1, 0, 2), isContextWord = { it == "鳥羽" }))
        assertNull(SumireLmGate.avoidIntroducedProperNoun(input, toks, reads, listOf(0, 1, 2), null))
        assertNull(SumireLmGate.avoidIntroducedProperNoun(input, toks, reads, listOf(2, 1, 0), null))
    }

    @Test
    fun userDictionaryNodeMakesItNotProperOnly() {
        record(n(0, "とば", "鳥羽", 1851, CandidateSource.USER_DICTIONARY))
        assertNull(SumireLmGate.avoidIntroducedProperNoun(input, toks, reads, listOf(1, 0, 2), null))
    }

    @Test
    fun hiraganaOnlyTokenIsNotAName() {
        val nodes = listOf(n(0, "とば", "とば", 1922), n(0, "とば", "賭場", 1851), n(2, "に", "に", 300), n(3, "いく", "行く", 600))
        ProperNounSpans.record(input, nodes.groupBy { it.sPos + it.len })
        assertNull(SumireLmGate.avoidIntroducedProperNoun(input, toks, reads, listOf(2, 0, 1), null))
    }

    @Test
    fun nakaguroSahenEntryCountsAsProperNoun() {
        val inp = "びるげいつ"
        val nodes = listOf(n(0, inp, "ビル・ゲイツ", 1841), n(0, inp, "ビルゲイツ", 1851), n(0, inp, "給料", 1841))
        ProperNounSpans.record(inp, nodes.groupBy { it.sPos + it.len })
        assertEquals(true, ProperNounSpans.isProperOnly(inp, 0, 5, "ビル・ゲイツ"))
        assertEquals(false, ProperNounSpans.isProperOnly(inp, 0, 5, "給料"))
        assertEquals(false, ProperNounSpans.isProperOnly(inp, 0, 5, "ビルゲイツ"))
    }

    @Test
    fun onlyKanaLatticeSpansAllowsKanjiToProperNoun() {
        record()
        // ラティス 1 位が漢字（賭場）の区間なら、固有名詞（鳥羽）への置き換えは持ち込みとみなさない
        assertNull(SumireLmGate.avoidIntroducedProperNoun(input, toks, reads, listOf(1, 0, 2), null, onlyKanaLatticeSpans = true))
    }

    @Test
    fun onlyKanaLatticeSpansStillBlocksKanaToProperNoun() {
        record()
        // ラティス 1 位がかな（とば）の区間なら、前のとおり鳥羽を止める
        val t = listOf(toks[2], toks[1], toks[0]); val r = listOf(reads[2], reads[1], reads[0])
        assertEquals(listOf(0, 1, 2), SumireLmGate.avoidIntroducedProperNoun(input, t, r, listOf(1, 0, 2), null, onlyKanaLatticeSpans = true))
        // 区切りが違っても、重なるラティスの語がかなだけなら止める
        val t2 = listOf(listOf("とばに", "行く"), listOf("鳥羽", "に", "行く"))
        val r2 = listOf(listOf("とばに", "いく"), listOf("とば", "に", "いく"))
        assertEquals(listOf(0, 1), SumireLmGate.avoidIntroducedProperNoun(input, t2, r2, listOf(1, 0), null, onlyKanaLatticeSpans = true))
    }
}
