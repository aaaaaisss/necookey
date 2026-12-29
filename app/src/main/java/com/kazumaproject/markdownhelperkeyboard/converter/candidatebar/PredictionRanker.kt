package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.learning.history.PredictionQuality
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordPolicy
import kotlin.math.exp
import kotlin.math.ln

/**
 * 予測候補の順位付け（2026-12-29 改訂）。
 *
 * 昔の並びは辞書の前方一致（一致率・コスト順）が土台で、学習・文脈・相手表記は
 * 数スロット分の加点しかなかった。そのため「本当に使いたい語」が辞書順の後ろに
 * 埋もれた。ここでは主信号を入れ替える:
 *
 *  1. 左文脈の後続語（[NextWordPolicy.rankScore]: 減衰つき頻度＋直近＋文脈の長さ）
 *  2. 自分の履歴・学習辞書・ユーザー辞書（出典加点。同じ出典の中では元の順で減衰）
 *  3. 画面の相手（・入力欄）表記への一致（[ExpressionBank]、相手の書き方に寄せる）
 *  4. 辞書の前方一致順は弱い事前分布として対数で圧縮して残すだけ
 *     （10位と1位の差は小さく、上の信号があれば容易に覆る）
 *
 * 補完で減る打鍵数（読みの残り）は小さい加点。読みが入力とちょうど同じ候補は
 * 予測としては打鍵を減らさないので僅かに下げる（変換行との重複対策）。
 * 同じ表記が複数源にあるときは一番強い証拠の1件だけ残す。純ロジック。
 *
 * 質のフィルタ（[PredictionQuality]）: 助詞で終わる途中形・文の断片は出典加点より
 * 大きく下げて上位に並べない（ユーザー辞書は明示登録なので下げない。相手表記に
 * 一致するものは罰を緩める）。包含連鎖（「これから」/「これからしばらくは」/
 * 「これからしばらくは情報収集」…）は最良の1件に絞り、長い句には補完の打鍵削減
 * ボーナスも付けない（長さで連鎖員が勝たないように）。ユーザー辞書の明示登録は
 * 絞り込みの対象外。頻度・文脈後続の証拠が強い句は加点で先頭に戻れる。
 */
object PredictionRanker {
    /** 候補の出典。加点の大きさは [sourceBonus]。 */
    enum class Source { HISTORY, USER_DICTIONARY, ENGINE, OTHER }

    // 出典加点（辞書順の圧縮幅 ~1.0 に対して十分大きく、後続語の強い証拠には負ける）。
    const val HISTORY_BONUS = 2.3
    const val USER_DICTIONARY_BONUS = 2.0
    /** 同じ出典の2件目以降はこの割合で減衰（履歴の弱い候補が上位を占拠しない）。 */
    const val SOURCE_DECAY = 0.62

    /** 後続語: 固定分＋[NextWordPolicy.rankScore] への係数。 */
    const val NEXT_WORD_BASE = 1.1
    const val NEXT_WORD_WEIGHT = 1.35

    /** 相手表記一致の最大加点（feature 0..1）。 */
    const val EXPRESSION_WEIGHT = 2.4

    /** 辞書順の圧縮係数: -INDEX_WEIGHT * ln(1 + 出典内順位)。 */
    const val INDEX_WEIGHT = 0.35

    /** 補完で減る読み1字あたりの加点（上限つき）。 */
    const val COMPLETION_PER_CHAR = 0.05
    const val COMPLETION_MAX_CHARS = 8

    /** 読みが入力ちょうどの候補への罰（予測では打鍵が減らない）。 */
    const val EXACT_READING_PENALTY = 0.2

    /** 相手表記に一致する候補の断片罰を緩める割合（相手の書き方に寄せるのを邪魔しない）。 */
    const val FRAGMENT_EXPRESSION_RELIEF = 0.7

    data class Result<T>(val candidates: List<T>, val backedBy: Map<String, NextWordEntity>)

    fun <T> rank(
        predictions: List<T>,
        textOf: (T) -> String,
        nextWords: List<NextWordEntity>,
        toCandidate: (NextWordEntity) -> T,
        expressionBank: ExpressionBank? = null,
        now: Long = System.currentTimeMillis(),
        input: String = "",
        sourceOf: (T) -> Source = { Source.ENGINE },
        readingLengthOf: (T) -> Int = { input.length },
    ): Result<T> {
        val rankedNext = NextWordPolicy.rank(nextWords, now, Int.MAX_VALUE)
        val nextByText = LinkedHashMap<String, NextWordEntity>()
        rankedNext.forEach { nextByText.putIfAbsent(it.output, it) }

        // 表記 -> 候補と点数。同じ表記は点数の高い方を残す。
        data class Scored(val candidate: T, val score: Double, val order: Int, val source: Source)
        val best = LinkedHashMap<String, Scored>()
        fun offer(candidate: T, score: Double, order: Int, source: Source) {
            val text = textOf(candidate)
            if (text.isEmpty()) return
            val old = best[text]
            if (old == null || score > old.score) best[text] = Scored(candidate, score, order, source)
        }

        val sourceSeen = HashMap<Source, Int>()
        predictions.forEachIndexed { index, candidate ->
            val text = textOf(candidate)
            val source = sourceOf(candidate)
            val withinSource = sourceSeen.getOrPut(source) { 0 }
            sourceSeen[source] = withinSource + 1
            var score = -INDEX_WEIGHT * ln(1.0 + withinSource)
            score += sourceBonus(source) * exp(withinSource * ln(SOURCE_DECAY))
            nextByText[text]?.let { score += nextWordBonus(it, now) }
            val expr = expressionBank?.feature(text, now) ?: 0.0
            score += EXPRESSION_WEIGHT * expr
            val penalty = if (source == Source.USER_DICTIONARY) 0.0 else fragmentPenalty(text, expr)
            score -= penalty
            score += completionBonus(input.length, readingLengthOf(candidate), penalty)
            offer(candidate, score, index, source)
        }
        // 予測に無い後続語も差し込む（左文脈で使った語は辞書に無くても使いたい語）。
        nextByText.values.forEachIndexed { i, entry ->
            if (entry.output in best) return@forEachIndexed
            var score = NEXT_WORD_BASE + NEXT_WORD_WEIGHT * NextWordPolicy.rankScore(entry, now)
            val expr = expressionBank?.feature(entry.output, now) ?: 0.0
            score += EXPRESSION_WEIGHT * expr
            val penalty = fragmentPenalty(entry.output, expr)
            score -= penalty
            score += completionBonus(input.length, entry.reading.length, penalty)
            offer(toCandidate(entry), score, predictions.size + i, Source.OTHER)
        }

        val ranked = best.values
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.order })
        // 包含連鎖は最良の1件だけ（断片の連なりで予測行を埋めない）。
        // ユーザー辞書の明示登録は落とさない。
        val candidates = PredictionQuality.collapseContained(
            ranked,
            textOf = { textOf(it.candidate) },
            exempt = { it.source == Source.USER_DICTIONARY },
        ).map { it.candidate }
        return Result(candidates, nextByText)
    }

    private fun sourceBonus(source: Source): Double = when (source) {
        Source.HISTORY -> HISTORY_BONUS
        Source.USER_DICTIONARY -> USER_DICTIONARY_BONUS
        Source.ENGINE -> 0.0
        Source.OTHER -> -0.3
    }

    /** 断片罰。相手表記の一致（feature 0..1）が強いほど緩める。 */
    private fun fragmentPenalty(text: String, expressionFeature: Double): Double =
        PredictionQuality.fragmentPenalty(text) *
            (1.0 - FRAGMENT_EXPRESSION_RELIEF * expressionFeature.coerceIn(0.0, 1.0))

    private fun nextWordBonus(entry: NextWordEntity, now: Long): Double =
        NEXT_WORD_BASE + NEXT_WORD_WEIGHT * NextWordPolicy.rankScore(entry, now)

    private fun completionBonus(inputLength: Int, readingLength: Int, penalty: Double): Double {
        if (inputLength <= 0) return 0.0
        val rest = readingLength - inputLength
        return when {
            rest <= 0 -> -EXACT_READING_PENALTY
            // 連鎖員・句には長さのボーナスを付けない（長い途中形が短い完結形に勝たない）。
            penalty >= PredictionQuality.CHAIN_MIN_PENALTY -> 0.0
            else -> COMPLETION_PER_CHAR * minOf(rest, COMPLETION_MAX_CHARS)
        }
    }
}
