package com.kazumaproject.markdownhelperkeyboard.s9

import android.content.Context
import android.os.Process
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** JNI entry points of libs9.so (S9 / shuntelligence kana-kanji engine, built outside Gradle). */
object S9Native {
    @JvmStatic external fun nativeOpen(lexPath: String, modelPath: String, threads: Int): Long
    @JvmStatic external fun nativeClose(handle: Long)

    /** segOut layout: [count, ends(half)..., lens(half)...]. Returns candidates or null. */
    @JvmStatic external fun nativeConvert(
        handle: Long,
        leftContext: String,
        reading: String,
        maxOut: Int,
        segOut: IntArray?,
    ): Array<String>?
}

/**
 * S9 かな漢字変換（2026-12-07、試験）。モデルは assets/s9/ から filesDir/s9/ に一度だけ写して mmap する。
 * 読み込みも変換も専用の 1 本のスレッドで行う（エンジンはスレッド安全ではない）。読めなければ何もしない（従来の変換のまま）。
 */
object S9Engine {
    const val PREF_ENABLED = "necookey_s9_enabled"
    private const val ASSET_DIR = "s9"
    private val MODEL_FILES = listOf("kkc_lex.bin", "kkc_model.bin")
    private const val MAX_READING = 60
    private const val SEG_HALF = 64

    private enum class State { IDLE, LOADING, READY, FAILED }

    data class Result(
        val reading: String,
        val candidates: List<String>,
        /** 1 位の語ごとの読みと表記の対応（読みの終わりがずれていれば空）。 */
        val topSegments: List<CandidateConversionSegment>,
        val elapsedMs: Long,
    )

    @Volatile private var state = State.IDLE
    @Volatile private var handle = 0L
    @Volatile var lastConvertMs: Long = -1L
        private set

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            r.run()
        }, "s9-kkc").apply { isDaemon = true }
    }

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, Result>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result>?): Boolean = size > 48
    }
    private var inflightKey: String? = null
    private var inflight: Future<Result?>? = null

    val isReady: Boolean get() = state == State.READY

    fun isEnabled(context: Context): Boolean =
        runCatching {
            PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_ENABLED, true)
        }.getOrDefault(true)

    /** 初回だけモデルの用意と読み込みを専用スレッドで始める（呼び出し側は待たない）。 */
    fun warmUp(context: Context) {
        if (state != State.IDLE) return
        synchronized(this) {
            if (state != State.IDLE) return
            state = State.LOADING
        }
        val app = context.applicationContext
        executor.execute {
            state = try {
                if (load(app)) State.READY else State.FAILED
            } catch (t: Throwable) {
                Timber.w(t, "S9: load failed")
                State.FAILED
            }
            Timber.d("S9: state=$state")
        }
    }

    private fun load(context: Context): Boolean {
        val t0 = System.nanoTime()
        try {
            System.loadLibrary("s9")
        } catch (e: UnsatisfiedLinkError) {
            Timber.w(e, "S9: libs9.so missing")
            return false
        }
        val dir = File(context.filesDir, ASSET_DIR).apply { mkdirs() }
        val stamp = File(dir, "stamp.txt")
        val apkStamp = runCatching {
            val pi = context.packageManager.getPackageInfo(context.packageName, 0)
            "${pi.lastUpdateTime}"
        }.getOrDefault("0")
        val files = MODEL_FILES.map { File(dir, it) }
        val upToDate = stamp.exists() && stamp.readText() == apkStamp && files.all { it.isFile && it.length() > 0 }
        if (!upToDate) {
            stamp.delete()
            for (name in MODEL_FILES) {
                val dst = File(dir, name)
                val tmp = File(dir, "$name.tmp")
                context.assets.open("$ASSET_DIR/$name").use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out, 1 shl 16) }
                }
                if (!tmp.renameTo(dst)) {
                    tmp.delete()
                    return false
                }
            }
            stamp.writeText(apkStamp)
        }
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        val h = S9Native.nativeOpen(files[0].absolutePath, files[1].absolutePath, threads)
        if (h == 0L) return false
        handle = h
        // 一度だけ空打ちしてモデルのページを読み込んでおく（最初の変換が時間切れになりにくいように）
        runCatching { S9Native.nativeConvert(h, "", "きょうはいいてんきです", 1, null) }
        Timber.d("S9: ready in ${(System.nanoTime() - t0) / 1_000_000} ms (copied=${!upToDate}, threads=$threads)")
        return true
    }

    /** かな（ひらがな・カタカナ・長音・句読点）だけの読みか。英字や記号の混じる入力は S9 に渡さない。 */
    fun acceptsReading(reading: String): Boolean {
        if (reading.isEmpty() || reading.length > MAX_READING) return false
        var kana = 0
        for (c in reading) {
            when {
                c in '\u3041'..'\u3096' || c in '\u30A1'..'\u30FA' || c == 'ー' || c == 'ゝ' || c == 'ゞ' -> kana++
                c == '、' || c == '。' || c == '！' || c == '？' || c == '「' || c == '」' || c == '・' -> Unit
                else -> return false
            }
        }
        return kana > 0
    }

    private fun key(leftContext: String, reading: String) = "$leftContext\u0000$reading"

    /** 結果が timeoutMs 以内に出なければ null（変換は裏で続き、次の同じ問い合わせはキャッシュから返る）。 */
    suspend fun convertWithin(leftContext: String, reading: String, timeoutMs: Long, maxOut: Int = 3): Result? {
        if (state != State.READY || !acceptsReading(reading)) return null
        val ctx = leftContext.takeLast(80)
        val k = key(ctx, reading)
        val future: Future<Result?> = synchronized(cacheLock) {
            cache[k]?.let { return it }
            val running = inflight
            if (inflightKey == k && running != null && !running.isDone) {
                running
            } else {
                executor.submit<Result?> { convertNow(ctx, reading, maxOut, k) }.also {
                    inflight = it
                    inflightKey = k
                }
            }
        }
        return withContext(Dispatchers.IO) {
            try {
                runInterruptible { future.get(timeoutMs, TimeUnit.MILLISECONDS) }
            } catch (e: TimeoutException) {
                Timber.d("S9: timeout (${timeoutMs}ms) for $reading")
                null
            } catch (e: ExecutionException) {
                Timber.w(e.cause, "S9: convert failed")
                null
            }
        }
    }

    private fun convertNow(ctx: String, reading: String, maxOut: Int, k: String): Result? {
        synchronized(cacheLock) { cache[k]?.let { return it } }
        val h = handle
        if (h == 0L) return null
        val t0 = System.nanoTime()
        val seg = IntArray(1 + 2 * SEG_HALF)
        val out = S9Native.nativeConvert(h, ctx, reading, maxOut, seg) ?: return null
        val ms = (System.nanoTime() - t0) / 1_000_000
        lastConvertMs = ms
        val cands = out.filter { it.isNotEmpty() }
        if (cands.isEmpty()) return null
        val result = Result(reading, cands, segmentsOf(reading, cands[0], seg), ms)
        synchronized(cacheLock) { cache[k] = result }
        return result
    }

    private fun segmentsOf(reading: String, top: String, seg: IntArray): List<CandidateConversionSegment> {
        val n = seg[0]
        if (n <= 0) return emptyList()
        val list = ArrayList<CandidateConversionSegment>(n)
        var inStart = 0
        var outStart = 0
        for (i in 0 until n) {
            val end = seg[1 + i]
            val len = seg[1 + SEG_HALF + i]
            if (end <= inStart || end > reading.length || len < 0 || outStart + len > top.length) return emptyList()
            list += CandidateConversionSegment(inStart, end, top.substring(outStart, outStart + len))
            inStart = end
            outStart += len
        }
        return if (inStart == reading.length && outStart == top.length) list else emptyList()
    }
}
