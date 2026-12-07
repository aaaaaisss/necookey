package com.kazumaproject.markdownhelperkeyboard.converter.hybrid

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPairSelectorTest {
    private fun segs(vararg ws: Pair<String, String>): List<CandidateConversionSegment> {
        var p = 0
        return ws.map { (r, s) -> CandidateConversionSegment(p, p + r.length, s).also { p += r.length } }
    }

    private fun path(cost: Double, vararg ws: Pair<String, String>): ScoredPath {
        var p = 0
        return ScoredPath(cost, ws.map { (r, s) -> p += r.length; ScoredPath.Seg(p, s) })
    }

    private fun lex(screen: String) = ContextLexicon.build(
        1L, Long.MAX_VALUE, mapOf(ContextLexicon.LAYER_SCREEN to screen),
        screenSingles = ContextLexicon.isolatedSinglesOf(screen),
    )

    private val park = segs("こうえん" to "公園", "に" to "に", "いく" to "行く")
    private val talk = segs("こうえん" to "講演", "に" to "に", "いく" to "行く")
    private val pool = listOf(HybridChunkSelector.PoolEntry(10000, park), HybridChunkSelector.PoolEntry(10326, talk))
    private val s9 = listOf(
        path(-9000.0, "こうえん" to "公園", "に" to "に", "いく" to "行く"),
        path(-7800.0, "こうえん" to "講演", "に" to "に", "いく" to "行く"),
    )

    @Test
    fun screenWordReplacesItsHomophone() {
        val l = lex("明日の講演、何時から？")
        val r = ScreenPairSelector.select(park, 10000, pool, { t, p -> l.pairToken(t, p) }, s9)!!
        assertEquals("講演に行く", r.string)
        assertEquals(listOf(ScreenPairSelector.Replaced(0, 4, "公園", "講演")), r.replaced)
    }

    @Test
    fun unrelatedScreenDoesNothing() {
        val l = lex("了解、また連絡するね。明日の会議の資料、確認しておいてください。")
        assertNull(ScreenPairSelector.select(park, 10000, pool, { t, p -> l.pairToken(t, p) }, s9))
    }

    @Test
    fun otherConverterVetoesImplausibleWord() {
        // S9 が 講演 を 3000 以上嫌う（講演で遊ぼう）なら替えない
        val l = lex("明日の講演、何時から？")
        val far = listOf(s9[0], path(-5000.0, "こうえん" to "講演", "に" to "に", "いく" to "行く"))
        assertNull(ScreenPairSelector.select(park, 10000, pool, { t, p -> l.pairToken(t, p) }, far))
        // プールで遠すぎても替えない
        val farPool = listOf(pool[0], HybridChunkSelector.PoolEntry(14000, talk))
        assertNull(ScreenPairSelector.select(park, 10000, farPool, { t, p -> l.pairToken(t, p) }, s9))
    }

    @Test
    fun singleKanjiWithNumber() {
        val l = lex("端末で集めた41文を評価しました")
        assertTrue(l.pairToken("文", "41"))
        assertFalse(l.pairToken("文", ""))
        val l2 = lex("3時に集合ね")
        assertFalse(l2.pairToken("時", "")) // 3時 の 時 は 字/時 に効かせない
        assertTrue(l2.pairToken("3時"))
        val l3 = lex("新しい版で直したよ。前の版と比べて")
        assertTrue(l3.pairToken("版"))
        assertFalse(l3.pairToken("新")) // 新しい の 新 は送り仮名つき
    }

    @Test
    fun hiraganaAndProtectedStay() {
        val l = lex("明日の講演、何時から？")
        val kana = segs("こうえん" to "こうえん", "に" to "に", "いく" to "行く")
        assertNull(ScreenPairSelector.select(kana, null, pool, { t, p -> l.pairToken(t, p) }, s9))
        assertNull(ScreenPairSelector.select(park, 10000, pool, { t, p -> l.pairToken(t, p) }, s9, protect = { s, _, _ -> s == 0 }))
    }
}
