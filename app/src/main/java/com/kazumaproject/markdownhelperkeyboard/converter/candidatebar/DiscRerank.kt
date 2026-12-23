package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * 識別学習の並べ替え段（2026-12-10）: 口語コーパス 28 万文で「h56 の点＋ハッシュ素性の重み」の 1 位が正解になるよう学んだ重み
 * （assets の disc_rerank/dv.i8: 2^20 個の INT8、素性 = 語 / 読み+語 / 語対 / 語対+読み を CRC32 でハッシュしたもの。本文は含まない）で、
 * 並べ替えの 1 位を替えるかを決める。壊しを抑えるため、替えるのは次をすべて満たす候補だけ:
 * 並べ替えの点の上位 [TOPK]（＋ラティス 1 位）にある・読みの区切りが 1 位と同じ・漢字の数もカタカナの数も 1 位以上（かな化しない）・
 * 点＋素性の和が 1 位より大きい・素性の和の差が [margin] 以上。歯止めが 1 位を替えた文には使わない。
 * オフライン近似（dev/in/held で選択）: held 直し 262 壊し 9（53.9→55.2%）、in/reg/dia/dev/画面/名前 0/0、conv +2/−0。
 */
object DiscRerank {
    const val TOPK = 16

    @Volatile
    /** dv.i8（2^bits バイト）。端末はアセットを mmap した読み取り専用の [ByteBuffer]（ヒープに載せない、2026-12-13）。 */
    var weights: ByteBuffer? = null

    @Volatile
    var scale: Double = 0.0

    @Volatile
    var bits: Int = 20

    /** 素性の和の差の下限（h56 の点の単位）。 */
    @Volatile
    var margin: Double = 2.0

    @Volatile
    var enabled: Boolean = true

    /**
     * 1 回の並べ替えで [weights] を 1 回だけ読む（提案 R5、2026-12-13）: 呼ぶ側（SumireLmGate）が読んだ表を [apply] と [keepLattice] に渡し、
     * 途中でメモリ不足により表が手放されても同じ並べ替えの中では同じ表を使う。false で従来どおりそれぞれが読む（表が変わらない限り結果は同じ）。
     */
    @Volatile
    var singleWeightRead: Boolean = true

    /**
     * ラティス 1 位を守る道（2026-12-11、[keepLattice]）: 並べ替えがラティス 1 位（pool 0）を替えた文で、
     * logit = [latDs]·(点の差) + [latDv]·(素性の和の差) + [latDk]·(漢字数の差) + [latSg]·(区切りが違う) + [latBias]（ラティス 1 位 − 並べ替え 1 位）
     * が [latMargin] を超えればラティス 1 位に戻す。係数は tr02（識別学習に使っていない 2 万文）で「どちらか一方だけが正解」の 2,635 対から
     * ロジスティック回帰で学び、マージンは大検証セット（Open2ch held 4000 文）と評価セットで壊しが出ない値（2）を選んだ。NaN で切る。
     */
    @Volatile
    var latMargin: Double = 2.0
    const val latDs = 0.4343
    const val latDv = 1.068
    const val latDk = -0.3729
    const val latSg = 0.1653
    const val latBias = 0.0159

    /** 確認用（メモリだけ）: ラティス 1 位に戻した回数。 */
    @Volatile
    var latticeKept: Int = 0

    /** 確認用（メモリだけ）: 1 位を替えた回数。 */
    @Volatile
    var promoted: Int = 0

    /** [table] = dv.i8（2^bits バイト）、[meta] = dv.tsv（bits・scale）。テスト・評価用（重みはヒープの書き換えられる [ByteBuffer]）。 */
    fun load(table: InputStream, meta: InputStream) {
        loadMapped(ByteBuffer.wrap(table.readBytes()), meta)
    }

    /** [table] = dv.i8 を map した（または読んだ）[ByteBuffer]、[meta] = dv.tsv。 */
    fun loadMapped(table: ByteBuffer, meta: InputStream) {
        val m = meta.bufferedReader(Charsets.UTF_8).readLines().filter { '\t' in it && !it.startsWith("#") }
            .associate { it.substringBefore('\t') to it.substringAfter('\t') }
        val b = m["bits"]?.toIntOrNull() ?: return
        val s = m["scale"]?.toDoubleOrNull() ?: return
        if (table.capacity() != (1 shl b)) return
        bits = b; scale = s; weights = table
    }

    /** 評価用: [dir] の dv.i8 を map、dv.tsv を読む。 */
    fun loadDir(dir: File) {
        File(dir, "dv.tsv").inputStream().use { m -> loadMapped(SortedKeyTable.map(File(dir, "dv.i8")), m) }
    }

    private fun isKanji(c: Char) = c in '\u4e00'..'\u9fff' || c == '々' || c == '〆' || c == 'ヶ'
    private fun isKatakana(c: Char) = c in '\u30a1'..'\u30fa'

    /** 1 候補の素性の和（重み × scale）。学習側 hf.feats(kinds=u,r,b,br) と同じ文字列。 */
    internal fun featureSum(tokens: List<String>, readings: List<String>, w: ByteBuffer, crc: CRC32): Double {
        val mask = (1 shl bits) - 1
        var sum = 0
        fun add(s: String) {
            crc.reset(); crc.update(s.toByteArray(Charsets.UTF_8))
            sum += w.get((crc.value and mask.toLong()).toInt())
        }
        var prev = "<s>"
        for (k in tokens.indices) {
            val t = tokens[k]; val y = readings.getOrElse(k) { "" }
            add("u\u0001$t")
            add("r\u0001$y\u0001$t")
            add("b\u0001$prev\u0001$t")
            add("c\u0001$prev\u0001$y\u0001$t")
            prev = t
        }
        add("b\u0001$prev\u0001</s>")
        return sum * scale
    }

    private fun segSig(readings: List<String>): List<Int> {
        var acc = 0
        return readings.map { acc += it.length; acc }
    }

    /**
     * [order] の 1 位が点の 1 位（歯止めが替えていない）ときだけ、替える候補を探す。替えるなら新しい順、替えないなら null。
     */
    /** 再学習済み重みでの評価切替用フラグ（既存重み保護のため既定 false）。 */
    @Volatile
    var allowAfterGuard: Boolean = false

    @Volatile
    var allowScriptReduction: Boolean = false

    @Volatile
    var allowBoundaryChange: Boolean = false

    fun apply(surfaces: List<String>, tokens: List<List<String>>, readings: List<List<String>>, scores: DoubleArray, order: List<Int>, table: ByteBuffer? = weights): List<Int>? {
        val w = table ?: return null
        if (!enabled || order.size < 2) return null
        val byScore = scores.indices.sortedWith(compareByDescending<Int> { scores[it] }.thenBy { it })
        val top = byScore[0]
        if (!allowAfterGuard && order[0] != top) return null
        val cands = byScore.take(TOPK).toMutableList()
        if (0 !in cands) cands.add(0)
        val crc = CRC32()
        val dv = cands.map { featureSum(tokens[it], readings[it], w, crc) }
        val sig0 = segSig(readings[top])
        val kan0 = surfaces[top].count(::isKanji)
        val kat0 = surfaces[top].count(::isKatakana)
        val s0 = scores[top] + dv[0]
        var best = -1
        var bestS = Double.NEGATIVE_INFINITY
        for (i in 1 until cands.size) {
            val c = cands[i]
            val s = scores[c] + dv[i]
            if (s <= s0 || dv[i] - dv[0] < margin || s <= bestS) continue
            if (!allowScriptReduction && (surfaces[c].count(::isKanji) < kan0 || surfaces[c].count(::isKatakana) < kat0)) continue
            if (!allowBoundaryChange && segSig(readings[c]) != sig0) continue
            best = c; bestS = s
        }
        if (best < 0) return null
        promoted++
        return listOf(best) + order.filter { it != best }
    }

    /**
     * 並べ替えの 1 位（[order] の先頭）が点の 1 位で、ラティス 1 位（pool 0）と違うときだけ、ラティス 1 位に戻すかを決める。
     * 戻すなら新しい順、戻さないなら null。[apply] が替えた文には使わない（呼ぶ側で）。
     */
    fun keepLattice(surfaces: List<String>, tokens: List<List<String>>, readings: List<List<String>>, scores: DoubleArray, order: List<Int>, table: ByteBuffer? = weights): List<Int>? {
        val w = table ?: return null
        if (!enabled || latMargin.isNaN() || order.size < 2) return null
        val top = order[0]
        if (top == 0 || 0 !in order) return null
        val byScore = scores.indices.maxWithOrNull(compareBy<Int> { scores[it] }.thenByDescending { it }) ?: return null
        if (byScore != top) return null
        if (readings[0].joinToString("") != readings[top].joinToString("")) return null
        val crc = CRC32()
        val dv = featureSum(tokens[0], readings[0], w, crc) - featureSum(tokens[top], readings[top], w, crc)
        val dk = surfaces[0].count(::isKanji) - surfaces[top].count(::isKanji)
        val sg = if (segSig(readings[0]) != segSig(readings[top]) || tokens[0].size != tokens[top].size) 1.0 else 0.0
        val logit = latDs * (scores[0] - scores[top]) + latDv * dv + latDk * dk + latSg * sg + latBias
        if (logit <= latMargin) return null
        latticeKept++
        return listOf(0) + order.filter { it != 0 }
    }
}
