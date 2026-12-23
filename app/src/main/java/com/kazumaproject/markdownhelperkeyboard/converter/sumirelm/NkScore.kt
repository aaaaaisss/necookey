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
        val stat: Double, val cls: Int, val pw: Double, val hid: Int,
    )


    /** 読み [rd] の辺（候補どうしで共有）。 */
    class Edges internal constructor(val rd: String, internal val at: Array<MutableList<Edge>>, internal val byFirst: Array<Map<Char, List<Edge>>>)

    /** 読み [rd] の辺（候補どうしで共有）。位置ごとの辺は、その位置からの 16 字だけで決まるので覚えておく（打鍵で伸びた末尾だけ作り直す）。 */
    fun edges(rd: String, dict: Dict): Edges {
        val n = rd.length
        val at = Array(n) { i -> posEdges(rd.substring(i, minOf(n, i + L)), dict) }
        return Edges(rd, Array(n) { at[it].first }, Array(n) { at[it].second })
    }

    /** 位置 0 から始まる辺（終わりは相対位置）と、表記の 1 字目ごとの索引。 */
    private fun posEdges(rd: String, dict: Dict): Pair<MutableList<Edge>, Map<Char, List<Edge>>> {
        synchronized(edgeCache) {
            if (edgeCacheDict !== dict) { edgeCache.clear(); edgeCacheDict = dict }
            edgeCache[rd]?.let { return it }
        }
        val n = rd.length
        val w = wDec
        val bigK = lex.k
        val i = 0
        val list = ArrayList<Edge>()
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
                    list.add(Edge(j, wid, s, lex.lid(e), lex.rid(e), st, lex.ucls(wid), lex.pwc(wid), wid))
                }
            } else if (cmp != 1) break // どの読みもこの区間で始まらない
        }
        val mz = mzFiltered(dict, rd.substring(i, jmax))
        for (len in 1 until mz.size) {
            val ents = mz[len] ?: continue
            for (m in ents) {
                val sf = m.surface
                val st = w[1] + w[2] * (m.cost / 1000.0) + w[7] + (if (isKata(sf)) w[8] else 0.0) + (if (isKan1(sf)) w[9] else 0.0)
                list.add(Edge(i + len, UNK, sf, m.lid, m.rid, st, if (m.lid >= 0) bigK + m.lid else bigK + 2672, 0.0, lex.v + (if (m.lid >= 0) m.lid else 2672)))
            }
        }
        for ((j, v) in NkNumber.parse(rd, i)) {
            if (j - i <= L) list.add(Edge(j, lex.num, v.toString(), -1, -1, w[4] + w[7] + w[13], lex.ucls(lex.num), lex.pwc(lex.num), lex.num))
        }
        if (list.none { it.j == i + 1 }) {
            list.add(Edge(i + 1, UNK, rd.substring(i, i + 1), -1, -1, w[1] + w[4] + w[7] + w[10], bigK + 2672, 0.0, lex.v + 2672))
        }
        val r = Pair(list as MutableList<Edge>, list.filter { it.surface.isNotEmpty() }.groupBy { it.surface[0] })
        synchronized(edgeCache) { edgeCache[rd] = r }
        return r
    }

    private var edgeCacheDict: Dict? = null
    private val edgeCache = object : LinkedHashMap<String, Pair<MutableList<Edge>, Map<Char, List<Edge>>>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<MutableList<Edge>, Map<Char, List<Edge>>>>?) = size > 512
    }

    /** 読み [sub]（位置 i からの最大 16 字）の前方一致のシステム辞書の語（表記ごとに最小コストの 1 件、コーパスの表記は除く）。
     *  打鍵ごとに読みが 1 字伸びても前の位置の結果は同じなので覚えておく（LRU）。 */
    private fun mzFiltered(dict: Dict, sub: String): Array<List<Mz>?> {
        synchronized(mzCache) {
            if (mzCacheDict !== dict) { mzCache.clear(); mzCacheDict = dict }
            mzCache[sub]?.let { return it }
        }
        val raw = dict.prefixEntries(sub, 0, sub.length)
        val out = arrayOfNulls<List<Mz>>(raw.size)
        for (len in 1 until raw.size) {
            val ents = raw[len] ?: continue
            val best = LinkedHashMap<String, Mz>()
            for (m in ents) {
                val o = best[m.surface]
                if (o == null || m.cost < o.cost) best[m.surface] = m
            }
            out[len] = best.values.filter { !lex.hasReadingSurface(sub, 0, len, it.surface) }
        }
        synchronized(mzCache) { mzCache[sub] = out }
        return out
    }

    private var mzCacheDict: Dict? = null
    private val mzCache = object : LinkedHashMap<String, Array<List<Mz>?>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Array<List<Mz>?>>?) = size > 2048
    }

    /** 覚えた辞書引き・LM の値を捨てる（測定用）。 */
    fun clearCaches() {
        synchronized(mzCache) { mzCache.clear() }
        synchronized(edgeCache) { edgeCache.clear() }
        lm.clear(); lm2.clear(); lmc.clear()
    }

    /** 読み [e] で表記 [target]（[normalize] 済み）になる最良の経路の点。作れなければ null。 */
    fun score(e: Edges, target: String, dict: Dict): Double? = scoreAll(e, listOf(target), dict)[0]

    /**
     * [targets] それぞれの最良の経路の点（作れなければ null）。候補どうしで共通の先頭は 1 度だけ計算する（状態に
     * 「その先頭を持つ最小の候補番号」を入れる）。状態 = (表記の位置, 直前 2 語の履歴 id, 右 id, 候補の組) を 1 つの Long に詰める。
     * 履歴 id: コーパス単位・数 = 語 id、システム辞書の未知語 = V + 左 id、1 字の逃げ道 = V + 2672（LM では <unk>、クラスは K + …）。
     */
    fun scoreAll(e: Edges, targets: List<String>, dict: Dict): Array<Double?> {
        val n = e.rd.length
        val m = targets.size
        val out = arrayOfNulls<Double>(m)
        if (m == 0 || m > 15 || targets.any { it.length > 120 }) return out
        val w = wDec
        val lcp = IntArray(m * m)
        for (a in 0 until m) for (b in 0 until m) {
            val x = targets[a]; val y = targets[b]
            var k = 0
            val lim = minOf(x.length, y.length)
            while (k < lim && x[k] == y[k]) k++
            lcp[a * m + b] = k
        }
        val h = Array(n + 1) { LongDoubleMap() }
        h[0].put(pack(0, 0, 0, -1, 0), 0.0)
        val members = IntArray(m)
        for (i in 0 until n) {
            val cur = h[i]
            if (cur.size == 0) continue
            val byFirst = e.byFirst[i]
            for (slot in 0 until cur.capacity) {
                if (!cur.used(slot)) continue
                val key = cur.keyAt(slot)
                val sc = cur.valAt(slot)
                val tp = (key ushr 57).toInt()
                val hu = ((key ushr 39) and 0x3FFFF).toInt()
                val hv = ((key ushr 21) and 0x3FFFF).toInt()
                val rid = ((key ushr 8) and 0x1FFF).toInt() - 1
                val g = (key and 0xFF).toInt()
                var nm = 0
                for (q in g until m) if (lcp[g * m + q] >= tp && targets[q].length > tp) members[nm++] = q
                if (nm == 0) continue
                val u = lmId(hu); val v = lmId(hv); val c1 = clsOf(hu); val c2 = clsOf(hv)
                var lastCh = '\u0000'
                for (mi in 0 until nm) {
                    val ch = targets[members[mi]][tp]
                    if (mi > 0 && ch == lastCh) continue
                    lastCh = ch
                    var dupCh = false
                    for (mj in 0 until mi) if (targets[members[mj]][tp] == ch) { dupCh = true; break }
                    if (dupCh) continue
                    val cand = byFirst[ch] ?: continue
                    for (ed in cand) {
                        var g2 = -1
                        for (mj in mi until nm) {
                            val q = members[mj]
                            if (targets[q].startsWith(ed.surface, tp)) { g2 = q; break }
                        }
                        if (g2 < 0) continue
                        val lp1 = lm.logp(u, v, ed.wid, true)
                        val lp2 = lm2.logp(u, v, ed.wid, true)
                        val lmTerm = NkScoreStage.combineLm(w[0], lp1, w[11], lp2)
                        var t = sc + ed.stat + lmTerm + w[14] * (lmc.logp(c1, c2, ed.cls, false) + ed.pw)
                        t += if (rid >= 0 && ed.lid >= 0) w[5] * (dict.conn(rid, ed.lid) / 1000.0) else w[6]
                        h[i + ed.j].putMax(pack(tp + ed.surface.length, hv, ed.hid, ed.rid, g2), t)
                    }
                }
            }
        }
        val fin = h[n]
        val bigK = lex.k
        for (slot in 0 until fin.capacity) {
            if (!fin.used(slot)) continue
            val key = fin.keyAt(slot)
            val tp = (key ushr 57).toInt()
            val hu = ((key ushr 39) and 0x3FFFF).toInt()
            val hv = ((key ushr 21) and 0x3FFFF).toInt()
            val g = (key and 0xFF).toInt()
            var t = Double.NaN
            for (q in g until m) {
                if (targets[q].length != tp || lcp[g * m + q] < tp) continue
                if (t.isNaN()) {
                    val u = lmId(hu); val v = lmId(hv)
                    val lp1 = lm.logp(u, v, EOS, true)
                    val lp2 = lm2.logp(u, v, EOS, true)
                    val lmTerm = NkScoreStage.combineLm(w[0], lp1, w[11], lp2)
                    t = fin.valAt(slot) + lmTerm +
                        w[14] * lmc.logp(clsOf(hu), clsOf(hv), bigK + 2674, false)
                }
                val o = out[q]
                if (o == null || t > o) out[q] = t
            }
        }
        return out
    }

    private fun lmId(hid: Int): Int = if (hid < lex.v) hid else UNK
    private fun clsOf(hid: Int): Int = when {
        hid == 0 -> lex.k + 2673
        hid < lex.v -> lex.ucls(hid)
        else -> lex.k + (hid - lex.v)
    }

    private fun pack(tp: Int, hu: Int, hv: Int, rid: Int, g: Int): Long =
        (tp.toLong() shl 57) or (hu.toLong() shl 39) or (hv.toLong() shl 21) or ((rid + 1).toLong() shl 8) or g.toLong()

    /** 小さな Long → Double の表（開番地法、最大値で上書き）。 */
    internal class LongDoubleMap {
        var capacity = 64
            private set
        var size = 0
            private set
        private var keys = LongArray(capacity)
        private var vals = DoubleArray(capacity)
        private var flags = BooleanArray(capacity)
        fun used(i: Int) = flags[i]
        fun keyAt(i: Int) = keys[i]
        fun valAt(i: Int) = vals[i]
        private fun idx(k: Long): Int {
            var x = k * -0x61c8864680b583ebL
            x = x xor (x ushr 29)
            return (x.toInt()) and (capacity - 1)
        }
        fun put(k: Long, v: Double) = putMax(k, v, force = true)
        fun putMax(k: Long, v: Double, force: Boolean = false) {
            if ((size + 1) * 2 > capacity) grow()
            var i = idx(k)
            while (flags[i]) {
                if (keys[i] == k) { if (force || v > vals[i]) vals[i] = v; return }
                i = (i + 1) and (capacity - 1)
            }
            flags[i] = true; keys[i] = k; vals[i] = v; size++
        }
        private fun grow() {
            val ok = keys; val ov = vals; val of = flags
            capacity *= 2; keys = LongArray(capacity); vals = DoubleArray(capacity); flags = BooleanArray(capacity); size = 0
            for (i in of.indices) if (of[i]) putMax(ok[i], ov[i], force = true)
        }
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
            idx.add(order[p]); cr.add(p)
        }
        val all = scoreAll(e, idx.map { normalize(pool[it]) }, dict)
        for (q in idx.indices) my.add(all[q])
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
        /** (reading, surface) の組がコーパス語彙にあるか（別読みで出た表記をシステム辞書から誤って落とさない）。 */
        fun hasReadingSurface(reading: CharSequence, from: Int, to: Int, surface: String): Boolean {
            val idx = readings.lowerBound(reading, from, to)
            if (idx >= readings.n || readings.compare(idx, reading, from, to) != 0) return false
            for (e in roff(idx) until roff(idx + 1)) {
                if (surfaces.compare(wid(e), surface, 0, surface.length) == 0) return true
            }
            return false
        }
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
        private val ckeys = LongArray(1 shl 16)
        private val cvals = DoubleArray(1 shl 16)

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

        fun clear() = synchronized(ckeys) { ckeys.fill(0L) }

        fun logp(u: Int, vv: Int, w: Int, unk: Boolean): Double {
            val key = ((u.toLong() shl 40) or (vv.toLong() shl 20) or w.toLong()) + 1
            var hx = key * -0x61c8864680b583ebL
            hx = hx xor (hx ushr 31)
            val slot = hx.toInt() and 0xFFFF
            synchronized(ckeys) { if (ckeys[slot] == key) return cvals[slot] }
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
            synchronized(ckeys) { ckeys[slot] = key; cvals[slot] = r }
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

    /** o2c.lm / cc.lm の線形混合係数（null = 従来の対数線形加算、0.0..1.0 = log-sum-exp 線形混合）。 */
    @Volatile var linearMixAlpha: Double? = null

    fun combineLm(w0: Double, lp1: Double, w11: Double, lp2: Double): Double {
        val alpha = linearMixAlpha ?: return w0 * lp1 + w11 * lp2
        val pSum = w0 + w11
        val a = when {
            alpha <= 0.0 -> lp2
            alpha >= 1.0 -> lp1
            else -> {
                val x = kotlin.math.ln(alpha) + lp1
                val y = kotlin.math.ln(1.0 - alpha) + lp2
                val m = max(x, y)
                m + kotlin.math.ln(kotlin.math.exp(x - m) + kotlin.math.exp(y - m))
            }
        }
        return pSum * a
    }

    fun apply(input: String, pool: List<String>, order: List<Int>, isProtected: (Int) -> Boolean): List<Int>? {
        if (!enabled) return null
        val m = model ?: return null
        val d = dict ?: return null
        // 表の mmap が読めない（端末の記憶域の不調など）ときも変換は従来どおり続ける
        return try { m.rerank(input, pool, order, d, isProtected) } catch (e: RuntimeException) { null } catch (e: InternalError) { null }
    }
}
