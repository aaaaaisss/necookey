package com.kazumaproject.markdownhelperkeyboard.converter.graph

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** S9DiffLexicon: 合成 KKL2 の二分探索・コスト上限・壊れた辞書の拒否・既定オフ。 */
class S9DiffLexiconTest {
    @After
    fun tearDown() {
        S9DiffLexicon.installForTest(null)
    }

    /** 読み（ソート済み）→ 辺（表記, l, r, cost）の合成 KKL2。接続行列は 2672² のゼロ埋め（conn16）。 */
    private fun buildKkl2(
        data: List<Pair<String, List<Triple<String, Int, Int>>>>,
        ver: Int = 1,
        nconn: Int = 2672,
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
