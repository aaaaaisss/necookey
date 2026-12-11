package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ExactInputCandidatePromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.BunsetsuAnalyzer
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.NecookeyCandidateBarConfig
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.CandidateReranker
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.CandidateRerankers
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon
import com.kazumaproject.markdownhelperkeyboard.converter.graph.LearnedSingleCharPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistoryStage
import com.kazumaproject.markdownhelperkeyboard.learning.session.ConversionLearningSession
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearningFragment
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 変換ミスの記録（correction-log-all.tsv、リポジトリの外）の各行で、正解が実機上段の何位か。3 つの指標（2026-11-15 B1）:
 *  - **no-learning**: 学習なし（従来の指標）。
 *  - **replay**: 記録を時系列（ファイルは新しい順なので逆順）に流し、各行を測ってから、その行の確定を学習辞書（メモリ版）に書く。
 *    行の時刻は記録に無いので等間隔 [STEP_MS]（約 10 日で 180 行）と仮定。先頭が学習語で外れたら端末と同じく ×0.1（無視の減点）。
 *  - **leave-one-out**: ほかの全行を時系列で学習した状態（時計はその行の時刻、後の行は新しいまま）で各行を測る。
 * 学習の書き方は端末に寄せた近似: 正解の経路の文節（BunsetsuAnalyzer）ごとに、最初の 1 位と違う文節だけ選んだことにして
 * ConversionLearningSession に渡す（句・全体は 12 字以下）。正解が候補に無ければ全体を 1 つ（12 字以下だけ学習）。
 * 再現していないもの: 区切りの学習（LearnedBoundaries・LearnedChipSplit）・打ち直し・予測からの選択・後続語・画面文脈
 * （記録に文脈の文字列が無いので文脈の効果はこの評価では測れない）。
 */
class CorrectionRankEvalTest {
    private class Row(val reading: String, val shown: String, val correct: String, val kind: String)

    private class Measured(val list: List<Candidate>, val segs: Map<String, List<CandidateConversionSegment>>, val split: Map<String, List<Int>>, val final: String? = null) {
        val strings = list.map { it.string }
        fun rank(correct: String): Int = strings.indexOf(correct)
    }

    @Test
    fun rankCorrections() {
        // NK_CORR_LOG = 記録と同じ形の tsv（読み・出力・正解・種類…、新しい順）。NK_CORR_OUT = 結果の置き場所、NK_CORR_TAG = ファイル名の印。
        val log = (System.getenv("NK_CORR_LOG")?.takeIf { it.isNotBlank() }?.let { listOf(File(it)) }
            ?: listOf(File("../../correction-log-all.tsv"), File("../correction-log-all.tsv"))).firstOrNull { it.isFile }
        assumeTrue(log != null)
        val outDir = (System.getenv("NK_CORR_OUT")?.takeIf { it.isNotBlank() }?.let { File(it) }
            ?: log!!.absoluteFile.parentFile.resolve("eval")).also { it.mkdirs() }
        // NK_KNOBS=k=v,...（SumireNbestDumpTest と同じ。odd=3000,oddk=300,oddb=1000 で端末の変な読みの罰）
        System.getenv("NK_KNOBS")?.split(',')?.filter { '=' in it }?.forEach { kv -> ConversionKnobs.set(kv.substringBefore('='), kv.substringAfter('=')) }
        val tag = System.getenv("NK_CORR_TAG")?.takeIf { it.isNotBlank() } ?: "1115c"
        // NK_RERANK_DIR があれば実機と同じく並べ替えの 1 位（学習・ユーザー辞書が先頭なら並べ替えない）も測る（final 列）。
        val reranker = System.getenv("NK_RERANK_DIR")?.takeIf { it.isNotBlank() }?.let { CandidateRerankers.load(File(it)) }
        val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}]")
        val rows = log!!.readLines().mapNotNull { line ->
            val c = line.split('\t')
            if (c.size < 5) return@mapNotNull null
            val (reading, shown, correct, kind) = c
            if (reading.isBlank() || correct.isBlank() || emoji.containsMatchIn(correct)) null else Row(reading, shown, correct, kind)
        }
        val n = rows.size
        // ファイルは新しい順。時系列 = 逆順。chrono[k] = ファイルの行番号。
        val chrono = (n - 1 downTo 0).toList()
        val now0 = System.currentTimeMillis()
        fun timeOf(fileIdx: Int): Long = now0 - fileIdx.toLong() * STEP_MS // ファイル先頭（最新）が now0

        val table = DeviceConfigConversion.latticeTableFile()
        val conv = DeviceConfigConversion()
        val engine = conv.newEngine()
        LatticeLmCost.table = table?.inputStream()?.use { LatticeLmCost.load(it) }
        ContextLexicon.provider = null
        val savedClock = LearningScorePolicy.clock
        try {
            // 1) 学習なし。ついでに各行の学習内容（文節）を作る。
            val base = rows.map { measure(conv, engine, it.reading, null, reranker) }
            val fragments = rows.indices.map { i -> fragmentsOf(rows[i], base[i]) }

            // NK_CORR_MODES="名前:1c=0,stem=1;..." 学習の設定ごとに replay / leave-one-out を測る（1c = 読み 1 字の学習語を長い入力でも使う、
            // stem = 文節の語幹も覚える）。既定は今の設定 1 つ。
            val modes = (System.getenv("NK_CORR_MODES")?.takeIf { it.isNotBlank() } ?: "cur:").split(';').filter { it.isNotBlank() }
            for (mode in modes) {
            val mname = mode.substringBefore(':')
            val kv = mode.substringAfter(':', "").split(',').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            LearnedSingleCharPolicy.allowInLongerInput = kv["1c"]?.let { it == "1" } ?: false
            ConversionLearningSession.stemLearning = kv["stem"]?.let { it == "1" } ?: true
            val pcapDefault = ConversionLearningSession.maxPhraseBunsetsu
            kv["pcap"]?.toIntOrNull()?.let { ConversionLearningSession.maxPhraseBunsetsu = if (it <= 0) Int.MAX_VALUE else it }
            // 2) replay
            val replayRank = IntArray(n)
            val replayFinal = Array(n) { "" }
            val looFinal = Array(n) { "" }
            run {
                val repo = LearnRepository(InMemoryLearnDao())
                for (fi in chrono) {
                    val t = timeOf(fi)
                    LearningScorePolicy.clock = { t }
                    val m = measure(conv, engine, rows[fi].reading, repo, reranker)
                    replayRank[fi] = m.rank(rows[fi].correct)
                    replayFinal[fi] = m.final.orEmpty()
                    runBlocking {
                        val top = m.list.firstOrNull()
                        if (top != null && top.string != rows[fi].correct && top.type == CANDIDATE_TYPE_LEARNED_DICTIONARY) {
                            repo.applyIgnoredReturningPrevious(listOf(rows[fi].reading to top.string), LearningScorePolicy.IGNORED_FACTOR_CONVERSION, t)
                        }
                        learn(repo, rows[fi].reading, fragments[fi], t)
                    }
                }
            }

            // 3) leave-one-out
            val looRank = IntArray(n)
            for (i in 0 until n) {
                val repo = LearnRepository(InMemoryLearnDao())
                runBlocking { for (fj in chrono) if (fj != i) learn(repo, rows[fj].reading, fragments[fj], timeOf(fj)) }
                val t = timeOf(i)
                LearningScorePolicy.clock = { t }
                val ml = measure(conv, engine, rows[i].reading, repo, reranker)
                looRank[i] = ml.rank(rows[i].correct)
                looFinal[i] = ml.final.orEmpty()
            }

            fun rankStr(idx: Int) = if (idx < 0) "NF" else (idx + 1).toString()
            fun counts(r: IntArray): String {
                val r1 = r.count { it == 0 }; val r3 = r.count { it in 0..2 }; val r10 = r.count { it in 0..9 }; val nf = r.count { it < 0 }
                return "rank1=$r1 top3=$r3 top10=$r10 notFound=$nf"
            }
            val baseRank = IntArray(n) { base[it].rank(rows[it].correct) }
            val sb = StringBuilder("reading\tcorrect\trank\ttop1\tkind\ttop10\n")
            val sbl = StringBuilder("reading\tcorrect\tnolearn\treplay\tloo\tkind\tfinal_nolearn\tfinal_replay\tfinal_loo\n")
            for (i in 0 until n) {
                val s = base[i].strings
                sb.append("${rows[i].reading}\t${rows[i].correct}\t${rankStr(baseRank[i])}\t${s.firstOrNull() ?: ""}\t${rows[i].kind}\t${s.take(10).joinToString(" | ")}\n")
                sbl.append("${rows[i].reading}\t${rows[i].correct}\t${rankStr(baseRank[i])}\t${rankStr(replayRank[i])}\t${rankStr(looRank[i])}\t${rows[i].kind}\t${base[i].final.orEmpty()}\t${replayFinal[i]}\t${looFinal[i]}\n")
            }
            File(outDir, "corrections-rank-$tag.tsv").writeText(sb.toString())
            File(outDir, "corrections-rank-learn-$tag-$mname.tsv").writeText(sbl.toString())
            println("CORRECTION EVAL [$mname] n=$n (table ${table != null})")
            println("CORRECTION EVAL [$mname] no-learning ${counts(baseRank)}")
            println("CORRECTION EVAL [$mname] replay ${counts(replayRank)}")
            println("CORRECTION EVAL [$mname] leave-one-out ${counts(looRank)}")
            ConversionLearningSession.maxPhraseBunsetsu = pcapDefault
            if (reranker != null) {
                println("CORRECTION EVAL [$mname] final(=correct) no-learning ${rows.indices.count { base[it].final == rows[it].correct }} replay ${rows.indices.count { replayFinal[it] == rows[it].correct }} loo ${rows.indices.count { looFinal[it] == rows[it].correct }}")
            }
            }
            LearnedSingleCharPolicy.allowInLongerInput = false
            ConversionLearningSession.stemLearning = true
            // 4) 確定履歴の後段（UserHistory、2026-12-11）。端末では UserHistoryStage が有効だと自動学習の行はラティスに入らないので、
            // 2)/3) の学習辞書の replay/leave-one-out は効かない。後段はラティスの後なので、学習なしの測定（base）だけから再生できる。
            // uhw = 後段の比較を語の区切りで（2026-12-11 までの端末と同じ）、uhb = 文節（チップ）の区切りで。学習はどちらもチップの区切り。
            if (UserHistoryStage.enabled) {
                for (bun in listOf(false, true)) {
                    val name = if (bun) "uhb" else "uhw"
                    val (rep, loo) = userHistoryEval(rows, base, bun, ::timeOf, chrono)
                    fun c3(r: List<Pair<Int, String>>): String {
                        val rk = r.map { it.first }
                        return "rank1=${rk.count { it == 0 }} top3=${rk.count { it in 0..2 }} top10=${rk.count { it in 0..9 }} final=${rows.indices.count { r[it].second == rows[it].correct }}"
                    }
                    println("CORRECTION EVAL [$name] replay ${c3(rep)}")
                    println("CORRECTION EVAL [$name] leave-one-out ${c3(loo)}")
                    fun rs(idx: Int) = if (idx < 0) "NF" else (idx + 1).toString()
                    val sbu = StringBuilder("reading\tcorrect\tnolearn\treplay\tloo\tkind\tfinal_nolearn\tfinal_replay\tfinal_loo\n")
                    for (i in 0 until n) {
                        sbu.append("${rows[i].reading}\t${rows[i].correct}\t${rs(base[i].rank(rows[i].correct))}\t${rs(rep[i].first)}\t${rs(loo[i].first)}\t${rows[i].kind}\t${base[i].final.orEmpty()}\t${rep[i].second}\t${loo[i].second}\n")
                    }
                    File(outDir, "corrections-rank-learn-$tag-$name.tsv").writeText(sbu.toString())
                }
            }
        } finally {
            LearningScorePolicy.clock = savedClock
            LatticeLmCost.table = null
        }
    }

    private fun measure(conv: DeviceConfigConversion, engine: KanaKanjiEngine, reading: String, repo: LearnRepository?, reranker: CandidateReranker? = null): Measured {
        val segs = HashMap<String, List<CandidateConversionSegment>>()
        val res = runCatching { runBlocking { conv.conversion(engine, reading, segs = segs, learnRepository = repo) } }.getOrNull()
            ?: return Measured(emptyList(), emptyMap(), emptyMap())
        val seen = HashSet<String>()
        val list = ExactInputCandidatePromotionPolicy.promote(input = reading, candidates = res.candidates)
            .filter { it.length.toInt() == reading.length && seen.add(it.string) }
        for (c in list) if (c.conversionSegments.isNotEmpty()) segs.putIfAbsent(c.string, c.conversionSegments)
        // 並べ替えの 1 位（実機と同じ条件: 2〜32 字。学習・ユーザー辞書が先頭なら rerank は null = ラティスの 1 位）
        var final = list.firstOrNull()?.string
        if (reranker != null && reading.length in 2..NecookeyCandidateBarConfig.DEFAULT.maxRerankInputLength) {
            val segPool = LinkedHashMap<String, List<CandidateConversionSegment>>()
            val pool = runCatching { runBlocking { conv.conversion(engine, reading, SumireLmGate.POOL_SIZE, segPool, learnRepository = repo) } }.getOrNull()
            if (pool != null) {
                val d = SumireLmGate.rerank(reranker, reading, "", pool.candidates, { c -> segPool[c.string].orEmpty().ifEmpty { c.conversionSegments } })
                if (d != null) final = d.top.string
            }
        }
        return Measured(list, segs, res.splitPatternByCandidateString, final)
    }

    /** 候補 [s] の区間（語、または [bun] なら文節＝チップの区切り）。表記を綴っていない・読みを覆っていなければ null。 */
    private fun uhSegs(m: Measured, s: String, reading: String, bun: Boolean): List<UserHistory.Seg>? {
        val w = m.segs[s] ?: return null
        val out = if (bun) {
            BunsetsuAnalyzer.spansOf(reading.length, w, m.split[s].orEmpty())?.map { UserHistory.Seg(it.start, it.end, it.output) }
        } else {
            w.map { UserHistory.Seg(it.inputStart, it.inputEnd, it.output) }
        }
        return out?.takeIf { UserHistory.covers(reading, it) && it.joinToString("") { x -> x.surface } == s }
    }

    /** 端末の後段に渡る候補: 並べ替えの 1 位 → 変換候補の順。区切りの分からない先頭は 1 区間、ほかは外す（UserHistoryStage と同じ）。 */
    private fun uhCands(m: Measured, reading: String, bun: Boolean): Pair<List<UserHistory.Cand>, List<String>> {
        val order = LinkedHashSet<String>()
        m.final?.let { order += it }
        order += m.strings
        val out = ArrayList<UserHistory.Cand>()
        order.forEachIndexed { k, s ->
            val sg = uhSegs(m, s, reading, bun)
            if (sg != null) out += UserHistory.Cand(s, sg) else if (k == 0) out += UserHistory.Cand(s, listOf(UserHistory.Seg(0, reading.length, s)))
        }
        return out to order.toList()
    }

    /** 確定したチップ: 正解の文節（正解が候補に無い・区切りが分からなければ全体 1 つ）。 */
    private fun uhGold(row: Row, m: Measured): List<UserHistory.Seg> =
        uhSegs(m, row.correct, row.reading, true) ?: listOf(UserHistory.Seg(0, row.reading.length, row.correct))

    /** 出したもののチップ（候補のものなら文節、後段が作った候補ならその区間）。 */
    private fun uhShown(row: Row, m: Measured, c: UserHistory.Cand): List<UserHistory.Seg> =
        uhSegs(m, c.surface, row.reading, true) ?: c.segs

    /** (後段の後の正解の順位（0 始まり、無ければ -1）, 出した 1 位) を replay と leave-one-out で。 */
    private fun userHistoryEval(rows: List<Row>, base: List<Measured>, bun: Boolean, timeOf: (Int) -> Long, chrono: List<Int>): Pair<List<Pair<Int, String>>, List<Pair<Int, String>>> {
        val n = rows.size
        fun after(i: Int, h: UserHistory, t: Long): Pair<Pair<Int, String>, UserHistory.Cand?> {
            val (cs, order) = uhCands(base[i], rows[i].reading, bun)
            if (cs.isEmpty()) return (-1 to "") to null
            val pick = h.rewrite(rows[i].reading, cs, t)
            val shown = pick ?: cs.first()
            val list = listOf(shown.surface) + order.filter { it != shown.surface }
            return (list.indexOf(rows[i].correct) to shown.surface) to shown
        }
        val rep = arrayOfNulls<Pair<Int, String>>(n)
        run {
            val h = UserHistory()
            for (fi in chrono) {
                val t = timeOf(fi)
                val (res, shown) = after(fi, h, t)
                rep[fi] = res
                if (shown == null) continue
                val committed = if (shown.surface == rows[fi].correct) uhShown(rows[fi], base[fi], shown) else uhGold(rows[fi], base[fi])
                h.learn(rows[fi].reading, uhShown(rows[fi], base[fi], shown), committed, t)
            }
        }
        val loo = arrayOfNulls<Pair<Int, String>>(n)
        val firstShown = (0 until n).map { i -> uhCands(base[i], rows[i].reading, bun).first.firstOrNull() }
        for (i in 0 until n) {
            val h = UserHistory()
            for (fj in chrono) {
                if (fj == i) continue
                val shown = firstShown[fj] ?: continue
                val committed = if (shown.surface == rows[fj].correct) uhShown(rows[fj], base[fj], shown) else uhGold(rows[fj], base[fj])
                h.learn(rows[fj].reading, uhShown(rows[fj], base[fj], shown), committed, timeOf(fj))
            }
            loo[i] = after(i, h, timeOf(i)).first
        }
        return rep.map { it!! } to loo.map { it!! }
    }

    /** 端末で「正解を選んだ」ときに学習に渡る文節（近似、クラスの説明）。 */
    private fun fragmentsOf(row: Row, m: Measured): List<LearningFragment> {
        val idx = m.rank(row.correct)
        val cand = m.list.getOrNull(idx)
        val segs = m.segs[row.correct]
        val spans = if (cand != null && segs != null) {
            BunsetsuAnalyzer.spansOf(row.reading.length, segs, m.split[row.correct].orEmpty())
                ?.takeIf { sp -> sp.joinToString("") { it.output } == row.correct }
        } else null
        if (cand == null || spans == null) {
            return listOf(
                LearningFragment(row.reading, row.correct, candidateScore = 3000, candidateIndex = 1, explicitlySelected = true, unsplitWhole = true),
            )
        }
        val topSegs = m.list.firstOrNull()?.let { m.segs[it.string] }.orEmpty()
        // 選び直した文節: 1 位と違う文節（いまの 1 位が正解なら、記録の最初の表記に無い文節。それも無ければ全部）
        var changed = if (idx > 0) spans.filter { BunsetsuAnalyzer.outputForRange(topSegs, it.start, it.end) != it.output } else emptyList()
        if (changed.isEmpty()) changed = spans.filter { !row.shown.contains(it.output) }
        if (changed.isEmpty()) changed = spans
        return spans.map { sp ->
            LearningFragment(
                reading = row.reading.substring(sp.start, sp.end),
                output = sp.output,
                candidateScore = cand.score,
                candidateIndex = idx.coerceAtLeast(1),
                explicitlySelected = sp in changed,
            )
        }
    }

    private suspend fun learn(repo: LearnRepository, reading: String, fragments: List<LearningFragment>, t: Long) {
        val session = ConversionLearningSession()
        session.beginIfNeeded(reading)
        fragments.forEach { session.record(it.copy(candidateIndex = if (it.explicitlySelected) it.candidateIndex.coerceAtLeast(1) else 0)) }
        val entries = session.finish(learnFirstCandidate = false, timestamp = t)
        if (entries.isNotEmpty()) repo.upsertLearnedDataBatch(entries, allowJapaneseWithSymbolsAndNumbers = true)
    }

    companion object {
        /** 1 行あたりの間隔（記録に時刻が無い。約 10 日で 180 行と仮定）。 */
        const val STEP_MS = 80L * 60 * 1000
    }
}
