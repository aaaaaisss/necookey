package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity

/**
 * 未入力時（ゼロクエリ）の後続候補（2026-12-29）。
 *
 * 確定直後・カーソル移動直後に、左文脈から学習済み後続語を下段へ出す。
 * 上段は従来どおり戻す／クリップボード等の空状態のままにするため、ここは
 * 下段の中身だけを決める純ロジック。学習がまだ無い文脈でも後続候補の行が
 * 空にならないよう、助詞・句読点の定番を後ろに足す（学習済みが常に先）。
 */
object ZeroQuerySuccessorPolicy {
    const val DEFAULT_LIMIT = 12

    data class Suggestion(
        val surface: String,
        val reading: String,
        val learned: Boolean,
    )

    private val afterContent = listOf(
        "は", "が", "を", "に", "で", "と", "も", "の", "へ", "や",
        "、", "。", "ね", "よ", "か", "して", "する", "です", "ます",
    )
    private val afterParticle = listOf("ね", "よ", "か", "、", "。", "です", "ます")
    private val particles = setOf('は', 'が', 'を', 'に', 'で', 'と', 'も', 'の', 'へ', 'や', 'か')
    private val sentenceEnd = setOf('。', '！', '？', '!', '?', '…', '」', '』', '）', ')', '】')
    private val clauseEnd = setOf('、', '・', '：', ':', '；', ';')

    /**
     * [leftContext] はカーソル直前までの同一行の文字列、[learned] は
     * [com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordPolicy.rank]
     * 済みの後続語。文頭・空白直後・文末直後は後続を出さない
     * （次の文の始まりは後続語の仕事ではない）。
     */
    fun plan(
        leftContext: String,
        learned: List<NextWordEntity>,
        limit: Int = DEFAULT_LIMIT,
    ): List<Suggestion> {
        if (limit <= 0) return emptyList()
        val left = leftContext.substringAfterLast('\n')
        val last = left.lastOrNull() ?: return emptyList()
        if (last.isWhitespace() || last in sentenceEnd) return emptyList()

        val seen = HashSet<String>()
        val result = ArrayList<Suggestion>()
        for (entry in learned) {
            val surface = entry.output
            if (surface.isBlank() || entry.reading.isBlank()) continue
            // 直前の文字列そのものの繰り返し（同じ語の二重表示）は出さない。
            if (surface.length >= 2 && left.endsWith(surface)) continue
            if (!seen.add(surface)) continue
            result += Suggestion(surface, entry.reading, learned = true)
            if (result.size >= limit) return result
        }
        val fallback = when {
            last in clauseEnd -> emptyList()
            last in particles -> afterParticle
            else -> afterContent
        }
        for (surface in fallback) {
            if (!seen.add(surface)) continue
            result += Suggestion(surface, surface, learned = false)
            if (result.size >= limit) break
        }
        return result
    }
}
