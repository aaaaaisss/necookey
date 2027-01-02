package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import java.text.Normalizer

/**
 * 「古典の上に AI の印」（2026-12-15、nk-dia/h1215/mark/MARK_RESULTS.md）。入力欄・確定は古典の 1 位のまま。打つ手が止まったとき
 * S9 の 1 位を読みでそろえ、違う範囲（同じ読み）のうち S9 が自信のあるものだけ、その範囲を含むチップに小さな印を付け、
 * チップの候補の 1 番目に S9 の表記を置く。印のチップのタップで S9 の表記を 1 回で受け入れる（古典の表記は 2 番目に残る）。
 *
 * [AiMark] の [start]..[end] は読みの位置（UTF-16）で、古典の 1 位と S9 の 1 位の両方で語の境目になる位置（共通の切れ目）。
 *
 * 印ゲート（margin ≥ [AiMarks.DEFAULT_MIN_MARGIN]）を通らなくても、判別器が推す食い違い
 * （[AiMarks.suggestionsFrom]）は [ChipBarState.aiSuggestions] に同じ形で入る。こちらは点も
 * タップ受け入れも無く、チップ選択時の下段で今の表記の次に置くだけ（1 位・確定は変えない）。
 * [prob] はその判別器の確率（印では null）。
 */
data class AiMark(val start: Int, val end: Int, val surface: String, val prob: Double? = null)

/**
 * S9 の 1 位（語の読みの範囲と表記）と 1 位・2 位の経路コストの差。
 * [spanMargins] は語ごとの区間 margin（その語と違う経路のうち最良のものとのコスト差、words と同順・同数）。
 * nativeMark が実機で充填する。旧形式・不正形式では null（文全体 [margin] だけが使える）。
 */
data class AiTop(val margin: Double, val words: List<ChipWord>, val spanMargins: DoubleArray? = null)

object AiMarks {
    /**
     * S9 の 1 位・2 位の差の下限（mark/grid.txt の margin だけのゲート。big: m500 精度 60%・正しい文 100 あたり誤った印 4.6、
     * m1000 66%・1.9。目標「100 あたり 5 以下」で印の多い 500 を採る）。
     */
    const val DEFAULT_MIN_MARGIN = 500.0

    /**
     * S9 の判定（古典の文の語ごとの margin、[com.kazumaproject.markdownhelperkeyboard.s9.JudgeWord]）で
     * これ以上なら印を付ける／自動で S9 の表記に置き換える。オフライン 651 文（work/judge_compare、2026-12-29）:
     * 4,700 以上の自動置き換えで壊し 0・直し 48。印は 1,000 から（14軒 1,886 など）。
     */
    // 2026-12-30 実機ログ 37 件: 4,000〜4,700 に壊しなしの直し（リソース 4,049・月 4,211）、600〜1,000 に まじか 643。
    // 打鍵ごとに判定して直しを引き継ぐ形にしたので、一度線を越えた直しが残る。
    const val JUDGE_MARK_MARGIN = 600.0
    // 2027-01-01 実機2回分: 自動直しの戻し率が margin 4000-6000 で約31%
    // （戻し14 / そのまま31）、6000-10000 で約14%（3 / 19）。4000-6000 は
    // 自動ではなく印に落とす。モデル差し替え時の校正で引き直す前提。
    const val JUDGE_AUTO_MARGIN = 6000.0
    /** 自動で置き換える直し先の確かさ（S9 の 1 位の語と、同じ範囲の別の語との差の下限）。 */
    const val JUDGE_TARGET_MARGIN = 500.0

    /** 食い違う範囲 [spans] のうち、古典の語の判定 margin（範囲に重なる語の最大）を付けて返す。判定が無い範囲は除く。 */
    fun judgedSpans(spans: List<AiMark>, judged: List<com.kazumaproject.markdownhelperkeyboard.s9.JudgeWord>): List<Pair<AiMark, Double>> =
        spans.mapNotNull { d ->
            val m = judged.filter { it.start < d.end && it.end > d.start }.maxOfOrNull { it.margin } ?: return@mapNotNull null
            d to m
        }

    /**
     * 判定で直さない食い違い（2026-12-29 実機「笑笑」がチャットで 3 回「わらわら」にされた）: 表記の揺れ、
     * または S9 の表記がかなだけ（漢字をかなに開くのは誤りの直しでなく表記の好み＝学習の仕事）。
     */
    fun isStyleOnly(ours: String, ai: String, context: String = ""): Boolean {
        if (ai.isEmpty() || ours.isEmpty()) return true
        if (isVariant(ai, ours)) return true
        val kanaOnly = ai.all { it in '\u3041'..'\u309F' || it in '\u30A0'..'\u30FF' || !Character.isLetter(it) }
        // 文脈（相手の文・入力欄）にそのかなの表記があれば直す（「まおが吐いた」の まお など）
        return kanaOnly && ours.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } &&
            !context.contains(ai)
    }

    /** これより短い読み（かなの字数）では S9 を走らせない。 */
    const val MIN_READING_KANA = 4

    /**
     * 古典の 1 位 [ours] と S9 の 1 位 [ai] を読みでそろえ、印を付ける範囲を返す。
     * - 文全体の margin < [minMargin] なら印なし（文ごとの自信）。区間 margin があるときは範囲ごとに
     *   その最小値も [minMargin] 以上を要求する（両ゲート併用。下のコメント参照）。
     * - 範囲 = 隣り合う共通の切れ目の間で、表記が違い、表記の揺れ（わかる/分かる・カナ/かな・漢数字/数字 など）でないもの。
     * - [isProtected] が真の古典の語（学習・ユーザー辞書で決まった語）を含む範囲には付けない。
     * どちらかの経路が読み全体を隙間なく覆っていなければ空。
     */
    fun compute(
        reading: String,
        ours: List<ChipWord>,
        ai: AiTop,
        minMargin: Double = DEFAULT_MIN_MARGIN,
        isProtected: (ChipWord) -> Boolean = { false },
    ): List<AiMark> {
        val perSpan = ai.spanMargins?.takeIf { it.size == ai.words.size }
        // 区間 margin が充填されても文全体ゲートは外さない（安全側、2026-12-28）。
        // 区間 margin は定義上どれも文全体 margin 以上（その語で違う経路との差の最小値で、
        // 2 位経路との差が下限）なので、区間ゲートだけに替えると同じ minMargin=500 でも
        // 「文全体は 500 未満だが、食い違う区間だけ 500 以上」の印が新たに増える方向にしか動かない。
        // 500 は文全体 margin で較正した値（DEFAULT_MIN_MARGIN の grid）で、増える印の精度は未測定。
        // 既定の見える挙動は変えず、区間 margin はまず影評価（S9Discriminator の素性。オフライン学習も
        // 区間 margin 前提で、実機が文全体 margin を渡していた分布ずれの解消）に使う。
        // 区間ゲート単独への切替は、増える印の精度を測ってから（この if の文全体条件を落とすだけ）。
        // 併用下では区間ゲートは通常は冗長だが、定義と食い違う値が来たときに印を止める側に働く。
        if (ai.margin < minMargin) return emptyList()
        if (!covers(ours, reading.length) || !covers(ai.words, reading.length)) return emptyList()
        val ourCuts = ours.mapTo(HashSet()) { it.end }
        val common = listOf(0) + ai.words.map { it.end }.filter { it in ourCuts }
        val out = ArrayList<AiMark>()
        for ((a, b) in common.zipWithNext()) {
            val mine = ours.filter { it.start >= a && it.end <= b }
            val theirIdx = ai.words.indices.filter { ai.words[it].start >= a && ai.words[it].end <= b }
            val theirs = theirIdx.map { ai.words[it] }
            val s1 = mine.joinToString("") { it.output }
            val s2 = theirs.joinToString("") { it.output }
            if (s1 == s2 || s2.isEmpty() || isVariant(s1, s2)) continue
            if (mine.any(isProtected)) continue
            if (perSpan != null) {
                val spanMargin = theirIdx.minOfOrNull { perSpan[it] } ?: 0.0
                if (spanMargin < minMargin) continue
            }
            out += AiMark(a, b, s2)
        }
        return out
    }

    /**
     * margin ゲートなしの食い違い全部（表記の揺れは除く、保護は除かない）。
     * 判別器の評価対象で、保護・確率の判定は [suggestionsFrom] 側（判別器の
     * protected は記録・確定表記まで見るので、印の語単位チェックより広い）。
     */
    fun allDifferingSpans(reading: String, ours: List<ChipWord>, ai: AiTop): List<AiMark> =
        compute(reading, ours, ai, minMargin = Double.NEGATIVE_INFINITY)

    /**
     * 下段の先頭側へ繰り上げる食い違いの確率の下限。既存の三択の印帯
     * （[ProtectedSegments.decide] の markThreshold = 0.3。人が選ぶ前提で見せる帯）と
     * 同じ値を使う。下段 2 番目は印（点＋タップ受け入れ）より弱い見せ方で、今の表記が
     * 1 番目に残るため、この帯で足りる。新しい閾値は作らない。
     */
    const val SUGGESTION_MIN_PROB = 0.3

    /**
     * 判別器の判定から下段繰り上げ分を選ぶ: 保護区間でなく、確率が
     * [SUGGESTION_MIN_PROB] 以上で、既に印になっている範囲でないもの。
     * 表記の揺れは評価対象（[allDifferingSpans]）の時点で除かれている。
     */
    fun suggestionsFrom(
        decisions: List<S9Discriminator.ShadowDecision>,
        marks: List<AiMark>,
    ): List<AiMark> = decisions
        .filter { d ->
            !d.protected && d.prob >= SUGGESTION_MIN_PROB &&
                marks.none { it.start == d.start && it.end == d.end }
        }
        .map { AiMark(it.start, it.end, it.s9Surface, it.prob) }

    private fun covers(words: List<ChipWord>, length: Int): Boolean =
        words.isNotEmpty() && words.first().start == 0 && words.last().end == length &&
            words.zipWithNext().all { (x, y) -> x.end == y.start } && words.all { it.start < it.end }

    /**
     * チップ [chip] に出す S9 の表記（チップの中の印の範囲を S9 の表記に替えたもの）。印が無い・チップが印の範囲をまたぐ・
     * チップの表記を利用者が変えた（選んだ・区切りを変えた）・チップの表記が 1 位経路の同じ範囲と合わない、なら null。
     */
    fun chipSurface(state: ChipBarState, chip: Chip): String? =
        surfaceFor(state, chip, state.aiMarks)

    /**
     * チップに重なる印があるか（ドット表示用、2027-01-02監査S3）。
     * [chipSurface] はチップまたぎ印で null になるため、区切り崩れの印が存在自体見えなかった。
     * ドットは関係チップ全部に付け、下段表記は従来どおり範囲が収まるチップだけに出す。
     */
    fun hasOverlappingMark(state: ChipBarState, chip: Chip): Boolean =
        chip.origin != Chip.Origin.PICKED &&
            state.aiMarks.any { it.end > chip.start && it.start < chip.end }

    /**
     * チップ [chip] の下段 2 番目に置く S9 の表記（[ChipBarState.aiSuggestions] 版の [chipSurface]）。
     * 候補を選んだチップ（PICKED）では出さない。区切りを直したチップ（RESIZED）では、
     * 区切り崩れ対策として、チップの範囲が食い違い範囲とちょうど合う場合と、
     * 1 位経路の同じ範囲の表記のままの場合に限り出す（区切りを直した直後に
     * 正解表記が辞書の後ろへ埋もれるのを防ぐ。点・タップ受け入れは付けない）。
     */
    fun suggestionSurface(state: ChipBarState, chip: Chip): String? =
        surfaceFor(state, chip, state.aiSuggestions, allowResized = true)

    private fun surfaceFor(
        state: ChipBarState,
        chip: Chip,
        spans: List<AiMark>,
        allowResized: Boolean = false,
    ): String? {
        if (spans.isEmpty()) return null
        if (chip.origin == Chip.Origin.PICKED) return null
        if (chip.origin == Chip.Origin.RESIZED) {
            if (!allowResized) return null
            // 区切りを直して食い違い範囲そのものになったチップは、その表記をそのまま出す。
            spans.firstOrNull { it.start == chip.start && it.end == chip.end }?.let { m ->
                return m.surface.takeIf {
                    it.isNotEmpty() && it != chip.output && !isVariant(it, chip.output)
                }
            }
            // それ以外は下の 1 位経路との照合（表記が 1 位のまま）を通ったときだけ。
        }
        val primary = state.whole.primary ?: return null
        val marks = spans.filter { it.end > chip.start && it.start < chip.end }
        if (marks.isEmpty() || marks.any { it.start < chip.start || it.end > chip.end }) return null
        val words = primary.words.filter { it.start >= chip.start && it.end <= chip.end }
        if (words.isEmpty() || words.first().start != chip.start || words.last().end != chip.end) return null
        if (words.joinToString("") { it.output } != chip.output) return null
        val sb = StringBuilder()
        var i = 0
        while (i < words.size) {
            val w = words[i]
            val m = marks.firstOrNull { it.start == w.start }
            if (m == null) {
                sb.append(w.output)
                i++
                continue
            }
            sb.append(m.surface)
            while (i < words.size && words[i].end <= m.end) i++
            if (words.getOrNull(i - 1)?.end != m.end) return null
        }
        val s = sb.toString()
        return s.takeIf { it.isNotEmpty() && it != chip.output }
    }

    // ---- 表記の揺れ（評価の ev3_metrics.variant を簡単にしたもの） ----

    private fun nfkc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC)

    private fun hira(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in 'ァ'..'ヶ') (c - 0x60) else c)
    }

    private val KNUM = mapOf('〇' to '0', '零' to '0', '一' to '1', '二' to '2', '三' to '3', '四' to '4', '五' to '5',
        '六' to '6', '七' to '7', '八' to '8', '九' to '9')

    private fun digits(s: String): String = buildString(s.length) { for (c in s) append(KNUM[c] ?: c) }

    private val VARIANT_KANA: Map<String, Set<String>> = mapOf(
        "何" to setOf("なに", "なん"), "来" to setOf("く", "き", "こ"), "事" to setOf("こと"), "時" to setOf("とき"),
        "物" to setOf("もの"), "無" to setOf("な"), "出来" to setOf("でき"), "下さ" to setOf("くださ"), "下" to setOf("くだ"),
        "行" to setOf("い", "ゆ"), "見" to setOf("み"), "出" to setOf("で"), "前" to setOf("まえ"), "為" to setOf("ため"),
        "所" to setOf("ところ"), "方" to setOf("ほう", "かた"), "達" to setOf("たち"), "様" to setOf("さま", "よう"),
        "位" to setOf("くらい", "ぐらい"), "程" to setOf("ほど"), "迄" to setOf("まで"), "頃" to setOf("ころ", "ごろ"),
        "中" to setOf("なか", "じゅう"), "良" to setOf("よ", "い"), "色々" to setOf("いろいろ"), "皆" to setOf("みんな", "みな"),
        "今日" to setOf("きょう"), "明日" to setOf("あした", "あす"), "昨日" to setOf("きのう"), "一緒" to setOf("いっしょ"),
        "有" to setOf("あ"), "居" to setOf("い"), "貰" to setOf("もら"), "頂" to setOf("いただ"), "致" to setOf("いた"),
        "言" to setOf("い"), "分" to setOf("わ"),
    )
    private val VARIANT_KANJI: List<Set<String>> = listOf(
        setOf("測", "量", "計"), setOf("作", "造"), setOf("聞", "聴"), setOf("見", "観"), setOf("付", "附"), setOf("渡", "亘"),
        setOf("1日", "一日"),
    )

    /** 表記の揺れだけの違いか（NFKC・カタカナ/ひらがな・漢数字/数字・よくある送り/かな書き）。 */
    fun isVariant(a0: String, b0: String): Boolean {
        val a = nfkc(a0)
        val b = nfkc(b0)
        if (a == b) return true
        val a2 = nfkc(digits(a))
        val b2 = nfkc(digits(b))
        if (a2 == b2 || hira(a2) == hira(b2)) return true
        // 共通の頭と尾を除いた真ん中だけを比べる（difflib の代わり。真ん中が 1 か所の違いのとき）
        var p = 0
        while (p < a2.length && p < b2.length && a2[p] == b2[p]) p++
        var q = 0
        while (q < a2.length - p && q < b2.length - p && a2[a2.length - 1 - q] == b2[b2.length - 1 - q]) q++
        val x = a2.substring(p, a2.length - q)
        val y = b2.substring(p, b2.length - q)
        if (hira(x) == hira(y)) return true
        if (y in VARIANT_KANA[x].orEmpty() || x in VARIANT_KANA[y].orEmpty()) return true
        return VARIANT_KANJI.any { x in it && y in it }
    }
}
