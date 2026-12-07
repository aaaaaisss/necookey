package com.kazumaproject.markdownhelperkeyboard.converter.hybrid

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment

/**
 * 別のかな漢字変換器（[PathScorer]、いまは S9）の上位の経路。cost は小さいほど良い（その変換器の単位）。
 * segments は語ごとの「読みの終わりの位置」と表記。モデルに依存しない口（LLM を差し替えても同じ形で渡す）。
 */
data class ScoredPath(val cost: Double, val segments: List<Seg>) {
    data class Seg(val readingEnd: Int, val surface: String)
    val surface: String get() = segments.joinToString("") { it.surface }
}

/**
 * 文全体の上位 k 経路を返す変換器（モデル非依存の口）。[strongPreference] は「この変換器が古典の表記を
 * これだけ嫌っていれば採る」コスト差（変換器の単位。S9 は 2000）。
 */
interface PathScorer {
    val name: String
    val strongPreference: Double
    fun accepts(reading: String): Boolean

    /** 左文脈 [leftContext] のもとで [reading] の上位 [k] 経路（1 位が先頭）。[timeoutMs] 以内に出なければ null。 */
    suspend fun paths(leftContext: String, reading: String, k: Int, timeoutMs: Long): List<ScoredPath>?
}

/**
 * 選び分けの段（2026-12-08）: 古典変換器（Sumire のラティス＋SUMIRE-LM の並べ替え）の 1 位を既定にし、
 * 別の変換器の 1 位と表記が違う「文節」（両者の語の区切りが共に切れる位置で区切った区間）ごとに、次をすべて満たすときだけ
 * 別の変換器の表記を採る。
 *
 * 1. 古典側もその表記を持てる: 古典のプール（n=50）に、その区間がその区切り・その表記の候補があり、そのコストと
 *    古典の表記を持つ最良の候補のコストの差が [Config.classicalSlack] 以下（古典の経路として成り立つ表記だけ）。
 * 2. 別の変換器が古典の表記をはっきり嫌う: その変換器の上位経路のうち古典の表記を持つ最良の経路と 1 位のコスト差が
 *    [PathScorer.strongPreference] 以上（上位に無ければ無限大）。
 * 3. 語の構造が食い違う区間は採らない: 区間の内側の区切りが交差する（古典 いた|靴|が・S9 痛く|つが）。片方がもう片方を
 *    細かくしただけ（折れ行く／俺|行く）は同音の選びなので採ってよい。
 * 4. 表記の好みだけの差は採らない: 古典がかなだけの区間（わざとのかな・ツギハギ修復）を漢字にしない、漢字をかなだけにしない
 *    （何→なに）、カタカナを増やさない、数の書き方だけの差（八月/8月）は採らない。
 *
 * サンドボックスでの評価（/workspace/work/ov/veto5.py、lenient、+直し/−壊し、並べ替えの差し戻しと 33 字以上を含む）:
 * in+reg+dia 298→303（+6/−1）、端末の回帰セット 122→125（+3/−0）、AJIMEE 142→153（+15/−4、評価だけ）。
 * 学習辞書・ユーザー辞書が 1 位を決めた変換には呼ばない（呼び出し側で判定）。画面文脈の語を含む文節は [protect] で守る。
 */
object HybridChunkSelector {
    data class Config(
        val classicalSlack: Int = DEFAULT_CLASSICAL_SLACK,
    )

    const val DEFAULT_CLASSICAL_SLACK = 4000

    /** 古典のプールの 1 件（表記・コスト・語分割）。 */
    data class PoolEntry(val cost: Int, val segments: List<CandidateConversionSegment>)

    data class Replaced(val start: Int, val end: Int, val classical: String, val other: String)

    data class Result(
        val string: String,
        val segments: List<CandidateConversionSegment>,
        val replaced: List<Replaced>,
    )

    private class Tok(val end: Int, val surface: String)

    private fun toksOfSegments(reading: String, segs: List<CandidateConversionSegment>): List<Tok>? {
        if (segs.isEmpty()) return null
        var p = 0
        val out = ArrayList<Tok>(segs.size)
        for (s in segs) {
            if (s.inputStart != p || s.inputEnd <= p || s.inputEnd > reading.length) return null
            out += Tok(s.inputEnd, s.output)
            p = s.inputEnd
        }
        return if (p == reading.length) out else null
    }

    private fun toksOfPath(reading: String, path: ScoredPath): List<Tok>? {
        if (path.segments.isEmpty()) return null
        var p = 0
        val out = ArrayList<Tok>(path.segments.size)
        for (s in path.segments) {
            if (s.readingEnd <= p || s.readingEnd > reading.length) return null
            out += Tok(s.readingEnd, s.surface)
            p = s.readingEnd
        }
        return if (p == reading.length) out else null
    }

    private fun cuts(t: List<Tok>): Set<Int> = HashSet<Int>(t.size + 1).apply { add(0); t.forEach { add(it.end) } }

    private fun piece(t: List<Tok>, a: Int, b: Int): String {
        val sb = StringBuilder()
        var st = 0
        for (tok in t) {
            if (st >= a && tok.end <= b) sb.append(tok.surface)
            st = tok.end
        }
        return sb.toString()
    }

    private fun tokensIn(t: List<Tok>, a: Int, b: Int): List<String> {
        val out = ArrayList<String>()
        var st = 0
        for (tok in t) {
            if (st >= a && tok.end <= b) out += tok.surface
            st = tok.end
        }
        return out
    }

    private fun spansIn(t: List<Tok>, a: Int, b: Int): List<Triple<Int, Int, String>> {
        val out = ArrayList<Triple<Int, Int, String>>()
        var st = 0
        for (tok in t) {
            if (st >= a && tok.end <= b) out += Triple(st, tok.end, tok.surface)
            st = tok.end
        }
        return out
    }

    private fun <T> bestWith(cands: List<Pair<T, List<Tok>>>, a: Int, b: Int, p: String, cost: (T) -> Double): Double? {
        var best: Double? = null
        for ((c, t) in cands) {
            val cs = cuts(t)
            if (a in cs && b in cs && piece(t, a, b) == p) {
                val v = cost(c)
                if (best == null || v < best) best = v
            }
        }
        return best
    }

    /** 区間 (a, b) の内側の区切りが互いに交差するか（どちらの内側の区切りも、相手の部分集合でない）。 */
    private fun crosses(ct: List<Tok>, st: List<Tok>, a: Int, b: Int): Boolean {
        val ci = ct.asSequence().map { it.end }.filter { it in (a + 1) until b }.toSet()
        val si = st.asSequence().map { it.end }.filter { it in (a + 1) until b }.toSet()
        return ci.isNotEmpty() && si.isNotEmpty() && !si.containsAll(ci) && !ci.containsAll(si)
    }

    private fun isNumChar(c: Char) = c in '0'..'9' || c in '０'..'９' || c in "〇一二三四五六七八九十百千万"
    private fun isKanji(c: Char) = c in '\u4E00'..'\u9FFF' || c == '々'
    private fun isKatakana(c: Char) = c in '\u30A1'..'\u30FA'
    private fun isHiraganaOnly(s: String) = s.isNotEmpty() && s.all { it in '\u3041'..'\u3096' || it == 'ー' }

    /** 数の書き方だけの違い（八月/8月・二千五年/２００５年）。 */
    internal fun numberFormatOnly(cp: String, sp: String): Boolean =
        cp.any(::isNumChar) && sp.any(::isNumChar) && cp.filterNot(::isNumChar) == sp.filterNot(::isNumChar)

    /** 表記の好みだけの差（漢字→かなだけ、カタカナを増やす）。 */
    internal fun styleOnly(cp: String, sp: String): Boolean {
        if (cp.any(::isKanji) && sp.none(::isKanji) && sp.none(::isKatakana)) return true
        if (sp.count(::isKatakana) > cp.count(::isKatakana)) return true
        return false
    }

    /** カタカナをひらがなにするだけの差（チムドンドン→チムどんどん・ウノ→うの、2026-12-08、並べ替えの無い経路の評価で出た）。 */
    internal fun katakanaToHiraganaOnly(cp: String, sp: String): Boolean =
        sp.count(::isKatakana) < cp.count(::isKatakana) && foldKana(cp) == foldKana(sp)

    private fun foldKana(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in '\u30A1'..'\u30F6') (c - 0x60) else c)
    }

    /** 並べ替えの差し戻しに要る、別の変換器の迷いの差（1 位と表記の違う最初の経路のコスト差、S9 の単位）。 */
    const val DEFAULT_VETO_MARGIN = 2000.0

    /**
     * 並べ替え（SUMIRE-LM）の差し戻し: 別の変換器の 1 位がラティスの 1 位 [latticeTop] と同じ表記（NFKC）で、その迷いの差
     * （1 位と、表記の違う最初の経路のコスト差）が [minMargin] 以上なら true（並べ替えをやめてラティスの 1 位に戻す）。
     * 評価（/workspace/work/ov/veto3.py）: 並べ替え後の差が表記の好みだけなら戻さない形で、lenient は全セット不変、
     * ラティスが直った文（余裕でごじまえに → 5時前、並べ替えが 誤字前 に戻していた）を守る。
     */
    fun agreesWithLattice(
        latticeTop: String,
        paths: List<ScoredPath>,
        minMargin: Double = DEFAULT_VETO_MARGIN,
        rerankTop: String? = null,
    ): Boolean {
        // 並べ替えの差が表記の好みだけ（並べ替えの歯止めが選んだ かな・漢字、カタカナ、数の書き方）なら戻さない
        // （ソラン→そらん、は磨いて→歯磨いて のような歯止めを壊さない）
        if (rerankTop != null && rerankTop != latticeTop) {
            var p = 0
            while (p < rerankTop.length && p < latticeTop.length && rerankTop[p] == latticeTop[p]) p++
            var q = 0
            while (q < rerankTop.length - p && q < latticeTop.length - p &&
                rerankTop[rerankTop.length - 1 - q] == latticeTop[latticeTop.length - 1 - q]
            ) q++
            val cp = rerankTop.substring(p, rerankTop.length - q)
            val sp = latticeTop.substring(p, latticeTop.length - q)
            // ただし ラティスの漢字の語 → ひらがなだけ（始まる→はじまる・映画→えいが、カタカナを含まない）は好みではなく
            // 並べ替えの崩しとして扱い、S9 がラティスの 1 位をはっきり選んでいれば戻す（2026-12-08、veto7.py: exact +4・壊れ 0、lenient 不変）
            val kanjiToHiragana = isHiraganaOnly(cp) && sp.any(::isKanji) && sp.none(::isKatakana)
            if (!kanjiToHiragana && (numberFormatOnly(cp, sp) || styleOnly(cp, sp) || (isHiraganaOnly(cp) && !isHiraganaOnly(sp)))) return false
        }
        val top = paths.firstOrNull() ?: return false
        val s = top.surface
        if (nfkc(s) != nfkc(latticeTop)) return false
        val second = paths.drop(1).firstOrNull { it.surface != s } ?: return true
        return second.cost - top.cost >= minMargin
    }

    /** ツギハギ修復の漢字片を戻すのに要る、別の変換器の確かさ（その語を持たない最良の経路とのコスト差）。 */
    const val DEFAULT_RESTORE_MARGIN = 3000.0

    /**
     * ツギハギ修復（TsugihagiKanaRepair）がかなに戻した区間のうち、別の変換器の 1 位が同じ区間・同じ表記で持ち、
     * それを持たない経路より [minMargin] 以上確かな古典の語（片）だけを漢字に戻す（2026-12-08）。
     * のうちほんとうの → のうち本当の（農地 は戻さない）、めざめろごと → 目覚めろごと。カタカナだけの語（メカワイン）は戻さない。
     * [topSegments] = 1 位（かなの区間を含む）、[latticeSegments] = ラティスの 1 位（修復前）の語分割。
     * かなの区間 = 1 位のひらがなだけの文節で、読みそのものと同じ・ラティスの 2 語以上をちょうど覆うもの。
     * 評価（/workspace/work/ov/tsgfix_struct.py、TH=3000）: 全セットで変化 3（dz28 lenient 直し・k02 exact 直し・a1776 中立）、壊れ 0。
     */
    fun restoreKanaRepair(
        reading: String,
        topSegments: List<CandidateConversionSegment>,
        latticeSegments: List<CandidateConversionSegment>,
        paths: List<ScoredPath>,
        minMargin: Double = DEFAULT_RESTORE_MARGIN,
    ): Result? {
        val first = paths.firstOrNull() ?: return null
        fun spansOf(p: ScoredPath): Set<Triple<Int, Int, String>> {
            val out = HashSet<Triple<Int, Int, String>>()
            var st = 0
            for (s in p.segments) { out += Triple(st, s.readingEnd, s.surface); st = s.readingEnd }
            return out
        }
        val pathSpans = paths.map { it.cost to spansOf(it) }
        val firstSpans = spansOf(first)
        fun sure(tok: Triple<Int, Int, String>): Boolean {
            val with = pathSpans.filter { tok in it.second }.minOfOrNull { it.first } ?: return false
            val without = pathSpans.filter { tok !in it.second }.minOfOrNull { it.first } ?: return true
            return without - with >= minMargin
        }
        val out = ArrayList<CandidateConversionSegment>()
        val replaced = ArrayList<Replaced>()
        fun addKana(a: Int, b: Int) {
            val last = out.lastOrNull()
            if (last != null && last.inputEnd == a && isHiraganaOnly(last.output) && last.output == reading.substring(last.inputStart, last.inputEnd)) {
                out[out.size - 1] = CandidateConversionSegment(last.inputStart, b, reading.substring(last.inputStart, b))
            } else {
                out += CandidateConversionSegment(a, b, reading.substring(a, b))
            }
        }
        for (seg in topSegments) {
            val a = seg.inputStart
            val b = seg.inputEnd
            val isKanaRun = a in 0..b && b <= reading.length && isHiraganaOnly(seg.output) && seg.output == reading.substring(a, b)
            val inner = if (isKanaRun) latticeSegments.filter { it.inputStart >= a && it.inputEnd <= b } else emptyList()
            val covers = inner.size >= 2 && inner.first().inputStart == a && inner.last().inputEnd == b &&
                inner.zipWithNext().all { (x, y) -> x.inputEnd == y.inputStart } && inner.joinToString("") { it.output } != seg.output
            if (!covers) { out += seg; continue }
            for (t in inner) {
                val tok = Triple(t.inputStart, t.inputEnd, t.output)
                if (tok in firstSpans && !t.output.all { isKatakana(it) || it == 'ー' } && sure(tok)) {
                    out += CandidateConversionSegment(t.inputStart, t.inputEnd, t.output)
                    replaced += Replaced(t.inputStart, t.inputEnd, reading.substring(t.inputStart, t.inputEnd), t.output)
                } else {
                    addKana(t.inputStart, t.inputEnd)
                }
            }
        }
        if (replaced.isEmpty()) return null
        return Result(out.joinToString("") { it.output }, out, replaced)
    }

    private fun nfkc(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)

    /**
     * [classicalSegments] = 古典の 1 位の語分割（読み全体を覆う）、[pool] = 古典のプール（Sumire の順、全読み候補）、
     * [paths] = 別の変換器の上位経路（1 位が先頭）。採る区間が無ければ null。
     */
    fun select(
        reading: String,
        classicalSegments: List<CandidateConversionSegment>,
        pool: List<PoolEntry>,
        paths: List<ScoredPath>,
        strongPreference: Double,
        config: Config = Config(),
        protect: ((String) -> Boolean)? = null,
        /**
         * 読みの区間 [start, end) とその表記の古典の語を守るか（学習辞書にある語、2026-12-08）。利用者が選び直して覚えさせた
         * 語を S9 が次の変換で戻すと、直しても直しても戻る（学習が効かない）。区間の中に守る語があれば区間ごと替えない。
         */
        protectSpan: ((start: Int, end: Int, surface: String) -> Boolean)? = null,
    ): Result? {
        val ct = toksOfSegments(reading, classicalSegments) ?: return null
        val top = paths.firstOrNull() ?: return null
        val st = toksOfPath(reading, top) ?: return null
        val common = cuts(ct).intersect(cuts(st)).sorted()
        val poolToks = pool.mapNotNull { e -> toksOfSegments(reading, e.segments)?.let { e.cost to it } }
        val pathToks = paths.mapNotNull { p -> toksOfPath(reading, p)?.let { p.cost to it } }
        val p0 = pool.firstOrNull()?.cost?.toDouble() ?: 0.0
        val s0 = top.cost
        val replaced = ArrayList<Replaced>()
        for (k in 0 until common.size - 1) {
            val a = common[k]
            val b = common[k + 1]
            val cp = piece(ct, a, b)
            val sp = piece(st, a, b)
            if (cp == sp) continue
            // 区間の中の語の区切りが交差する（古典 いた|靴|が と S9 痛く|つが）＝同音の選びではなく語の構造の食い違いなので替えない
            if (crosses(ct, st, a, b)) continue
            if (numberFormatOnly(cp, sp)) continue
            if (isHiraganaOnly(cp) && !isHiraganaOnly(sp)) continue
            if (styleOnly(cp, sp) || katakanaToHiraganaOnly(cp, sp)) continue
            // 画面文脈の語など、呼び出し側が守る語を含む古典の文節は替えない
            if (protect != null && tokensIn(ct, a, b).any(protect)) continue
            if (protectSpan != null && spansIn(ct, a, b).any { (s0, e0, w) -> protectSpan(s0, e0, w) }) continue
            val pcS = bestWith(poolToks, a, b, sp) { it.toDouble() } ?: continue
            val pcC = bestWith(poolToks, a, b, cp) { it.toDouble() } ?: p0
            if (pcS - pcC > config.classicalSlack) continue
            val scC = bestWith(pathToks, a, b, cp) { it }
            val sdiff = if (scC == null) Double.POSITIVE_INFINITY else scC - s0
            if (sdiff < strongPreference) continue
            replaced += Replaced(a, b, cp, sp)
        }
        if (replaced.isEmpty()) return null
        val segs = ArrayList<CandidateConversionSegment>()
        var start = 0
        for (tok in ct) {
            val r = replaced.firstOrNull { start >= it.start && start < it.end }
            if (r == null) {
                segs += CandidateConversionSegment(start, tok.end, tok.surface)
            } else if (r.start == start) {
                var s2 = 0
                for (t2 in st) {
                    if (s2 >= r.start && t2.end <= r.end) segs += CandidateConversionSegment(s2, t2.end, t2.surface)
                    s2 = t2.end
                }
            }
            start = tok.end
        }
        return Result(segs.joinToString("") { it.output }, segs, replaced)
    }
}
