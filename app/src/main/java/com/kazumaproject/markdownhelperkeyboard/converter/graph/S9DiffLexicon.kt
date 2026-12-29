package com.kazumaproject.markdownhelperkeyboard.converter.graph

import android.content.Context
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import timber.log.Timber
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * 読み込み済み S9 辞書（KKL2、filesDir/s9/kkc_lex.bin）を古典変換の主辞書にする（2026-12-29、辞書共通化）。
 *
 * 端末 system 辞書は APK に同梱しない。古典ラティスの辞書辺も接続コストも、ここが読み込んだ
 * KKL2 から取る（KKL2 の接続行列は端末 connectionId.dat と全セル一致を実測済み、2672²）。
 * 端末 system 辞書は S9 辞書のほぼ部分集合（99.45% 完全一致）で、影評価
 * （tools/eval_hark/s9dict_classical_shadow.py、big4000 純 Viterbi）では差分辺だけを罰 500 で
 * 足すと exact +27（直し 41 / 壊し 14）だった。共通化後は S9 の辺そのものが system 辺なので
 * 罰は付けない（[PENALTY] = 0。罰 500 は「端末辞書の上に差分を足す」形の数字で、主辞書に
 * 一律に掛けると学習・ユーザー辞書・補助辞書・未知語との相対コストが全部ずれる）。
 *
 * S9 辞書が未読み込み・壊れている・品詞 ID 数が合わない場合は [status] が READY にならず、
 * 辞書辺は出ない。クラッシュはしない: 学習・ユーザー辞書・かな未知語・補助辞書の辺と、
 * 一定コストの接続行列（[connectionMatrixOrDummy]）で変換自体は続く。読み込み導線は
 * 設定「AI のモデルを読み込む」（S9Engine.importFiles）で、状態表示もそちらが出す。
 * 同梱（assets/s9/、-Ps9Bundle）の場合は filesDir へ写される前でも asset を直接 mmap する
 * （無圧縮で入っている場合のみ。圧縮されていたら S9Engine が写した後に拾う）。
 *
 * 読みはひらがな＋「ー」だけ（KKL2 の特殊読み \u0001/\u0002 始まりや記号読みは入れない）、
 * コスト [MAX_COST] 以上（題名型・記号型など）も入れない。
 * 表記→読みの逆引きは KKL2 に無い（表記は読み順に並ぶだけ）が、予測は読みの前方一致
 * （[prefixEntries]、読みがソート済みなので二分探索＋走査）で足りる。
 */
internal object S9DiffLexicon {
    /**
     * 旧「差分辺」スイッチの設定キー。共通化後は主辞書なのでオン/オフの対象ではなく、
     * 設定画面のスイッチも外した。キーは互換のため残す（値は読まない）。
     */
    const val PREF_KEY = "necookey_s9_diff_edges"

    /** 主辞書の辺への罰。共通化後は 0（影評価の差分辺罰 500 は端末辞書併存時の数字）。 */
    const val PENALTY = 0

    /** 影評価で exact 最大だった差分辺の罰（記録用。実行時には使わない）。 */
    const val DIFF_PENALTY_SHADOW = 500

    /** これ以上のコストの辺は入れない（S9 エンジンと同じ上限）。 */
    const val MAX_COST = 32_000

    /** 古典の品詞 ID と一致する KKL2 だけ受ける（2672 = 旧端末辞書・S9 共通）。 */
    const val EXPECTED_CONN = 2672

    // S9Engine.DIR / LEX と同じ（graph から s9 パッケージへ依存させないため複写）。
    private const val S9_DIR = "s9"
    private const val S9_LEX = "kkc_lex.bin"

    enum class Status {
        /** まだ一度も読み込みを試していない。 */
        NOT_CHECKED,

        /** 読み込み済みで古典変換に使える。 */
        READY,

        /** ファイルが無い（設定から読み込む必要がある）。 */
        MISSING,

        /** ファイルはあるが KKL2 として読めない・品詞 ID 数が合わない。 */
        INVALID,
    }

    @Volatile
    var status: Status = Status.NOT_CHECKED
        private set

    /** 辞書辺を出せる状態か（旧「差分辺オン」の置き換え）。 */
    val enabled: Boolean
        get() = lex != null

    val isReady: Boolean
        get() = lex != null

    val entryCount: Int
        get() = lex?.entryCount ?: 0

    @Volatile
    private var lex: Kkl2? = null

    /** 読み込み済みファイルの同定（パス|大きさ|更新時刻）。同じなら mmap し直さない。 */
    @Volatile
    private var loadedKey: String? = null

    data class Entry(val tango: String, val l: Short, val r: Short, val cost: Int)

    data class Hit(val yomiLength: Int, val entry: Entry)

    /** グラフキャッシュの鍵用。辞書の差し替え・読み込みで変わる。 */
    fun stateStamp(): Int = 31 * status.hashCode() + System.identityHashCode(lex)

    /** 設定と読み込み済み辞書を見て状態を更新する。キーボード表示時など、設定から戻るたびに呼ぶ想定。 */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val file = File(File(app.filesDir, S9_DIR), S9_LEX)
        if (file.isFile) {
            refresh(file)
            return
        }
        // 同梱モデルがまだ filesDir へ写されていない場合は asset を直接 mmap する（無圧縮のときだけ）。
        val key = "asset:$S9_DIR/$S9_LEX"
        if (key == loadedKey && lex != null) return
        val bundled = runCatching {
            app.assets.openFd("$S9_DIR/$S9_LEX").use { fd ->
                require(fd.length > 0L) { "bundled S9 lexicon is compressed" }
                java.io.FileInputStream(fd.fileDescriptor).channel.use { channel ->
                    Kkl2.parse(
                        channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length),
                    )
                }
            }
        }.getOrNull()
        synchronized(this) {
            if (bundled != null) {
                lex = bundled
                loadedKey = key
                status = Status.READY
            } else if (loadedKey != key) {
                lex = null
                loadedKey = null
                status = Status.MISSING
            }
        }
        Timber.d("S9DiffLexicon: status=$status entries=${lex?.entryCount}")
    }

    @Synchronized
    fun refresh(lexFile: File) {
        val key = if (lexFile.isFile) {
            "${lexFile.absolutePath}|${lexFile.length()}|${lexFile.lastModified()}"
        } else {
            null
        }
        if (key != null && key == loadedKey) return
        loadedKey = key
        lex = if (key == null) {
            null
        } else {
            runCatching {
                RandomAccessFile(lexFile, "r").use { raf ->
                    val buf = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                    Kkl2.parse(buf)
                }
            }.onFailure { Timber.w(it, "S9DiffLexicon: lex load failed") }.getOrNull()
        }
        status = when {
            lex != null -> Status.READY
            key == null -> Status.MISSING
            else -> Status.INVALID
        }
        Timber.d("S9DiffLexicon: status=$status entries=${lex?.entryCount}")
    }

    /** テスト・評価用に直接入れる（null で外す）。 */
    @Synchronized
    internal fun installForTest(kkl2: Kkl2?) {
        lex = kkl2
        loadedKey = null
        status = if (kkl2 != null) Status.READY else Status.NOT_CHECKED
    }

    private fun isKana(c: Char): Boolean = c in 'ぁ'..'ゖ' || c == 'ー' || c == 'ゔ'

    /** [str] の位置 [i] から始まる辞書辺（読み長つき）。未読み込み・非かなでは空。 */
    fun at(str: String, i: Int): List<Hit> {
        val kkl2 = lex ?: return emptyList()
        if (i >= str.length || !isKana(str[i])) return emptyList()
        val maxLen = minOf(kkl2.maxWord, str.length - i)
        var hits: MutableList<Hit>? = null
        var len = 0
        while (len < maxLen && isKana(str[i + len])) {
            len++
            val entries = kkl2.entriesFor(str.substring(i, i + len))
            if (entries.isNotEmpty()) {
                val list = hits ?: ArrayList<Hit>().also { hits = it }
                for (e in entries) list.add(Hit(len, e))
            }
        }
        return hits ?: emptyList()
    }

    /** 読み [reading] の辞書辺（完全一致）。方言・連用形など語幹引きと、候補の読み引きに使う。 */
    fun entriesFor(reading: String): List<Entry> = lex?.entriesFor(reading) ?: emptyList()

    /**
     * 読みが [prefix] で始まり、長さが [maxReadingLength] 以下の辺（予測用）。
     * 読みはソート済みなので前方一致の範囲だけ走査する。[maxScannedReadings] で走査を打ち切る
     * （1〜2 字の接頭辞で数千読みになるため。予測の並びは呼び出し側がスコアで決める）。
     */
    fun prefixEntries(
        prefix: String,
        maxReadingLength: Int,
        maxScannedReadings: Int = 30_000,
    ): List<Pair<String, Entry>> =
        lex?.prefixEntries(prefix, maxReadingLength, maxScannedReadings) ?: emptyList()

    /** KKL2 内の接続行列（未読み込みなら null）。 */
    fun connectionMatrix(): ConnectionMatrix.CostTable? = lex?.connectionMatrix

    /**
     * 接続コスト表。S9 未読み込み時は一定コストの表を返し、学習・ユーザー辞書・かな未知語だけでも
     * 変換が止まらないようにする（品詞 ID の範囲は旧辞書と同じ 2672）。
     */
    fun connectionMatrixOrDummy(): ConnectionMatrix.CostTable =
        connectionMatrix() ?: DUMMY_MATRIX

    private val DUMMY_MATRIX: ConnectionMatrix.CostTable =
        ConnectionMatrix.constant(EXPECTED_CONN, 0)

    /**
     * KKL2 v1 の読み取り専用ビュー。レイアウトは tools/eval_hark/s9dict_classical_shadow.py の Lex と同じ:
     * magic(4) + i32×13 + i64×2、接続行列、読みオフセット表、辺開始表、辺（16B×nent）、読み blob、表記 blob。
     * 読みは UTF-16 コード単位順にソート済みなので二分探索で引く（mmap のまま、ヒープへ展開しない）。
     */
    internal class Kkl2 private constructor(
        private val buf: ByteBuffer,
        val maxWord: Int,
        val entryCount: Int,
        private val readingCount: Int,
        private val connAt: Int,
        private val conn16: Boolean,
        private val readingOffsetsAt: Int,
        private val entryFirstAt: Int,
        private val entriesAt: Int,
        private val readingBlobAt: Int,
        private val surfaceBlobAt: Int,
    ) {
        private fun u32(at: Int): Int = buf.getInt(at)
        private fun u16(at: Int): Int = buf.getShort(at).toInt() and 0xFFFF

        /** KKL2 内の接続行列をそのまま読む表（旧 connectionId.dat と全セル一致）。 */
        val connectionMatrix: ConnectionMatrix.CostTable = object : ConnectionMatrix.CostTable {
            override val matrixSize: Int = EXPECTED_CONN
            override val entryCount: Int = EXPECTED_CONN * EXPECTED_CONN

            override fun cost(rid: Int, lid: Int): Int {
                if (rid !in 0 until EXPECTED_CONN || lid !in 0 until EXPECTED_CONN) return 0
                val index = rid * EXPECTED_CONN + lid
                return if (conn16) {
                    // conn16 は符号付き i16（実測 0..15281）。旧行列の UInt16 と同じ値。
                    buf.getShort(connAt + index * 2).toInt()
                } else {
                    buf.getInt(connAt + index * 4)
                }
            }
        }

        private fun readingLength(index: Int): Int =
            u32(readingOffsetsAt + (index + 1) * 4) - u32(readingOffsetsAt + index * 4)

        private fun readingChar(index: Int, offset: Int): Char =
            u16(readingBlobAt + (u32(readingOffsetsAt + index * 4) + offset) * 2).toChar()

        private fun readingString(index: Int): String {
            val start = u32(readingOffsetsAt + index * 4)
            val length = readingLength(index)
            return String(CharArray(length) { u16(readingBlobAt + (start + it) * 2).toChar() })
        }

        /** 読み [index] と [reading] の比較（UTF-16 コード単位順）。 */
        private fun compareReading(index: Int, reading: String): Int {
            val length = readingLength(index)
            val n = minOf(length, reading.length)
            for (k in 0 until n) {
                val c = readingChar(index, k).code
                val d = reading[k].code
                if (c != d) return if (c < d) -1 else 1
            }
            return length.compareTo(reading.length)
        }

        /** [reading] 以上の最初の読みの位置（前方一致範囲の先頭）。 */
        private fun lowerBound(reading: String): Int {
            var lo = 0
            var hi = readingCount
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (compareReading(mid, reading) < 0) lo = mid + 1 else hi = mid
            }
            return lo
        }

        private fun entriesAtReading(index: Int): List<Entry> {
            val first = u32(entryFirstAt + index * 4)
            val last = u32(entryFirstAt + (index + 1) * 4)
            if (last <= first) return emptyList()
            val out = ArrayList<Entry>(last - first)
            for (j in first until last) {
                val at = entriesAt + j * 16
                val cost = buf.getInt(at + 12)
                if (cost >= MAX_COST) continue
                val sOff = u32(at)
                val sLen = u16(at + 4)
                if (sLen == 0) continue
                val chars = CharArray(sLen) { u16(surfaceBlobAt + (sOff + it) * 2).toChar() }
                out.add(
                    Entry(
                        tango = String(chars),
                        l = u16(at + 6).toShort(),
                        r = u16(at + 8).toShort(),
                        cost = cost,
                    ),
                )
            }
            return out
        }

        fun entriesFor(reading: String): List<Entry> {
            val index = lowerBound(reading)
            if (index >= readingCount || compareReading(index, reading) != 0) return emptyList()
            return entriesAtReading(index)
        }

        fun prefixEntries(
            prefix: String,
            maxReadingLength: Int,
            maxScannedReadings: Int,
        ): List<Pair<String, Entry>> {
            if (prefix.isEmpty() || maxReadingLength <= prefix.length) return emptyList()
            val out = ArrayList<Pair<String, Entry>>()
            var index = lowerBound(prefix)
            var scanned = 0
            while (index < readingCount && scanned < maxScannedReadings) {
                val length = readingLength(index)
                // ソート順なので、先頭が prefix より大きくなったら範囲は終わり。
                var matches = length >= prefix.length
                if (matches) {
                    for (k in prefix.indices) {
                        val c = readingChar(index, k)
                        if (c != prefix[k]) {
                            if (c > prefix[k]) return out
                            matches = false
                            break
                        }
                    }
                }
                if (matches && length in (prefix.length + 1)..maxReadingLength) {
                    val reading = readingString(index)
                    if (reading.all { isKana(it) }) {
                        for (entry in entriesAtReading(index)) out.add(reading to entry)
                    }
                }
                index++
                scanned++
            }
            return out
        }

        companion object {
            fun parse(source: ByteBuffer): Kkl2? {
                val buf = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                if (buf.capacity() < 4 + 13 * 4 + 16) return null
                if (buf.get(0) != 'K'.code.toByte() || buf.get(1) != 'K'.code.toByte() ||
                    buf.get(2) != 'L'.code.toByte() || buf.get(3) != '2'.code.toByte()
                ) return null
                fun i32(field: Int): Int = buf.getInt(4 + field * 4)
                val ver = i32(0)
                val maxWord = i32(4)
                val nconn = i32(9)
                val conn16 = i32(10)
                val nread = i32(11)
                val nent = i32(12)
                val nr16 = buf.getLong(4 + 13 * 4)
                val ns16 = buf.getLong(4 + 13 * 4 + 8)
                if (ver != 1 || nconn != EXPECTED_CONN || maxWord !in 1..32 ||
                    nread <= 0 || nent <= 0 || nr16 <= 0 || ns16 <= 0
                ) return null
                fun align(off: Long): Long = (off + 7) and 7L.inv()
                var off = align(4L + 13 * 4 + 16)
                val connAt = off
                off += nconn.toLong() * nconn * if (conn16 != 0) 2 else 4
                off = align(off)
                val readingOffsetsAt = off
                off += (nread + 1L) * 4
                off = align(off)
                val entryFirstAt = off
                off += (nread + 1L) * 4
                off = align(off)
                val entriesAt = off
                off += nent * 16L
                off = align(off)
                val readingBlobAt = off
                off += nr16 * 2
                off = align(off)
                val surfaceBlobAt = off
                off += ns16 * 2
                if (off > buf.capacity()) return null
                return Kkl2(
                    buf = buf,
                    maxWord = maxWord,
                    entryCount = nent,
                    readingCount = nread,
                    connAt = connAt.toInt(),
                    conn16 = conn16 != 0,
                    readingOffsetsAt = readingOffsetsAt.toInt(),
                    entryFirstAt = entryFirstAt.toInt(),
                    entriesAt = entriesAt.toInt(),
                    readingBlobAt = readingBlobAt.toInt(),
                    surfaceBlobAt = surfaceBlobAt.toInt(),
                )
            }
        }
    }
}
