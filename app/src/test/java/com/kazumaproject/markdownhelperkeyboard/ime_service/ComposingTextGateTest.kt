package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposingTextGateTest {
    private var clock = 0L
    private val gate = ComposingTextGate<String> { clock }

    @Test
    fun finalIsTheOnlyWriteEvenWhenSlow() {
        gate.arm("きょうは", "今日は(base)", protectMs = 0)
        // 期限は無い: どれだけ遅くても待ち続ける（ラティスの 1 位を先に書かない）
        clock = 5_000
        assertTrue(gate.isWaiting("きょうは"))
        assertEquals(0L, gate.offerFinal("きょうは", "今日は"))
        gate.close("きょうは")
        assertNull(gate.release("きょうは"))
        assertFalse(gate.isWaiting())
    }

    @Test
    fun staleKeystrokeIsDropped() {
        gate.arm("か", "base1", protectMs = 0)
        gate.arm("かき", "base2", protectMs = 0)
        assertTrue(gate.isWaiting("かき"))
        assertFalse(gate.isWaiting("か"))
        assertEquals(0L, gate.offerFinal("か", "x"))
        assertNull(gate.release("か"))
        assertEquals("base2", gate.release("かき"))
    }

    @Test
    fun flushReturnsFinalIfReadyElseBaseAndNeverStale() {
        gate.arm("かき", "base", protectMs = 0)
        assertEquals("かき" to "base", gate.flush())
        assertNull(gate.flush())

        gate.arm("かき", "base", protectMs = 50)
        gate.offerFinal("かき", "final")
        assertEquals("かき" to "final", gate.flush())

        gate.arm("かき", "base", protectMs = 0)
        gate.clear()
        assertNull(gate.flush())
    }

    @Test
    fun protectDelayIsReportedBeforeWriting() {
        gate.arm("かき", "base", protectMs = 120)
        clock = 30
        assertEquals(90L, gate.offerFinal("かき", "final"))
        assertEquals(90L, gate.remainingProtect("かき"))
        assertEquals(0L, gate.remainingProtect("ちがう"))
        clock = 200
        assertEquals(0L, gate.remainingProtect("かき"))
    }

    @Test
    fun releaseWritesBaseWhenRerankEndsWithoutWriting() {
        gate.arm("かき", "base", protectMs = 0)
        clock = 20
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
}
