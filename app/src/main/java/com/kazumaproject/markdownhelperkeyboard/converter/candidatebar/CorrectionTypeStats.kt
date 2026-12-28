package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import java.io.File

/**
 * 変換ミスログの型集計（2026-12-28）。
 *
 * 過去ログを次に活かすため、原文（読み・表記・画面文）を一切含まない
 * 型の集計だけを作って保存する。集計ファイルはそのまま共有・貼付できる。
 * 分類は機械的な型のみで、意味の正誤判定はしない（2次チェックは別）。
 */
object CorrectionTypeStats {
    const val FILE_NAME = "correction_type_stats.txt"

    private fun isKanaOnly(s: String) =
        s.isNotEmpty() && s.all { it in 'ぁ'..'ゖ' || it in 'ァ'..'ヺ' || it == 'ー' }

    fun summarize(entries: List<CorrectionLog.Entry>): String {
        val n = entries.size
        fun rate(c: Int) = if (n == 0) "n/a" else "%.3f".format(c.toDouble() / n)
        val byKind = entries.groupingBy { it.kind }.eachCount()
        val ctx0 = entries.count { !it.ctx }
        val capEmpty = entries.count { it.cap == "empty" }
        val capAny = entries.count { it.cap.isNotEmpty() }
        val scrAny = entries.count { it.scr.isNotEmpty() }
        val chosenKana = entries.count { isKanaOnly(it.chosen) && !isKanaOnly(it.shown) }
        val digit = entries.count { e -> e.reading.any { it.isDigit() } || e.chosen.any { it.isDigit() } }
        val ascii = entries.count { e -> e.reading.any { it.code < 128 && it.isLetter() } }
        val lenBuckets = IntArray(4) // 読み長 1-2/3-4/5-8/9+
        for (e in entries) {
            lenBuckets[when {
                e.reading.length <= 2 -> 0
                e.reading.length <= 4 -> 1
                e.reading.length <= 8 -> 2
                else -> 3
            }]++
        }
        val sb = StringBuilder()
        sb.appendLine("correction type stats (aggregates only, no reading/surface/screen text)")
        sb.appendLine("entries=$n")
        for ((k, c) in byKind.entries.sortedByDescending { it.value }) {
            sb.appendLine("kind[$k]: n=$c rate=${rate(c)}")
        }
        sb.appendLine("ctx_missing: n=$ctx0 rate=${rate(ctx0)}")
        sb.appendLine("cap_any: n=$capAny rate=${rate(capAny)} cap_empty: n=$capEmpty rate=${rate(capEmpty)}")
        sb.appendLine("screen_text_present: n=$scrAny rate=${rate(scrAny)}")
        sb.appendLine("chosen_kana_only: n=$chosenKana rate=${rate(chosenKana)}")
        sb.appendLine("digit_involved: n=$digit rate=${rate(digit)}")
        sb.appendLine("ascii_reading: n=$ascii rate=${rate(ascii)}")
        sb.appendLine("reading_len_buckets=${lenBuckets.joinToString(",")}")
        return sb.toString().trimEnd()
    }

    /** 集計だけを [file] に上書き保存する。 */
    fun writeTo(file: File, entries: List<CorrectionLog.Entry>, nowMs: Long = System.currentTimeMillis()) {
        val text = "correction type stats snapshot epoch_ms=$nowMs\n" + summarize(entries) + "\n"
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }
}
