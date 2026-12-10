package com.kazumaproject.markdownhelperkeyboard.learning.nextword

/**
 * 左文脈で前に選んだ同音の表記を変換の先頭にする（本家 #1437 BigramContextReranker の考え方、necookey の後続語の表で）。
 *
 * 後続語の表（直前の確定文節 → 次の文節の読み・表記）に、読みが入力全体と同じ行があり、その表記が変換候補（読み全体を覆う同音）に
 * あれば、それを先頭にする。表は利用者が実際にその文脈の後で確定したものだけなので、辞書や LM の好みより利用者の文脈を優先する。
 * 壊しを出さないための条件:
 *  - 文脈は 2 字以上（「は」「が」だけの文脈では決めない）。
 *  - 減衰後の回数が [MIN_STRENGTH] 以上（最近使った・何度か使った）。
 *  - 同じ読みの後続語が複数あれば [NextWordPolicy.rankScore] の最上位が 2 位より [MIN_LEAD] 以上高いときだけ（迷うなら替えない）。
 *  - 変換候補に同じ表記が無ければ何もしない（候補を作らない）。いまの先頭と同じなら何もしない。
 * 純粋関数。DB・スキーマは変えない。
 */
object NextWordHomophonePolicy {
    const val MIN_CONTEXT_LENGTH = 2
    const val MIN_STRENGTH = 0.5
    const val MIN_LEAD = 0.3

    /**
     * @param input 今の読み（入力全体）。
     * @param conversion 変換候補（先頭が今の 1 位）。[readingLengthOf] が入力の長さと同じものだけ見る。
     * @param currentTop 今表示する 1 位の表記（並べ替えの結果を含む）。null なら [conversion] の先頭。
     * @return 先頭にする候補（[conversion] の要素そのもの）。替えないなら null。
     */
    fun <T> pick(
        input: String,
        conversion: List<T>,
        textOf: (T) -> String,
        readingLengthOf: (T) -> Int,
        nextWords: List<NextWordEntity>,
        now: Long,
        currentTop: String? = null,
    ): T? {
        if (input.isEmpty() || conversion.isEmpty() || nextWords.isEmpty()) return null
        val same = nextWords.filter {
            it.reading == input && it.output.isNotBlank() && it.context.length >= MIN_CONTEXT_LENGTH &&
                !NextWordPolicy.isExpired(it, now)
        }
        if (same.isEmpty()) return null
        // 表記ごとに最上位の点（同じ表記が別の文脈で複数あれば高い方）。
        val best = same.groupBy { it.output }
            .mapValues { (_, v) -> v.maxOf { NextWordPolicy.rankScore(it, now) } to v.maxOf { NextWordPolicy.strength(it, now) } }
            .entries.sortedByDescending { it.value.first }
        val top = best.first()
        if (top.value.second < MIN_STRENGTH) return null
        if (best.size > 1 && top.value.first - best[1].value.first < MIN_LEAD) return null
        val shownTop = currentTop ?: textOf(conversion.first())
        if (top.key == shownTop) return null
        return conversion.firstOrNull { readingLengthOf(it) == input.length && textOf(it) == top.key }
    }
}
