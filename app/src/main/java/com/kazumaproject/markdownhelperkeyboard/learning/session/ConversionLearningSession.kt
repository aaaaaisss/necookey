package com.kazumaproject.markdownhelperkeyboard.learning.session

import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy

data class LearningFragment(
    val reading: String,
    val output: String,
    val candidateScore: Int,
    val candidateIndex: Int,
    val leftId: Short? = null,
    val rightId: Short? = null,
    val explicitlySelected: Boolean = false,
    /**
     * True when this fragment is a whole multi-bunsetsu (or unknown-structure) commit that could
     * not be split into bunsetsu. Such fragments are only learned when they are short.
     */
    val unsplitWhole: Boolean = false,
) {
    companion object {
        /**
         * 本家 #1673（LearningFragment.fromCandidate）: 末尾予測（補完）の候補は打った読みだけを消費する。
         * 打った読みに補完後の表記を結んで覚えると、次に同じ読みを打ったとき補完した語尾がもう一度付く。
         * 補完候補（長さ＝打った読み、読みが打った読みの続き）なら補完後の読みを返す。そうでなければ null。
         */
        fun completionReading(reading: String, candidateLength: Int, yomi: String?): String? {
            if (yomi == null || reading.isEmpty()) return null
            return yomi.takeIf {
                candidateLength == reading.length && it.length > reading.length && it.startsWith(reading)
            }
        }
    }
}

/**
 * Collects every committed fragment until the original reading has been fully committed.
 *
 * Learning happens at bunsetsu level: every learnable fragment becomes its own entry. Phrase
 * entries (several fragments joined, including the whole commit) are only written when their
 * reading is at most [MAX_PHRASE_READING_LENGTH] characters, so long sentences never become a
 * single learned word. Phrase entries are also only written while the fragments are a
 * consistent, gap-free prefix of the original reading; otherwise a phrase could pair the full
 * reading with only part of the output.
 */
class ConversionLearningSession {
    private var originalReading: String? = null
    private val fragments = mutableListOf<LearningFragment>()
    private val consumedReading = StringBuilder()
    private var consistent = true

    val isActive: Boolean
        get() = originalReading != null

    fun beginIfNeeded(reading: String) {
        if (originalReading == null && reading.isNotEmpty()) {
            originalReading = reading
        }
    }

    fun record(fragment: LearningFragment) {
        val reading = originalReading ?: return
        if (fragment.reading.isEmpty() || fragment.output.isEmpty()) return
        consumedReading.append(fragment.reading)
        if (!reading.startsWith(consumedReading)) consistent = false
        fragments += fragment
    }

    /** Fragments recorded so far, in commit order (read before [finish], which clears them). */
    fun recordedFragments(): List<LearningFragment> = fragments.toList()

    fun finish(
        learnFirstCandidate: Boolean,
        timestamp: Long = System.currentTimeMillis(),
    ): List<LearnEntity> {
        val reading = originalReading
        val recorded = fragments.toList()
        cancel()
        if (reading.isNullOrEmpty() || recorded.isEmpty()) return emptyList()

        val isConsistent = consistent && recorded.joinToString(separator = "") { it.reading } == reading

        val learnable = recorded.filter {
            (learnFirstCandidate || it.explicitlySelected || it.candidateIndex != 0) &&
                (!it.unsplitWhole || it.reading.length <= MAX_PHRASE_READING_LENGTH) &&
                !(it.isUnconvertedKana() && !it.explicitlySelected && it.candidateIndex == 0)
        }
        if (learnable.isEmpty()) return emptyList()

        val segmentEntries = learnable.flatMap { fragment ->
            val entry = fragment.toEntity(timestamp = timestamp, isPhrase = false)
            // 文節の語幹（革に → 革）も覚える（2026-12-09）。文節ごとの学習は助詞まで含めて覚えるので、かわに→革に を直しても
            // かわを は 川を のままだった。語幹が漢字・カタカナだけの名詞で、後ろが助詞だけのときに限る。
            val stem = if (stemLearning) LearnedStem.of(fragment.reading, fragment.output) else null
            if (stem == null) listOf(entry) else listOf(
                entry,
                entry.copy(input = stem.first, out = stem.second, rightId = fragment.leftId),
            )
        }
        if (!isConsistent) return segmentEntries.distinctBy { it.input to it.out }

        val cumulativePhraseEntries = recorded.indices.drop(1).mapNotNull { lastIndex ->
            val phraseFragments = recorded.take(lastIndex + 1)
            val phraseReading = phraseFragments.joinToString(separator = "") { it.reading }
            if (phraseReading.length > MAX_PHRASE_READING_LENGTH) return@mapNotNull null
            if (phraseFragments.size > maxPhraseBunsetsu) return@mapNotNull null
            val containsLearnableSelection = phraseFragments.any {
                learnFirstCandidate || it.explicitlySelected || it.candidateIndex != 0
            }
            if (!containsLearnableSelection) return@mapNotNull null
            if (phraseFragments.all { it.isUnconvertedKana() && !it.explicitlySelected && it.candidateIndex == 0 }) return@mapNotNull null
            LearnEntity(
                input = phraseReading,
                out = phraseFragments.joinToString(separator = "") { it.output },
                score = phraseScore(phraseFragments),
                leftId = phraseFragments.first().leftId,
                rightId = phraseFragments.last().rightId,
                usageCount = 1,
                lastUsedAt = timestamp,
                isPhrase = true,
            )
        }
        val completeEntry = if (
            reading.length <= MAX_PHRASE_READING_LENGTH && recorded.size <= maxPhraseBunsetsu &&
            !recorded.all { it.isUnconvertedKana() && !it.explicitlySelected && it.candidateIndex == 0 }
        ) {
            LearnEntity(
                input = reading,
                out = recorded.joinToString(separator = "") { it.output },
                score = phraseScore(recorded),
                leftId = recorded.firstOrNull()?.leftId,
                rightId = recorded.lastOrNull()?.rightId,
                usageCount = 1,
                lastUsedAt = timestamp,
                isPhrase = recorded.size > 1 || reading != recorded.first().reading,
            )
        } else {
            null
        }

        return (segmentEntries + cumulativePhraseEntries + listOfNotNull(completeEntry))
            .distinctBy { it.input to it.out }
    }

    fun cancel() {
        originalReading = null
        fragments.clear()
        consumedReading.setLength(0)
        consistent = true
    }

    /** 変換しなかったひらがな（読みと表記が同じ）。本家 #1466: 先頭のまま確定したものは自動では覚えない。 */
    private fun LearningFragment.isUnconvertedKana(): Boolean =
        output == reading && reading.all { it in '\u3041'..'\u3096' || it == 'ー' }

    private fun LearningFragment.toEntity(timestamp: Long, isPhrase: Boolean) = LearnEntity(
        input = reading,
        out = output,
        score = LearningScorePolicy.initial(candidateScore, candidateIndex),
        leftId = leftId,
        rightId = rightId,
        usageCount = 1,
        lastUsedAt = timestamp,
        isPhrase = isPhrase,
    )

    private fun phraseScore(fragments: List<LearningFragment>): Int =
        LearningScorePolicy.phrase(
            fragments.map {
                LearningScorePolicy.initial(it.candidateScore, it.candidateIndex)
            }
        )

    companion object {
        /** 文節の語幹も覚えるか（[LearnedStem]）。評価で従来と比べるための切り替え。 */
        @Volatile
        @JvmStatic
        var stemLearning: Boolean = true

        /**
         * 句・文全体として覚える文節数の上限（本家 #1466 は 3 文節・16 字）。評価で比べるための切り替え（[Int.MAX_VALUE] = 上限なし）。
         */
        @Volatile
        @JvmStatic
        var maxPhraseBunsetsu: Int = 3

        /** Longest reading learned as one multi-bunsetsu phrase / whole commit. */
        const val MAX_PHRASE_READING_LENGTH = 12
    }
}
