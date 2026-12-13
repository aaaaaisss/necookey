package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * lean-1211: 1 打鍵の 3 回の問い合わせ（予測 n=4・変換 n=8・並べ替えプール n=50）で同じ入力のグラフと前向き DP を
 * 再利用しても結果が変わらないことの確認（NK_LEAN_SETS=a.tsv,b.tsv、4 列目が読み）。オン/オフで全出力を比べる。
 * NK_LEAN_OUT に差分と時間を書く。差が 1 件でもあれば失敗。
 */
class LeanShareEquivTest {
    @Test
    fun sameInputReuseIsIdentical() {
        val sets = System.getenv("NK_LEAN_SETS")?.takeIf { it.isNotBlank() }
        assumeTrue(sets != null)
        val out = File(System.getenv("NK_LEAN_OUT") ?: "/tmp/lean_equiv.txt")
        val readings = sets!!.split(',').flatMap { f ->
            File(f).readLines().filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull { it.split('\t').getOrNull(3)?.trim()?.takeIf { r -> r.isNotEmpty() } }
        }
        val dc = DeviceConfigConversion()
        LatticeLmCost.table = DeviceConfigConversion.latticeTableFile()?.inputStream()?.use { LatticeLmCost.load(it) }
        println("lattice table: ${LatticeLmCost.table != null}, readings: ${readings.size}")
        val engine = dc.newEngine()

        fun ser(r: BunsetsuCandidateResult, segs: Map<String, List<CandidateConversionSegment>>): String =
            r.candidates.joinToString(";") { "${it.string}|${it.type}|${it.score}|${it.leftId}|${it.rightId}|${it.length}" } +
                " #" + r.splitPatterns + " #" + r.splitPatternByCandidateString.toSortedMap() + " #" +
                segs.toSortedMap().entries.joinToString { "${it.key}=${it.value.joinToString { s -> "${s.inputStart}-${s.inputEnd}:${s.output}" }}" }

        fun pred(e: KanaKanjiEngine, s: String): String = runBlocking {
            val segs = LinkedHashMap<String, List<CandidateConversionSegment>>()
            ser(e.getCandidatesWithBunsetsuSeparation(
                input = s, n = 4, mozcUtPersonName = false, mozcUTPlaces = false, mozcUTWiki = false,
                mozcUTNeologd = false, mozcUTWeb = false, userDictionaryRepository = dc.userDict, learnRepository = null,
                beamWidth = 20, predictionConfig = PredictionConfig(), candidateSegmentCollector = segs,
            ), segs)
        }
        fun conv(e: KanaKanjiEngine, s: String, n: Int): Pair<String, BunsetsuCandidateResult> = runBlocking {
            val segs = LinkedHashMap<String, List<CandidateConversionSegment>>()
            val r = dc.conversion(e, s, n = n, segs = segs)
            ser(r, segs) to r
        }
        fun runAll(on: Boolean, record: Boolean): Pair<List<String>, Long> {
            GraphBuilder.sameInputReuseEnabled = on
            FindPath.sameBuildForwardDpReuseEnabled = on
            val res = ArrayList<String>()
            val t0 = System.nanoTime()
            for (r in readings) {
                if (r.length > 1) pred(engine, r.dropLast(1))
                val p = pred(engine, r)
                val c = conv(engine, r, 8).first
                val q = conv(engine, r, 50).first
                if (record) { res += "P\t$r\t$p"; res += "C\t$r\t$c"; res += "Q\t$r\t$q" }
            }
            return res to (System.nanoTime() - t0)
        }
        // NK_LEAN_DUMP=path: 既定のノブのまま 1 回だけ回し、全出力（＋固有名詞区間の記録）を書いて終わる。
        // 版どうしの比較（変更前後で diff）に使う（lean-1213）。
        System.getenv("NK_LEAN_DUMP")?.takeIf { it.isNotBlank() }?.let { dumpPath ->
            val spansField = com.kazumaproject.markdownhelperkeyboard.converter.graph.ProperNounSpans::class.java
                .getDeclaredField("recent").also { it.isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val recent = spansField.get(com.kazumaproject.markdownhelperkeyboard.converter.graph.ProperNounSpans) as Map<String, Set<String>>
            fun spans(r: String): String = synchronized(recent) { recent[r]?.sorted()?.joinToString(",") ?: "-" }
            val lines = ArrayList<String>()
            for (r in readings) {
                if (r.length > 1) lines += "p\t$r\t" + pred(engine, r.dropLast(1))
                lines += "P\t$r\t" + pred(engine, r)
                lines += "C\t$r\t" + conv(engine, r, 8).first
                lines += "Q\t$r\t" + conv(engine, r, 50).first
                lines += "S\t$r\t" + spans(r)
            }
            File(dumpPath).writeText(lines.joinToString("\n", postfix = "\n"))
            println("dump ${lines.size} lines -> $dumpPath")
            return
        }
        runAll(false, false) // warm-up
        val (off, tOff) = runAll(false, true)
        val (on, tOn) = runAll(true, true)
        val (off2, tOff2) = runAll(false, true)
        val (on2, tOn2) = runAll(true, true)
        val diffs = off.indices.filter { off[it] != on[it] }
        // 参考: n=8 の上段を n=50 の先頭 8 件で代えたら（読み全体の候補、重複なし）違う読みの数
        GraphBuilder.sameInputReuseEnabled = true
        FindPath.sameBuildForwardDpReuseEnabled = true
        var sliceDiff = 0
        val sliceEx = ArrayList<String>()
        for (r in readings) {
            fun top(b: BunsetsuCandidateResult): List<String> { val seen = HashSet<String>(); return b.candidates.filter { it.length.toInt() == r.length && seen.add(it.string) }.map { it.string } }
            val c8 = top(conv(engine, r, 8).second)
            val c50 = top(conv(engine, r, 50).second).take(c8.size)
            if (c8 != c50) { sliceDiff++; if (sliceEx.size < 10) sliceEx += "$r: $c8 / $c50" }
        }
        out.writeText(buildString {
            appendLine("readings ${readings.size} queries ${off.size} diffs ${diffs.size}")
            appendLine("time off ${tOff / 1_000_000} ms, on ${tOn / 1_000_000} ms; repeat off ${tOff2 / 1_000_000} on ${tOn2 / 1_000_000}")
            appendLine("repeat-stability off ${off.indices.count { off[it] != off2[it] }} on ${on.indices.count { on[it] != on2[it] }}")
            appendLine("slice n50->8 differs: $sliceDiff")
            sliceEx.forEach { appendLine("  slice $it") }
            diffs.take(20).forEach { appendLine("OFF ${off[it]}\nON  ${on[it]}") }
        })
        println(out.readText())
        assertEquals(0, diffs.size)
    }
}
