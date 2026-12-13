package com.kazumaproject.markdownhelperkeyboard.converter.sumirelm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * 表をアセットから直接読む道（2026-12-13）の JVM 版: 表の全ファイルを 1 つのファイルに詰め（APK の無圧縮エントリと同じく、
 * 各ファイルは途中の位置から始まる）、IMEService の AssetTableSource と同じく「位置と長さで map」する読み口で読み、
 * ディレクトリから読んだものと点が 1 ビットも違わないこと。表は NK_RERANK_DIR（無ければ飛ばす）。
 */
class TableSourceTest {
    /** [dir] の全ファイルを [pack] に 7 バイトずつずらして詰め、名前 → (位置, 長さ) で読む。 */
    private class PackedSource(private val pack: File, private val entries: Map<String, LongArray>, private val prefix: String = "") : TableSource {
        override fun isFile(name: String) = entries.containsKey(prefix + name)
        override fun open(name: String): InputStream = ByteArrayInputStream(map(name).let { b -> ByteArray(b.remaining()).also { b.get(it) } })
        override fun map(name: String): ByteBuffer {
            val (pos, len) = entries.getValue(prefix + name).let { it[0] to it[1] }
            return RandomAccessFile(pack, "r").use { raf -> raf.channel.map(FileChannel.MapMode.READ_ONLY, pos, len) }.order(ByteOrder.LITTLE_ENDIAN)
        }
        override fun sub(name: String): TableSource = PackedSource(pack, entries, "$prefix$name/")
    }

    @Test
    fun offsetMappedTableScoresLikeTheDirectory() {
        val env = System.getenv("NK_RERANK_DIR")?.takeIf { it.isNotBlank() }?.let { File(it) }
        assumeTrue(env != null && env.isDirectory)
        val dir: File = env!!
        val pack = File("build/tablesource-test/pack.bin").also { it.parentFile.mkdirs() }
        val entries = HashMap<String, LongArray>()
        RandomAccessFile(pack, "rw").use { out ->
            out.setLength(0)
            dir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
                out.write(ByteArray(7))
                val pos = out.filePointer
                out.write(f.readBytes())
                entries[f.relativeTo(dir).invariantSeparatorsPath] = longArrayOf(pos, f.length())
            }
        }
        val a = CandidateRerankers.load(dir)
        val b = CandidateRerankers.load(PackedSource(pack, entries))
        assertNotNull(a); assertNotNull(b)
        fun inp(s: String, cost: Int, rank: Int, toks: List<String>, rd: List<String>) = SumireLmReranker.Input(s, cost, rank, toks.size, 0, toks, rd)
        val cases = listOf(
            "" to listOf(
                inp("昨日ChatGPTに聞いた", 34158, 0, listOf("昨日", "ChatGPT", "に", "聞い", "た"), listOf("きのう", "ちゃっとじーぴーてぃー", "に", "きい", "た")),
                inp("機能ChatGPTに聞いた", 33005, 1, listOf("機能", "ChatGPT", "に", "聞い", "た"), listOf("きのう", "ちゃっとじーぴーてぃー", "に", "きい", "た")),
            ),
            "駅まで歩いて" to listOf(
                inp("橋の端を歩く", 9000, 0, listOf("橋", "の", "端", "を", "歩く"), listOf("はし", "の", "はし", "を", "あるく")),
                inp("橋の橋を歩く", 8800, 1, listOf("橋", "の", "橋", "を", "歩く"), listOf("はし", "の", "はし", "を", "あるく")),
                inp("箸の端を歩く", 9500, 2, listOf("箸", "の", "端", "を", "歩く"), listOf("はし", "の", "はし", "を", "あるく")),
            ),
        )
        for ((ctx, c) in cases) {
            val sa = a!!.score(ctx, c)
            val sb = b!!.score(ctx, c)
            assertTrue(sa.all { !it.isNaN() })
            assertArrayEquals(sa.map { it.toRawBits() }.toLongArray(), sb.map { it.toRawBits() }.toLongArray())
        }
        pack.delete()
    }
}
