package com.kazumaproject.markdownhelperkeyboard.converter.hybrid

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridChunkSelectorTest {
    private fun segs(reading: String, vararg ws: Pair<String, String>): List<CandidateConversionSegment> {
        var p = 0
        return ws.map { (r, s) -> CandidateConversionSegment(p, p + r.length, s).also { p += r.length } }
            .also { check(p == reading.length) }
    }

    private fun path(cost: Double, reading: String, vararg ws: Pair<String, String>): ScoredPath {
        var p = 0
        return ScoredPath(cost, ws.map { (r, s) -> p += r.length; ScoredPath.Seg(p, s) }).also { check(p == reading.length) }
    }

    private val rd = "けんちょうにいった"
    private val classical = segs(rd, "けんちょう" to "堅調", "に" to "に", "いっ" to "行っ", "た" to "た")
    private val good = segs(rd, "けんちょう" to "県庁", "に" to "に", "いっ" to "行っ", "た" to "た")
    private val pool = listOf(HybridChunkSelector.PoolEntry(10000, classical), HybridChunkSelector.PoolEntry(11154, good))
    private val s9 = listOf(
        path(-5000.0, rd, "けんちょう" to "県庁", "に" to "に", "いっ" to "行っ", "た" to "た"),
        path(-2300.0, rd, "けんちょう" to "堅調", "に" to "に", "いっ" to "行っ", "た" to "た"),
    )

    @Test
    fun replacesChunkWhenS9IsSureAndClassicalCanSayIt() {
        val r = HybridChunkSelector.select(rd, classical, pool, s9, 2000.0)!!
        assertEquals("県庁に行った", r.string)
        assertEquals(listOf(HybridChunkSelector.Replaced(0, 5, "堅調", "県庁")), r.replaced)
        assertEquals(4, r.segments.size)
    }

    @Test
    fun keepsClassicalWhenS9IsNotSureEnough() {
        assertNull(HybridChunkSelector.select(rd, classical, pool, s9, 3000.0))
    }

    @Test
    fun keepsClassicalWhenPoolCannotSayIt() {
        assertNull(HybridChunkSelector.select(rd, classical, pool.take(1), s9, 2000.0))
        assertNull(HybridChunkSelector.select(rd, classical, pool, s9, 2000.0, HybridChunkSelector.Config(classicalSlack = 1000)))
    }

    @Test
    fun protectedWordsStay() {
        assertNull(HybridChunkSelector.select(rd, classical, pool, s9, 2000.0, protect = { it == "堅調" }))
    }

    @Test
    fun learnedSpansStay() {
        // 利用者が 堅調 を選び直して覚えさせた（学習辞書の けんちょう→堅調）なら、S9 が強く嫌っても替えない
        assertNull(
            HybridChunkSelector.select(rd, classical, pool, s9, 2000.0, protectSpan = { s, e, w -> s == 0 && e == 5 && w == "堅調" }),
        )
        // 学習が別の区間の語なら替える
        assertEquals(
            "県庁に行った",
            HybridChunkSelector.select(rd, classical, pool, s9, 2000.0, protectSpan = { s, _, w -> s == 6 && w == "行っ" })!!.string,
        )
    }

    @Test
    fun vetoRestoresKanjiTurnedIntoHiragana() {
        val sure = listOf(
            ScoredPath(-9000.0, listOf(ScoredPath.Seg(4, "会議"), ScoredPath.Seg(8, "始まる"))),
            ScoredPath(-6000.0, listOf(ScoredPath.Seg(4, "会議"), ScoredPath.Seg(8, "はじまる"))),
        )
        // 並べ替えが 始まる → はじまる: S9 がラティスをはっきり選ぶので戻す
        assertTrue(HybridChunkSelector.agreesWithLattice("会議始まる", sure, rerankTop = "会議はじまる"))
        // カタカナ → ひらがな（ソラン→そらん）は並べ替えの歯止めなので戻さない
        val kata = listOf(ScoredPath(-9000.0, listOf(ScoredPath.Seg(3, "ソラン"))), ScoredPath(-6000.0, listOf(ScoredPath.Seg(3, "そらん"))))
        assertFalse(HybridChunkSelector.agreesWithLattice("ソラン", kata, rerankTop = "そらん"))
        // S9 が迷っていれば戻さない
        val unsure = listOf(sure[0], ScoredPath(-8500.0, sure[1].segments))
        assertFalse(HybridChunkSelector.agreesWithLattice("会議始まる", unsure, rerankTop = "会議はじまる"))
    }

    @Test
    fun restoresSureKanjiPiecesOfKanaRepair() {
        val r = "のうちほんとうの"
        val top = segs(r, "のうちほんとう" to "のうちほんとう", "の" to "の")
        val lat = segs(r, "のうち" to "農地", "ほんとう" to "本当", "の" to "の")
        val s9 = listOf(
            path(-9000.0, r, "の" to "の", "うち" to "うち", "ほんとう" to "本当", "の" to "の"),
            path(-8000.0, r, "のうち" to "農地", "ほんとう" to "本当", "の" to "の"),
        )
        // 本当 はどの経路にもある（確か）→ 戻す。農地 は S9 の 1 位に無い → かなのまま
        assertEquals("のうち本当の", HybridChunkSelector.restoreKanaRepair(r, top, lat, s9)!!.string)
        // 確かさが足りなければ戻さない
        val unsure = listOf(s9[0], path(-8500.0, r, "のうち" to "のうち", "ほんとう" to "ほんとう", "の" to "の"))
        assertNull(HybridChunkSelector.restoreKanaRepair(r, top, lat, unsure))
        // かなの区間がラティスの 1 語だけ（会議はじまる）は修復ではないので触らない
        val r2 = "かいぎはじまる"
        assertNull(
            HybridChunkSelector.restoreKanaRepair(
                r2, segs(r2, "かいぎ" to "会議", "はじまる" to "はじまる"), segs(r2, "かいぎ" to "会議", "はじまる" to "始まる"),
                listOf(path(-9000.0, r2, "かいぎ" to "会議", "はじまる" to "始まる")),
            ),
        )
    }

    @Test
    fun styleOnlyDifferencesAreIgnored() {
        assertTrue(HybridChunkSelector.styleOnly("何", "なに"))
        assertTrue(HybridChunkSelector.styleOnly("かった", "カッタ"))
        assertFalse(HybridChunkSelector.styleOnly("機械", "機会"))
        assertTrue(HybridChunkSelector.katakanaToHiraganaOnly("ドンドン", "どんどん"))
        assertFalse(HybridChunkSelector.katakanaToHiraganaOnly("カウカ", "買うか"))
        assertFalse(HybridChunkSelector.katakanaToHiraganaOnly("どんどん", "ドンドン"))
        assertTrue(HybridChunkSelector.numberFormatOnly("八月", "8月"))
        assertFalse(HybridChunkSelector.numberFormatOnly("誤字", "5時"))
    }
    @Test
    fun crossingSegmentationStays() {
        // きのうはいたくつがない: 古典 昨日|は|はいた… ではなく いた|靴|が、S9 痛く|つが（区切りが交差）→ 替えない
        val r2 = "きのうはいたくつがない"
        val c = segs(r2, "きのう" to "昨日", "は" to "は", "いた" to "いた", "くつ" to "靴", "が" to "が", "ない" to "ない")
        val o = segs(r2, "きのう" to "昨日", "は" to "は", "いたく" to "痛く", "つが" to "つが", "ない" to "ない")
        val p = listOf(HybridChunkSelector.PoolEntry(20000, c), HybridChunkSelector.PoolEntry(21000, o))
        val s = listOf(path(-5000.0, r2, "きのう" to "昨日", "は" to "は", "いたく" to "痛く", "つが" to "つが", "ない" to "ない"))
        assertNull(HybridChunkSelector.select(r2, c, p, s, 2000.0))
        // 片方が細かくしただけ（折れ行く／俺|行く）は替えてよい
        val r3 = "おれいく"
        val c3 = segs(r3, "おれいく" to "折れ行く")
        val o3 = segs(r3, "おれ" to "俺", "いく" to "行く")
        val p3 = listOf(HybridChunkSelector.PoolEntry(10000, c3), HybridChunkSelector.PoolEntry(13000, o3))
        val s3 = listOf(path(-5000.0, r3, "おれ" to "俺", "いく" to "行く"))
        assertEquals("俺行く", HybridChunkSelector.select(r3, c3, p3, s3, 2000.0)!!.string)
    }
}
