package com.kazumaproject.markdownhelperkeyboard.ime_service.screen_context

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.Phase1Diagnostics
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenContextStore
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenNodeFilter
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.StructuredScreenContext

/**
 * 画面の文脈（設定「画面の文脈」は既定オン（2026-11-15）。ただしユーザー補助はユーザーが端末の設定で有効にしたときだけ動く）。読む範囲は最小限（2026-11-05 絞り込み）:
 *  - necookey のキーボードが出ている間だけ（[ScreenContextStore.keyboardVisible]）。それ以外のイベントは無視し、隠れたら語を捨てる。
 *  - いま入力しているアプリ（EditorInfo.packageName）のウィンドウだけ。通知・システム UI・ランチャー・ほかのアプリのウィンドウは読まない。
 *  - パスワード管理・銀行・決済・認証アプリ（[isExcludedPackage]）は読まない。パスワード欄・入力欄・このアプリ自身の画面も読まない。
 *  - ボタン・アイコン・定番の UI 語・短い UI のラベルは除き、本文らしいノードを優先して文字数に収める（[ScreenNodeFilter]、2026-12-13）。
 *  - 残すのは漢字・カタカナ 2 字以上の語だけ（[ScreenContextStore.extractWords]）。元の文字列はすぐ捨てる。メモリだけ（3 分）、保存・送信しない。
 *  - 取り出した語は変換のラティス（文脈ノードの加点）とカタカナ語の一時辞書に使う（ContextLexicon、期限は同じ 3 分）。
 * 読み取りは画面の変化から [THROTTLE_MS] 待ってまとめて 1 回。
 */
class ScreenContextAccessibilityService : AccessibilityService() {
    companion object {
        const val PREF_KEY = "screen_context_accessibility_preference"
        // 打鍵中は画面が変わり続けるので、変化が止まってから読む（デバウンス）。
        // 従来は500ms間隔で打鍵の合間にも読み、文字の多い画面で重かった。
        private const val DEBOUNCE_MS = 800L
        /** 画面が変わり続けても（アニメーション・流れるチャット）この時間内には必ず読む。 */
        private const val MAX_WAIT_MS = 2500L
        /** 一時的な読み取り失敗（ウィンドウ遷移中など）の再試行。次のイベントが来ない画面で古いまま止まらない。 */
        private const val RETRY_MS = 700L
        private const val MAX_RETRIES = 2
        /** 1 回に見るノードの数（UI のノードは文字数に数えなくなったので 600 → 1000、2026-12-13）。 */
        private const val MAX_NODES = 400
        /** 選ぶ前に集める文字数の上限（本文だけにしてから [MAX_CHARS] に収める）。 */
        private const val MAX_RAW_CHARS = 3 * ScreenContextStore.MAX_SCREEN_CHARS
        private const val MAX_DEPTH = 40
        private const val MAX_CHARS = ScreenContextStore.MAX_SCREEN_CHARS

        /** 読まないアプリ（パッケージ名に含まれる語）: パスワード管理・銀行・決済・認証。 */
        private val EXCLUDED_KEYWORDS = listOf(
            "bank", "pay", "wallet", "1password", "bitwarden", "keepass", "lastpass", "dashlane", "enpass",
            "authenticator", "password", "credit", "securities", "finance", "crypto",
        )

        /** 接続中のサービス（キーボードが出た瞬間に読み取りを頼むため）。 */
        @Volatile private var instance: java.lang.ref.WeakReference<ScreenContextAccessibilityService>? = null

        /** すぐ 1 回読む（キーボードが出た・画面の語が古い）。サービスが無ければ何もしない。 */
        fun requestCapture() {
            instance?.get()?.scheduleNow()
        }

        fun isExcludedPackage(pkg: String): Boolean {
            val p = pkg.lowercase()
            return EXCLUDED_KEYWORDS.any { p.contains(it) }
        }
    }

    // 読み取り（ノード走査のIPC・解析）はメインスレッドでやらない。
    private val thread = HandlerThread("screen-context").apply { start() }
    private val handler = Handler(thread.looper)
    private var lastNodeHash: Int = 0
    private var lastNodePkg: String = ""
    @Volatile private var scheduled = false
    /** 先送り中の最初のイベント時刻（0 = 先送りなし）。デバウンスの飢餓を防ぐ。 */
    @Volatile private var pendingSince = 0L
    private var lastRun = 0L
    private var retries = 0
    private val runnable = Runnable {
        scheduled = false
        pendingSince = 0L
        lastRun = SystemClock.uptimeMillis()
        captureSafely()
    }

    private fun enabled(): Boolean =
        PreferenceManager.getDefaultSharedPreferences(this).getBoolean(PREF_KEY, true)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = java.lang.ref.WeakReference(this)
        ScreenContextStore.serviceConnected = true
        ScreenContextStore.captureRequester = { requestCapture() }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        ScreenContextStore.serviceConnected = false
        ScreenContextStore.captureRequester = null
        instance = null
        ScreenContextStore.clearScreen()
        return super.onUnbind(intent)
    }

    /** イベントを待たずに読む（キーボードが出ても対象アプリのイベントが来ないと語が空のままだった）。 */
    private fun scheduleNow() {
        retries = 0
        handler.post {
            handler.removeCallbacks(runnable)
            scheduled = false
            lastRun = SystemClock.uptimeMillis()
            captureSafely()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!ScreenContextStore.keyboardVisible) return
        val target = ScreenContextStore.inputPackage
        if (target.isEmpty() || event.packageName?.toString() != target) return
        // 変化が続く間は先送りする（打鍵中に読み取らない）。
        retries = 0
        val now = SystemClock.uptimeMillis()
        if (pendingSince == 0L) pendingSince = now
        val wait = minOf(DEBOUNCE_MS, pendingSince + MAX_WAIT_MS - now).coerceAtLeast(0L)
        scheduled = true
        handler.removeCallbacks(runnable)
        handler.postDelayed(runnable, wait)
    }

    /** 読み取りの結果。一時的な失敗だけ再試行する（対象外・非表示では繰り返さない）。 */
    private enum class CaptureOutcome { DONE, TRANSIENT, PERMANENT }

    private fun captureSafely() {
        val outcome = try {
            capture()
        } catch (e: Exception) {
            ScreenContextStore.noteCaptureSkipped(ScreenContextStore.inputPackage, "error:${e.javaClass.simpleName}", System.currentTimeMillis())
            CaptureOutcome.TRANSIENT
        }
        when (outcome) {
            CaptureOutcome.DONE -> retries = 0
            CaptureOutcome.PERMANENT -> retries = 0
            CaptureOutcome.TRANSIENT -> {
                // 新着の直後はウィンドウが遷移中で読めないことがある。次のイベントを待つと
                // 変化のない画面では古い画面のままになるので、回数を限って読み直す。
                if (retries < MAX_RETRIES && ScreenContextStore.keyboardVisible && !scheduled) {
                    retries++
                    scheduled = true
                    handler.postDelayed(runnable, RETRY_MS)
                }
            }
        }
    }

    private fun capture(): CaptureOutcome {
        val captureT0 = System.nanoTime()
        if (!enabled()) {
            ScreenContextStore.clearScreen()
            return CaptureOutcome.PERMANENT
        }
        val now = System.currentTimeMillis()
        if (!ScreenContextStore.keyboardVisible) {
            ScreenContextStore.noteCaptureSkipped("", "hidden", now)
            return CaptureOutcome.PERMANENT
        }
        val target = ScreenContextStore.inputPackage
        if (target.isEmpty()) {
            ScreenContextStore.noteCaptureSkipped("", "no-target", now)
            return CaptureOutcome.PERMANENT
        }
        if (target == packageName || isExcludedPackage(target)) {
            ScreenContextStore.noteCaptureSkipped(target, "excluded", now)
            return CaptureOutcome.PERMANENT
        }
        // いま入力しているアプリのウィンドウだけ。キーボードが出ていると前面（active）がずれることがあるので、
        // まず対話ウィンドウ一覧からそのアプリの通常ウィンドウを探し、無ければ前面のウィンドウ。
        val root = targetRoot(target) ?: run {
            ScreenContextStore.noteCaptureSkipped(target, "no-window", now)
            return CaptureOutcome.TRANSIENT
        }
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg != target) {
            ScreenContextStore.noteCaptureSkipped(target, "other-window:$pkg", now)
            return CaptureOutcome.TRANSIENT
        }
        // ノードを集めてから本文らしいものだけを選ぶ（ScreenNodeFilter、2026-12-13）。前は木の順に集めて文字数の上限で切っていたので、
        // 画面の下のボタン（コピー・共有・送信 …）や短い UI のラベルが上限と変換ミスの記録の scr= 列を占め、本文の手がかりが押し出されていた。
        val nodeList = ArrayList<ScreenNodeFilter.Node>()
        var rawChars = 0
        var nodes = 0
        var editorPresent = false
        // 祖先情報つきで辿る（2026-12-28）: 吹き出し容器（クリック可能な祖先）の位置と
        // resource-id を文字ノードへ渡す。文字ノード自体が全幅でも容器の寄りで相手/自分が分かる。
        // 不可視の親で子まで捨てない（本文は不可視ノードからは取らない）。
        // 入力欄・パスワードの配下は本文を取らない（editorPresent の有無だけ数える）。
        class Frame(
            val node: AccessibilityNodeInfo,
            val depth: Int,
            val sensitive: Boolean,
            val container: android.graphics.Rect?,
            val containerViewId: String,
        )
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root, 0, false, null, ""))
        while (stack.isNotEmpty()) {
            val frame = stack.removeLast()
            val node = frame.node
            nodes++
            if (nodes > MAX_NODES) break
            // 本文が上限まで集まったら残りの走査は捨てる（IPC の無駄）。
            if (rawChars >= MAX_RAW_CHARS && nodeList.isNotEmpty()) break
            val cls = node.className?.toString().orEmpty()
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            val viewId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
            val sensitive = frame.sensitive || node.isPassword || node.isEditable
            if (node.isEditable && !node.isPassword && node.isVisibleToUser) editorPresent = true
            val isContainer = node.isClickable || node.isLongClickable
            val childContainer = if (isContainer && bounds.width() > 0) bounds else frame.container
            val childContainerId = if (isContainer && viewId.isNotEmpty()) viewId else frame.containerViewId
            if (!sensitive && node.isVisibleToUser && rawChars < MAX_RAW_CHARS) {
                val heading = android.os.Build.VERSION.SDK_INT >= 28 && node.isHeading
                fun addNode(text: String, fromDescription: Boolean) {
                    nodeList.add(ScreenNodeFilter.Node(
                        text, node.isClickable, heading, cls,
                        fromDescription = fromDescription,
                        editable = false, focused = node.isFocused,
                        left = bounds.left, top = bounds.top, right = bounds.right, bottom = bounds.bottom,
                        viewId = viewId, depth = frame.depth, longClickable = node.isLongClickable,
                        containerLeft = frame.container?.left ?: -1,
                        containerTop = frame.container?.top ?: -1,
                        containerRight = frame.container?.right ?: -1,
                        containerBottom = frame.container?.bottom ?: -1,
                        containerViewId = frame.containerViewId,
                    ))
                    rawChars += text.length
                }
                val text = node.text?.toString()
                text?.takeIf { it.isNotBlank() }?.let { addNode(it, false) }
                // Flutter・React Native・一部の WebView は表示の文字を text ではなく contentDescription に出す
                node.contentDescription?.toString()?.takeIf { it.isNotBlank() && it != text }?.let {
                    addNode(it, text.isNullOrBlank())
                }
            }
            if (frame.depth < MAX_DEPTH) {
                for (i in node.childCount - 1 downTo 0) {
                    node.getChild(i)?.let {
                        stack.addLast(Frame(it, frame.depth + 1, sensitive, childContainer, childContainerId))
                    }
                }
            }
        }
        // 前回と同じ画面なら解析・語抽出・lexicon作り直しを省略し、期限だけ延ばす。
        var nodeHash = pkg.hashCode()
        for (n in nodeList) {
            nodeHash = nodeHash * 31 + n.text.hashCode()
            nodeHash = nodeHash * 31 + n.left
            nodeHash = nodeHash * 31 + n.top
        }
        if (nodeHash == lastNodeHash && pkg == lastNodePkg && nodeList.isNotEmpty()) {
            ScreenContextStore.touchScreen(pkg, System.currentTimeMillis())
            Phase1Diagnostics.recordScreenCapture(
                (System.nanoTime() - captureT0) / 1_000_000, nodes, skippedUnchanged = true,
            )
            return CaptureOutcome.DONE
        }
        lastNodeHash = nodeHash
        lastNodePkg = pkg
        val texts = ScreenNodeFilter.select(nodeList, MAX_CHARS)
        // 構造化スナップショット（役割・相手/自分・位置）と表現バンク。
        // 品質（落としたUI数込み）も一緒に保存し、診断集計が実数で見えるようにする。
        val rootBounds = android.graphics.Rect()
        root.getBoundsInScreen(rootBounds)
        val result = StructuredScreenContext.analyze(
            nodeList,
            screenWidth = rootBounds.width(),
            screenLeft = rootBounds.left,
            screenTop = rootBounds.top,
            screenHeight = rootBounds.height(),
            editorPresent = editorPresent,
            now = System.currentTimeMillis(),
            maxChars = MAX_CHARS,
        )
        nodeList.clear()
        ScreenContextStore.recordStructuredScreen(pkg, result.snapshots, result.quality, System.currentTimeMillis())
        // 語だけを残し、元の文字列はここで捨てる（recordScreen が語を取り出す）
        ScreenContextStore.recordScreen(pkg, texts, System.currentTimeMillis())
        Phase1Diagnostics.recordScreenCapture(
            (System.nanoTime() - captureT0) / 1_000_000, nodes,
        )
        return CaptureOutcome.DONE
    }

    private fun targetRoot(target: String): AccessibilityNodeInfo? {
        try {
            for (w in windows) {
                if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val r = w.root ?: continue
                if (r.packageName?.toString() == target) return r
            }
        } catch (_: Exception) {
        }
        return rootInActiveWindow
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(runnable)
        instance = null
        ScreenContextStore.captureRequester = null
        ScreenContextStore.serviceConnected = false
        ScreenContextStore.clearScreen()
        thread.quitSafely()
        super.onDestroy()
    }
}
