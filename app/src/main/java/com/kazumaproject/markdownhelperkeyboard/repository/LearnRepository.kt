package com.kazumaproject.markdownhelperkeyboard.repository

import android.database.sqlite.SQLiteConstraintException
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.learning.LearningEligibilityPolicy
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy
import com.kazumaproject.markdownhelperkeyboard.learning.model.LearnResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LearnRepository @Inject constructor(
    private val learnDao: LearnDao
) {

    suspend fun editEntry(id: Int, input: String, output: String, score: Int) {
        check(learnDao.editEntry(id, input, output, score) == 1)
        invalidateConversionSnapshot()
    }

    suspend fun deleteById(id: Int) {
        learnDao.deleteById(id)
        invalidateConversionSnapshot()
    }

    suspend fun insertStrict(entry: LearnEntity) {
        learnDao.insertStrict(entry)
        invalidateConversionSnapshot()
    }
    @Volatile
    private var conversionSnapshot: Map<Char, List<LearnEntity>> = emptyMap()
    @Volatile
    var conversionRevision: Long = 0
        private set
    private val conversionSnapshotMutex = Mutex()

    /**
     * ラティス用の束（h1213 N4）: 時間なしの行（手で登録した語・取り込み、lastUsedAt <= 0）だけ。確定履歴の後段が有効なとき
     * ラティスは時間つきの行を捨てるので、その束と版 [latticeRevision] は時間なしの行が変わったときだけ作り直す。
     */
    @Volatile
    private var latticeSnapshot: Map<Char, List<LearnEntity>> = emptyMap()
    @Volatile
    var latticeRevision: Long = 0
        private set
    private val latticeSnapshotMutex = Mutex()

    suspend fun insertLearnedData(learnData: LearnEntity) {
        learnDao.insert(learnData)
        invalidateConversionSnapshot()
    }

    suspend fun insertAll(learnDataList: List<LearnEntity>) {
        learnDao.insertAll(learnDataList)
        invalidateConversionSnapshot()
    }

    suspend fun findLearnDataByInput(input: String): List<LearnResult>? =
        learnDao.findByInput(input)?.sortedBy { it.score }

    suspend fun findLearnDataByInputAndOutput(input: String, output: String): LearnEntity? =
        learnDao.findByInputAndOutput(input, output)

    suspend fun existsDuplicateForUpdate(input: String, output: String, excludeId: Int): Boolean =
        learnDao.existsDuplicateForUpdate(input, output, excludeId)

    suspend fun upsertLearnedData(
        learnData: LearnEntity,
        allowJapaneseWithSymbolsAndNumbers: Boolean = true,
    ) = upsertLearnedDataBatch(
        learnDataList = listOf(learnData),
        allowJapaneseWithSymbolsAndNumbers = allowJapaneseWithSymbolsAndNumbers,
    )

    suspend fun upsertLearnedDataBatch(
        learnDataList: List<LearnEntity>,
        allowJapaneseWithSymbolsAndNumbers: Boolean,
    ) {
        val eligibleEntries = learnDataList.filter { entry ->
            LearningEligibilityPolicy.isEligible(
                input = entry.input,
                output = entry.out,
                allowJapaneseWithSymbolsAndNumbers = allowJapaneseWithSymbolsAndNumbers,
            )
        }
        if (eligibleEntries.isEmpty()) return
        learnDao.upsertLearningEntries(eligibleEntries)
        invalidateConversionSnapshot()
    }

    /** [upsertLearnedDataBatch] と同じ。書く前の行を返す（確定直後の後退で [revertLearnedData] に渡す）。 */
    suspend fun upsertLearnedDataBatchReturningPrevious(
        learnDataList: List<LearnEntity>,
        allowJapaneseWithSymbolsAndNumbers: Boolean,
    ): List<Pair<LearnEntity, LearnEntity?>> {
        val eligibleEntries = learnDataList.filter { entry ->
            LearningEligibilityPolicy.isEligible(
                input = entry.input,
                output = entry.out,
                allowJapaneseWithSymbolsAndNumbers = allowJapaneseWithSymbolsAndNumbers,
            )
        }
        if (eligibleEntries.isEmpty()) return emptyList()
        val previous = learnDao.upsertLearningEntriesReturningPrevious(eligibleEntries)
        invalidateConversionSnapshot(untimedChanged = touchesUntimed(previous))
        return previous
    }

    /** 確定した語で既に学習済みのものを「使った」ことにする（書く前の行を返す）。 */
    suspend fun touchExistingReturningPrevious(
        keys: List<Pair<String, String>>,
        timestamp: Long,
    ): List<Pair<LearnEntity, LearnEntity?>> {
        if (keys.isEmpty()) return emptyList()
        val previous = learnDao.touchExistingReturningPrevious(keys, timestamp)
        if (previous.isNotEmpty()) invalidateConversionSnapshot(untimedChanged = touchesUntimed(previous))
        return previous
    }

    /** 上位に出したのに使われなかった学習語を弱める／消す（書く前の行を返す）。 */
    suspend fun applyIgnoredReturningPrevious(
        keys: List<Pair<String, String>>,
        factor: Double,
        now: Long,
    ): List<Pair<LearnEntity, LearnEntity?>> {
        if (keys.isEmpty()) return emptyList()
        val previous = learnDao.applyIgnoredReturningPrevious(keys, factor, now)
        if (previous.isNotEmpty()) invalidateConversionSnapshot(untimedChanged = touchesUntimed(previous))
        return previous
    }

    /** 忘れた行をたまに消す（書き込み [PRUNE_EVERY] 回に 1 回）。 */
    suspend fun pruneExpiredOccasionally(now: Long) {
        if (writesSincePrune.incrementAndGet() < PRUNE_EVERY) return
        writesSincePrune.set(0)
        // deleteExpired は時間つきの行だけを消す（lastUsedAt > 0）
        if (learnDao.deleteExpired(LearningScorePolicy.expiryCutoff(now)) > 0) invalidateConversionSnapshot(untimedChanged = false)
    }

    private val writesSincePrune = AtomicInteger(PRUNE_EVERY)

    /** 確定直後の後退: その確定で書いた学習を書く前に戻す。 */
    suspend fun revertLearnedData(previous: List<Pair<LearnEntity, LearnEntity?>>) {
        if (previous.isEmpty()) return
        learnDao.revertLearningEntries(previous)
        invalidateConversionSnapshot(untimedChanged = touchesUntimed(previous))
    }

    /**
     * Calls the DAO to perform a predictive search for entries starting with the given prefix.
     *
     * @param prefix The prefix to search for.
     * @param limit The maximum number of results.
     * @return A list of matching LearnEntity objects.
     */
    suspend fun predictiveSearchByInput(
        prefix: String,
        limit: Int,
        maxReadingLength: Int = PredictionConfig.MAX_PREDICTION_INPUT_LENGTH,
        now: Long = System.currentTimeMillis(),
    ): List<LearnEntity> {
        if (maxReadingLength <= 0 || limit <= 0) return emptyList()
        val pool = learnDao.predictiveSearchByInput(
            prefix = prefix,
            prefixUpperBound = prefix.upperBound(),
            limit = limit * PREDICTION_POOL_FACTOR,
            maxReadingLength = maxReadingLength,
        ).filter { it.input.length <= maxReadingLength }
        return LearningScorePolicy.rankForPrediction(pool, prefix, now, limit)
    }

    /**
     * Calls the DAO to find entries that are a common prefix of the given search term.
     *
     * @param searchTerm The term to search with.
     * @return A list of matching LearnEntity objects.
     */
    suspend fun findCommonPrefixes(searchTerm: String): List<LearnEntity> {
        val firstCharacter = searchTerm.firstOrNull() ?: return emptyList()
        return getConversionBucket(firstCharacter)
            .asSequence()
            .filter { searchTerm.startsWith(it.input) }
            .toList()
    }

    suspend fun findExactMatchesForConversion(input: String): List<LearnEntity> {
        val firstCharacter = input.firstOrNull() ?: return emptyList()
        return getConversionBucket(firstCharacter)
            .asSequence()
            .filter { it.input == input }
            .toList()
    }

    /** Learned entries whose output continues [outputPrefix]; used for following-word candidates. */
    suspend fun findByOutputPrefix(
        outputPrefix: String,
        limit: Int,
        maxReadingLength: Int = PredictionConfig.MAX_PREDICTION_INPUT_LENGTH,
    ): List<LearnEntity> {
        if (outputPrefix.isEmpty() || limit <= 0) return emptyList()
        return learnDao.findByOutputPrefix(outputPrefix, maxReadingLength, limit)
    }

    fun all(): Flow<List<LearnEntity>> = learnDao.all()

    suspend fun allSuspend(): List<LearnEntity> = learnDao.getAllSuspend()

    suspend fun delete(learnData: LearnEntity) {
        learnDao.delete(learnData)
        invalidateConversionSnapshot()
    }

    suspend fun deleteAll() {
        learnDao.deleteAll()
        invalidateConversionSnapshot()
    }

    suspend fun deleteByInput(input: String): Int {
        return learnDao.deleteByInput(input).also { invalidateConversionSnapshot() }
    }

    suspend fun deleteByInputAndOutput(input: String, output: String): Int {
        return learnDao.deleteByInputAndOutput(input, output)
            .also { invalidateConversionSnapshot() }
    }

    suspend fun update(learnData: LearnEntity) {
        learnDao.updateLearnedData(learnData)
        invalidateConversionSnapshot()
    }

    suspend fun updateSafely(learnData: LearnEntity): LearnUpdateResult {
        return try {
            val id = learnData.id ?: return LearnUpdateResult.Error
            if (existsDuplicateForUpdate(learnData.input, learnData.out, id)) {
                return LearnUpdateResult.Duplicate
            }
            update(learnData)
            LearnUpdateResult.Updated
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteConstraintException) {
            LearnUpdateResult.Duplicate
        } catch (_: Exception) {
            LearnUpdateResult.Error
        }
    }

    private suspend fun getConversionBucket(firstCharacter: Char): List<LearnEntity> {
        conversionSnapshot[firstCharacter]?.let { return it }
        return conversionSnapshotMutex.withLock {
            conversionSnapshot[firstCharacter]?.let { return@withLock it }
            val revision = conversionRevision
            val words = learnDao.findByInputPrefix(
                firstCharacter.toString(),
                firstCharacter.toString().upperBound(),
            )
            publishConversionBucket(revision, firstCharacter, words)
            words
        }
    }

    /**
     * Caches a bucket only when no write happened while it was being read. Without this check a
     * read that started before a delete could store the pre-delete rows after the delete's
     * invalidation, and the deleted entry would keep coming back until the next write.
     */
    private fun publishConversionBucket(
        revisionAtRead: Long,
        firstCharacter: Char,
        words: List<LearnEntity>,
    ) {
        if (revisionAtRead != conversionRevision) return
        conversionSnapshot = conversionSnapshot + (firstCharacter to words)
        // An invalidation can race between the check and the assignment; undo the publish then.
        if (revisionAtRead != conversionRevision) conversionSnapshot = emptyMap()
    }

    /** [untimedChanged] が false なら（時間つきの行だけが変わった）、ラティス用の束は残す。 */
    private fun invalidateConversionSnapshot(untimedChanged: Boolean = true) {
        conversionRevision++
        conversionSnapshot = emptyMap()
        if (untimedChanged || !untimedLatticeBucket) {
            latticeRevision++
            latticeSnapshot = emptyMap()
        }
    }

    private fun LearnEntity.isUntimed(): Boolean = !LearningScorePolicy.isTimed(lastUsedAt)

    /** 書く前と書いた後の行の組で、時間なしの行が変わりうるか（書く前が時間なし、または時間なしの行が新しく入る）。 */
    private fun touchesUntimed(previous: List<Pair<LearnEntity, LearnEntity?>>): Boolean =
        previous.any { (incoming, before) -> if (before != null) before.isUntimed() else incoming.isUntimed() }

    /** ラティス用: [searchTerm] の前方にある時間なしの学習語（[findCommonPrefixes] から時間つきを除いたものと同じ順）。 */
    suspend fun findCommonPrefixesUntimed(searchTerm: String): List<LearnEntity> {
        val firstCharacter = searchTerm.firstOrNull() ?: return emptyList()
        return getLatticeBucket(firstCharacter).filter { searchTerm.startsWith(it.input) }
    }

    /** ラティス用: 読みが [input] と同じ時間なしの学習語。 */
    suspend fun findExactMatchesUntimed(input: String): List<LearnEntity> {
        val firstCharacter = input.firstOrNull() ?: return emptyList()
        return getLatticeBucket(firstCharacter).filter { it.input == input }
    }

    private suspend fun getLatticeBucket(firstCharacter: Char): List<LearnEntity> {
        latticeSnapshot[firstCharacter]?.let { return it }
        return latticeSnapshotMutex.withLock {
            latticeSnapshot[firstCharacter]?.let { return@withLock it }
            val revision = latticeRevision
            val words = learnDao.findByInputPrefix(
                firstCharacter.toString(),
                firstCharacter.toString().upperBound(),
            ).filter { it.isUntimed() }
            if (revision == latticeRevision) {
                latticeSnapshot = latticeSnapshot + (firstCharacter to words)
                if (revision != latticeRevision) latticeSnapshot = emptyMap()
            }
            words
        }
    }

    companion object {
        /**
         * 確定履歴の後段が有効なとき、ラティスは時間なしの行だけの束（[findCommonPrefixesUntimed]）と [latticeRevision] を使う
         * （h1213 N4）。false で従来どおり全部の行の束と [conversionRevision]。
         */
        @JvmStatic
        @Volatile
        var untimedLatticeBucket: Boolean = true
    }
}

private fun String.upperBound(): String = this + '\uFFFF'

private const val PRUNE_EVERY = 50

/** 予測の並べ替えのために多めに読む倍率。 */
private const val PREDICTION_POOL_FACTOR = 4

enum class LearnUpdateResult {
    Updated,
    Duplicate,
    Error,
}
