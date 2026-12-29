package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenContextTest {
    @After
    fun tearDown() = ScreenContextStore.clear()

    @Test
    fun commitCacheIsPerAppAndExpires() {
        ScreenContextStore.recordCommit("chat", "山口県庁に行った", 0L)
        val b = ScreenContextStore.snapshot("chat", 1000L)!!
        assertEquals(ScreenContextBonus.W_COMMIT, b.tokenBonus("県庁"), 1e-9)
        assertEquals(0.0, b.tokenBonus("県長"), 1e-9)
        // 別アプリでは他アプリの確定語として弱く効く（2026-11-07）
        assertEquals(ScreenContextBonus.W_OTHER_COMMIT, ScreenContextStore.snapshot("mail", 1000L)!!.tokenBonus("県庁"), 1e-9)
        assertNull(ScreenContextStore.snapshot("chat", ScreenContextStore.COMMIT_TTL_MS + 1))
    }

    @Test
    fun singleCharAndKanaTokensGetNoBonus() {
        ScreenContextStore.recordEditor("a", "今日は草が生えた", "", 0L)
        val b = ScreenContextStore.snapshot("a", 0L)!!
        assertEquals(0.0, b.tokenBonus("日"), 1e-9) // くさ→日 を画面の 今日 で押さない
        assertEquals(0.0, b.tokenBonus("草"), 1e-9)
        assertEquals(0.0, b.tokenBonus("は"), 1e-9)
        assertEquals(ScreenContextBonus.W_EDITOR, b.tokenBonus("今日"), 1e-9)
    }

    @Test
    fun screenLayerExpiresQuickly() {
        ScreenContextStore.onKeyboardShown("a")
        ScreenContextStore.recordScreen("a", listOf("県庁前のバス停", "ok"), 0L)
        assertEquals(ScreenContextBonus.W_SCREEN, ScreenContextStore.snapshot("a", 0L)!!.tokenBonus("県庁"), 1e-9)
        assertNull(ScreenContextStore.snapshot("a", ScreenContextStore.SCREEN_TTL_MS + 1))
    }

    @Test
    fun bonusOnlyForCloseTopCandidatesAndCapped() {
        val b = ScreenContextBonus(editor = "", commits = "県庁 県庁所在地", screen = "")
        val tokens = listOf(listOf("県長", "に"), listOf("県庁", "に"), listOf("剣頂", "に"), listOf("県庁", "所在地", "に"))
        val add = b.bonuses(tokens, doubleArrayOf(2.0, 1.8, 1.7, -5.0))
        assertEquals(0.0, add[0], 1e-9)
        assertEquals(ScreenContextBonus.W_COMMIT, add[1], 1e-9)
        assertEquals(0.0, add[2], 1e-9)
        assertEquals(0.0, add[3], 1e-9) // 1 位から遠い候補は押さない
        val capped = b.bonuses(listOf(listOf("県庁", "県庁所在地"), listOf("けんちょう")), doubleArrayOf(1.0, 1.0))
        assertEquals(ScreenContextBonus.CAP, capped[0], 1e-9)
    }

    @Test
    fun gateUsesBonusToKeepTopicConsistency() {
        // コストだけのモデル（SumireLmGateTest と同じ合成表）: 県長 が僅差で 1 位 → 直前に確定した 県庁 が勝つ
        val reranker = SumireLmGateTest().syntheticReranker()
        val input = "けんちょうに"
        fun c(s: String, cost: Int) = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(s, 1, input.length.toUByte(), cost)
        val segs = mapOf(
            "県長に" to listOf(com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment(0, 5, "県長"), com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment(5, 6, "に")),
            "県庁に" to listOf(com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment(0, 5, "県庁"), com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment(5, 6, "に")),
        )
        val list = listOf(c("県長に", 1000), c("県庁に", 1300))
        assertEquals("県長に", SumireLmGate.rerank(reranker, input, "", list, { segs.getValue(it.string) })!!.top.string)
        ScreenContextStore.recordCommit("chat", "山口県庁", 0L)
        val bonus = ScreenContextStore.snapshot("chat", 0L)
        assertEquals("県庁に", SumireLmGate.rerank(reranker, input, "", list, { segs.getValue(it.string) }, contextBonus = bonus)!!.top.string)
        // 大差なら押さない（未知の漢字を無理に出さない）
        val far = listOf(c("県長に", 1000), c("県庁に", 4000))
        assertEquals("県長に", SumireLmGate.rerank(reranker, input, "", far, { segs.getValue(it.string) }, contextBonus = bonus)!!.top.string)
        assertTrue(true)
    }

    @Test
    fun screenKeepsOnlyWordsAndOnlyWhileKeyboardVisible() {
        ScreenContextStore.clear()
        ScreenContextStore.onKeyboardHidden()
        ScreenContextStore.recordScreen("a", listOf("県庁前のバス停"), 0L)
        assertNull(ScreenContextStore.snapshot("a", 0L)) // キーボードが出ていない
        ScreenContextStore.onKeyboardShown("a")
        ScreenContextStore.recordScreen("a", listOf("今日は県庁前のバス停で、パスワード1234を見た"), 0L)
        assertEquals(listOf("県庁前", "バス停", "パスワード"), ScreenContextStore.extractWords("今日は県庁前のバス停で、パスワード1234を見た").filter { !it.endsWith(ScreenContextStore.STEM_MARK) && !it.endsWith(ScreenContextStore.SINGLE_MARK) }.drop(1))
        assertEquals(4, ScreenContextStore.stats(0L).screenWords) // 今日・県庁前・バス停・パスワード
        val snap = ScreenContextStore.snapshot("a", 0L)!!
        assertEquals(ScreenContextBonus.W_SCREEN, snap.tokenBonus("見た"), 1e-9) // 活用する語は漢字の部分で（見た・見る）
        assertEquals(0.0, snap.tokenBonus("見"), 1e-9)
        assertEquals(ScreenContextBonus.W_SCREEN, snap.tokenBonus("県庁"), 1e-9)
        ScreenContextStore.onKeyboardHidden()
        assertNull(ScreenContextStore.snapshot("a", 0L)) // 隠れたら捨てる
    }

    @Test
    fun staleScreenRequestsRefreshFromStructuredAndLexiconPaths() {
        // キーボード開きっぱなしで新着が来たとき: 構造化画面・表現バンクの取得でも
        // 古ければ読み直しを頼み、依頼は最小間隔で絞る（2026-12-29）。
        var requests = 0
        ScreenContextStore.captureRequester = { requests++ }
        try {
            ScreenContextStore.onKeyboardShown("a", now = 0L)
            assertEquals(1, requests) // 出た瞬間の読み取り
            ScreenContextStore.recordScreen("a", listOf("県庁前のバス停"), 0L)
            // 新しいうちは頼まない
            ScreenContextStore.structuredScreen("a", 1000L)
            assertEquals(1, requests)
            // 古くなったら構造化画面の取得で頼む（従来はこの経路で頼んでいなかった）
            ScreenContextStore.structuredScreen("a", 2000L)
            assertEquals(2, requests)
            // 最小間隔の中では連打しない（読み取りが失敗し続ける画面でも）
            ScreenContextStore.expressionBank("a", 2500L)
            ScreenContextStore.lexicon("a", 2900L)
            assertEquals(2, requests)
            // 間隔を過ぎてまだ古ければ変換（lexicon）でも頼む
            ScreenContextStore.lexicon("a", 3100L)
            assertEquals(3, requests)
            // 読み直しが入れば新しい扱いに戻る
            ScreenContextStore.recordScreen("a", listOf("県庁前のバス停"), 3100L)
            ScreenContextStore.structuredScreen("a", 4000L)
            assertEquals(3, requests)
            // 別アプリの取得では頼まない（読むのは入力中のアプリだけ）
            ScreenContextStore.structuredScreen("b", 10000L)
            assertEquals(3, requests)
        } finally {
            ScreenContextStore.captureRequester = null
            ScreenContextStore.onKeyboardHidden()
        }
    }

    @Test
    fun inflectedWordsMatchByKanjiStem() {
        // 2026-11-07 端末: 画面に 溜める があっても ためる・たまんない が 溜 にならなかった
        val b = ScreenContextBonus(editor = "", commits = "", screen = ScreenContextStore.extractWords("それを使って溜めとくっていう").joinToString("\n"))
        assertEquals(ScreenContextBonus.W_SCREEN, b.tokenBonus("溜める"), 1e-9)
        assertEquals(ScreenContextBonus.W_SCREEN, b.tokenBonus("溜まん"), 1e-9)
        assertEquals(ScreenContextBonus.W_SCREEN, b.tokenBonus("使い"), 1e-9)
        assertEquals(0.0, b.tokenBonus("貯める"), 1e-9)
        assertEquals(0.0, b.tokenBonus("溜"), 1e-9) // 漢字だけの 1 字は数えない
        val e = ScreenContextBonus(editor = "ちゃんと寝れた？", commits = "", screen = "")
        assertEquals(ScreenContextBonus.W_EDITOR, e.tokenBonus("寝れた"), 1e-9)
        assertEquals(ScreenContextBonus.W_EDITOR, e.tokenBonus("寝る"), 1e-9)
        assertEquals(0.0, e.tokenBonus("練れた"), 1e-9)
    }

    @Test
    fun partnerKanaAlignmentOnlyFromConfidentPartner() {
        // 相手かな表記同調（2026-12-29）: 相手「後でもちつく」→ 自分「ついた」に加点。
        // 自分の文・確信の弱い相手判定・入力欄では発火しない。
        fun snap(text: String, side: ScreenSide, confidence: Double, role: ScreenRole = ScreenRole.MESSAGE) =
            ScreenNodeSnapshot(
                text = text, role = role, side = side,
                clickable = false, editable = false, focused = false,
                left = 0, top = 0, right = 500, bottom = 80,
                capturedAt = 0L, order = 0, sideConfidence = confidence,
            )
        try {
            ScreenContextStore.onKeyboardShown("a", now = 0L)
            // 自分の文だけ
            ScreenContextStore.recordStructuredScreen("a", listOf(snap("後でもちつく", ScreenSide.SELF, 0.9)), 0L)
            assertEquals(0, ScreenContextStore.lexicon("a", 0L)?.nodeBonus("ついた") ?: 0)
            // 相手判定が弱い
            ScreenContextStore.recordStructuredScreen("a", listOf(snap("後でもちつく", ScreenSide.PARTNER, 0.5)), 100L)
            assertEquals(0, ScreenContextStore.lexicon("a", 100L)?.nodeBonus("ついた") ?: 0)
            // 入力欄（自分の下書き）は相手判定でも材料にしない
            ScreenContextStore.recordStructuredScreen(
                "a", listOf(snap("後でもちつく", ScreenSide.PARTNER, 0.9, ScreenRole.EDITOR)), 200L,
            )
            assertEquals(0, ScreenContextStore.lexicon("a", 200L)?.nodeBonus("ついた") ?: 0)
            // 確信の高い相手で発火する
            ScreenContextStore.recordStructuredScreen("a", listOf(snap("後でもちつく", ScreenSide.PARTNER, 0.9)), 300L)
            val lex = ScreenContextStore.lexicon("a", 300L)!!
            assertEquals(
                com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon.B_SCREEN,
                lex.nodeBonus("ついた"),
            )
            // 期限切れでは発火しない
            assertEquals(
                0,
                ScreenContextStore.lexicon("a", 300L + ScreenContextStore.SCREEN_TTL_MS + 1)
                    ?.nodeBonus("ついた") ?: 0,
            )
        } finally {
            ScreenContextStore.onKeyboardHidden()
        }
    }
}
