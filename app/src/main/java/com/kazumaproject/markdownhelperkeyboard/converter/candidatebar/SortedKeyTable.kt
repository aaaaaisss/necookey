package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * 並べ替えの小表（[DependencyCue]・[TopicCue]）のフラットな形式 NKT1（2026-12-13）。ヒープに展開せず、mmap した
 * [ByteBuffer] のまま二分探索で引く（端末はアセットを無圧縮で入れて openFd → FileChannel.map、JVM はファイルを map）。
 *
 * 形式（リトルエンディアン）:
 *  - 0: "NKT1"、4: kind（[KIND_DEP] / [KIND_TOPIC]）、8: キーの数 n、12: 1 キーあたりの値のバイト数 w
 *  - 16: キーの UTF-8 の開始位置 int32 × (n + 1)（キー本体の先頭からの相対、最後は本体の長さ）
 *  - キー本体: UTF-8 を符号なしバイトの辞書順に並べて連結（重複なし）
 *  - 値: w バイト × n（キーと同じ順）。[KIND_DEP] は符号つき整数（w = 1/2/4）、[KIND_TOPIC] は INT8 のベクトル。
 */
class SortedKeyTable(buffer: ByteBuffer) {
    private val buf: ByteBuffer = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
    val kind: Int
    val size: Int
    val width: Int
    private val blob: Int
    private val vals: Int

    init {
        require(buf.capacity() >= HEADER && buf.getInt(0) == MAGIC) { "not an NKT1 table" }
        kind = buf.getInt(4); size = buf.getInt(8); width = buf.getInt(12)
        require(size >= 0 && width > 0) { "bad NKT1 header" }
        blob = HEADER + 4 * (size + 1)
        vals = blob + buf.getInt(HEADER + 4 * size)
        require(vals.toLong() + size.toLong() * width == buf.capacity().toLong()) { "bad NKT1 size" }
    }

    private fun start(i: Int) = blob + buf.getInt(HEADER + 4 * i)

    /** キー i と [k] の符号なしバイト比較（[prefixOnly] なら [k] の長さまで）。 */
    private fun compare(i: Int, k: ByteArray, prefixOnly: Boolean = false): Int {
        val s = start(i)
        val len = start(i + 1) - s
        val m = minOf(len, k.size)
        for (j in 0 until m) {
            val a = buf.get(s + j).toInt() and 0xFF
            val b = k[j].toInt() and 0xFF
            if (a != b) return a - b
        }
        return if (prefixOnly && len >= k.size) 0 else len - k.size
    }

    /** [k] 以上の最初のキーの位置（無ければ [size]）。 */
    private fun lowerBound(k: ByteArray): Int {
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compare(mid, k) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** キー [key] の位置、無ければ -1。 */
    fun find(key: String): Int {
        val k = utf8(key) ?: return -1
        val i = lowerBound(k)
        return if (i < size && compare(i, k) == 0) i else -1
    }

    /** [prefix] で始まるキーがあるか。 */
    fun hasPrefix(prefix: String): Boolean {
        val k = utf8(prefix) ?: return false
        val i = lowerBound(k)
        return i < size && compare(i, k, prefixOnly = true) == 0
    }

    /** 位置 [i] の値（符号つき整数、w = 1/2/4）。 */
    fun intValue(i: Int): Int {
        val o = vals + i * width
        return when (width) {
            1 -> buf.get(o).toInt()
            2 -> buf.getShort(o).toInt()
            else -> buf.getInt(o)
        }
    }

    /** 位置 [i] の値の [d] バイト目。 */
    fun byteAt(i: Int, d: Int): Byte = buf.get(vals + i * width + d)

    companion object {
        const val MAGIC = 0x3154_4B4E // "NKT1"（リトルエンディアン）
        const val KIND_DEP = 1
        const val KIND_TOPIC = 2
        private const val HEADER = 16

        /**
         * 文字列の UTF-8。対になっていないサロゲートを含むなら null（その文字列は表のどのキーとも一致しない:
         * 表のキーは UTF-8 から読んだ文字列なので対になっていないサロゲートを含まず、旧 HashMap でも一致しなかった）。
         */
        internal fun utf8(s: String): ByteArray? {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= s.length || !Character.isLowSurrogate(s[i + 1])) return null
                    i += 2
                    continue
                }
                if (Character.isLowSurrogate(c)) return null
                i++
            }
            return s.toByteArray(Charsets.UTF_8)
        }

        private val UNSIGNED = Comparator<ByteArray> { a, b ->
            val m = minOf(a.size, b.size)
            var r = 0
            for (j in 0 until m) {
                r = (a[j].toInt() and 0xFF) - (b[j].toInt() and 0xFF)
                if (r != 0) break
            }
            if (r != 0) r else a.size - b.size
        }

        /** キー → 値（w バイト）から NKT1 のバイト列を作る（キーは重複なし）。 */
        fun build(kind: Int, width: Int, entries: Map<String, ByteArray>): ByteArray {
            val keys = entries.keys.map { k -> (utf8(k) ?: error("unpaired surrogate in key")) to k }.sortedWith { a, b -> UNSIGNED.compare(a.first, b.first) }
            val blobLen = keys.sumOf { it.first.size }
            val out = ByteBuffer.allocate(HEADER + 4 * (keys.size + 1) + blobLen + keys.size * width).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(MAGIC).putInt(kind).putInt(keys.size).putInt(width)
            var o = 0
            for ((b, _) in keys) { out.putInt(o); o += b.size }
            out.putInt(o)
            for ((b, _) in keys) out.put(b)
            for ((_, k) in keys) {
                val v = entries.getValue(k)
                require(v.size == width)
                out.put(v)
            }
            return out.array()
        }

        /** 先頭 4 バイトが NKT1 か。 */
        fun isTable(f: File): Boolean = f.isFile && f.length() >= HEADER && RandomAccessFile(f, "r").use { raf ->
            val b = ByteArray(4); raf.readFully(b); ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int == MAGIC
        }

        /** ファイルを読み取り専用で map する（ヒープに載せない）。 */
        fun map(f: File): ByteBuffer = RandomAccessFile(f, "r").use { raf ->
            if (raf.length() == 0L) ByteBuffer.allocate(0)
            else raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
        }

        /** ストリームを読み切ってヒープの [ByteBuffer] に（テスト・アセットが圧縮されていたときの代わり）。 */
        fun read(input: InputStream): ByteBuffer = ByteBuffer.wrap(input.readBytes())
    }
}
