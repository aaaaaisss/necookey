package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy
import com.kazumaproject.markdownhelperkeyboard.learning.model.LearnResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test

/**
 * h1213 N4: ラティス用の束（時間なしの行だけ）は、全部の束から時間つきを除いたものと同じで、時間つきの行だけの書き込みでは版が変わらない。
 * DAO はメモリ上の偽物（Robolectric の native runtime が Linux aarch64 で動かないため）。書き込みの既定メソッド
 * （upsert・touch・applyIgnored・revert）は LearnDao のものをそのまま使う。
 */
class LearnLatticeBucketTest {
    private class MemoryLearnDao : LearnDao {
        val rows = ArrayList<LearnEntity>()
        private var nextId = 1
        override suspend fun editEntry(id: Int, input: String, output: String, score: Int): Int = error("unused")
        override suspend fun deleteById(id: Int) { rows.removeAll { it.id == id } }
        override suspend fun insertStrict(entry: LearnEntity) = insert(entry)
        override suspend fun insert(learnData: LearnEntity) {
            if (rows.any { it.input == learnData.input && it.out == learnData.out }) return
            rows += learnData.copy(id = nextId++)
        }
        override suspend fun findByInput(input: String): List<LearnResult>? = error("unused")
        override suspend fun findByInputAndOutput(input: String, output: String): LearnEntity? =
            rows.firstOrNull { it.input == input && it.out == output }
        override suspend fun existsDuplicateForUpdate(input: String, output: String, excludeId: Int): Boolean = error("unused")
        override fun all(): Flow<List<LearnEntity>> = error("unused")
        override suspend fun getAllSuspend(): List<LearnEntity> = rows.toList()
        override suspend fun insertAll(learnDataList: List<LearnEntity>) { learnDataList.forEach { insert(it) } }
        override suspend fun predictiveSearchByInput(prefix: String, prefixUpperBound: String, limit: Int, maxReadingLength: Int): List<LearnEntity> = error("unused")
        override suspend fun findCommonPrefixes(searchTerm: String): List<LearnEntity> = error("unused")
        override suspend fun findByInputPrefix(prefix: String, prefixUpperBound: String): List<LearnEntity> =
            rows.filter { it.input >= prefix && it.input < prefixUpperBound }.sortedByDescending { it.input.length }
        override suspend fun updateLearnedData(learnData: LearnEntity) {
            val i = rows.indexOfFirst { it.id == learnData.id }
            if (i >= 0) rows[i] = learnData
        }
        override suspend fun deleteExpired(cutoff: Long): Int {
            val n = rows.size
            rows.removeAll { it.lastUsedAt > 0 && it.lastUsedAt < cutoff }
            return n - rows.size
        }
        override suspend fun delete(learnData: LearnEntity) { rows.removeAll { it.id == learnData.id } }
        override suspend fun deleteAll() { rows.clear() }
        override suspend fun deleteByInput(input: String): Int { val n = rows.size; rows.removeAll { it.input == input }; return n - rows.size }
        override suspend fun findByOutputPrefix(outputPrefix: String, maxReadingLength: Int, limit: Int): List<LearnEntity> = error("unused")
        override suspend fun deleteByInputAndOutput(input: String, output: String): Int {
            val n = rows.size; rows.removeAll { it.input == input && it.out == output }; return n - rows.size
        }
    }

    private lateinit var repo: LearnRepository

    @Before
    fun setUp() { repo = LearnRepository(MemoryLearnDao()) }

    private suspend fun same(term: String) {
        val expected = repo.findCommonPrefixes(term).filter { !LearningScorePolicy.isTimed(it.lastUsedAt) }
        assertEquals(term, expected, repo.findCommonPrefixesUntimed(term))
        val exact = repo.findExactMatchesForConversion(term).filter { !LearningScorePolicy.isTimed(it.lastUsedAt) }
        assertEquals(term, exact, repo.findExactMatchesUntimed(term))
    }

    @Test
    fun untimedBucketMatchesFilteredFullBucketAndIgnoresTimedWrites() = runBlocking {
        val now = 1_800_000_000_000L
        repo.insertAll(
            listOf(
                LearnEntity(input = "かな", out = "仮名"),
                LearnEntity(input = "かな", out = "カナ", lastUsedAt = now - 1000),
                LearnEntity(input = "かなし", out = "悲し"),
                LearnEntity(input = "かなしい", out = "哀しい", lastUsedAt = now - 5000),
                LearnEntity(input = "かなしい", out = "悲しい"),
                LearnEntity(input = "き", out = "木"),
            )
        )
        for (t in listOf("かなしいね", "かな", "かなし", "き", "きょう", "ん")) same(t)
        val rev0 = repo.latticeRevision
        // 時間つきの行だけの学習（新しい行・既存の時間つきの行）→ 版はそのまま、束も同じ
        repo.upsertLearnedDataBatchReturningPrevious(
            listOf(LearnEntity(input = "かなしい", out = "愛しい", lastUsedAt = now), LearnEntity(input = "かな", out = "カナ", lastUsedAt = now)),
            allowJapaneseWithSymbolsAndNumbers = true,
        )
        repo.touchExistingReturningPrevious(listOf("かなしい" to "哀しい"), now)
        repo.applyIgnoredReturningPrevious(listOf("かな" to "カナ"), 0.5, now)
        assertEquals(rev0, repo.latticeRevision)
        for (t in listOf("かなしいね", "かな", "かなし")) same(t)
        // 時間なしの行に触る学習 → 版が上がり、時間つきになった行は束から外れる
        val prev = repo.touchExistingReturningPrevious(listOf("かなし" to "悲し"), now)
        assertNotEquals(rev0, repo.latticeRevision)
        for (t in listOf("かなしいね", "かな", "かなし")) same(t)
        val rev1 = repo.latticeRevision
        // 取り消しで時間なしに戻る → 版が上がる
        repo.revertLearnedData(prev)
        assertNotEquals(rev1, repo.latticeRevision)
        for (t in listOf("かなしいね", "かなし")) same(t)
        // 手での登録・削除は必ず上がる
        val rev2 = repo.latticeRevision
        repo.insertLearnedData(LearnEntity(input = "かなた", out = "彼方"))
        assertNotEquals(rev2, repo.latticeRevision)
        same("かなたへ")
        repo.deleteByInputAndOutput("かな", "仮名")
        same("かなたへ"); same("かな")
        // ノブを切ると全部の書き込みで上がる
        LearnRepository.untimedLatticeBucket = false
        try {
            val rev3 = repo.latticeRevision
            repo.touchExistingReturningPrevious(listOf("かなしい" to "哀しい"), now + 1)
            assertNotEquals(rev3, repo.latticeRevision)
        } finally {
            LearnRepository.untimedLatticeBucket = true
        }
    }
}
