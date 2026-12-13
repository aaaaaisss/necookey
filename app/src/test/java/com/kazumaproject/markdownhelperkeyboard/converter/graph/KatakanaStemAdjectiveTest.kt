package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.graph.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KatakanaStemAdjectiveTest {
    private fun node(yomi: String, tango: String, cost: Int, l: Short = 2425) =
        Node(l = l, r = l, score = cost, f = cost, g = cost, tango = tango, len = yomi.length.toShort(), yomiUsed = yomi, sPos = 0)

    @Test
    fun katakanaStemForm() {
        assertTrue(KatakanaStemAdjective.isKatakanaStem("キモい", "きもい"))
        assertTrue(KatakanaStemAdjective.isKatakanaStem("キモかっ", "きもかっ"))
        assertFalse(KatakanaStemAdjective.isKatakanaStem("キモイ", "きもい"))
        assertFalse(KatakanaStemAdjective.isKatakanaStem("きもい", "きもい"))
        assertFalse(KatakanaStemAdjective.isKatakanaStem("肝い", "きもい"))
    }

    @Test
    fun demotedBehindHiraganaTwinUnlessInContext() {
        val kata = node("きもい", "キモい", 3504)
        val hira = node("きもい", "きもい", 4308)
        val g = mutableMapOf(3 to mutableListOf(kata, hira))
        KatakanaStemAdjective.apply(g, 0, 3) { false }
        assertEquals(4308 + KatakanaStemAdjective.margin, kata.score)
        assertEquals(4308, hira.score)
        // 双子が無ければ・文脈にあれば動かさない
        val only = node("うざい", "ウザい", 3890)
        KatakanaStemAdjective.apply(mutableMapOf(3 to mutableListOf(only)), 0, 3) { false }
        assertEquals(3890, only.score)
        val k2 = node("きもい", "キモい", 3504)
        KatakanaStemAdjective.apply(mutableMapOf(3 to mutableListOf(k2, node("きもい", "きもい", 4308))), 0, 3) { it == "キモ" }
        assertEquals(3504, k2.score)
    }
}
