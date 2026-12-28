package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordPolicy

/**
 * 予測候補の順位付けの土台（2026-12-28）。
 *
 * 従来は辞書前方一致の予測（コスト順・上限4件）に後続語を後付けで混ぜるだけで、
 * 同じ表記の重複（システム辞書・ユーザー辞書・読み訂正など複数源）が残り、
 * 画面に出ている表現や左文脈との一致は順位に効いていなかった。
 * ここでは一つのキー（位置スロット）で全部を比べる:
 *  - 元の順位を基準に、後続語は [NextWordPolicy] と同じ加点で上げる
 *  - 画面表現バンクに一致する候補は最大 [EXPRESSION_BONUS_SLOTS] だけ上げる
 *    （文脈加点の二重計上を避けるため小さく、相手由来は表現バンク側で重み済み）
 *  - 同じ表記は最上位の1件だけ残す（煩雑さ対策）
 * 予測に無い後続語の差し込みもここで行う。純ロジックで単体テスト可能。
 */
object PredictionRanker {
    const val EXPRESSION_BONUS_SLOTS = 1.5

    data class Result<T>(val candidates: List<T>, val backedBy: Map<String, NextWordEntity>)

    fun <T> rank(
        predictions: List<T>,
        textOf: (T) -> String,
        nextWords: List<NextWordEntity>,
        toCandidate: (NextWordEntity) -> T,
        expressionBank: ExpressionBank? = null,
        now: Long = System.currentTimeMillis(),
    ): Result<T> {
        val merged = NextWordPolicy.mergeIntoPredictions(
            predictions = predictions,
            textOf = textOf,
            nextWords = nextWords,
            toCandidate = toCandidate,
            now = now,
        )
        // 重複表記は最上位だけ残す。画面表現の一致は小さい加点で前に寄せる。
        val seen = HashSet<String>()
        val keyed = ArrayList<Pair<T, Double>>()
        merged.candidates.forEachIndexed { index, candidate ->
            val text = textOf(candidate)
            if (!seen.add(text)) return@forEachIndexed
            val expr = expressionBank?.feature(text, now) ?: 0.0
            keyed += candidate to (index - EXPRESSION_BONUS_SLOTS * expr)
        }
        return Result(keyed.sortedBy { it.second }.map { it.first }, merged.backedBy)
    }
}
