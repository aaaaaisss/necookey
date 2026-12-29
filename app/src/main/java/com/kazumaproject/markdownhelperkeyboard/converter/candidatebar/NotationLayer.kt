package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon

/**
 * 表記レイヤーの骨格（最終案 §3.4・段階3、2026-12-27）。
 *
 * 意味決定の後に、同じ意味の表記候補から辞書的優先順位で選ぶ。
 * 有限ボーナスの加算では優先順位を表現できないため、意味の点数には入れない。
 * 優先順位: ユーザー辞書・明示学習 > 相手の表記そのもの > 自分の表記傾向 > 一般表記。
 * かな化は意味マージンが小さい区間だけの対処として、ここでは条件だけを持つ。
 *
 * 意味の同一性（meaningId）は呼び出し側が与える。見る/観る/診る のような
 * 意味差のあるものは別 meaningId にし、こと/事 のような表記ゆれだけを束ねる。
 */
object NotationLayer {
    data class Variant(
        val surface: String,
        val meaningId: String,
        val userDictionary: Boolean = false,
        val explicitLearned: Boolean = false,
        /** 自分の表記傾向（0..1、学習で決める）。 */
        val ownTendency: Double = 0.0,
        /** 一般表記としての優先度（大きいほど優先）。 */
        val generalPriority: Double = 0.0,
    )

    data class Choice(val surface: String, val reason: String)

    /**
     * [meaningId] の表記を選ぶ。[partnerSurface] は相手の表記そのもの（表現バンク由来）。
     * 相手表記が意味の競合相手と一致する場合など、意味を覆す判断は呼び出し側で行い、
     * ここでは同じ意味の中だけを選ぶ。
     */
    fun choose(
        meaningId: String,
        variants: List<Variant>,
        partnerSurface: String? = null,
    ): Choice? {
        val same = variants.filter { it.meaningId == meaningId }
        if (same.isEmpty()) return null
        same.firstOrNull { it.userDictionary }?.let { return Choice(it.surface, "user_dictionary") }
        same.firstOrNull { it.explicitLearned }?.let { return Choice(it.surface, "explicit_learned") }
        if (partnerSurface != null) {
            same.firstOrNull { it.surface == partnerSurface }?.let { return Choice(it.surface, "partner") }
        }
        val byTendency = same.filter { it.ownTendency > 0.0 }.maxByOrNull { it.ownTendency }
        if (byTendency != null) return Choice(byTendency.surface, "own_tendency")
        val general = same.maxByOrNull { it.generalPriority } ?: return null
        return Choice(general.surface, "general")
    }

    /**
     * かな化してよいか。意味マージン（max-marginal）が小さく、誤漢字の痛みが大きい区間だけ。
     * 全部かな化を防ぐため、文全体ではなく区間ごとに判定する。
     */
    fun shouldKanaize(meaningMargin: Double, painIfWrong: Double, marginThreshold: Double = 0.25): Boolean =
        meaningMargin < marginThreshold && painIfWrong >= 1.0

    // ---- 意味束ねの実データ接続（影評価、2026-12-27） ----

    /** 表記同調の影評価。既定オフ = 計算もしない。true でも記録だけで表示は変えない。 */
    @Volatile
    @JvmStatic
    var shadowEnabled: Boolean = false

    /** 影記録（読み, 古典表記, 同調後表記）。端末では null。 */
    @Volatile
    var shadowSink: ((String, String, String) -> Unit)? = null

    private fun isKanji(c: Char) = c in '一'..'鿿' || c == '々'
    private fun isKana(c: Char) = c in 'ぁ'..'ゖ' || c in 'ァ'..'ヺ' || c == 'ー'
    private fun toHiragana(s: String): String =
        s.map { if (it in 'ァ'..'ヶ') (it.code - 0x60).toChar() else it }.joinToString("")
    private fun kanjiStem(s: String): String = s.takeWhile { isKanji(it) }

    /**
     * 同じ読み区間の表記 [a]/[b] が意味を変えない表記ゆれか。
     * (a) 一方がかなのみで読みと一致（ねてた/寝てた、いった/行った）、
     * (b) 漢字の幹が同じで送り仮名の有無だけ違う（行なう/行う）。
     * 橋/箸 のような漢字同士の同音異義、光る/光 の活用語尾脱落、
     * 食べた/食べて の活用違いは束ねない。tools/eval_hark/notation_shadow.py と同一定義。
     */
    /**
     * 明示修正で結ばれた表記対も束ねる版。[explicitPairs] は
     * (読み, 表記) の集合（UserHistory.explicitNotationPairs 由来）。
     * わらわら/笑笑 のように規則では束ねられない表記好みは、ユーザーが
     * 繰り返し直した対だけを束ねる（意味の競合を一般には束ねない）。
     */
    fun sameMeaningNotation(
        reading: String,
        a: String,
        b: String,
        explicitPairs: Set<Pair<String, String>>,
    ): Boolean {
        if (a == b) return true
        if ((reading to a) in explicitPairs || (reading to b) in explicitPairs) return true
        return sameMeaningNotation(reading, a, b)
    }

    /** [Variant.ownTendency] へ明示修正回数由来の傾向を供給して選ぶ。 */
    fun chooseWithOwnTendency(
        meaningId: String,
        variants: List<Variant>,
        reading: String,
        ownTendencyOf: (String, String) -> Double,
        partnerSurface: String? = null,
    ): Choice? = choose(
        meaningId,
        variants.map { it.copy(ownTendency = ownTendencyOf(reading, it.surface)) },
        partnerSurface,
    )

    fun sameMeaningNotation(reading: String, a: String, b: String): Boolean {
        if (a == b) return true
        for ((x, _) in listOf(a to b, b to a)) {
            if (x.isNotEmpty() && x.all { isKana(it) } && toHiragana(x) == toHiragana(reading)) {
                return true
            }
        }
        val sa = kanjiStem(a)
        val sb = kanjiStem(b)
        if (sa.isNotEmpty() && sa == sb) {
            val ra = a.drop(sa.length)
            val rb = b.drop(sb.length)
            if (ra.isNotEmpty() && rb.isNotEmpty() &&
                (ra.endsWith(rb) || rb.endsWith(ra)) &&
                kotlin.math.abs(ra.length - rb.length) == 1
            ) {
                return true
            }
        }
        return false
    }

    private val particleAfter = setOf('よ', 'ね', 'な', 'か', '、', '。', '！', '？', '!', '?', '・', ' ')

    /** かな表記の後ろに来てよい語境界の始まり（学校いったから・いったけど・いったと思う）。 */
    private val boundaryAfter = listOf(
        "から", "けど", "のに", "って", "と思う", "とおもう", "じゃん", "よね", "かも", "かな",
        "です", "でしょ", "だよ", "だね", "ても", "たら", "たり", "ので", "なら", "し、", "し。",
    )

    /**
     * かな表記が相手表現の中で語として現れているか（後ろが助詞・句読点・末尾、
     * または接続の始まり）。いったい の いった のように語の途中にあるものは拾わない
     * （後ろが い で境界のどれでもない）。tools/eval_hark/notation_shadow.py と同一定義。
     */
    private fun kanaOccurrence(text: String, kana: String): Boolean {
        var start = 0
        while (true) {
            val j = text.indexOf(kana, start)
            if (j < 0) return false
            val afterPos = j + kana.length
            val after = text.getOrNull(afterPos)
            if (after == null || after in particleAfter) return true
            if (boundaryAfter.any { text.startsWith(it, afterPos) }) return true
            start = j + 1
        }
    }

    /** 漢字表記が相手表現の中で独立した語として現れているか（前後が漢字でない）。 */
    private fun kanjiOccurrence(text: String, surface: String): Boolean {
        var start = 0
        while (true) {
            val j = text.indexOf(surface, start)
            if (j < 0) return false
            val before = text.getOrNull(j - 1)
            val after = text.getOrNull(j + surface.length)
            if ((before == null || !isKanji(before)) && (after == null || !isKanji(after))) {
                return true
            }
            start = j + 1
        }
    }

    /**
     * 古典の区間列 [words] に対し、相手表現 [partnerTexts]（表現バンクの相手側テキスト）
     * にある表記ゆれへ区間単位で同調した表記を返す。変更が無ければ古典表記のまま。
     * かな表記は区間記録に無いことがあるため読み区間から合成する。3字以上は相手文での
     * 語としての出現、2字と活用違い（相手 つく → 自分 ついた）は相手かな表記の抽出
     * （[ContextLexicon.partnerKanaFormsOf]、本番のラティス加点と同じ材料）で判定する。
     * 漢字表記は区間記録 [records] にあるものだけ使う。古典がかなの区間では、
     * その読みの漢字表記が実質1系統だけのとき限る（とる→撮る/取る は意味側）。
     */
    fun alignToPartner(
        reading: String,
        words: List<ChipWord>,
        records: List<SegmentCandidateRecord>,
        partnerTexts: Collection<String>,
        explicitPairs: Set<Pair<String, String>> = emptySet(),
    ): String {
        val classical = words.joinToString("") { it.output }
        if (partnerTexts.isEmpty() || words.isEmpty()) return classical
        val bounds = HashSet<Int>()
        for (w in words) { bounds += w.start; bounds += w.end }
        val kanjiFamilies = HashMap<Pair<Int, Int>, MutableSet<String>>()
        for (r in records) {
            val stem = kanjiStem(r.surface)
            if (stem.isNotEmpty()) {
                kanjiFamilies.getOrPut(r.inputStart to r.inputEnd) { HashSet() } += stem
            }
        }
        data class Cand(val start: Int, val end: Int, val surface: String, val tiling: Boolean = false)
        val cands = ArrayList<Cand>()
        // 相手かな表記（2字・活用違い含む）。本番経路のラティス加点と同じ抽出・同じ一致条件。
        val partnerKanaForms = ContextLexicon.partnerKanaFormsOf(partnerTexts)
        fun partnerKanaHit(kana: String): Boolean =
            kana.length >= 2 && kana.all { isKana(it) } &&
                (kana in partnerKanaForms ||
                    ContextLexicon.inflectionBases(kana).any { it in partnerKanaForms })
        for (s in reading.indices) {
            for (e in s + 2..reading.length) {
                val kana = reading.substring(s, e)
                if (!kana.all { isKana(it) }) continue
                if (partnerKanaHit(kana) ||
                    (e - s >= 3 && partnerTexts.any { kanaOccurrence(it, kana) })
                ) cands += Cand(s, e, kana)
            }
        }
        for (r in records) {
            if (r.inputEnd - r.inputStart >= 2 && !r.surface.all { isKana(it) } &&
                partnerTexts.any { kanjiOccurrence(it, r.surface) }
            ) {
                cands += Cand(r.inputStart, r.inputEnd, r.surface)
            }
        }
        // 記録タイリング緩和: 古典1区間を記録で2片に割り、片側だけ相手表記へ替えた合成候補。
        // 例: 古典 優しい人（1区間）→ やさしい＋人。片側の意味束ねと相手出現を確認済みのものだけ。
        val recBySpan = HashMap<Pair<Int, Int>, MutableSet<String>>()
        for (r in records) recBySpan.getOrPut(r.inputStart to r.inputEnd) { HashSet() } += r.surface
        fun pieceHit(surface: String, readingLen: Int): Boolean =
            if (surface.all { isKana(it) }) {
                partnerKanaHit(surface) ||
                    (readingLen >= 3 && partnerTexts.any { kanaOccurrence(it, surface) })
            } else {
                readingLen >= 2 && partnerTexts.any { kanjiOccurrence(it, surface) }
            }
        for (w in words) {
            for (mid in w.start + 1 until w.end) {
                for (left in recBySpan[w.start to mid].orEmpty()) {
                    for (right in recBySpan[mid to w.end].orEmpty()) {
                        if (left + right == w.output) continue
                        if (right.isNotEmpty() && w.output.endsWith(right)) {
                            val piece = w.output.dropLast(right.length)
                            if (piece.isNotEmpty() && piece != left &&
                                sameMeaningNotation(reading.substring(w.start, mid), piece, left, explicitPairs) &&
                                pieceHit(left, mid - w.start)
                            ) {
                                cands += Cand(w.start, w.end, left + right, tiling = true)
                            }
                        }
                        if (left.isNotEmpty() && w.output.startsWith(left)) {
                            val piece = w.output.drop(left.length)
                            if (piece.isNotEmpty() && piece != right &&
                                sameMeaningNotation(reading.substring(mid, w.end), piece, right, explicitPairs) &&
                                pieceHit(right, w.end - mid)
                            ) {
                                cands += Cand(w.start, w.end, left + right, tiling = true)
                            }
                        }
                    }
                }
            }
        }
        val usable = cands.filter { it.start in bounds && it.end in bounds }
            .sortedWith(compareByDescending<Cand> { it.end - it.start }.thenBy { it.start })
        val used = BooleanArray(reading.length)
        val chosen = HashMap<Int, Cand>()
        for (c in usable) {
            if ((c.start until c.end).any { used[it] }) continue
            val classicalSpan = words.filter { it.start >= c.start && it.end <= c.end }
                .joinToString("") { it.output }
            if (classicalSpan.isEmpty() || classicalSpan == c.surface) continue
            if (!c.tiling &&
                !sameMeaningNotation(reading.substring(c.start, c.end), classicalSpan, c.surface, explicitPairs)) continue
            if (classicalSpan.all { isKana(it) } && !c.surface.all { isKana(it) } &&
                (kanjiFamilies[c.start to c.end]?.size ?: 0) > 1
            ) {
                continue
            }
            chosen[c.start] = c
            for (k in c.start until c.end) used[k] = true
        }
        if (chosen.isEmpty()) return classical
        val out = StringBuilder()
        var pos = 0
        val wordByStart = words.associateBy { it.start }
        while (pos < reading.length) {
            val c = chosen[pos]
            val w = wordByStart[pos]
            when {
                c != null -> { out.append(c.surface); pos = c.end }
                w != null -> { out.append(w.output); pos = w.end }
                else -> return classical
            }
        }
        return out.toString()
    }
}
