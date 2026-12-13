package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * 雰囲気（話題）ベクトル（2026-12-11）: 口語コーパス（おーぷん2ちゃんねる）の「語 × 前後 3 文の語」の共起 → PPMI → SVD 36 次元の
 * 単位ベクトル（assets の topic_vec: words.txt 5 万語、vec.i8 = 語 × 36 の INT8 /127。本文は含まない）で、
 * 文脈（左文脈・最近の確定・画面の語、新しいほど重い加重平均）の話題に近い漢字の候補へ加点する。
 * 端末ではアセット topic_vec/topic.nkt（[SortedKeyTable] の NKT1、語の UTF-8 順に並べ替えたベクトル、無圧縮）を mmap して引く（2026-12-13）。
 * 語 = 漢字の連なり（1〜6 字）とカタカナの連なり（2〜10 字）。
 * 効かせるのは [DependencyCue] と同じく「読みの区切りが 1 位と同じで、違う語がどれも漢字↔漢字（共通の頭と尻を除いた中身が漢字だけ）」の候補だけ。
 * ひらがな候補・学習/ユーザー辞書の候補・1 位の違う語が文脈にそのまま有る文（画面の語を守る）・画面の人名には効かせない。
 * 特徴 f = 候補の違う語の平均内積 − 1 位の違う語の平均内積（文脈には候補どうしで共通の語も重み [ownWeight] で入れる）。
 * 加点 [weight]×f が [margin] 以上で 1 位の点を超えた候補だけが上がる。
 * オフライン近似（screen1209・in/reg/dia/dev/conv/names、W 4〜8・M 0〜1 で同じ）: 直し 6（rel 3・top 3: 何曲・課程・異動）壊し 0、unr 変化 0。
 */
object TopicCue {
    const val DIM = 36
    const val TOPK = 16

    /** 語 → 行（[SortedKeyTable] の NKT1、値 = [DIM] バイトの INT8 ベクトル）。mmap のまま引く。 */
    class Table(private val keys: SortedKeyTable) {
        val size: Int get() = keys.size
        /** 語の行、無ければ -1。 */
        fun find(word: String): Int = keys.find(word)
        /** 行 [i] の [d] 次元目（INT8）。 */
        fun v(i: Int, d: Int): Byte = keys.byteAt(i, d)
    }

    @Volatile
    var data: Table? = null

    /** 内積の差 1 あたりの並べ替えの点（h56 の単位）。0 で切る。 */
    @Volatile
    var weight: Double = 6.0

    @Volatile
    var margin: Double = 0.5

    /** 画面の語の重み（左文脈の語 = 1）。 */
    @Volatile
    var screenWeight: Double = 0.5

    /** 候補どうしで共通の語（入力中の文の他の語）の重み。 */
    @Volatile
    var ownWeight: Double = 1.0

    /** 文脈ベクトルを対象の候補が見つかってから作る（提案 R3、2026-12-13）。false で従来どおり先に作る（結果は同じ）。 */
    @Volatile
    var lazyContext: Boolean = true

    /** 確認用（メモリだけ）: 加点で 1 位が替わった回数。 */
    @Volatile
    var promoted: Int = 0

    private val KEY = Regex("[\\u4e00-\\u9fff々〆ヶ]{1,6}|[\\u30a1-\\u30faー]{2,10}")
    private val HON = Regex("([\\u4e00-\\u9fff々〆ヶ]{1,6})(さん|様|さま|くん|君|ちゃん|氏|先生|殿)")
    private val KANJI_ONLY = Regex("^[\\u4e00-\\u9fff々〆ヶ]+$")
    private const val MAX_COMMITS = 8
    private const val COMMIT_DECAY = 0.8

    /**
     * [words] = words.txt（1 行 1 語、空行は数えない）、[vec] = vec.i8（語数 × [DIM] バイト）を NKT1 に変換する。
     * 同じ語が 2 度あれば後の行のベクトル。大きさが合わなければ null。
     */
    fun buildTable(words: InputStream, vec: InputStream): ByteArray? {
        val ws = words.bufferedReader(Charsets.UTF_8).readLines().filter { it.isNotEmpty() }
        val v = vec.readBytes()
        if (v.size != ws.size * DIM) return null
        val e = HashMap<String, ByteArray>(ws.size * 2)
        ws.forEachIndexed { i, w -> e[w] = v.copyOfRange(i * DIM, (i + 1) * DIM) }
        return SortedKeyTable.build(SortedKeyTable.KIND_TOPIC, DIM, e)
    }

    /** words.txt と vec.i8 をストリームから読む（テスト・評価用。表はヒープの [ByteBuffer]）。 */
    fun load(words: InputStream, vec: InputStream) {
        val b = buildTable(words, vec) ?: return
        loadMapped(ByteBuffer.wrap(b))
    }

    /** NKT1（端末はアセット topic_vec/topic.nkt を mmap した [ByteBuffer]）。 */
    fun loadMapped(buffer: ByteBuffer) {
        val t = SortedKeyTable(buffer)
        require(t.kind == SortedKeyTable.KIND_TOPIC && t.width == DIM) { "not a topic_vec table" }
        data = Table(t)
    }

    /** 評価用: [dir] に topic.nkt があれば map、無ければ words.txt と vec.i8 を読む。 */
    fun loadDir(dir: File) {
        val nkt = File(dir, FILE_NAME)
        if (nkt.isFile) loadMapped(SortedKeyTable.map(nkt))
        else File(dir, "words.txt").inputStream().use { w -> File(dir, "vec.i8").inputStream().use { v -> load(w, v) } }
    }

    const val FILE_NAME = "topic.nkt"

    internal fun keys(s: String, min2: Boolean = false, idx: Table): List<Int> =
        KEY.findAll(s).map { it.value }.filter { !it.startsWith("ー") && (!min2 || it.length >= 2) }.mapNotNull { w -> idx.find(w).takeIf { it >= 0 } }.toList()

    private fun addVec(acc: DoubleArray, t: Table, i: Int, w: Double) {
        for (d in 0 until DIM) acc[d] += w * t.v(i, d) / 127.0
    }

    private fun dot(t: Table, i: Int, c: DoubleArray): Double {
        var s = 0.0
        for (d in 0 until DIM) s += t.v(i, d) / 127.0 * c[d]
        return s
    }

    /** 文脈の和ベクトルと重みの和（語が無ければ null）。 */
    internal class Ctx(val sum: DoubleArray, val weight: Double, val texts: List<String>)

    internal fun context(t: Table, leftContext: String, lex: ContextLexicon?): Ctx? {
        // 敬称・印つきの名前だけ除く（印の無い漢字の並び KIND_PLAIN は普通の語も入るので除かない）
        val names = lex?.names?.filter { it.marked }?.map { it.surface }?.toHashSet() ?: emptySet<String>()
        val sum = DoubleArray(DIM)
        var tw = 0.0
        fun strip(s: String) = HON.replace(s, " ")
        val left = strip(leftContext)
        for (i in keys(left, idx = t)) { addVec(sum, t, i, 1.0); tw += 1.0 }
        val texts = ArrayList<String>()
        texts.add(leftContext)
        lex?.texts?.get(ContextLexicon.LAYER_COMMIT)?.let { c ->
            texts.add(c)
            val lines = c.split('\n').filter { it.isNotBlank() }.takeLast(MAX_COMMITS).asReversed()
            var w = COMMIT_DECAY
            for (l in lines) {
                for (i in keys(strip(l), idx = t)) { addVec(sum, t, i, w); tw += w }
                w *= COMMIT_DECAY
            }
        }
        lex?.texts?.get(ContextLexicon.LAYER_SCREEN)?.let { s ->
            texts.add(s)
            val seen = HashSet<Int>()
            for (line in s.split('\n')) {
                if (line in names) continue
                for (i in keys(line, true, t)) if (seen.add(i)) { addVec(sum, t, i, screenWeight); tw += screenWeight }
            }
        }
        return if (tw > 0.0) Ctx(sum, tw, texts) else null
    }

    private fun isKanji(c: Char) = c in '\u4e00'..'\u9fff' || c == '々' || c == '〆' || c == 'ヶ'

    /** 違う語どうしの、共通の頭と尻を除いた中身が両方とも漢字だけ。 */
    internal fun core(a: String, b: String): Boolean {
        var i = 0
        while (i < minOf(a.length, b.length) && a[i] == b[i]) i++
        var j = 0
        while (j < minOf(a.length, b.length) - i && a[a.length - 1 - j] == b[b.length - 1 - j]) j++
        return KANJI_ONLY.matches(a.substring(i, a.length - j)) && KANJI_ONLY.matches(b.substring(i, b.length - j))
    }

    /**
     * [scores] の 1 位と比べて、加点後に上回る候補があれば、その候補の点だけを加点後の値にする（他の点は触らない）。
     * 上げた候補の添字、無ければ -1。[isProtected] の候補（学習・ユーザー辞書）には効かせない。
     */
    fun promote(
        tokens: List<List<String>>, readings: List<List<String>>, scores: DoubleArray,
        leftContext: String, lex: ContextLexicon?, isProtected: (Int) -> Boolean = { false },
    ): Int {
        val t = data ?: return -1
        val w = weight
        if (w <= 0.0 || scores.size < 2) return -1
        val byScore = scores.indices.sortedWith(compareByDescending<Int> { scores[it] }.thenBy { it })
        val top = byScore[0]
        // 文脈ベクトルは、効かせる候補（漢字↔漢字の差し替え）が見つかってから作る（[lazyContext]、提案 R3、結果は同じ）
        var ctxOrNull: Ctx? = if (lazyContext) null else (context(t, leftContext, lex) ?: return -1)
        var best = top
        var bs = scores[top]
        for (k in byScore.take(TOPK)) {
            if (k == top || isProtected(k)) continue
            if (!DependencyCue.eligible(tokens[top], readings[top], tokens[k], readings[k])) continue
            val dif = tokens[top].indices.filter { tokens[top][it] != tokens[k][it] }
            if (!dif.all { core(tokens[top][it], tokens[k][it]) }) continue
            val ctx = ctxOrNull ?: (context(t, leftContext, lex) ?: return -1).also { ctxOrNull = it }
            // 1 位の違う語が文脈にそのまま有れば守る（画面・確定の語）
            if (dif.any { d -> KEY.findAll(tokens[top][d]).any { r -> ctx.texts.any { it.contains(r.value) } } }) continue
            val st = dif.flatMap { keys(tokens[top][it], idx = t) }
            val sx = dif.flatMap { keys(tokens[k][it], idx = t) }
            if (st.isEmpty() || sx.isEmpty()) continue
            val c = ctx.sum.copyOf()
            var cw = ctx.weight
            if (ownWeight > 0.0) for (i in tokens[top].indices) if (tokens[top][i] == tokens[k][i]) {
                for (o in keys(tokens[top][i], idx = t)) { addVec(c, t, o, ownWeight); cw += ownWeight }
            }
            for (d in 0 until DIM) c[d] /= cw
            val g = w * (sx.sumOf { dot(t, it, c) } / sx.size - st.sumOf { dot(t, it, c) } / st.size)
            if (g < margin) continue
            val v = scores[k] + g
            if (v > bs) { best = k; bs = v }
        }
        if (best == top) return -1
        scores[best] = bs
        promoted++
        return best
    }
}
