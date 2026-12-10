package com.kazumaproject.markdownhelperkeyboard.learning.session

/**
 * 学習した文節（読み・表記）から名詞の語幹を取り出す（2026-12-09）。革に → (かわ, 革)、規制。→ 取らない（記号は後ろの語ではない）。
 * 条件: 読みと表記が同じ助詞だけの尾（[TAILS] の 1 つ）で終わる・語幹の表記が漢字/カタカナ（ー・々 を含む）だけ・語幹の読みが 2 字以上。
 * 動詞・形容詞（通すよ・多いね）は表記の語幹にかなが入るか、尾が助詞にならないので取らない。
 */
object LearnedStem {
    private val TAILS: List<String> = listOf(
        "には", "にも", "では", "でも", "とは", "とか", "から", "まで", "より", "のは", "のが", "のも", "のを", "って",
        "に", "を", "が", "は", "の", "で", "と", "も", "へ", "や",
    )

    private fun isStemChar(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c == '々' || c in '\u30A1'..'\u30FA' || c == 'ー'

    fun of(reading: String, output: String): Pair<String, String>? {
        for (tail in TAILS) {
            if (!reading.endsWith(tail) || !output.endsWith(tail)) continue
            val r = reading.dropLast(tail.length)
            val o = output.dropLast(tail.length)
            if (r.length < 2 || o.isEmpty() || !o.all(::isStemChar)) return null
            if (o.all { it in '\u30A1'..'\u30FA' || it == 'ー' }) return null // カタカナだけの語幹は読みから作れるので覚えない
            return r to o
        }
        return null
    }
}
