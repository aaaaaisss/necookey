package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.zip.CRC32

class DiscRerankTest {
    private fun slot(s: String): Int { val c = CRC32(); c.update(s.toByteArray(Charsets.UTF_8)); return (c.value and 0xFFFFF).toInt() }

    @Before
    fun setUp() {
        val w = ByteArray(1 shl 20)
        w[slot("r\u0001かんじ\u0001感じ")] = 100   // 100 × 0.03 = 3.0
        w[slot("r\u0001かんじ\u0001かんじ")] = 100
        w[slot("r\u0001かん\u0001缶")] = 100
        DiscRerank.load(w.inputStream(), "bits\t20\nscale\t0.03\n".byteInputStream())
        DiscRerank.margin = 2.0; DiscRerank.enabled = true
    }

    @After
    fun tearDown() { DiscRerank.weights = null; DiscRerank.latMargin = 2.0 }

    private val rd = listOf("かんじ", "が")

    @Test
    fun promotesSameSegmentationWithClearMargin() {
        // 漢字の数が同じ（かな化しない）入れ替え: 1 位 感じが → 漢字が（1 位以上の漢字数でないと替えない規則に合わせた例）
        DiscRerank.weights!!.put(slot("r\u0001かんじ\u0001漢字"), 100)
        DiscRerank.weights!!.put(slot("r\u0001かんじ\u0001感じ"), 0)
        val o = DiscRerank.apply(listOf("感じが", "漢字が"), listOf(listOf("感じ", "が"), listOf("漢字", "が")), listOf(rd, rd), doubleArrayOf(1.0, 0.5), listOf(0, 1))
        assertEquals(listOf(1, 0), o)
    }

    @Test
    fun keepsTopWhenMarginTooSmall() {
        DiscRerank.margin = 3.5
        assertNull(DiscRerank.apply(listOf("漢字が", "感じが"), listOf(listOf("漢字", "が"), listOf("感じ", "が")), listOf(rd, rd), doubleArrayOf(1.0, 0.5), listOf(0, 1)))
    }

    @Test
    fun neverMakesKanaOrChangesSegmentation() {
        // かな化（漢字の数が減る）は替えない
        assertNull(DiscRerank.apply(listOf("漢字が", "かんじが"), listOf(listOf("漢字", "が"), listOf("かんじ", "が")), listOf(rd, rd), doubleArrayOf(1.0, 0.5), listOf(0, 1)))
        // 区切りが違う候補は替えない
        val r2 = listOf("かん", "じが")
        assertNull(DiscRerank.apply(listOf("漢字が", "缶じが"), listOf(listOf("漢字", "が"), listOf("缶", "じが")), listOf(rd, r2), doubleArrayOf(1.0, 0.5), listOf(0, 1)))
    }

    @Test
    fun keepsLatticeTopOnlyWithHighConfidence() {
        // pool 0（ラティス 1 位）= 感じが、並べ替え 1 位 = 漢字が（点 1.0 対 0.5）。素性差 3.0 → logit = 0.4343×(−0.5)+1.068×3.0−0.3729×(−1)+0.0159 = 3.37 > 2
        val surf = listOf("感じが", "漢字が"); val toks = listOf(listOf("感じ", "が"), listOf("漢字", "が"))
        assertEquals(listOf(0, 1), DiscRerank.keepLattice(surf, toks, listOf(rd, rd), doubleArrayOf(0.5, 1.0), listOf(1, 0)))
        // 点差が大きいと戻さない: 0.4343×(−4)+3.204+0.373+0.016 = 1.86
        assertNull(DiscRerank.keepLattice(surf, toks, listOf(rd, rd), doubleArrayOf(0.5, 4.5), listOf(1, 0)))
        // 並べ替え 1 位が点の 1 位でない（歯止めが替えた）・ラティス 1 位のまま・NaN では何もしない
        assertNull(DiscRerank.keepLattice(surf, toks, listOf(rd, rd), doubleArrayOf(1.5, 1.0), listOf(1, 0)))
        assertNull(DiscRerank.keepLattice(surf, toks, listOf(rd, rd), doubleArrayOf(1.5, 1.0), listOf(0, 1)))
        DiscRerank.latMargin = Double.NaN
        assertNull(DiscRerank.keepLattice(surf, toks, listOf(rd, rd), doubleArrayOf(0.5, 1.0), listOf(1, 0)))
    }

    @Test
    fun skipsWhenGuardChangedTop() {
        assertNull(DiscRerank.apply(listOf("漢字が", "感じが"), listOf(listOf("漢字", "が"), listOf("感じ", "が")), listOf(rd, rd), doubleArrayOf(1.0, 0.5), listOf(1, 0)))
    }

    @Test
    fun speed() {
        val n = 17
        val toks = List(n) { i -> List(10) { "語$i$it" } }
        val rds = List(n) { List(10) { "ごご" } }
        val surf = toks.map { it.joinToString("") }
        val sc = DoubleArray(n) { -it.toDouble() }
        val ord = (0 until n).toList()
        repeat(200) { DiscRerank.apply(surf, toks, rds, sc, ord) }
        val t0 = System.nanoTime(); val k = 2000
        repeat(k) { DiscRerank.apply(surf, toks, rds, sc, ord) }
        println("DiscRerank.apply 17 候補×10 語: %.1f µs/回".format((System.nanoTime() - t0) / 1000.0 / k))
    }

    @Test
    fun tableReadOnceGivesSameResultAndSurvivesRelease() {
        // 呼ぶ側が渡した表と、既定（weights を読む）とで結果が同じ（提案 R5）
        DiscRerank.weights!!.put(slot("r\u0001かんじ\u0001漢字"), 100)
        DiscRerank.weights!!.put(slot("r\u0001かんじ\u0001感じ"), 0)
        val sf = listOf("感じが", "漢字が"); val tk = listOf(listOf("感じ", "が"), listOf("漢字", "が")); val rs = listOf(rd, rd)
        val table = DiscRerank.weights
        val a = DiscRerank.apply(sf, tk, rs, doubleArrayOf(1.0, 0.5), listOf(0, 1))
        val b = DiscRerank.apply(sf, tk, rs, doubleArrayOf(1.0, 0.5), listOf(0, 1), table)
        assertEquals(a, b)
        val k1 = DiscRerank.keepLattice(sf, tk, rs, doubleArrayOf(0.5, 1.0), listOf(1, 0))
        val k2 = DiscRerank.keepLattice(sf, tk, rs, doubleArrayOf(0.5, 1.0), listOf(1, 0), table)
        assertEquals(k1, k2)
        // 途中で表が手放されても、渡した表で同じ答え
        DiscRerank.weights = null
        assertEquals(a, DiscRerank.apply(sf, tk, rs, doubleArrayOf(1.0, 0.5), listOf(0, 1), table))
        assertNull(DiscRerank.apply(sf, tk, rs, doubleArrayOf(1.0, 0.5), listOf(0, 1)))
    }
}
