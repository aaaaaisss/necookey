package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

/**
 * S9 の印・自動直しの判定部分（2026-12-30、IMEService.scheduleS9Marks から挙動を変えずに切り出し）。
 *
 * ここは純粋関数だけ: S9 の結果（[AiTop]・判定 margin）と古典の 1 位の語・保護区間・引き継ぎ中の直し（[Pin]）
 * から、印・自動直し・取り下げ・下段の繰り上げを決める。native 呼び出し・チップ状態・診断・設定の読み出しは
 * IMEService 側に残す。S9 のモデルを差し替えるときは、ここに渡す [AiTop]・判定結果の形を保てばよい。
 * 閾値は [AiMarks] の定数をそのまま使う（ここでは変えない）。
 */
object S9MarkController {

    /** 自動直しを打鍵の先へ引き継ぐ範囲（[prefix] = 直したときの読みの頭から範囲の終わりまで）。 */
    data class Pin(val start: Int, val end: Int, val prefix: String, val surface: String)

    /**
     * S9 の判定（語ごとの margin）を食い違い区間に当て、保護区間に掛かるもの・表記ゆれだけのものを除く。
     * [judged] が null（判定なし）なら空。
     */
    fun judgedSpans(
        differingSpans: List<AiMark>,
        judged: List<com.kazumaproject.markdownhelperkeyboard.s9.JudgeWord>?,
        words: List<ChipWord>,
        protectedSpans: Set<Pair<Int, Int>>,
        leftContext: String,
    ): List<Pair<AiMark, Double>> {
        if (judged == null) return emptyList()
        return AiMarks.judgedSpans(differingSpans, judged).filter { (d, _) ->
            words.none { w -> w.start < d.end && w.end > d.start && (w.start to w.end) in protectedSpans } &&
                !AiMarks.isStyleOnly(
                    words.filter { w -> w.start < d.end && w.end > d.start }.joinToString("") { it.output },
                    d.surface,
                    leftContext,
                )
        }
    }

    /**
     * 直し先の一択判定（2026-12-30）: S9 自身がその範囲の表記を他の候補より十分に推している（S9 の語の差が
     * [AiMarks.JUDGE_TARGET_MARGIN] 以上）ときだけ真。語ごとの差が無い結果なら真。
     */
    fun targetSure(d: AiMark, top: AiTop): Boolean {
        val perSpan = top.spanMargins?.takeIf { it.size == top.words.size } ?: return true
        val idx = top.words.indices.filter { top.words[it].start >= d.start && top.words[it].end <= d.end }
        return idx.isNotEmpty() && idx.minOf { perSpan[it] } >= AiMarks.JUDGE_TARGET_MARGIN
    }

    /** 利用者が戻した（読み, 表記）の組に当たるか（同じ読み・表記では二度と自動で直さない／印も付けない）。 */
    fun isRejected(input: String, d: AiMark, rejected: Set<Pair<String, String>>): Boolean =
        (input.substring(d.start, d.end) to d.surface) in rejected

    /** 自動で置き換える範囲: 判定 margin が [AiMarks.JUDGE_AUTO_MARGIN] 以上・直し先が一択・戻されていない。 */
    fun judgeAutoSpans(
        judgedSpans: List<Pair<AiMark, Double>>,
        top: AiTop,
        isRejected: (AiMark) -> Boolean,
    ): Set<Pair<Int, Int>> =
        judgedSpans.filter { it.second >= AiMarks.JUDGE_AUTO_MARGIN && targetSure(it.first, top) && !isRejected(it.first) }
            .mapTo(HashSet()) { it.first.start to it.first.end }

    /** 今の読みに生きている直し（読みが直したときの頭のまま続いているもの）。 */
    fun livePins(pins: List<Pin>, input: String): List<Pin> = pins.filter { input.startsWith(it.prefix) }

    /**
     * 表示する印: 印ゲートの印＋判定 margin が [AiMarks.JUDGE_MARK_MARGIN] 以上の範囲（ゲートと同じ範囲は 1 つ）。
     * 既に直して引き継いでいる範囲・戻された組には付けない。
     */
    fun marks(
        gateMarks: List<AiMark>,
        judgedSpans: List<Pair<AiMark, Double>>,
        livePins: List<Pin>,
        isRejected: (AiMark) -> Boolean,
    ): List<AiMark> =
        (gateMarks + judgedSpans
            .filter { (d, m) -> m >= AiMarks.JUDGE_MARK_MARGIN && gateMarks.none { it.start == d.start && it.end == d.end } }
            .map { it.first })
            .filter { d -> livePins.none { it.start < d.end && it.end > d.start } && !isRejected(d) }

    /** S9 がはっきり古典の表記に戻した直し（範囲の S9 の表記 = 古典の表記 ≠ 直した表記）。 */
    fun negatedPins(livePins: List<Pin>, words: List<ChipWord>, top: AiTop): List<Pin> = livePins.filter { pin ->
        val ours = words.takeIf { ws -> ws.any { it.start == pin.start } && ws.any { it.end == pin.end } }
            ?.filter { it.start >= pin.start && it.end <= pin.end }?.joinToString("") { it.output }
        val theirs = top.words.takeIf { ws -> ws.any { it.start == pin.start } && ws.any { it.end == pin.end } }
            ?.filter { it.start >= pin.start && it.end <= pin.end }?.joinToString("") { it.output }
        ours != null && theirs != null && ours == theirs && ours != pin.surface
    }

    /**
     * 下段の繰り上げ（2026-12-30）: 判別器の提案＋S9 の 1 位の表記（印・引き継ぎ中の直し・保護区間に掛かる範囲は除く）。
     * 1 位・確定は変えない。
     */
    fun suggestions(
        decisions: List<S9Discriminator.ShadowDecision>,
        marks: List<AiMark>,
        input: String,
        words: List<ChipWord>,
        top: AiTop,
        livePins: List<Pin>,
        protectedSpans: Set<Pair<Int, Int>>,
        isRejected: (AiMark) -> Boolean = { false },
    ): List<AiMark> =
        (AiMarks.suggestionsFrom(decisions, marks).filter { !isRejected(it) } +
            AiMarks.allDifferingSpans(input, words, top).filter { d ->
                !isRejected(d) &&
                    marks.none { it.start < d.end && it.end > d.start } &&
                    livePins.none { it.start < d.end && it.end > d.start } &&
                    words.none { w -> w.start < d.end && w.end > d.start && (w.start to w.end) in protectedSpans }
            })
            .distinctBy { it.start to it.end }

    /** [pins] の同じ範囲を置き換えて [d] の直しを足す。 */
    fun withPin(pins: List<Pin>, d: AiMark, input: String): List<Pin> =
        pins.filter { it.start != d.start || it.end != d.end } + Pin(d.start, d.end, input.substring(0, d.end), d.surface)

    /** 公開時に当て直す直しと、利用者が選び直した・区切りを変えたチップに掛かって外れた直し。 */
    data class PinPartition(val live: List<Pin>, val dropped: List<Pin>, val newlyRejected: List<Pair<String, String>>)

    /**
     * 公開時の pin の仕分け（[userChips] = 利用者が選んだ・区切りを変えたチップの範囲）。読みの頭が変わった・範囲が
     * 読みの外・利用者のチップに掛かる直しは外し、そのうち利用者のチップに掛かって読みが続いているものは戻された組にする。
     */
    fun partitionPins(pins: List<Pin>, input: String, userChips: List<Pair<Int, Int>>): PinPartition {
        val live = pins.filter { pin ->
            pin.prefix.length == pin.end && input.length >= pin.end && input.startsWith(pin.prefix) &&
                userChips.none { it.first < pin.end && it.second > pin.start }
        }
        if (live.size == pins.size) return PinPartition(live, emptyList(), emptyList())
        val dropped = pins - live.toSet()
        val rejected = dropped.filter { pin ->
            userChips.any { it.first < pin.end && it.second > pin.start } && input.startsWith(pin.prefix)
        }.map { it.prefix.substring(it.start) to it.surface }
        return PinPartition(live, dropped, rejected)
    }
}
