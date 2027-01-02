package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

/**
 * 第1期「既定オンへの最短路」の実機確認用集計（2026-12-28）。
 *
 * 画面文・読み・表記そのものは一切保持しない。件数・割合・遅延だけを
 * メモリ内に集計し、[summary] で確認項目ごとの数字を返す。
 * 既定オフ（設定 `necookey_phase1_diagnostics`）。オフの間は記録もしない。
 * 自動採用そのものはここでは行わない（実機確認後に設定既定オフで出す）。
 */
object Phase1Diagnostics {
    const val PREF_KEY = "necookey_phase1_diagnostics"

    /**
     * 集計の保存ファイル名（数字のみ）。保存先は外部ファイル領域
     * （Android/data/io.github.aaaaaisss.necookey/files/）で、ファイル
     * マネージャーから取り出してそのまま貼れる。取れない端末では
     * 内部 files/ に落とす（設定画面の表示・コピーでも読める）。
     */
    const val FILE_NAME = "phase1_diagnostics.txt"

    // Hark案B（打鍵ポーズ×区切り境界）の影集計。既定オフの間は記録しない。
    private val pauseBoundary = PauseBoundaryShadow()

    @Volatile var enabled: Boolean = false
        set(value) {
            field = value
            // オフにしたら進行中の文（照合用の一時文字列含む）を即捨てる。
            if (!value) pauseBoundary.clearRun()
        }

    /** 受け入れ記録の由来（provenance）。長期学習への投入可否は由来で分ける。 */
    enum class Provenance { USER, S9_AUTO, S9_MARK, S9_REJECT, PARTNER, NOTATION }

    private const val MAX_SAMPLES = 512
    // p帯は decide() の閾値 0.3 / 0.5 を境に含む（自動採用候補の校正を見るため）。
    private val P_BUCKETS = listOf(0.0 to 0.3, 0.3 to 0.5, 0.5 to 0.6, 0.6 to 0.8, 0.8 to 1.01)
    private val MARGIN_BUCKETS = listOf(0.0 to 500.0, 500.0 to 1000.0, 1000.0 to 2000.0, 2000.0 to Double.MAX_VALUE)
    // 自動直しの判定 margin 帯（自動の閾値 4000 の上を細かく見る。閾値そのものは変えない）。
    // 2027-01-01 実機: 4000-6000 の戻し率 29.4% / 6000-10000 は 11.8%。
    // 線を動かす前に 4000-5000 / 5000-6000 のどちらで戻しが集中するか分ける。
    private val AUTO_MARGIN_BUCKETS = listOf(
        0.0 to 4000.0, 4000.0 to 5000.0, 5000.0 to 6000.0, 6000.0 to 10000.0,
        10000.0 to 20000.0, 20000.0 to Double.MAX_VALUE,
    )
    private val lock = Any()

    private var screenSamples = 0
    private var screenWithPartner = 0
    private var screenWithPartnerStrong = 0
    private var screenWithSelf = 0
    private var screenChatEvidence = 0
    private var screenEditor = 0
    private var uiNoiseSum = 0.0
    private var sentenceLikeSum = 0.0
    private var sideKnownSum = 0.0
    private var messageSum = 0.0
    private var droppedUiSum = 0.0
    private var fullWidthSum = 0.0
    private var boundsKnownSum = 0.0

    private var decisions = 0
    private var autoAdopt = 0
    private var mark = 0
    private var keepClassical = 0
    private var protectedDecisions = 0
    private var classicalKnown = 0
    private var s9Known = 0
    private var protectionChecks = 0
    private var protectionRunsWith = 0
    private var protectionSpans = 0
    private val protectionSourceCounts = HashMap<String, Int>()
    private val protectedByCounts = HashMap<String, Int>()

    private var pauseRuns = 0
    private var pauseChanged = 0
    private val s9Ms = ArrayList<Long>()
    // S9 遅延の尾（2027-01-01 実機 p50=35ms / p95=505ms）の切り分け: 読み長バケット別。
    private val s9MsByLen = Array(4) { ArrayList<Long>() }
    private val pauseMs = ArrayList<Long>()
    // 画面文脈の重さ（文字が多い画面で極端に重い、2027-01-01）: 読み取り時間・
    // ノード数・不変で省略した回数、lexicon 構築時間。数字のみ。
    private val screenCaptureMs = ArrayList<Long>()
    private val screenCaptureNodes = ArrayList<Long>()
    private var screenCaptureSkippedUnchanged = 0
    private val lexiconBuildMs = ArrayList<Long>()
    // 影計測（リランカー棚卸し）: 段ごとの1位と確定表記の照合。表記はメモリ内だけ。
    private var shadowReading: String? = null
    private var shadowStages: List<Pair<String, String>> = emptyList()
    private val shadowByStage = HashMap<String, IntArray>() // [n, win, changedFromPrev]
    private var shadowAbandoned = 0
    private var shadowLatticePool: List<String> = emptyList()
    private var shadowFinalPool: List<String> = emptyList()
    private var shadowSumirelmPool: List<String> = emptyList()
    // 確定表記のプール内順位（0=不在, 1, 2-5, 6-10, 11-50, 51+）
    private val shadowRecallLattice = IntArray(6)
    private val shadowRecallFinal = IntArray(6)
    private val shadowRecallSumirelm = IntArray(6)
    private var shadowRecallN = 0
    // 打鍵ごとの予測/変換所要ms（読み長バケット別、2026-12-29 長文高速化の実測用）。
    // バケット: <=8 / 9-16 / 17-32 / 33+。数字のみ、サンプル上限は MAX_SAMPLES。
    private val keystrokePredictionMs = Array(4) { ArrayList<Long>() }
    private val keystrokeConversionMs = Array(4) { ArrayList<Long>() }
    private val keystrokeRerankMs = Array(4) { ArrayList<Long>() }
    private val keystrokeStale = IntArray(4)
    private val keystrokePredictionSkipped = IntArray(4)
    private val acceptance = HashMap<Provenance, IntArray>() // [accepted, rejected]

    // ---- 実機受け入れ教師（2026-12-28）----
    // 印が出た区間について、利用者の最終行動を判別器p・marginと結び付けて数える。
    // pending はメモリ内だけ（表記は照合用に保持し、集計ファイル・summaryには出さない）。
    // 確定で確定（finalize）する。印は文の途中で付くので、続きを打って読みが伸びても
    // 共通接頭の中の印は保ち、無関係な読み・印の中の編集でだけ abandoned にする。
    // ACCEPTED / CLASSICAL_KEPT は利用者が明示的に選んだ件だけ。印は「古典もS9も
    // 許容範囲」という提示なので、触らず古典のまま送った件を S9 の敗北と数えると
    // 受け入れ率が実態より低く出る（2027-01-01 実機 n=545 の読み解きで判明）。
    // 触らずに終わった件は PASSIVE_* として分け、明示選択率の分母に入れない。
    // AUTO_KEPT は自動直しが適用されたまま確定した件（弱い受け入れ）。
    enum class TeacherOutcome {
        ACCEPTED, REVERTED, CLASSICAL_KEPT, OTHER, ABANDONED,
        AUTO_KEPT, PASSIVE_CLASSICAL, PASSIVE_S9,
    }

    private class PendingMark(
        val start: Int, val end: Int, var prob: Double,
        var decision: ProtectedSegments.Decision, var margin: Double,
        var spanMarginPresent: Boolean,
        var classicalSurface: String, var s9Surface: String,
        // 古典の語が印の範囲をまたぐ場合の、重なる語全体の表記（照合用）。
        // 範囲内の語だけだと classicalSurface が空・部分になり、確定表記と
        // 照合できず split_neither に落ちていた疑いへの対策。
        var classicalOverlapSurface: String = "",
    ) {
        var provisional: TeacherOutcome? = null
        var everAccepted = false
        // 利用者が印タップ・下段でS9表記を選んだ（自動適用とは別に持つ。機械の取り下げで消さない）。
        var userAccepted = false
        // 自動直し（aiAccept / aiReplaceSpan）でS9表記が適用された（2026-12-30）。適用時点で受け入れ済み扱いにし、
        // その後の古典への戻しを REVERTED と数える。[autoPath]・[autoMargin] は自動直し表の行。
        var autoApplied = false
        var autoPath: String? = null
        var autoMargin: Double = Double.NaN
        // 表示された印ではなく、自動直しだけで生まれた pending（従来の表・shown には数えない）。
        var autoOnly = false
        // 印が付いた後に読みが伸びた・変わった（OTHER の内訳用）。
        var readingChanged = false
        var otherReason: String? = null
    }

    private var teacherReading: String? = null
    private val teacherPending = ArrayList<PendingMark>()
    private var teacherShown = 0
    private var teacherExplicitClassical = 0
    // 確定せずに終わった経路（送信・欄離脱・確定キーで触っていない等）で確定した印の件数（経路名→件数）。
    private val teacherImplicitByRoute = HashMap<String, Int>()
    // abandoned の理由別件数（next_sentence / reading_edited / commit_unrelated 等）。
    // 「確定経路が来ていない」のか「読みが変わって照合を捨てた」のかを実機で切り分ける。
    private val teacherAbandonedByReason = HashMap<String, Int>()
    // [outcome ordinal] 件数。p帯・判定・spanMargin有無・margin帯ごとにも同じ形で持つ。
    private val teacherByOutcome = IntArray(TeacherOutcome.values().size)
    private val teacherByPBucket = Array(P_BUCKETS.size) { IntArray(TeacherOutcome.values().size) }
    private val teacherByDecision = HashMap<ProtectedSegments.Decision, IntArray>()
    private val teacherBySpanMargin = Array(2) { IntArray(TeacherOutcome.values().size) } // 0=absent 1=present
    private val teacherByMargin = Array(MARGIN_BUCKETS.size) { IntArray(TeacherOutcome.values().size) }
    // OTHER の内訳（経路名→件数、2026-12-30）。pick_other=チップで第三の表記を選んだ、
    // exact_neither=印の範囲ちょうどの最終表記がどちらでもない、split_both/split_neither=区切りが変わり
    // 重なる区間に両方含む／どちらも含まない、kana_commit=かな確定など。読みが印の後に伸びた・変わった
    // ものは末尾に +ext。
    private val teacherOtherBy = HashMap<String, Int>()
    // 自動直しの結果（"経路[margin帯]"→[outcome ordinal]）。戻し率 = reverted / (accepted+reverted)。
    private val teacherAuto = HashMap<String, IntArray>()
    private var teacherAutoWithdrawn = 0

    // ---- 修正コスト実測（2026-12-29、Hark検証）----
    // チップに触ってから確定・送信までのタップ数と秒数、下段1画面の表示件数。
    // 読みはセッション照合用にメモリ内だけ置き、集計には数字だけ出す。
    // 「直さず送った」には気づかなかった誤りが混ざるため、ここでは
    // チップに触ったセッションだけを数え、許容したとは解釈しない。
    enum class CorrectionAction {
        CHIP_SELECT, CANDIDATE_PICK, BOUNDARY, UNDO, ADD_WORD, FULL_ALTERNATIVE
    }

    private class PendingCorrection(val reading: String, val firstMs: Long) {
        var lastMs: Long = firstMs
        var taps: Int = 0
        val actions = IntArray(CorrectionAction.values().size)
    }

    private var pendingCorrection: PendingCorrection? = null
    private var correctionSessions = 0
    private var correctionEdited = 0
    private var correctionUnedited = 0
    private var correctionAbandoned = 0
    private var correctionBoundarySessions = 0
    private val correctionTaps = ArrayList<Long>()
    private val correctionMs = ArrayList<Long>()
    private val correctionActiveMs = ArrayList<Long>()
    private val correctionActionCounts = IntArray(CorrectionAction.values().size)
    private val correctionRouteCounts = HashMap<String, Int>()
    private val lowerVisibleSamples = ArrayList<Long>()
    private val lowerTotalSamples = ArrayList<Long>()

    // ---- Hark案D: 送信前の全文チェック（既定オフ）----
    // 提示数・受け入れ数・却下数だけ。文・読み・表記は保持しない。
    // 却下 = 提示したまま次の確定・打鍵・欄離脱で消えた件数（無視と区別できない）。
    private var fullTextRuns = 0
    // ZQNG 後続候補（2026-12-30）: 後続候補の行を出した回数・件数と、そのうち ZQNG 由来の件数、選ばれた数（数字のみ）。
    private var zqLists = 0
    private var zqItems = 0
    private var zqNgramLists = 0
    private var zqNgramItems = 0
    private var zqNgramPicked = 0
    private var zqOtherPicked = 0
    private var fullTextShown = 0
    private var fullTextAccepted = 0
    private var fullTextRejected = 0

    // ---- 予測の当たり率（2027-01-02）----
    // 末尾予測・チップ層・旧履歴・ユーザー辞書などの予測が、表示された／選ばれた／
    // 当たっていたが選ばれなかった／打鍵継続で消えた、を由来ごとに数える。
    // 分母は「表示リストに載った候補件数」（同じ読み・同じ候補集合の再表示は数えない。
    // 読みが変わるたびに前のリストは superseded として閉じる）。
    // 表記は照合用にメモリ内だけに置き、集計には数字だけ出す。
    enum class PredSource { TAIL_DICT, CHIP_LAYER, OLD_HISTORY, USER_DICT, ENGINE, NEXT_WORD, OTHER }

    /** [visible] = 下段の1画面目（先頭 [PREDICTION_VISIBLE_SLOTS] 件）に入っていたか。 */
    data class PredItem(
        val source: PredSource, val surface: String, val commitText: String,
        val visible: Boolean = true,
    )

    // [shown, picked, hitNotPicked, superseded, abandoned, pickedBeyondVisible, lists]
    // shown の分母は1画面目に見えた候補だけ。スクロール先の候補は照合用に保持するが
    // shown には数えず、選ばれたら picked_beyond_visible に分ける。
    private val predBySource = HashMap<PredSource, IntArray>()
    private var predLists = 0

    /** 下段1画面の目安件数（実機 correction_lower_visible: p50=4, p90=5）。 */
    const val PREDICTION_VISIBLE_SLOTS = 5
    private var predPendingReading: String? = null
    private var predPendingItems: List<PredItem> = emptyList()
    private var predPendingPicked: PredItem? = null

    private fun predCounts(source: PredSource): IntArray =
        predBySource.getOrPut(source) { IntArray(7) }

    /** 予測リストが表示された。同じ読み・同じ集合の再表示（リランカー差し替え等）は数えない。 */
    fun notePredictionShown(reading: String, items: List<PredItem>) {
        if (!enabled || reading.isEmpty()) return
        synchronized(lock) {
            if (reading == predPendingReading && items == predPendingItems) return
            closePredictionLocked(abandoned = false)
            // 下段がチップ候補等に替わって予測が表示されていない場合は、
            // 前のリストを閉じるだけ（表示されていない予測を数え続けない）。
            if (items.isEmpty()) return
            predPendingReading = reading
            predPendingItems = items
            predPendingPicked = null
            predLists++
            for (src in items.map { it.source }.distinct()) predCounts(src)[6]++
            for (item in items) if (item.visible) predCounts(item.source)[0]++
        }
    }

    /** 表示中の予測候補がタップで選ばれた（表記か確定文字列が一致したもの）。 */
    fun notePredictionPicked(surface: String, commitText: String) {
        if (!enabled) return
        synchronized(lock) {
            val item = predPendingItems.firstOrNull {
                it.commitText == commitText || it.surface == surface
            } ?: return
            if (predPendingPicked == item) return
            predPendingPicked = item
            if (item.visible) predCounts(item.source)[1]++ else predCounts(item.source)[5]++
        }
    }

    private fun closePredictionLocked(abandoned: Boolean, finalSurface: String? = null) {
        val items = predPendingItems
        if (items.isEmpty()) return
        for (item in items) {
            if (item == predPendingPicked || !item.visible) continue
            val c = predCounts(item.source)
            when {
                // 当たっていたが選ばれなかった: 確定表記が予測の確定文字列そのもの、
                // または予測表記を含む（末尾予測の文節が確定に残った）。
                finalSurface != null && item.surface.isNotEmpty() &&
                    (finalSurface == item.commitText || finalSurface.contains(item.surface)) -> c[2]++
                abandoned -> c[4]++
                else -> c[3]++
            }
        }
        predPendingReading = null
        predPendingItems = emptyList()
        predPendingPicked = null
    }

    // ---- 区切り学習の効き（2027-01-02）----
    // 境界学習が適用された件数、確定まで区切りが維持された件数、再び境界を
    // 直された件数（一般化が外れた証拠）。結合（区切りを外す）と分割（足す）を分ける。
    // 分母は「適用された読みの件数」（同じ読み・同じ区切り変更の再適用は数えない）。
    private var boundaryApplied = 0
    private var boundaryJoinApplied = 0
    private var boundarySplitApplied = 0
    private var boundaryKept = 0
    private var boundaryReedited = 0
    private var boundaryAbandoned = 0
    private var boundaryPendingReading: String? = null
    private var boundaryPendingAdd: Set<Int> = emptySet()
    private var boundaryPendingRemove: Set<Int> = emptySet()
    private var boundaryPendingReedited = false

    /** 境界学習が [reading] の区切りを変えた（[addCuts]=足した区切り、[removeCuts]=外した区切り）。 */
    fun noteBoundaryApplied(reading: String, addCuts: Set<Int>, removeCuts: Set<Int>) {
        if (!enabled || reading.isEmpty() || (addCuts.isEmpty() && removeCuts.isEmpty())) return
        synchronized(lock) {
            if (addCuts == boundaryPendingAdd && removeCuts == boundaryPendingRemove &&
                boundaryPendingReading != null &&
                (reading == boundaryPendingReading || reading.startsWith(boundaryPendingReading!!))
            ) {
                // 読みが伸びて同じ区切りが再適用されただけ。適用・放棄を二重に数えない。
                boundaryPendingReading = reading
                return
            }
            if (boundaryPendingReading != null && boundaryPendingReading != reading) {
                boundaryAbandoned++
            }
            boundaryPendingReading = reading
            boundaryPendingAdd = addCuts
            boundaryPendingRemove = removeCuts
            boundaryPendingReedited = false
            boundaryApplied++
            if (removeCuts.isNotEmpty()) boundaryJoinApplied++
            if (addCuts.isNotEmpty()) boundarySplitApplied++
        }
    }

    private fun resolveBoundaryOnCommitLocked(reading: String?, finalBoundaries: Set<Int>?) {
        val pending = boundaryPendingReading ?: return
        boundaryPendingReading = null
        if (reading == null || finalBoundaries == null ||
            !(reading == pending || reading.startsWith(pending))) {
            boundaryAbandoned++
            return
        }
        if (boundaryPendingReedited) return // 再編集は noteCorrectionAction 側で数え済み
        val addKept = boundaryPendingAdd.all { it in finalBoundaries }
        val removeKept = boundaryPendingRemove.none { it in finalBoundaries }
        if (addKept && removeKept) boundaryKept++ else boundaryAbandoned++
    }

    // ---- チップ手数（2027-01-02）----
    // 候補を選んだときの位置分布と、そこまでのタップ数（修正セッションのタップ数。
    // セッションが無ければ 1 = そのタップだけ）。S9 表記（印・suggestions・先頭表示）
    // かどうかで分ける。位置は 0 / 1 / 2-5 / 6-10 / 11+。
    // [n, pos0, pos1, pos2_5, pos6_10, pos11p, tapsSum]
    private val chipEffortAll = IntArray(7)
    private val chipEffortS9 = IntArray(7)
    private val chipEffortMarkTap = IntArray(7)

    private fun effortBucket(counts: IntArray, position: Int, taps: Int) {
        counts[0]++
        counts[when {
            position <= 0 -> 1
            position == 1 -> 2
            position <= 5 -> 3
            position <= 10 -> 4
            else -> 5
        }]++
        counts[6] += taps.coerceAtLeast(1)
    }

    /** 下段・上段の候補タップ。[position] は表示リスト内の位置、[isS9] は S9 表記か。 */
    fun noteChipEffortPick(position: Int, isS9: Boolean) {
        if (!enabled || position < 0) return
        synchronized(lock) {
            val taps = (pendingCorrection?.taps ?: 0) + 1
            effortBucket(chipEffortAll, position, taps)
            if (isS9) effortBucket(chipEffortS9, position, taps)
        }
    }

    /** 印チップのタップで S9 表記を受け入れた（位置はチップ番号）。 */
    fun noteChipEffortMarkTap(chipIndex: Int) {
        if (!enabled || chipIndex < 0) return
        synchronized(lock) {
            val taps = (pendingCorrection?.taps ?: 0) + 1
            effortBucket(chipEffortMarkTap, chipIndex, taps)
            effortBucket(chipEffortS9, chipIndex, taps)
        }
    }

    fun reset() = synchronized(lock) {
        screenSamples = 0; screenWithPartner = 0; screenWithPartnerStrong = 0
        screenWithSelf = 0; screenChatEvidence = 0; screenEditor = 0
        uiNoiseSum = 0.0; sentenceLikeSum = 0.0; sideKnownSum = 0.0
        messageSum = 0.0; droppedUiSum = 0.0; fullWidthSum = 0.0; boundsKnownSum = 0.0
        decisions = 0; autoAdopt = 0; mark = 0; keepClassical = 0
        protectedDecisions = 0; classicalKnown = 0; s9Known = 0
        protectionChecks = 0; protectionRunsWith = 0; protectionSpans = 0
        protectionSourceCounts.clear(); protectedByCounts.clear()
        pauseRuns = 0; pauseChanged = 0
        s9Ms.clear(); s9MsByLen.forEach { it.clear() }; pauseMs.clear(); acceptance.clear()
        screenCaptureMs.clear(); screenCaptureNodes.clear(); screenCaptureSkippedUnchanged = 0
        lexiconBuildMs.clear()
        successorShadowN = 0; successorShadowHit = 0; successorShadowParticleN = 0; successorShadowParticleHit = 0
        successorShadowContentN = 0; successorShadowContentHit = 0
        judgeOutcome.clear()
        shadowReading = null; shadowStages = emptyList(); shadowByStage.clear(); shadowAbandoned = 0
        shadowLatticePool = emptyList(); shadowFinalPool = emptyList()
        shadowSumirelmPool = emptyList()
        shadowRecallLattice.fill(0); shadowRecallFinal.fill(0)
        shadowRecallSumirelm.fill(0); shadowRecallN = 0
        keystrokePredictionMs.forEach { it.clear() }
        keystrokeConversionMs.forEach { it.clear() }
        keystrokeRerankMs.forEach { it.clear() }
        keystrokeStale.fill(0); keystrokePredictionSkipped.fill(0)
        teacherReading = null; teacherPending.clear()
        teacherShown = 0; teacherExplicitClassical = 0; teacherImplicitByRoute.clear()
        teacherAbandonedByReason.clear()
        teacherByOutcome.fill(0)
        teacherByPBucket.forEach { it.fill(0) }
        teacherByDecision.clear()
        teacherBySpanMargin.forEach { it.fill(0) }
        teacherByMargin.forEach { it.fill(0) }
        teacherOtherBy.clear(); teacherAuto.clear(); teacherAutoWithdrawn = 0
        pendingCorrection = null
        correctionSessions = 0; correctionEdited = 0
        correctionUnedited = 0; correctionAbandoned = 0
        correctionBoundarySessions = 0
        correctionTaps.clear(); correctionMs.clear(); correctionActiveMs.clear()
        correctionActionCounts.fill(0); correctionRouteCounts.clear()
        lowerVisibleSamples.clear(); lowerTotalSamples.clear()
        fullTextRuns = 0; fullTextShown = 0; fullTextAccepted = 0; fullTextRejected = 0
        zqLists = 0; zqItems = 0; zqNgramLists = 0; zqNgramItems = 0; zqNgramPicked = 0; zqOtherPicked = 0
        predBySource.clear(); predLists = 0
        predPendingReading = null; predPendingItems = emptyList(); predPendingPicked = null
        boundaryApplied = 0; boundaryJoinApplied = 0; boundarySplitApplied = 0
        boundaryKept = 0; boundaryReedited = 0; boundaryAbandoned = 0
        boundaryPendingReading = null; boundaryPendingAdd = emptySet()
        boundaryPendingRemove = emptySet(); boundaryPendingReedited = false
        chipEffortAll.fill(0); chipEffortS9.fill(0); chipEffortMarkTap.fill(0)
        pauseBoundary.reset()
    }

    // ---- Hark案B: 打鍵ポーズ×区切り境界（影、既定オフ） ----
    // 詳細と限界は PauseBoundaryShadow のコメント参照。罰・表示・確定には使わない。

    /** 読みが変わるたびに呼ぶ。オフの間は何も保持しない。 */
    fun noteReadingForPauseBoundary(reading: String, nowMs: Long) {
        if (!enabled) {
            pauseBoundary.clearRun()
            return
        }
        pauseBoundary.noteReading(reading, nowMs)
    }

    /**
     * 文の確定時に、確定境界（読み位置の内側境界）と照合する。
     * 境界が特定できない経路は [boundaries] = null（境界なしとは区別する）。
     */
    fun finishPauseBoundary(readingLength: Int, boundaries: Set<Int>?, route: String) {
        if (!enabled) {
            pauseBoundary.clearRun()
            return
        }
        pauseBoundary.finish(readingLength, boundaries, route)
    }

    /** かな確定・部分確定など、照合せず文を閉じる経路。 */
    fun discardPauseBoundary(reason: String, seedBaseline: Boolean) {
        if (!enabled) {
            pauseBoundary.clearRun()
            return
        }
        pauseBoundary.discard(reason, seedBaseline)
    }

    /** パスワード欄・非日本語入力など、記録自体を止める場面で進行中の文を捨てる。 */
    fun clearPauseBoundaryRun() {
        pauseBoundary.clearRun()
    }

    fun recordScreen(q: StructuredScreenContext.ScreenQuality) {
        if (!enabled) return
        synchronized(lock) {
            screenSamples++
            if (q.hasPartner) screenWithPartner++
            if (q.hasPartnerStrong) screenWithPartnerStrong++
            if (q.selfNodes > 0) screenWithSelf++
            if (q.chatEvidence) screenChatEvidence++
            if (q.editorPresent) screenEditor++
            uiNoiseSum += q.uiNoiseRatio
            sentenceLikeSum += q.sentenceLikeRatio
            messageSum += q.messageNodes
            droppedUiSum += q.droppedUiNodes
            fullWidthSum += q.fullWidthRatio
            boundsKnownSum += q.boundsKnownRatio
            val sides = q.partnerNodes + q.selfNodes + q.unknownSideNodes
            if (sides > 0) sideKnownSum += (q.partnerNodes + q.selfNodes).toDouble() / sides
        }
    }

    fun recordDecisions(list: List<S9Discriminator.ShadowDecision>) {
        if (!enabled || list.isEmpty()) return
        synchronized(lock) {
            for (d in list) {
                decisions++
                when (d.decision) {
                    ProtectedSegments.Decision.AUTO_ADOPT -> autoAdopt++
                    ProtectedSegments.Decision.MARK -> mark++
                    ProtectedSegments.Decision.KEEP_CLASSICAL -> keepClassical++
                }
                if (d.protected) protectedDecisions++
                for (src in d.protectedBy) {
                    protectedByCounts[src] = (protectedByCounts[src] ?: 0) + 1
                }
                if (d.classicalRecordKnown) classicalKnown++
                if (d.s9RecordKnown) s9Known++
            }
        }
    }

    /**
     * S9を走らせた文ごとの保護範囲チェック。食い違いが無くても数えるので、
     * 「保護範囲自体が取れていない」のか「食い違いが保護区間に無かった」のか
     * 診断で切り分けられる（protected=0 の切り分け、2026-12-28）。
     * [sourceCounts] は範囲ごとの根拠の件数（learned_dictionary 等）。
     */
    fun recordProtectionCheck(spanCount: Int, sourceCounts: Map<String, Int>) {
        if (!enabled) return
        synchronized(lock) {
            protectionChecks++
            if (spanCount > 0) protectionRunsWith++
            protectionSpans += spanCount
            for ((src, n) in sourceCounts) {
                protectionSourceCounts[src] = (protectionSourceCounts[src] ?: 0) + n
            }
        }
    }

    fun recordS9Ms(ms: Long, readingLength: Int = 0) {
        if (!enabled || ms < 0) return
        synchronized(lock) {
            if (s9Ms.size < MAX_SAMPLES) s9Ms += ms
            val b = keystrokeBucket(readingLength)
            if (s9MsByLen[b].size < MAX_SAMPLES) s9MsByLen[b] += ms
        }
    }

    /** 画面読み取り1回分（時間・ノード数）。不変で省略した回は [skippedUnchanged]。 */
    fun recordScreenCapture(ms: Long, nodes: Int, skippedUnchanged: Boolean = false) {
        if (!enabled) return
        synchronized(lock) {
            if (skippedUnchanged) screenCaptureSkippedUnchanged++
            if (ms >= 0 && screenCaptureMs.size < MAX_SAMPLES) screenCaptureMs += ms
            if (nodes >= 0 && screenCaptureNodes.size < MAX_SAMPLES) {
                screenCaptureNodes += nodes.toLong()
            }
        }
    }

    fun recordLexiconBuild(ms: Long) {
        if (!enabled || ms < 0) return
        synchronized(lock) { if (lexiconBuildMs.size < MAX_SAMPLES) lexiconBuildMs += ms }
    }

    /** 影計測: 段ごとの1位（表示は変えない）。確定時に [resolveShadowOnCommit] で照合する。 */
    fun noteShadowStages(
        reading: String,
        stages: List<Pair<String, String>>,
        latticePool: List<String> = emptyList(),
        finalPool: List<String> = emptyList(),
        sumirelmPool: List<String> = emptyList(),
    ) {
        if (!enabled || stages.isEmpty()) return
        synchronized(lock) {
            shadowReading = reading
            shadowStages = stages
            shadowLatticePool = latticePool
            shadowFinalPool = finalPool
            shadowSumirelmPool = sumirelmPool
        }
    }

    private fun rankBucket(rank: Int): Int = when {
        rank < 0 -> 0
        rank == 0 -> 1
        rank < 5 -> 2
        rank < 10 -> 3
        rank < 50 -> 4
        else -> 5
    }

    /** 確定表記 [finalSurface] と段ごとの1位を照合する。読みが合わなければ abandoned。 */
    fun resolveShadowOnCommit(reading: String?, finalSurface: String) {
        if (!enabled) return
        synchronized(lock) {
            val stages = shadowStages
            if (stages.isEmpty()) return
            val pending = shadowReading
            shadowReading = null
            shadowStages = emptyList()
            if (reading == null || pending == null ||
                !(reading == pending || reading.startsWith(pending))
            ) {
                shadowAbandoned++
                return
            }
            var prev: String? = null
            for ((stage, top) in stages) {
                val c = shadowByStage.getOrPut(stage) { IntArray(3) }
                c[0]++
                if (top == finalSurface) c[1]++
                if (prev != null && top != prev) c[2]++
                prev = top
            }
            // リランカーの目的は候補の中に答えを入れること。確定表記の
            // プール内順位を、ラティス順と最終順で比べる（読みが伸びた
            // 場合はプールが古い読みのものなので、完全一致のときだけ）。
            if (reading == pending && shadowFinalPool.isNotEmpty()) {
                shadowRecallN++
                shadowRecallLattice[rankBucket(shadowLatticePool.indexOf(finalSurface))]++
                shadowRecallFinal[rankBucket(shadowFinalPool.indexOf(finalSurface))]++
                shadowRecallSumirelm[rankBucket(shadowSumirelmPool.indexOf(finalSurface))]++
            }
            shadowLatticePool = emptyList()
            shadowFinalPool = emptyList()
            shadowSumirelmPool = emptyList()
        }
    }

    fun recordPause(ms: Long, topChanged: Boolean) {
        if (!enabled) return
        synchronized(lock) {
            pauseRuns++
            if (topChanged) pauseChanged++
            if (ms >= 0 && pauseMs.size < MAX_SAMPLES) pauseMs += ms
        }
    }

    private fun keystrokeBucket(readingLength: Int): Int = when {
        readingLength <= 8 -> 0
        readingLength <= 16 -> 1
        readingLength <= 32 -> 2
        else -> 3
    }

    /**
     * 1打鍵分の予測/変換所要ms（読み長バケット別）。片方だけ測れた場合は
     * 他方を null にする（予測の時点で古くなって捨てた打鍵は変換サンプルが無い）。
     * [predictionEngineSkipped] は長文で予測エンジンを省略した打鍵で、予測を
     * 記録する呼び出しでだけ渡す（17-32帯が20字の閾値をまたぐため内訳が要る）。
     * オフの間は記録しない。
     */
    fun recordKeystrokeLatency(
        readingLength: Int,
        predictionMs: Long? = null,
        conversionMs: Long? = null,
        predictionEngineSkipped: Boolean = false,
        rerankMs: Long? = null,
    ) {
        if (!enabled || readingLength <= 0) return
        synchronized(lock) {
            val b = keystrokeBucket(readingLength)
            if (predictionMs != null && predictionMs >= 0 &&
                keystrokePredictionMs[b].size < MAX_SAMPLES
            ) {
                keystrokePredictionMs[b] += predictionMs
            }
            if (conversionMs != null && conversionMs >= 0 &&
                keystrokeConversionMs[b].size < MAX_SAMPLES
            ) {
                keystrokeConversionMs[b] += conversionMs
            }
            if (rerankMs != null && rerankMs >= 0 &&
                keystrokeRerankMs[b].size < MAX_SAMPLES
            ) {
                keystrokeRerankMs[b] += rerankMs
            }
            if (predictionEngineSkipped) keystrokePredictionSkipped[b]++
        }
    }

    /** 計算が終わった時点で古い打鍵になっていて結果を捨てた回数（読み長バケット別）。 */
    fun recordKeystrokeStale(readingLength: Int) {
        if (!enabled || readingLength <= 0) return
        synchronized(lock) { keystrokeStale[keystrokeBucket(readingLength)]++ }
    }

    /** 自動採用・印選択などの受け入れ/却下を由来つきで数える（本文は残さない）。 */
    fun recordAcceptance(provenance: Provenance, accepted: Boolean) {
        if (!enabled) return
        synchronized(lock) {
            val a = acceptance.getOrPut(provenance) { IntArray(2) }
            a[if (accepted) 0 else 1]++
        }
    }


    /** 読み同士の共通接頭の長さ。印の範囲がここに収まれば位置は変わっていない。 */
    private fun commonPrefixLength(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }

    /**
     * 印が表示された文の教師収集を開始する。[shownSpans] は実際に表示された印の範囲
     * （保護区間は表示されないのでラベルは付かない）。表記は照合用にメモリ内だけに置く。
     *
     * 印は打鍵が停止判定（150ms）止まった時点で付くので、たいてい
     * 文の途中（接頭の読み）で表示され、その後続きを打って読みが伸びる。読みが
     * 変わっただけで前回の印を abandoned にすると、通常の打ち方ではほぼ全件が
     * abandoned になる（実機 95/98、2026-12-29）。そのため、共通接頭の中に収まる
     * 印（位置が変わっていない印）は読みが伸びても・末尾が消えても・印より後ろが
     * 編集されても pending のまま保ち、確定時に最終表記でラベルを決める。
     * 同じ範囲に印が付き直した場合は最新の判定で更新し、shown は二重に数えない
     * （利用者が既に操作した印は、操作対象だった表記のまま保つ）。
     * 共通接頭の外に出た印（印の中・前が編集された）と、無関係な読みの印だけを
     * abandoned にする。
     */
    fun beginTeacher(
        reading: String,
        decisions: List<S9Discriminator.ShadowDecision>,
        shownSpans: Set<Pair<Int, Int>>,
    ) {
        if (!enabled) return
        synchronized(lock) {
            val labelable = decisions.filter { !it.protected && (it.start to it.end) in shownSpans }
            switchTeacherReadingLocked(reading)
            for (d in labelable) {
                val existing = teacherPending.firstOrNull { it.start == d.start && it.end == d.end }
                if (existing == null) {
                    teacherPending += PendingMark(
                        d.start, d.end, d.prob, d.decision, d.margin,
                        d.spanMargin != null, d.classicalSurface, d.s9Surface,
                        d.classicalOverlapSurface,
                    )
                    teacherShown++
                } else if (existing.provisional == null && !existing.everAccepted) {
                    // 同じ範囲への付き直し: 最新の印（判定・表記）で更新する。
                    existing.prob = d.prob
                    existing.decision = d.decision
                    existing.margin = d.margin
                    existing.spanMarginPresent = d.spanMargin != null
                    existing.classicalSurface = d.classicalSurface
                    existing.s9Surface = d.s9Surface
                    existing.classicalOverlapSurface = d.classicalOverlapSurface
                }
            }
        }
    }

    private fun switchTeacherReadingLocked(reading: String) {
        val prev = teacherReading
        if (prev != null && teacherPending.isNotEmpty()) {
            val common = commonPrefixLength(prev, reading)
            val stale = teacherPending.filter { it.end > common }
            if (stale.isNotEmpty()) {
                finalizeTeacherLocked(stale, { TeacherOutcome.ABANDONED }) {
                    if (common == 0) "next_sentence" else "reading_edited"
                }
            }
            if (prev != reading) teacherPending.forEach { it.readingChanged = true }
        }
        teacherReading = reading
    }

    /**
     * 自動直しが [start, end) にS9表記を適用した（2026-12-30）。表示された印の pending があれば
     * 受け入れ済み扱いにし、無ければ自動直し表だけに数える pending を作る。[path] は
     * "accept"（チップ単位の自動採用）／"replace"（判定の範囲置換）、[margin] は判定の差（無ければ NaN）。
     * 最終ラベルは従来どおり確定時に決まり、古典表記に戻されていれば REVERTED になる。
     */
    fun noteTeacherAutoApplied(
        reading: String, start: Int, end: Int, path: String, margin: Double,
        classicalSurface: String, s9Surface: String,
    ) {
        if (!enabled) return
        synchronized(lock) {
            switchTeacherReadingLocked(reading)
            val m = teacherPending.firstOrNull { it.start == start && it.end == end }
                ?: PendingMark(
                    start, end, Double.NaN, ProtectedSegments.Decision.AUTO_ADOPT, Double.NaN,
                    false, classicalSurface, s9Surface,
                ).also { it.autoOnly = true; teacherPending += it }
            if (m.autoApplied) return
            m.autoApplied = true
            m.everAccepted = true
            m.autoPath = path
            m.autoMargin = margin
            if (m.classicalSurface.isEmpty()) m.classicalSurface = classicalSurface
            if (m.s9Surface.isEmpty()) m.s9Surface = s9Surface
        }
    }

    /** S9 自身が自動直しを取り下げた（範囲の S9 表記が古典表記に戻った）。利用者の戻しとは数えない。 */
    fun noteTeacherAutoWithdrawn(start: Int, end: Int) {
        if (!enabled) return
        synchronized(lock) {
            for (m in teacherPending) {
                if (!m.autoApplied || m.start < start || m.end > end) continue
                m.autoApplied = false
                m.everAccepted = m.userAccepted
                teacherAutoWithdrawn++
                if (m.autoOnly) teacherPending.remove(m)
                break
            }
        }
    }

    /**
     * チップの表記が変わったときの暫定ラベル。[s9ChipSurface] は印チップのS9表記
     * （受け入れ後は null）、[classicalChipSurface] は受け入れ前の古典表記。
     * 最終ラベルは確定時に決まる（受け入れてから戻せば REVERTED）。
     */
    fun noteTeacherPick(
        chipStart: Int, chipEnd: Int, picked: String,
        s9ChipSurface: String?, classicalChipSurface: String?,
    ) {
        if (!enabled) return
        synchronized(lock) {
            for (m in teacherPending) {
                if (m.start < chipStart || m.end > chipEnd) continue
                m.provisional = when {
                    s9ChipSurface != null && picked == s9ChipSurface -> {
                        m.everAccepted = true; m.userAccepted = true; TeacherOutcome.ACCEPTED
                    }
                    classicalChipSurface != null && picked == classicalChipSurface ->
                        if (m.everAccepted) TeacherOutcome.REVERTED else TeacherOutcome.CLASSICAL_KEPT
                    else -> TeacherOutcome.OTHER.also { m.otherReason = "pick_other" }
                }
            }
        }
    }

    /** 下段で古典表記を明示的に選んだ。触らずに古典のまま終わった件（PASSIVE）と分ける。 */
    fun noteTeacherExplicitClassical(chipStart: Int, chipEnd: Int) {
        if (!enabled) return
        synchronized(lock) {
            for (m in teacherPending) {
                if (m.start < chipStart || m.end > chipEnd || m.everAccepted) continue
                teacherExplicitClassical++
                if (m.provisional == null) m.provisional = TeacherOutcome.CLASSICAL_KEPT
            }
        }
    }

    /**
     * 確定時の最終ラベル確定。[finalChips] は (読みの開始, 終了, 表記) で、読み全体を
     * 隙間なく覆う区間（チップ・候補の変換区間・文節）。暫定ラベルがあればそれを、
     * 無ければ印の範囲を覆う区間の表記を繋いで照合する（印が区間をまたいでも、
     * 全体候補 1 区間でも同じ）。区切りが変わって印の範囲をちょうど覆えない場合は、
     * 印に重なる区間の表記に古典／S9 のどちらが含まれるかで分ける（両方・どちらも
     * 無ければ OTHER）。覆う区間自体が無ければ古典のままとして数える。
     *
     * [reading] は確定した読み全体。印は文の途中の接頭で付くことが多いので、
     * 確定読みが印の読みより長くても（続きを打って送信）、共通接頭の中に収まる印は
     * そのまま照合する。共通接頭の外の印（印の中・前が編集された／末尾削除で
     * 消えた範囲）は、この確定のものとは言えないので ABANDONED にする
     * （次文の確定で前文を受け入れ／却下と誤って数えないための歯止めは残す）。
     * [implicitRoute] は確定操作なしで終わった経路名（送信・欄離脱など）。
     * 実際にラベルが確定した印の件数だけを集計に残す。
     */
    fun resolveTeacherOnCommit(
        finalChips: List<Triple<Int, Int, String>>,
        reading: String? = null,
        implicitRoute: String? = null,
    ) {
        if (!enabled) { synchronized(lock) { teacherPending.clear(); teacherReading = null }; return }
        resolveShadowOnCommit(reading, finalChips.joinToString("") { it.third })
        synchronized(lock) {
            closePredictionLocked(
                abandoned = false,
                finalSurface = finalChips.joinToString("") { it.third },
            )
            resolveBoundaryOnCommitLocked(
                reading,
                finalChips.map { it.second }.filter { it > 0 }.toSet(),
            )
        }
        synchronized(lock) {
            val common = if (reading != null && teacherReading != null) {
                commonPrefixLength(teacherReading!!, reading)
            } else {
                Int.MAX_VALUE
            }
            if (implicitRoute != null) {
                val resolved = teacherPending.count { it.end <= common }
                if (resolved > 0) {
                    teacherImplicitByRoute[implicitRoute] =
                        (teacherImplicitByRoute[implicitRoute] ?: 0) + resolved
                }
            }
            finalizeTeacherLocked(
                outcomeOf = { m ->
                    if (m.end > common) {
                        TeacherOutcome.ABANDONED
                    } else {
                        m.provisional ?: run {
                            val covering = finalChips
                                .filter { it.first >= m.start && it.second <= m.end }
                                .sortedBy { it.first }
                            val surface = if (covering.isNotEmpty() &&
                                covering.first().first == m.start && covering.last().second == m.end &&
                                covering.zipWithNext().all { (a, b) -> a.second == b.first }
                            ) {
                                covering.joinToString("") { it.third }
                            } else {
                                null
                            }
                            if (surface != null) {
                                when (surface) {
                                    m.classicalSurface -> classicalOutcome(m)
                                    m.s9Surface -> s9Outcome(m)
                                    else -> TeacherOutcome.OTHER.also { m.otherReason = "exact_neither" }
                                }
                            } else {
                                // 区切りが変わって印の範囲をちょうど覆えない（文が伸びて
                                // 区間が合体した等）。重なる区間の表記で切り分ける。
                                val overlapping = finalChips
                                    .filter { it.first < m.end && it.second > m.start }
                                    .sortedBy { it.first }
                                if (overlapping.isEmpty()) {
                                    classicalOutcome(m)
                                } else {
                                    val joined = overlapping.joinToString("") { it.third }
                                    val hasClassical = (m.classicalSurface.isNotEmpty() &&
                                        joined.contains(m.classicalSurface)) ||
                                        (m.classicalOverlapSurface.isNotEmpty() &&
                                            joined.contains(m.classicalOverlapSurface))
                                    val hasS9 = m.s9Surface.isNotEmpty() &&
                                        joined.contains(m.s9Surface)
                                    when {
                                        hasS9 && !hasClassical -> s9Outcome(m)
                                        hasClassical && !hasS9 -> classicalOutcome(m)
                                        else -> TeacherOutcome.OTHER.also {
                                            m.otherReason = when {
                                                hasS9 -> "split_both"
                                                m.classicalSurface.isEmpty() &&
                                                    m.classicalOverlapSurface.isEmpty() ->
                                                    "split_neither_no_classical"
                                                // 最終表記が古典/S9と漢字を共有する（送り仮名・
                                                // 区切り違い）か、第三の表記に化けたかを分ける。
                                                joined.any { c ->
                                                    c in '\u4E00'..'\u9FFF' &&
                                                        (c in m.classicalOverlapSurface ||
                                                            c in m.classicalSurface ||
                                                            c in m.s9Surface)
                                                } -> "split_neither_partial"
                                                else -> "split_neither_third"
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                abandonedReasonOf = { if (common == 0) "commit_unrelated" else "reading_edited" },
            )
            teacherReading = null
        }
    }

    /**
     * かな確定など、チップ表記で確定しなかった場合（共通接頭の中の印は全て OTHER）。
     * [reading] の照合は [resolveTeacherOnCommit] と同じ。
     */
    fun resolveTeacherOther(reading: String? = null) {
        if (!enabled) { synchronized(lock) { teacherPending.clear(); teacherReading = null }; return }
        synchronized(lock) {
            closePredictionLocked(abandoned = true)
            resolveBoundaryOnCommitLocked(reading, null)
        }
        synchronized(lock) {
            val common = if (reading != null && teacherReading != null) {
                commonPrefixLength(teacherReading!!, reading)
            } else {
                Int.MAX_VALUE
            }
            finalizeTeacherLocked(
                outcomeOf = { m ->
                    if (m.end > common) {
                        TeacherOutcome.ABANDONED
                    } else {
                        TeacherOutcome.OTHER.also { if (m.otherReason == null) m.otherReason = "kana_commit" }
                    }
                },
                abandonedReasonOf = { if (common == 0) "other_unrelated" else "reading_edited" },
            )
            teacherReading = null
        }
    }

    /** チップ修正の1タップ。同じ文の続き（読みが前後関係）なら同じセッション。 */
    fun noteCorrectionAction(reading: String, action: CorrectionAction, nowMs: Long) {
        if (!enabled || reading.isEmpty()) return
        synchronized(lock) {
            val pending = pendingCorrection
            if (pending != null && pending.reading != reading &&
                !reading.startsWith(pending.reading) && !pending.reading.startsWith(reading)
            ) {
                finishCorrectionLocked(edited = null, route = "abandoned", nowMs = pending.lastMs)
            }
            if (action == CorrectionAction.BOUNDARY &&
                boundaryPendingReading != null && !boundaryPendingReedited &&
                (reading == boundaryPendingReading ||
                    reading.startsWith(boundaryPendingReading!!) ||
                    boundaryPendingReading!!.startsWith(reading))
            ) {
                boundaryPendingReedited = true
                boundaryReedited++
            }
            val cur = pendingCorrection ?: PendingCorrection(reading, nowMs).also {
                pendingCorrection = it
                correctionSessions++
            }
            cur.lastMs = maxOf(cur.lastMs, nowMs)
            cur.taps++
            cur.actions[action.ordinal]++
        }
    }

    /**
     * 修正セッションの終了（確定・未確定送信・かな確定など）。
     * [edited] は最終表記が1位と違うか。読みが違うセッションは abandoned。
     */
    fun finishCorrection(reading: String?, edited: Boolean, route: String, nowMs: Long) {
        if (!enabled) { synchronized(lock) { pendingCorrection = null }; return }
        synchronized(lock) {
            val pending = pendingCorrection ?: return
            if (reading != null && pending.reading != reading &&
                !reading.startsWith(pending.reading) && !pending.reading.startsWith(reading)
            ) {
                finishCorrectionLocked(edited = null, route = "abandoned", nowMs = pending.lastMs)
            } else {
                finishCorrectionLocked(edited = edited, route = route, nowMs = nowMs)
            }
        }
    }

    private fun finishCorrectionLocked(edited: Boolean?, route: String, nowMs: Long) {
        val pending = pendingCorrection ?: return
        pendingCorrection = null
        correctionRouteCounts[route] = (correctionRouteCounts[route] ?: 0) + 1
        for (i in pending.actions.indices) {
            correctionActionCounts[i] += pending.actions[i]
        }
        if (pending.actions[CorrectionAction.BOUNDARY.ordinal] > 0) {
            correctionBoundarySessions++
        }
        when (edited) {
            null -> correctionAbandoned++
            true -> {
                correctionEdited++
                if (correctionTaps.size < MAX_SAMPLES) correctionTaps += pending.taps.toLong()
                if (correctionMs.size < MAX_SAMPLES) {
                    correctionMs += (nowMs - pending.firstMs).coerceAtLeast(0)
                }
                if (correctionActiveMs.size < MAX_SAMPLES) {
                    correctionActiveMs += (pending.lastMs - pending.firstMs).coerceAtLeast(0)
                }
            }
            false -> correctionUnedited++
        }
    }

    /** 下段候補の1画面表示件数（スクロール位置0で見えている分）と総数。 */
    /** 全文チェックを1回走らせた（提示0件も含む）。数字のみ。 */
    fun recordFullTextRun(shown: Int) {
        if (!enabled) return
        synchronized(lock) {
            fullTextRuns++
            if (shown > 0) fullTextShown += shown
        }
    }


    // 自動直しの行方（2027-01-02）: 線を越えた範囲がどこで落ちたかを数える（数字のみ）。
    // 実機で線 4000 超えの正解 21 件が直っていなかった原因の切り分け用。
    private val judgeOutcome = java.util.TreeMap<String, Int>()

    /** 自動直しの行方を 1 件数える。[key] は JUDGE_* のどれか。 */
    fun noteJudgeOutcome(key: String, n: Int = 1) {
        if (!enabled || n <= 0) return
        synchronized(lock) { judgeOutcome[key] = (judgeOutcome[key] ?: 0) + n }
    }

    const val JUDGE_RUN = "runs"
    const val JUDGE_OVER_LINE = "over_line"
    const val JUDGE_TARGET_UNSURE = "target_unsure"
    const val JUDGE_REJECTED = "rejected"
    const val JUDGE_APPLIED = "applied"
    const val JUDGE_REPLACE_NULL = "replace_null"
    const val JUDGE_STALE_PINNED = "stale_pinned"
    const val JUDGE_STALE_TAIL_PINNED = "stale_tail_pinned"
    const val JUDGE_STALE_DROPPED = "stale_dropped"
    const val JUDGE_PIN_NULL = "pin_apply_null"
    const val JUDGE_COMMIT_INFLIGHT = "commit_inflight"

    // 後続語の影計測（2027-01-02）: 表示はせず、次に打ったチップが遷移候補にあった率だけ数える。
    private var successorShadowN = 0
    private var successorShadowHit = 0
    private var successorShadowParticleN = 0
    private var successorShadowParticleHit = 0
    private var successorShadowContentN = 0
    private var successorShadowContentHit = 0

    /**
     * 後続語の影計測を 1 確定分記録する（数字のみ）。
     * 助詞枠と内容語枠を分けて数える（助詞が内容語を押し出していないか見るため）。
     */
    fun recordSuccessorShadow(
        total: Int, hit: Int,
        particleTotal: Int, particleHit: Int,
        contentTotal: Int, contentHit: Int,
    ) {
        if (!enabled || total <= 0) return
        synchronized(lock) {
            successorShadowN += total; successorShadowHit += hit
            successorShadowParticleN += particleTotal; successorShadowParticleHit += particleHit
            successorShadowContentN += contentTotal; successorShadowContentHit += contentHit
        }
    }

    /** 後続候補の行を出した（[total] 件、うち ZQNG 由来 [ngram] 件）。 */
    fun recordZeroQueryShown(total: Int, ngram: Int) {
        if (!enabled || total <= 0) return
        synchronized(lock) {
            zqLists++; zqItems += total
            if (ngram > 0) { zqNgramLists++; zqNgramItems += ngram }
        }
    }

    /** 後続候補がタップで選ばれた（[ngram] = ZQNG 由来か）。 */
    fun recordZeroQueryPicked(ngram: Boolean) {
        if (!enabled) return
        synchronized(lock) { if (ngram) zqNgramPicked++ else zqOtherPicked++ }
    }

    /** 全文チェックの提示を受け入れた（タップで置換した）。 */
    fun recordFullTextAccepted() {
        if (!enabled) return
        synchronized(lock) { fullTextAccepted++ }
    }

    /** 全文チェックの提示が受け入れられずに消えた件数。 */
    fun recordFullTextRejected(count: Int) {
        if (!enabled || count <= 0) return
        synchronized(lock) { fullTextRejected += count }
    }

    fun recordLowerVisible(visible: Int, total: Int) {
        if (!enabled || visible <= 0 || total <= 0) return
        synchronized(lock) {
            if (lowerVisibleSamples.size < MAX_SAMPLES) {
                lowerVisibleSamples += visible.coerceAtMost(total).toLong()
                lowerTotalSamples += total.toLong()
            }
        }
    }

    /** 確定時に古典表記だった: 受け入れ済み（タップ・自動直し）なら戻し、触っていなければ無情報。 */
    private fun classicalOutcome(m: PendingMark): TeacherOutcome =
        if (m.everAccepted) TeacherOutcome.REVERTED else TeacherOutcome.PASSIVE_CLASSICAL

    /** 確定時にS9表記だった: 自動直しのままなら弱い受け入れ、触っていなければ無情報寄り。 */
    private fun s9Outcome(m: PendingMark): TeacherOutcome =
        if (m.autoApplied) TeacherOutcome.AUTO_KEPT else TeacherOutcome.PASSIVE_S9

    private fun autoBucketLabel(margin: Double): String = when {
        margin.isNaN() -> "na"
        else -> AUTO_MARGIN_BUCKETS.firstOrNull { margin >= it.first && margin < it.second }
            ?.let { b -> "${b.first.toInt()}-${if (b.second == Double.MAX_VALUE) "inf" else b.second.toInt().toString()}" }
            ?: "lt0"
    }

    private fun finalizeTeacherLocked(
        marks: List<PendingMark> = teacherPending.toList(),
        outcomeOf: (PendingMark) -> TeacherOutcome,
        abandonedReasonOf: (PendingMark) -> String? = { null },
    ) {
        for (m in marks) {
            val o = outcomeOf(m)
            if (m.autoApplied) {
                val key = "${m.autoPath ?: "auto"}[${autoBucketLabel(m.autoMargin)}]"
                teacherAuto.getOrPut(key) { IntArray(TeacherOutcome.values().size) }[o.ordinal]++
            }
            // 自動直しだけの pending は従来の表（shown の分母）に混ぜない。
            if (m.autoOnly) continue
            if (o == TeacherOutcome.ABANDONED) {
                abandonedReasonOf(m)?.let { reason ->
                    teacherAbandonedByReason[reason] =
                        (teacherAbandonedByReason[reason] ?: 0) + 1
                }
            }
            if (o == TeacherOutcome.OTHER) {
                val key = (m.otherReason ?: "unknown") + if (m.readingChanged) "+ext" else ""
                teacherOtherBy[key] = (teacherOtherBy[key] ?: 0) + 1
            }
            teacherByOutcome[o.ordinal]++
            val pb = P_BUCKETS.indexOfFirst { m.prob >= it.first && m.prob < it.second }
                .takeIf { it >= 0 } ?: P_BUCKETS.lastIndex
            teacherByPBucket[pb][o.ordinal]++
            teacherByDecision.getOrPut(m.decision) { IntArray(TeacherOutcome.values().size) }[o.ordinal]++
            teacherBySpanMargin[if (m.spanMarginPresent) 1 else 0][o.ordinal]++
            val mb = MARGIN_BUCKETS.indexOfFirst { m.margin >= it.first && m.margin < it.second }
                .takeIf { it >= 0 } ?: 0
            teacherByMargin[mb][o.ordinal]++
            // provenance 別受け入れ率には判断材料になる件だけ流す。触らずに終わった
            // PASSIVE_* と照合不能の OTHER / ABANDONED は「却下」ではないので除く。
            when (o) {
                TeacherOutcome.ACCEPTED, TeacherOutcome.AUTO_KEPT ->
                    acceptance.getOrPut(Provenance.S9_MARK) { IntArray(2) }[0]++
                TeacherOutcome.REVERTED, TeacherOutcome.CLASSICAL_KEPT ->
                    acceptance.getOrPut(Provenance.S9_MARK) { IntArray(2) }[1]++
                else -> Unit
            }
        }
        teacherPending.removeAll(marks.toSet())
    }

    private fun percentile(samples: List<Long>, p: Double): Long {
        if (samples.isEmpty()) return -1
        val sorted = samples.sorted()
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private fun ratio(num: Int, den: Int): String =
        if (den == 0) "n/a" else "%.3f".format(num.toDouble() / den)

    /**
     * 集計を [file] に上書き保存する（最新スナップショットのみ、数字だけ）。
     * 画面文・読み・表記は含まない。オフの間は何もしない。
     */
    fun writeTo(file: java.io.File, nowMs: Long = System.currentTimeMillis()) {
        if (!enabled) return
        val text = "phase1 diagnostics snapshot epoch_ms=$nowMs\n" + summary() + "\n"
        synchronized(lock) {
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }

    /** 実機確認の数字を1行ずつ返す。画面文・読み・表記は含まない。 */
    fun summary(): String = synchronized(lock) {
        val sb = StringBuilder()
        sb.appendLine("phase1 diagnostics (numbers only, no screen text stored)")
        sb.appendLine(
            "screen: samples=$screenSamples partner_rate=${ratio(screenWithPartner, screenSamples)} " +
                "ui_noise_avg=${if (screenSamples == 0) "n/a" else "%.3f".format(uiNoiseSum / screenSamples)} " +
                "sentence_like_avg=${if (screenSamples == 0) "n/a" else "%.3f".format(sentenceLikeSum / screenSamples)} " +
                "side_known_avg=${if (screenSamples == 0) "n/a" else "%.3f".format(sideKnownSum / screenSamples)}"
        )
        // 画面読み取りの内訳（2026-12-28）: 相手が強い判定か弱い推定か、全幅で落ちていないか。
        fun avg(sum: Double) = if (screenSamples == 0) "n/a" else "%.3f".format(sum / screenSamples)
        sb.appendLine(
            "screen2: partner_strong_rate=${ratio(screenWithPartnerStrong, screenSamples)} " +
                "self_rate=${ratio(screenWithSelf, screenSamples)} " +
                "chat_evidence_rate=${ratio(screenChatEvidence, screenSamples)} " +
                "editor_rate=${ratio(screenEditor, screenSamples)} " +
                "message_avg=${avg(messageSum)} dropped_ui_avg=${avg(droppedUiSum)} " +
                "full_width_avg=${avg(fullWidthSum)} bounds_known_avg=${avg(boundsKnownSum)}"
        )
        sb.appendLine(
            "decisions: n=$decisions auto=$autoAdopt mark=$mark keep=$keepClassical " +
                "protected=$protectedDecisions protected_rate=${ratio(protectedDecisions, decisions)} " +
                "classical_known_rate=${ratio(classicalKnown, decisions)} s9_known_rate=${ratio(s9Known, decisions)}"
        )
        fun srcCounts(m: Map<String, Int>): String =
            listOf(
                "learned_dictionary", "user_dictionary", "history", "confirmed",
                "record:learned_dictionary", "record:user_dictionary", "span",
            ).joinToString(" ") { "$it=${m[it] ?: 0}" }
        sb.appendLine(
            "protection: checks=$protectionChecks runs_with_protected=$protectionRunsWith " +
                "spans=$protectionSpans " + srcCounts(protectionSourceCounts)
        )
        sb.appendLine("protected_by: " + srcCounts(protectedByCounts))
        sb.appendLine(
            "latency_ms: s9 n=${s9Ms.size} p50=${percentile(s9Ms, 0.50)} p95=${percentile(s9Ms, 0.95)} " +
                "pause_pool n=${pauseMs.size} p50=${percentile(pauseMs, 0.50)} p95=${percentile(pauseMs, 0.95)}"
        )
        sb.appendLine(
            "s9_ms_by_len: " + listOf("len<=8", "len9-16", "len17-32", "len33+")
                .indices.joinToString("; ") { b ->
                    val v = s9MsByLen[b]
                    "${listOf("len<=8", "len9-16", "len17-32", "len33+")[b]} n=${v.size} " +
                        "p50=${percentile(v, 0.50)} p95=${percentile(v, 0.95)}"
                }
        )
        sb.appendLine(
            "screen_capture: n=${screenCaptureMs.size} ms_p50=${percentile(screenCaptureMs, 0.50)} " +
                "ms_p95=${percentile(screenCaptureMs, 0.95)} nodes_p50=${percentile(screenCaptureNodes, 0.50)} " +
                "nodes_p95=${percentile(screenCaptureNodes, 0.95)} " +
                "skipped_unchanged=$screenCaptureSkippedUnchanged " +
                "lexicon_build_n=${lexiconBuildMs.size} lexicon_ms_p50=${percentile(lexiconBuildMs, 0.50)} " +
                "lexicon_ms_p95=${percentile(lexiconBuildMs, 0.95)}"
        )
        for ((stage, c) in shadowByStage.entries.sortedBy { it.key }) {
            sb.appendLine(
                "shadow_stage[$stage]: n=${c[0]} win=${c[1]} win_rate=${ratio(c[1], c[0])} " +
                    "changed_from_prev=${c[2]}"
            )
        }
        if (shadowAbandoned > 0) sb.appendLine("shadow_abandoned: $shadowAbandoned")
        if (shadowRecallN > 0) {
            fun recallLine(name: String, c: IntArray): String {
                val inPool = shadowRecallN - c[0]
                val top5 = c[1] + c[2]
                return "shadow_recall[$name]: n=$shadowRecallN in_pool=$inPool " +
                    "in_pool_rate=${ratio(inPool, shadowRecallN)} top1=${c[1]} top5=$top5 " +
                    "top5_rate=${ratio(top5, shadowRecallN)} absent=${c[0]} " +
                    "r2_5=${c[2]} r6_10=${c[3]} r11_50=${c[4]} r51p=${c[5]}"
            }
            sb.appendLine(recallLine("lattice", shadowRecallLattice))
            sb.appendLine(recallLine("sumirelm", shadowRecallSumirelm))
            sb.appendLine(recallLine("final", shadowRecallFinal))
        }
        sb.appendLine(
            "pause_pool: runs=$pauseRuns top_changed=$pauseChanged changed_rate=${ratio(pauseChanged, pauseRuns)}"
        )
        // 打鍵ごとの予測/変換所要ms（読み長バケット別）。pred_skip は予測エンジン省略の打鍵数。
        val keystrokeLabels = listOf("len<=8", "len9-16", "len17-32", "len33+")
        sb.appendLine(
            "keystroke_ms: " + keystrokeLabels.indices.joinToString("; ") { b ->
                val pred = keystrokePredictionMs[b]
                val conv = keystrokeConversionMs[b]
                val rerank = keystrokeRerankMs[b]
                "${keystrokeLabels[b]} pred_n=${pred.size} pred_p50=${percentile(pred, 0.50)} " +
                    "pred_p95=${percentile(pred, 0.95)} pred_skip=${keystrokePredictionSkipped[b]} " +
                    "conv_n=${conv.size} conv_p50=${percentile(conv, 0.50)} " +
                    "conv_p95=${percentile(conv, 0.95)} " +
                    "rerank_n=${rerank.size} rerank_p50=${percentile(rerank, 0.50)} " +
                    "rerank_p95=${percentile(rerank, 0.95)} stale=${keystrokeStale[b]}"
            }
        )
        for (p in Provenance.values()) {
            val a = acceptance[p] ?: continue
            sb.appendLine("acceptance[$p]: accepted=${a[0]} rejected=${a[1]} rate=${ratio(a[0], a[0] + a[1])}")
        }
        fun avgLong(samples: List<Long>): String =
            if (samples.isEmpty()) "n/a" else "%.2f".format(samples.average())
        fun avgSec(samples: List<Long>): String =
            if (samples.isEmpty()) "n/a" else "%.2f".format(samples.average() / 1000.0)
        fun sec(samples: List<Long>, p: Double): String =
            if (samples.isEmpty()) "n/a" else "%.2f".format(percentile(samples, p) / 1000.0)
        sb.appendLine(
            "correction: sessions=$correctionSessions edited=$correctionEdited " +
                "unedited=$correctionUnedited abandoned=$correctionAbandoned " +
                "pending=${if (pendingCorrection == null) 0 else 1} " +
                "boundary_sessions=$correctionBoundarySessions " +
                "taps_avg=${avgLong(correctionTaps)} taps_p50=${percentile(correctionTaps, 0.50)} " +
                "taps_p90=${percentile(correctionTaps, 0.90)} " +
                "seconds_avg=${avgSec(correctionMs)} seconds_p50=${sec(correctionMs, 0.50)} " +
                "seconds_p90=${sec(correctionMs, 0.90)} " +
                "active_seconds_avg=${avgSec(correctionActiveMs)}"
        )
        sb.appendLine(
            "correction_actions: " + CorrectionAction.values().joinToString(" ") {
                "${it.name.lowercase()}=${correctionActionCounts[it.ordinal]}"
            } + if (correctionRouteCounts.isEmpty()) "" else " routes=" +
                correctionRouteCounts.entries.sortedBy { it.key }
                    .joinToString(",") { "${it.key}:${it.value}" }
        )
        sb.appendLine(
            "correction_lower_visible: samples=${lowerVisibleSamples.size} " +
                "visible_avg=${avgLong(lowerVisibleSamples)} " +
                "visible_p50=${percentile(lowerVisibleSamples, 0.50)} " +
                "visible_p90=${percentile(lowerVisibleSamples, 0.90)} " +
                "total_avg=${avgLong(lowerTotalSamples)}"
        )
        // 実機受け入れ教師: explicit_rate = 明示的にS9を選んだ / 明示選択+戻し。
        // 触らずに終わった passive_* はどちらも許容範囲という印の性質上、判断材料にしない。
        fun teacherLine(label: String, counts: IntArray): String {
            val acc = counts[TeacherOutcome.ACCEPTED.ordinal]
            val rev = counts[TeacherOutcome.REVERTED.ordinal]
            val kept = counts[TeacherOutcome.CLASSICAL_KEPT.ordinal]
            return "$label: n=${counts.sum()} accepted=$acc " +
                "auto_kept=${counts[TeacherOutcome.AUTO_KEPT.ordinal]} " +
                "reverted=$rev classical_kept=$kept " +
                "passive_classical=${counts[TeacherOutcome.PASSIVE_CLASSICAL.ordinal]} " +
                "passive_s9=${counts[TeacherOutcome.PASSIVE_S9.ordinal]} " +
                "other=${counts[TeacherOutcome.OTHER.ordinal]} " +
                "abandoned=${counts[TeacherOutcome.ABANDONED.ordinal]} " +
                "explicit_rate=${ratio(acc, acc + rev + kept)}"
        }
        sb.appendLine(
            "teacher: shown=$teacherShown pending=${teacherPending.size} " +
                "explicit_classical=$teacherExplicitClassical"
        )
        sb.appendLine(teacherLine("teacher_all", teacherByOutcome))
        if (teacherImplicitByRoute.isNotEmpty()) {
            sb.appendLine(
                "teacher_implicit: " + teacherImplicitByRoute.entries
                    .sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value}" }
            )
        }
        if (teacherAbandonedByReason.isNotEmpty()) {
            sb.appendLine(
                "teacher_abandoned_by: " + teacherAbandonedByReason.entries
                    .sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value}" }
            )
        }
        if (teacherOtherBy.isNotEmpty()) {
            sb.appendLine(
                "teacher_other_by: " + teacherOtherBy.entries
                    .sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value}" }
            )
        }
        // 自動直し: margin 帯別の戻し率 = reverted / (そのまま確定 + 明示受け入れ + reverted)。
        for ((key, c) in teacherAuto.entries.sortedBy { it.key }) {
            val keptAuto = c[TeacherOutcome.ACCEPTED.ordinal] +
                c[TeacherOutcome.AUTO_KEPT.ordinal]
            val rev = c[TeacherOutcome.REVERTED.ordinal]
            sb.appendLine(teacherLine("teacher_auto_$key", c) + " revert_rate=${ratio(rev, keptAuto + rev)}")
        }
        if (teacherAutoWithdrawn > 0) sb.appendLine("teacher_auto_withdrawn: $teacherAutoWithdrawn")
        for ((i, b) in P_BUCKETS.withIndex()) {
            if (teacherByPBucket[i].sum() == 0) continue
            sb.appendLine(teacherLine("teacher_p[${b.first}-${minOf(b.second, 1.0)})", teacherByPBucket[i]))
        }
        for (d in ProtectedSegments.Decision.values()) {
            val c = teacherByDecision[d] ?: continue
            sb.appendLine(teacherLine("teacher_decision[$d]", c))
        }
        sb.appendLine(teacherLine("teacher_span_margin[present]", teacherBySpanMargin[1]))
        sb.appendLine(teacherLine("teacher_span_margin[absent]", teacherBySpanMargin[0]))
        for ((i, b) in MARGIN_BUCKETS.withIndex()) {
            if (teacherByMargin[i].sum() == 0) continue
            val hi = if (b.second == Double.MAX_VALUE) "inf" else b.second.toInt().toString()
            sb.appendLine(teacherLine("teacher_margin[${b.first.toInt()}-$hi)", teacherByMargin[i]))
        }
        // Hark案B: 長い間（個人p75超）が確定境界に一致する率 vs 偶然（境界密度）。
        for (line in pauseBoundary.summaryLines()) {
            sb.appendLine(line)
        }
        // Hark案D: 全文チェックの提示・受け入れ・却下（数字のみ）。
        sb.appendLine(
            "zq_successor: lists=$zqLists items=$zqItems ngram_lists=$zqNgramLists ngram_items=$zqNgramItems " +
                "ngram_picked=$zqNgramPicked other_picked=$zqOtherPicked " +
                "ngram_pick_rate=${ratio(zqNgramPicked, zqNgramLists)}"
        )
        // 結果内訳はゼロでも常に出す（runs だけだと「線超えゼロ」と「配線なし」が区別できない）。
        sb.appendLine(
            "judge_auto: " + listOf(
                JUDGE_RUN, JUDGE_OVER_LINE, JUDGE_TARGET_UNSURE, JUDGE_REJECTED,
                JUDGE_APPLIED, JUDGE_REPLACE_NULL, JUDGE_STALE_PINNED,
                JUDGE_STALE_TAIL_PINNED, JUDGE_STALE_DROPPED, JUDGE_PIN_NULL,
                JUDGE_COMMIT_INFLIGHT,
            ).joinToString(" ") { "$it=${judgeOutcome[it] ?: 0}" } +
                judgeOutcome.keys.filter { it !in setOf(
                    JUDGE_RUN, JUDGE_OVER_LINE, JUDGE_TARGET_UNSURE, JUDGE_REJECTED,
                    JUDGE_APPLIED, JUDGE_REPLACE_NULL, JUDGE_STALE_PINNED,
                    JUDGE_STALE_TAIL_PINNED, JUDGE_STALE_DROPPED, JUDGE_PIN_NULL,
                    JUDGE_COMMIT_INFLIGHT,
                ) }.sorted().joinToString("") { " $it=${judgeOutcome[it]}" }
        )
        sb.appendLine(
            "successor_shadow: n=$successorShadowN hit=$successorShadowHit " +
                "hit_rate=${ratio(successorShadowHit, successorShadowN)} " +
                "particle_n=$successorShadowParticleN particle_hit=$successorShadowParticleHit " +
                "particle_rate=${ratio(successorShadowParticleHit, successorShadowParticleN)} " +
                "content_n=$successorShadowContentN content_hit=$successorShadowContentHit " +
                "content_rate=${ratio(successorShadowContentHit, successorShadowContentN)}"
        )
        for (src in PredSource.values()) {
            val c = predBySource[src] ?: continue
            if (c[6] == 0) continue
            sb.appendLine(
                "prediction[${src.name.lowercase()}]: lists=${c[6]} shown=${c[0]} " +
                    "picked=${c[1]} pick_rate=${ratio(c[1], c[0])} " +
                    "picked_beyond_visible=${c[5]} " +
                    "hit_not_picked=${c[2]} superseded=${c[3]} abandoned=${c[4]}"
            )
        }
        sb.appendLine(
            "boundary_learn: applied=$boundaryApplied join=$boundaryJoinApplied " +
                "split=$boundarySplitApplied kept=$boundaryKept " +
                "kept_rate=${ratio(boundaryKept, boundaryApplied)} " +
                "reedited=$boundaryReedited abandoned=$boundaryAbandoned " +
                "pending=${if (boundaryPendingReading == null) 0 else 1}"
        )
        fun effortLine(label: String, c: IntArray): String =
            "$label: n=${c[0]} pos0=${c[1]} pos1=${c[2]} pos2_5=${c[3]} " +
                "pos6_10=${c[4]} pos11p=${c[5]} " +
                "taps_avg=${if (c[0] == 0) "n/a" else "%.2f".format(c[6].toDouble() / c[0])}"
        sb.appendLine(effortLine("chip_effort[all]", chipEffortAll))
        sb.appendLine(effortLine("chip_effort[s9]", chipEffortS9))
        sb.appendLine(effortLine("chip_effort[mark_tap]", chipEffortMarkTap))
        sb.appendLine(
            "full_text_check: runs=$fullTextRuns shown=$fullTextShown " +
                "accepted=$fullTextAccepted rejected=$fullTextRejected " +
                "accept_rate=${ratio(fullTextAccepted, fullTextAccepted + fullTextRejected)}"
        )
        sb.toString().trimEnd()
    }
}
