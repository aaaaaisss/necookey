package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LearnedCost
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 学習用（評価のみ、APK に入らない）: 教材の文（読み, 表記）のラティスを書き出す（2026-12-06）。
 * 入力 NK_DUMP_IN（id \t reading \t surface \t leftctx \t weight \t mode）。mode L = ラティスも書く、A = 正解の経路だけ。
 * 出力（スレッドごと）: NK_DUMP_OUT.lat.T（ラティス）, .ali.T（正解の経路）, .fail.T（正解がラティスに無い文と、その穴）。
 * 正解の経路 = 表記が一致する経路のうち、今の辺コスト（語＋連接＋規則＋NK_LATTICE_COST の LM）が最小のもの。
 * ラティス: N 行（start end tango l r adjustedScore src attrs lmkey goldJs）。goldJs は、そのノードが表記と一致する経路に乗るときの
 * 表記上の終わりの位置（無ければ空）。E 行は手規則（LearnedCost.ruleParts）が 0 でない辺だけ（連接は学習側で表から引く）。
 */
class LatticeDumpTest {
    private class Abort : RuntimeException() { override fun fillInStackTrace(): Throwable = this }
    private class Cap(val graph: Map<Int, List<Node>>, val length: Int, val cm: ConnectionMatrix.CostTable)

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)
    private fun clean(s: Any?) = s.toString().replace('\t', ' ').replace('\n', ' ')

    @Test
    fun dump() {
        val inPath = System.getenv("NK_DUMP_IN")
        val outPath = System.getenv("NK_DUMP_OUT")
        assumeTrue(!inPath.isNullOrBlank() && !outPath.isNullOrBlank())
        ConversionKnobs.reset()
        LatticeLmCost.table = System.getenv("NK_LATTICE_COST")?.takeIf { it.isNotBlank() }?.let { p -> File(p).inputStream().use { LatticeLmCost.load(it) } }
        val nThreads = System.getenv("NK_DUMP_THREADS")?.toIntOrNull() ?: 2
        val reader = File(inPath!!).bufferedReader()
        val total = File(inPath).useLines { it.count() }
        val tl = ThreadLocal<Array<Cap?>>()
        FindPath.latticeProbe = { g, len, cm -> val h = tl.get(); if (h != null) { h[0] = Cap(g, len, cm); throw Abort() } }
        val next = AtomicInteger(0); val ok = AtomicInteger(0); val fail = AtomicInteger(0); val nog = AtomicInteger(0)
        val prog = File("$outPath.progress")
        val t0 = System.currentTimeMillis()
        val threads = (0 until nThreads).map { ti ->
            Thread {
                var dc = DeviceConfigConversion(useNgram = true, utDict = false)
                var engine = dc.newEngine()
                var sinceNew = 0
                val holder = arrayOfNulls<Cap>(1)
                tl.set(holder)
                val lat = File("$outPath.lat.$ti").bufferedWriter(Charsets.UTF_8, 1 shl 20)
                val ali = File("$outPath.ali.$ti").bufferedWriter()
                val fw = File("$outPath.fail.$ti").bufferedWriter()
                val parts = IntArray(LearnedCost.N_RULE)
                while (true) {
                    val line = synchronized(reader) { reader.readLine() } ?: break
                    val i = next.getAndIncrement()
                    // 変換器の中の状態が溜まって落ちる（OOM）ので、一定数ごとに作り直す
                    if (++sinceNew >= 2000) { sinceNew = 0; dc = DeviceConfigConversion(useNgram = true, utDict = false); engine = dc.newEngine(); System.gc() }
                    val c = line.split('\t')
                    if (c.size < 6) continue
                    val id = c[0]; val reading = c[1]; val surface = norm(c[2]); val mode = c[5]
                    holder[0] = null
                    try { runBlocking { dc.conversion(engine, reading, 1, null) } } catch (e: Abort) {} catch (e: Throwable) {}
                    val cp = holder[0]
                    if (cp == null || cp.length != reading.length) { nog.incrementAndGet(); fw.write("$id\tNOGRAPH\t\t\n"); continue }
                    val L = cp.length
                    val bos = FindPath.probeBos()
                    // ノードの番号（EOS は最後）
                    val all = ArrayList<Node>(); val start = IdentityHashMap<Node, Int>(); val endOf = IdentityHashMap<Node, Int>()
                    for (e in 1..L + 1) for (n in cp.graph[e].orEmpty()) {
                        val s = if (n.tango == "EOS") e - 1 else e - n.len
                        if (s < 0) continue
                        start[n] = s; endOf[n] = e; all.add(n)
                    }
                    val endingAt = HashMap<Int, MutableList<Node>>()
                    for (n in all) if (n.tango != "EOS") endingAt.getOrPut(endOf[n]!!) { ArrayList() }.add(n)
                    fun prevsOf(n: Node): List<Node> { val s = start[n]!!; return if (s == 0) listOf(bos) else endingAt[s].orEmpty() }
                    val tn = IdentityHashMap<Node, String>(); for (n in all) tn[n] = if (n.tango == "EOS") "" else norm(n.tango)
                    // 前向き: 届く (node, j)
                    val fwd = IdentityHashMap<Node, HashSet<Int>>()
                    for (n in all) {
                        val t = tn[n]!!; val isEos = n.tango == "EOS"
                        val js = HashSet<Int>()
                        for (p in prevsOf(n)) {
                            val pj: Set<Int> = if (p === bos) setOf(0) else fwd[p] ?: continue
                            for (j in pj) if (surface.startsWith(t, j)) { val nj = j + t.length; if (!isEos || nj == surface.length) js.add(nj) }
                        }
                        if (js.isNotEmpty()) fwd[n] = js
                    }
                    val eos = all.lastOrNull { it.tango == "EOS" }
                    if (eos == null || fwd[eos] == null) {
                        fail.incrementAndGet()
                        fw.write("$id\t${gap(cp, all, start, reading, surface)}\n")
                        continue
                    }
                    // 後ろ向き: EOS まで届く (node, j)
                    val good = IdentityHashMap<Node, HashSet<Int>>()
                    good[eos] = hashSetOf(surface.length)
                    for (idx in all.indices.reversed()) {
                        val n = all[idx]; val gj = good[n] ?: continue
                        val t = tn[n]!!
                        for (p in prevsOf(n)) {
                            if (p === bos) continue
                            val pf = fwd[p] ?: continue
                            for (j in gj) { val pj = j - t.length; if (pj in pf) good.getOrPut(p) { HashSet() }.add(pj) }
                        }
                    }
                    // 正解の経路（今の辺コストで最小）
                    val best = IdentityHashMap<Node, HashMap<Int, Pair<Int, Pair<Node, Int>?>>>()
                    for (n in all) {
                        val gj = good[n] ?: continue
                        val t = tn[n]!!
                        val m = HashMap<Int, Pair<Int, Pair<Node, Int>?>>()
                        for (j in gj) {
                            val pj = j - t.length
                            var bc = Int.MAX_VALUE; var bp: Pair<Node, Int>? = null
                            for (p in prevsOf(n)) {
                                val pc = if (p === bos) (if (pj == 0) 0 else continue) else best[p]?.get(pj)?.first ?: continue
                                val v = pc + n.adjustedScore + FindPath.probeEdgeCost(p, n, cp.cm)
                                if (v < bc) { bc = v; bp = if (p === bos) null else p to pj }
                            }
                            if (bc != Int.MAX_VALUE) m[j] = bc to bp
                        }
                        if (m.isNotEmpty()) best[n] = m
                    }
                    val path = ArrayList<Node>()
                    var cur: Pair<Node, Int>? = best[eos]?.get(surface.length)?.second
                    while (cur != null) { path.add(cur.first); cur = best[cur.first]?.get(cur.second)?.second }
                    path.reverse()
                    ok.incrementAndGet()
                    ali.write(id + "\t" + path.joinToString("\t") { n ->
                        listOf(n.tango, n.l, n.r, n.mozcAttributes, n.candidateSource.ordinal, n.yomiUsed, LatticeLmCost.probeLmWord(n)).joinToString("\u001F") { clean(it) }
                    })
                    ali.newLine()
                    if (mode == "L") {
                        val sb = StringBuilder()
                        sb.append("S\t").append(id).append('\t').append(c[4]).append('\t').append(reading).append('\t').append(surface).append('\t').append(clean(c[3])).append('\t').append(all.size).append('\n')
                        val ix = IdentityHashMap<Node, Int>(); all.forEachIndexed { k, n -> ix[n] = k }
                        for (n in all) {
                            sb.append("N\t").append(start[n]).append('\t').append(endOf[n]).append('\t').append(clean(n.tango)).append('\t')
                                .append(n.l).append('\t').append(n.r).append('\t').append(n.adjustedScore).append('\t').append(n.candidateSource.ordinal).append('\t')
                                .append(n.mozcAttributes).append('\t').append(clean(LatticeLmCost.probeLmWord(n))).append('\t')
                                .append(good[n]?.sorted()?.joinToString(",") ?: "").append('\n')
                        }
                        for (n in all) for (p in prevsOf(n)) {
                            val conn = cp.cm.cost(p.r.toInt(), n.l.toInt())
                            LearnedCost.ruleParts(p, n, cp.cm, conn, parts)
                            var any = false
                            for (k in parts.indices) if (parts[k] != 0) { any = true; break }
                            if (!any) continue
                            sb.append("E\t").append(if (p === bos) -1 else ix[p]).append('\t').append(ix[n]).append('\t')
                            var first = true
                            for (k in parts.indices) if (parts[k] != 0) { if (!first) sb.append(','); sb.append(k).append('=').append(parts[k]); first = false }
                            sb.append('\n')
                        }
                        lat.write(sb.toString())
                    }
                    if (i % 1000 == 0) prog.writeText("$i/$total ok=${ok.get()} fail=${fail.get()} nograph=${nog.get()} ${(System.currentTimeMillis() - t0) / 1000}s\n")
                }
                lat.close(); ali.close(); fw.close()
            }.also { it.start() }
        }
        threads.forEach { it.join() }
        FindPath.latticeProbe = null
        LatticeLmCost.table = null
        reader.close()
        prog.writeText("DONE $total ok=${ok.get()} fail=${fail.get()} nograph=${nog.get()} ${(System.currentTimeMillis() - t0) / 1000}s\n")
    }

    /** 正解がラティスを通らないとき: 前から届く (位置, 字) と後ろから届く (位置, 字) の間の最小の穴（読み \t 表記）。 */
    private fun gap(cp: Cap, all: List<Node>, start: IdentityHashMap<Node, Int>, reading: String, tgt: String): String {
        val L = cp.length
        val startAt = HashMap<Int, MutableList<Node>>()
        for (n in all) if (n.tango != "EOS") startAt.getOrPut(start[n]!!) { ArrayList() }.add(n)
        val fwd = HashSet<Long>(); fun k(a: Int, b: Int) = (a.toLong() shl 32) or b.toLong()
        fwd.add(k(0, 0))
        for (p in 0 until L) for (n in startAt[p].orEmpty()) {
            val tn = norm(n.tango)
            for (j in 0..tgt.length) if (k(p, j) in fwd && tgt.startsWith(tn, j)) fwd.add(k(p + n.len, j + tn.length))
        }
        val bwd = HashSet<Long>(); bwd.add(k(L, tgt.length))
        for (p in L - 1 downTo 0) for (n in startAt[p].orEmpty()) {
            val tn = norm(n.tango)
            for (j in 0..tgt.length) if (tgt.startsWith(tn, j) && k(p + n.len, j + tn.length) in bwd) bwd.add(k(p, j))
        }
        var best = Int.MAX_VALUE; var bp = 0L; var bq = k(L, tgt.length)
        for (a in fwd) for (b in bwd) {
            val a1 = (a ushr 32).toInt(); val a2 = a.toInt(); val b1 = (b ushr 32).toInt(); val b2 = b.toInt()
            if (a1 <= b1 && a2 <= b2) { val d = (b1 - a1) + (b2 - a2); if (d < best) { best = d; bp = a; bq = b } }
        }
        return reading.substring((bp ushr 32).toInt(), (bq ushr 32).toInt()) + "\t" + tgt.substring(bp.toInt(), bq.toInt())
    }
}
