package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.graph.S9DiffLexicon

/**
 * 文の途中の予測（2027-01-02 設計変更）。
 *
 * 予測の仕事は「今打っている文節を完成させて入力を減らす」こと。手前に文章があっても
 * 効くよう、読み全体ではなく末尾 1〜[MAX_SUFFIX] 字を前方一致の接頭辞として引く
 * （例: 「こないだすー」→「スーパー」）。末尾チップの区切りは打ちかけで不安定なので、
 * チップ境界に固定せず複数の長さで引く。
 *
 * 出してよいのは辞書語と学習語だけ。ここは辞書語（S9 辞書の前方一致）の担当で、
 * 学習語は UserHistory のチップ層、ユーザー辞書は IMEService が同じ形で足す。
 * 順位は単語コストと、手前の語からの接続コスト。S9/h57 の採点は使わない
 * （打鍵ごとに回すと重い。予測は変換と別系統）。
 *
 * 表示は予測した文節だけ。確定文字列（手前の表記＋予測表記）の組み立ては呼び出し側。
 */
object TailPrediction {

    /** 末尾接頭辞の最大長。 */
    const val MAX_SUFFIX = 8

    /** 辞書引きする接頭辞の最小長（1 字は走査が広すぎるので学習語だけに任せる）。 */
    const val MIN_DICTIONARY_SUFFIX = 2

    /** 補完で伸びる読みの上限（長すぎる語は文節の完成ではなく別の文）。 */
    const val MAX_COMPLETION = 6

    /** 辞書の前方一致走査の上限（打鍵ごとの仕事を bounded にする）。 */
    const val MAX_SCANNED_READINGS = 4_000

    data class Item(
        /** 読み全体の中の接頭辞の開始位置。 */
        val start: Int,
        /** 予測語の読み全体（接頭辞を含む）。 */
        val reading: String,
        val surface: String,
        val score: Double,
    )

    /**
     * 辞書語の末尾予測。[segs] は 1 位経路の語分割で、接頭辞の開始位置が語の境目に
     * 合う長さだけ引く（確定文字列の手前表記が一意に決まるため）。
     * [screenFeature] は画面の語への一致 0..1（無ければ null）。
     */
    fun dictionaryItems(
        reading: String,
        segs: List<CandidateConversionSegment>,
        limit: Int = 6,
        screenFeature: ((String) -> Double)? = null,
    ): List<Item> {
        if (reading.length < 3 || limit <= 0 || segs.isEmpty()) return emptyList()
        val matrix = S9DiffLexicon.connectionMatrix()
        val best = LinkedHashMap<String, Item>()
        for (seg in segs) {
            val start = seg.inputStart
            val suffixLen = reading.length - start
            if (start < 1 || suffixLen !in MIN_DICTIONARY_SUFFIX..MAX_SUFFIX) continue
            val suffix = reading.substring(start)
            val prev = segs.lastOrNull { it.inputEnd == start }
            val prevRightId = prev?.let { p ->
                p.rightId ?: S9DiffLexicon.entriesFor(reading.substring(p.inputStart, p.inputEnd))
                    .firstOrNull { it.tango == p.output }?.r?.toInt()
            }
            val entries = S9DiffLexicon.prefixEntries(
                prefix = suffix,
                maxReadingLength = suffixLen + MAX_COMPLETION,
                maxScannedReadings = MAX_SCANNED_READINGS,
            )
            for ((wordReading, entry) in entries) {
                if (entry.tango.isEmpty()) continue
                // 句読点・記号だけの語は予測に出さない。
                if (entry.tango.all { it in "、。，．,.！？!?・…「」『』（）()ー〜~　 " }) continue
                val connection = if (matrix != null && prevRightId != null) {
                    matrix.cost(prevRightId, entry.l.toInt())
                } else {
                    0
                }
                var score = -entry.cost / 2000.0 - connection / 2000.0 +
                    SUFFIX_WEIGHT * suffixLen +
                    COMPLETION_WEIGHT * (wordReading.length - suffixLen)
                if (screenFeature != null) score += SCREEN_WEIGHT * screenFeature(entry.tango)
                val item = Item(start, wordReading, entry.tango, score)
                val old = best[entry.tango]
                if (old == null || score > old.score) best[entry.tango] = item
            }
        }
        return best.values.sortedByDescending { it.score }.take(limit)
    }

    /** 接頭辞が長いほど証拠が強い（1 字あたり）。 */
    const val SUFFIX_WEIGHT = 0.15

    /** 補完で減る打鍵 1 字あたりの加点。 */
    const val COMPLETION_WEIGHT = 0.05

    /** 画面の語への一致の最大加点（PredictionRanker と同じ重み）。 */
    const val SCREEN_WEIGHT = 2.4
}
