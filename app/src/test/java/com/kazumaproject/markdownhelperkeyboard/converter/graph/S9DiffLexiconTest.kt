package com.kazumaproject.markdownhelperkeyboard.converter.graph

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** S9DiffLexicon（主辞書）: 合成 KKL2 の二分探索・前方一致・接続行列・コスト上限・壊れた辞書の拒否・未読み込み状態・差分辺の罰。 */
class S9DiffLexiconTest {
    @After
    fun tearDown() {
        S9DiffLexicon.installForTest(null)
        S9DiffLexicon.installTupleHashesForTest(null)
    }

    /** 読み（ソート済み）→ 辺（表記, l, r, cost）の合成 KKL2。接続行列は 2672² のゼロ埋め（conn16）。 */
    private fun buildKkl2(
        data: List<Pair<String, List<Triple<String, Int, Int>>>>,
        ver: Int = 1,
        nconn: Int = 2672,
        connValues: Map<Pair<Int, Int>, Int> = emptyMap(),
    ): ByteBuffer {
        val readings = data.map { it.first }
        val entries = data.flatMap { it.second }
        val readingBlob = readings.joinToString("")
        val surfaceBlob = entries.joinToString("") { it.first }
        fun align(off: Int) = (off + 7) and 7.inv()
        var off = align(4 + 13 * 4 + 16)
        off += nconn * nconn * 2
        off = align(off)
        val readingOffsetsAt = off; off += (readings.size + 1) * 4
        off = align(off)
        val entryFirstAt = off; off += (readings.size + 1) * 4
        off = align(off)
        val entriesAt = off; off += entries.size * 16
        off = align(off)
        val readingBlobAt = off; off += readingBlob.length * 2
        off = align(off)
        val surfaceBlobAt = off; off += surfaceBlob.length * 2

        val buf = ByteBuffer.allocate(off).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("KKL2".toByteArray(Charsets.US_ASCII))
        val header = intArrayOf(ver, 1851, 2044, 2046, 16, 12000, 9000, 2500, 0, nconn, 1, readings.size, entries.size)
        header.forEach { buf.putInt(it) }
        buf.putLong(readingBlob.length.toLong())
        buf.putLong(surfaceBlob.length.toLong())

        var rOff = 0
        readings.forEachIndexed { i, r ->
            buf.putInt(readingOffsetsAt + i * 4, rOff)
            rOff += r.length
        }
        buf.putInt(readingOffsetsAt + readings.size * 4, rOff)
        var eFirst = 0
        data.forEachIndexed { i, (_, es) ->
            buf.putInt(entryFirstAt + i * 4, eFirst)
            eFirst += es.size
        }
        buf.putInt(entryFirstAt + readings.size * 4, eFirst)
        var sOff = 0
        entries.forEachIndexed { j, (tango, lid, cost) ->
            val at = entriesAt + j * 16
            buf.putInt(at, sOff)
            buf.putShort(at + 4, tango.length.toShort())
            buf.putShort(at + 6, lid.toShort())
            buf.putShort(at + 8, lid.toShort())
            buf.putInt(at + 12, cost)
            sOff += tango.length
        }
        val connAt = align(4 + 13 * 4 + 16)
        for ((pos, value) in connValues) {
            buf.putShort(connAt + (pos.first * nconn + pos.second) * 2, value.toShort())
        }
        readingBlob.forEachIndexed { i, c -> buf.putShort(readingBlobAt + i * 2, c.code.toShort()) }
        surfaceBlob.forEachIndexed { i, c -> buf.putShort(surfaceBlobAt + i * 2, c.code.toShort()) }
        return buf
    }

    private fun sample(): ByteBuffer = buildKkl2(
        listOf(
            "あい" to listOf(Triple("愛", 1851, 4000), Triple("相", 1851, 5000)),
            "あいす" to listOf(Triple("アイス", 1851, 6000)),
            "かんじ" to listOf(Triple("漢字", 1851, 4500), Triple("幹事", 1851, 32000)),
        )
    )

    @Test
    fun binarySearchFindsEntriesAndFiltersHighCost() {
        val lex = S9DiffLexicon.Kkl2.parse(sample())!!
        assertEquals(listOf("愛", "相"), lex.entriesFor("あい").map { it.tango })
        assertEquals(4000, lex.entriesFor("あい")[0].cost)
        assertEquals(1851.toShort(), lex.entriesFor("あい")[0].l)
        // cost >= 32000 は入れない
        assertEquals(listOf("漢字"), lex.entriesFor("かんじ").map { it.tango })
        assertTrue(lex.entriesFor("あ").isEmpty())
        assertTrue(lex.entriesFor("あいすくりーむ").isEmpty())
        assertTrue(lex.entriesFor("ん").isEmpty())
    }

    @Test
    fun atReturnsAllReadingLengthsFromPosition() {
        S9DiffLexicon.installForTest(S9DiffLexicon.Kkl2.parse(sample()))
        val hits = S9DiffLexicon.at("あいすをたべる", 0)
        assertEquals(
            listOf(2 to "愛", 2 to "相", 3 to "アイス"),
            hits.map { it.yomiLength to it.entry.tango },
        )
        // 非かな位置・オフでは空
        assertTrue(S9DiffLexicon.at("漢字かんじ", 0).isEmpty())
        S9DiffLexicon.installForTest(null)
        assertTrue(S9DiffLexicon.at("あいす", 0).isEmpty())
    }

    @Test
    fun connectionMatrixComesFromKkl2() {
        val lex = S9DiffLexicon.Kkl2.parse(
            buildKkl2(
                listOf("あい" to listOf(Triple("愛", 1851, 4000))),
                connValues = mapOf((0 to 1851) to 1234, (1851 to 0) to 567, (2671 to 2671) to 15281),
            ),
        )!!
        val matrix = lex.connectionMatrix
        assertEquals(2672, matrix.matrixSize)
        assertEquals(2672 * 2672, matrix.entryCount)
        assertEquals(1234, matrix.cost(0, 1851))
        assertEquals(567, matrix.cost(1851, 0))
        assertEquals(15281, matrix.cost(2671, 2671))
        assertEquals(0, matrix.cost(10, 20))
        // 範囲外は落とさず 0
        assertEquals(0, matrix.cost(-1, 0))
        assertEquals(0, matrix.cost(0, 9999))
    }

    @Test
    fun prefixEntriesFindsLongerReadingsOnly() {
        S9DiffLexicon.installForTest(S9DiffLexicon.Kkl2.parse(sample()))
        val hits = S9DiffLexicon.prefixEntries("あい", maxReadingLength = 5)
        assertEquals(listOf("あいす" to "アイス"), hits.map { it.first to it.second.tango })
        assertEquals(
            listOf("かんじ" to "漢字"),
            S9DiffLexicon.prefixEntries("かん", maxReadingLength = 5).map { it.first to it.second.tango },
        )
        assertTrue(S9DiffLexicon.prefixEntries("さ", maxReadingLength = 5).isEmpty())
        assertTrue(S9DiffLexicon.prefixEntries("あい", maxReadingLength = 2).isEmpty())
        assertEquals(listOf("愛", "相"), S9DiffLexicon.entriesFor("あい").map { it.tango })
    }

    @Test
    fun missingOrInvalidLexiconDoesNotCrashAndUsesDummyMatrix() {
        val missing = java.io.File.createTempFile("s9-missing", ".bin").apply { delete() }
        S9DiffLexicon.refresh(missing)
        assertEquals(S9DiffLexicon.Status.MISSING, S9DiffLexicon.status)
        assertTrue(!S9DiffLexicon.isReady)
        assertTrue(S9DiffLexicon.at("あいす", 0).isEmpty())
        assertEquals(2672, S9DiffLexicon.connectionMatrixOrDummy().matrixSize)
        assertEquals(0, S9DiffLexicon.connectionMatrixOrDummy().cost(0, 1851))

        val invalid = java.io.File.createTempFile("s9-invalid", ".bin").apply {
            writeBytes(ByteArray(1024))
            deleteOnExit()
        }
        S9DiffLexicon.refresh(invalid)
        assertEquals(S9DiffLexicon.Status.INVALID, S9DiffLexicon.status)
        assertTrue(!S9DiffLexicon.isReady)
    }

    /** ハッシュ集合アセット（NKSH）の合成。生成側 build.gradle と同じ形式。 */
    private fun buildTupleHashes(hashes: List<Int>): ByteBuffer {
        val sorted = hashes.sorted()
        val buf = ByteBuffer.allocate(12 + sorted.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("NKSH".toByteArray(Charsets.US_ASCII))
        buf.putInt(1)
        buf.putInt(sorted.size)
        sorted.forEach { buf.putInt(it) }
        buf.flip()
        return buf
    }

    @Test
    fun tupleHashMatchesBuildGeneratorVector() {
        // build.gradle の SystemTupleHashGen.tupleHash と同一計算であることの既知ベクトル。
        assertEquals(1867641070, S9DiffLexicon.tupleHash("あい", "愛", 1851, 1851, 4000))
        assertEquals(956655080, S9DiffLexicon.tupleHash("かんじ", "漢字", 1851, 1851, 4500))
        assertEquals(-1641297504, S9DiffLexicon.tupleHash("あいす", "アイス", 1851, 1851, 6000))
        // タプルのどの要素が違っても別ハッシュ（所属判定がタプル全体であること）。
        val base = S9DiffLexicon.tupleHash("あい", "愛", 1851, 1851, 4000)
        assertTrue(base != S9DiffLexicon.tupleHash("あい", "相", 1851, 1851, 4000))
        assertTrue(base != S9DiffLexicon.tupleHash("あい", "愛", 1852, 1851, 4000))
        assertTrue(base != S9DiffLexicon.tupleHash("あい", "愛", 1851, 1851, 4001))
    }

    @Test
    fun diffPenaltyOnlyForTuplesMissingFromOldSystemDictionary() {
        // 旧辞書にあるタプルだけを入れた集合。
        val hashes = S9DiffLexicon.TupleHashSet.parse(
            buildTupleHashes(
                listOf(
                    S9DiffLexicon.tupleHash("あい", "愛", 1851, 1851, 4000),
                    S9DiffLexicon.tupleHash("かんじ", "漢字", 1851, 1851, 4500),
                ),
            ),
        )!!
        assertEquals(2, hashes.count)
        S9DiffLexicon.installTupleHashesForTest(hashes)
        // 旧辞書にある辺は罰なし。
        assertEquals(0, S9DiffLexicon.penaltyFor("あい", "愛", 1851, 1851, 4000))
        assertEquals(0, S9DiffLexicon.penaltyFor("かんじ", "漢字", 1851, 1851, 4500))
        // 差分辺（旧辞書に無いタプル）だけ罰 500。コスト違いも別タプルとして罰が付く。
        assertEquals(500, S9DiffLexicon.penaltyFor("あい", "相", 1851, 1851, 5000))
        assertEquals(500, S9DiffLexicon.penaltyFor("あい", "愛", 1851, 1851, 4001))
        assertEquals(S9DiffLexicon.DIFF_PENALTY, S9DiffLexicon.penaltyFor("あいす", "アイス", 1851, 1851, 6000))
    }

    @Test
    fun diffPenaltyFallsBackToAllEdgesWithoutHashSet() {
        // ハッシュ集合が読めていない場合は全辺に罰（影では一律 500 の方が罰なしより良い）。
        S9DiffLexicon.installTupleHashesForTest(null)
        assertEquals(500, S9DiffLexicon.penaltyFor("あい", "愛", 1851, 1851, 4000))
    }

    @Test
    fun rejectsBrokenTupleHashAsset() {
        assertNull(S9DiffLexicon.TupleHashSet.parse(ByteBuffer.allocate(8)))
        val badMagic = buildTupleHashes(listOf(1, 2, 3)).apply { put(0, 'X'.code.toByte()) }
        assertNull(S9DiffLexicon.TupleHashSet.parse(badMagic))
        val truncated = ByteBuffer.wrap(ByteArray(12 + 4)).order(ByteOrder.LITTLE_ENDIAN)
        truncated.put("NKSH".toByteArray(Charsets.US_ASCII))
        truncated.putInt(1)
        truncated.putInt(100)
        truncated.flip()
        assertNull(S9DiffLexicon.TupleHashSet.parse(truncated))
        // 二分探索の端（最小・最大・不在）。
        val hashes = S9DiffLexicon.TupleHashSet.parse(buildTupleHashes(listOf(-5, 0, 7, 100)))!!
        assertTrue(hashes.contains(-5))
        assertTrue(hashes.contains(100))
        assertTrue(!hashes.contains(6))
        assertTrue(!hashes.contains(-6))
    }

    @Test
    fun rejectsBrokenOrMismatchedLex() {
        assertNull(S9DiffLexicon.Kkl2.parse(ByteBuffer.allocate(16)))
        assertNull(S9DiffLexicon.Kkl2.parse(buildKkl2(listOf("あい" to listOf(Triple("愛", 1851, 4000))), ver = 2)))
        // 品詞 ID 数が古典と合わない辞書は受けない
        assertNull(S9DiffLexicon.Kkl2.parse(buildKkl2(listOf("あい" to listOf(Triple("愛", 1851, 4000))), nconn = 100)))
        val bytes = ByteArray(sample().capacity() - 4)
        sample().apply { position(0) }.get(bytes)
        assertNull(S9DiffLexicon.Kkl2.parse(ByteBuffer.wrap(bytes)))
    }
}
