package com.kazumaproject.markdownhelperkeyboard.s9

import android.content.Context
import android.os.Process
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.hybrid.PathScorer
import com.kazumaproject.markdownhelperkeyboard.converter.hybrid.ScoredPath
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

    /**
     * 上位 [pmax] 経路（2026-12-08、選び分けの段）。1 行目 = 1 位と 2 位の差、以降 1 行 1 経路:
     * `cost \t end:表記 \u001f end:表記 ...`（end = 読みの終わりの位置）。古い libs9.so には無い（UnsatisfiedLinkError）。
     */
    @JvmStatic external fun nativeConvertPaths(
        handle: Long,
        leftContext: String,
        reading: String,
        pmax: Int,
    ): String?
}

/**
 * S9 かな漢字変換（2026-12-07、試験）。モデルは assets/s9/ から filesDir/s9/ に一度だけ写して mmap する。
 * 読み込みも変換も専用の 1 本のスレッドで行う（エンジンはスレッド安全ではない）。読めなければ何もしない（従来の変換のまま）。
 */
object S9Engine {
    const val PREF_ENABLED = "necookey_s9_enabled"
    /** S9 の使い方（2026-12-08）: hybrid = 古典の 1 位を既定に迷った文節だけ S9（既定）、top = S9 の 1 位を先頭（従来）。 */
    const val PREF_MODE = "necookey_s9_mode"
    const val MODE_HYBRID = "hybrid"
    const val MODE_TOP = "top"
    private const val ASSET_DIR = "s9"
    private val MODEL_FILES = listOf("kkc_lex.bin", "kkc_model.bin")
    private const val MAX_READING = 60
    private const val SEG_HALF = 64
    /** S9 の経路コストで「古典の表記をはっきり嫌う」とみなす差（サンドボックスの評価で決めた、2026-12-08）。 */
    const val STRONG_PREFERENCE = 2000.0
    const val PATHS_K = 10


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

    /** 上位経路の問い合わせが使えるか（古い libs9.so には nativeConvertPaths が無い）。 */
    @Volatile private var pathsSupported = true
    @Volatile private var pathsGeneration = 0L

    private val pathCache = object : LinkedHashMap<String, List<ScoredPath>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ScoredPath>>?): Boolean = size > 32
    }

    /**
     * 上位 [k] 経路（コストと語ごとの読みの終わり）。[timeoutMs] 以内に出なければ null（裏で続き、次はキャッシュから返る）。
     * 選び分けの段（[com.kazumaproject.markdownhelperkeyboard.converter.hybrid.HybridChunkSelector]）が使う。
     */
    suspend fun pathsWithin(leftContext: String, reading: String, k: Int, timeoutMs: Long): List<ScoredPath>? {
        if (state != State.READY || !pathsSupported || !acceptsReading(reading)) return null
        val ctx = leftContext.takeLast(80)
        val key = "$k\u0001" + key(ctx, reading)
        synchronized(cacheLock) { pathCache[key]?.let { return it } }
        // 打ち進めると古い読みの問い合わせは要らない: 専用スレッドに積まれたまま古くなったものは走らせない
        val gen = ++pathsGeneration
        val future: Future<List<ScoredPath>?> = executor.submit<List<ScoredPath>?> {
            if (gen != pathsGeneration) null else pathsNow(ctx, reading, k, key)
        }
        return withContext(Dispatchers.IO) {
            try {
                runInterruptible { future.get(timeoutMs, TimeUnit.MILLISECONDS) }
            } catch (e: TimeoutException) {
                Timber.d("S9: paths timeout (${timeoutMs}ms) for $reading")
                null
            } catch (e: ExecutionException) {
                Timber.w(e.cause, "S9: paths failed")
                null
            }
        }
    }

    private fun pathsNow(ctx: String, reading: String, k: Int, key: String): List<ScoredPath>? {
        synchronized(cacheLock) { pathCache[key]?.let { return it } }
        val h = handle
        if (h == 0L) return null
        val raw = try {
            S9Native.nativeConvertPaths(h, ctx, reading, k)
        } catch (e: UnsatisfiedLinkError) {
            Timber.w(e, "S9: libs9.so has no nativeConvertPaths (rebuild native/s9)")
            pathsSupported = false
            null
        } ?: return null
        val paths = parsePaths(raw, reading.length) ?: return null
        synchronized(cacheLock) { pathCache[key] = paths }
        return paths
    }

    /** nativeConvertPaths の文字列を読む。読み全体を覆わない経路は捨てる。1 つも無ければ null。 */
    internal fun parsePaths(raw: String, readingLength: Int): List<ScoredPath>? {
        val lines = raw.split('\n')
        if (lines.size < 2) return null
        val out = ArrayList<ScoredPath>(lines.size - 1)
        for (line in lines.drop(1)) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val cost = line.substring(0, tab).toDoubleOrNull() ?: continue
            val segs = ArrayList<ScoredPath.Seg>()
            var ok = true
            for (w in line.substring(tab + 1).split('\u001f')) {
                val c = w.indexOf(':')
                val end = if (c > 0) w.substring(0, c).toIntOrNull() else null
                if (end == null) { ok = false; break }
                segs += ScoredPath.Seg(end, w.substring(c + 1))
            }
            if (!ok || segs.isEmpty() || segs.last().readingEnd != readingLength) continue
            out += ScoredPath(cost, segs)
        }
        return out.ifEmpty { null }
    }

    /** 選び分けの段に渡す S9 の口（モデル非依存の [PathScorer]）。 */
    val pathScorer: PathScorer = object : PathScorer {
        override val name: String = "s9"
        override val strongPreference: Double = STRONG_PREFERENCE
        override fun accepts(reading: String): Boolean = acceptsReading(reading)
        override suspend fun paths(leftContext: String, reading: String, k: Int, timeoutMs: Long): List<ScoredPath>? =
            pathsWithin(leftContext, reading, k, timeoutMs)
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
