package com.kazumaproject.markdownhelperkeyboard.converter.graph

import android.content.Context
import androidx.preference.PreferenceManager
import timber.log.Timber
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * 読み込み済み S9 辞書（KKL2、filesDir/s9/kkc_lex.bin）の辺を古典ラティスへ足す（2026-12-29、既定オフ）。
 *
 * 端末 system 辞書は S9 辞書のほぼ部分集合（99.45% 完全一致、品詞 ID・接続行列同一）で、
 * 差分辺（S9 にあって端末 system に無い 652,367 辺）だけを罰 [PENALTY] で足すと影評価
 * （tools/eval_hark/s9dict_classical_shadow.py、big4000 純 Viterbi）で
 * core+s9diff+500 が exact 1671（devcore 1644、+27）、直し 41 / 壊し 14 だった。
 *
 * ここでは差分だけを切り出さず S9 の辺を全部 [PENALTY] 付きで入れる。端末辞書と完全一致する辺は
 * 同じ（表記, l, r, 開始位置, 読み長）のノードが既にあり、[GraphBuilder] の重複統合で
 * 罰の分だけ高いこちらが必ず負けて捨てられるので、結果のノード集合は差分だけを入れた場合と一致する
 * （コストだけ違う辺も安い方が残る点まで同じ）。差分集合（端末辞書 129 万辺のタプル集合）を
 * 実行時に作る必要が無い代わりに、重複辺の統合走査が増える（影評価の辺数では 1 文あたり
 * 差分 229 辺に対し S9 全辺 1025 辺、古典 core 全体 2743 辺）。
 *
 * 端末辞書はフォールバックとして残す。S9 辞書が未読み込み・壊れている・品詞 ID 数が合わない場合は
 * 何も足さず従来どおり変換できる（辞書共通化で端末辞書を消すと、未読み込みの端末では変換自体が
 * できなくなるため、その形は採らない。APK の数字は docs ではなく作業報告参照）。
 *
 * 読みは影評価と同じくひらがな＋「ー」だけ（KKL2 の特殊読み \u0001/\u0002 始まりや記号読みは入れない）、
 * コスト [MAX_COST] 以上（題名型・記号型など 87,828 辺）も入れない。
 * 表記→読みの逆引きは KKL2 に無い（表記は読み順に並ぶだけ）が、現行の予測・チップは
 * 読み→表記の前方一致と候補自身の読みで足りており（ContextLexicon / ScreenContext の注記）、
 * ここでも逆引きは要らない。
 */
internal object S9DiffLexicon {
    /** 設定キー（既定オフ。設定画面のスイッチは未配線で、親が UI 側で足す想定）。 */
    const val PREF_KEY = "necookey_s9_diff_edges"

    /** 差分辺への罰。影評価で exact 最大だった 500（1000/2000 は壊しが減る代わりに exact も減る）。 */
    const val PENALTY = 500

    /** これ以上のコストの辺は入れない（S9 エンジンと同じ上限）。 */
    const val MAX_COST = 32_000

    /** 古典の接続行列と品詞 ID が一致する KKL2 だけ受ける（2672 = 端末辞書・S9 共通）。 */
    private const val EXPECTED_CONN = 2672

    // S9Engine.DIR / LEX と同じ（graph から s9 パッケージへ依存させないため複写）。
    private const val S9_DIR = "s9"
    private const val S9_LEX = "kkc_lex.bin"

    @Volatile
    @JvmStatic
    var enabled: Boolean = false
        private set

    @Volatile
    private var lex: Kkl2? = null

    /** 読み込み済みファイルの同定（パス|大きさ|更新時刻）。同じなら mmap し直さない。 */
    @Volatile
    private var loadedKey: String? = null

    data class Entry(val tango: String, val l: Short, val r: Short, val cost: Int)

    data class Hit(val yomiLength: Int, val entry: Entry)

    /** グラフキャッシュの鍵用。オン/オフと辞書の差し替えで変わる。 */
    fun stateStamp(): Int = 31 * enabled.hashCode() + System.identityHashCode(lex)

    /** 設定と読み込み済み辞書を見て状態を更新する。キーボード表示時など、設定から戻るたびに呼ぶ想定。 */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val on = runCatching {
            PreferenceManager.getDefaultSharedPreferences(app).getBoolean(PREF_KEY, false)
        }.getOrDefault(false)
        refresh(on, File(File(app.filesDir, S9_DIR), S9_LEX))
    }

    @Synchronized
    fun refresh(on: Boolean, lexFile: File) {
        enabled = on
        if (!on) return
        val key = if (lexFile.isFile) "${lexFile.absolutePath}|${lexFile.length()}|${lexFile.lastModified()}" else null
        if (key == loadedKey) return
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
        Timber.d("S9DiffLexicon: enabled=$on lex=${lex != null} entries=${lex?.entryCount}")
    }

    /** テスト・評価用に直接入れる（null で外す）。 */
    @Synchronized
    internal fun installForTest(kkl2: Kkl2?) {
        lex = kkl2
        loadedKey = null
        enabled = kkl2 != null
    }

    private fun isKana(c: Char): Boolean = c in 'ぁ'..'ゖ' || c == 'ー' || c == 'ゔ'

    /** [str] の位置 [i] から始まる S9 辺（読み長つき）。オフ・未読み込み・非かなでは空。 */
    fun at(str: String, i: Int): List<Hit> {
        if (!enabled) return emptyList()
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
        private val readingOffsetsAt: Int,
        private val entryFirstAt: Int,
        private val entriesAt: Int,
        private val readingBlobAt: Int,
        private val surfaceBlobAt: Int,
    ) {
        private fun u32(at: Int): Int = buf.getInt(at)
        private fun u16(at: Int): Int = buf.getShort(at).toInt() and 0xFFFF

        /** 読み [index] と [reading] の比較（UTF-16 コード単位順）。 */
        private fun compareReading(index: Int, reading: String): Int {
            val start = u32(readingOffsetsAt + index * 4)
            val end = u32(readingOffsetsAt + (index + 1) * 4)
            val n = minOf(end - start, reading.length)
            for (k in 0 until n) {
                val c = u16(readingBlobAt + (start + k) * 2)
                val d = reading[k].code
                if (c != d) return if (c < d) -1 else 1
            }
            return (end - start).compareTo(reading.length)
        }

        fun entriesFor(reading: String): List<Entry> {
            var lo = 0
            var hi = readingCount - 1
            var found = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val cmp = compareReading(mid, reading)
                when {
                    cmp < 0 -> lo = mid + 1
                    cmp > 0 -> hi = mid - 1
                    else -> {
                        found = mid
                        break
                    }
                }
            }
            if (found < 0) return emptyList()
            val first = u32(entryFirstAt + found * 4)
            val last = u32(entryFirstAt + (found + 1) * 4)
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
                    )
                )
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
