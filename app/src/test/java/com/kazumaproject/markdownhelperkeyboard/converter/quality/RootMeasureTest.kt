package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ExactInputCandidatePromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipBarModel
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipBarPresenter
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipConversion
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.MemoChipConverter
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SeededChipConverter
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.NecookeyCandidateBarConfig
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenContextStore
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenNodeFilter
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SegmentCandidateRecord
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.StructuredScreenContext
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ScreenNames
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.CandidateRerankers
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer
import java.util.IdentityHashMap

/**
 * 根幹変更 第1段階「計測」（2026-12-27、評価のみ・挙動不変）:
 *  1) プール recall 要因分解: 正解がリランカープール50に入らない理由を排他的に分類する。
 *     pool（入っている）/ type_excluded（A*50にはあるが型フィルタで除外）/ absent（ラティスに正解経路なし）/
 *     beam（正解経路のノードがビーム20で刈られた）/ rank50（beam100・n=200で出る）/
 *     enum_cut（経路はありビームも生き残るが n=200 でも出ない＝列挙打ち切り・状態支配）。
 *  2) 段ごとの 1 位交代（7.1）: SumireLmGate.stageSink の段別 1 位＋ ScreenPair 後の最終 1 位。
 * 入力 NK_ROOT_IN（id, split, ctx, reading, gold|alt..., [screen]）、出力 NK_ROOT_OUT.pool.tsv / .stages.tsv。
 * 環境変数は SumireNbestDumpTest と同じ（NK_RERANK_DIR / NK_LATTICE_COST / NK_KNOBS / NK_SCREEN / NK_NAMES）。
 * 集計は tools/eval_hark/root_measure.py。
 */
class RootMeasureTest {
    private class Captured(val graph: Map<Int, List<Node>>, val length: Int, val cm: ConnectionMatrix.CostTable)

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)

    @Test
    fun measure() {
        val inPath = System.getenv("NK_ROOT_IN")
        val outPath = System.getenv("NK_ROOT_OUT")
        assumeTrue(!inPath.isNullOrBlank() && !outPath.isNullOrBlank())
        System.getenv("NK_KNOBS")?.split(',')?.filter { '=' in it }?.forEach { kv ->
            ConversionKnobs.set(kv.substringBefore('='), kv.substringAfter('='))
            println("knob $kv")
        }
        val dc = DeviceConfigConversion(useNgram = true, utDict = System.getenv("NK_UTDICT") != "0")
        LatticeLmCost.table = System.getenv("NK_LATTICE_COST")?.takeIf { it.isNotBlank() }?.let { p ->
            File(p).inputStream().use { LatticeLmCost.load(it) }
        }
        val reranker = System.getenv("NK_RERANK_DIR")?.takeIf { it.isNotBlank() }?.let { CandidateRerankers.load(File(it)) }
        println("reranker: ${if (reranker != null) "loaded" else "none"}")
        val screenOn = System.getenv("NK_SCREEN") == "1"
        // NK_ROOT_FAST=1: ラティスダンプ専用の高速経路（影評価用・既定挙動不変）。
        // 深掘り（beam100/n200）・正解経路probe・リランカー段を省く。pool.tsvの
        // category/deepRank/goldCost列は意味を持たない（category="fast"）。
        val fast = System.getenv("NK_ROOT_FAST") == "1"
        ScreenNames.enabled = System.getenv("NK_NAMES") == "1"
        ScreenNames.clearRecent()
        val engine = dc.newEngine()
        val outPool = File("$outPath.pool.tsv").bufferedWriter()
        val outStages = File("$outPath.stages.tsv").bufferedWriter()
        val outPoolList = if (System.getenv("NK_ROOT_POOLDUMP") == "1") File("$outPath.poollist.tsv").bufferedWriter() else null
        outPool.write("id\tcategory\tgold\tpoolRank\tdeepRank\tlatticeTop\tfinalTop\tgoldCost\ttopCost\tdeepWorstCost\tdeepCount\tgoldSegs\tdiffSpans\n")
        outStages.write("id\tgold\tlattice\tsumirelm\tdepcue\ttopic\texprbank\tg_rare1kanji\tg_katakana\tg_singlekanji\tg_initialparticle\tg_lonekanji\tg_shortkatakana\tg_finalparticle\tg_elongation\tg_contextword\tg_number\tg_oddreading\tguards\tdisc\tg2_guardlearn\tg2_propernoun\tg2_guardlearn2\tg2_homophone\tguards2\tnkscore\tscreenpair\n")
        // 段階2: 区間候補記録（NK_ROOT_SEGMENTDUMP=1 のときだけ、挙動不変）
        val outSegments = if (System.getenv("NK_ROOT_SEGMENTDUMP") == "1") File("$outPath.segments.tsv").bufferedWriter() else null
        outSegments?.write("id\tstart\tend\treading\tsurface\tsources\tbestPoolRank\tbestScore\tlatticeCost\ttype\texprFeature\tmarginVsRival\n")
        var segmentCap: List<SegmentCandidateRecord>? = null
        if (outSegments != null) SumireLmGate.segmentSink = { segmentCap = it }
        var stageTops: List<Pair<String, String>>? = null
        SumireLmGate.stageSink = { stageTops = it }
        // プール内順位付け分析用: 生の h57 点と区間（NK_ROOT_SCOREDUMP=1 のときだけ）
        val outScores = if (System.getenv("NK_ROOT_SCOREDUMP") == "1") File("$outPath.scores.tsv").bufferedWriter() else null
        outScores?.write("id\tidx\tstring\th57score\ttokens\treadings\n")
        var scoreCap: List<Triple<String, Double, Pair<List<String>, List<String>>>>? = null
        if (outScores != null) SumireLmGate.scoreSink = { strs, sc, toks, reads ->
            scoreCap = strs.indices.map { Triple(strs[it], sc[it], toks[it] to reads[it]) }
        }
        // 段階0: h57特徴量ダンプ（区間分解の実績保持検証用、NK_ROOT_FEATDUMP=1 のときだけ）
        val outFeats = if (System.getenv("NK_ROOT_FEATDUMP") == "1") File("$outPath.feats.tsv").bufferedWriter() else null
        outFeats?.write("id\tidx\tstring\tfeats\n")
        var featCap: List<Pair<String, Map<String, Double>>>? = null
        if (outFeats != null) SumireLmGate.debugSink = { poolC, _, feats, _, _ ->
            featCap = poolC.indices.map { poolC[it].string to (feats?.getOrNull(it) ?: emptyMap()) }
        }
        // 段階4: ラティス全ノード記録（NK_ROOT_LATTICEDUMP=1 のときだけ、挙動不変・影評価用）
        val outLattice = if (System.getenv("NK_ROOT_LATTICEDUMP") == "1") File("$outPath.lattice.tsv").bufferedWriter() else null
        outLattice?.write("id\tstart\tend\treading\tsurface\tadjustedScore\tl\tr\tsource\ttype\texprFeature\tattr\n")
        val outConn = if (outLattice != null) File("$outPath.conn.tsv").bufferedWriter() else null
        outConn?.write("id\tr\tl\tcost\n")
        // 本物のチップと下段並び（NK_ROOT_CHIPDUMP=1。chip_cost_shadow の物差し用）。
        // 形式: id chipIndex start end output rank surface type
        // rank は ChipBarPresenter の表示順（先頭の＋辞書に登録を含む、戻すは初期状態なので無し）。
        val outChips = if (System.getenv("NK_ROOT_CHIPDUMP") == "1") File("$outPath.chips.tsv").bufferedWriter() else null
        outChips?.write("id\tchipIndex\tstart\tend\toutput\trank\tsurface\ttype\n")
        val exactWordsCache = HashMap<String, List<String>>()
        var n = 0
        val counts = HashMap<String, Int>()
        val latticeByReading = HashMap<String, Captured>()
        try {
            File(inPath!!).readLines().forEach { line ->
                val c = line.split('\t')
                if (c.size < 5 || c[3].isEmpty() || c[0] == "id") return@forEach
                val id = c[0]; val reading = c[3]
                val golds = c[4].split('|').filter { it.isNotBlank() && it != "-" }
                if (golds.isEmpty()) return@forEach
                val leftContext = c[2].takeLast(NecookeyCandidateBarConfig.DEFAULT.maxLeftContextChars)
                var ctxWord: ((String) -> Boolean)? = null
                var ctxLex: ContextLexicon? = null
                if (screenOn) {
                    ScreenContextStore.clear()
                    val sc = c.getOrNull(5).orEmpty()
                    val now = System.currentTimeMillis()
                    val lex = if (sc.isNotEmpty()) {
                        ScreenContextStore.onKeyboardShown("eval")
                        // 画面欄は「相手の本文」として構造化する。UI文言が混ざった場合は
                        // ScreenNodeFilter が落とす（段階1のオフライン測定）。
                        val snapshots = StructuredScreenContext.fromNodes(
                            ScreenNodeFilter.nodesOfJoined(sc), now = now,
                        )
                        ScreenContextStore.recordStructuredScreen("eval", snapshots, now)
                        ScreenContextStore.recordScreen("eval", snapshots.map { it.text }, now)
                        ScreenContextStore.lexicon("eval", now)
                    } else null
                    ContextLexicon.provider = { lex }
                    ctxWord = lex?.let { l -> { t: String -> l.wordBonus(t) > 0 } }
                    ctxLex = lex
                }
                // プール（n=50, beam20）とラティス捕捉
                var cap: Captured? = null
                FindPath.latticeProbe = { g, len, cm -> if (cap == null && len == reading.length) cap = Captured(g, len, cm) }
                val segPool = LinkedHashMap<String, List<CandidateConversionSegment>>()
                val poolN = if (SumireLmGate.poolDiversity) {
                    maxOf(SumireLmGate.poolDiversityCandidates, SumireLmGate.poolSize)
                } else SumireLmGate.poolSize
                val poolRes = try { runBlocking { dc.conversion(engine, reading, poolN, segPool) } } catch (e: Throwable) { null }
                FindPath.latticeProbe = null
                // 同じ読みの2回目はグラフ構築が再利用され probe が呼ばれない。その場合も
                // 実際の変換は同じグラフを使うため、前回の捕捉をそのまま使う（段階4影評価）。
                if (cap == null) cap = latticeByReading[reading]
                val capNow = cap
                if (capNow != null) {
                    // fast（大量ダンプ）ではグラフ保持がOOMになるため上限で捨てる
                    if (fast && latticeByReading.size > 50) latticeByReading.clear()
                    latticeByReading[reading] = capNow
                }
                val seen = HashSet<String>()
                val full = poolRes?.candidates?.filter { it.length.toInt() == reading.length && seen.add(it.string) }.orEmpty()
                val pool = SumireLmGate.selectPool(reading, poolRes?.candidates.orEmpty(), { cand -> segPool[cand.string].orEmpty() }).map { it.first }
                fun rankIn(list: List<String>): Int = list.indexOfFirst { s -> golds.any { norm(it) == norm(s) } }
                val poolRank = rankIn(pool.map { it.string })
                val fullRank = rankIn(full.map { it.string })
                // 深掘り（beam100, n=200）。プール内にあれば省略。
                var deepRank = -1
                var deepWorstCost: Int? = null
                var deepCount = 0
                if (poolRank < 0 && !fast) {
                    val deep = try {
                        runBlocking {
                            engine.getCandidatesWithoutPredictionWithBunsetsu(
                                input = reading, n = 200,
                                mozcUtPersonName = false, mozcUTPlaces = false, mozcUTWiki = false,
                                mozcUTNeologd = false, mozcUTWeb = false,
                                userDictionaryRepository = dc.userDict, learnRepository = null,
                                beamWidth = 100,
                                predictionConfig = PredictionConfig().copy(japanesePredictionEnabled = false, englishPredictionEnabled = false),
                            )
                        }
                    } catch (e: Throwable) { null }
                    val seenD = HashSet<String>()
                    val deepCands = deep?.candidates?.filter { it.length.toInt() == reading.length && seenD.add(it.string) }.orEmpty()
                    deepCount = deepCands.size
                    deepWorstCost = deepCands.maxOfOrNull { it.score }
                    deepRank = rankIn(deepCands.map { it.string })
                }
                // 正解経路の有無とビーム落ち（GoldPathProbeTest と同じ前向き再計算）
                var goldFound = false
                var goldPruned = false
                var goldCost: Int? = null
                var goldSegs = -1
                var diffSpans = -1
                val cp = cap
                if (cp != null && poolRank < 0 && !fast) {
                    val L = cp.length
                    val byEnd = cp.graph
                    val bos = FindPath.probeBos()
                    fun startOf(node: Node, e: Int) = if (node.tango == "EOS") e - 1 else e - node.len
                    fun edge(p: Node, node: Node) = FindPath.probeEdgeCost(p, node, cp.cm)
                    val fB = IdentityHashMap<Node, Int>(); fB[bos] = 0
                    val surv = HashMap<Int, List<Node>>(); surv[0] = listOf(bos)
                    for (e in 1..L + 1) {
                        val nodes = byEnd[e] ?: continue
                        for (node in nodes) {
                            val s = startOf(node, e)
                            var bb = Int.MAX_VALUE
                            for (p in surv[s].orEmpty()) {
                                val v = fB[p] ?: continue
                                if (v == Int.MAX_VALUE) continue
                                val t = v + node.adjustedScore + edge(p, node)
                                if (t < bb) bb = t
                            }
                            fB[node] = bb
                        }
                        // 生存判定は実際のビーム選択（層化・上限拡大ノブ含む、既定オフでは従来の上位20）と揃える
                        surv[e] = if (e <= L && nodes.size > 20) {
                            FindPath.selectBeamNodes(nodes, 20) { fB[it] ?: Int.MAX_VALUE }
                        } else nodes
                    }
                    val survSet = IdentityHashMap<Node, Boolean>(); surv.values.forEach { l -> l.forEach { survSet[it] = true } }
                    data class St(val cost: Int, val node: Node, val j: Int, val back: St?)
                    fun constrained(target: String): St? {
                        val tgt = norm(target)
                        val states = HashMap<Int, MutableList<St>>()
                        states[0] = mutableListOf(St(0, bos, 0, null))
                        for (e in 1..L + 1) {
                            val nodes = byEnd[e] ?: continue
                            val here = HashMap<Pair<Int, Int>, St>()
                            for (node in nodes) {
                                val s = startOf(node, e)
                                val tn = if (node.tango == "EOS") "" else norm(node.tango)
                                for (ps in states[s].orEmpty()) {
                                    if (!tgt.startsWith(tn, ps.j)) continue
                                    val nj = ps.j + tn.length
                                    if (node.tango == "EOS" && nj != tgt.length) continue
                                    val cost = ps.cost + node.adjustedScore + edge(ps.node, node)
                                    val k = System.identityHashCode(node) to nj
                                    val old = here[k]
                                    if (old == null || cost < old.cost) here[k] = St(cost, node, nj, ps)
                                }
                            }
                            if (here.isNotEmpty()) states[e] = here.values.toMutableList()
                        }
                        return states[L + 1]?.minByOrNull { it.cost }
                    }
                    var best: St? = null
                    for (g in golds) {
                        val st = constrained(g)
                        if (st != null && (best == null || st.cost < best.cost)) best = st
                    }
                    goldFound = best != null
                    goldCost = best?.cost
                    if (best != null) {
                        var x = best.back
                        val chain = ArrayList<Node>()
                        while (x != null && x.node !== bos) {
                            if (survSet[x.node] != true) goldPruned = true
                            chain += x.node
                            x = x.back
                        }
                        chain.reverse()
                        goldSegs = chain.size
                        // ラティス1位と違う区間の数（組合せ埋没の目安: 2以上は同時修正が要る）
                        val topSegs = pool.firstOrNull()?.let { segPool[it.string] }.orEmpty()
                        val topSet = topSegs.mapTo(HashSet()) { Triple(it.inputStart, it.inputEnd, it.output) }
                        var pos = 0
                        var diff = 0
                        for (nd in chain) {
                            val end = pos + nd.len
                            if (Triple(pos, end, nd.tango) !in topSet) diff++
                            pos = end
                        }
                        diffSpans = diff
                    }
                }
                val category = when {
                    fast -> "fast"
                    poolRank >= 0 -> "pool"
                    fullRank >= 0 -> "type_excluded"
                    cp == null -> "nograph"
                    !goldFound -> "absent"
                    goldPruned -> "beam"
                    deepRank >= 0 -> "rank50"
                    else -> "enum_cut"
                }
                counts[category] = (counts[category] ?: 0) + 1
                // 並べ替え（段別 1 位）と ScreenPair
                stageTops = null
                scoreCap = null
                featCap = null
                segmentCap = null
                var finalTop = pool.firstOrNull()?.string ?: full.firstOrNull()?.string ?: ""
                if (!fast && reranker != null && poolRes != null && reading.length in 2..NecookeyCandidateBarConfig.DEFAULT.maxRerankInputLength) {
                    val d = SumireLmGate.rerank(reranker, reading, leftContext, poolRes.candidates, { cand -> segPool[cand.string].orEmpty() }, isContextWord = ctxWord)
                    if (d != null) finalTop = d.top.string
                    if (screenOn && d != null) {
                        val finSegs = segPool[d.top.string].orEmpty().ifEmpty { d.top.conversionSegments }
                        screenPair(ctxLex, finalTop, finSegs, poolRes.candidates, segPool, reading)?.let { finalTop = it.string }
                    }
                }
                val stages = stageTops?.toMap().orEmpty()
                fun st(name: String) = (stages[name] ?: "").replace('\t', ' ')
                outStages.write(listOf(id, golds[0], st("lattice"), st("sumirelm"), st("depcue"), st("topic"), st("exprbank"),
                    st("g_rare1kanji"), st("g_katakana"), st("g_singlekanji"), st("g_initialparticle"),
                    st("g_lonekanji"), st("g_shortkatakana"), st("g_finalparticle"), st("g_elongation"),
                    st("g_contextword"), st("g_number"), st("g_oddreading"), st("guards"), st("disc"),
                    st("g2_guardlearn"), st("g2_propernoun"), st("g2_guardlearn2"), st("g2_homophone"),
                    st("guards2"), st("nkscore"), finalTop).joinToString("\t") { it.replace('\t', ' ') })
                outStages.newLine()
                outPoolList?.let { w -> w.write(id + "\t" + pool.joinToString("\u001f") { it.string.replace('\t', ' ') }); w.newLine() }
                if (outChips != null && poolRes != null) {
                    // 実機と同じ作り: wholeConversion（1位=finalTop）+ Seeded/Memo +
                    // チップ読み再変換 n=20（Exact昇格・リランカー左文脈）+ 辞書同読み最大300。
                    val primary = poolRes.candidates.firstOrNull { it.string == finalTop }
                        ?: full.firstOrNull { it.string == finalTop }
                        ?: Candidate(
                            string = finalTop, type = 1,
                            length = reading.length.coerceAtMost(255).toUByte(), score = 0,
                            conversionSegments = segPool[finalTop].orEmpty(),
                        )
                    val whole = ChipBarPresenter.wholeConversion(
                        reading = reading,
                        primary = primary,
                        conversion = full.take(8),
                        segmentsByString = segPool,
                        splitPatternByCandidateString = poolRes.splitPatternByCandidateString,
                    )
                    val subConverter = com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipConverter { sub, context ->
                        if (sub.isEmpty()) {
                            ChipConversion(sub, emptyList())
                        } else {
                            val subSegs = LinkedHashMap<String, List<CandidateConversionSegment>>()
                            val res = runBlocking { dc.conversion(engine, sub, 20, subSegs) }
                            var cands = ExactInputCandidatePromotionPolicy.promote(input = sub, candidates = res.candidates)
                            if (reranker != null && sub.length >= 2) {
                                val left = (leftContext + context.leftText)
                                    .takeLast(NecookeyCandidateBarConfig.DEFAULT.maxLeftContextChars)
                                SumireLmGate.rerank(
                                    reranker, sub, left, cands,
                                    { cand -> subSegs[cand.string].orEmpty() },
                                    isContextWord = ctxWord,
                                )?.let { d ->
                                    cands = listOf(d.top) + cands.filter { it !== d.top && it.string != d.top.string }
                                }
                            }
                            ChipConversion.fromEngine(
                                reading = sub,
                                candidates = cands,
                                segmentsByString = subSegs,
                                splitPatternByCandidateString = res.splitPatternByCandidateString,
                                primarySplits = res.primarySplitPositions,
                            )
                        }
                    }
                    val model = ChipBarModel(
                        MemoChipConverter(SeededChipConverter(whole, subConverter)),
                        exactWords = { sub ->
                            exactWordsCache.getOrPut(sub) {
                                runBlocking {
                                    engine.exactReadingSurfaces(sub, dc.userDict, null)
                                }.map { it.first }.take(300)
                            }
                        },
                    )
                    val state = model.initial(reading)
                    state.chips.forEachIndexed { chipIndex, chip ->
                        val selected = state.copy(selected = chipIndex)
                        val shown = ChipBarPresenter.lowerRow(
                            selected, model.lowerRow(selected), emptyList(),
                            undo = false, addWord = true,
                        )
                        if (shown.isEmpty()) {
                            outChips.write(listOf(id, chipIndex.toString(), chip.start.toString(),
                                chip.end.toString(), chip.output.replace('\t', ' '), "0", "", "0")
                                .joinToString("\t")); outChips.newLine()
                        } else {
                            shown.forEachIndexed { rank, cand ->
                                outChips.write(listOf(id, chipIndex.toString(), chip.start.toString(),
                                    chip.end.toString(), chip.output.replace('\t', ' '),
                                    (rank + 1).toString(), cand.string.replace('\t', ' '),
                                    cand.type.toString()).joinToString("\t")); outChips.newLine()
                            }
                        }
                    }
                }
                outSegments?.let { w ->
                    segmentCap?.forEach { r ->
                        w.write(listOf(id, r.inputStart.toString(), r.inputEnd.toString(), r.reading,
                            r.surface.replace('\t', ' '), r.sources.joinToString("+"),
                            r.bestPoolRank.toString(), r.bestScore.toString(), r.latticeCost.toString(),
                            r.candidateType.toString(), r.expressionFeature.toString(),
                            r.marginVsRival?.toString() ?: "").joinToString("\t")); w.newLine()
                    }
                }
                outScores?.let { w ->
                    scoreCap?.forEachIndexed { idx, (s, sc, tr) ->
                        w.write(listOf(id, idx.toString(), s.replace('\t', ' '), sc.toString(),
                            tr.first.joinToString("/") { it.replace('\t', ' ').replace('/', '／') },
                            tr.second.joinToString("/")).joinToString("\t")); w.newLine()
                    }
                }
                outFeats?.let { w ->
                    featCap?.forEachIndexed { idx, (s, fm) ->
                        w.write(listOf(id, idx.toString(), s.replace('\t', ' '),
                            fm.entries.joinToString(" ") { "${it.key}=${it.value}" }).joinToString("\t")); w.newLine()
                    }
                }
                if (outLattice != null && cp != null) {
                    val bank = if (screenOn) ScreenContextStore.expressionBank("eval", System.currentTimeMillis()) else null
                    val nowMs = System.currentTimeMillis()
                    val bosNode = FindPath.probeBos()
                    outLattice.write(listOf(id, "-1", "0", "", "BOS", bosNode.adjustedScore.toString(),
                        bosNode.l.toString(), bosNode.r.toString(), "BOS", "BOS", "0.0", "0").joinToString("\t")); outLattice.newLine()
                    val connPairs = HashSet<Pair<Int, Int>>()
                    connPairs += bosNode.r.toInt() to bosNode.l.toInt()
                    for ((endPos, nodes) in cp.graph) {
                        for (node in nodes) {
                            val startPos = if (node.tango == "EOS") endPos - 1 else endPos - node.len
                            outLattice.write(listOf(id, startPos.toString(), endPos.toString(),
                                node.yomiUsed.replace('\t', ' '), node.tango.replace('\t', ' '),
                                node.adjustedScore.toString(), node.l.toString(), node.r.toString(),
                                node.candidateSource.name, node.mozcNodeType.name,
                                (bank?.feature(node.tango, nowMs) ?: 0.0).toString(), node.mozcAttributes.toString()).joinToString("\t"))
                            outLattice.newLine()
                            connPairs += node.r.toInt() to node.l.toInt()
                        }
                    }
                    // 接続コストは隣接しうる (r,l) の組だけ出す（位置ごとに終わるノードの r × 始まるノードの l）
                    val adjPairs = HashSet<Pair<Int, Int>>()
                    val startsAt = HashMap<Int, MutableSet<Int>>()
                    for ((endPos, nodes) in cp.graph) for (node in nodes) {
                        val startPos = if (node.tango == "EOS") endPos - 1 else endPos - node.len
                        startsAt.getOrPut(startPos) { HashSet() } += node.l.toInt()
                    }
                    adjPairs += bosNode.r.toInt() to bosNode.l.toInt()
                    for (l in startsAt[0].orEmpty()) adjPairs += bosNode.r.toInt() to l
                    for ((endPos, nodes) in cp.graph) {
                        val ls = startsAt[endPos].orEmpty()
                        if (ls.isEmpty()) continue
                        for (node in nodes) for (l in ls) adjPairs += node.r.toInt() to l
                    }
                    for ((r, l) in adjPairs) {
                        outConn?.write("$id\t$r\t$l\t${cp.cm.cost(r, l)}\n")
                    }
                }
                outPool.write(listOf(id, category, golds[0], poolRank, deepRank,
                    (pool.firstOrNull()?.string ?: "").replace('\t', ' '), finalTop.replace('\t', ' '),
                    goldCost?.toString() ?: "", pool.firstOrNull()?.score?.toString() ?: "",
                    deepWorstCost?.toString() ?: "", deepCount.toString(),
                    goldSegs.toString(), diffSpans.toString()).joinToString("\t"))
                outPool.newLine()
                n++
                if (n % 200 == 0) {
                    org.mockito.Mockito.clearInvocations(dc.userDict)
                    outPool.flush(); outStages.flush(); outChips?.flush()
                    println("root-measure $n counts=$counts")
                }
            }
        } finally {
            SumireLmGate.stageSink = null
            SumireLmGate.scoreSink = null
            SumireLmGate.debugSink = null
            SumireLmGate.segmentSink = null
            LatticeLmCost.table = null
            if (screenOn) { ContextLexicon.provider = null; ScreenContextStore.clear() }
            outPool.close(); outStages.close(); outPoolList?.close(); outScores?.close(); outFeats?.close(); outSegments?.close(); outLattice?.close(); outConn?.close(); outChips?.close()
        }
        println("root-measure total $n counts=$counts")
    }
}
