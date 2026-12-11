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
    fun finalBeforeDeadlineIsTheOnlyWrite() {
        val gen = gate.arm("きょうは", "今日は(base)", protectMs = 0)
        assertTrue(gate.isWaiting("きょうは"))
        clock = 40
        assertEquals(0L, gate.offerFinal("きょうは", "今日は"))
        gate.close("きょうは")
        // 期限が後から来ても何も書かない（入力欄は 1 回だけ変わる）
        clock = 100
        assertNull(gate.onDeadline(gen))
        assertNull(gate.release("きょうは"))
        assertFalse(gate.isWaiting())
    }

    @Test
    fun deadlineWritesBaseThenFinalIsNotGated() {
        val gen = gate.arm("きょうは", "base", protectMs = 0)
        clock = 100
        assertEquals("base", gate.onDeadline(gen))
        // 期限の後の最終 1 位: 門は閉じているのですぐ書く（差し替えは 1 回だけ）
        assertEquals(0L, gate.offerFinal("きょうは", "final"))
        assertFalse(gate.isWaiting())
    }

    @Test
    fun deadlinePrefersAnOfferedFinal() {
        val gen = gate.arm("かき", "base", protectMs = 120)
        clock = 30
        assertEquals(90L, gate.offerFinal("かき", "final"))
        clock = 120
        assertEquals("final", gate.onDeadline(gen))
    }

    @Test
    fun staleDeadlineFromAnEarlierKeystrokeIsIgnored() {
        val old = gate.arm("か", "base1", protectMs = 0)
        gate.arm("かき", "base2", protectMs = 0)
        assertNull(gate.onDeadline(old))
        assertTrue(gate.isWaiting("かき"))
        assertFalse(gate.isWaiting("か"))
        assertEquals(0L, gate.offerFinal("か", "x"))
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
    fun releaseWaitsForProtectDelay() {
        val gen = gate.arm("かき", "base", protectMs = 120)
        clock = 50
        assertNull(gate.release("かき"))
        assertTrue(gate.isWaiting("かき"))
        clock = 120
        assertEquals("base", gate.onDeadline(gen))
    }

    @Test
    fun releaseWritesBaseWhenRerankEndsWithoutWriting() {
        gate.arm("かき", "base", protectMs = 0)
        clock = 20
        assertNull(gate.release("ちがう"))
        assertEquals("base", gate.release("かき"))
        assertFalse(gate.isWaiting())
    }
}
