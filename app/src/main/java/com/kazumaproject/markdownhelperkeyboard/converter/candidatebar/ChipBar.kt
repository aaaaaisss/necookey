package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment

/*
 * 文節チップ UI の中身（View なしのモデル）。docs/CHIP_BAR.md 参照。
 *
 * 上段 = 文節チップ列、下段 = 普段は予測、チップをタップしたときだけそのチップの候補（漢字候補・かな）。
 * 境界操作: 長押しでチップをかな 1 文字ずつに展開 → 文字の間をタップで切る / 隣り合うチップの間をタップ
 * （またはチップからチップへスワイプ）でくっつける / チップの左右フリックで境界を 1 字ずらす。
 * 変わった範囲だけ左文脈付きで再変換する。エンジンは [ChipConverter] で注入する（テストでは表、評価ハーネスでは実エンジン）。
 */

/** 1 語（ラティスのノード）。オフセットは変換した読みの UTF-16 位置。 */
data class ChipWord(
    val start: Int,
    val end: Int,
    val output: String,
    /** 品詞ID（左文脈ID）。分かる場合だけ。長い文節を割るときの自立語判定に使う。 */
    val leftId: Int? = null,
)

/** 読み全体を覆う 1 本の経路。[bunsetsuSplits] は文節の内部区切り（Sumire の split pattern）。 */
data class ChipPath(
    val output: String,
    val words: List<ChipWord>,
    val bunsetsuSplits: List<Int>,
)

/**
 * ある読みの変換結果。[paths] はエンジン順（[0] が 1 位）。[partials] は読みの先頭だけを覆う候補
 * （Sumire の type 5。現行 UI の「最初の文節の候補」用）。
 */
data class ChipConversion(
    val reading: String,
    val paths: List<ChipPath>,
    val partials: List<ChipWord> = emptyList(),
    /**
     * 画面文脈の同音の対の段で替える前の 1 位の経路（替えていなければ null）。替えた文節のチップでは、この経路の同じ範囲の
     * 表記を候補の 2 番目に必ず置く（古典の表記に 1 タップで戻せる。2026-12-08）。
     */
    val classical: ChipPath? = null,
) {
    val primary: ChipPath? get() = paths.firstOrNull()

    companion object {
        fun unconverted(reading: String) = ChipConversion(
            reading,
            listOf(ChipPath(reading, listOf(ChipWord(0, reading.length, reading)), emptyList())),
        )

        /**
         * エンジンの結果から作る。[candidates] は表示順（昇格後）。語分割が出力と合わない候補は 1 語扱い。
         */
        fun fromEngine(
            reading: String,
            candidates: List<Candidate>,
            segmentsByString: Map<String, List<CandidateConversionSegment>>,
            splitPatternByCandidateString: Map<String, List<Int>>,
            primarySplits: List<Int> = emptyList(),
            maxPaths: Int = 20,
        ): ChipConversion {
            val seen = HashSet<String>()
            val full = candidates.filter { it.length.toInt() == reading.length && it.string.isNotEmpty() && seen.add(it.string) }
                .take(maxPaths)
            val paths = full.mapIndexed { i, c ->
                val segs = segmentsByString[c.string].orEmpty().ifEmpty { c.conversionSegments }
                val ok = segs.isNotEmpty() && segs.first().inputStart == 0 && segs.last().inputEnd == reading.length &&
                    segs.zipWithNext().all { (a, b) -> a.inputEnd == b.inputStart && a.inputStart < a.inputEnd } &&
                    segs.joinToString("") { it.output } == c.string
                val words = if (ok) segs.map { ChipWord(it.inputStart, it.inputEnd, it.output, it.leftId) }
                else listOf(ChipWord(0, reading.length, c.string))
                val splits = (splitPatternByCandidateString[c.string] ?: if (i == 0) primarySplits else emptyList())
                    .filter { it in 1 until reading.length }.distinct().sorted()
                ChipPath(c.string, words, splits)
            }
            val partials = candidates.filter { it.length.toInt() in 1 until reading.length }
                .map { ChipWord(0, it.length.toInt(), it.string) }
                .distinct()
            return if (paths.isEmpty()) unconverted(reading) else ChipConversion(reading, paths, partials)
        }
    }
}

/** 再変換の左文脈（そのチップより左のチップの表記と読み）。 */
data class ChipContext(val leftText: String = "", val leftReading: String = "") {
    companion object {
        val EMPTY = ChipContext()
    }
}

fun interface ChipConverter {
    /** [context] = 左文脈。実機では左文脈付き変換（無視してもよい）。 */
    fun convert(reading: String, context: ChipContext): ChipConversion

    fun convert(reading: String): ChipConversion = convert(reading, ChipContext.EMPTY)
}

/** 同じ読み（と文脈）を何度も変換しないための薄いキャッシュ（評価・UI 共通）。 */
class MemoChipConverter(private val base: ChipConverter) : ChipConverter {
    private val cache = HashMap<Pair<String, ChipContext>, ChipConversion>()
    val calls: Int get() = cache.size
    override fun convert(reading: String, context: ChipContext): ChipConversion =
        cache.getOrPut(reading to context) {
            if (reading.isEmpty()) ChipConversion(reading, emptyList()) else base.convert(reading, context)
        }
}

/** 上段の 1 チップ。オフセットは入力全体の読みの位置。 */
data class Chip(
    val start: Int,
    val end: Int,
    val output: String,
    val origin: Origin = Origin.BUNSETSU,
    /** AI の印を受け入れたチップの、受け入れる前の表記（候補の 2 番目に置く。1 タップで戻せる）。 */
    val before: String? = null,
) {
    /** BUNSETSU = 1 位経路の文節、WORD_SPLIT = 長い文節を割った片、RESIZED = 境界操作（切る・くっつける・ずらす）で再変換、PICKED = 候補を選んだ。 */
    enum class Origin { BUNSETSU, WORD_SPLIT, RESIZED, PICKED }

    val length: Int get() = end - start
}

sealed interface LowerRow {
    /** 普段の下段（予測）。モデルは予測を持たず、読み全体の別候補だけ渡す（UI が予測と並べる）。 */
    data class Predictions(val fullAlternatives: List<String>) : LowerRow

    /**
     * [context] = 文全体の経路で選択チップと同じ範囲になった表記（例: 「ないか」。前の方に寄せる普通の候補）。
     */
    data class ChipCandidates(
        val chipIndex: Int,
        val candidates: List<String>,
        val kana: List<String>,
        val context: List<String> = emptyList(),
        /**
         * 読みがチップの読みとちょうど同じ辞書の語で、[candidates]・[kana] に無いもの（単語コスト順）。N-best・候補プールの上限や
         * 経路コストで落ちた語（燗酒・掬う など）を、今の候補の並びを変えずに一番後ろへ足す（2026-12-14）。
         */
        val dictionary: List<String> = emptyList(),
    ) : LowerRow {
        val all: List<String> get() = (candidates + kana + dictionary).distinct()
    }
}

data class ChipBarConfig(
    /** これより長い（読みの UTF-16 長）チップは 1 位経路の自立語の頭で割る。 */
    val maxChipReading: Int = 6,
    val maxCandidates: Int = 16,
    val maxFullAlternatives: Int = 8,
    /**
     * 文全体の経路から取った同じ範囲の表記（[LowerRow.ChipCandidates.context]）の最大数。
     * 下段では今の表記・1番目の別候補・戻すの次に来るため、4件までなら1画面前後で
     * 届く。辞書同読み語（後ろに300件）より文全体経路の表記の方が当たりやすい。
     */
    val maxContextSurfaces: Int = 8,
    /** 候補を選んだら次のチップへ選択を進める（既定は仕様どおり、選んだチップのまま）。 */
    val advanceAfterPick: Boolean = false,
) {
    companion object {
        val DEFAULT = ChipBarConfig()
    }
}

data class ChipBarState(
    val reading: String,
    val chips: List<Chip>,
    /** 選択中のチップ。-1 = なし（下段は予測）。 */
    val selected: Int,
    /** 入力全体の変換（予測行の別候補の元）。 */
    val whole: ChipConversion,
    /** 境界操作で消えたチップ（範囲 → チップ）。同じ範囲に戻ったら再変換せず元の表記に戻す。 */
    val remembered: Map<Pair<Int, Int>, Chip> = emptyMap(),
    /** 長押しでかな 1 文字ずつに展開しているチップ。-1 = なし。 */
    val expanded: Int = -1,
    /** AI（S9）の印（[AiMarks]）。打つ手が止まったときに裏で付く。表記・確定は変えない。 */
    val aiMarks: List<AiMark> = emptyList(),
    /**
     * 印ゲート未満でも判別器が推す S9 の食い違い（[AiMarks.suggestionsFrom] で選別済み）。
     * 点もタップ受け入れも無く、[ChipBarModel.lowerRow] が今の表記の次に置くだけ。
     */
    val aiSuggestions: List<AiMark> = emptyList(),
) {
    val text: String get() = chips.joinToString("") { it.output }
    val boundaries: List<Int> get() = listOf(0) + chips.map { it.end }
}

/** 入力欄の composing 表示。[selectedStart]..[selectedEnd] は選択チップの範囲（UTF-16、色付け span 用。無ければ -1）。 */
data class ComposingView(val text: String, val selectedStart: Int = -1, val selectedEnd: Int = -1) {
    val hasSelection: Boolean get() = selectedStart in 0..selectedEnd
}

class ChipBarModel(
    private val converter: ChipConverter,
    private val config: ChipBarConfig = ChipBarConfig.DEFAULT,
    /**
     * チップの読み → 読みがちょうど同じ辞書の語の表記（単語コスト順）。[lowerRow] がチップ選択時に呼ぶ（実機では裏のスレッド・
     * キャッシュ付き）。null なら足さない。
     */
    private val exactWords: ((String) -> List<String>)? = null,
) {

    fun initial(reading: String): ChipBarState {
        val whole = converter.convert(reading)
        return ChipBarState(reading, chipsOf(whole, whole.primary), -1, whole)
    }

    /** 読み全体の経路を文節チップにする（読みが [ChipBarConfig.maxChipReading] より長い文節は自立語の頭で割る）。 */
    internal fun chipsOf(whole: ChipConversion, path: ChipPath?): List<Chip> {
        val reading = whole.reading
        if (path == null || reading.isEmpty()) return listOf(Chip(0, reading.length, reading))
        val wordStarts = path.words.mapTo(HashSet()) { it.start }
        // 句読点・記号だけの語は独立したチップにする（学習・予測の単位から外す）。
        val punctCuts = path.words
            .filter { w -> w.output.isNotEmpty() && w.output.all { it in "、。！？・…「」『』（）" } }
            .flatMap { listOf(it.start, it.end) }
        val cuts = (path.bunsetsuSplits + punctCuts)
            .filter { it in 1 until reading.length && it in wordStarts }
            .distinct().sorted()
        val bounds = listOf(0) + cuts + reading.length
        val out = ArrayList<Chip>()
        for ((s, e) in bounds.zipWithNext()) {
            val words = path.words.filter { it.start >= s && it.end <= e }
            if (e - s > config.maxChipReading) {
                val groups = contentGroups(words)
                if (groups.size > 1) {
                    groups.forEach { g -> out += Chip(g.first().start, g.last().end, g.joinToString("") { it.output }, Chip.Origin.WORD_SPLIT) }
                    continue
                }
            }
            out += Chip(s, e, words.joinToString("") { it.output })
        }
        return out
    }

    fun lowerRow(state: ChipBarState): LowerRow {
        val i = state.selected
        if (i !in state.chips.indices) {
            // 全文の別候補は出さない（一部分しか違わないのに長すぎる）。
            // 全文で出すのはかな・カナ・半角カナだけ、常に出す。
            return LowerRow.Predictions(
                listOf(
                    state.reading,
                    toKatakana(state.reading),
                    toHalfwidthKatakana(state.reading),
                ).distinct().filter { it != state.text },
            )
        }
        val chip = state.chips[i]
        val chipReading = state.reading.substring(chip.start, chip.end)
        val conv = converter.convert(chipReading, leftContext(state.reading, state.chips, i))
        val classical = classicalSurface(state, chip)
        // AI の印のチップ: S9 の表記を 1 番目に（今の表記は 2 番目）。受け入れた後は受け入れる前の表記を 2 番目に。
        val ai = AiMarks.chipSurface(state, chip)
        // 印が無くても判別器が推す S9 の表記は今の表記の次へ（辞書の同読み語の後ろや候補の
        // 下位に埋もれさせない。1 位・今の表記の位置は変えない）。印のあるチップでは出さない
        // （印の表記が先頭で、別の食い違いを混ぜた表記を 3 番目に作らない）。
        // before は受け入れ後のチップ（origin = PICKED）で suggestion が null になるため競合しない。
        // classical（替える前の表記）は suggestion の次に残る（戻せることは維持。suggestion が
        // classical と同じ表記なら重複除去で 2 番目がそのまま戻し先になる）。
        val suggestion = if (ai == null) AiMarks.suggestionSurface(state, chip) else null
        // suggestion を足しても今まで出ていた候補を落とさないよう、その分だけ上限を広げる。
        val cap = config.maxCandidates + 1 + if (suggestion != null) 1 else 0
        val candidates = (listOfNotNull(ai) + chip.output + listOfNotNull(suggestion, chip.before, classical) + conv.paths.map { it.output })
            .distinct().take(cap)
        // かな・カナ・半角カナは常に出す（逃げ道の保証。半角カナは学習しない）。
        val kana = listOf(chipReading, toKatakana(chipReading), toHalfwidthKatakana(chipReading))
            .distinct().filter { it !in candidates }
        // 文全体の N-best 経路で、このチップと同じ範囲になった表記（区切りは変えない）
        val context = ArrayList<String>()
        for (path in state.whole.paths) addContext(context, chip, contextSurface(path, 0, chip))
        val dictionary = appendOnly(candidates + kana + context, exactWords?.invoke(chipReading).orEmpty())
        return LowerRow.ChipCandidates(i, candidates, kana, context, dictionary)
    }

    /**
     * 選び分けが替えた文節のチップ（今の表記 = 1 位経路の同じ範囲の表記で、替える前の経路の同じ範囲の表記と違う）なら、
     * 替える前の表記。それ以外（替えていない・利用者が選んだ・区切りが合わない）は null。
     */
    internal fun classicalSurface(state: ChipBarState, chip: Chip): String? {
        val classical = state.whole.classical ?: return null
        val primary = state.whole.primary ?: return null
        val before = contextSurface(classical, 0, chip) ?: return null
        if (before.isEmpty() || before == chip.output) return null
        if (contextSurface(primary, 0, chip) != chip.output) return null
        return before
    }

    private fun addContext(out: MutableList<String>, chip: Chip, surface: String?) {
        if (surface == null || surface.isEmpty() || surface == chip.output || surface in out) return
        if (out.size < config.maxContextSurfaces) out += surface
    }

    /** 経路 [path]（読みの [offset] から）の語の境目がチップ [chip] の両端にそろえば、その範囲の表記。 */
    internal fun contextSurface(path: ChipPath, offset: Int, chip: Chip): String? {
        val inside = path.words.filter { it.start + offset >= chip.start && it.end + offset <= chip.end }
        if (inside.isEmpty() || inside.first().start + offset != chip.start || inside.last().end + offset != chip.end) return null
        if (inside.zipWithNext().any { (a, b) -> a.end != b.start }) return null
        return inside.joinToString("") { it.output }
    }

    /** チップ [index] に AI の印があるか（[aiAccept] でき、表示に印を付ける）。 */
    fun hasAiMark(state: ChipBarState, index: Int): Boolean =
        state.chips.getOrNull(index)?.let { AiMarks.chipSurface(state, it) } != null

    /**
     * 印のチップのタップ: S9 の表記を受け入れてそのチップを選ぶ（候補の 2 番目に受け入れる前の表記）。印が無ければ null。
     */
    fun aiAccept(state: ChipBarState, index: Int): ChipBarState? {
        val chip = state.chips.getOrNull(index) ?: return null
        val ai = AiMarks.chipSurface(state, chip) ?: return null
        // 印の表記が今の表記と同じなら受け入れても何も変わらない（実機報告）。
        if (ai == chip.output) return null
        val chips = state.chips.toMutableList()
        chips[index] = chip.copy(output = ai, origin = Chip.Origin.PICKED, before = chip.output)
        return state.copy(chips = chips, selected = index, expanded = -1)
    }

    /**
     * S9 の判定による自動の置き換え（2026-12-29）: 読みの範囲 [mark] を S9 の表記に替える。範囲が文節（チップ）を
     * またいでもよい: 重なるチップをつないで 1 つにし、範囲の外の部分は 1 位経路の表記のまま残す。重なるチップを
     * 利用者が変えていた（選んだ・区切りを変えた）・チップの表記が 1 位経路と合わない、なら null。
     */
    fun aiReplaceSpan(state: ChipBarState, mark: AiMark): ChipBarState? {
        val primary = state.whole.primary ?: return null
        val idx = state.chips.indices.filter { state.chips[it].end > mark.start && state.chips[it].start < mark.end }
        if (idx.isEmpty() || idx.zipWithNext().any { (a, b) -> b != a + 1 }) return null
        val hit = idx.map { state.chips[it] }
        if (hit.any { it.origin == Chip.Origin.PICKED || it.origin == Chip.Origin.RESIZED }) return null
        val l = hit.first().start
        val r = hit.last().end
        val words = primary.words.filter { it.start >= l && it.end <= r }
        if (words.isEmpty() || words.first().start != l || words.last().end != r) return null
        val old = hit.joinToString("") { it.output }
        if (words.joinToString("") { it.output } != old) return null
        // 範囲の端が 1 位経路の語の切れ目に乗っていること
        if (words.none { it.start == mark.start } || words.none { it.end == mark.end }) return null
        val out = buildString {
            for (w in words) if (w.end <= mark.start) append(w.output)
            append(mark.surface)
            for (w in words) if (w.start >= mark.end) append(w.output)
        }
        if (out == old) return null
        val merged = Chip(l, r, out, origin = Chip.Origin.BUNSETSU, before = old)
        val chips = state.chips.toMutableList()
        for (i in idx.reversed()) chips.removeAt(i)
        chips.add(idx.first(), merged)
        val sel = when {
            state.selected < 0 -> -1
            state.selected < idx.first() -> state.selected
            state.selected > idx.last() -> state.selected - (idx.size - 1)
            else -> idx.first()
        }
        return state.copy(chips = chips, selected = sel, expanded = -1)
    }

    /** チップのタップ = 選択 / 選択解除（展開は閉じる）。 */
    fun tap(state: ChipBarState, index: Int): ChipBarState {
        if (index !in state.chips.indices) return state
        return state.copy(selected = if (state.selected == index && state.expanded < 0) -1 else index, expanded = -1)
    }

    /**
     * スペースキー: 選択なし → 先頭のチップを選ぶ、選択中 → 次のチップへ（末尾の次は先頭に戻る）。展開は閉じる。
     * 旧文節変換には入らない（チップ方式の間、スペースはチップの選択を進めるだけ）。チップが無ければ null。
     */
    fun spaceNext(state: ChipBarState): ChipBarState? {
        if (state.chips.isEmpty()) return null
        val next = if (state.selected in state.chips.indices) (state.selected + 1) % state.chips.size else 0
        return state.copy(selected = next, expanded = -1)
    }

    // ---- 打ち足し・後退でチップの編集を引き継ぐ ----

    /**
     * 読みが [old] から [fresh]（新しい読みの [initial]）に変わったとき、[old] で変えたチップ（境界操作・候補選択・
     * 全体候補で 1 位と違う表記）のうち、変わらなかった読みの先頭部分に収まる一番右のものまでを、その左のチップごと残す。
     * 残りは [fresh] のチップ（境界が合わなければ 1 位経路の語の境界で割る）、それも合わなければ [reconvert] のときだけ
     * 左文脈付きで再変換する。引き継ぐ編集が無い・[reconvert] = false で作れないときは null。
     */
    fun carryOver(old: ChipBarState, fresh: ChipBarState, reconvert: Boolean = true): ChipBarState? {
        val reading = fresh.reading
        if (old.reading == reading) return null
        val prefix = old.reading.commonPrefixWith(reading).length
        val last = old.chips.indexOfLast { it.end <= prefix && isChanged(old, it) }
        if (last < 0) return null
        val kept = old.chips.take(last + 1)
        val k = kept.last().end
        val tail: List<Chip> = when {
            k >= reading.length -> emptyList()
            fresh.chips.any { it.start == k } -> fresh.chips.filter { it.start >= k }
            else -> splitFreshAt(fresh, k) ?: if (reconvert) convertTail(reading, kept, k) else return null
        }
        return fresh.copy(
            chips = kept + tail,
            selected = -1,
            expanded = -1,
            remembered = old.remembered.filterKeys { (_, end) -> end <= k },
        )
    }

    /** [fresh] のチップ列を読みの位置 [k] から後ろだけにする（[k] が 1 位経路の語の頭でなければ null）。 */
    private fun splitFreshAt(fresh: ChipBarState, k: Int): List<Chip>? {
        val words = fresh.whole.primary?.words ?: return null
        if (words.none { it.start == k }) return null
        val i = fresh.chips.indexOfFirst { it.start < k && k < it.end }
        if (i < 0) return null
        val chip = fresh.chips[i]
        val inside = words.filter { it.start >= k && it.end <= chip.end }
        if (inside.isEmpty() || inside.last().end != chip.end) return null
        return listOf(Chip(k, chip.end, inside.joinToString("") { it.output }, chip.origin)) + fresh.chips.drop(i + 1)
    }

    /** 読みの [k] から後ろを [kept] を左文脈にして変換し、文節チップにする。 */
    private fun convertTail(reading: String, kept: List<Chip>, k: Int): List<Chip> {
        val rest = reading.substring(k)
        val conv = converter.convert(rest, leftContext(reading, kept, kept.size))
        return chipsOf(conv, conv.primary).map { it.copy(start = it.start + k, end = it.end + k) }
    }

    /** チップを変えたか（境界操作・候補選択、または 1 位経路の同じ範囲の表記と違う）。 */
    // 2026-12-29 実機: 引き継いだ（前の読みで作った）チップは今の 1 位経路と境界が合わないので
    // 「変えた」扱いになり、打つたびに前の読みの細切れ（書い|け|つ）が残り続けた。
    // ユーザーが自分で変えたチップ（境界操作・候補選択・全体候補の選択）だけを引き継ぐ。
    private fun isChanged(state: ChipBarState, chip: Chip): Boolean =
        chip.origin == Chip.Origin.PICKED || chip.origin == Chip.Origin.RESIZED

    // ---- 切る（長押しで展開 → 文字の間をタップ） ----

    /** 長押し = そのチップをかな 1 文字ずつに展開（選択も兼ねる）。1 字のチップは切れないので null。 */
    fun longPress(state: ChipBarState, index: Int): ChipBarState? {
        val chip = state.chips.getOrNull(index) ?: return null
        if (BunsetsuRangeEditor.nextCodePointBoundary(state.reading, chip.start) >= chip.end) return null
        return state.copy(selected = index, expanded = index)
    }

    /** 展開中のチップで切れる位置（読み全体のオフセット、文字の間）。展開していなければ空。 */
    fun cutPositions(state: ChipBarState): List<Int> {
        val chip = state.chips.getOrNull(state.expanded) ?: return emptyList()
        val out = ArrayList<Int>()
        var p = BunsetsuRangeEditor.nextCodePointBoundary(state.reading, chip.start)
        while (p < chip.end) {
            out += p
            p = BunsetsuRangeEditor.nextCodePointBoundary(state.reading, p)
        }
        return out
    }

    /** 展開中のチップを読みの位置 [at] で 2 つに切る。両方を左文脈付きで再変換し、左の片を選択する。展開は閉じる。 */
    fun cutAt(state: ChipBarState, at: Int): ChipBarState? {
        val i = state.expanded
        if (at !in cutPositions(state)) return null
        val chip = state.chips[i]
        val memo = state.remembered + ((chip.start to chip.end) to chip)
        val chips = state.chips.toMutableList()
        chips[i] = reconverted(state.reading, memo, chips, i, chip.start, at)
        chips.add(i + 1, reconverted(state.reading, memo, chips, i + 1, at, chip.end))
        return state.copy(chips = chips, selected = i, expanded = -1, remembered = memo)
    }

    /**
     * 長押しで切る（View の切るカーソル）の始まり: チップ [index] をかな 1 文字ずつに展開する。選択は変えない
     * （取り消したとき元に戻るように）。1 字のチップは null。
     */
    fun expandForCut(state: ChipBarState, index: Int): ChipBarState? {
        val chip = state.chips.getOrNull(index) ?: return null
        if (BunsetsuRangeEditor.nextCodePointBoundary(state.reading, chip.start) >= chip.end) return null
        if (state.expanded == index) return null
        return state.copy(expanded = index)
    }

    /** 展開を閉じる（切るカーソルの取り消し）。展開していなければ null。 */
    fun collapse(state: ChipBarState): ChipBarState? =
        if (state.expanded < 0) null else state.copy(expanded = -1)

    /**
     * 長押しで即座に切る: チップ [index] を読みの位置 [at]（読み全体のオフセット、チップの中）で 2 つに切る
     * （展開を経ない 1 手。結果は [cutAt] と同じ）。
     */
    fun cutChip(state: ChipBarState, index: Int, at: Int): ChipBarState? {
        if (index !in state.chips.indices) return null
        return cutAt(state.copy(expanded = index), at)
    }

    // ---- 区切り編集（長押しで入る区切り編集モード。docs/CHIP_BAR.md「2026-11-02 区切り編集モード」） ----

    /**
     * 区切りをまとめて [boundaries]（読みの UTF-16 位置。0 と読みの長さ・範囲外・サロゲートペアの途中は無視）にする。
     * 前と同じ範囲のチップはそのまま残し、新しい範囲は前に同じ範囲のチップがあればその表記に戻し（remembered）、
     * 無ければ左文脈（左側のチップ。左から順に作るので、作ったばかりの片も含む）付きで 1 チップとして再変換する
     * （ユーザーが作った区切りなので自動では割らない）。消えたチップは remembered に残す。
     * 選択は [select]（null なら変わった一番左のチップ）。展開は閉じる。区切りが今と同じなら null。
     */
    fun applySegmentation(
        state: ChipBarState,
        boundaries: Set<Int>,
        select: Int? = null,
    ): ChipBarState? {
        val reading = state.reading
        if (reading.isEmpty()) return null
        val cuts = boundaries.filter { it in 1 until reading.length && isCodePointBoundary(reading, it) }.sorted()
        val bounds = listOf(0) + cuts + reading.length
        if (bounds == state.boundaries) return null
        val memo = state.remembered + state.chips.map { (it.start to it.end) to it }
        val existing = state.chips.associateBy { it.start to it.end }
        val chips = ArrayList<Chip>(bounds.size - 1)
        var firstChanged = -1
        for ((s, e) in bounds.zipWithNext()) {
            val keep = existing[s to e]
            if (keep != null) {
                chips += keep
            } else {
                if (firstChanged < 0) firstChanged = chips.size
                chips += reconverted(reading, memo, chips, chips.size, s, e)
            }
        }
        val selected = (select ?: firstChanged).takeIf { it in chips.indices } ?: -1
        return state.copy(chips = chips, selected = selected, expanded = -1, remembered = memo)
    }

    // ---- くっつける（チップ間タップ / スワイプ） ----

    /** チップ [index] と右隣をくっつけて 1 チップにし、左文脈付きで再変換して選択する。末尾チップは null。 */
    fun join(state: ChipBarState, index: Int): ChipBarState? {
        val a = state.chips.getOrNull(index) ?: return null
        val b = state.chips.getOrNull(index + 1) ?: return null
        val memo = state.remembered + listOf(a, b).map { (it.start to it.end) to it }
        val chips = state.chips.toMutableList()
        chips.removeAt(index + 1)
        chips[index] = reconverted(state.reading, memo, chips, index, a.start, b.end)
        return state.copy(chips = chips, selected = index, expanded = -1, remembered = memo)
    }

    // ---- ずらす（チップ端の左右フリック） ----

    /** 右フリック = チップを 1 字伸ばす（右隣が 1 字縮む。空になれば消える）。末尾チップは何もしない。 */
    fun flickRight(state: ChipBarState, index: Int): ChipBarState? {
        val chips = state.chips
        if (index !in chips.indices || index == chips.lastIndex) return null
        val newEnd = BunsetsuRangeEditor.nextCodePointBoundary(state.reading, chips[index].end)
        return moveBoundary(state, index, newEnd)
    }

    /** 左フリック = チップを 1 字縮める（右隣が 1 字伸びる。末尾チップなら新しいチップができる）。 */
    fun flickLeft(state: ChipBarState, index: Int): ChipBarState? {
        val chips = state.chips
        if (index !in chips.indices) return null
        val chip = chips[index]
        val newEnd = BunsetsuRangeEditor.previousCodePointBoundary(state.reading, chip.end)
        if (newEnd <= chip.start) return null
        return moveBoundary(state, index, newEnd)
    }

    /**
     * 区切りドラッグ: チップ [index] と右隣の境界を [delta] 字（コードポイント）動かす（正 = 右へ）。
     * 両側に 1 字以上残らない・動かない・末尾チップは null。
     */
    fun shiftBoundary(state: ChipBarState, index: Int, delta: Int): ChipBarState? {
        val chips = state.chips
        if (index !in chips.indices || index == chips.lastIndex || delta == 0) return null
        val chip = chips[index]
        val next = chips[index + 1]
        var end = chip.end
        repeat(kotlin.math.abs(delta)) {
            end = if (delta > 0) BunsetsuRangeEditor.nextCodePointBoundary(state.reading, end)
            else BunsetsuRangeEditor.previousCodePointBoundary(state.reading, end)
        }
        if (end <= chip.start || end >= next.end || end == chip.end) return null
        return moveBoundary(state, index, end)
    }

    private fun moveBoundary(state: ChipBarState, index: Int, newEnd: Int): ChipBarState {
        val chips = state.chips.toMutableList()
        val chip = chips[index]
        val next = chips.getOrNull(index + 1)
        val nextEnd = next?.end ?: state.reading.length
        val memo = state.remembered + listOfNotNull(chip, next).map { (it.start to it.end) to it }
        chips[index] = reconverted(state.reading, memo, chips, index, chip.start, newEnd)
        when {
            next == null -> chips += reconverted(state.reading, memo, chips, index + 1, newEnd, nextEnd)
            newEnd >= nextEnd -> chips.removeAt(index + 1)
            else -> chips[index + 1] = reconverted(state.reading, memo, chips, index + 1, newEnd, nextEnd)
        }
        return state.copy(chips = chips, selected = index, expanded = -1, remembered = memo)
    }

    /**
     * 範囲 [start, end) のチップ（[index] 番目に置く）。前に同じ範囲のチップがあればその表記に戻し、
     * 無ければ左文脈（[chips] の [index] より左）付きで再変換。
     */
    private fun reconverted(
        reading: String,
        memo: Map<Pair<Int, Int>, Chip>,
        chips: List<Chip>,
        index: Int,
        start: Int,
        end: Int,
    ): Chip {
        memo[start to end]?.let { return it }
        val r = reading.substring(start, end)
        val ctx = leftContext(reading, chips, index)
        return Chip(start, end, converter.convert(r, ctx).primary?.output ?: r, Chip.Origin.RESIZED)
    }

    /** チップ [index] より左のチップの表記と読み。 */
    private fun leftContext(reading: String, chips: List<Chip>, index: Int): ChipContext {
        val left = chips.take(index.coerceIn(0, chips.size))
        if (left.isEmpty()) return ChipContext.EMPTY
        return ChipContext(left.joinToString("") { it.output }, reading.substring(0, left.last().end))
    }

    // ---- 候補 ----

    /** 選択チップの表記を [text]（漢字候補・かな）にする。 */
    fun pickCandidate(state: ChipBarState, text: String): ChipBarState? {
        val i = state.selected
        if (i !in state.chips.indices || text.isEmpty()) return null
        val chips = state.chips.toMutableList()
        chips[i] = chips[i].copy(output = text, origin = Chip.Origin.PICKED)
        return state.copy(chips = chips, selected = afterPick(i, chips.size), expanded = -1)
    }

    /** 予測行の読み全体の別候補を選ぶ（その経路の文節チップに置き換える）。 */
    fun pickFullAlternative(state: ChipBarState, text: String): ChipBarState? {
        val path = state.whole.paths.firstOrNull { it.output == text } ?: return null
        val chips = chipsOf(state.whole, path).let { picked ->
            if (path === state.whole.primary) picked else picked.map { it.copy(origin = Chip.Origin.PICKED) }
        }
        return state.copy(chips = chips, selected = -1, expanded = -1, remembered = emptyMap())
    }

    // ---- 入力欄への反映（純粋関数） ----

    /** 入力欄の composing 文字列（チップ表記の連結）と選択チップの span。 */
    fun composing(state: ChipBarState): ComposingView {
        val text = state.text
        val i = state.selected
        if (i !in state.chips.indices) return ComposingView(text)
        val start = state.chips.take(i).sumOf { it.output.length }
        return ComposingView(text, start, start + state.chips[i].output.length)
    }

    /** 確定時に入力欄へ commit する文字列。下段は予測に戻る（呼び出し側で状態を捨てる）。 */
    fun commit(state: ChipBarState): String = state.text

    private fun afterPick(index: Int, size: Int): Int =
        if (config.advanceAfterPick) (if (index + 1 < size) index + 1 else -1) else index

    companion object {
        /** [extra] のうち [shown] に無いものを順に（重複・空は除く）。今の候補の並びは変えずに後ろへ足す分。 */
        fun appendOnly(shown: List<String>, extra: List<String>): List<String> {
            val seen = HashSet(shown)
            return extra.filter { it.isNotEmpty() && seen.add(it) }
        }

        /** [at] が文字（コードポイント）の境目か（サロゲートペアの途中でない）。 */
        internal fun isCodePointBoundary(s: String, at: Int): Boolean =
            at <= 0 || at >= s.length || !(s[at - 1].isHighSurrogate() && s[at].isLowSurrogate())

        /**
         * 自立語の頭で区切ったグループ。付属語は前に付く。
         * 品詞IDが分かる語は品詞で判定する（ひらがなの自立語も割れる。2027-01-02）。
         * 分からない語は表記の見た目（漢字・カタカナ・英数で始まるか）で判定する。
         * 接頭詞の次の語は接頭詞と同じグループ（FindPath.isChipBoundary と同じ扱い）。
         */
        internal fun contentGroups(words: List<ChipWord>): List<List<ChipWord>> {
            val groups = ArrayList<MutableList<ChipWord>>()
            var prev: ChipWord? = null
            for (w in words) {
                val afterPrefix = prev?.leftId?.let { it in 2596..2642 } == true
                if (groups.isEmpty() || (!afterPrefix && isContentStart(w))) {
                    groups += mutableListOf(w)
                } else {
                    groups.last() += w
                }
                prev = w
            }
            return groups
        }

        /** 自立語の品詞IDか（FindPath.isIndependentWord と同じ範囲。サ変名詞 1841 も自立語）。 */
        internal fun isIndependentLeftId(id: Int): Boolean = when (id) {
            1841 -> true
            in 12..28, in 2590..2670 -> true
            in 577..856 -> true
            in 2390..2471 -> true
            in 1842..2195 -> id !in 1937..2040
            else -> false
        }

        private fun isContentStart(w: ChipWord): Boolean =
            w.leftId?.let { isIndependentLeftId(it) } ?: isContentStart(w.output)

        private fun isContentStart(s: String): Boolean {
            val c = s.firstOrNull() ?: return false
            return Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN || c in 'ァ'..'ヺ' ||
                c.isLetterOrDigit() && c.code < 0x3000 || c == '々'
        }

        fun toKatakana(s: String): String = buildString(s.length) {
            for (c in s) append(if (c in 'ぁ'..'ゖ') c + 0x60 else c)
        }

        private val halfwidthMap = mapOf(
            'ァ' to "ｧ", 'ィ' to "ｨ", 'ゥ' to "ｩ", 'ェ' to "ｪ", 'ォ' to "ｫ",
            'ャ' to "ｬ", 'ュ' to "ｭ", 'ョ' to "ｮ", 'ッ' to "ｯ", 'ー' to "ｰ",
            'ア' to "ｱ", 'イ' to "ｲ", 'ウ' to "ｳ", 'エ' to "ｴ", 'オ' to "ｵ",
            'カ' to "ｶ", 'キ' to "ｷ", 'ク' to "ｸ", 'ケ' to "ｹ", 'コ' to "ｺ",
            'サ' to "ｻ", 'シ' to "ｼ", 'ス' to "ｽ", 'セ' to "ｾ", 'ソ' to "ｿ",
            'タ' to "ﾀ", 'チ' to "ﾁ", 'ツ' to "ﾂ", 'テ' to "ﾃ", 'ト' to "ﾄ",
            'ナ' to "ﾅ", 'ニ' to "ﾆ", 'ヌ' to "ﾇ", 'ネ' to "ﾈ", 'ノ' to "ﾉ",
            'ハ' to "ﾊ", 'ヒ' to "ﾋ", 'フ' to "ﾌ", 'ヘ' to "ﾍ", 'ホ' to "ﾎ",
            'マ' to "ﾏ", 'ミ' to "ﾐ", 'ム' to "ﾑ", 'メ' to "ﾒ", 'モ' to "ﾓ",
            'ヤ' to "ﾔ", 'ユ' to "ﾕ", 'ヨ' to "ﾖ",
            'ラ' to "ﾗ", 'リ' to "ﾘ", 'ル' to "ﾙ", 'レ' to "ﾚ", 'ロ' to "ﾛ",
            'ワ' to "ﾜ", 'ヲ' to "ｦ", 'ン' to "ﾝ",
            'ガ' to "ｶﾞ", 'ギ' to "ｷﾞ", 'グ' to "ｸﾞ", 'ゲ' to "ｹﾞ", 'ゴ' to "ｺﾞ",
            'ザ' to "ｻﾞ", 'ジ' to "ｼﾞ", 'ズ' to "ｽﾞ", 'ゼ' to "ｾﾞ", 'ゾ' to "ｿﾞ",
            'ダ' to "ﾀﾞ", 'ヂ' to "ﾁﾞ", 'ヅ' to "ﾂﾞ", 'デ' to "ﾃﾞ", 'ド' to "ﾄﾞ",
            'バ' to "ﾊﾞ", 'ビ' to "ﾋﾞ", 'ブ' to "ﾌﾞ", 'ベ' to "ﾍﾞ", 'ボ' to "ﾎﾞ",
            'パ' to "ﾊﾟ", 'ピ' to "ﾋﾟ", 'プ' to "ﾌﾟ", 'ペ' to "ﾍﾟ", 'ポ' to "ﾎﾟ",
            'ヴ' to "ｳﾞ", 'ヰ' to "ｲ", 'ヱ' to "ｴ", 'ヮ' to "ﾜ",
        )

        fun toHalfwidthKatakana(s: String): String = buildString(s.length) {
            for (c in toKatakana(s)) append(halfwidthMap[c] ?: c.toString())
        }
    }
}
