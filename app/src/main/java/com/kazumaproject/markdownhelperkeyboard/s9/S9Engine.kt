package com.kazumaproject.markdownhelperkeyboard.s9

import android.content.Context
import android.os.Process
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.AiTop
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/** JNI entry points of libs9.so (S9 / shuntelligence kana-kanji engine, native/s9, built in CI outside Gradle). */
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
     * 印のモード（2026-12-15）: "margin,区間margin,...\nend:表記\u001fend:表記..."（常にモデル、上位 [k] 経路の 1 位）。
     * 1 行目は数字だけをカンマで並べたもの（先頭が文全体の margin、続いて語ごとの区間 margin が語順に並ぶ）ので、
     * 表記に ':' や ',' が入っても衝突しない。旧形式 "margin\n..."（カンマなし）も [S9Engine.parse] が読む。失敗で null。
     */
    @JvmStatic external fun nativeMark(handle: Long, leftContext: String, reading: String, k: Int): String?

    /** 判定口（native/s9/s9_judge.cpp）: "end:margin\u001fend:margin..."。古典の文がたどれなければ null。 */
    /** ユーザー辞書の語（"読み\t表記\n"...）を S9 のラティスに置き直す。置けた数。 */
    @JvmStatic external fun nativeUserWords(handle: Long, tsv: String): Int

    @JvmStatic external fun nativeJudge(handle: Long, leftContext: String, reading: String, text: String): String?
}

/** S9 の判定: 古典の文の語（読みの範囲）ごとの margin（その語を通る最良経路 − 全体の最良経路。0 なら S9 も同じ語）。 */
data class JudgeWord(val start: Int, val end: Int, val margin: Double)

/**
 * S9 の印（2026-12-15「古典の上に AI の印」、[com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.AiMarks]）。
 * 変換結果は変えない: 打つ手が止まったとき裏の 1 本の低優先スレッドで S9 の 1 位を出すだけ。
 * モデル（kkc_lex.bin 約 96MB・kkc_model.bin 約 8MB、shuntelligence-v9）は設定から読み込む（filesDir/s9/）か、APK に同梱
 * （assets/s9/、-Ps9Bundle）のとき初回に filesDir/s9/ へ写す。キーボードを閉じたら [release] で手放す（電池・メモリ）。
 */
object S9Engine {
    const val PREF_MARKS = "necookey_s9_marks"
    const val DIR = "s9"
    const val LEX = "kkc_lex.bin"
    const val MODEL = "kkc_model.bin"
    private const val MAX_READING = 60
    private const val PATHS_K = 64
    private val LEX_MAGIC = byteArrayOf('K'.code.toByte(), 'K'.code.toByte(), 'L'.code.toByte(), '2'.code.toByte())
    private val MODEL_MAGIC = byteArrayOf('K'.code.toByte(), 'K'.code.toByte(), 'M'.code.toByte(), '1'.code.toByte())

    private enum class State { IDLE, READY, FAILED }

    @Volatile private var state = State.IDLE
    @Volatile private var handle = 0L
    @Volatile private var libLoaded: Boolean? = null
    @Volatile var lastMarkMs: Long = -1L
        private set

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "s9-mark").apply { isDaemon = true }
    }

    /** 古い問い合わせを走らせないための番号（新しい問い合わせで進む）。 */
    private val generation = AtomicLong()

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, AiTop>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AiTop>?): Boolean = size > 32
    }

    /**
     * キーボード表示時にモデルを開いて短い問い合わせを1回回す。
     * 実機で読み長<=8 の p95 が 538ms と長文より悪く、尾の正体は
     * 初回 open（キーボードを閉じるたび release する）と冷えた経路。
     * 最初の印の待ちに乗せないための先回り。失敗しても何もしない。
     */
    fun prewarm(context: Context) {
        if (state == State.FAILED || state == State.READY) return
        if (!marksEnabled(context)) return
        val app = context.applicationContext
        executor.submit {
            if (state != State.READY && open(app)) {
                runCatching { S9Native.nativeMark(handle, "", "あ", PATHS_K) }
            }
        }
    }

    fun marksEnabled(context: Context): Boolean = runCatching {
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_MARKS, true)
    }.getOrDefault(true)

    fun modelDir(context: Context): File = File(context.filesDir, DIR)

    /** 端末にモデルがあるか（読み込み済み、または同梱）。 */
    fun installedBytes(context: Context): Long? {
        val d = modelDir(context)
        val l = File(d, LEX)
        val m = File(d, MODEL)
        return if (l.isFile && m.isFile && l.length() > 0 && m.length() > 0) l.length() + m.length() else null
    }

    fun bundled(context: Context): Boolean =
        runCatching { context.assets.list(DIR)?.toSet().orEmpty().containsAll(listOf(LEX, MODEL)) }.getOrDefault(false)

    /** かな（ひらがな・カタカナ・長音・句読点）だけの読みか。英字や記号の混じる入力は S9 に渡さない。 */
    fun acceptsReading(reading: String): Boolean {
        if (reading.isEmpty() || reading.length > MAX_READING) return false
        var kana = 0
        for (c in reading) {
            when {
                c in '\u3041'..'\u3096' || c in '\u30A1'..'\u30FA' || c == 'ー' || c == 'ゝ' || c == 'ゞ' -> kana++
                c == '、' || c == '。' || c == '！' || c == '？' || c == '「' || c == '」' || c == '・' -> Unit
                // 数字も通す（2026-12-29 実機: 「おくすり4じょう」が数字のせいで S9 に一度も渡らず印も付かなかった。
                // S9 は 4錠 を 1 位で返す）。
                c in '0'..'9' || c in '０'..'９' -> Unit
                else -> return false
            }
        }
        return kana > 0
    }

    fun kanaCount(reading: String): Int = reading.count { it in '\u3041'..'\u3096' || it in '\u30A1'..'\u30FA' || it == 'ー' }

    /**
     * S9 の 1 位（[AiTop]）。専用スレッドで（初回はモデルを開いてから）走らせて待つ。新しい問い合わせが来たら、まだ始まって
     * いない古い問い合わせは走らせない（null）。モデルが無い・読めない・失敗は null。同じ問い合わせはキャッシュから。
     */
    suspend fun mark(context: Context, leftContext: String, reading: String): AiTop? {
        if (state == State.FAILED || !acceptsReading(reading)) return null
        val ctx = leftContext.takeLast(80)
        // ユーザー辞書の版もキーに入れる（辞書追加直後に古い1位を返さない、2027-01-02監査G9）
        val key = "$userWordsRevision\u0000$ctx\u0000$reading"
        synchronized(cacheLock) { cache[key]?.let { return it } }
        val app = context.applicationContext
        val gen = generation.incrementAndGet()
        val future: Future<AiTop?> = executor.submit<AiTop?> {
            if (gen != generation.get()) null else markNow(app, ctx, reading, key)
        }
        return try {
            runInterruptible(Dispatchers.IO) { future.get() }
        } catch (e: ExecutionException) {
            Timber.w(e.cause, "S9: mark failed")
            null
        } finally {
            if (!future.isDone) future.cancel(false)
        }
    }

    /**
     * 古典の文 [text] を S9 に判定させる（[JudgeWord] の並び）。AI の候補文は作らず、古典の文だけから出る。
     * 印と同じ専用スレッドで走らせる（[mark] の直後に呼ぶので世代は進めない）。失敗・たどれない・ライブラリが古い（関数が無い）は null。
     */
    suspend fun judge(context: Context, leftContext: String, reading: String, text: String): List<JudgeWord>? {
        if (state != State.READY || !acceptsReading(reading) || text.isEmpty()) return null
        val ctx = leftContext.takeLast(80)
        val gen = generation.get()
        val future: Future<List<JudgeWord>?> = executor.submit<List<JudgeWord>?> {
            if (gen != generation.get() || state != State.READY) {
                null
            } else {
                try {
                    S9Native.nativeJudge(handle, ctx, reading, text)?.let { parseJudge(it, reading.length) }
                } catch (e: UnsatisfiedLinkError) {
                    null
                }
            }
        }
        return try {
            runInterruptible(Dispatchers.IO) { future.get() }
        } catch (e: ExecutionException) {
            Timber.w(e.cause, "S9: judge failed")
            null
        } finally {
            if (!future.isDone) future.cancel(false)
        }
    }

    /** 最後に S9 へ渡したユーザー辞書の版（[setUserWords]）。 */
    @Volatile var userWordsRevision: Long = -1L
        private set

    /** ユーザー辞書の語を S9 にも置く（判定で、その語を含む文をたどれるように）。専用スレッドで。 */
    fun setUserWords(words: List<Pair<String, String>>, revision: Long) {
        if (state != State.READY) return
        userWordsRevision = revision
        synchronized(cacheLock) { cache.clear() }
        val tsv = buildString {
            for ((r, w) in words) {
                if (r.isEmpty() || w.isEmpty() || '\t' in r || '\n' in r || '\t' in w || '\n' in w) continue
                append(r).append('\t').append(w).append('\n')
            }
        }
        executor.submit {
            if (state == State.READY) {
                try {
                    val n = S9Native.nativeUserWords(handle, tsv)
                    Timber.d("S9: user words %d", n)
                } catch (e: UnsatisfiedLinkError) {
                    Timber.w(e, "S9: nativeUserWords missing")
                }
            }
        }
    }

    internal fun parseJudge(raw: String, readingLength: Int): List<JudgeWord>? {
        val out = ArrayList<JudgeWord>()
        var start = 0
        for (w in raw.split('\u001f')) {
            val c = w.indexOf(':')
            if (c <= 0) return null
            val end = w.substring(0, c).toIntOrNull() ?: return null
            val margin = w.substring(c + 1).toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
            if (end <= start || end > readingLength) return null
            out += JudgeWord(start, end, margin)
            start = end
        }
        return if (out.isEmpty() || start != readingLength) null else out
    }

    private fun markNow(context: Context, ctx: String, reading: String, key: String): AiTop? {
        synchronized(cacheLock) { cache[key]?.let { return it } }
        if (state != State.READY && !open(context)) return null
        val t0 = System.nanoTime()
        val raw = S9Native.nativeMark(handle, ctx, reading, PATHS_K) ?: return null
        lastMarkMs = (System.nanoTime() - t0) / 1_000_000
        val top = parse(raw, reading.length) ?: return null
        synchronized(cacheLock) { cache[key] = top }
        return top
    }

    /**
     * nativeMark の文字列を読む（読み全体を隙間なく覆わなければ null）。
     * 1 行目は "margin"（旧形式）か "margin,区間margin,..."（新形式、区間 margin は語順）。
     * 区間 margin の個数が語数と合わない・数として読めない・有限でないときは、全体を失敗させず
     * spanMargins=null に落とす（旧挙動＝文全体 margin だけの扱いに戻る）。
     */
    internal fun parse(raw: String, readingLength: Int): AiTop? {
        val nl = raw.indexOf('\n')
        if (nl <= 0) return null
        val header = raw.substring(0, nl).split(',')
        val margin = header[0].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val words = ArrayList<ChipWord>()
        var start = 0
        for (w in raw.substring(nl + 1).split('\u001f')) {
            val c = w.indexOf(':')
            val end = if (c > 0) w.substring(0, c).toIntOrNull() else null
            if (end == null || end <= start || end > readingLength) return null
            words += ChipWord(start, end, w.substring(c + 1))
            start = end
        }
        if (words.isEmpty() || start != readingLength) return null
        val spanMargins = if (header.size == words.size + 1) {
            val parsed = DoubleArray(words.size)
            var ok = true
            for (i in parsed.indices) {
                val v = header[i + 1].toDoubleOrNull()
                if (v == null || !v.isFinite()) {
                    ok = false
                    break
                }
                parsed[i] = v
            }
            if (ok) parsed else null
        } else {
            null
        }
        return AiTop(margin, words, spanMargins)
    }

    /** 専用スレッドで呼ぶ。 */
    private fun open(context: Context): Boolean {
        if (libLoaded == null) {
            libLoaded = try {
                System.loadLibrary("s9")
                true
            } catch (e: UnsatisfiedLinkError) {
                Timber.w(e, "S9: libs9.so missing")
                false
            }
        }
        if (libLoaded != true) {
            state = State.FAILED
            return false
        }
        val t0 = System.nanoTime()
        val dir = modelDir(context)
        val lex = File(dir, LEX)
        val model = File(dir, MODEL)
        if (!(lex.isFile && model.isFile) && bundled(context)) {
            runCatching { copyBundled(context, dir) }.onFailure { Timber.w(it, "S9: copy bundled model failed") }
        }
        if (!(lex.isFile && model.isFile)) return false // モデルなし: 読み込んだら次から使える（FAILED にしない）
        val threads = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 2)
        val h = S9Native.nativeOpen(lex.absolutePath, model.absolutePath, threads)
        if (h == 0L) {
            Timber.w("S9: open failed")
            return false
        }
        handle = h
        state = State.READY
        Timber.d("S9: ready in ${(System.nanoTime() - t0) / 1_000_000} ms (threads=$threads)")
        return true
    }

    private fun copyBundled(context: Context, dir: File) {
        dir.mkdirs()
        for (name in listOf(LEX, MODEL)) {
            val tmp = File(dir, "$name.tmp")
            context.assets.open("$DIR/$name").use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            if (!tmp.renameTo(File(dir, name))) tmp.delete()
        }
    }

    /** モデルを手放す（キーボードを閉じたとき。次の問い合わせでまた開く）。 */
    fun release() {
        generation.incrementAndGet()
        // 再open後にユーザー辞書を再送させる（版が残ると再送されず judge がたどれない、2027-01-02監査J3）
        userWordsRevision = -1L
        synchronized(cacheLock) { cache.clear() }
        executor.execute {
            val h = handle
            handle = 0L
            if (state == State.READY) state = State.IDLE
            if (h != 0L) runCatching { S9Native.nativeClose(h) }
        }
    }

    /** 読み込みの結果。 */
    class ImportResult(val lexBytes: Long, val modelBytes: Long)

    class InvalidModelException(message: String) : Exception(message)

    /**
     * 設定から選んだファイル（kkc_lex*.bin と kkc_model*.bin、1 つずつでも 2 つ同時でも）を filesDir/s9/ に写す。
     * 中身の先頭（KKL2 / KKM1）で見分ける。[open] は ([入力, 大きさ]) を返す。IO スレッドで呼ぶ。
     */
    fun importFiles(context: Context, sources: List<() -> InputStream?>): ImportResult {
        val dir = modelDir(context).apply { mkdirs() }
        var lexBytes = 0L
        var modelBytes = 0L
        for (src in sources) {
            val tmp = File(dir, "import.tmp")
            val head = ByteArray(4)
            (src() ?: throw InvalidModelException("cannot open")).use { input ->
                tmp.outputStream().use { out -> input.copyTo(out, 1 shl 16) }
            }
            tmp.inputStream().use { it.read(head) }
            val target = when {
                head.contentEquals(LEX_MAGIC) -> LEX
                head.contentEquals(MODEL_MAGIC) -> MODEL
                else -> {
                    tmp.delete()
                    throw InvalidModelException("not an S9 file")
                }
            }
            release()
            val dst = File(dir, target)
            dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.delete()
                throw InvalidModelException("rename failed")
            }
            if (target == LEX) lexBytes = dst.length() else modelBytes = dst.length()
        }
        state = if (state == State.FAILED && libLoaded != false) State.IDLE else state
        synchronized(cacheLock) { cache.clear() }
        return ImportResult(lexBytes, modelBytes)
    }

    /** 読み込んだモデルを消す。 */
    fun delete(context: Context) {
        release()
        executor.execute {
            val d = modelDir(context)
            File(d, LEX).delete()
            File(d, MODEL).delete()
            synchronized(cacheLock) { cache.clear() }
        }
    }
}
