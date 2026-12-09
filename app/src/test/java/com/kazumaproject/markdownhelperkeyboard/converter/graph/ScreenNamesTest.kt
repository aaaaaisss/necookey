package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenNamesTest {
    private fun seg(a: Int, b: Int, o: String) = CandidateConversionSegment(a, b, o)

    @Test
    fun extractWholeRunsWithMarkers() {
        val n = ScreenNames.extract("齋藤さんから。担当：渡邊様、髙橋部長、尾道市の向島、森さん、講演会").associate { it.surface to it.kind }
        assertEquals(ScreenNames.KIND_PERSON, n["齋藤"])
        assertEquals(ScreenNames.KIND_PERSON, n["渡邊"])
        assertEquals(ScreenNames.KIND_PERSON, n["髙橋"])
        assertEquals(ScreenNames.KIND_PLACE, n["尾道"])
        assertEquals(ScreenNames.KIND_PERSON, n["森"])
        assertEquals(ScreenNames.KIND_PLAIN, n["講演会"])
        // 地名の並びは印ごとに切る
        val p = ScreenNames.extract("広島県尾道市御調町の道の駅").associate { it.surface to it.kind }
        assertEquals(ScreenNames.KIND_PLACE, p["尾道"])
        assertEquals(ScreenNames.KIND_PLACE, p["御調"])
        // 部分文字列は取らない
        assertTrue("講演" !in n)
        // 1 字 + 1 字の敬称は普通の語（仕様・王様・彼氏）。「どの」は印にしない
        val q = ScreenNames.extract("仕様の変更、王様と彼氏、宮殿。方法どのくらい？森様と渡邊様").associate { it.surface to it.kind }
        assertTrue("仕" !in q && "王" !in q && "彼" !in q && "宮" !in q)
        assertEquals(ScreenNames.KIND_PLAIN, q["方法"])
        assertEquals(ScreenNames.KIND_PERSON, q["渡邊"])
    }

    @Test
    fun matchByComposedReadingWithRendaku() {
        // 椚(くぬぎ) + 田(た → だ は連濁で引く)
        val nodes = mapOf(
            0 to listOf(ScreenNames.Piece("椚", 3, 1851)),
            3 to listOf(ScreenNames.Piece("だ", 1, 100)),
        )
        val rendaku = mapOf(3 to listOf(ScreenNames.Piece("田", 1, 1851)))
        val ms = ScreenNames.findMatches(
            "くぬぎださん", listOf(ScreenNames.Name("椚田", ScreenNames.KIND_PERSON)),
            { nodes[it].orEmpty() }, { rendaku[it].orEmpty() },
        )
        assertEquals(listOf(0 to 4), ms.map { it.start to it.end })
    }

    @Test
    fun plainNameNeedsDictionaryNamePos() {
        val nodes = mapOf(0 to listOf(ScreenNames.Piece("講演", 4, 1842)))
        val ms = ScreenNames.findMatches("こうえん", listOf(ScreenNames.Name("講演", ScreenNames.KIND_PLAIN)), { nodes[it].orEmpty() }, { emptyList() })
        assertTrue(ms.isEmpty())
    }

    @Test
    fun selectReplacesAlignedSpanOnly() {
        val m = ScreenNames.Match(0, 4, "齋藤", ScreenNames.KIND_PERSON, true, emptySet())
        val r = ScreenNames.select("さいとうさんに", listOf(seg(0, 4, "斎藤"), seg(4, 6, "さん"), seg(6, 7, "に")), listOf(m), { false })
        assertEquals("齋藤さんに", r!!.string)
        // 敬称まで 1 語の候補は名前と敬称に分ける
        assertEquals("齋藤さんに", ScreenNames.select("さいとうさんに", listOf(seg(0, 6, "斉藤さん"), seg(6, 7, "に")), listOf(m), { false })!!.string)
        // 辞書に無い読み（組み合わせ）は手がかりが要る
        val mc = ScreenNames.Match(1, 3, "飯田", ScreenNames.KIND_PERSON, false, emptySet())
        assertNull(ScreenNames.select("いいだしが", listOf(seg(0, 1, "い"), seg(1, 3, "井田"), seg(3, 5, "しが")), listOf(mc), { false }))
        // 境目が合わない（送り仮名つきの語）・普通の語は手がかりなしでは替えない
        val mo = ScreenNames.Match(0, 4, "大森", ScreenNames.KIND_PERSON, true, setOf("大盛"))
        assertNull(ScreenNames.select("おおもりで", listOf(seg(0, 4, "大盛り"), seg(4, 5, "で")), listOf(mo), { false }))
        val my = ScreenNames.Match(0, 3, "優希", ScreenNames.KIND_PERSON, true, setOf("勇気"))
        assertNull(ScreenNames.select("ゆうきをだして", listOf(seg(0, 3, "勇気"), seg(3, 4, "を"), seg(4, 7, "出して")), listOf(my), { false }))
        assertEquals("優希さん", ScreenNames.select("ゆうきさん", listOf(seg(0, 3, "勇気"), seg(3, 5, "さん")), listOf(my), { false })!!.string)
    }
}
