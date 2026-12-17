package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.FileTableSource
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScoreStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * 点数表 nks1（2026-12-17）: 端末の並べ替え（NkScore）が参照実装（tools/nks/nks.py ＋ rr.py の式）と一致するか。
 * 表（nks/ の中身）は NK_NKS_DIR（無ければスキップ）、見本は tools/nks/parity.tsv（big/pairs から 182 文: 読み・古典の上位 12・
 * Python の点・Python の並び）。あわせて 1 回の並べ替え（上位 12 の強制デコード）の時間を測る。
 */
class NkScoreParityTest {
    @Test
    fun noModelNoChange() {
        val saved = NkScoreStage.model
        NkScoreStage.model = null
        assertNull(NkScoreStage.apply("かんじ", listOf("漢字", "感じ"), listOf(0, 1)) { false })
        NkScoreStage.model = saved
    }

    @Test
    fun parity() {
        val dir = System.getenv("NK_NKS_DIR")?.let { File(it) }
        assumeTrue(dir != null && dir.isDirectory)
        val fixture = listOf(File("tools/nks/parity.tsv"), File("../tools/nks/parity.tsv")).first { it.isFile }
        val model = NkScore.load(FileTableSource(dir!!))!!
        TestEngineFactory.create()
        val dict = NkScoreStage.dict!!
        var rows = 0
        var orderSame = 0
        var scoreMax = 0.0
        val times = ArrayList<Long>()
        val cold = ArrayList<Long>()
        val typing = ArrayList<Long>()
        val bad = ArrayList<String>()
        repeat(3) { pass ->
            for (line in fixture.readLines(Charsets.UTF_8)) {
                val f = line.split('\t')
                val rd = f[0]
                val surfaces = f[1].split('\u001f')
                val my = f[2].split('\u001f')
                val want = f[3].split(',').map { it.toInt() }
                if (pass == 0) model.clearCaches()
                if (pass == 1) { model.clearCaches(); model.edges(rd.dropLast(1), dict) }
                val t0 = System.nanoTime()
                val got = model.rerank(rd, surfaces, surfaces.indices.toList(), dict) ?: surfaces.indices.toList()
                val dt = System.nanoTime() - t0
                if (pass == 0) {
                    rows++
                    if (got == want) orderSame++ else bad.add("$rd want=$want got=$got")
                    val e = model.edges(rd, dict)
                    for ((p, s) in surfaces.withIndex()) {
                        if (my[p] == "None") continue
                        val k = model.score(e, NkScore.normalize(s), dict)
                        val d = if (k == null) Double.POSITIVE_INFINITY else abs(k - my[p].toDouble())
                        if (d > scoreMax) scoreMax = d
                        if (d > 1e-4) bad.add("$rd $s py=${my[p]} kt=$k")
                    }
                    cold.add(dt)
                } else if (pass == 1) typing.add(dt) else times.add(dt)
            }
        }
        fun st(t: ArrayList<Long>): String { t.sort(); return "mean=%.3f p50=%.3f p95=%.3f".format(t.average() / 1e6, t[t.size / 2] / 1e6, t[(t.size * 95) / 100] / 1e6) }
        println("nks parity: rows=$rows order_same=$orderSame max_score_diff=$scoreMax")
        println("nks rerank_ms cold(all caches cleared): ${st(cold)} | typing(dict cache from previous keystroke, LM cold): ${st(typing)} | warm: ${st(times)}")
        bad.take(20).forEach { println("nks diff: $it") }
        assertEquals(rows, orderSame)
        assertTrue("score diff $scoreMax", scoreMax <= 1e-4)
    }
}
