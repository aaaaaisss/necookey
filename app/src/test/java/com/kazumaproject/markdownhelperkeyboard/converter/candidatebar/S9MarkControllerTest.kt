package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.s9.JudgeWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** S9MarkController（IMEService から挙動を変えずに切り出した判定部分、2026-12-30）。 */
class S9MarkControllerTest {
    // 読み「きしゃがきた」: 古典 汽車|が|来た、S9 記者|が|来た
    private val input = "きしゃがきた"
    private val ours = listOf(ChipWord(0, 3, "汽車"), ChipWord(3, 4, "が"), ChipWord(4, 6, "来た"))
    private val theirs = listOf(ChipWord(0, 3, "記者"), ChipWord(3, 4, "が"), ChipWord(4, 6, "来た"))
    private val mark = AiMark(0, 3, "記者")

    @Test
    fun judgedSpansAutoAndMarksFollowTheFixedThresholds() {
        val top = AiTop(1000.0, theirs, doubleArrayOf(800.0, 100.0, 100.0))
        assertTrue(S9MarkController.judgedSpans(listOf(mark), null, ours, emptySet(), "").isEmpty())
        val judged = S9MarkController.judgedSpans(listOf(mark), listOf(JudgeWord(0, 3, 4500.0)), ours, emptySet(), "")
        assertEquals(listOf(mark to 4500.0), judged)
        // 保護区間に掛かる範囲は判定しない
        assertTrue(S9MarkController.judgedSpans(listOf(mark), listOf(JudgeWord(0, 3, 4500.0)), ours, setOf(0 to 3), "").isEmpty())
        // 自動は margin 6000 以上・直し先の差 500 以上・戻されていない
        // （4500 は印止まり。2027-01-01 実機の戻し率で線を上げた）
        assertTrue(S9MarkController.judgeAutoSpans(judged, top) { false }.isEmpty())
        assertEquals(
            setOf(0 to 3),
            S9MarkController.judgeAutoSpans(listOf(mark to 6500.0), top) { false },
        )
        assertTrue(S9MarkController.judgeAutoSpans(judged, top) { true }.isEmpty())
        val unsure = AiTop(1000.0, theirs, doubleArrayOf(499.0, 100.0, 100.0))
        assertTrue(S9MarkController.judgeAutoSpans(judged, unsure) { false }.isEmpty())
        assertTrue(S9MarkController.judgeAutoSpans(listOf(mark to 5999.0), top) { false }.isEmpty())
        // 印は 600 以上、引き継ぎ中の直しに重なる範囲には付けない
        assertEquals(listOf(mark), S9MarkController.marks(emptyList(), listOf(mark to 600.0), emptyList()) { false })
        assertTrue(S9MarkController.marks(emptyList(), listOf(mark to 599.0), emptyList()) { false }.isEmpty())
        val pin = S9MarkController.Pin(0, 3, "きしゃ", "記者")
        assertTrue(S9MarkController.marks(emptyList(), listOf(mark to 5000.0), listOf(pin)) { false }.isEmpty())
        assertTrue(S9MarkController.isRejected(input, mark, setOf("きしゃ" to "記者")))
    }

    @Test
    fun pinsAreWithdrawnRescuedAndPartitioned() {
        val pin = S9MarkController.Pin(0, 3, "きしゃ", "記者")
        // S9 の表記 = 古典の表記 ≠ 直した表記 なら取り下げ
        assertEquals(listOf(pin), S9MarkController.negatedPins(listOf(pin), ours, AiTop(0.0, ours)))
        assertTrue(S9MarkController.negatedPins(listOf(pin), ours, AiTop(0.0, theirs)).isEmpty())
        assertEquals(listOf(pin), S9MarkController.livePins(listOf(pin), input))
        assertTrue(S9MarkController.livePins(listOf(pin), "きせつ").isEmpty())
        assertEquals(listOf(pin), S9MarkController.withPin(listOf(pin.copy(surface = "帰社")), mark, input))
        // 利用者が選び直したチップに掛かる直しは外して、戻された組にする
        val part = S9MarkController.partitionPins(listOf(pin), input, listOf(0 to 3))
        assertTrue(part.live.isEmpty())
        assertEquals(listOf("きしゃ" to "記者"), part.newlyRejected)
        val keep = S9MarkController.partitionPins(listOf(pin), input, emptyList())
        assertEquals(listOf(pin), keep.live)
        assertTrue(keep.newlyRejected.isEmpty())
    }

    @Test
    fun rejectedSpansDoNotReappearInSuggestions() {
        val top = AiTop(1000.0, theirs, doubleArrayOf(800.0, 100.0, 100.0))
        val shown = S9MarkController.suggestions(
            emptyList(), emptyList(), input, ours, top, emptyList(), emptySet(),
        ) { false }
        assertEquals(listOf(mark), shown)
        val hidden = S9MarkController.suggestions(
            emptyList(), emptyList(), input, ours, top, emptyList(), emptySet(),
        ) { it.start == 0 && it.end == 3 }
        assertTrue(hidden.isEmpty())
    }
}
