package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 係り受けの決め手（2026-12-10）: 隣どうしの共起では見えない「名詞＋格助詞 → 同じ文の次の用言」（この機械は…動かない、実家に…帰省）を
 * 口語コーパスで数えた PPMI 表（元は dep_cue.tsv: 名詞の表層 \t 用言の語幹（最後の漢字まで） \t PPMI×16）で、
 * 並べ替えの 1 位と「読みの区切りが同じで、違う節点がどれも漢字↔漢字」の候補どうしの比較にだけ加点する。
 * 端末ではアセット dep_cue/dep_cue.nkt（[SortedKeyTable] の NKT1、無圧縮）を mmap して引く（ヒープに展開しない、2026-12-13）。
 * 区切りが違う候補・かなと漢字の差には効かない。点の差 [weight]×ΔPPMI が 1 位との差を超えた候補だけが 1 位に上がる。
 * 品詞が無いので、節点の表記で近似する（名詞 = 表の名詞＋直後が助詞、用言 = その後の最初の漢字を含む節点で、後ろに助詞が続かないもの）。
 */
object DependencyCue {
    /** 名詞\t語幹 → PPMI×16（[SortedKeyTable]、mmap のまま引く）。名詞の集合はキーの「名詞\t」で始まるものの有無で引く。 */
    class Table(private val keys: SortedKeyTable) {
        val size: Int get() = keys.size
        /** 名詞\t語幹 の PPMI×16、無ければ null。 */
        fun ppmi(pair: String): Int? = keys.find(pair).let { if (it >= 0) keys.intValue(it) else null }
        /** 格助詞付きキー（名詞\t助詞\t語幹）を優先し、無ければ 名詞\t語幹 へバックオフ。 */
        fun ppmiWithCase(noun: String, particle: String, stem: String): Int? {
            val exact = ppmi("$noun\t$particle\t$stem")
            return exact ?: ppmi("$noun\t$stem")
        }
        /** 表の名詞か（表のいずれかの組の名詞）。 */
        fun isNoun(s: String): Boolean = '\t' !in s && keys.hasPrefix(s + "\t")
    }

    @Volatile
    var data: Table? = null

    /** PPMI 1 あたりの並べ替えの点（h56 の線形モデルの単位）。dev/in で選んだ値（オフライン近似 in +1/−0、他 0/0）。 */
    @Volatile
    var weight: Double = 0.25

    /** クロス境界・かな混じり比較を有効化（評価フラグ、既定 false）。 */
    @Volatile
    var allowCrossBoundary: Boolean = false

    /** 確認用（メモリだけ）: 加点で 1 位が替わった回数。 */
    @Volatile
    var promoted: Int = 0

    private val PART = setOf("が", "を", "に", "で", "と", "へ", "から", "は", "も")
    private val LINK = PART + setOf("の", "って", "とか", "や", "か", "ね", "よ", "な", "には", "では", "とは", "にも", "でも", "まで", "より")
    private val SKIP = setOf(
        "もう", "まだ", "すぐ", "また", "ずっと", "よく", "めっちゃ", "とても", "かなり", "ちょっと", "ちゃんと", "しっかり", "すごく",
        "全然", "結構", "本当に", "絶対", "一番", "少し", "多分", "たぶん", "まず", "やっぱり", "やっぱ", "なんか", "なんで", "何で",
        "今", "今日", "昨日", "明日", "さっき", "、",
    )
    private val STOP = setOf("。", "！", "？", "!", "?", "」", "）", ")", "…", "・")
    private const val SPAN = 12

    /** TSV（名詞 \t 用言の語幹 \t PPMI×16、# で始まる行は注釈、同じ組は後の行が勝つ）を NKT1 に変換する。 */
    fun buildTable(input: InputStream): ByteArray {
        val m = LinkedHashMap<String, Int>(1 shl 17)
        input.bufferedReader(Charsets.UTF_8).forEachLine { l ->
            if (l.isEmpty() || l[0] == '#') return@forEachLine
            val f = l.split('\t')
            if (f.size < 3) return@forEachLine
            val q = f[2].toIntOrNull() ?: return@forEachLine
            m[f[0] + "\t" + f[1]] = q
        }
        val w = when {
            m.values.all { it in Byte.MIN_VALUE..Byte.MAX_VALUE } -> 1
            m.values.all { it in Short.MIN_VALUE..Short.MAX_VALUE } -> 2
            else -> 4
        }
        val e = HashMap<String, ByteArray>(m.size * 2)
        for ((k, v) in m) e[k] = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array().copyOf(w)
        return SortedKeyTable.build(SortedKeyTable.KIND_DEP, w, e)
    }

    /** TSV をストリームから読む（テスト・評価用。表はヒープの [ByteBuffer]）。 */
    fun load(input: InputStream) {
        loadMapped(ByteBuffer.wrap(buildTable(input)))
    }

    /** NKT1（端末はアセットを mmap した [ByteBuffer]）。 */
    fun loadMapped(buffer: ByteBuffer) {
        val t = SortedKeyTable(buffer)
        require(t.kind == SortedKeyTable.KIND_DEP) { "not a dep_cue table" }
        data = Table(t)
    }

    /** 評価用: NKT1 ならファイルを map、そうでなければ TSV として読む。 */
    fun loadFile(f: File) {
        if (SortedKeyTable.isTable(f)) loadMapped(SortedKeyTable.map(f)) else f.inputStream().use { load(it) }
    }

    private fun isKanji(c: Char) = c in '\u3400'..'\u9fff' || c == '々' || c == '〆' || c == 'ヶ'
    private fun hasKanji(s: String) = s.any(::isKanji)

    internal fun stem(s: String): String? {
        val i = s.indexOfLast(::isKanji)
        return if (i < 0) null else s.substring(0, i + 1)
    }

    /** 候補の節点列から 名詞\t用言の語幹 の組を取り出す。 */
    internal fun pairs(t: List<String>, d: Table): Set<String> {
        val out = HashSet<String>()
        for (j in 0 until t.size - 1) {
            if (t[j + 1] !in PART || !d.isNoun(t[j])) continue
            var k = j + 2
            while (k < minOf(t.size, j + 2 + SPAN)) {
                val s = t[k]
                if (s in STOP) break
                if (s in LINK || s in SKIP) { k++; continue }
                if (k + 1 < t.size && t[k + 1] in LINK) { k++; continue }
                val st = stem(s) ?: break
                out.add(t[j] + "\t" + st)
                break
            }
        }
        return out
    }

    /** 読みの区切りが同じで、違う節点がどれも両方に漢字を含む。 */
    internal fun eligible(at: List<String>, ar: List<String>, xt: List<String>, xr: List<String>): Boolean {
        if (allowCrossBoundary) {
            if (at.isEmpty() || xt.isEmpty() || ar.isEmpty() || xr.isEmpty()) return false
            if (at == xt) return false
            if (ar.joinToString("") != xr.joinToString("")) return false
            return at.any(::hasKanji) || xt.any(::hasKanji)
        }
        if (ar != xr || at.size != xt.size || at.size != ar.size) return false
        var diff = false
        for (i in at.indices) {
            if (at[i] == xt[i]) continue
            if (!hasKanji(at[i]) || !hasKanji(xt[i])) return false
            diff = true
        }
        return diff
    }

    /**
     * [scores] の 1 位と比べて、加点後に上回る候補があれば、その候補の点だけを加点後の値にする（他の点は触らない）。
     * 上げた候補の添字、無ければ -1。
     */
    fun promote(tokens: List<List<String>>, readings: List<List<String>>, scores: DoubleArray): Int {
        val d = data ?: return -1
        val w = weight
        if (w <= 0.0 || scores.size < 2) return -1
        var top = 0
        for (k in 1 until scores.size) if (scores[k] > scores[top]) top = k
        val pa = pairs(tokens[top], d)
        var best = top
        var bs = scores[top]
        for (k in scores.indices) {
            if (k == top || !eligible(tokens[top], readings[top], tokens[k], readings[k])) continue
            val px = pairs(tokens[k], d)
            if (px == pa) continue
            var b = 0
            for (p in px) if (p !in pa) b += d.ppmi(p) ?: 0
            for (p in pa) if (p !in px) b -= d.ppmi(p) ?: 0
            val v = scores[k] + w * b / 16.0
            if (v > bs) { best = k; bs = v }
        }
        if (best == top) return -1
        scores[best] = bs
        promoted++
        return best
    }
}
