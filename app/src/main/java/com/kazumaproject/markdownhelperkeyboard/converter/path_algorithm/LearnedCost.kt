package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.MozcNodeAttributes
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import java.io.DataInputStream
import java.io.InputStream

/**
 * 学習した重み（構造化パーセプトロン、2026-12-06）で辺コストを組み立てる。[table] が null（既定）のときは使われず、
 * FindPath の辺コストは従来どおり。
 *
 * 辺 prev→node のコスト（node のコストも node へ入る辺に載せる。どの経路も node に入る辺は 1 本なので同じこと）:
 *   connScale·conn(prev.r,node.l) + connDelta[prev.r,node.l]
 *   + Σ ruleW[k]·rule_k(prev,node)              （手規則の発火。値は従来の定数のまま、重みが倍率）
 *   + LatticeLmCost.correction(prev,node)        （語 n-gram。表は別ファイル、ラティスと同じ切り方で作り直したもの）
 *   + [node≠EOS] (nodeScale−1)·adjustedScore + wordDelta[表記,左ID] + lidDelta[左ID] + Σ typeDelta[ノードの種類]
 * 数字の出力への罰は A* の +2000 ではなく、ここの DIGIT（数字のノードの後ろが助数詞でも算用数字の合成語でもない辺）で持つ。
 *
 * 表は LRN1（ビッグエンディアン）:
 *   "LRN1", float nodeScale, float connScale, int nRule, float[nRule] ruleW, int nLid, short[nLid] lidDelta,
 *   int nType, short[nType] typeDelta, int nWord, int[nWord] 語キー, short[nWord] 値, int nConn, int[nConn] (r*2672+l), short[nConn] 値
 */
object LearnedCost {
    const val F_PD = 0
    const val F_HAIRU = 1
    const val F_HAMERGE = 2
    const val F_EOSN = 3
    const val F_ONEKANA = 4
    const val F_RENYOU = 5
    const val F_IU = 6
    const val F_TFB = 7
    const val F_SEN = 8
    const val F_DIGIT = 9
    const val N_RULE = 10
    val RULE_NAMES = arrayOf("pd", "hairu", "hamerge", "eosn", "onekana", "renyou", "iu", "tfb", "sen", "digit")

    /** 種類: 0..4 = 属性ビット 8..12（方言活用・ウ音便・長音・連用移動・算用数字）、5..8 = 出どころ、9 ひらがなのみ、10 カタカナのみ、11 数字を含む。 */
    const val N_TYPE = 12
    const val CONN_DIM = 2672

    @Volatile
    @JvmStatic
    var table: Table? = null

    @JvmStatic
    fun hasAsciiDigit(s: String): Boolean {
        for (c in s) if (c in '0'..'9') return true
        return false
    }

    private fun isCounter(l: Int) = l in 2011..2018

    /** 数字の出力の後に、助数詞でも算用数字の合成語でもないものが続く（A* の +2000 の判定を辺に移したもの）。 */
    @JvmStatic
    fun digitFeature(prev: Node, node: Node): Int {
        if (prev.tango == "BOS" || !hasAsciiDigit(prev.tango)) return 0
        if ((prev.mozcAttributes and MozcNodeAttributes.ARABIC_NUMERAL) != 0) return 0
        val eos = node.tango == "EOS"
        if (!eos && (isCounter(node.l.toInt()) || hasAsciiDigit(node.tango))) return 0
        return 1
    }

    /** 手規則の値（従来の定数・調整値のまま）を out に入れる。conn は連接表の値。 */
    @JvmStatic
    fun ruleParts(prev: Node, node: Node, cm: ConnectionMatrix.CostTable, conn: Int, out: IntArray) {
        out[F_PD] = ParticleDropConnection.cost(prev, node, cm, conn) - conn
        out[F_HAIRU] = PosPairPenalty.hairuCost(prev, node)
        out[F_HAMERGE] = PosPairPenalty.haMergeCost(prev, node)
        out[F_EOSN] = PosPairPenalty.eosNounCost(prev, node)
        out[F_ONEKANA] = PosPairPenalty.oneKanaCost(prev, node)
        out[F_RENYOU] = PosPairPenalty.renyouSuruCost(prev, node)
        out[F_IU] = ContextRules.iuCost(prev, node)
        out[F_TFB] = ContextRules.tfbCost(prev, node)
        out[F_SEN] = ContextRules.senCost(prev, node)
        out[F_DIGIT] = digitFeature(prev, node)
    }

    @JvmStatic
    fun typeMask(node: Node): Int {
        var m = 0
        val a = node.mozcAttributes
        for (k in 0..4) if ((a and (1 shl (8 + k))) != 0) m = m or (1 shl k)
        m = m or (1 shl (5 + node.candidateSource.ordinal.coerceAtMost(3)))
        val t = node.tango
        if (t.isNotEmpty()) {
            if (t.all { it in '\u3041'..'\u309F' || it == 'ー' }) m = m or (1 shl 9)
            else if (t.all { it in '\u30A1'..'\u30FA' || it == 'ー' }) m = m or (1 shl 10)
        }
        if (hasAsciiDigit(t)) m = m or (1 shl 11)
        return m
    }

    @JvmStatic
    fun wordKey(tango: String, l: Int): Int = LatticeLmCost.wordHash(tango + '\u0001' + l)

    private val scratch = ThreadLocal.withInitial { IntArray(N_RULE) }

    /** FindPath.getEdgeCost から（表があるとき）。 */
    @JvmStatic
    fun edgeCost(prev: Node, node: Node, cm: ConnectionMatrix.CostTable): Int {
        val t = table!!
        val r = prev.r.toInt(); val l = node.l.toInt()
        val conn = cm.cost(r, l)
        val parts = scratch.get()
        ruleParts(prev, node, cm, conn, parts)
        var c = t.connScale * conn + t.connDelta(r, l)
        for (k in 0 until N_RULE) if (parts[k] != 0) c += t.ruleW[k] * parts[k]
        val eos = node.mozcNodeType == MozcNodeType.EOS || node.tango == "EOS"
        if (!eos) {
            c += (t.nodeScale - 1f) * node.adjustedScore + t.wordDelta(node.tango, l) + (if (l in t.lidDelta.indices) t.lidDelta[l] else 0)
            val m = typeMask(node)
            if (m != 0) for (k in 0 until N_TYPE) if ((m and (1 shl k)) != 0) c += t.typeDelta[k]
        }
        return Math.round(c) + LatticeLmCost.correction(prev, node)
    }

    @JvmStatic
    fun load(input: InputStream): Table = Table.read(input)

    class Table internal constructor(
        val nodeScale: Float,
        val connScale: Float,
        val ruleW: FloatArray,
        val lidDelta: ShortArray,
        val typeDelta: ShortArray,
        private val wKeys: IntArray, private val wVals: ShortArray, private val wZero: Int,
        private val cKeys: IntArray, private val cVals: ShortArray,
        val wordCount: Int, val connCount: Int,
    ) {
        private val wMask = wKeys.size - 1
        private val cMask = cKeys.size - 1

        fun wordDelta(tango: String, l: Int): Int {
            val h = wordKey(tango, l)
            if (h == 0) return wZero
            var i = mix(h) and wMask
            while (true) {
                val k = wKeys[i]
                if (k == 0) return 0
                if (k == h) return wVals[i].toInt()
                i = (i + 1) and wMask
            }
        }

        fun connDelta(r: Int, l: Int): Int {
            val key = r * CONN_DIM + l + 1 // 0 は空き
            var i = mix(key) and cMask
            while (true) {
                val k = cKeys[i]
                if (k == 0) return 0
                if (k == key) return cVals[i].toInt()
                i = (i + 1) and cMask
            }
        }

        companion object {
            private fun mix(h: Int): Int {
                var x = h * -0x61c88647
                x = x xor (x ushr 15)
                return x
            }

            private fun capacity(n: Int): Int {
                var c = 16
                while (c < n * 2) c = c shl 1
                return c
            }

            internal fun read(input: InputStream): Table {
                val d = DataInputStream(input.buffered(1 shl 16))
                val magic = ByteArray(4).also { d.readFully(it) }
                require(String(magic, Charsets.US_ASCII) == "LRN1") { "not an LRN1 table" }
                val ns = d.readFloat(); val cs = d.readFloat()
                val nr = d.readInt(); val rw = FloatArray(N_RULE)
                for (k in 0 until nr) { val v = d.readFloat(); if (k < N_RULE) rw[k] = v }
                val nl = d.readInt(); val lid = ShortArray(nl) { d.readShort() }
                val nt = d.readInt(); val ty = ShortArray(N_TYPE)
                for (k in 0 until nt) { val v = d.readShort(); if (k < N_TYPE) ty[k] = v }
                val nw = d.readInt()
                val wk = IntArray(nw) { d.readInt() }; val wv = ShortArray(nw) { d.readShort() }
                val wKeys = IntArray(capacity(nw)); val wVals = ShortArray(wKeys.size); var wZero = 0
                for (j in 0 until nw) {
                    val h = wk[j]
                    if (h == 0) { wZero = wv[j].toInt(); continue }
                    var i = mix(h) and (wKeys.size - 1)
                    while (wKeys[i] != 0 && wKeys[i] != h) i = (i + 1) and (wKeys.size - 1)
                    wKeys[i] = h; wVals[i] = wv[j]
                }
                val nc = d.readInt()
                val ck = IntArray(nc) { d.readInt() }; val cv = ShortArray(nc) { d.readShort() }
                val cKeys = IntArray(capacity(nc)); val cVals = ShortArray(cKeys.size)
                for (j in 0 until nc) {
                    val key = ck[j] + 1
                    var i = mix(key) and (cKeys.size - 1)
                    while (cKeys[i] != 0 && cKeys[i] != key) i = (i + 1) and (cKeys.size - 1)
                    cKeys[i] = key; cVals[i] = cv[j]
                }
                return Table(ns, cs, rw, lid, ty, wKeys, wVals, wZero, cKeys, cVals, nw, nc)
            }
        }
    }
}
