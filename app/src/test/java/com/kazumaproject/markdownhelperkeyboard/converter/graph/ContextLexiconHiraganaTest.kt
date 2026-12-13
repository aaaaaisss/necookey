package com.kazumaproject.markdownhelperkeyboard.converter.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextLexiconHiraganaTest {
    private fun lex(screen: String) = ContextLexicon.build(
        1, Long.MAX_VALUE, mapOf(ContextLexicon.LAYER_SCREEN to screen),
        screenHiragana = ContextLexicon.hiraganaWordsOf(screen),
    )

    @Test
    fun picksHiraganaWordsAtWordBoundaries() {
        assertTrue("ねむい" in ContextLexicon.hiraganaWordsOf("今日まじでねむい。早く寝たい"))
        assertTrue("かわいい" in ContextLexicon.hiraganaWordsOf("それめっちゃかわいいね！"))
        assertTrue("やさしい" in ContextLexicon.hiraganaWordsOf("いつもやさしいね"))
        assertTrue("たのしみ" in ContextLexicon.hiraganaWordsOf("来週の旅行ほんとにたのしみ"))
    }

    @Test
    fun skipsOkuriganaFunctionWordsAndInnerFragments() {
        // 送り仮名・助動詞（漢字の直後の並び）
        assertTrue(ContextLexicon.hiraganaWordsOf("見ている人が多い").isEmpty())
        // 機能語
        assertFalse("ください" in ContextLexicon.hiraganaWordsOf("こちらをご覧ください"))
        // 語の中の 1 字の助詞では区切らない（おもしろい の しろい、はしって の しって）
        assertFalse("しろい" in ContextLexicon.hiraganaWordsOf("まじでおもしろい"))
        assertFalse("しってきた" in ContextLexicon.hiraganaWordsOf("まじではしってきた"))
        // 2 字の語は入れない
        assertFalse(ContextLexicon.hiraganaWordsOf("あめがふってきたね").any { it.length < ContextLexicon.MIN_HIRAGANA })
    }

    @Test
    fun hiraganaNodeGetsSameBonusAsKanjiWordAndKanjiUnchanged() {
        val l = lex("今日まじでねむい")
        assertEquals(ContextLexicon.B_SCREEN, l.nodeBonus("ねむい"))
        assertEquals(ContextLexicon.B_SCREEN, l.wordBonus("ねむい"))
        assertEquals(0, l.nodeBonus("眠い"))
        val k = lex("今日は眠い")
        assertEquals(0, k.nodeBonus("ねむい"))
        assertEquals(ContextLexicon.B_SCREEN / 2, k.nodeBonus("眠い"))
    }
}
