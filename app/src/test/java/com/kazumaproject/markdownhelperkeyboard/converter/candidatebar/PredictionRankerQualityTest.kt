package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 予測行・後続候補の質フィルタ（文の断片・包含重複を上位に並べない）。 */
class PredictionRankerQualityTest {
    private val now = 1_700_000_000_000L

    @Test
    fun fragmentChainDoesNotFillPredictionRow() {
        // 履歴の途中形の連なりが履歴出典で並んでいても、完結した語が先頭で、
        // 断片は包含重複として消える。辞書の完結した語も残る。
        val r = PredictionRanker.rank(
            predictions = listOf("後続語", "後続語と", "後続語と予測も", "後続語と予測も下手", "後続語彙"),
            textOf = { it },
            nextWords = emptyList(),
            toCandidate = { it.output },
            now = now,
            input = "こうぞくご",
            sourceOf = {
                if (it == "後続語彙") PredictionRanker.Source.ENGINE else PredictionRanker.Source.HISTORY
            },
            readingLengthOf = {
                mapOf(
                    "後続語と" to 6, "後続語と予測も" to 10, "後続語と予測も下手" to 12,
                    "後続語" to 5, "後続語彙" to 6,
                )[it] ?: 5
            },
        )
        assertEquals(listOf("後続語", "後続語彙"), r.candidates)

        // 断片しか履歴に無くても、辞書の完結した語より上には出ない。
        val fragmentOnly = PredictionRanker.rank(
            predictions = listOf("後続語と", "後続語彙"),
            textOf = { it },
            nextWords = emptyList(),
            toCandidate = { it.output },
            now = now,
            input = "こうぞくご",
            sourceOf = {
                if (it == "後続語彙") PredictionRanker.Source.ENGINE else PredictionRanker.Source.HISTORY
            },
            readingLengthOf = { 6 },
        )
        assertEquals("後続語彙", fragmentOnly.candidates[0])
    }

    @Test
    fun kanaHistoryChainCollapsesToShortestChunk() {
        // 履歴の長さ違いの連なりが下段を占拠せず、最短の塊1件だけ残る。
        // 辞書の完結した語も残る（2字入力からの予測）。
        val chain = listOf(
            "これから", "これからしばらくは",
            "これからしばらくは情報収集", "これからしばらくは情報収集して煮詰める",
        )
        val r = PredictionRanker.rank(
            predictions = chain + "これから先",
            textOf = { it },
            nextWords = emptyList(),
            toCandidate = { it.output },
            now = now,
            input = "これ",
            sourceOf = {
                if (it == "これから先") PredictionRanker.Source.ENGINE
                else PredictionRanker.Source.HISTORY
            },
            readingLengthOf = { it.length },
        )
        assertEquals(listOf("これから", "これから先"), r.candidates)
    }

    @Test
    fun strongContextSuccessorAndPartnerNotationStillRankHigh() {
        // 左文脈で繰り返し使った句は、断片らしくても文脈の証拠で上に戻る。
        // その下に完結した語も残る（包含で落とさない）。
        val r = PredictionRanker.rank(
            predictions = listOf("後続語"),
            textOf = { it },
            nextWords = listOf(
                NextWordEntity(
                    context = "この文脈では", reading = "こうぞくごとよそくもへた",
                    output = "後続語と予測も下手", usageCount = 8, lastUsedAt = now,
                ),
            ),
            toCandidate = { it.output },
            now = now,
            input = "こうぞくご",
            sourceOf = { PredictionRanker.Source.HISTORY },
            readingLengthOf = { 5 },
        )
        assertEquals("後続語と予測も下手", r.candidates[0])
        assertTrue("後続語" in r.candidates)

        // 相手がその表記で書いていれば、助詞終わりでも寄せて上に出す。
        val bank = ExpressionBank.fromTexts(listOf("後続語と"), ExpressionSource.PARTNER, now = now)
        val withPartner = PredictionRanker.rank(
            predictions = listOf("後続語彙", "後続語と"),
            textOf = { it },
            nextWords = emptyList(),
            toCandidate = { it.output },
            expressionBank = bank,
            now = now,
            input = "こうぞくご",
            sourceOf = {
                if (it == "後続語と") PredictionRanker.Source.HISTORY else PredictionRanker.Source.ENGINE
            },
            readingLengthOf = { 6 },
        )
        assertEquals("後続語と", withPartner.candidates[0])
    }

    @Test
    fun userDictionaryFragmentIsNotPenalized() {
        // ユーザー辞書は明示登録なので、助詞終わりでも下げない。
        val r = PredictionRanker.rank(
            predictions = listOf("後続語彙", "私の"),
            textOf = { it },
            nextWords = emptyList(),
            toCandidate = { it.output },
            now = now,
            input = "わたし",
            sourceOf = {
                if (it == "私の") PredictionRanker.Source.USER_DICTIONARY else PredictionRanker.Source.ENGINE
            },
            readingLengthOf = { 3 },
        )
        assertEquals("私の", r.candidates[0])

        // 明示登録は包含連鎖の絞り込みでも落とさない。
        val chain = PredictionRanker.rank(
            predictions = listOf("私の名前は", "私の"),
            textOf = { it },
            nextWords = emptyList(),
            toCandidate = { it.output },
            now = now,
            input = "わたし",
            sourceOf = {
                if (it == "私の") PredictionRanker.Source.USER_DICTIONARY
                else PredictionRanker.Source.HISTORY
            },
            readingLengthOf = { 6 },
        )
        assertTrue("私の" in chain.candidates)
    }

    @Test
    fun zeroQuerySuccessorsCollapseFragmentsButKeepBunsetsuChunks() {
        val plan = ZeroQuerySuccessorPolicy.plan(
            leftContext = "変換",
            learned = listOf(
                NextWordEntity(
                    context = "変換", reading = "こうぞくごとよそくもへた", output = "後続語と予測も下手",
                    usageCount = 1, lastUsedAt = now,
                ),
                NextWordEntity(
                    context = "変換", reading = "こうぞくごと", output = "後続語と",
                    usageCount = 3, lastUsedAt = now,
                ),
            ),
            now = now,
        )
        val learned = plan.filter { it.learned }.map { it.surface }
        // 文節の塊「後続語と」は残り、包含する文の断片は並ばない。
        assertEquals(listOf("後続語と"), learned)
    }
}
