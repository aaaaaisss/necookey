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
    fun kanaAfterKanjiCompoundOnlyWhenEnabled() {
        // 既定（無効）では学校いった の いった は拾わない（現行挙動）
        assertFalse("いった" in ContextLexicon.hiraganaWordsOf("学校いった？"))
        val on = { s: String -> ContextLexicon.hiraganaWordsOf(s, includeAfterKanjiCompound = true) }
        assertTrue("いった" in on("学校いった？"))
        assertTrue("いった" in on("学校いったから帰る"))
        assertTrue("ねむい" in on("昨日ねむい"))
        assertTrue("おわった" in on("宿題おわった？"))
        assertTrue("ありがとう" in on("先生ありがとう"))
        // 送り仮名・助動詞・接尾辞は拾わない（2次チェックの切り分け）
        assertTrue(on("見ている人が多い").isEmpty()) // 漢字1字+ている
        assertFalse("しかった" in on("料理美味しかった"))
        assertFalse("しく" in on("料理美味しくできた"))
        assertFalse("しました" in on("勉強しました"))
        assertFalse("した" in on("勉強した"))
        assertFalse("らしい" in on("先生らしい"))
        assertFalse("かも" in on("学校かも"))
        assertFalse("ばかり" in on("先生ばかり"))
        assertFalse("ください" in on("こちらをご覧ください"))
        // 人名＋敬称＋助詞の断片は拾わない
        assertFalse("さんが" in on("田中さんが来た"))
        assertFalse("さんの" in on("田中さんの本"))
        assertFalse("さんから" in on("田中さんから聞いた"))
    }

    private fun partnerLex(partner: String) = ContextLexicon.build(
        1, Long.MAX_VALUE, emptyMap(), partnerTexts = listOf(partner),
    )

    @Test
    fun partnerKanaTwoCharVerbAlignsInflectedForms() {
        // 相手「後でもちつく」→ 自分「ついたら見せて」: 2字の つく は従来の画面ひらがな
        // （3字以上・完全一致）では拾えず、活用形 ついた/つい にも当たらなかった。
        val l = partnerLex("後でもちつく")
        assertEquals(ContextLexicon.B_SCREEN, l.nodeBonus("つく"))
        assertEquals(ContextLexicon.B_SCREEN, l.nodeBonus("ついた"))
        assertEquals(ContextLexicon.B_SCREEN, l.nodeBonus("つい"))
        assertEquals(ContextLexicon.B_SCREEN, l.wordBonus("ついた"))
        // 学習上書き判定（preferContextOverLearned）では相手かなだけでは数えない
        assertEquals(0, l.wordBonus("ついた", includePartnerKana = false))
        // 漢字側・相手文に無い語・機能語には付かない（全部かな化にしない）
        assertEquals(0, l.nodeBonus("着いた"))
        assertEquals(0, l.nodeBonus("みせて"))
        assertEquals(0, l.nodeBonus("たら"))
        assertEquals(0, l.nodeBonus("つ"))
    }

    @Test
    fun partnerKanaExtractionRespectsWordBoundaries() {
        // つくえ（机）の つく、かぞく の ぞく は語の途中なので拾わない
        assertEquals(0, partnerLex("つくえが大きい").nodeBonus("つく"))
        assertEquals(0, partnerLex("かぞくが来る").nodeBonus("ぞく"))
        assertEquals(ContextLexicon.B_SCREEN, partnerLex("かぞくが来る").nodeBonus("かぞく"))
        // 助詞の前で終わる2字名詞は拾う（あめがふる → あめ）
        assertEquals(ContextLexicon.B_SCREEN, partnerLex("あめがふる").nodeBonus("あめ"))
        // 相手が活用形で書いたら辞書形側にも効く（学校いった → いく）
        val l = partnerLex("学校いった？")
        assertEquals(ContextLexicon.B_SCREEN, l.nodeBonus("いった"))
        assertEquals(ContextLexicon.B_SCREEN, l.nodeBonus("いく"))
        // 語の途中（いったい）では拾わない
        assertEquals(0, partnerLex("いったい何なの").nodeBonus("いった"))
        assertEquals(0, partnerLex("いったい何なの").nodeBonus("いく"))
    }

    @Test
    fun partnerKanaDoesNotFireWithoutPartnerTexts() {
        // 画面全体（話者不明）のひらがなだけでは2字・活用違いの同調は発火しない。
        // 自分の文だけの画面・相手判定が弱い画面では partnerTexts が空になる前提。
        val screenOnly = lex("後でもちつく")
        assertEquals(0, screenOnly.nodeBonus("ついた"))
        assertEquals(0, screenOnly.nodeBonus("つく"))
        assertTrue(partnerLex("後でもちつく").let { !it.isEmpty })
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
