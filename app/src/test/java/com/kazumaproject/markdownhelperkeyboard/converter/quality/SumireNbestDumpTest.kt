package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.markdownhelperkeyboard.converter.hybrid.HybridChunkSelector
import com.kazumaproject.markdownhelperkeyboard.converter.hybrid.ScoredPath
import com.kazumaproject.markdownhelperkeyboard.converter.hybrid.ScreenPairSelector
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ExactInputCandidatePromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.NecookeyCandidateBarConfig
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenContextStore
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ScreenNames
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.EmptySystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.CandidateRerankers
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 変換精度評価用の N-best ダンプ（conv-eval ブランチ、ローカル JVM のみ。APK には入らない）。
 *
 * 実機（IMEService 既定設定）に合わせた点:
 *  - FindPath にシステム n-gram 辞書（assets/ngram/system_ngram.dat + system_ngram_unigram.dat、既定オン）を渡す。
 *    旧ハーネス（TestEngineFactory 既定）は EmptySystemNgramDictionary で、ここが実機との最大の差だった。
 *  - 2 段バー上段の変換結果 = CONVERSION モード = getCandidatesWithoutPredictionWithBunsetsu、
 *    n = max(n_best 既定 4, NecookeyCandidateBarConfig.conversionNBest 8) = 8、beam 20、省略検索なし、
 *    その後 ExactInputCandidatePromotionPolicy.promote。1 位 = 読み全体を覆う最初の候補。
 *  - リランカーのプール = queryRerankPool と同じ（同関数、n = SumireLmGate.POOL_SIZE = 50）。
 *  - ラティス辺コスト表（NK_LATTICE_COST）は実機既定オン。Mozc 境界チェックは buildEngine 内で ONLY_EDGE（実機と同じ）。
 *  - 人名・Wiki 辞書（実機では常時有効でラティスに入る）を入れる。NK_UTDICT=0 で外す。
 *  - 学習辞書・ユーザー辞書は使わない（新規インストール相当）。UT 候補リスト（mozcUT*）は既定オフ。
 *  - 旧ハーネス相当（.legacy）は同じエンジン（人名・Wiki あり）で n-gram だけ外す。完全な旧条件は NK_UTDICT=0 で別実行。
 *
 * 入力 NK_DUMP_IN: id, split, context, reading, expected...（先頭 4 列を使う。context 列はリランカーの左文脈）
 * 出力（すべて id, rank, surface, type, score, leftId, rightId, segs(読み:出力 を US 区切り)）:
 *  NK_DUMP_OUT           実機上段と同じ設定の候補（n=8、昇格後、読み全体の候補だけ）
 *  NK_DUMP_OUT.pool      リランカープール（n=50）
 *  NK_DUMP_OUT.legacy    旧ハーネス相当（n-gram なし、getCandidatesWithBunsetsuSeparation n=50、表は同じ）。NK_LEGACY=0 で省略
 *  NK_DUMP_OUT.rerank    NK_RERANK_DIR に CandidateRerankers が読める表（SUMIRE-LM なら meta.tsv ほか）があればプールの並べ替え結果（列 9 = スコア）
 * NK_NGRAM=0 でシステム n-gram を外す（比較用）。NK_DUMP_SHARD=i/n。1 呼び出し 30 秒で打ち切り。
 */
class SumireNbestDumpTest {
    /**
     * NK_CONFIGS="名前:キー=値,キー=値;名前2:..." なら設定ごとに 1 回ずつダンプする（出力は NK_DUMP_OUT.名前）。1 回の JVM で複数設定を比べる評価用。
     * キー: dinf（方言活用語尾ノード 0/1）dcost（語尾コスト）kdia（方言かな語 0/1）kpen（そのペナルティ）ha（は-merge ペナルティ）
     * hat（は-merge を時の名詞の後だけ 0/1）err（辞書表記の誤り修正 0/1）。
     */
    @Test
    fun dump() {
        // NK_DUMP_SETS="名前=入力tsv;名前2=..." と NK_DUMP_DIR なら入力ごとに DIR/名前/cands.tsv へ（tools/verify.sh 用。1 回の JVM で 179/reg/dia）
        val sets = System.getenv("NK_DUMP_SETS")?.takeIf { it.isNotBlank() }
        if (sets != null) {
            val dir = System.getenv("NK_DUMP_DIR")
            assumeTrue(!dir.isNullOrBlank())
            // NK_KNOBS=k=v,k=v でセットごとのダンプにも ConversionKnobs を効かせる（2026-12-08）
            // （reset は呼ばない: 既定値と違う値に戻す項目がある。指定した項目だけ変える）
            System.getenv("NK_KNOBS")?.split(',')?.filter { '=' in it }?.forEach { kv ->
                ConversionKnobs.set(kv.substringBefore('='), kv.substringAfter('='))
                println("knob ${kv}")
            }
            for (s in sets.split(';').filter { '=' in it }) {
                val out = File(dir, s.substringBefore('=')).apply { mkdirs() }
                dumpOne(File(out, "cands.tsv").path, s.substringAfter('='))
            }
            return
        }
        val configs = System.getenv("NK_CONFIGS")?.takeIf { it.isNotBlank() }
        if (configs == null) {
            dumpOne(System.getenv("NK_DUMP_OUT"))
            return
        }
        val base = System.getenv("NK_DUMP_OUT")
        assumeTrue(!base.isNullOrBlank())
        for (cfg in configs.split(';').filter { it.isNotBlank() }) {
            val name = cfg.substringBefore(':')
            ConversionKnobs.reset()
            cfg.substringAfter(':', "").split(',').filter { '=' in it }.forEach { kv ->
                ConversionKnobs.set(kv.substringBefore('='), kv.substringAfter('='))
            }
            println("config $name: ${ConversionKnobs.describe()}")
            dumpOne("$base.$name")
        }
        ConversionKnobs.reset()
    }

    private fun dumpOne(outPath: String?, inPath: String? = System.getenv("NK_DUMP_IN")) {
        assumeTrue(!inPath.isNullOrBlank() && !outPath.isNullOrBlank())
        val (si, sn) = (System.getenv("NK_DUMP_SHARD") ?: "0/1").split('/').map { it.toInt() }
        val ngramOn = System.getenv("NK_NGRAM") != "0"
        val legacyOn = System.getenv("NK_LEGACY") != "0"
        // NK_UTDICT=0 で人名・Wiki 辞書（実機では常時ラティスに入る）を外す（旧ハーネス相当）
        val utDict = System.getenv("NK_UTDICT") != "0"
        val dc = DeviceConfigConversion(useNgram = ngramOn, utDict = utDict)
        println("system ngram rules: ${dc.ngram.ruleCount}, use=$ngramOn")
        println("person/wiki dictionaries in lattice: $utDict")
        fun newEngine(): KanaKanjiEngine = dc.newEngine()
        var engine = newEngine()
        val pool = Executors.newCachedThreadPool { r -> Thread(r).also { it.isDaemon = true } }
        val userDict = dc.userDict
        val lcTable = System.getenv("NK_LATTICE_COST")?.takeIf { it.isNotBlank() }?.let { p ->
            File(p).inputStream().use { LatticeLmCost.load(it) }
                .also { println("lattice cost table: ${it.wordCount} words, ${it.pairCount} pairs") }
        }
        LatticeLmCost.table = lcTable
        val reranker = System.getenv("NK_RERANK_DIR")?.takeIf { it.isNotBlank() }?.let { CandidateRerankers.load(File(it)) }
        println("reranker: ${if (reranker != null) "loaded" else "none"}")
        val deviceN = DeviceConfigConversion.DEVICE_N

        val outDev = File(outPath!!).bufferedWriter()
        val outPool = File("$outPath.pool").bufferedWriter()
        val outLegacy = if (legacyOn) File("$outPath.legacy").bufferedWriter() else null
        val outRr = reranker?.let { File("$outPath.rerank").bufferedWriter() }
        // 選び分けの段（HybridChunkSelector）: NK_S9_PATHS = S9 の上位経路の表（/workspace/work/ov/s9p_2.tsv の形:
        // セット名 \t id \t 差 \t 上位の表記 \t cost|end:表記\u001fend:表記 ...）。セット名は出力先のディレクトリ名。
        val setName = File(outPath).parentFile?.name.orEmpty()
        val s9Paths: Map<String, List<ScoredPath>> = System.getenv("NK_S9_PATHS")?.takeIf { it.isNotBlank() }?.let { p ->
            File(p).readLines().mapNotNull { l ->
                val f = l.split('\t')
                if (f.size < 5 || f[0] != setName) return@mapNotNull null
                f[1] to f.drop(4).mapNotNull { col ->
                    val cost = col.substringBefore('|').toDoubleOrNull() ?: return@mapNotNull null
                    ScoredPath(cost, col.substringAfter('|').split('\u001F').map { w ->
                        ScoredPath.Seg(w.substringBefore(':').toInt(), w.substringAfter(':'))
                    })
                }
            }.toMap()
        }.orEmpty()
        val screenOn = System.getenv("NK_SCREEN") == "1"
        // NK_NAMES=1: 画面の人名・地名（ScreenNames）を入れ、古典の最終 1 位に当てた結果を .names に（id, 最終, 替えた区間, 見つけた区間）
        ScreenNames.enabled = System.getenv("NK_NAMES") == "1"
        ScreenNames.clearRecent()
        val outNames = if (ScreenNames.enabled) File("$outPath.names").bufferedWriter() else null
        // NK_SCREEN_FIXED: 画面の列が空の行にも、この文を画面の文として入れる（名前だらけの画面で既存セットが壊れないかの確認）
        val fixedScreen = System.getenv("NK_SCREEN_FIXED").orEmpty()
        // NK_FEAT=1: 並べ替えの特徴量（プール先頭＝ラティス 1 位と並べ替え後の上位 5）を .feat に（歯止め・手がかり表の評価用）
        val outFeat = if (reranker != null && System.getenv("NK_FEAT") == "1") File("$outPath.feat").bufferedWriter() else null
        var featId = ""
        val outPsc = if (outFeat != null) File("$outPath.psc").bufferedWriter() else null
        // NK_FEAT_ALL=1（識別学習用、2026-12-10）: プール全候補の特徴量を .fall（バイナリ: id UTF, n int, n×K float、キー順は .fall.keys）。
        // セット名が tr で始まるときは学習モード: 実機上段・.pool・.rerank・.feat を書かない（速さ）。
        val trainMode = setName.startsWith("tr")
        val outAll = if (outFeat != null && System.getenv("NK_FEAT_ALL") == "1")
            java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream("$outPath.fall"), 1 shl 16)) else null
        var allKeys: List<String>? = null
        SumireLmGate.debugSink = if (outFeat == null) null else { pool, inputs, feats, scores, order ->
            for (k in pool.indices) {
                outPsc!!.write(listOf(featId, k, order.indexOf(k), pool[k].string, pool[k].score, "%.4f".format(scores[k]),
                    inputs[k].tokens.joinToString("|"), inputs[k].readings.joinToString("|")).joinToString("\t"))
                outPsc.newLine()
            }
            if (outAll != null && feats != null) {
                val ks = allKeys ?: feats.firstOrNull()?.keys?.sorted()?.also { allKeys = it; File("$outPath.fall.keys").writeText(it.joinToString("\n") + "\n") } ?: emptyList()
                outAll.writeUTF(featId); outAll.writeInt(pool.size); outAll.writeInt(ks.size)
                for (k in pool.indices) { val f = feats.getOrNull(k).orEmpty(); for (key in ks) outAll.writeFloat((f[key] ?: 0.0).toFloat()) }
            }
            val idx = if (trainMode) emptyList() else (listOf(0) + order.take(5)).distinct()
            for (k in idx) {
                val f = feats?.getOrNull(k).orEmpty()
                outFeat.write(listOf(featId, k, order.indexOf(k), pool[k].string, inputs[k].tokens.joinToString("|"), inputs[k].readings.joinToString("|"),
                    "%.4f".format(scores[k]), f.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${"%.4f".format(it.value)}" }).joinToString("\t"))
                outFeat.newLine()
            }
        }
        val outHy = if (reranker != null && System.getenv("NK_S9_PATHS") != null) File("$outPath.hybrid").bufferedWriter() else null
        var n = 0
        val t0 = System.nanoTime()

        fun call(id: String, reading: String, block: suspend (KanaKanjiEngine) -> BunsetsuCandidateResult): BunsetsuCandidateResult? {
            val eng = engine
            val fut = pool.submit<BunsetsuCandidateResult> { runBlocking { block(eng) } }
            return try {
                fut.get(30, TimeUnit.SECONDS)
            } catch (e: TimeoutException) {
                fut.cancel(true); File("$outPath.skipped").appendText("$id\t$reading\n")
                engine = newEngine(); null
            } catch (e: Throwable) {
                System.err.println("fail $id: $e"); null
            }
        }

        fun write(w: BufferedWriter, id: String, reading: String, cands: List<Candidate>, segs: Map<String, List<CandidateConversionSegment>>, limit: Int, extra: (Int) -> String? = { null }) {
            val seen = HashSet<String>()
            cands.filter { it.length.toInt() == reading.length && seen.add(it.string) }.take(limit).forEachIndexed { r, cand ->
                val sg = segs[cand.string].orEmpty().ifEmpty { cand.conversionSegments }.joinToString("\u001F") {
                    reading.substring(it.inputStart.coerceIn(0, reading.length), it.inputEnd.coerceIn(0, reading.length)) + ":" + it.output
                }
                val cols = mutableListOf<Any>(id, r, cand.string.replace('\t', ' '), cand.type, cand.score, cand.leftId ?: "", cand.rightId ?: "", sg)
                extra(r)?.let { cols += it }
                w.write(cols.joinToString("\t")); w.newLine()
            }
        }

        File(inPath!!).readLines().forEachIndexed { li, line ->
            if (li % sn != si) return@forEachIndexed
            val c = line.split('\t')
            if (c.size < 4 || c[3].isEmpty()) return@forEachIndexed
            val id = c[0]
            val reading = c[3]
            val leftContext = c[2].takeLast(NecookeyCandidateBarConfig.DEFAULT.maxLeftContextChars)
            File("$outPath.progress").writeText("$id\t$reading\n")
            dc.useNgram = ngramOn
            featId = id
            // NK_SCREEN=1: 列 6（c[5]）の文を画面の文（ユーザー補助が読んだもの）として、実機と同じ ScreenContextStore → ContextLexicon で
            // ラティスに入れ、並べ替えの守り（isContextWord）と選び分けの守り（protect）にも渡す（2026-12-08、eval/sets/screen1208.tsv）。
            var ctxWord: ((String) -> Boolean)? = null
            var ctxLex: ContextLexicon? = null
            if (screenOn) {
                ScreenContextStore.clear()
                val sc = c.getOrNull(5).orEmpty().ifEmpty { fixedScreen }
                val now = System.currentTimeMillis()
                val lex = if (sc.isNotEmpty()) {
                    ScreenContextStore.onKeyboardShown("eval")
                    ScreenContextStore.recordScreen("eval", listOf(sc), now)
                    ScreenContextStore.lexicon("eval", now)
                } else null
                ContextLexicon.provider = { lex }
                ctxWord = lex?.let { l -> { t: String -> l.wordBonus(t) > 0 } }
                ctxLex = lex
            }

            // 1) 実機上段（CONVERSION, n=8）
            val segDev = LinkedHashMap<String, List<CandidateConversionSegment>>()
            var devTop: Candidate? = null
            if (!trainMode) call(id, reading) { e -> dc.conversion(e, reading, deviceN, segDev) }?.let { res ->
                val promoted = ExactInputCandidatePromotionPolicy.promote(input = reading, candidates = res.candidates)
                devTop = promoted.firstOrNull { it.length.toInt() == reading.length }
                write(outDev, id, reading, promoted, segDev, deviceN)
            }
            // 2) リランカープール（n=50）
            val segPool = LinkedHashMap<String, List<CandidateConversionSegment>>()
            val poolRes = call(id, reading) { e -> dc.conversion(e, reading, SumireLmGate.POOL_SIZE, segPool) }
            if (!trainMode) poolRes?.let { write(outPool, id, reading, it.candidates, segPool, SumireLmGate.POOL_SIZE) }
            var clsTop: Candidate? = devTop
            // 3) リランカー（表があれば。実機の適用条件: 2〜32 文字・ひらがな(+記号)のみ）
            if (reranker != null && poolRes != null && reading.length in 2..NecookeyCandidateBarConfig.DEFAULT.maxRerankInputLength) {
                val d = SumireLmGate.rerank(reranker, reading, leftContext, poolRes.candidates, { cand -> segPool[cand.string].orEmpty() }, isContextWord = ctxWord)
                if (trainMode) Unit else if (d != null) write(outRr!!, id, reading, d.ranked, segPool, SumireLmGate.POOL_SIZE) { r -> "%.4f".format(d.scores.getOrElse(r) { Double.NaN }) }
                else write(outRr!!, id, reading, poolRes.candidates, segPool, SumireLmGate.POOL_SIZE)
                clsTop = d?.top ?: poolRes.candidates.firstOrNull { it.length.toInt() == reading.length } ?: devTop
                // 選び分けの段（実機と同じく、並べ替えが走り学習/ユーザー辞書で守られていないときだけ）
                if (outHy != null) {
                    val paths = s9Paths[id]
                    val lat = devTop
                    val top = if (d != null && paths != null && lat != null && d.top.string != lat.string &&
                        S9AcceptsReading(reading) && HybridChunkSelector.agreesWithLattice(lat.string, paths, rerankTop = d.top.string)
                    ) lat else d?.top
                    val merged = if (top != null && paths != null && S9AcceptsReading(reading)) {
                        val seen = HashSet<String>()
                        val poolEntries = poolRes.candidates.asSequence()
                            .filter { it.length.toInt() == reading.length && seen.add(it.string) }
                            .take(SumireLmGate.POOL_SIZE)
                            .mapNotNull { c -> segPool[c.string].orEmpty().ifEmpty { c.conversionSegments }.takeIf { it.isNotEmpty() }?.let { HybridChunkSelector.PoolEntry(c.score, it) } }
                            .toList()
                        HybridChunkSelector.select(reading, segPool[top.string].orEmpty().ifEmpty { segDev[top.string].orEmpty() }.ifEmpty { top.conversionSegments }, poolEntries, paths, 2000.0, protect = ctxWord)
                    } else null
                    var fin = merged?.string ?: top?.string ?: poolRes.candidates.firstOrNull { it.length.toInt() == reading.length }?.string.orEmpty()
                    var note = merged?.replaced?.joinToString(" ") { "${it.classical}/${it.other}" }.orEmpty()
                    val finSegs = merged?.segments ?: top?.let { t -> segPool[t.string].orEmpty().ifEmpty { segDev[t.string].orEmpty() }.ifEmpty { t.conversionSegments } }
                    var curSegs = finSegs
                    screenPair(ctxLex, paths, fin, finSegs, poolRes.candidates, segPool, reading)?.let { fin = it.string; curSegs = it.segments; note += " scr:" + it.replaced.joinToString(" ") { r -> "${r.from}/${r.to}" } }
                    kanaRestore(paths, curSegs, poolRes.candidates, segPool, reading)?.let { fin = it.string; note += " tsg:" + it.replaced.joinToString(" ") { r -> r.other } }
                    outHy.write(listOf(id, fin, note).joinToString("\t")); outHy.newLine()
                }
            }
            // 3b) 並べ替えをしない長い読み（33 字以上）: 古典の 1 位（実機上段の先頭）のまま文節ごとの選び分けだけ（実機と同じ）
            if (outHy != null && poolRes != null && reading.length > NecookeyCandidateBarConfig.DEFAULT.maxRerankInputLength) {
                val lat = devTop
                val paths = s9Paths[id]
                val first = poolRes.candidates.firstOrNull { it.length.toInt() == reading.length }
                val protectedTop = first == null || first.type == com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY ||
                    first.type == com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
                val merged = if (lat != null && paths != null && !protectedTop && S9AcceptsReading(reading)) {
                    val seen = HashSet<String>()
                    val poolEntries = poolRes.candidates.asSequence()
                        .filter { it.length.toInt() == reading.length && seen.add(it.string) }
                        .take(SumireLmGate.POOL_SIZE)
                        .mapNotNull { c -> segPool[c.string].orEmpty().ifEmpty { c.conversionSegments }.takeIf { it.isNotEmpty() }?.let { HybridChunkSelector.PoolEntry(c.score, it) } }
                        .toList()
                    HybridChunkSelector.select(reading, segPool[lat.string].orEmpty().ifEmpty { segDev[lat.string].orEmpty() }.ifEmpty { lat.conversionSegments }, poolEntries, paths, 2000.0, protect = ctxWord)
                } else null
                var fin = merged?.string ?: lat?.string.orEmpty()
                var note = merged?.replaced?.joinToString(" ") { "${it.classical}/${it.other}" }.orEmpty()
                val finSegs = merged?.segments ?: lat?.let { t -> segPool[t.string].orEmpty().ifEmpty { segDev[t.string].orEmpty() }.ifEmpty { t.conversionSegments } }
                var curSegs = finSegs
                if (!protectedTop) screenPair(ctxLex, paths, fin, finSegs, poolRes.candidates, segPool, reading)?.let { fin = it.string; curSegs = it.segments; note += " scr:" + it.replaced.joinToString(" ") { r -> "${r.from}/${r.to}" } }
                if (!protectedTop) kanaRestore(paths, curSegs, poolRes.candidates, segPool, reading)?.let { fin = it.string; note += " tsg:" + it.replaced.joinToString(" ") { r -> r.other } }
                outHy.write(listOf(id, fin, note).joinToString("\t")); outHy.newLine()
            }
            // 3c) 画面の人名・地名（古典の最終 1 位に当てる）
            if (outNames != null) {
                val cls = clsTop
                val ms = ScreenNames.matchesFor(reading)
                var fin = cls?.string.orEmpty()
                var note = ""
                if (cls != null) {
                    val segs = segPool[cls.string].orEmpty().ifEmpty { segDev[cls.string].orEmpty() }.ifEmpty { cls.conversionSegments }
                    ScreenNames.select(reading, segs, ms, isScreenWord = { t -> (ctxLex?.wordBonus(t) ?: 0) > 0 })?.let { r ->
                        fin = r.string
                        note = r.replaced.joinToString(" ") { "${it.from}/${it.to}" }
                    }
                }
                val dbg = ms.joinToString(" ") { m -> "${m.start}-${m.end}:${m.surface}:${m.kind}:${if (m.dictName) 1 else 0}:${m.common.joinToString(",")}" }
                outNames.write(listOf(id, fin, note, dbg).joinToString("\t")); outNames.newLine()
            }
            // 4) 旧ハーネス相当
            if (outLegacy != null) {
                dc.useNgram = false
                val segL = LinkedHashMap<String, List<CandidateConversionSegment>>()
                call(id, reading) { e ->
                    e.getCandidatesWithBunsetsuSeparation(
                        input = reading, n = 50,
                        mozcUtPersonName = false, mozcUTPlaces = false, mozcUTWiki = false,
                        mozcUTNeologd = false, mozcUTWeb = false,
                        userDictionaryRepository = userDict, learnRepository = null,
                        candidateSegmentCollector = segL,
                    )
                }?.let { write(outLegacy, id, reading, it.candidates, segL, 50) }
                dc.useNgram = ngramOn
            }
            n++
            // userDict は mockito の mock で、呼び出しを全部（引数の候補・グラフごと）記録して溜める → 数万文で GC 詰まり（2026-12-10）
            if (n % 200 == 0) org.mockito.Mockito.clearInvocations(userDict)
            if (n % 20 == 0) {
                listOfNotNull(outDev, outPool, outLegacy, outRr, outHy, outNames).forEach { it.flush() }
                println("dumped $n in ${(System.nanoTime() - t0) / 1_000_000_000}s")
            }
        }
        listOfNotNull(outDev, outPool, outLegacy, outRr, outHy, outFeat, outPsc, outNames).forEach { it.close() }
        outAll?.close()
        ScreenNames.enabled = ScreenNames.DEFAULT_ON
        SumireLmGate.debugSink = null
        LatticeLmCost.table = null
        if (screenOn) { ContextLexicon.provider = null; ScreenContextStore.clear() }
        println("dumped $n total in ${(System.nanoTime() - t0) / 1_000_000_000}s")
    }
}

/** 実機の IMEService.screenPairMerge と同じ（学習辞書なし）。 */
internal fun screenPair(
    lex: ContextLexicon?,
    paths: List<ScoredPath>?,
    fin: String,
    finSegs: List<CandidateConversionSegment>?,
    poolCands: List<Candidate>,
    segPool: Map<String, List<CandidateConversionSegment>>,
    reading: String,
): ScreenPairSelector.Result? {
    if (lex == null || paths.isNullOrEmpty() || finSegs.isNullOrEmpty() || !S9AcceptsReading(reading)) return null
    val seen = HashSet<String>()
    var topCost: Int? = null
    val pool = poolCands.asSequence()
        .filter { it.length.toInt() == reading.length && seen.add(it.string) }
        .take(SumireLmGate.POOL_SIZE)
        .mapNotNull { c ->
            if (c.string == fin) topCost = c.score
            segPool[c.string].orEmpty().ifEmpty { c.conversionSegments }.takeIf { it.isNotEmpty() }?.let { HybridChunkSelector.PoolEntry(c.score, it) }
        }.toList()
    return ScreenPairSelector.select(finSegs, topCost, pool, { t, prev -> lex.pairToken(t, prev) }, paths)
}

/** 実機の IMEService.kanaRepairRestore と同じ。 */
internal fun kanaRestore(
    paths: List<ScoredPath>?,
    finSegs: List<CandidateConversionSegment>?,
    poolCands: List<Candidate>,
    segPool: Map<String, List<CandidateConversionSegment>>,
    reading: String,
): HybridChunkSelector.Result? {
    if (paths.isNullOrEmpty() || finSegs.isNullOrEmpty() || !S9AcceptsReading(reading)) return null
    val lat = poolCands.firstOrNull { it.length.toInt() == reading.length } ?: return null
    val latSegs = segPool[lat.string].orEmpty().ifEmpty { lat.conversionSegments }
    if (latSegs.isEmpty()) return null
    return HybridChunkSelector.restoreKanaRepair(reading, finSegs, latSegs, paths)
}

/** S9Engine.acceptsReading と同じ（かなと 、。！？「」・ だけ、60 字以下）。テストは Android の S9Engine を読み込まない。 */
internal fun S9AcceptsReading(reading: String): Boolean {
    if (reading.isEmpty() || reading.length > 60) return false
    var kana = 0
    for (c in reading) {
        when {
            c in '\u3041'..'\u3096' || c in '\u30A1'..'\u30FA' || c == 'ー' || c == 'ゝ' || c == 'ゞ' -> kana++
            c == '、' || c == '。' || c == '！' || c == '？' || c == '「' || c == '」' || c == '・' -> Unit
            else -> return false
        }
    }
    return kana > 0
}
