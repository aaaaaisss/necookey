package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** S9 への相手文配線（2026-12-29）: 相手本文だけを入力欄左文脈の前に置き、ゲートを文脈で分ける。 */
class S9ContextFeedingTest {

    private fun snap(
        text: String,
        side: ScreenSide = ScreenSide.PARTNER,
        role: ScreenRole = ScreenRole.MESSAGE,
        confidence: Double = 0.9,
        order: Int = 0,
    ) = ScreenNodeSnapshot(
        text = text, role = role, side = side,
        clickable = false, editable = false, focused = false,
        left = 0, top = order * 100, right = 500, bottom = order * 100 + 80,
        capturedAt = 0L, order = order,
        sideConfidence = confidence,
    )

    private fun build(
        editorLeft: String = "",
        snapshots: List<ScreenNodeSnapshot> = emptyList(),
        partnerEnabled: Boolean = true,
        gateEnabled: Boolean = false,
    ) = S9ContextFeeding.build(editorLeft, snapshots, partnerEnabled, gateEnabled)

    @Test
    fun partnerTextGoesBeforeEditorLeft() {
        val f = build(
            editorLeft = "その後",
            snapshots = listOf(snap("治療した？", order = 1)),
        )
        assertEquals("治療した？その後", f.leftContext)
        assertEquals(S9ContextFeeding.Strength.STRONG_PARTNER, f.strength)
        assertEquals(1, f.partnerMessages)
        assertTrue(f.hasContext)
    }

    @Test
    fun partnerTextIsAtTailWhenEditorEmpty() {
        val f = build(snapshots = listOf(snap("学校いった？", order = 1)))
        assertEquals("学校いった？", f.leftContext)
    }

    @Test
    fun selfUiLabelWeakAndUnknownAreExcluded() {
        val f = build(
            editorLeft = "うん",
            snapshots = listOf(
                snap("自分の文です。", side = ScreenSide.SELF, order = 1),
                snap("送信", role = ScreenRole.UI, order = 2),
                snap("相手の名前", role = ScreenRole.LABEL, order = 3),
                snap("弱い相手判定の文。", confidence = 0.6, order = 4),
                snap("引用か不明の文。", side = ScreenSide.UNKNOWN, confidence = 0.0, order = 5),
                snap("本物の相手文。", order = 6),
            ),
        )
        assertEquals("本物の相手文。うん", f.leftContext)
        assertEquals(1, f.partnerMessages)
    }

    @Test
    fun disabledKeepsEditorLeftOnly() {
        val editor = "あ".repeat(100)
        val f = build(
            editorLeft = editor,
            snapshots = listOf(snap("相手文。", order = 1)),
            partnerEnabled = false,
        )
        // 既定オフでは従来どおり入力欄左文脈だけ（S9Engine の takeLast(80) 相当）。
        assertEquals(editor.takeLast(80), f.leftContext)
        assertEquals(S9ContextFeeding.Strength.EDITOR_ONLY, f.strength)
        assertEquals(0, f.partnerMessages)
    }

    @Test
    fun recentPartnerMessagesInOrderUpToThree() {
        val snaps = (1..5).map { snap("相手文$it。", order = it) }
        val f = build(snapshots = snaps)
        assertEquals("相手文3。相手文4。相手文5。", f.leftContext)
        assertEquals(3, f.partnerMessages)
    }

    @Test
    fun duplicatesAndEditorCopyAreDropped() {
        val f = build(
            editorLeft = "返事の下書き",
            snapshots = listOf(
                snap("同じ文。", order = 1),
                snap("同じ文。", order = 2),
                snap("返事の下書き", order = 3),
            ),
        )
        assertEquals("同じ文。返事の下書き", f.leftContext)
        assertEquals(1, f.partnerMessages)
    }

    @Test
    fun budgetKeepsEditorTailAndNewestPartnerTail() {
        val editor = "え".repeat(60)
        val partner = "あ".repeat(50) + "治療の話。"
        val f = build(editorLeft = editor, snapshots = listOf(snap(partner, order = 1)))
        assertTrue(f.leftContext.length <= S9ContextFeeding.MAX_LEFT_CHARS)
        // 入力欄左文脈は末尾に確保分が残り、相手文は末尾側（返信に近い側）が残る。
        assertTrue(f.leftContext.endsWith("え".repeat(S9ContextFeeding.EDITOR_RESERVE_CHARS)))
        assertTrue(f.leftContext.contains("治療の話。"))
        assertEquals(S9ContextFeeding.Strength.STRONG_PARTNER, f.strength)
    }

    @Test
    fun whitespaceCollapsedAndSeparatorInserted() {
        val f = build(
            editorLeft = "その後",
            snapshots = listOf(snap("治療\nした", order = 1)),
        )
        assertEquals("治療 した。その後", f.leftContext)
    }

    @Test
    fun gateSplitByStrength() {
        val strong = build(
            snapshots = listOf(snap("相手文。", order = 1)),
            gateEnabled = true,
        )
        assertEquals(S9ContextFeeding.STRONG_MIN_MARGIN, strong.minMargin, 0.0)

        val editorOnly = build(editorLeft = "左文脈", gateEnabled = true)
        assertEquals(S9ContextFeeding.Strength.EDITOR_ONLY, editorOnly.strength)
        assertEquals(S9ContextFeeding.STRONG_MIN_MARGIN, editorOnly.minMargin, 0.0)

        val none = build(gateEnabled = true)
        assertEquals(S9ContextFeeding.Strength.NONE, none.strength)
        assertEquals(S9ContextFeeding.NO_CONTEXT_MIN_MARGIN, none.minMargin, 0.0)
        assertFalse(none.hasContext)
        assertEquals("", none.leftContext)
    }

    @Test
    fun gateOffKeepsDefaultMargin() {
        val strong = build(snapshots = listOf(snap("相手文。", order = 1)))
        assertEquals(AiMarks.DEFAULT_MIN_MARGIN, strong.minMargin, 0.0)
        val none = build()
        assertEquals(AiMarks.DEFAULT_MIN_MARGIN, none.minMargin, 0.0)
    }

    @Test
    fun weakPartnerOnlyCountsAsNoContext() {
        val f = build(
            snapshots = listOf(snap("弱い相手文。", confidence = 0.5, order = 1)),
            gateEnabled = true,
        )
        assertEquals(S9ContextFeeding.Strength.NONE, f.strength)
        assertEquals("", f.leftContext)
        assertEquals(S9ContextFeeding.NO_CONTEXT_MIN_MARGIN, f.minMargin, 0.0)
    }
}
