package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 並べ替えの小表の NKT1（[SortedKeyTable]、2026-12-13）: アセットの .nkt が元の表（app/src/rerank-src/）から作ったものと
 * 1 バイトも違わないこと、旧形式（HashMap に展開）と同じ値を引くこと。
 * NK_WRITE_NKT=1 で元の表からアセットの .nkt を書き直す。NK_RERANK_HEAP=1 で旧形式と mmap のヒープ使用量を測って出す。
 */
class RerankTableFormatTest {
    private val assets = File("src/main/assets")
    private val src = File("src/rerank-src")
    private val depSrc = File(src, "dep_cue/dep_cue.tsv")
    private val depNkt = File(assets, "dep_cue/dep_cue.nkt")
    private val topicSrc = File(src, "topic_vec")
    private val topicNkt = File(assets, "topic_vec/${TopicCue.FILE_NAME}")

    @After
    fun tearDown() { DependencyCue.data = null; TopicCue.data = null; DiscRerank.weights = null }

    private fun buildDep() = depSrc.inputStream().use { DependencyCue.buildTable(it) }
    private fun buildTopic() = File(topicSrc, "words.txt").inputStream().use { w -> File(topicSrc, "vec.i8").inputStream().use { v -> TopicCue.buildTable(w, v)!! } }

    @Test
    fun smallTableRoundTrip() {
        val t = SortedKeyTable(java.nio.ByteBuffer.wrap(SortedKeyTable.build(SortedKeyTable.KIND_DEP, 2,
            mapOf("b" to byteArrayOf(1, 0), "a\tx" to byteArrayOf(-1, -1), "a" to byteArrayOf(0, 1), "é" to byteArrayOf(5, 0)))))
        assertEquals(4, t.size)
        assertEquals(-1, t.intValue(t.find("a\tx")))
        assertEquals(256, t.intValue(t.find("a")))
        assertEquals(5, t.intValue(t.find("é")))
        assertEquals(-1, t.find("c"))
        assertEquals(-1, t.find("\uD800"))
        assertTrue(t.hasPrefix("a\t"))
        assertTrue(!t.hasPrefix("b\t"))
    }

    @Test
    fun assetsMatchSources() {
        assumeTrue(depSrc.isFile && File(topicSrc, "vec.i8").isFile)
        if (System.getenv("NK_WRITE_NKT") == "1") {
            depNkt.writeBytes(buildDep())
            topicNkt.writeBytes(buildTopic())
        }
        assertArrayEquals(buildDep(), depNkt.readBytes())
        assertArrayEquals(buildTopic(), topicNkt.readBytes())
    }

    /** 旧 DependencyCue.load と同じ読み方。 */
    private fun oldDep(): Pair<HashMap<String, Int>, HashSet<String>> {
        val m = HashMap<String, Int>(1 shl 17)
        val nouns = HashSet<String>(1 shl 15)
        depSrc.inputStream().bufferedReader(Charsets.UTF_8).forEachLine { l ->
            if (l.isEmpty() || l[0] == '#') return@forEachLine
            val f = l.split('\t')
            if (f.size < 3) return@forEachLine
            val q = f[2].toIntOrNull() ?: return@forEachLine
            m[f[0] + "\t" + f[1]] = q
            nouns.add(f[0])
        }
        return m to nouns
    }

    /** 旧 TopicCue.load と同じ読み方。 */
    private fun oldTopic(): Pair<HashMap<String, Int>, ByteArray> {
        val ws = File(topicSrc, "words.txt").readLines().filter { it.isNotEmpty() }
        val v = File(topicSrc, "vec.i8").readBytes()
        val idx = HashMap<String, Int>(ws.size * 2)
        ws.forEachIndexed { i, w -> idx[w] = i }
        return idx to v
    }

    @Test
    fun mappedTablesLookUpTheSameValuesAsTheOldMaps() {
        assumeTrue(depSrc.isFile && depNkt.isFile && topicNkt.isFile)
        val (m, nouns) = oldDep()
        DependencyCue.loadFile(depNkt)
        val d = DependencyCue.data!!
        assertEquals(m.size, d.size)
        for ((k, v) in m) assertEquals(k, v, d.ppmi(k))
        for (n in nouns) assertTrue(n, d.isNoun(n))
        // 表に無い語: 用言の語幹・名詞の頭と尻を削ったもの・組の右側
        val probes = HashSet<String>()
        for (k in m.keys) {
            val (a, b) = k.split('\t')
            probes += b; probes += a.dropLast(1); probes += a.drop(1); probes += a + "の"; probes += "$b\t$a"; probes += "$a\t${b}る"
        }
        for (p in probes) {
            assertEquals(p, p in nouns, d.isNoun(p))
            assertEquals(p, m[p], d.ppmi(p))
        }

        val (idx, vec) = oldTopic()
        TopicCue.loadDir(topicNkt.parentFile)
        val t = TopicCue.data!!
        assertEquals(idx.size, t.size)
        for ((w, i) in idx) {
            val r = t.find(w)
            assertTrue(w, r >= 0)
            for (dd in 0 until TopicCue.DIM) assertEquals(w, vec[i * TopicCue.DIM + dd], t.v(r, dd))
        }
        for (w in idx.keys) for (p in listOf(w.dropLast(1), w.drop(1), w + "ー")) assertEquals(p, idx.containsKey(p), t.find(p) >= 0)
    }

    private fun usedHeap(): Long {
        val rt = Runtime.getRuntime()
        repeat(4) { System.gc(); Thread.sleep(150) }
        return rt.totalMemory() - rt.freeMemory()
    }

    @Test
    fun heapUse() {
        assumeTrue(System.getenv("NK_RERANK_HEAP") == "1" && depSrc.isFile && depNkt.isFile && topicNkt.isFile)
        val out = StringBuilder()
        val held = ArrayList<Any?>()
        fun measure(name: String, load: () -> Any?) {
            val before = usedHeap()
            held += load()
            val after = usedHeap()
            out.append("$name\t${(after - before) / 1024} KiB\n")
        }
        measure("old dep_cue (HashMap+HashSet)") { oldDep() }
        measure("old topic_vec (HashMap+ByteArray)") { oldTopic() }
        measure("old disc_rerank (ByteArray)") { File(assets, "disc_rerank/dv.i8").readBytes() }
        measure("new dep_cue (mmap NKT1)") { DependencyCue.loadFile(depNkt); DependencyCue.data }
        measure("new topic_vec (mmap NKT1)") { TopicCue.loadDir(topicNkt.parentFile); TopicCue.data }
        measure("new disc_rerank (mmap)") { DiscRerank.loadDir(File(assets, "disc_rerank")); DiscRerank.weights }
        measure("new all three on heap (no mmap)") {
            listOf(java.nio.ByteBuffer.wrap(depNkt.readBytes()), java.nio.ByteBuffer.wrap(topicNkt.readBytes()), java.nio.ByteBuffer.wrap(File(assets, "disc_rerank/dv.i8").readBytes()))
        }
        out.append("files\tdep_cue.nkt ${depNkt.length()}\ttopic.nkt ${topicNkt.length()}\tdv.i8 ${File(assets, "disc_rerank/dv.i8").length()}\n")
        out.append("held ${held.count { it != null }}\n")
        println(out)
        System.getenv("NK_RERANK_HEAP_OUT")?.let { File(it).writeText(out.toString()) }
    }
}
