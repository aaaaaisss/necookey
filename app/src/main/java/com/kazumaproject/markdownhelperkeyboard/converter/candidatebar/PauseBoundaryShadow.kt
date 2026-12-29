package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

/**
 * Hark案B「打鍵ポーズを区切り証拠に」の影評価（2026-12-29、既定オフ）。
 *
 * 予測: その人の打鍵間隔 p75 を超えた「長い間」の位置は、確定時の
 * チップ（文節）境界に、偶然（境界密度）より 1.5 倍以上一致する。
 * ここでは罰・表示・確定には一切使わず、一致率と偶然一致率を並べる
 * 集計だけを行う。実機データが貯まるまで判定はしない。
 *
 * 取得方法と限界（既存コードの切り分け結果）:
 * - 既存の [com.kazumaproject.custom_keyboard.view.KeystrokeEvidenceRecorder] は
 *   時刻・順序・読み位置を持たない集計専用で、境界と照合できない。
 * - そのため IMEService の読み変化（inputString の collect）で時刻を取り、
 *   1文字ずつ増えた位置だけを「その位置の直前で打鍵が止まった間隔」として
 *   記録する。時刻は読み変化の処理時刻で、物理的な押下時刻そのものではない。
 * - StateFlow の collect が中間値を飛ばした場合や、貼り付け・複数かな同時
 *   入力では複数文字が一度に増える。その区間の間は位置を特定できないので
 *   unknown として分母に入れず、件数だけ数える（multi_append_gaps）。
 * - 後退（1文字削除）の直後の再入力の間は修正の思考時間を含むので unknown。
 *   濁点・小書き化のような同長置換は打鍵時刻だけ更新し、直前の間は保つ。
 * - カーソル移動・再変換・ローマ字変換のような非接頭辞変化は文ごと除外する。
 *
 * p75 は「その人」の基準として、過去に確定した文の間隔だけから作る
 * （当該文は含めない。採点後にその文の間隔を基準へ足す）。
 * 基準が [minBaseline] 件未満の文は採点せず、基準作りにだけ使う。
 *
 * 保存するのは数字だけ。読み文字列は接頭辞照合のためメモリ内に一時的に
 * 置くだけで、集計・ファイル・summary には出さない。確定・除外・無効化で
 * すぐ捨てる。パスワード欄・非日本語入力では呼び出し側が記録自体を止める。
 */
class PauseBoundaryShadow(
    private val minBaseline: Int = DEFAULT_MIN_BASELINE,
    private val baselineCap: Int = DEFAULT_BASELINE_CAP,
) {
    companion object {
        /** p75 が安定するまでの最小件数。これ未満は採点しない。 */
        const val DEFAULT_MIN_BASELINE = 40

        /** 基準に使う直近の間隔の上限（人の速度変化に追随させる）。 */
        const val DEFAULT_BASELINE_CAP = 2048
    }

    private val lock = Any()

    // ---- 進行中の文（数字と照合用の一時文字列だけ） ----
    private var active = false
    private var dirty = false
    private var prevReading: String? = null
    private var currentLength = 0
    private var lastChangeMs: Long? = null
    private var suppressNextGap = false

    /** 部分確定・かな確定の直後に残りの読みが来たら、その文は途中開始として除外する。 */
    private var startDirtyNext = false

    /** 位置（読みの先頭から何文字目の直後か）→ その位置を打つまでの間隔ms。 */
    private val gapMs = HashMap<Int, Long>()

    // ---- 基準分布（過去の確定文の間隔、直近 [baselineCap] 件） ----
    private val baseline = ArrayDeque<Long>()

    // ---- 集計 ----
    private class Agg {
        var sentences = 0
        var sentencesWithLong = 0
        var knownGaps = 0
        var boundaryKnownGaps = 0
        var longGaps = 0
        var longAtBoundary = 0
        var nonBoundaryKnownGaps = 0
        var nonBoundaryLongGaps = 0
    }

    private val total = Agg()
    private val byRoute = LinkedHashMap<String, Agg>()
    private var skippedBaseline = 0
    private val excluded = LinkedHashMap<String, Int>()
    private var multiAppendGaps = 0
    private var editedGaps = 0
    private var replacementEvents = 0

    fun reset() = synchronized(lock) {
        clearRunLocked()
        baseline.clear()
        total.sentences = 0; total.sentencesWithLong = 0; total.knownGaps = 0
        total.boundaryKnownGaps = 0; total.longGaps = 0; total.longAtBoundary = 0
        total.nonBoundaryKnownGaps = 0; total.nonBoundaryLongGaps = 0
        byRoute.clear()
        skippedBaseline = 0
        excluded.clear()
        multiAppendGaps = 0; editedGaps = 0; replacementEvents = 0
    }

    /** 進行中の文だけ捨てる（無効化・パスワード欄・入力モード切替時）。集計には数えない。 */
    fun clearRun() = synchronized(lock) { clearRunLocked() }

    private fun clearRunLocked() {
        active = false
        dirty = false
        prevReading = null
        currentLength = 0
        lastChangeMs = null
        suppressNextGap = false
        gapMs.clear()
    }

    /**
     * 読みが変わるたびに呼ぶ。[nowMs] は単調時計（uptimeMillis 等）。
     * 読みそのものは接頭辞照合後に捨て、位置と間隔だけ残す。
     */
    fun noteReading(reading: String, nowMs: Long) {
        synchronized(lock) {
            if (reading.isEmpty()) {
                // 確定経路を通らずに空になった文（全削除・取りこぼし）は分母の外。
                if (active && currentLength > 0) countExcludedLocked("abandoned")
                clearRunLocked()
                startDirtyNext = false
                return
            }
            val prev = prevReading
            if (!active || prev == null) {
                // 文頭の1文字は通常開始。複数文字から始まる文（有効化直後・
                // 貼り付け・部分確定の残り）は前半の間が分からないので採点しない。
                active = true
                dirty = startDirtyNext || reading.length > 1
                startDirtyNext = false
                prevReading = reading
                currentLength = reading.length
                lastChangeMs = nowMs
                return
            }
            if (reading == prev) return
            when {
                reading.length > prev.length && reading.startsWith(prev) -> {
                    val added = reading.length - prev.length
                    when {
                        prev.isEmpty() -> {
                            // 文頭。1文字なら通常開始、複数なら貼り付け等で不明。
                            dirty = added > 1
                            gapMs.clear()
                        }
                        added == 1 -> {
                            val gap = prev.length
                            val last = lastChangeMs
                            if (suppressNextGap) {
                                editedGaps++
                            } else if (last != null && nowMs >= last) {
                                gapMs[gap] = nowMs - last
                            }
                            suppressNextGap = false
                        }
                        else -> {
                            // 位置を特定できない区間は分母に入れない。
                            multiAppendGaps += added
                            suppressNextGap = false
                        }
                    }
                }
                reading.length < prev.length && prev.startsWith(reading) -> {
                    if (prev.length - reading.length == 1) {
                        // 後退1文字。再入力の間は修正時間を含むので unknown。
                        gapMs.keys.removeAll { it >= reading.length }
                        suppressNextGap = true
                    } else {
                        // カーソル移動で尾へ回した等。位置対応が崩れる。
                        dirty = true
                    }
                }
                reading.length == prev.length &&
                    commonPrefixLength(prev, reading) >= reading.length - 1 -> {
                    // 濁点・小書き化など末尾1文字の置換。打鍵時刻だけ更新。
                    replacementEvents++
                }
                else -> dirty = true
            }
            prevReading = reading
            currentLength = reading.length
            lastChangeMs = nowMs
        }
    }

    /**
     * 文が確定したときに呼ぶ。[boundaries] は読み位置の内側境界
     * （1..readingLength-1）。境界が特定できない経路では null を渡す
     * （全体1区間へのフォールバックを「境界なし」と誤認しないため）。
     * [route] は経路名（chip_commit / enter/chip 等、内部定数のみ）。
     */
    fun finish(readingLength: Int, boundaries: Set<Int>?, route: String) {
        synchronized(lock) {
            if (!active) return
            if (dirty) {
                countExcludedLocked("dirty")
                clearRunLocked()
                return
            }
            if (readingLength != currentLength) {
                countExcludedLocked("length_mismatch")
                clearRunLocked()
                return
            }
            val known = gapMs.filterKeys { it in 1 until readingLength }
            if (boundaries == null) {
                countExcludedLocked("no_boundaries")
                seedBaselineLocked(known.values)
                clearRunLocked()
                return
            }
            if (readingLength < 2 || known.isEmpty()) {
                countExcludedLocked("short_or_no_known")
                seedBaselineLocked(known.values)
                clearRunLocked()
                return
            }
            if (baseline.size < minBaseline) {
                skippedBaseline++
                seedBaselineLocked(known.values)
                clearRunLocked()
                return
            }
            val p75 = percentile75(baseline)
            val interiorBoundaries = boundaries.filter { it in 1 until readingLength }.toSet()
            val agg = byRoute.getOrPut(route) { Agg() }
            for (a in listOf(total, agg)) {
                a.sentences++
                a.knownGaps += known.size
                a.boundaryKnownGaps += known.keys.count { it in interiorBoundaries }
                a.nonBoundaryKnownGaps += known.keys.count { it !in interiorBoundaries }
                val longGaps = known.filterValues { it > p75 }
                a.longGaps += longGaps.size
                a.longAtBoundary += longGaps.keys.count { it in interiorBoundaries }
                a.nonBoundaryLongGaps += longGaps.keys.count { it !in interiorBoundaries }
                if (longGaps.isNotEmpty()) a.sentencesWithLong++
            }
            seedBaselineLocked(known.values)
            clearRunLocked()
        }
    }

    /**
     * かな確定・部分確定など、境界照合はしないが文が終わる経路。
     * [seedBaseline] が真なら、きれいに打たれた間隔は基準作りに使う。
     */
    fun discard(reason: String, seedBaseline: Boolean) {
        synchronized(lock) {
            if (!active) return
            countExcludedLocked(reason)
            startDirtyNext = true
            if (seedBaseline && !dirty) {
                seedBaselineLocked(gapMs.filterKeys { it in 1 until currentLength }.values)
            }
            clearRunLocked()
        }
    }

    private fun countExcludedLocked(reason: String) {
        excluded[reason] = (excluded[reason] ?: 0) + 1
    }

    private fun seedBaselineLocked(intervals: Collection<Long>) {
        for (ms in intervals) {
            if (ms < 0) continue
            baseline.addLast(ms)
            while (baseline.size > baselineCap) baseline.removeFirst()
        }
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }

    /** 最近接順位法の p75（ceil(0.75*n) 番目）。「超えた」は厳密に > p75。 */
    private fun percentile75(samples: Collection<Long>): Long {
        val sorted = samples.sorted()
        val rank = ((sorted.size * 3 + 3) / 4).coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    private fun ratio(num: Int, den: Int): String =
        if (den == 0) "n/a" else "%.3f".format(num.toDouble() / den)

    private fun lift(a: Agg): String {
        if (a.longGaps == 0 || a.knownGaps == 0 || a.boundaryKnownGaps == 0) return "n/a"
        val match = a.longAtBoundary.toDouble() / a.longGaps
        val chance = a.boundaryKnownGaps.toDouble() / a.knownGaps
        return "%.3f".format(match / chance)
    }

    private fun aggFields(a: Agg): String =
        "sentences=${a.sentences} sentences_with_long=${a.sentencesWithLong} " +
            "known_gaps=${a.knownGaps} boundary_gaps=${a.boundaryKnownGaps} " +
            "long_gaps=${a.longGaps} long_at_boundary=${a.longAtBoundary} " +
            "match_rate=${ratio(a.longAtBoundary, a.longGaps)} " +
            "chance_rate=${ratio(a.boundaryKnownGaps, a.knownGaps)} lift=${lift(a)} " +
            "boundary_long_rate=${ratio(a.longAtBoundary, a.boundaryKnownGaps)} " +
            "nonboundary_long_rate=${ratio(a.nonBoundaryLongGaps, a.nonBoundaryKnownGaps)}"

    /** 診断出力（数字のみ）。予測の判定は lift と long_gaps の件数を並べて読む。 */
    fun summaryLines(): List<String> = synchronized(lock) {
        val lines = ArrayList<String>()
        val p75 = if (baseline.isEmpty()) -1 else percentile75(baseline)
        val liftValue = lift(total).toDoubleOrNull()
        lines += "pause_boundary: baseline_n=${baseline.size} baseline_p75_ms=$p75 " +
            "min_baseline=$minBaseline skipped_baseline=$skippedBaseline " +
            aggFields(total) +
            " lift_ge_1p5=${if (liftValue == null) "n/a" else (liftValue >= 1.5).toString()}"
        for ((route, agg) in byRoute) {
            lines += "pause_boundary_route[$route]: " + aggFields(agg)
        }
        val excludedText = if (excluded.isEmpty()) "none"
            else excluded.entries.joinToString(" ") { "${it.key}=${it.value}" }
        lines += "pause_boundary_excluded: $excludedText " +
            "multi_append_gaps=$multiAppendGaps edited_gaps=$editedGaps " +
            "replacements=$replacementEvents pending=${if (active) 1 else 0}"
        lines
    }
}
