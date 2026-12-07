package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 速度（評価のみ、2026-12-06）: NK_SPEED_IN（probe 形式）の読みを設定ごとに変換し、1 文あたりの時間を NK_SPEED_OUT に書く。
 * 設定は NK_SPEED_CONFIGS（GoldPathProbeTest の NK_PCONFIGS と同じ書き方）。
 */
class ConversionSpeedLearnTest {
    @Test
    fun speed() {
        val inPath = System.getenv("NK_SPEED_IN"); val outPath = System.getenv("NK_SPEED_OUT")
        assumeTrue(!inPath.isNullOrBlank() && !outPath.isNullOrBlank())
        val readings = File(inPath!!).readLines().mapNotNull { it.split('\t').getOrNull(3)?.takeIf { r -> r.isNotBlank() } }
        val out = File(outPath!!).bufferedWriter()
        val dc = DeviceConfigConversion(useNgram = true, utDict = System.getenv("NK_UTDICT") != "0")
        val engine = dc.newEngine()
        for (cfg in System.getenv("NK_SPEED_CONFIGS")!!.split(';').filter { it.isNotBlank() }) {
            ConversionKnobs.reset()
            val t0 = System.nanoTime()
            cfg.substringAfter(':', "").split(',').filter { '=' in it }.forEach { ConversionKnobs.set(it.substringBefore('='), it.substringAfter('=')) }
            LatticeLmCost.table = (ConversionKnobs.lmPath ?: System.getenv("NK_LATTICE_COST"))?.takeIf { it.isNotBlank() }?.let { p -> File(p).inputStream().use { LatticeLmCost.load(it) } }
            val loadMs = (System.nanoTime() - t0) / 1e6
            for (r in readings.take(60)) runBlocking { dc.conversion(engine, r) }
            val times = ArrayList<Double>()
            repeat(3) { for (r in readings) { val s = System.nanoTime(); runBlocking { dc.conversion(engine, r) }; times.add((System.nanoTime() - s) / 1e6) } }
            times.sort()
            out.write("${cfg.substringBefore(':')}\tn=${times.size}\tmean=${"%.3f".format(times.average())}ms\tp50=${"%.3f".format(times[times.size / 2])}\tp95=${"%.3f".format(times[times.size * 95 / 100])}\tload=${"%.0f".format(loadMs)}ms\n")
            out.flush()
        }
        out.close()
        ConversionKnobs.reset(); LatticeLmCost.table = null
    }
}
