package com.kazumaproject.markdownhelperkeyboard.learning.nextword

import androidx.sqlite.db.SupportSQLiteProgram
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement

/**
 * h1213 N1: 文脈ごとの引き（最大 8 回）を 1 回の SQL（UNION ALL）にしても、プールも lookup の結果も同じ。
 * Room の生成コードは使わず、DAO の SQL（@Query の文と findByContextsEachLimited が組む文）を JVM の SQLite で実行する
 * （Robolectric の native runtime は Linux aarch64 で動かないため）。
 */
class NextWordSingleQueryTest {
    private lateinit var db: Connection
    private lateinit var repo: NextWordRepository

    /** NextWordDao.findByContext の @Query と同じ文。 */
    private val findByContextSql = "SELECT * FROM next_word_table WHERE context = ? " +
        "AND reading >= ? AND reading < ? " +
        "AND length(reading) <= ? " +
        "ORDER BY usageCount DESC, lastUsedAt DESC LIMIT ?"

    private fun rows(ps: PreparedStatement): List<NextWordEntity> = ps.executeQuery().use { rs ->
        val out = ArrayList<NextWordEntity>()
        while (rs.next()) out += NextWordEntity(
            context = rs.getString("context"), reading = rs.getString("reading"), output = rs.getString("output"),
            usageCount = rs.getInt("usageCount"), lastUsedAt = rs.getLong("lastUsedAt"), id = rs.getInt("id"),
        )
        out
    }

    private inner class JdbcDao : NextWordDao {
        override suspend fun findRaw(query: SupportSQLiteQuery): List<NextWordEntity> {
            val args = HashMap<Int, Any?>()
            query.bindTo(object : SupportSQLiteProgram {
                override fun bindNull(index: Int) { args[index] = null }
                override fun bindLong(index: Int, value: Long) { args[index] = value }
                override fun bindDouble(index: Int, value: Double) { args[index] = value }
                override fun bindString(index: Int, value: String) { args[index] = value }
                override fun bindBlob(index: Int, value: ByteArray) { args[index] = value }
                override fun clearBindings() { args.clear() }
                override fun close() {}
            })
            return db.prepareStatement(query.sql).use { ps ->
                for ((i, v) in args) ps.setObject(i, v)
                rows(ps)
            }
        }

        override suspend fun findByContext(
            context: String, readingPrefix: String, readingPrefixUpperBound: String, maxReadingLength: Int, limit: Int,
        ): List<NextWordEntity> = db.prepareStatement(findByContextSql).use { ps ->
            ps.setString(1, context); ps.setString(2, readingPrefix); ps.setString(3, readingPrefixUpperBound)
            ps.setInt(4, maxReadingLength); ps.setInt(5, limit)
            rows(ps)
        }

        override suspend fun pruneOldest(keep: Int): Int = error("unused")
        override suspend fun insertEntity(entity: NextWordEntity) = error("unused")
        override suspend fun deleteExpired(cutoff: Long): Int = error("unused")
        override suspend fun find(context: String, reading: String, output: String): NextWordEntity? = error("unused")
        override suspend fun restore(id: Int, usageCount: Int, lastUsedAt: Long): Int = error("unused")
        override suspend fun deleteExact(context: String, reading: String, output: String): Int = error("unused")
        override suspend fun deleteByReadingAndOutput(reading: String, output: String): Int = error("unused")
        override suspend fun deleteByReadingAndOutputPrefix(
            reading: String, readingUpperBound: String, output: String,
        ): Int = error("unused")
        override suspend fun findByReadingAndOutputPrefixOf(reading: String, output: String): List<NextWordEntity> = error("unused")
        override suspend fun deleteAll() = error("unused")
        override suspend fun count(): Int = error("unused")
        override suspend fun recent(limit: Int): List<NextWordEntity> = error("unused")
        override suspend fun deleteById(id: Int): Int = error("unused")
    }

    @Before
    fun setUp() {
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use {
            // Room の next_word_table と同じ列・索引
            it.execute(
                "CREATE TABLE next_word_table (context TEXT NOT NULL, reading TEXT NOT NULL, output TEXT NOT NULL, " +
                    "usageCount INTEGER NOT NULL, lastUsedAt INTEGER NOT NULL, id INTEGER PRIMARY KEY AUTOINCREMENT)"
            )
            it.execute("CREATE INDEX index_next_word_table_context ON next_word_table (context)")
            it.execute("CREATE UNIQUE INDEX index_next_word_table_context_reading_output ON next_word_table (context, reading, output)")
        }
        repo = NextWordRepository(JdbcDao())
    }

    @After
    fun tearDown() {
        NextWordRepository.singleQueryLookup = true
        db.close()
    }

    @Test
    fun singleQueryPoolAndLookupMatchPerContextQueries() = runBlocking {
        val now = System.currentTimeMillis()
        val left = "今日はとても良い天気"
        val contexts = NextWordPolicy.lookupContexts(left)
        assertEquals(8, contexts.size)
        val rnd = java.util.Random(7)
        val readings = listOf("です", "ですね", "でした", "だね", "だった", "かも", "なので", "でしょう", "ですよ", "だ")
        val ins = db.prepareStatement("INSERT OR IGNORE INTO next_word_table (context, reading, output, usageCount, lastUsedAt) VALUES (?,?,?,?,?)")
        // 各文脈に 0〜12 行（同じ回数・同じ時刻の行もわざと作る）、文脈外の行も混ぜる
        val all = ArrayList<Array<Any>>()
        (contexts + listOf("無関係", "天", "気。")).forEachIndexed { ci, c ->
            val k = if (ci == 3) 0 else rnd.nextInt(13)
            repeat(k) { j ->
                val r = readings[rnd.nextInt(readings.size)]
                all += arrayOf(c, r, "$r#$ci#$j", 1 + rnd.nextInt(3), now - (rnd.nextInt(4) * 3_600_000L))
            }
        }
        all.shuffle(rnd)
        for (a in all) { for (i in a.indices) ins.setObject(i + 1, a[i]); ins.executeUpdate() }
        var nonEmpty = 0
        for (prefix in listOf("", "で", "です", "だ", "か", "ん")) {
            for (perLimit in listOf(1, 3, 6, 30)) {
                NextWordRepository.singleQueryLookup = false
                val old = repo.pool(contexts, prefix, perLimit)
                NextWordRepository.singleQueryLookup = true
                val new = repo.pool(contexts, prefix, perLimit)
                assertEquals("pool prefix=$prefix limit=$perLimit", old, new)
                if (old.isNotEmpty()) nonEmpty++
            }
            for (limit in listOf(1, 2, 5, 10)) {
                NextWordRepository.singleQueryLookup = false
                val old = repo.lookup(left, prefix, limit)
                NextWordRepository.singleQueryLookup = true
                val new = repo.lookup(left, prefix, limit)
                assertEquals("lookup prefix=$prefix limit=$limit", old, new)
            }
        }
        assertTrue(nonEmpty > 10)
        // 1 文脈だけのとき
        NextWordRepository.singleQueryLookup = false
        val one = repo.lookup("気", "で", 5)
        NextWordRepository.singleQueryLookup = true
        assertEquals(one, repo.lookup("気", "で", 5))
    }
}
