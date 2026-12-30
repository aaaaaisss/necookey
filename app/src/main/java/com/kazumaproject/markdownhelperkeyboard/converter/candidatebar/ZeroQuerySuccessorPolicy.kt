package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.learning.history.PredictionQuality
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordPolicy
import com.kazumaproject.markdownhelperkeyboard.zeroquery.ZeroQueryNgramEntry

/**
 * 未入力時（ゼロクエリ）の後続候補（2026-12-29）。
 *
 * 確定直後・カーソル移動直後に、左文脈から学習済み後続語を下段へ出す。
 * 上段は従来どおり戻す／クリップボード等の空状態のままにするため、ここは
 * 下段の中身だけを決める純ロジック。学習がまだ無い文脈でも後続候補の行が
 * 空にならないよう、助詞・句読点の定番を後ろに足す（学習済みが常に先）。
 *
 * 学習済みの並びは入力順を信じず、ここで点数付けし直す:
 * [NextWordPolicy.rankScore]（減衰つき頻度＋直近＋文脈の長さ）に、画面の相手表記と
 * 一致するものへの加点（相手の書き方に寄せる）を足す。呼び出し側は上限より多めに
 * 引いて渡すと、相手表記で繰り上がる分まで拾える。
 *
 * 質のフィルタ（[PredictionQuality]）: 文らしい長い断片は下げ、包含連鎖
 * （「これから」/「これからしばらくは」/「これからしばらくは情報収集」…）は最良の
 * 1件に絞る。文節の塊（「予測も」「これから」）は助詞終わりでもそのまま確定できるので罰しない。
 */
object ZeroQuerySuccessorPolicy {
    const val DEFAULT_LIMIT = 12

    /** 相手表記一致の最大加点（[NextWordPolicy.rankScore] と同じ尺度）。 */
    const val EXPRESSION_WEIGHT = 1.8

    /** ZQNG 辞書（本家 #1629）のキーの最大長（本家 MAX_CONTEXT_TRIGRAM_KEY_LENGTH）。 */
    const val MAX_NGRAM_KEY_LENGTH = 16

    /** ZQNG 辞書から足す最大件数（学習済みの後・定番の前）。 */
    const val MAX_NGRAM_SUGGESTIONS = 8

    data class Suggestion(
        val surface: String,
        val reading: String,
        val learned: Boolean,
        /** ZQNG 辞書（本家 #1629）由来（診断の「出した数・選ばれた数」用）。 */
        val ngram: Boolean = false,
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
     * [leftContext] はカーソル直前までの同一行の文字列、[learned] は左文脈で引いた
     * 後続語（上限より多めでよい。ここで点数付けして絞る）。
     * 文頭・空白直後・文末直後は後続を出さない（次の文の始まりは後続語の仕事ではない）。
     */
    fun plan(
        leftContext: String,
        learned: List<NextWordEntity>,
        limit: Int = DEFAULT_LIMIT,
        expressionBank: ExpressionBank? = null,
        now: Long = System.currentTimeMillis(),
        ngram: ((String) -> List<ZeroQueryNgramEntry>)? = null,
    ): List<Suggestion> {
        if (limit <= 0) return emptyList()
        val left = leftContext.substringAfterLast('\n')
        val last = left.lastOrNull() ?: return emptyList()
        if (last.isWhitespace() || last in sentenceEnd) return emptyList()

        val ranked = PredictionQuality.collapseContained(
            learned
                .filterNot { NextWordPolicy.isExpired(it, now) }
                .map { entry ->
                    val expr = expressionBank?.feature(entry.output, now) ?: 0.0
                    val penalty = PredictionQuality.fragmentPenalty(entry.output, forSuccessor = true) *
                        (1.0 - PredictionRanker.FRAGMENT_EXPRESSION_RELIEF * expr.coerceIn(0.0, 1.0))
                    entry to (NextWordPolicy.rankScore(entry, now) + EXPRESSION_WEIGHT * expr - penalty)
                }
                .sortedWith(
                    compareByDescending<Pair<NextWordEntity, Double>> { it.second }
                        .thenByDescending { it.first.lastUsedAt },
                )
                .map { it.first },
        ) { it.output }

        val seen = HashSet<String>()
        val result = ArrayList<Suggestion>()
        for (entry in ranked) {
            val surface = entry.output
            if (surface.isBlank() || entry.reading.isBlank()) continue
            // 直前の文字列そのものの繰り返し（同じ語の二重表示）は出さない。
            if (surface.length >= 2 && left.endsWith(surface)) continue
            if (!seen.add(surface)) continue
            result += Suggestion(surface, entry.reading, learned = true)
            if (result.size >= limit) return result
        }
        // 本家 #1629 ZQNG（Bigram・Trigram・文脈助詞/句読点）: 学習した後続語の後、定番の前に差し込む。
        if (ngram != null) {
            for (surface in ngramSuccessors(left, ngram)) {
                if (surface.length >= 2 && left.endsWith(surface)) continue
                if (!seen.add(surface)) continue
                result += Suggestion(surface, surface, learned = false, ngram = true)
                if (result.size >= limit) return result
            }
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

    /**
     * 左文脈の末尾で ZQNG を引く。キーは確定した語をつないだ表層（本家の Trigram キー = 前の語＋今の語）なので、
     * 末尾の長い方から [MAX_NGRAM_KEY_LENGTH] 字まで試し、最初に当たったキー（最も長い文脈）の結果を点数順に使う。
     */
    internal fun ngramSuccessors(
        left: String,
        ngram: (String) -> List<ZeroQueryNgramEntry>,
    ): List<String> {
        val maxLength = minOf(MAX_NGRAM_KEY_LENGTH, left.length)
        for (length in maxLength downTo 1) {
            val key = left.substring(left.length - length)
            if (key.first().isWhitespace()) continue
            val hits = ngram(key)
            if (hits.isEmpty()) continue
            return hits
                .asSequence()
                .filter { it.value.isNotBlank() }
                .sortedByDescending { it.score }
                .map { it.value }
                .distinct()
                .take(MAX_NGRAM_SUGGESTIONS)
                .toList()
        }
        return emptyList()
    }
}
