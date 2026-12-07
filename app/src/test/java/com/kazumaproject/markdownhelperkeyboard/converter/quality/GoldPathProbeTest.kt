package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ExactInputCandidatePromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer
import java.util.IdentityHashMap

/**
 * 診断用（評価のみ、APK に入らない）: 正解の文字列をラティスに通し、なぜ 1 位にならないかの材料を出す。
 * 入力 NK_PROBE_IN（id, split, ctx, reading, gold|alt...）、出力 NK_PROBE_OUT（TSV）。NK_CONFIG="キー=値,..." で ConversionKnobs。
 * 近似: Mozc 境界チェック（ONLY_EDGE）とシステム n-gram ルールの加点は入れない（RESULTS.md で影響ほぼなし）。
 */
class GoldPathProbeTest {
    private class Captured(val graph: Map<Int, List<Node>>, val length: Int, val cm: ConnectionMatrix.CostTable)

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)

    @Test
    fun probe() {
        val inPath = System.getenv("NK_PROBE_IN")
        val outPath = System.getenv("NK_PROBE_OUT")
        assumeTrue(!inPath.isNullOrBlank() && !outPath.isNullOrBlank())
        val configs = System.getenv("NK_PCONFIGS")?.takeIf { it.isNotBlank() } ?: ("base:" + (System.getenv("NK_CONFIG") ?: ""))
        for (cfg in configs.split(';').filter { it.isNotBlank() }) {
            ConversionKnobs.reset()
            cfg.substringAfter(':', "").split(',').filter { '=' in it }.forEach { ConversionKnobs.set(it.substringBefore('='), it.substringAfter('=')) }
            println("probe config ${cfg.substringBefore(':')}: ${ConversionKnobs.describe()}")
            probeOne(inPath!!, outPath + "." + cfg.substringBefore(':'))
        }
        ConversionKnobs.reset()
    }

    private fun probeOne(inPath: String, outPath: String) {
        val dc = DeviceConfigConversion(useNgram = true, utDict = System.getenv("NK_UTDICT") != "0")
        LatticeLmCost.table = (ConversionKnobs.lmPath ?: System.getenv("NK_LATTICE_COST"))?.takeIf { it.isNotBlank() }?.let { p -> File(p).inputStream().use { LatticeLmCost.load(it) } }
        val beam = 20
        val engine = dc.newEngine()
        val out = File(outPath).bufferedWriter()
        val outPaths = File("$outPath.paths").bufferedWriter()
        val tbl = LatticeLmCost.table
        out.write(listOf("id", "reading", "gold", "top1", "rank", "goldFound", "goldCost", "goldPruned", "bestNoBeam", "bestBeam",
            "beamBest", "top1Cost", "top1Found", "goldPath", "top1Path", "gapReading", "gapGold", "gapNodes", "goldTango", "goldPrunedAt", "cands").joinToString("\t"))
        out.newLine()
        File(inPath).readLines().forEach { line ->
            val c = line.split('\t')
            if (c.size < 5 || c[3].isEmpty()) return@forEach
            val id = c[0]; val reading = c[3]
            val golds = c[4].split('|').filter { it.isNotBlank() && it != "-" }
            if (golds.isEmpty()) return@forEach
            LatticeLmCost.leftContext = if (ConversionKnobs.lctx) c[2].takeIf { it.isNotBlank() } else null
            var cap: Captured? = null
            FindPath.latticeProbe = { g, len, cm -> if (cap == null && len == reading.length) cap = Captured(g, len, cm) }
            val segs = LinkedHashMap<String, List<CandidateConversionSegment>>()
            val res = try { runBlocking { dc.conversion(engine, reading, DeviceConfigConversion.DEVICE_N, segs) } } catch (e: Throwable) { null }
            FindPath.latticeProbe = null
            val seen = HashSet<String>()
            val top = res?.let { r -> ExactInputCandidatePromotionPolicy.promote(input = reading, candidates = r.candidates).filter { it.length.toInt() == reading.length && seen.add(it.string) }.map { it.string } }.orEmpty()
            val cp = cap
            if (cp == null) {
                out.write("$id\t$reading\t${golds[0]}\t${top.firstOrNull() ?: ""}\t-\tNOGRAPH"); out.newLine(); return@forEach
            }
            val rank = top.indexOfFirst { t -> golds.any { norm(it) == norm(t) } }.let { if (it < 0) "-" else (it + 1).toString() }
            val L = cp.length
            // 終端位置ごとのノード（EOS は L+1）
            val byEnd = cp.graph
            val bos = FindPath.probeBos()
            fun startOf(n: Node, e: Int) = if (n.tango == "EOS") e - 1 else e - n.len
            fun edge(p: Node, n: Node) = FindPath.probeEdgeCost(p, n, cp.cm)
            // 前向き（ビームなし／ビームあり）
            val fNo = IdentityHashMap<Node, Int>(); val fB = IdentityHashMap<Node, Int>(); val prevB = IdentityHashMap<Node, Node>()
            fNo[bos] = 0; fB[bos] = 0
            val surv = HashMap<Int, List<Node>>(); surv[0] = listOf(bos)
            val all = HashMap<Int, List<Node>>(); all[0] = listOf(bos)
            for (e in 1..L + 1) {
                val nodes = byEnd[e] ?: continue
                for (n in nodes) {
                    val s = startOf(n, e)
                    var bn = Int.MAX_VALUE; var bb = Int.MAX_VALUE; var pb: Node? = null
                    for (p in all[s].orEmpty()) { val v = fNo[p] ?: continue; if (v == Int.MAX_VALUE) continue; val t = v + n.adjustedScore + edge(p, n); if (t < bn) bn = t }
                    for (p in surv[s].orEmpty()) { val v = fB[p] ?: continue; if (v == Int.MAX_VALUE) continue; val t = v + n.adjustedScore + edge(p, n); if (t < bb) { bb = t; pb = p } }
                    fNo[n] = bn; fB[n] = bb; if (pb != null) prevB[n] = pb
                }
                all[e] = nodes
                surv[e] = if (e <= L && nodes.size > beam) nodes.sortedBy { fB[it] ?: Int.MAX_VALUE }.take(beam) else nodes
            }
            val eos = byEnd[L + 1]?.firstOrNull()
            val survSet = IdentityHashMap<Node, Boolean>(); surv.values.forEach { l -> l.forEach { survSet[it] = true } }
            val beamBest = buildString {
                val parts = ArrayList<String>(); var n = eos?.let { prevB[it] }
                while (n != null && n !== bos) { parts.add(n.tango); n = prevB[n] }
                parts.reversed().forEach { append(it) }
            }
            // 文字列に沿った最小コスト経路（ビームなし）
            data class St(val cost: Int, val node: Node, val j: Int, val back: St?)
            fun constrained(target: String): St? {
                val tgt = norm(target)
                val states = HashMap<Int, MutableList<St>>()
                states[0] = mutableListOf(St(0, bos, 0, null))
                for (e in 1..L + 1) {
                    val nodes = byEnd[e] ?: continue
                    val here = HashMap<Pair<Int, Int>, St>()
                    for (n in nodes) {
                        val s = startOf(n, e)
                        val tn = if (n.tango == "EOS") "" else norm(n.tango)
                        for (ps in states[s].orEmpty()) {
                            if (!tgt.startsWith(tn, ps.j)) continue
                            val nj = ps.j + tn.length
                            if (n.tango == "EOS" && nj != tgt.length) continue
                            val cost = ps.cost + n.adjustedScore + edge(ps.node, n)
                            val k = System.identityHashCode(n) to nj
                            val old = here[k]
                            if (old == null || cost < old.cost) here[k] = St(cost, n, nj, ps)
                        }
                    }
                    if (here.isNotEmpty()) states[e] = here.values.toMutableList()
                }
                return states[L + 1]?.minByOrNull { it.cost }
            }
            fun pathOf(st: St?): List<Node> { val l = ArrayList<Node>(); var x = st?.back; while (x != null && x.node !== bos) { l.add(x.node); x = x.back }; return l.reversed() }
            fun fmt(p: List<Node>) = p.joinToString("|") { "${it.yomiUsed}:${it.tango}:${it.adjustedScore}:${it.candidateSource.name.take(1)}" }
            var gBest: St? = null; var gStr = golds[0]
            for (g in golds) { val st = constrained(g); if (st != null && (gBest == null || st.cost < gBest.cost)) { gBest = st; gStr = g } }
            val gPath = pathOf(gBest)
            val pruned = gPath.filter { survSet[it] != true }
            val prunedAt = gPath.mapIndexedNotNull { i, n -> if (survSet[n] != true) "${n.yomiUsed}:${n.tango}" else null }.joinToString("|")
            val t1 = top.firstOrNull() ?: ""
            val t1St = if (t1.isNotEmpty()) constrained(t1) else null
            // 正解が通らないとき: 前から届く (位置, 字) と後ろから届く (位置, 字) の間の最小の穴
            var gapR = ""; var gapG = ""; var gapNodes = ""
            if (gBest == null) {
                val tgt = norm(golds[0])
                val startAt = HashMap<Int, MutableList<Node>>()
                for (e in 1..L) byEnd[e]?.forEach { n -> startAt.getOrPut(startOf(n, e)) { ArrayList() }.add(n) }
                val fwd = HashSet<Pair<Int, Int>>(); fwd.add(0 to 0)
                for (p in 0 until L) for (n in startAt[p].orEmpty()) {
                    val tn = norm(n.tango)
                    for (j in 0..tgt.length) if ((p to j) in fwd && tgt.startsWith(tn, j)) fwd.add((p + n.len) to (j + tn.length))
                }
                val bwd = HashSet<Pair<Int, Int>>(); bwd.add(L to tgt.length)
                for (p in L - 1 downTo 0) for (n in startAt[p].orEmpty()) {
                    val tn = norm(n.tango)
                    for (j in 0..tgt.length) if (tgt.startsWith(tn, j) && ((p + n.len) to (j + tn.length)) in bwd) bwd.add(p to j)
                }
                var best = Int.MAX_VALUE; var bp = 0 to 0; var bq = L to tgt.length
                for (a in fwd) for (b in bwd) if (a.first <= b.first && a.second <= b.second) {
                    val d = (b.first - a.first) + (b.second - a.second)
                    if (d < best) { best = d; bp = a; bq = b }
                }
                gapR = reading.substring(bp.first, bq.first); gapG = tgt.substring(bp.second, bq.second)
                gapNodes = startAt[bp.first].orEmpty().sortedBy { it.adjustedScore }.distinctBy { it.yomiUsed + ":" + it.tango }.take(12)
                    .joinToString("|") { "${it.yomiUsed}:${it.tango}:${it.candidateSource.name.take(1)}" }
            }
            val cols = listOf(id, reading, gStr, t1, rank, if (gBest != null) "1" else "0", gBest?.cost ?: "", pruned.size,
                eos?.let { fNo[it] } ?: "", eos?.let { fB[it] } ?: "", beamBest, t1St?.cost ?: "", if (t1St != null) "1" else "0",
                fmt(gPath), fmt(pathOf(t1St)), gapR, gapG, gapNodes, gPath.joinToString("") { it.tango }, prunedAt, top.joinToString("\u001F"))
            // プール（n=50）の各候補と正解の経路を、辺コストの内訳つきで（オフラインの再採点用）
            fun detail(p: List<Node>): String {
                val sb = StringBuilder(); var prev: Node = bos
                for (n in p + listOfNotNull(eos)) {
                    val conn = cp.cm.cost(prev.r.toInt(), n.l.toInt()); val tot = edge(prev, n)
                    val lmc = LatticeLmCost.correction(prev, n)
                    val pw = if (prev === bos) null else LatticeLmCost.probeLmWord(prev)
                    val w = if (n === eos) "EOS" else LatticeLmCost.probeLmWord(n)
                    val lpq = if (tbl != null && n !== eos) tbl.logProbQ(pw, w) else 0
                    val lp1 = if (tbl != null && n !== eos) tbl.logProbQ(null, w) else 0
                    val kn = if (tbl != null && n !== eos && tbl.isKnown(w)) 1 else 0
                    if (sb.isNotEmpty()) sb.append('|')
                    sb.append(listOf(n.yomiUsed, n.tango, n.adjustedScore, n.candidateSource.name.take(1), conn, tot - conn - lmc, lmc, lpq, lp1, kn, w, n.l, n.r).joinToString(":") { it.toString().replace(":", "：").replace("|", "｜") })
                    prev = n
                }
                return sb.toString()
            }
            val poolSeg = LinkedHashMap<String, List<CandidateConversionSegment>>()
            val poolRes = try { runBlocking { dc.conversion(engine, reading, 50, poolSeg) } } catch (e: Throwable) { null }
            val seenP = HashSet<String>()
            poolRes?.candidates?.filter { it.length.toInt() == reading.length && seenP.add(it.string) }?.take(50)?.forEachIndexed { i, cand ->
                val st = constrained(cand.string)
                outPaths.write("$id\t$i\t${cand.string}\t${st?.cost ?: ""}\t${if (st != null) detail(pathOf(st)) else ""}"); outPaths.newLine()
            }
            if (gBest != null) { outPaths.write("$id\tG\t$gStr\t${gBest.cost}\t${detail(gPath)}"); outPaths.newLine() }
            out.write(cols.joinToString("\t") { it.toString().replace('\t', ' ') }); out.newLine()
        }
        out.close(); outPaths.close()
        LatticeLmCost.table = null
        LatticeLmCost.leftContext = null
    }
}
