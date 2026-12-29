package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearningFragment

/*
 * 文節チップ候補欄の「状態 → 表示データ」（View・IMEService なしの純粋関数）。docs/CHIP_BAR.md の「組み込み」参照。
 *
 * 上段 = [ChipStripData]（チップの表記・選択・展開中ならかな 1 文字ずつ）。
 * 下段 = 予測（IMEService が作った [Candidate]）か、選択チップの候補（漢字 → かな）。チップの候補と読み全体の別候補は
 * 専用の type を付けた [Candidate] にして既存の候補アダプタにそのまま載せ、タップで区別する。
 */

/** 下段のチップ候補（タップ = 選択チップの表記を差し替える。確定はしない）。 */
const val CANDIDATE_TYPE_CHIP_CANDIDATE: Byte = 60

/** 下段の読み全体の別候補（タップ = その経路の文節チップに置き換える。確定はしない）。 */
const val CANDIDATE_TYPE_CHIP_FULL_ALTERNATIVE: Byte = 61

/**
 * 下段の全文チェック提示（Hark案D、既定オフ）。タップ = 確定済みの該当区間を
 * 提示表記に置換する。表示文字列そのものは確定しない（commitText も使わない）。
 */
const val CANDIDATE_TYPE_FULL_TEXT_CHECK: Byte = 62

/** 下段の「戻す」（直前の区切りの変更を取り消す）。 */
const val CANDIDATE_TYPE_CHIP_UNDO: Byte = 66

/** 下段の先頭の「＋辞書に登録」（タップ = 選択チップの読みでユーザー辞書に語を足すポップアップ）。 */
const val CANDIDATE_TYPE_CHIP_ADD_WORD: Byte = 67

/**
 * 上段の 1 チップの表示。[reading] = チップの読み（区切り編集モードで読み全体をかな 1 文字ずつ並べる元。
 * 全チップの [reading] を繋げると読み全体、各チップの終わりが今の区切り）。
 * [letters] が空でなければ展開中（モデルの [ChipBarModel.longPress] / [ChipBarModel.expandForCut]。View からは使わなくなった）。
 */
data class ChipStripItem(
    val label: String,
    val selected: Boolean,
    val letters: List<String> = emptyList(),
    val reading: String = "",
    /** AI（S9）の印（小さな点）。タップで S9 の表記を受け入れる（[ChipBarModel.aiAccept]）。 */
    val marked: Boolean = false,
    /** S9 が直したチップ（[Chip.before] あり）。水色で塗る（2026-12-29）。 */
    val aiFixed: Boolean = false,
) {
    val expanded: Boolean get() = letters.isNotEmpty()
}

data class ChipStripData(val items: List<ChipStripItem>) {
    val expandedIndex: Int get() = items.indexOfFirst { it.expanded }
    val selectedIndex: Int get() = items.indexOfFirst { it.selected }

    companion object {
        val EMPTY = ChipStripData(emptyList())
    }
}

/**
 * 確定時に学習へ渡す 1 文節（チップ 1 つ）。[explicit] = 境界操作か候補選択で変えたチップ。
 * [learn] = 学習辞書に書く（どこかのチップを変えた文は、変えていないチップも書く。次に同じ読みを打ったとき文全体と
 * 各チップの区切りを再現するため。何も変えていなければ書かない）。
 */
data class ChipLearningFragment(
    val reading: String,
    val output: String,
    val explicit: Boolean,
    val learn: Boolean = explicit,
)

/** 読み全体の変換を既に持っているとき（候補欄の更新で取ったもの）、同じ読み・文脈なしはそれを返す。 */
class SeededChipConverter(private val seed: ChipConversion, private val base: ChipConverter) : ChipConverter {
    override fun convert(reading: String, context: ChipContext): ChipConversion =
        if (reading == seed.reading && context == ChipContext.EMPTY) seed else base.convert(reading, context)
}

object ChipBarPresenter {

    /** 予測行で読み全体の別候補を差し込む位置（予測の先頭 [slot] 個の後ろ）。 */
    const val FULL_ALTERNATIVE_SLOT = 3

    /** チップ候補で「戻す」・同じ範囲の表記を差し込む位置（今の表記と 1 番目の別候補の後ろ）。 */
    const val HEAD_SLOT = 2

    /** 「戻す」の表記。 */
    const val UNDO_LABEL = "戻す"

    /** 「辞書に登録」の表記（前に小さく「＋」）。 */
    const val ADD_WORD_LABEL = "辞書に登録"

    /** 「戻す」の表示の前に付ける小さな印。それ以外は null。アダプタが小さく薄く描く。 */
    fun markerAffixes(type: Byte): Pair<String, String>? = when (type) {
        CANDIDATE_TYPE_CHIP_UNDO -> "↶" to ""
        CANDIDATE_TYPE_CHIP_ADD_WORD -> "＋" to ""
        CANDIDATE_TYPE_FULL_TEXT_CHECK -> "？" to ""
        else -> null
    }

    fun strip(state: ChipBarState?): ChipStripData {
        if (state == null || state.chips.isEmpty()) return ChipStripData.EMPTY
        return ChipStripData(
            state.chips.mapIndexed { i, chip ->
                ChipStripItem(
                    label = chip.output,
                    selected = i == state.selected,
                    letters = if (i == state.expanded) letters(state.reading, chip) else emptyList(),
                    reading = state.reading.substring(chip.start, chip.end),
                    marked = AiMarks.chipSurface(state, chip) != null,
                    aiFixed = chip.before != null,
                )
            },
        )
    }

    /** チップの読みを 1 文字（コードポイント）ずつ。 */
    fun letters(reading: String, chip: Chip): List<String> {
        val out = ArrayList<String>()
        var p = chip.start
        while (p < chip.end) {
            val next = BunsetsuRangeEditor.nextCodePointBoundary(reading, p).coerceAtMost(chip.end)
            if (next <= p) break
            out += reading.substring(p, next)
            p = next
        }
        return out
    }

    /**
     * 展開中のチップで、文字 [gapIndex] と [gapIndex]+1 の間の読み全体のオフセット（[ChipBarModel.cutAt] に渡す）。
     * 範囲外・展開なしは null。
     */
    fun cutOffset(state: ChipBarState, gapIndex: Int): Int? {
        val chip = state.chips.getOrNull(state.expanded) ?: return null
        if (gapIndex < 0) return null
        var p = chip.start
        repeat(gapIndex + 1) { p = BunsetsuRangeEditor.nextCodePointBoundary(state.reading, p) }
        return p.takeIf { it > chip.start && it < chip.end }
    }

    /**
     * 下段に出す候補。予測のときは [predictions] の先頭 [FULL_ALTERNATIVE_SLOT] 個の後ろに読み全体の別候補
     * （予測に同じ表記が無いものだけ）を差し込む。チップ選択中はそのチップの候補（漢字 → かな）だけ。
     */
    fun lowerRow(
        state: ChipBarState,
        row: LowerRow,
        predictions: List<Candidate>,
        undo: Boolean = false,
        /** チップ選択中、先頭に「＋辞書に登録」を置く。 */
        addWord: Boolean = false,
    ): List<Candidate> = when (row) {
        is LowerRow.ChipCandidates -> {
            val chip = state.chips.getOrNull(row.chipIndex)
            if (chip == null) predictions else {
                val reading = state.reading.substring(chip.start, chip.end)
                fun plain(text: String) = Candidate(
                    string = text,
                    type = CANDIDATE_TYPE_CHIP_CANDIDATE,
                    length = reading.length.coerceAtMost(255).toUByte(),
                    score = 0,
                    yomi = reading,
                )
                // 今の表記・1 番目の別候補 → 戻す → 文全体の経路の同じ範囲の表記 → 残りの候補・かな
                val all = row.all.filter { it.isNotEmpty() }
                val head = all.take(HEAD_SLOT)
                val context = row.context.filter { it.isNotEmpty() && it !in head }
                val rest = all.drop(HEAD_SLOT).filter { it !in context }
                val undoItem = if (undo) {
                    listOf(Candidate(string = UNDO_LABEL, type = CANDIDATE_TYPE_CHIP_UNDO, length = 0u, score = 0))
                } else {
                    emptyList()
                }
                val addItem = if (addWord) {
                    listOf(
                        Candidate(
                            string = ADD_WORD_LABEL,
                            type = CANDIDATE_TYPE_CHIP_ADD_WORD,
                            length = 0u,
                            score = 0,
                            yomi = reading,
                        ),
                    )
                } else {
                    emptyList()
                }
                addItem + head.map(::plain) + undoItem + context.map(::plain) + rest.map(::plain)
            }
        }

        is LowerRow.Predictions -> {
            val shown = predictions.mapTo(HashSet()) { it.string }
            val alternatives = row.fullAlternatives.filter { it.isNotEmpty() && it !in shown }.map { text ->
                Candidate(
                    string = text,
                    type = CANDIDATE_TYPE_CHIP_FULL_ALTERNATIVE,
                    length = state.reading.length.coerceAtMost(255).toUByte(),
                    score = 0,
                    yomi = state.reading,
                )
            }
            predictions.take(FULL_ALTERNATIVE_SLOT) + alternatives + predictions.drop(FULL_ALTERNATIVE_SLOT)
        }
    }

    fun isChipCandidate(candidate: Candidate): Boolean =
        candidate.type.toInt() in CANDIDATE_TYPE_CHIP_CANDIDATE.toInt()..CANDIDATE_TYPE_CHIP_ADD_WORD.toInt()

    /** チップの表記を変えたか（境界操作・候補選択・全体候補の選択）。選択だけなら false。 */
    fun isEdited(state: ChipBarState): Boolean =
        state.chips.any { it.origin == Chip.Origin.PICKED || it.origin == Chip.Origin.RESIZED } ||
            state.whole.primary?.output?.let { it != state.text } == true

    /** ユーザーがチップに触ったか（選択・展開・編集）。触った後は入力欄をチップの表記で上書きし、ライブ変換で戻さない。 */
    fun isTouched(state: ChipBarState): Boolean = state.selected >= 0 || state.expanded >= 0 || isEdited(state)

    /**
     * 確定時の文節ごとの学習（チップ = 文節）。境界操作・候補選択で変えたチップと、読み全体の別候補から来て
     * 1 位経路の同じ範囲の表記と違うチップを明示選択にする。
     */
    fun learningFragments(state: ChipBarState): List<ChipLearningFragment> {
        val edited = isEdited(state)
        return state.chips.map { chip ->
            val explicit = chip.origin == Chip.Origin.PICKED || chip.origin == Chip.Origin.RESIZED ||
                primaryOutput(state, chip.start, chip.end) != chip.output
            ChipLearningFragment(
                reading = state.reading.substring(chip.start, chip.end),
                output = chip.output,
                explicit = explicit,
                learn = explicit || edited,
            )
        }
    }

    /** 確定時に学習セッションへ渡す文節（IMEService と再現テストが同じものを使う）。 */
    fun learningSessionFragments(state: ChipBarState, candidateScore: Int): List<LearningFragment> =
        learningFragments(state).map { fragment ->
            LearningFragment(
                reading = fragment.reading,
                output = fragment.output,
                candidateScore = candidateScore,
                candidateIndex = if (fragment.learn) 1 else 0,
                explicitlySelected = fragment.explicit,
            )
        }

    /** 1 位経路で読みの範囲 [start, end) を覆う語の表記（語の境界と合わなければ null）。 */
    private fun primaryOutput(state: ChipBarState, start: Int, end: Int): String? {
        val words = state.whole.primary?.words ?: return null
        val inside = words.filter { it.start >= start && it.end <= end }
        if (inside.isEmpty() || inside.first().start != start || inside.last().end != end) return null
        if (inside.zipWithNext().any { (a, b) -> a.end != b.start }) return null
        return inside.joinToString("") { it.output }
    }

    /**
     * 候補欄の更新で取った変換から読み全体の [ChipConversion] を作る。[primary] = 上段に出す 1 位（学習・リランカーで
     * 差し替わったものを含む）。その文節区切りはエンジンの split pattern、無ければ語分割の自立語の頭で決める。
     */
    fun wholeConversion(
        reading: String,
        primary: Candidate?,
        conversion: List<Candidate>,
        segmentsByString: Map<String, List<CandidateConversionSegment>>,
        splitPatternByCandidateString: Map<String, List<Int>>,
        /** 選び分けで替える前の 1 位（[TwoRowCandidateBar.fallback]）。 */
        fallback: Candidate? = null,
    ): ChipConversion {
        val ordered = listOfNotNull(primary?.takeIf { it.length.toInt() == reading.length }) + conversion
        val head = ordered.firstOrNull { it.length.toInt() == reading.length && it.string.isNotEmpty() }
        val primarySplits = head?.let { c ->
            splitPatternByCandidateString[c.string] ?: contentSplits(
                c.conversionSegments.ifEmpty { segmentsByString[c.string].orEmpty() },
            )
        }.orEmpty()
        val conv = ChipConversion.fromEngine(
            reading = reading,
            candidates = ordered,
            segmentsByString = segmentsByString,
            splitPatternByCandidateString = splitPatternByCandidateString,
            primarySplits = primarySplits,
        )
        val classical = fallback?.takeIf { it.length.toInt() == reading.length && it.string.isNotEmpty() }
            ?.let { classicalPath(reading, it, segmentsByString) }
            ?.takeIf { it.output != conv.primary?.output }
        return if (classical == null) conv else conv.copy(classical = classical)
    }

    /** 替える前の 1 位の語分割（読み全体を隙間なく覆い、表記と合うときだけ。合わなければ null）。 */
    private fun classicalPath(
        reading: String,
        c: Candidate,
        segmentsByString: Map<String, List<CandidateConversionSegment>>,
    ): ChipPath? {
        val segs = c.conversionSegments.ifEmpty { segmentsByString[c.string].orEmpty() }
        val ok = segs.isNotEmpty() && segs.first().inputStart == 0 && segs.last().inputEnd == reading.length &&
            segs.zipWithNext().all { (a, b) -> a.inputEnd == b.inputStart && a.inputStart < a.inputEnd } &&
            segs.joinToString("") { it.output } == c.string
        if (!ok) return null
        return ChipPath(c.string, segs.map { ChipWord(it.inputStart, it.inputEnd, it.output) }, emptyList())
    }

    /** 語分割を自立語の頭でまとめたときの区切り（文節区切りの代わり）。 */
    fun contentSplits(segments: List<CandidateConversionSegment>): List<Int> {
        if (segments.isEmpty()) return emptyList()
        val words = segments.map { ChipWord(it.inputStart, it.inputEnd, it.output) }
        return ChipBarModel.contentGroups(words).drop(1).map { it.first().start }
    }
}
