package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.MozcNodeAttributes
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.graph.DialectInflectionNodes
import com.kazumaproject.markdownhelperkeyboard.converter.graph.LongVowelNodes
import com.kazumaproject.markdownhelperkeyboard.converter.graph.NumberCounterNodes
import com.kazumaproject.markdownhelperkeyboard.converter.graph.RenyouMotionNodes
import com.kazumaproject.markdownhelperkeyboard.converter.graph.UOnbinPastNodes
import java.io.DataInputStream
import java.io.InputStream

/**
 * 案2: 経路探索の辺コストに足す単語 bigram LM 補正（SUMIRE-LM、既定無効）。
 *
 *   corr(prev -> node) = rint(LAM * (-lp(node | prev)) + MU + OMEGA * [node が語彙外])   （node = EOS なら 0）
 *   lp(w | v) = 対 (v, w) があれば q(log p2(w|v))、なければ q(log alpha(v)) + q(log p1(w))、prev = BOS なら q(log p1(w))
 *   語彙外の w は p1 = floor、語彙外の v は alpha = 1。q() は 1/QS nat 単位の int8。
 *
 * 語のキーはノード表記の [wordHash]（FNV-1a + fmix32。端末に語彙文字列は不要。String.hashCode は短い CJK 文字列で衝突が多すぎる）、
 * 対のキーは [pairKey] の 32bit 指紋。
 * 表は tools/sumire_lm/lcsim.py `run ... export=PATH` が書く SLC2 形式（ビッグエンディアン）:
 *   "SLC2", int nWords, int nPairs, float LAM, MU, OMEGA, QS, byte lfloorQ,
 *   int[nWords] 語ハッシュ, byte[nWords] lp1Q, byte[nWords] laQ, int[nPairs] 対指紋, byte[nPairs] lp2Q
 * [table] が null（既定）のときは FindPath の辺コストは従来と完全に同じ。
 */
object LatticeLmCost {
    @Volatile
    @JvmStatic
    var table: Table? = null

    // 実験用（既定は無効）: LM 補正の倍率と、珍しい長い語への罰
    @Volatile @JvmStatic var scale: Float = 1f
    /** 0=なし 1=辞書コスト rareCost 以上 2=LM 表に無い語 3=読み rareLen 字以下で辞書コスト rareCost 以上 */
    @Volatile @JvmStatic var rareMode: Int = 0
    @Volatile @JvmStatic var rareCost: Int = 6000
    @Volatile @JvmStatic var rareLen: Int = 3
    @Volatile @JvmStatic var rarePen: Int = 1000

    /** 実験（既定 1 = 従来）: 補正のうち単語 unigram の分の倍率。0 なら文脈の分（log p(w|v) - log p(w)、PMI）だけを辺に足す。 */
    @Volatile @JvmStatic var uniBeta: Float = 1f
    /** 実験（既定 1）: 1 語ごとに足す定数 MU の倍率。 */
    @Volatile @JvmStatic var muScale: Float = 1f
    const val DEFAULT_OOV_SPLIT = 1

    /** 既定 1（2026-12-05 古典変換器改造で採用）: 1 なら表に無い漢字を含む複合語を（2 ならかなだけの語も、0 で従来）、表にある部分語の最長一致に分けて見積もる（下限コストで頭打ちにしない）。 */
    @Volatile @JvmStatic var oovSplit: Int = DEFAULT_OOV_SPLIT

    /**
     * 既定 true（2026-12-11）: ユーザー辞書の語（ユーザーが登録した名前など）には LM の語彙外の扱い（部分語への分割 [oovSplit]・OMEGA）も
     * 単語の確率も掛けず、1 語ごとの定数 MU だけを足す（[userDictCorrection]）。直後の語の文脈としても分割しない（表に無ければ alpha = 1 の unigram）。
     * 表に無い名前（悠星・瑠夏）は分割で部分語の LM コストを積まれ、同じ読みのシステム語（優勢・郵政・ルカ）に負けていた。
     * 学習語（LEARNED_DICTIONARY）は対象外。false で従来どおり。
     */
    @Volatile @JvmStatic var userDictNeutral: Boolean = true

    /** ユーザー辞書ノードの補正 = MU（LM 項なし＝その語は文脈から確実に出るとみなす。システム語どうしの差は従来どおり）。 */
    @JvmStatic
    fun userDictCorrection(t: Table): Int = Math.round(t.mu * muScale)

    @JvmStatic
    internal fun isUserDict(node: Node) = node.candidateSource == com.kazumaproject.graph.CandidateSource.USER_DICTIONARY

    /** 左文脈（確定済みの直前の文字列、既定 null）。null でなければ BOS からの辺を、その末尾の語（表にある最長の接尾 8 字まで）を前の語として引く。 */
    @Volatile @JvmStatic var leftContext: String? = null
    @Volatile private var ctxCache: Triple<Table, String, String?>? = null

    private fun leftWord(t: Table): String? {
        val lc = leftContext ?: return null
        val c = ctxCache
        if (c != null && c.first === t && c.second == lc) return c.third
        val w = t.contextFromText(lc)
        ctxCache = Triple(t, lc, w)
        return w
    }

    @JvmStatic internal fun hasKanji(s: String) = s.any { it in '\u4E00'..'\u9FFF' || it == '々' }

    /** FindPath.getEdgeCost から呼ぶ。表なし・EOS への辺は 0。 */
    @JvmStatic
    fun correction(prev: Node, node: Node): Int {
        val t = table ?: return 0
        if (node.mozcNodeType == MozcNodeType.EOS || node.tango == "EOS") return 0
        if (userDictNeutral && isUserDict(node)) return userDictCorrection(t)
        val bos = prev.mozcNodeType == MozcNodeType.BOS || prev.tango == "BOS"
        val word = node.lmWordCache ?: lmWord(node).also { node.lmWordCache = it }
        if (!node.lmWordHashValid) {
            node.lmWordHash = wordHash(word)
            node.lmWordHashValid = true
        }
        val hw = node.lmWordHash
        val wi = t.wordIndex(hw)
        val prevWord: String?
        val hv: Int
        if (bos) {
            prevWord = leftWord(t)
            hv = if (prevWord == null) 0 else wordHash(prevWord)
        } else if (oovSplit != 0 && !(userDictNeutral && isUserDict(prev))) {
            if (prev.lmContextCacheTable === t && prev.lmContextCacheOovSplit == oovSplit) {
                prevWord = prev.lmContextCache
                hv = prev.lmContextHash
            } else {
                val context = t.contextWord(lmContextWord(prev))
                prev.lmContextCache = context
                prev.lmContextCacheTable = t
                prev.lmContextCacheOovSplit = oovSplit
                prev.lmContextHash = wordHash(context)
                prevWord = context
                hv = prev.lmContextHash
            }
        } else {
            prevWord = lmContextWord(prev)
            hv = wordHash(prevWord)
        }
        // 表にある語の補正は (hv, hw) だけで決まる（分割見積もりは表に無い語だけ）ので対で覚える。
        val c = if (wi >= 0 && prevWord != null) {
            cachedPairCorrection(t, hv, hw) { t.correction(prevWord, hv, word, hw, wi) }
        } else {
            t.correction(prevWord, hv, word, hw, wi)
        }
        var pen = 0
        if (rareMode == 3) {
            // 短い珍しい漢字語（征矢＝そや、死体＝したい）が助詞・語尾をのみ込むのを抑える（2026-12-07）
            if (node.yomiUsed.length <= rareLen && node.score >= rareCost && node.candidateSource == com.kazumaproject.graph.CandidateSource.SYSTEM && hasKanji(node.tango)) pen = rarePen
        } else if (rareMode != 0 && node.yomiUsed.length >= rareLen && node.candidateSource == com.kazumaproject.graph.CandidateSource.SYSTEM && hasKanji(node.tango)) {
            val rare = if (rareMode == 1) node.score >= rareCost else !t.isKnown(node.tango)
            if (rare) pen = rarePen
        }
        return (if (scale == 1f) c else Math.round(c * scale)) + pen
    }


    /**
     * 対 (hv, hw) ごとの補正キャッシュ（打鍵をまたいで再利用。同じ対は毎打鍵・全経路で
     * 何度も引かれるため）。値は表と設定（oovSplit/uniBeta/muScale）が同じ間だけ有効で、
     * 変わったら捨てる。スレッドごとに持ち、変換結果はキャッシュ有無で変わらない。
     * 文字列キーにすると短い CJK 文字列のハッシュ計算が表引きより高くつくので、
     * 64bit キーの開番地表にする。
     */
    private class PairCorrectionCache {
        var table: Table? = null
        var oovSplit: Int = Int.MIN_VALUE
        var uniBetaBits: Int = 0
        var muScaleBits: Int = 0
        private var keys = LongArray(1 shl 15)
        private var values = IntArray(keys.size)
        private var stamps = IntArray(keys.size)
        private var generation = 1
        private var size = 0

        fun prepare(t: Table) {
            if (table === t && oovSplit == LatticeLmCost.oovSplit &&
                uniBetaBits == LatticeLmCost.uniBeta.toRawBits() &&
                muScaleBits == LatticeLmCost.muScale.toRawBits()
            ) return
            table = t
            oovSplit = LatticeLmCost.oovSplit
            uniBetaBits = LatticeLmCost.uniBeta.toRawBits()
            muScaleBits = LatticeLmCost.muScale.toRawBits()
            generation++
            if (generation == 0) {
                stamps.fill(0)
                generation = 1
            }
            size = 0
        }

        fun get(key: Long): Int? {
            var slot = mix(key) and (keys.size - 1)
            while (stamps[slot] == generation) {
                if (keys[slot] == key) return values[slot]
                slot = (slot + 1) and (keys.size - 1)
            }
            return null
        }

        fun put(key: Long, value: Int) {
            if (size > keys.size / 2) {
                generation++
                if (generation == 0) {
                    stamps.fill(0)
                    generation = 1
                }
                size = 0
            }
            var slot = mix(key) and (keys.size - 1)
            while (stamps[slot] == generation) {
                if (keys[slot] == key) {
                    values[slot] = value
                    return
                }
                slot = (slot + 1) and (keys.size - 1)
            }
            stamps[slot] = generation
            keys[slot] = key
            values[slot] = value
            size++
        }

        private fun mix(key: Long): Int {
            var x = (key xor (key ushr 32)).toInt()
            x *= -0x61c88647
            x = x xor (x ushr 15)
            return x
        }
    }

    private val pairCacheLocal = ThreadLocal<PairCorrectionCache>()

    private inline fun cachedPairCorrection(t: Table, hv: Int, hw: Int, compute: () -> Int): Int {
        val cache = pairCacheLocal.get() ?: PairCorrectionCache().also { pairCacheLocal.set(it) }
        cache.prepare(t)
        val key = (hv.toLong() shl 32) or (hw.toLong() and 0xFFFF_FFFFL)
        cache.get(key)?.let { return it }
        val value = compute()
        cache.put(key, value)
        return value
    }

    /** 診断用: ノードを表で引くときの語。 */
    @JvmStatic
    fun probeLmWord(node: Node): String = lmWord(node)

    /** 直前の語として引く語。方言の活用語尾の合成ノードは語尾の標準形の末尾（せんと → と）、ほかは [lmWord]。 */
    private fun lmContextWord(node: Node): String =
        if ((node.mozcAttributes and MozcNodeAttributes.DIALECT_INFLECTION) != 0) DialectInflectionNodes.lmTail(node.tango) ?: lmWord(node) else lmWord(node)

    /** 方言の活用語尾の合成ノード（言えんかった・撮っとる）は語幹（言え・撮っ）で引く（合成語は表に無く、文脈が効かなくなるため）。 */
    private fun lmWord(node: Node): String = when {
        (node.mozcAttributes and MozcNodeAttributes.DIALECT_INFLECTION) != 0 -> DialectInflectionNodes.lmStem(node.tango)
        (node.mozcAttributes and MozcNodeAttributes.U_ONBIN_PAST) != 0 -> UOnbinPastNodes.lmWord(node.tango)
        (node.mozcAttributes and MozcNodeAttributes.LONG_VOWEL) != 0 -> LongVowelNodes.lmWord(node.tango)
        (node.mozcAttributes and MozcNodeAttributes.RENYOU_MOTION) != 0 -> RenyouMotionNodes.lmStem(node.tango)
        (node.mozcAttributes and MozcNodeAttributes.ARABIC_NUMERAL) != 0 -> NumberCounterNodes.lmWord(node.tango)
        else -> node.tango
    }

    @JvmStatic
    fun wordHash(s: String): Int {
        var h = 0x811C9DC5.toInt()
        for (i in s.indices) {
            h = (h xor s[i].code) * 0x01000193
        }
        h = h xor (h ushr 16)
        h *= 0x85EBCA6B.toInt()
        h = h xor (h ushr 13)
        h *= 0xC2B2AE35.toInt()
        return h xor (h ushr 16)
    }

    @JvmStatic
    fun pairKey(hv: Int, hw: Int): Int {
        var x = hv * 0x9E3779B1.toInt() + hw
        x = x xor (x ushr 16)
        x *= 0x85EBCA6B.toInt()
        x = x xor (x ushr 13)
        x *= 0xC2B2AE35.toInt()
        x = x xor (x ushr 16)
        return if (x == 0) 1 else x
    }

    @JvmStatic
    fun load(input: InputStream): Table = Table.read(input)

    class Table internal constructor(
        val lam: Float,
        val mu: Float,
        val omega: Float,
        val qs: Float,
        private val lfloorQ: Int,
        private val wordKeys: IntArray,   // open addressing, 0 = empty slot (hash 0 stored in zeroWordIndex)
        private val wordIdx: IntArray,
        private val zeroWordIndex: Int,
        private val lp1: ByteArray,
        private val la: ByteArray,
        private val pairKeys: IntArray,   // open addressing, 0 = empty (fingerprints are never 0)
        private val pairVals: ByteArray,
        val wordCount: Int,
        val pairCount: Int,
    ) {
        private val wordMask = wordKeys.size - 1
        private val pairMask = pairKeys.size - 1

        /** C++核（NativeLatticeLm）へ表を一度だけ渡すための素の配列。複写は向こう側でする。 */
        internal fun exportForNative(): NativeLatticeLm.TableData = NativeLatticeLm.TableData(
            lam.toDouble(), mu.toDouble(), omega.toDouble(), qs.toDouble(), lfloorQ,
            zeroWordIndex, wordKeys, wordIdx, lp1, la, pairKeys, pairVals,
        )

        /** 語ハッシュ h の語番号（なければ -1）。 */
        fun wordIndex(h: Int): Int {
            if (h == 0) return zeroWordIndex
            var i = mix(h) and wordMask
            while (true) {
                val k = wordKeys[i]
                if (k == 0) return -1
                if (k == h) return wordIdx[i]
                i = (i + 1) and wordMask
            }
        }

        /** 対の lp2Q（なければ Int.MIN_VALUE）。 */
        fun pairValue(fp: Int): Int {
            var i = mix(fp) and pairMask
            while (true) {
                val k = pairKeys[i]
                if (k == 0) return Int.MIN_VALUE
                if (k == fp) return pairVals[i].toInt()
                i = (i + 1) and pairMask
            }
        }

        /** lp(w | v) を 1/QS nat 単位の整数で（v = null は BOS）。 */
        fun logProbQ(prev: String?, word: String): Int {
            val hw = wordHash(word)
            return logProbQ(prev, hw, wordIndex(hw))
        }

        private fun logProbQ(prev: String?, hw: Int, wi: Int): Int =
            logProbQ(prev, if (prev == null) 0 else wordHash(prev), hw, wi)

        private fun logProbQ(prev: String?, hv: Int, hw: Int, wi: Int): Int {
            val lp1w = if (wi >= 0) lp1[wi].toInt() else lfloorQ
            if (prev == null) return lp1w
            val vi = wordIndex(hv)
            if (wi >= 0 && vi >= 0) {
                val p = pairValue(pairKey(hv, hw))
                if (p != Int.MIN_VALUE) return p
            }
            return (if (vi >= 0) la[vi].toInt() else 0) + lp1w
        }

        fun isKnown(word: String): Boolean = wordIndex(wordHash(word)) >= 0

        /** 対 (prev, word) が表に載っているか（共に出現した組か）。 */
        fun hasPair(prev: String, word: String): Boolean {
            val hv = wordHash(prev); val hw = wordHash(word)
            if (wordIndex(hv) < 0 || wordIndex(hw) < 0) return false
            return pairValue(pairKey(hv, hw)) != Int.MIN_VALUE
        }

        fun correction(prev: String?, word: String): Int {
            val hw = wordHash(word)
            val wi = wordIndex(hw)
            return correction(prev, if (prev == null) 0 else wordHash(prev), word, hw, wi)
        }

        /** [hv]/[hw]/[wi] を呼び出し側で求めた版（辺ごとのハッシュ・表引きの重複を避ける）。 */
        fun correction(prev: String?, hv: Int, word: String, hw: Int, wi: Int): Int {
            if (wi < 0 && oovSplit >= 1 && word.length >= 2 && (oovSplit == 2 || hasKanji(word))) {
                val parts = splitKnown(word)
                if (parts != null) {
                    var lp = 0.0; var pv = prev; var uni = 0.0
                    for (w in parts) { val h = wordHash(w); val i = wordIndex(h); lp += logProbQ(pv, h, i); uni += logProbQ(null, h, i); pv = w }
                    val eff = lp - (1.0 - uniBeta) * uni
                    return Math.rint(lam.toDouble() * (-eff / qs.toDouble()) + muScale * mu.toDouble()).toInt()
                }
            }
            val lpq = logProbQ(prev, hv, hw, wi)
            val oov = if (wi >= 0) 0.0 else omega.toDouble()
            if (uniBeta == 1f && muScale == 1f) {
                return Math.rint(lam.toDouble() * (-lpq / qs.toDouble()) + mu.toDouble() + oov).toInt()
            }
            val lp1w = if (wi >= 0) lp1[wi].toInt() else lfloorQ
            val eff = lpq - (1.0 - uniBeta) * lp1w
            return Math.rint(lam.toDouble() * (-eff / qs.toDouble()) + muScale * mu.toDouble() + uniBeta * oov).toInt()
        }

        /** 表に無い語を、表にある部分語（2 字以上優先、最長一致）に分ける。全部覆えなければ null。 */
        fun splitKnown(word: String): List<String>? {
            val out = ArrayList<String>(4)
            var i = 0
            while (i < word.length) {
                var j = minOf(word.length, i + 8)
                var found = -1
                while (j > i) {
                    if (j - i < word.length && wordIndex(wordHash(word.substring(i, j))) >= 0) { found = j; break }
                    j--
                }
                if (found < 0) return null
                out.add(word.substring(i, found)); i = found
            }
            return if (out.size >= 2) out else null
        }

        /** 文字列の末尾の、表にある最長の語（8 字まで、無ければ null）。 */
        fun contextFromText(text: String): String? {
            for (k in minOf(8, text.length) downTo 1) {
                val w = text.substring(text.length - k)
                if (wordIndex(wordHash(w)) >= 0) return w
            }
            return null
        }

        /** 文脈として使う語（表に無い複合語は最後の部分語）。 */
        fun contextWord(word: String): String {
            if (oovSplit == 0 || wordIndex(wordHash(word)) >= 0 || (oovSplit == 1 && !hasKanji(word))) return word
            return splitKnown(word)?.last() ?: word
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
                val din = DataInputStream(input.buffered(1 shl 16))
                val magic = ByteArray(4).also { din.readFully(it) }
                require(String(magic, Charsets.US_ASCII) == "SLC2") { "not an SLC2 table" }
                val nw = din.readInt()
                val np = din.readInt()
                val lam = din.readFloat()
                val mu = din.readFloat()
                val omega = din.readFloat()
                val qs = din.readFloat()
                val lfloor = din.readByte().toInt()
                val hashes = IntArray(nw) { din.readInt() }
                val lp1 = ByteArray(nw).also { din.readFully(it) }
                val la = ByteArray(nw).also { din.readFully(it) }
                val wk = IntArray(capacity(nw))
                val wi = IntArray(wk.size)
                val wm = wk.size - 1
                var zero = -1
                for (j in 0 until nw) {
                    val h = hashes[j]
                    if (h == 0) { zero = j; continue }
                    var i = mix(h) and wm
                    while (wk[i] != 0 && wk[i] != h) i = (i + 1) and wm
                    wk[i] = h; wi[i] = j
                }
                val pk = IntArray(capacity(np))
                val pv = ByteArray(pk.size)
                val pm = pk.size - 1
                val fps = IntArray(np) { din.readInt() }
                val vals = ByteArray(np).also { din.readFully(it) }
                for (j in 0 until np) {
                    val f = fps[j]
                    var i = mix(f) and pm
                    while (pk[i] != 0 && pk[i] != f) i = (i + 1) and pm
                    pk[i] = f; pv[i] = vals[j]
                }
                return Table(lam, mu, omega, qs, lfloor, wk, wi, zero, lp1, la, pk, pv, nw, np)
            }
        }
    }
}
