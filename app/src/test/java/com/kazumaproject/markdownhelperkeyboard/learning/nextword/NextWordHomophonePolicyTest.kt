package com.kazumaproject.markdownhelperkeyboard.learning.nextword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextWordHomophonePolicyTest {
    private val now = 10L * 86_400_000L
    private data class C(val s: String, val len: Int)
    private val conv = listOf(C("次期", 2), C("時期", 2), C("じき", 2), C("次", 1))
    private fun nw(ctx: String, r: String, o: String, n: Int = 1, age: Long = 0L) = NextWordEntity(ctx, r, o, n, now - age)
    private fun pick(words: List<NextWordEntity>, top: String? = null) =
        NextWordHomophonePolicy.pick("じき", conv, { it.s }, { it.len }, words, now, top)?.s

    @Test fun promotesHomophoneLearnedAfterContext() {
        assertEquals("じき", pick(listOf(nw("もう", "じき", "じき"))))
        assertEquals("時期", pick(listOf(nw("今の", "じき", "時期", n = 3))))
    }

    @Test fun keepsWhenAlreadyTopOrMissingOrShortContext() {
        assertNull(pick(listOf(nw("社長の", "じき", "次期"))))
        assertNull(pick(listOf(nw("もう", "じき", "直"))))
        assertNull(pick(listOf(nw("は", "じき", "時期"))))
        assertNull(pick(listOf(nw("もう", "じきに", "じきに"))))
        // 表示中の 1 位（並べ替え後）がもう同じなら替えない
        assertNull(pick(listOf(nw("もう", "じき", "じき")), top = "じき"))
    }

    @Test fun weakOrTiedEntriesDoNothing() {
        // 1 回だけで 6 日前（減衰後 0.25）
        assertNull(pick(listOf(nw("もう", "じき", "じき", age = 6L * 86_400_000L))))
        // 同じ強さで 2 つ → 迷うので替えない
        assertNull(pick(listOf(nw("もう", "じき", "じき"), nw("もう", "じき", "時期"))))
    }
}
