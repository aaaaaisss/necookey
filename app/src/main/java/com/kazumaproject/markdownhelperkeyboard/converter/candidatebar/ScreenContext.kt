package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ScreenNames

/**
 * 画面文脈（ユーザー承認 2026-11-03）。すべてメモリだけで保存しない・送らない（アプリにネットワーク権限なし）。
 *
 * 3 つの層:
 *  - [Source.EDITOR] 入力欄のカーソル前後（各 [EDITOR_CHARS] 字、変換中の文字列は除く）。最新 1 件だけ。
 *  - [Source.COMMIT] 最近確定した表記（アプリ = パッケージごと、[COMMIT_TTL_MS] = 30 分）。会話の中で一度 県庁 に直したら県庁のまま。
 *  - [Source.SCREEN] ユーザー補助サービス（アプリ設定は既定オン、端末のユーザー補助で有効にしたときだけ）が拾った、いま入力しているアプリの画面の語（漢字・カタカナ 2 字以上だけ、
 *    元の文字列は残さない。キーボードが出ている間だけ。隠れたら捨てる。[SCREEN_TTL_MS] = 3 分）。
 *
 * 使い方（2026-11-15〜）: [lexicon] の語の集合（ContextLexicon）をラティスに入れ、表記が文脈にあるノードを安くする（A1）・
 * 文脈のカタカナ語を一時辞書としてノードと前方一致の予測に入れる（A2）。以下の [ScreenContextBonus]（リランカーへの加点）は
 * 二重計上になるので端末では使っていない（テスト・比較用に残す）。旧: 候補の語（Sumire の語分割の出力）が画面文脈の文字列に含まれていれば、リランカーの
 * スコアに小さく加点する。読みは候補自身が入力の読みの変換なので「読み一致」は常に満たす（逆引き辞書は不要）。
 * 加点は上位 [ScreenContextBonus.TOP_N] 件・1 位との差 [ScreenContextBonus.MAX_GAP] 以内の候補だけ、1 候補あたり
 * [ScreenContextBonus.CAP] まで。2 字以上で漢字かカタカナを含む語だけ（1 字漢字は 今日 の 日 などに当たるので数えない）。
 * 既定の重みはオフライン調整なしの控えめな値（端末で確認する）。
 */
object ScreenContextStore {
    enum class Source { EDITOR, COMMIT, SCREEN }

    const val EDITOR_CHARS = 200
    const val EDITOR_TTL_MS = 10 * 60 * 1000L
    const val COMMIT_TTL_MS = 30 * 60 * 1000L
    const val SCREEN_TTL_MS = 3 * 60 * 1000L
    const val MAX_COMMITS_PER_APP = 200
    const val MAX_SCREEN_CHARS = 6000
    const val MAX_APPS = 8

    private class Entry(val text: String, val time: Long)

    private val lock = Any()
    private var editorPkg: String = ""
    private var editor: Entry? = null
    private var editorClean = false
    private val commits = LinkedHashMap<String, ArrayDeque<Entry>>()
    private val screens = LinkedHashMap<String, Entry>()
    // 構造化画面文脈（最終案 §4.1）: ノード単位の役割・相手/自分つきスナップショットと表現バンク。
    // メモリのみ、画面の期限と同じ。既存の語集合（lexicon）とは別に持ち、挙動は変えない（影評価）。
    private val structured = LinkedHashMap<String, Pair<Long, List<ScreenNodeSnapshot>>>()
    private val structuredQuality = LinkedHashMap<String, Pair<Long, StructuredScreenContext.ScreenQuality>>()
    private val expressionBanks = LinkedHashMap<String, ExpressionBank>()

    /**
     * 入力欄の前後（パスワード欄・学習しない欄では呼ばない）。[clean] = 変換中の文字列が無いときに読んだ（前後が正確）。
     * 変換中に読んだもの（[clean] = false）は、変換中の文字列の差し引きが表示とずれると語を欠く（ライブ変換の 中の を
     * 引くつもりで 中野 の 野 を落とす等）ので、同じアプリの正確な記録が [EDITOR_TTL_MS] 以内にあれば上書きしない（2026-11-15）。
     */
    fun recordEditor(pkg: String, before: String, after: String, now: Long, clean: Boolean = false) = synchronized(lock) {
        val prev = editor
        if (!clean && editorClean && editorPkg == pkg && prev != null && now - prev.time <= EDITOR_TTL_MS) return@synchronized
        val text = before.takeLast(EDITOR_CHARS) + "\n" + after.take(EDITOR_CHARS)
        // 変換のたびに呼ばれる。中身が同じなら語の集合（[lexicon]）は作り直さない（時刻だけ更新）。
        if (editorPkg != pkg || prev?.text != text) revision++
        editorPkg = pkg
        editor = Entry(text, now)
        editorClean = clean
    }

    /** [pkg] の入力欄の前後を、変換中でないときに [EDITOR_TTL_MS] 以内に読んであるか。 */
    fun hasCleanEditor(pkg: String, now: Long): Boolean = synchronized(lock) {
        editorClean && editorPkg == pkg && editor?.let { now - it.time <= EDITOR_TTL_MS } == true
    }

    /** 入力欄が変わった（別の欄・別のアプリ・キーボードの切り替え）: 正確な記録の印を外す（中身は次の読み取りで置き換わる）。 */
    fun markEditorStale() = synchronized(lock) { editorClean = false }

    /** 文脈の中身の版（変わるたびに増える。リランカーの差し替えの記憶のキーに入れる）。 */
    val currentRevision: Long get() = synchronized(lock) { revision }

    fun recordCommit(pkg: String, text: String, now: Long) {
        if (text.isBlank() || !text.any(::isKanjiOrKatakana)) return
        synchronized(lock) {
            val q = commits.remove(pkg) ?: ArrayDeque()
            commits[pkg] = q
            q.addLast(Entry(text, now))
            revision++
            while (q.size > MAX_COMMITS_PER_APP) q.removeFirst()
            while (commits.size > MAX_APPS) commits.remove(commits.keys.first())
        }
    }

    /**
     * ユーザー補助サービスから: 前面アプリの見えている文字列（呼ぶたびに置き換え）。**語だけを残す**: 漢字・カタカナの 2 字以上の
     * 並び（[extractWords]）を取り出し、元の文字列（ひらがな・数字・記号を含む全文）はここで捨てる。キーボードが出ていないときは何もしない。
     */
    fun recordScreen(pkg: String, texts: List<String>, now: Long) {
        if (!keyboardVisible) return
        val words = LinkedHashSet<String>()
        var chars = 0
        for (t in texts) {
            if (chars >= MAX_SCREEN_CHARS) break
            for (w in extractWords(t)) if (words.add(w)) chars += w.length + 1
            // 画面の人名・地名（ScreenNames、2026-12-09）: 漢字の並び全体と敬称・印の種類だけ（文は残さない）
            if (ScreenNames.enabled) for (n in ScreenNames.extract(t)) if (words.add(ScreenNames.encode(n))) chars += n.surface.length + 3
        }
        lastCapture = CaptureNote(now, pkg, "ok", words.count { isPlainWordLine(it) })
        lastScreenRaw = Entry(pkg + "\u0000" + texts.joinToString(" ").takeLast(SCREEN_TAIL_KEEP), now)
        synchronized(lock) {
            val joined = words.joinToString("\n")
            val prev = screens.remove(pkg)
            if (prev?.text != joined.takeIf { words.isNotEmpty() }) revision++
            if (words.isNotEmpty()) screens[pkg] = Entry(joined, now)
            while (screens.size > MAX_APPS) screens.remove(screens.keys.first())
        }
    }

    /**
     * ユーザー補助サービスから: 構造化した画面ノード（[StructuredScreenContext.fromNodes]）。
     * 表現バンクもここで作る。保存しない・期限は画面と同じ・キーボードが出ている間だけ。
     */
    /** 画面が前回と不変だったとき: 中身はそのまま、期限だけ延ばす（作り直し省略用）。 */
    fun touchScreen(pkg: String, now: Long) {
        synchronized(lock) {
            screens[pkg]?.let { screens[pkg] = Entry(it.text, now) }
            structured[pkg]?.let { structured[pkg] = now to it.second }
            structuredQuality[pkg]?.let { structuredQuality[pkg] = now to it.second }
            expressionBanks[pkg]?.retime(now)
        }
        lastCapture = CaptureNote(now, pkg, "ok", lastCapture?.words ?: 0)
    }

    fun recordStructuredScreen(pkg: String, snapshots: List<ScreenNodeSnapshot>, now: Long) =
        recordStructuredScreen(pkg, snapshots, StructuredScreenContext.quality(snapshots), now)

    fun recordStructuredScreen(
        pkg: String,
        snapshots: List<ScreenNodeSnapshot>,
        quality: StructuredScreenContext.ScreenQuality,
        now: Long,
    ) {
        if (!keyboardVisible) return
        synchronized(lock) {
            // 相手文が変わったら語の集合（lexicon）も作り直す（相手かな表記同調の材料が
            // 構造化画面にしか無く、画面の語集合が同じだと古い lexicon が残っていた）。
            val prevPartner = structured[pkg]?.second?.let { partnerTextsOf(it) }
            if (prevPartner != partnerTextsOf(snapshots)) revision++
            structured.remove(pkg)
            structured[pkg] = now to snapshots
            structuredQuality.remove(pkg)
            structuredQuality[pkg] = now to quality
            expressionBanks.remove(pkg)
            expressionBanks[pkg] = ExpressionBank.fromSnapshots(snapshots, now)
            while (structured.size > MAX_APPS) structured.remove(structured.keys.first())
            while (structuredQuality.size > MAX_APPS) structuredQuality.remove(structuredQuality.keys.first())
            while (expressionBanks.size > MAX_APPS) expressionBanks.remove(expressionBanks.keys.first())
        }
    }

    /** [pkg] の直近の画面品質（落としたUI数込み、期限内のみ）。診断集計用、数字だけ。 */
    fun structuredQuality(pkg: String, now: Long): StructuredScreenContext.ScreenQuality? = synchronized(lock) {
        val e = structuredQuality[pkg] ?: return@synchronized null
        if (now - e.first > SCREEN_TTL_MS) null else e.second
    }

    /**
     * 相手表記同調の材料になる相手本文。話者分離で相手と確信が高い（[PARTNER_MIN_CONFIDENCE] 以上）
     * ものだけ。自分の文・入力欄・確信の弱い相手判定・UI は含めない（自分の表記に自分で同調しない）。
     */
    const val PARTNER_MIN_CONFIDENCE = 0.65

    fun partnerTextsOf(snapshots: List<ScreenNodeSnapshot>): List<String> =
        snapshots
            .filter {
                it.side == ScreenSide.PARTNER && it.sideConfidence >= PARTNER_MIN_CONFIDENCE &&
                    it.role != ScreenRole.EDITOR && it.role != ScreenRole.UI
            }
            .map { it.text }

    /** [pkg] の構造化画面スナップショット（期限内のみ）。古ければ読み直しも頼む（次回から新しい画面）。 */
    fun structuredScreen(pkg: String, now: Long): List<ScreenNodeSnapshot> = synchronized(lock) {
        requestRefreshIfStaleLocked(pkg, now)
        val e = structured[pkg] ?: return@synchronized emptyList()
        if (now - e.first > SCREEN_TTL_MS) emptyList() else e.second
    }

    /** [pkg] の表現バンク（期限内のみ）。構造化記録が無ければ、画面の語集合から作る（オフライン評価用）。 */
    fun expressionBank(pkg: String, now: Long): ExpressionBank? = synchronized(lock) {
        requestRefreshIfStaleLocked(pkg, now)
        val bank = expressionBanks[pkg]
        if (bank != null && now - bank.capturedAt <= SCREEN_TTL_MS) return@synchronized bank
        val sc = screens[pkg]?.takeIf { now - it.time <= SCREEN_TTL_MS } ?: return@synchronized null
        val texts = sc.text.split('\n').filter { isPlainWordLine(it) }
        if (texts.isEmpty()) null else ExpressionBank.fromTexts(texts, now = sc.time)
    }

    /** 直近に読んだ画面の文の末尾（アプリ名 \u0000 文、メモリだけ）。変換ミスの記録の scr= 列用（2026-12-10）。 */
    @Volatile private var lastScreenRaw: Entry? = null
    private const val SCREEN_TAIL_KEEP = 400

    /** [pkg] の画面の文の末尾 [n] 字（タブ・改行は空白に）。古い・別のアプリ・無しなら ""。 */
    fun screenTextTail(pkg: String, now: Long, n: Int = 100): String {
        val e = lastScreenRaw ?: return ""
        if (now - e.time > SCREEN_TTL_MS) return ""
        val p = e.text.substringBefore('\u0000')
        if (p != pkg) return ""
        return e.text.substringAfter('\u0000').replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').takeLast(n)
    }

    /**
     * [pkg] の画面の文が [screenTextTail] で空になる理由（変換ミスの記録の cap= 列、2026-12-13）。文があれば ""。アプリ名は含めない。
     */
    fun captureStatus(pkg: String, now: Long): String {
        if (!serviceConnected) return "off"
        val e = lastScreenRaw
        if (e != null && e.text.substringBefore('\u0000') == pkg && now - e.time <= SCREEN_TTL_MS) {
            return if (e.text.substringAfter('\u0000').isBlank()) "empty" else ""
        }
        val c = lastCapture ?: return "none"
        val age = (now - c.time) / 1000
        if (c.result != "ok") return c.result.substringBefore(':') + ":${age}s"
        return if (c.pkg != pkg) "other-app:${age}s" else "stale:${age}s"
    }

    // ---- 確認用（設定「画面の文脈の状態」。キーボードが隠れても残す。語そのものは残さない） ----

    /** ユーザー補助の直近の読み取り: 時刻・対象アプリ・結果（ok / 読まなかった理由）・語の数。 */
    class CaptureNote(val time: Long, val pkg: String, val result: String, val words: Int)

    @Volatile var lastCapture: CaptureNote? = null

    /** ユーザー補助が読まなかったとき（理由 [reason]）。 */
    fun noteCaptureSkipped(pkg: String, reason: String, now: Long) {
        lastCapture = CaptureNote(now, pkg, reason, 0)
    }

    /** 直近の文脈ありの変換: 読み・加点した語（数件）・層ごとの語の数（EDITOR/COMMIT/SCREEN/他アプリ）。 */
    class LatticeNote(val input: String, val words: List<String>, val layers: Map<Int, Int>)

    @Volatile var lastLattice: LatticeNote? = null

    /** リランカーが文脈の語を含む 1 位を差し替えようとして止めた回数（[SumireLmGate]）。 */
    @Volatile var rerankKeptContext: Int = 0

    // ---- キーボードの表示とユーザー補助の接続（ユーザー補助はキーボードが出ている間だけ読む） ----

    /** necookey のキーボードが出ている間 true（IMEService の onStartInputView / onFinishInputView）。 */
    @Volatile var keyboardVisible: Boolean = false
        private set
    /** いま入力しているアプリ（EditorInfo.packageName）。ユーザー補助はこのアプリのウィンドウだけ読む。 */
    @Volatile var inputPackage: String = ""
        private set
    /** ユーザー補助サービスが接続中か（設定の状態表示用）。 */
    @Volatile var serviceConnected: Boolean = false

    /** ユーザー補助サービスへの「今すぐ読んで」（接続中だけ入る）。 */
    @Volatile var captureRequester: (() -> Unit)? = null

    /**
     * 最後の読み取りがこれより古ければ、変換・表記同調・S9 相手文の取得時に読み直しを頼む。
     * キーボード開きっぱなしで相手の新着が来たとき、ユーザー補助イベントが合体・取りこぼしに
     * なっても古い画面のまま打たせないため（2026-12-29: 4 秒では新着直後の入力に間に合わず、
     * 構造化画面・表現バンクの取得経路はそもそも読み直しを頼んでいなかった）。
     * 依頼は非同期（メインスレッドへ投げる）なので、その回の変換は従来どおり手元の画面を使い、
     * 次の打鍵・停止時から新しい画面になる。停止時（scheduleS9Marks）は待ち時間の前に頼む。
     */
    const val SCREEN_REFRESH_MS = 1500L

    /** 読み直しの依頼を出す最小間隔。読み取りが失敗し続ける・語が空の画面で打鍵ごとに頼まない。 */
    const val REFRESH_REQUEST_MIN_INTERVAL_MS = 1000L

    private var lastRefreshRequestAt = Long.MIN_VALUE / 2
    private var lastRefreshRequestPkg = ""

    /**
     * [pkg] の画面が古ければユーザー補助に読み直しを頼む（頼んだら true）。
     * 新しさは語の有無でなく最後の読み取り時刻（[lastCapture]）で見る: かなだけの画面は
     * 語集合が空で screens に残らないため、語の有無で見ると打鍵ごとに依頼が飛んでいた。
     */
    fun requestRefreshIfStale(pkg: String, now: Long): Boolean = synchronized(lock) {
        requestRefreshIfStaleLocked(pkg, now)
    }

    private fun requestRefreshIfStaleLocked(pkg: String, now: Long): Boolean {
        if (!keyboardVisible || pkg.isEmpty() || pkg != inputPackage) return false
        val cap = lastCapture
        if (cap != null && cap.pkg == pkg && now - cap.time <= SCREEN_REFRESH_MS) return false
        if (lastRefreshRequestPkg == pkg && now - lastRefreshRequestAt < REFRESH_REQUEST_MIN_INTERVAL_MS) {
            return false
        }
        lastRefreshRequestAt = now
        lastRefreshRequestPkg = pkg
        captureRequester?.invoke()
        return true
    }

    fun onKeyboardShown(pkg: String, now: Long = System.currentTimeMillis()) {
        inputPackage = pkg
        keyboardVisible = true
        lastRefreshRequestAt = now
        lastRefreshRequestPkg = pkg
        // 出た瞬間に 1 回読む（対象アプリのイベントを待つと、変化のない画面では語が空のままだった）
        captureRequester?.invoke()
    }

    /** キーボードが隠れた: 画面の語を捨てる（入力欄の前後・確定の記録は残す）。 */
    fun onKeyboardHidden() {
        keyboardVisible = false
        clearScreen()
    }

    // ---- 確認用の数（メモリだけ。設定の状態表示） ----

    private val recent = ArrayDeque<Boolean>()
    private var recentApplied = 0
    @Volatile private var lastInput: String = ""
    @Volatile private var lastApplied: Boolean = false

    /** リランカー 1 回分: 画面文脈の加点が付いたか [applied]・それで 1 位が変わったか [changedTop]（読み [input]）。 */
    fun noteConversion(input: String, applied: Boolean, changedTop: Boolean) {
        lastInput = input
        lastApplied = applied
        synchronized(lock) {
            // 読みごとの直近の結果（チップの区切り直し・一覧で部分の読みを変換すると lastInput が部分の読みに替わり、
            // 確定時の ctx 列が全体の読みで 0 になっていた。2026-12-13）
            appliedByInput.remove(input)
            appliedByInput[input] = applied
            while (appliedByInput.size > RECENT_INPUTS) appliedByInput.remove(appliedByInput.keys.first())
            recent.addLast(changedTop)
            if (changedTop) recentApplied++
            while (recent.size > RECENT_CONVERSIONS) if (recent.removeFirst()) recentApplied--
        }
    }

    /** 読み [input] の直前の変換で画面文脈の加点が付いたか（変換ミスの記録の ctx 列）。 */
    fun contextAppliedFor(input: String): Boolean =
        if (lastInput == input) lastApplied else synchronized(lock) { appliedByInput[input] == true }

    private val appliedByInput = LinkedHashMap<String, Boolean>()
    private const val RECENT_INPUTS = 32

    data class Stats(
        val serviceConnected: Boolean,
        val keyboardVisible: Boolean,
        val screenWords: Int,
        val editorWords: Int,
        val commitEntries: Int,
        val conversions: Int,
        val changedByContext: Int,
    )

    fun stats(now: Long): Stats = synchronized(lock) {
        val sc = screens.values.filter { now - it.time <= SCREEN_TTL_MS }.sumOf { e -> e.text.split('\n').count { it.isNotEmpty() && isPlainWordLine(it) } }
        val ed = editor?.takeIf { now - it.time <= EDITOR_TTL_MS }?.let { extractWords(it.text).size } ?: 0
        val cm = commits.values.sumOf { q -> q.count { now - it.time <= COMMIT_TTL_MS } }
        Stats(serviceConnected, keyboardVisible, sc, ed, cm, recent.size, recentApplied)
    }

    const val RECENT_CONVERSIONS = 100

    /** 漢字（々 含む）・カタカナ（ー 含む）が 2 字以上続く並び。ひらがな・数字・記号・英字は捨てる。 */
    fun extractWords(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            if (!isKanjiOrKatakana(text[i])) {
                i++
                continue
            }
            var j = i + 1
            while (j < text.length && (isKanjiOrKatakana(text[j]) || text[j] == 'ー')) j++
            if (j - i >= 2) out.add(text.substring(i, j))
            i = j
        }
        // 活用する語の漢字の部分（溜める → 溜、聞いてる → 聞）。語だけで、送り仮名は残さない（2026-11-07: 画面に 溜める が
        // あっても ためる/たまんない が 溜 にならなかった。漢字 2 字以上の並びしか残しておらず、動詞・形容詞が一つも効いていなかった）。
        for (k in stemsOf(text)) out.add(k + STEM_MARK)
        // 独立した漢字 1 字（前の版と・N極と・41文を。前が数字なら数字ごと）。画面の「同音の対」（ScreenPairSelector）だけが使う
        for (k in ContextLexicon.isolatedSinglesOf(text)) out.add(k + SINGLE_MARK)
        // ひらがなだけの語（ねむい・かわいい）。画面の表記に合わせる（ContextLexicon.hiraganaWordsOf、2026-12-13）
        for (h in ContextLexicon.hiraganaWordsOf(text)) out.add(h + HIRA_MARK)
        return out
    }

    /** 語の行（活用語の漢字部・独立 1 字・人名地名の行でない）。 */
    private fun isPlainWordLine(line: String): Boolean =
        !line.endsWith(STEM_MARK) && !line.endsWith(SINGLE_MARK) && !line.endsWith(HIRA_MARK) && !ScreenNames.isEncoded(line)

    /** ひらがなだけの語の印（[ContextLexicon.hiraganaWordsOf]、2026-12-13）。 */
    const val HIRA_MARK = '\uE001'

    /** 独立した漢字 1 字の印（[ContextLexicon.isolatedSinglesOf]、2026-12-08）。 */
    const val SINGLE_MARK = '\uE000'

    /** 語の漢字の部分の印（画面の語の中で、漢字のあとにひらがなが続いた並び）。 */
    const val STEM_MARK = '〜'

    /** [text] の中で、漢字の並び（1 字以上）のすぐあとにひらがなが続くものの漢字の部分。 */
    fun stemsOf(text: String): Set<String> {
        val out = LinkedHashSet<String>()
        var i = 0
        while (i < text.length) {
            if (!isKanji(text[i])) { i++; continue }
            var j = i + 1
            while (j < text.length && isKanji(text[j])) j++
            if (j < text.length && isHiragana(text[j])) out.add(text.substring(i, j))
            i = j
        }
        return out
    }

    /** 語 [token] が「漢字 + ひらがな」（溜める・聞いてる・寝れた）ならその漢字の部分。違えば null。 */
    fun stemOfToken(token: String): String? {
        if (token.isEmpty() || !isKanji(token[0])) return null
        var j = 1
        while (j < token.length && isKanji(token[j])) j++
        if (j >= token.length) return null
        for (k in j until token.length) if (!isHiragana(token[k])) return null
        return token.substring(0, j)
    }

    internal fun isKanji(c: Char): Boolean = c in '\u4E00'..'\u9FFF' || c == '々'
    internal fun isHiragana(c: Char): Boolean = c in 'ぁ'..'ゖ'

    /** 端末を閉じた・設定を切ったときなど。 */
    fun clear() = synchronized(lock) {
        editor = null; editorPkg = ""; editorClean = false; commits.clear(); screens.clear()
        structured.clear(); structuredQuality.clear(); expressionBanks.clear()
        recent.clear(); recentApplied = 0; appliedByInput.clear()
        lastRefreshRequestAt = Long.MIN_VALUE / 2; lastRefreshRequestPkg = ""
        revision++; lexiconCache = null
    }

    fun clearScreen() = synchronized(lock) {
        if (screens.isNotEmpty()) revision++
        screens.clear()
        structured.clear(); structuredQuality.clear(); expressionBanks.clear()
    }

    // ---- ラティスの文脈ノード加点・画面のカタカナ語（ContextLexicon、2026-11-15） ----

    /** 文脈の中身が変わるたびに増える（語の集合の作り直しの合図）。 */
    private var revision = 0L
    private var lexiconCache: ContextLexicon? = null
    private var lexiconPkg: String = ""

    /**
     * [pkg] のいまの文脈の語の集合。文脈が変わったとき・どれかの層の期限が来たときだけ作り直す（変換ごとには作らない）。
     * 何もなければ null。画面の語が古ければユーザー補助に読み直しを頼む（[snapshot] と同じ）。
     */
    fun lexicon(pkg: String, now: Long): ContextLexicon? = synchronized(lock) {
        val scEntry = screens[pkg]
        requestRefreshIfStaleLocked(pkg, now)
        val cached = lexiconCache
        if (cached != null && lexiconPkg == pkg && cached.revision == revision && now < cached.expiresAt) {
            return@synchronized cached.takeIf { !it.isEmpty }
        }
        var expires = Long.MAX_VALUE
        val texts = HashMap<Int, String>()
        editor?.takeIf { editorPkg == pkg && now - it.time <= EDITOR_TTL_MS }?.let {
            texts[ContextLexicon.LAYER_EDITOR] = it.text
            expires = minOf(expires, it.time + EDITOR_TTL_MS)
        }
        commits[pkg]?.filter { now - it.time <= COMMIT_TTL_MS }?.takeIf { it.isNotEmpty() }?.let { list ->
            texts[ContextLexicon.LAYER_COMMIT] = list.joinToString("\n") { it.text }
            expires = minOf(expires, list.minOf { it.time } + COMMIT_TTL_MS)
        }
        val other = commits.entries.filter { it.key != pkg }.flatMap { e -> e.value.filter { now - it.time <= COMMIT_TTL_MS } }
        if (other.isNotEmpty()) {
            texts[ContextLexicon.LAYER_OTHER_COMMIT] = other.joinToString("\n") { it.text }
            expires = minOf(expires, other.minOf { it.time } + COMMIT_TTL_MS)
        }
        var screenStems: List<String> = emptyList()
        var screenSingles: List<String> = emptyList()
        var screenNames: List<ScreenNames.Name> = emptyList()
        var screenHira: List<String> = emptyList()
        scEntry?.takeIf { now - it.time <= SCREEN_TTL_MS }?.let { e ->
            val lines = e.text.split('\n')
            texts[ContextLexicon.LAYER_SCREEN] = lines.filter { isPlainWordLine(it) }.joinToString("\n")
            screenNames = lines.mapNotNull { ScreenNames.decode(it) }
            screenStems = lines.filter { it.endsWith(STEM_MARK) }.map { it.dropLast(1) }
            screenSingles = lines.filter { it.endsWith(SINGLE_MARK) }.map { it.dropLast(1) }
            screenHira = lines.filter { it.endsWith(HIRA_MARK) }.map { it.dropLast(1) }
            expires = minOf(expires, e.time + SCREEN_TTL_MS)
        }
        // 相手かな表記同調（2026-12-29）: 構造化画面の相手本文だけを材料にする。
        // 期限は構造化画面と同じ。相手が推定できない画面では空 = 発火しない。
        var partnerTexts: List<String> = emptyList()
        structured[pkg]?.takeIf { now - it.first <= SCREEN_TTL_MS }?.let { (time, snapshots) ->
            partnerTexts = partnerTextsOf(snapshots)
            if (partnerTexts.isNotEmpty()) expires = minOf(expires, time + SCREEN_TTL_MS)
        }
        val buildT0 = System.nanoTime()
        val built = ContextLexicon.build(
            revision, expires, texts, screenStems, screenSingles, screenNames, screenHira,
            partnerTexts = partnerTexts,
        )
        Phase1Diagnostics.recordLexiconBuild((System.nanoTime() - buildT0) / 1_000_000)
        lexiconCache = built
        lexiconPkg = pkg
        built.takeIf { !it.isEmpty }
    }

    /** 読み [input] の直前の変換で、ラティスの文脈ノード加点が付いたか（GraphBuilder が呼ぶ）。 */
    fun noteLatticeContext(input: String, applied: Boolean, words: List<String> = emptyList()) {
        noteConversion(input, applied, applied)
        val lex = synchronized(lock) { lexiconCache }
        lastLattice = LatticeNote(input, words, lex?.layerCounts().orEmpty())
    }

    /**
     * 確定した表記 [chosen]（最初の表記 [shown]）の、直した部分の語（漢字・カタカナの連続・活用語の漢字部）が各層の文脈の語の集合に
     * あったか。EDITOR / COMMIT（他アプリの確定を含む）/ SCREEN の順の "0"/"1" 3 字（変換ミスの記録の ctxl 列、文字列は残さない）。
     */
    fun contextLayersFor(pkg: String, shown: String, chosen: String, now: Long): String {
        val lex = lexicon(pkg, now) ?: return "000"
        val shownRuns = ContextLexicon.runsOf(shown).toSet()
        val shownStems = ContextLexicon.stemRunsOf(shown)
        val m = lex.layersOf(
            ContextLexicon.runsOf(chosen).filter { it !in shownRuns },
            ContextLexicon.stemRunsOf(chosen).filter { it !in shownStems },
        )
        fun bit(b: Int) = if (m and b != 0) '1' else '0'
        return "${bit(ContextLexicon.LAYER_EDITOR)}${bit(ContextLexicon.LAYER_COMMIT or ContextLexicon.LAYER_OTHER_COMMIT)}${bit(ContextLexicon.LAYER_SCREEN)}"
    }

    /** [pkg] のいまの画面文脈。何もなければ null。期限切れはここで捨てる。 */
    fun snapshot(pkg: String, now: Long): ScreenContextBonus? = synchronized(lock) {
        val ed = editor?.takeIf { editorPkg == pkg && now - it.time <= EDITOR_TTL_MS }?.text.orEmpty()
        val q = commits[pkg]
        q?.removeAll { now - it.time > COMMIT_TTL_MS }
        val cm = q?.joinToString("\n") { it.text }.orEmpty()
        val iter = screens.entries.iterator()
        while (iter.hasNext()) if (now - iter.next().value.time > SCREEN_TTL_MS) iter.remove()
        val scEntry = screens[pkg]
        requestRefreshIfStaleLocked(pkg, now)
        val sc = scEntry?.text.orEmpty()
        // ほかのアプリで最近確定した語（同じ話題をアプリをまたいで打つことが多い）。重みは画面と同じ控えめ。
        val other = commits.entries.filter { it.key != pkg }.flatMap { e -> e.value.filter { now - it.time <= COMMIT_TTL_MS }.map { it.text } }
            .joinToString("\n")
        if (ed.isEmpty() && cm.isEmpty() && sc.isEmpty() && other.isEmpty()) null
        else ScreenContextBonus(editor = ed, commits = cm, screen = sc, otherCommits = other)
    }

    internal fun isKanjiOrKatakana(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c == '々' || c in 'ァ'..'ヺ'
}

/** 画面文脈の文字列（[ScreenContextStore.snapshot]）に基づくリランカースコアへの加点。 */
class ScreenContextBonus(
    private val editor: String,
    private val commits: String,
    private val screen: String,
    private val otherCommits: String = "",
    private val wEditor: Double = W_EDITOR,
    private val wCommit: Double = W_COMMIT,
    private val wScreen: Double = W_SCREEN,
) {
    companion object {
        /** 1 語あたりの加点（リランカーの線形スコアの単位。旧 zenz ゲートのマージン既定 0.5 と同じ尺度）。 */
        const val W_EDITOR = 0.4
        const val W_COMMIT = 0.6
        const val W_SCREEN = 0.3
        const val W_OTHER_COMMIT = 0.3
        const val CAP = 0.8
        // 2026-11-07: 上位 5・差 1.5 では正解が届かず、端末で 1 位を変えたのは 100 回に 1 回未満だった。少し広げる。
        const val TOP_N = 10
        const val MAX_GAP = 2.5
    }

    private fun eligible(token: String): Boolean =
        token.length >= 2 && token.any(ScreenContextStore::isKanjiOrKatakana)

    // 活用する語の漢字の部分（[ScreenContextStore.stemsOf]）。画面の層は語の一覧に印つきで入っている。
    private val editorStems by lazy { ScreenContextStore.stemsOf(editor) }
    private val commitStems by lazy { ScreenContextStore.stemsOf(commits) }
    private val otherStems by lazy { ScreenContextStore.stemsOf(otherCommits) }
    private val screenStems by lazy {
        screen.split('\n').filter { it.endsWith(ScreenContextStore.STEM_MARK) }.map { it.dropLast(1) }.toSet()
    }

    /** 語 [token] の加点（どの層に出てくるかの最大）。活用違い（溜める と 溜まん）は漢字の部分が同じなら同じ語として数える。 */
    fun tokenBonus(token: String): Double {
        val stem = ScreenContextStore.stemOfToken(token)
        if (!eligible(token) && stem == null) return 0.0
        fun has(text: String, stems: () -> Set<String>): Boolean =
            (eligible(token) && text.contains(token)) || (stem != null && stem in stems())
        var b = 0.0
        if (has(commits) { commitStems }) b = maxOf(b, wCommit)
        if (has(editor) { editorStems }) b = maxOf(b, wEditor)
        if (has(screen) { screenStems }) b = maxOf(b, wScreen)
        if (b == 0.0 && has(otherCommits) { otherStems }) b = W_OTHER_COMMIT
        return b
    }

    /**
     * 候補ごとの加点（[scores] と同じ順・長さ）。[tokens] は各候補の語分割（空なら加点なし）。
     * 加点するのは、スコア上位 [TOP_N] 件かつ 1 位との差 [MAX_GAP] 以内の候補で、全候補に共通な語は数えない。
     */
    fun bonuses(tokens: List<List<String>>, scores: DoubleArray): DoubleArray {
        val n = scores.size
        val out = DoubleArray(n)
        if (n < 2) return out
        val order = (0 until n).sortedByDescending { scores[it] }
        val best = scores[order[0]]
        val eligibleIdx = order.take(TOP_N).filter { best - scores[it] <= MAX_GAP }
        if (eligibleIdx.size < 2) return out
        val common = eligibleIdx.map { tokens[it].toSet() }.reduce { a, b -> a intersect b }
        for (i in eligibleIdx) {
            var s = 0.0
            for (t in tokens[i].toSet()) if (t !in common) s += tokenBonus(t)
            out[i] = minOf(s, CAP)
        }
        return out
    }
}
