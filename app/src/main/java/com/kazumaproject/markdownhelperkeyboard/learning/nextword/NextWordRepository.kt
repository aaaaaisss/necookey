package com.kazumaproject.markdownhelperkeyboard.learning.nextword

import com.kazumaproject.markdownhelperkeyboard.learning.history.PredictionQuality
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NextWordRepository @Inject constructor(
    private val dao: NextWordDao,
) {
    /** 前回の件数確認からの記録回数（件数上限の確認はたまにだけ）。 */
    private val recordsSincePrune = AtomicInteger(PRUNE_EVERY)

    /** 記録して、書く前の行を返す（確定直後の後退で [revert] に渡す）。 */
    suspend fun record(entries: List<NextWordEntity>): List<Pair<NextWordEntity, NextWordEntity?>> {
        if (entries.isEmpty()) return emptyList()
        val previous = dao.upsertAllReturningPrevious(entries)
        if (recordsSincePrune.incrementAndGet() >= PRUNE_EVERY) {
            recordsSincePrune.set(0)
            dao.deleteExpired(NextWordPolicy.expiryCutoff(System.currentTimeMillis()))
            if (dao.count() > NextWordPolicy.MAX_ENTRIES) dao.pruneOldest(NextWordPolicy.MAX_ENTRIES)
        }
        return previous
    }

    /** 予測の上位に出したのに使われなかった後続語を弱める／消す。書く前の行を返す（[revert] に渡せる）。 */
    suspend fun applyIgnored(entries: List<NextWordEntity>, now: Long): List<Pair<NextWordEntity, NextWordEntity?>> {
        if (entries.isEmpty()) return emptyList()
        return dao.applyIgnoredReturningPrevious(entries, now)
    }

    /** 確定直後の後退: その確定で書いた後続語を書く前に戻す。 */
    suspend fun revert(previous: List<Pair<NextWordEntity, NextWordEntity?>>) {
        if (previous.isEmpty()) return
        dao.revert(previous)
    }

    /** Learned following words for [leftContext] whose reading starts with [readingPrefix]. */
    suspend fun lookup(
        leftContext: String,
        readingPrefix: String,
        limit: Int,
    ): List<NextWordEntity> {
        val contexts = NextWordPolicy.lookupContexts(leftContext)
        if (contexts.isEmpty() || limit <= 0) return emptyList()
        if (readingPrefix.length > NextWordPolicy.MAX_READING_LENGTH) return emptyList()
        // 文脈ごとに回数・新しさの順で多めに取り、回数（減衰つき）＋文脈の長さで並べ替える（消えた語は除く）。
        val pool = pool(contexts, readingPrefix, limit * NextWordPolicy.POOL_FACTOR)
        return NextWordPolicy.rank(pool, System.currentTimeMillis(), limit)
    }

    /** 文脈ごとに [perContextLimit] 件まで（文脈の順につなぐ）。[singleQueryLookup] なら 1 回の SQL で同じ行を引く。 */
    internal suspend fun pool(contexts: List<String>, readingPrefix: String, perContextLimit: Int): List<NextWordEntity> =
        if (singleQueryLookup && contexts.size > 1) {
            dao.findByContextsEachLimited(
                contexts = contexts,
                readingPrefix = readingPrefix,
                readingPrefixUpperBound = readingPrefix + '\uFFFF',
                maxReadingLength = NextWordPolicy.MAX_READING_LENGTH,
                limit = perContextLimit,
            )
        } else {
            contexts.flatMap { context ->
                dao.findByContext(
                    context = context,
                    readingPrefix = readingPrefix,
                    readingPrefixUpperBound = readingPrefix + '\uFFFF',
                    maxReadingLength = NextWordPolicy.MAX_READING_LENGTH,
                    limit = perContextLimit,
                )
            }
        }

    /**
     * 長押しの「学習を消す」: 読み・表記とも包含する後続語までまとめて消す
     * （断片の連なりを一個ずつ消さなくて済むように）。長い形を消したときは短い
     * 連鎖員（「これから」）も一緒に消し、完結した語は残す。
     */
    suspend fun delete(reading: String, output: String): Int {
        val shorterChain = dao.findByReadingAndOutputPrefixOf(reading, output)
            .filter { it.output.length < output.length && PredictionQuality.isChainMember(it.output) }
        var deleted = dao.deleteByReadingAndOutputPrefix(reading, reading + '\uFFFF', output)
        for (entry in shorterChain) {
            entry.id?.let { deleted += dao.deleteById(it) }
        }
        return deleted
    }

    suspend fun deleteAll() = dao.deleteAll()

    suspend fun count(): Int = dao.count()

    /** Most recently used learned following words, for the 辞書 settings viewer. */
    suspend fun recent(limit: Int): List<NextWordEntity> = dao.recent(limit)

    suspend fun deleteById(id: Int): Int = dao.deleteById(id)

    companion object {
        private const val PRUNE_EVERY = 100

        /** 文脈ごとの引き（最大 8 回）を 1 回の SQL にまとめる（h1213 N1、結果は同じ）。false で従来の文脈ごとの引き。 */
        @JvmStatic
        @Volatile
        var singleQueryLookup: Boolean = true
    }
}
