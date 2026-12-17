package com.kazumaproject.markdownhelperkeyboard.converter.sumirelm

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max

/**
 * 点数表 nks1（2026-12-17）: 古典エンジンの最終候補の上位 [k] 件だけを、新しい採点モデルで並べ替える（候補は増やさない）。
 *
 * モデル = UniDic の (表記, 読み) 単位の 3-gram（チャット o2c ＋ CC-100）＋ 分布クラス 3-gram ＋ Mozc 語コスト・接続コストの
 * 対数線形の点（w_dec）。各候補の点は「その表記になる経路のうち最良」（強制デコード、正確な Viterbi）。
 * 並べ替え = 条件付きロジット（w_rr）: 点の最良との差・古典の順位。学習は h1217（nk-dia/h1217/rr.py、壊し罰 lam=3）。
 * 参照実装は nk-dia/h1217/nks.py（同じ表・同じ式、NkScoreParityTest で一致を確認）。
 *
 * 表は files/sumire_lm/nks/（meta.tsv, lex.bin, o2c.lm, cc.lm, cls.lm、mmap、ヒープに載せない）。無ければ何もしない（従来どおり）。
 * 未知語（コーパスに無い表記）はアプリのシステム辞書（[Dict]、KanaKanjiEngine が登録）を引く。Android 非依存。
 */
class NkScore private constructor(
    private val lex: Lex,
    private val lm: Lm,
    private val lm2: Lm,
    private val lmc: Lm,
    val wDec: DoubleArray,
    val wRr: DoubleArray,
    val k: Int,
) {
    /** システム辞書の 1 語（読みは呼び出し側が持つ）。 */
    class Mz(val surface: String, val lid: Int, val rid: Int, val cost: Int)

    /** システム辞書と接続表（KanaKanjiEngine）。 */
    interface Dict {
        /** [s] の [from] から始まる読み（長さ 1..[maxLen]）でシステム辞書にある語。返す配列の添字 = 長さ（無ければ null）。辞書の順。 */
        fun prefixEntries(s: String, from: Int, maxLen: Int): Array<List<Mz>?>

        fun conn(rid: Int, lid: Int): Int
    }

    internal class Edge(
        val j: Int, val wid: Int, val surface: String, val lid: Int, val rid: Int,
        val stat: Double, val cls: Int, val pw: Double,
    )

    private data class St(val tp: Int, val u: Int, val v: Int, val rid: Int, val c1: Int, val c2: Int)

    /** 読み [rd] の辺（候補どうしで共有）。 */
    class Edges internal constructor(val rd: String, internal val at: Array<MutableList<Edge>>)

    fun edges(rd: String, dict: Dict): Edges {
        val n = rd.length
        val w = wDec
        val at = Array(n) { ArrayList<Edge>() as MutableList<Edge> }
        val bigK = lex.k
        for (i in 0 until n) {
            val list = at[i]
            val jmax = minOf(n, i + L)
            for (j in i + 1..jmax) {
                val idx = lex.readings.lowerBound(rd, i, j)
                if (idx >= lex.readings.n) break
                val cmp = lex.readings.comparePrefix(idx, rd, i, j)
                if (cmp == 0) {
                    for (e in lex.roff(idx) until lex.roff(idx + 1)) {
                        val wid = lex.wid(e)
                        val s = lex.surfaces.get(wid)
                        val c = lex.mcost(e)
                        val st = (if (c >= 0) w[3] * (c / 1000.0) else w[4]) + w[7] + (if (isKata(s)) w[8] else 0.0) +
                            (if (isKan1(s)) w[9] else 0.0) + w[12] * lex.alias(e)
                        list.add(Edge(j, wid, s, lex.lid(e), lex.rid(e), st, lex.ucls(wid), lex.pwc(wid)))
                    }
                } else if (cmp != 1) break // どの読みもこの区間で始まらない
            }
            val mz = dict.prefixEntries(rd, i, jmax - i)
            for (len in 1 until mz.size) {
                val ents = mz[len] ?: continue
                if (i + len > n) break
                // 表記ごとに最小コストの 1 件（同点は先の 1 件）、コーパスの表記は除く（コーパス単位・別読みとして lex にある）
                val best = LinkedHashMap<String, Mz>()
                for (m in ents) {
                    val o = best[m.surface]
                    if (o == null || m.cost < o.cost) best[m.surface] = m
                }
                for (m in best.values) {
                    if (lex.isCorpusSurface(m.surface)) continue
                    val s = m.surface
                    val st = w[1] + w[2] * (m.cost / 1000.0) + w[7] + (if (isKata(s)) w[8] else 0.0) + (if (isKan1(s)) w[9] else 0.0)
                    list.add(Edge(i + len, UNK, s, m.lid, m.rid, st, if (m.lid >= 0) bigK + m.lid else bigK + 2672, 0.0))
                }
            }
            for ((j, v) in NkNumber.parse(rd, i)) {
                if (j - i <= L) list.add(Edge(j, lex.num, v.toString(), -1, -1, w[4] + w[7] + w[13], lex.ucls(lex.num), lex.pwc(lex.num)))
            }
            if (list.none { it.j == i + 1 }) {
                list.add(Edge(i + 1, UNK, rd.substring(i, i + 1), -1, -1, w[1] + w[4] + w[7] + w[10], bigK + 2672, 0.0))
            }
        }
        return Edges(rd, at)
    }

    /** 読み [e] で表記 [target]（[normalize] 済み）になる最良の経路の点。作れなければ null。 */
    fun score(e: Edges, target: String, dict: Dict): Double? {
        val n = e.rd.length
        val w = wDec
        val bigK = lex.k
        val bc = bigK + 2673
        val h = Array(n + 1) { HashMap<St, Double>() }
        h[0][St(0, 0, 0, -1, bc, bc)] = 0.0
        for (i in 0 until n) {
            if (h[i].isEmpty()) continue
            for ((s, sc) in h[i]) {
                for (ed in e.at[i]) {
                    if (!target.startsWith(ed.surface, s.tp)) continue
                    var t = sc + ed.stat + w[0] * lm.logp(s.u, s.v, ed.wid, true) + w[11] * lm2.logp(s.u, s.v, ed.wid, true) +
                        w[14] * (lmc.logp(s.c1, s.c2, ed.cls, false) + ed.pw)
                    t += if (s.rid >= 0 && ed.lid >= 0) w[5] * (dict.conn(s.rid, ed.lid) / 1000.0) else w[6]
                    val key = St(s.tp + ed.surface.length, s.v, ed.wid, ed.rid, s.c2, ed.cls)
                    val m = h[ed.j]
                    val o = m[key]
                    if (o == null || t > o) m[key] = t
                }
            }
        }
        var best: Double? = null
        for ((s, sc) in h[n]) {
            if (s.tp != target.length) continue
            val t = sc + w[0] * lm.logp(s.u, s.v, EOS, true) + w[11] * lm2.logp(s.u, s.v, EOS, true) + w[14] * lmc.logp(s.c1, s.c2, bigK + 2674, false)
            if (best == null || t > best) best = t
        }
        return best
    }

    /**
     * 古典の並び [order]（[pool] の添字）の上位 [k] 件（NFKC で重複は除く）を並べ替えた新しい並び。変わらなければ null。
     * 先頭が守られた候補（[isProtected]: ユーザー辞書・学習）なら何もしない。
     */
    fun rerank(input: String, pool: List<String>, order: List<Int>, dict: Dict, isProtected: (Int) -> Boolean = { false }): List<Int>? {
        if (order.size < 2 || isProtected(order[0])) return null
        val e = edges(input, dict)
        val seen = HashSet<String>()
        val idx = ArrayList<Int>()
        val cr = ArrayList<Int>()
        val my = ArrayList<Double?>()
        for (p in 0 until minOf(k, order.size)) {
            val s = pool[order[p]]
            if (!seen.add(dedupKey(s))) continue
            idx.add(order[p]); cr.add(p); my.add(score(e, normalize(s), dict))
        }
        if (idx.size < 2) return null
        val mx = my.filterNotNull().maxOrNull() ?: 0.0
        val fused = DoubleArray(idx.size) { q ->
            val g = my[q]?.let { it - mx } ?: -30.0
            val c = cr[q]
            wRr[0] * g + wRr[1] * (if (my[q] == null) 1.0 else 0.0) + wRr[2] * (if (c == 0) 1.0 else 0.0) + wRr[3] * ln1p(c.toDouble()) +
                wRr[4] * (if (c == 1) 1.0 else 0.0) + wRr[5] * max(g, -10.0)
        }
        lastScores = fused
        val ranked = idx.indices.sortedWith(compareByDescending<Int> { fused[it] }.thenBy { cr[it] }).map { idx[it] }
        val set = ranked.toHashSet()
        val out = ranked + order.filter { it !in set }
        return if (out == order) null else out
    }

    /** 直近の [rerank] の点（評価・ログ用）。 */
    @Volatile var lastScores: DoubleArray? = null
        private set

    companion object {
        const val DIR = "nks"
        val REQUIRED_FILES = listOf("meta.tsv", "lex.bin", "o2c.lm", "cc.lm", "cls.lm")
        private const val L = 16
        private const val EOS = 1
        private const val UNK = 2

        fun load(src: TableSource): NkScore? {
            if (!REQUIRED_FILES.all { src.isFile(it) }) return null
            val meta = src.readLines("meta.tsv").mapNotNull { l -> l.split('\t', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            if (meta["format"] != "nks1") return null
            val wd = meta["w_dec"]?.trim()?.split(' ')?.map { it.toDouble() }?.toDoubleArray() ?: return null
            val wr = meta["w_rr"]?.trim()?.split(' ')?.map { it.toDouble() }?.toDoubleArray() ?: return null
            if (wd.size != 15 || wr.size != 6) return null
            return NkScore(Lex(src.map("lex.bin")), Lm(src.map("o2c.lm")), Lm(src.map("cc.lm")), Lm(src.map("cls.lm")), wd, wr, meta["k"]?.toIntOrNull() ?: 12)
        }

        /** 強制デコードに渡す表記（参照実装 z()）: NFKC ＋ 記号を全角へ。 */
        fun normalize(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC)
            .replace('?', '？').replace('!', '！').replace(',', '、').replace('~', '〜').replace('(', '（').replace(')', '）')

        /** 重複の見分け（評価の nfkc と同じ: NFKC ＋ 空白除去）。 */
        fun dedupKey(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).filterNot { it.isWhitespace() }

        private fun isKata(s: String) = s.length >= 2 && s.all { it in '\u30A1'..'\u30FA' || it == 'ー' }
        private fun isKan1(s: String) = s.length == 1 && (s[0] in '\u4E00'..'\u9FFF' || s[0] == '々')
    }

    /** 文字列表: i32 n | i32 off[n+1]（UTF-16 の位置）| UTF-16LE。 */
    internal class StrTab(private val b: ByteBuffer, base: Int) {
        val n: Int = b.getInt(base)
        private val off = base + 4
        private val chars = off + 4 * (n + 1)
        val end: Int = chars + 2 * b.getInt(off + 4 * n)
        private fun o(i: Int) = b.getInt(off + 4 * i)
        private fun ch(p: Int): Char = b.getChar(chars + 2 * p)
        fun get(i: Int): String {
            val a = o(i)
            val z = o(i + 1)
            val sb = StringBuilder(z - a)
            for (p in a until z) sb.append(ch(p))
            return sb.toString()
        }

        /** 表の i 番目と q[from, to) の比較: <0 / 0 / >0。 */
        fun compare(i: Int, q: CharSequence, from: Int, to: Int): Int {
            val a = o(i)
            val la = o(i + 1) - a
            val lq = to - from
            for (p in 0 until minOf(la, lq)) {
                val c = ch(a + p).compareTo(q[from + p])
                if (c != 0) return c
            }
            return la - lq
        }

        /** 0: 一致、1: q で始まる（より長い）、2: 無関係。 */
        fun comparePrefix(i: Int, q: CharSequence, from: Int, to: Int): Int {
            val a = o(i)
            val la = o(i + 1) - a
            val lq = to - from
            if (la < lq) return 2
            for (p in 0 until lq) if (ch(a + p) != q[from + p]) return 2
            return if (la == lq) 0 else 1
        }

        fun lowerBound(q: CharSequence, from: Int, to: Int): Int {
            var lo = 0
            var hi = n
            while (lo < hi) {
                val m = (lo + hi) ushr 1
                if (compare(m, q, from, to) < 0) lo = m + 1 else hi = m
            }
            return lo
        }

        fun contains(q: String): Boolean {
            val i = lowerBound(q, 0, q.length)
            return i < n && compare(i, q, 0, q.length) == 0
        }
    }

    internal class Lex(buf: ByteBuffer) {
        private val b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val v: Int
        val k: Int
        val num: Int
        private val ne: Int
        val surfaces: StrTab
        val readings: StrTab
        private val roffB: Int
        private val widB: Int
        private val lidB: Int
        private val ridB: Int
        private val mcB: Int
        private val alB: Int
        private val uclsB: Int
        private val pwcB: Int
        private val bys: StrTab

        init {
            require(b.getInt(0) == 0x3158_4B4E) { "lex.bin: bad magic" } // "NKX1"
            v = b.getInt(4); k = b.getInt(8); num = b.getInt(12); ne = b.getInt(16)
            surfaces = StrTab(b, 20)
            readings = StrTab(b, surfaces.end)
            roffB = readings.end
            widB = roffB + 4 * (readings.n + 1)
            lidB = widB + 4 * ne
            ridB = lidB + 2 * ne
            mcB = ridB + 2 * ne
            alB = mcB + 4 * ne
            uclsB = alB + ne
            pwcB = uclsB + 4 * v
            bys = StrTab(b, pwcB + 4 * v)
        }

        fun roff(i: Int) = b.getInt(roffB + 4 * i)
        fun wid(e: Int) = b.getInt(widB + 4 * e)
        fun lid(e: Int) = b.getShort(lidB + 2 * e).toInt()
        fun rid(e: Int) = b.getShort(ridB + 2 * e).toInt()
        fun mcost(e: Int) = b.getInt(mcB + 4 * e)
        fun alias(e: Int) = b.get(alB + e).toInt()
        fun ucls(w: Int) = b.getInt(uclsB + 4 * w)
        fun pwc(w: Int) = b.getFloat(pwcB + 4 * w).toDouble()
        fun isCorpusSurface(s: String) = bys.contains(s)
    }

    /** 3-gram（補間・絶対ディスカウント、刈り込み・8 bit 量子化）。書式は h1217/export.py。 */
    internal class Lm(buf: ByteBuffer) {
        private val b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        private val v: Int
        private val qa = DoubleArray(256)
        private val qb = DoubleArray(256)
        private val p1B: Int
        private val bow2B: Int
        private val boffB: Int
        private val bwB: Int
        private val bqB: Int
        private val toffB: Int
        private val twB: Int
        private val cache = HashMap<Long, Double>()

        init {
            require(b.getInt(0) == 0x314C_4B4E) { "lm: bad magic" } // "NKL1"
            v = b.getInt(4)
            val nb = b.getInt(8)
            for (q in 0 until 256) { qa[q] = b.getFloat(16 + 4 * q).toDouble(); qb[q] = b.getFloat(16 + 1024 + 4 * q).toDouble() }
            p1B = 16 + 2048
            bow2B = p1B + 4 * v
            boffB = bow2B + 4 * v
            bwB = boffB + 4 * (v + 1)
            bqB = bwB + 4 * nb
            toffB = bqB + nb
            twB = toffB + 4 * (nb + 1)
        }

        private fun find(base: Int, lo: Int, hi: Int, x: Int): Int {
            var l = lo
            var h = hi - 1
            while (l <= h) {
                val m = (l + h) ushr 1
                val key = b.getInt(base + 4 * m) and 0xFFFFFF
                if (key < x) l = m + 1 else if (key > x) h = m - 1 else return m
            }
            return -1
        }

        fun logp(u: Int, vv: Int, w: Int, unk: Boolean): Double {
            val key = (u.toLong() shl 40) or (vv.toLong() shl 20) or w.toLong()
            synchronized(cache) { cache[key]?.let { return it } }
            val p1 = if (unk && w == UNK) 1.0 else b.getFloat(p1B + 4 * w).toDouble()
            val i = find(bwB, b.getInt(boffB + 4 * vv), b.getInt(boffB + 4 * (vv + 1)), w)
            val a2 = if (i >= 0) qa[b.getInt(bwB + 4 * i) ushr 24] else 0.0
            val p2 = a2 + b.getFloat(bow2B + 4 * vv).toDouble() * p1
            val c = find(bwB, b.getInt(boffB + 4 * u), b.getInt(boffB + 4 * (u + 1)), vv)
            val bw3: Double
            val a3: Double
            if (c >= 0) {
                bw3 = qb[b.get(bqB + c).toInt() and 0xFF]
                val t = find(twB, b.getInt(toffB + 4 * c), b.getInt(toffB + 4 * (c + 1)), w)
                a3 = if (t >= 0) qa[b.getInt(twB + 4 * t) ushr 24] else 0.0
            } else {
                bw3 = 1.0; a3 = 0.0
            }
            val r = ln(max(a3 + bw3 * p2, 1e-300))
            synchronized(cache) {
                if (cache.size > 200_000) cache.clear()
                cache[key] = r
            }
            return r
        }
    }
}

/** 仮名の数詞（参照実装 h1216/engine/num.py の移植）: [rd] の [i] から始まる数の読み → (終わり, 値)。 */
internal object NkNumber {
    private val D = listOf("よ" to 4, "いち" to 1, "に" to 2, "さん" to 3, "よん" to 4, "し" to 4, "ご" to 5, "ろく" to 6, "なな" to 7, "しち" to 7, "はち" to 8, "きゅう" to 9, "く" to 9, "れい" to 0, "ぜろ" to 0)
    private val G = listOf("いっ" to 1, "ろっ" to 6, "はっ" to 8)
    private val M = listOf("じゅう" to 10, "じゅっ" to 10, "じっ" to 10, "ひゃく" to 100, "びゃく" to 100, "ぴゃく" to 100, "ひゃっ" to 100, "ぴゃっ" to 100, "せん" to 1000, "ぜん" to 1000, "まん" to 10000)
    private val GEM = setOf("じゅっ", "じっ", "ひゃっ", "ぴゃっ")

    private fun ev(toks: List<Pair<Boolean, Int>>): Int? {
        var total = 0
        var sec = 0
        var cur: Int? = null
        var last = 1_000_000_000
        for ((isDigit, v) in toks) {
            if (isDigit) {
                if (cur != null) return null
                cur = v
            } else {
                if (v == 10000) {
                    sec += cur ?: 0
                    total = (if (sec != 0) sec else 1) * 10000; sec = 0; cur = null
                    last = if (total < 100000) 1_000_000_000 else 0
                    continue
                }
                if (v >= last) return null
                if (cur == 1 && (v == 10 || v == 100 || v == 1000)) return null
                sec += (cur ?: 1) * v; cur = null; last = v
            }
        }
        return total + sec + (cur ?: 0)
    }

    /** (終わり, 値) の重複なしの組（参照実装の set）。 */
    fun parse(rd: String, i: Int): Set<Pair<Int, Int>> {
        val out = LinkedHashSet<Pair<Int, Int>>()
        fun dfs(p: Int, toks: List<Pair<Boolean, Int>>, endGem: Boolean) {
            if (toks.isNotEmpty() && !endGem) ev(toks)?.let { out.add(p to it) }
            if (endGem || toks.size >= 7) return
            for ((k, v) in D) if (rd.startsWith(k, p)) dfs(p + k.length, toks + (true to v), false)
            for ((k, v) in G) if (rd.startsWith(k, p)) {
                val t = toks + (true to v)
                ev(t)?.let { out.add(p + k.length to it) }
            }
            for ((k, v) in M) if (rd.startsWith(k, p)) {
                val t = toks + (false to v)
                if (k in GEM) ev(t)?.let { out.add(p + k.length to it) } else dfs(p + k.length, t, false)
            }
        }
        dfs(i, emptyList(), false)
        return out
    }
}

/** 端末・評価の共通の口（2026-12-17）: 表（[model]）とシステム辞書（[dict]）が揃っていて [enabled] のときだけ並べ替える。 */
object NkScoreStage {
    /** 点数表（files/sumire_lm/nks/、CandidateRerankers.load が読む）。null = 無し（従来どおり）。 */
    @Volatile var model: NkScore? = null

    /** システム辞書・接続表（KanaKanjiEngine が読み込み後に登録）。 */
    @Volatile var dict: NkScore.Dict? = null

    /** 無効化の口（設定・評価）。false なら従来どおり。 */
    @Volatile var enabled: Boolean = true

    fun apply(input: String, pool: List<String>, order: List<Int>, isProtected: (Int) -> Boolean): List<Int>? {
        if (!enabled) return null
        val m = model ?: return null
        val d = dict ?: return null
        return try { m.rerank(input, pool, order, d, isProtected) } catch (e: RuntimeException) { null }
    }
}
