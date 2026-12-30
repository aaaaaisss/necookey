package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposingTextGateTest {
    private val gate = ComposingTextGate<String>()

    @Test
    fun finalIsTheOnlyWriteEvenWhenSlow() {
        gate.arm("きょうは", "今日は(base)")
        // 期限は無い: 並べ替えが終わるまで待ち続け（ラティスの 1 位を先に書かない）、
        // 終わったら保護遅延なしで最終 1 位だけを書ける。
        assertTrue(gate.isWaiting("きょうは"))
        gate.offerFinal("きょうは", "今日は")
        gate.close("きょうは")
        assertNull(gate.release("きょうは"))
        assertFalse(gate.isWaiting())
    }

    @Test
    fun staleKeystrokeIsDropped() {
        gate.arm("か", "base1")
        gate.arm("かき", "base2")
        assertTrue(gate.isWaiting("かき"))
        assertFalse(gate.isWaiting("か"))
        gate.offerFinal("か", "x") // 古い読みの最終結果は覚えない
        assertNull(gate.release("か"))
        assertEquals("base2", gate.release("かき"))
    }

    @Test
    fun flushReturnsFinalIfReadyElseBaseAndNeverStale() {
        gate.arm("かき", "base")
        assertEquals("かき" to "base", gate.flush())
        assertNull(gate.flush())

        gate.arm("かき", "base")
        gate.offerFinal("かき", "final")
        assertEquals("かき" to "final", gate.flush())

        gate.arm("かき", "base")
        gate.clear()
        assertNull(gate.flush())
    }

    @Test
    fun readingChangeDropsOldFinalWithoutAnyDelay() {
        // トグル等で読みが変わったら、古い読みの最終結果は即座に捨てられ、
        // 新しい読みの最終結果は待たずに書ける（保護遅延の代替は読み照合）。
        gate.arm("か", "base1")
        gate.arm("き", "base2")
        gate.offerFinal("か", "stale")
        assertNull(gate.release("か"))
        gate.offerFinal("き", "final2")
        assertEquals("き" to "final2", gate.flush())
    }

    @Test
    fun releaseWritesBaseWhenRerankEndsWithoutWriting() {
        gate.arm("かき", "base")
        assertNull(gate.release("ちがう"))
        assertEquals("base", gate.release("かき"))
        assertFalse(gate.isWaiting())
    }

    @Test
    fun heldCandidateUiPublishesOnceAndDropsStale() {
        val ui = HeldCandidateUi<String>()
        ui.hold("か", "bar1")
        ui.hold("かき", "bar2")
        assertNull(ui.take("か")) // 古い打鍵の結果は出さない
        assertTrue(ui.isHolding("かき"))
        assertEquals("bar2", ui.take("かき"))
        assertNull(ui.take("かき")) // 1 回だけ

        ui.hold("かき", "bar3")
        ui.drop("かき") // 最終結果を出した: ラティスの結果は捨てる
        assertNull(ui.take("かき"))
    }

    /** 本家 #1642: 打ち切られた前の読みの結果は、次の読みがその続きのときだけ 1 回出す。 */
    @Test
    fun interruptedResultIsTakenOnceWhenNextContinuesReading() {
        val gate = ComposingTextGate<String>()
        gate.arm("きょう", "今日")
        gate.offerFinal("きょう", "京")
        assertEquals("きょう" to "京", gate.takeInterrupted("きょうは"))
        assertNull(gate.takeInterrupted("きょうは"))
        assertNull(gate.flush())
    }

    @Test
    fun interruptedResultIsNotTakenForUnrelatedOrShorterReading() {
        val gate = ComposingTextGate<String>()
        gate.arm("きょう", "今日")
        assertNull(gate.takeInterrupted("きょ"))
        assertNull(gate.takeInterrupted("きょう"))
        assertNull(gate.takeInterrupted("あした"))
        // 古いものは次の arm で捨てられる。
        gate.arm("きょ", "虚")
        assertNull(gate.takeInterrupted("あしたは"))
        assertEquals("きょ" to "虚", gate.takeInterrupted("きょう"))
    }
}
