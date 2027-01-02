package com.kazumaproject.markdownhelperkeyboard.learning.history

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import java.io.File

/**
 * [UserHistory] をアプリにつなぐ薄い層（2026-12-11、nk-dia/h1211/DESIGN.md「つなぎ目」）。
 *
 * つなぎ目（IMEService）はこの 5 か所だけ:
 * 1. 変換の後段: 候補欄を組み立てる直前に [rewrite]（並べ替えの結果の先頭と候補・語の区切りを渡す）。返った候補を先頭にする。
 * 2. 確定: [learn]（最初に出したチップと確定したチップ）。シークレット・パスワード欄では呼ばない（isLearningWriteEnabled）。
 * 3. 確定直後の後退: [revertLast]。
 * 4. 長押しの「学習を消す」: [forget]。学習辞書の「すべて削除」: [clear]。
 * 5. 予測: [predictionCandidate] を学習辞書の予測の代わりに予測の先頭へ。
 * [enabled] が false なら何もしない（旧来のラティス注入の学習に戻す。GraphBuilder 側は [skipTimedLearnedRowsInLattice] を見る）。
 */
object UserHistoryStage {
    @Volatile
    @JvmStatic
    var enabled: Boolean = true

    /** この層が有効なら、学習辞書の時間つきの行（自動で覚えた語）をラティスに入れない（手で登録した語・取り込みは入れる）。 */
    @JvmStatic
    val skipTimedLearnedRowsInLattice: Boolean get() = enabled

    @JvmStatic
    val shared = UserHistory()

    const val FILE_NAME = "user_history.tsv"

    @Volatile
    @JvmStatic
    var clock: () -> Long = { System.currentTimeMillis() }

    private var lastPrediction: Pair<String, String>? = null

    fun segsOf(reading: String, segments: List<CandidateConversionSegment>, surface: String? = null): List<UserHistory.Seg>? {
        if (segments.isEmpty()) return null
        val out = segments.map { UserHistory.Seg(it.inputStart, it.inputEnd, it.output) }
        if (surface != null && out.joinToString("") { it.surface } != surface) return null
        return out.takeIf { UserHistory.covers(reading, it) }
    }

    /**
     * 後段。[ranked] は出す順（先頭 = いま出す変換）。返り値は先頭にすべき候補（[ranked] のどれか、または新しく作った候補）。null = そのまま。
     * 区切りの分からない候補は比べない（先頭の区切りが分からなければ全文一致だけ見る）。
     */
    fun rewrite(
        reading: String,
        ranked: List<Candidate>,
        segmentsOf: (Candidate) -> List<CandidateConversionSegment>,
    ): Candidate? {
        if (!enabled || reading.isEmpty() || ranked.isEmpty()) return null
        val full = ranked.filter { it.length.toInt() == reading.length }
        if (full.isEmpty()) return null
        val top = full.first()
        val topSegs = segsOf(reading, segmentsOf(top).ifEmpty { top.conversionSegments }, top.string)
            ?: listOf(UserHistory.Seg(0, reading.length, top.string))
        val cands = ArrayList<UserHistory.Cand>()
        val byCand = HashMap<UserHistory.Cand, Candidate>()
        UserHistory.Cand(top.string, topSegs).also { cands += it; byCand[it] = top }
        for (c in full.drop(1)) {
            val segs = segsOf(reading, segmentsOf(c).ifEmpty { c.conversionSegments }, c.string) ?: continue
            val hc = UserHistory.Cand(c.string, segs)
            cands += hc
            byCand[hc] = c
        }
        val pick = synchronized(shared) { shared.rewrite(reading, cands, clock()) } ?: return null
        byCand[pick]?.let { return it }
        return Candidate(
            string = pick.surface,
            type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
            length = reading.length.toUByte(),
            score = top.score,
            yomi = reading,
            conversionSegments = pick.segs.map { CandidateConversionSegment(it.start, it.end, it.surface) },
        )
    }

    /** 確定（[shown] = 最初に出したチップ、[committed] = 確定したチップ。いずれも読みの区間と表記）。 */
    /** [explicit] = 確定したチップのうち利用者が候補タップなどで明示的に選んだ区間（S9 保護の「1 回でも守る」根拠）。 */
    fun learn(
        reading: String,
        shown: List<UserHistory.Seg>,
        committed: List<UserHistory.Seg>,
        explicit: List<UserHistory.Seg> = emptyList(),
    ): Boolean {
        if (!enabled) return false
        val now = clock()
        synchronized(shared) {
            val committedText = committed.joinToString("") { it.surface }
            lastPrediction?.let { (r, s) -> if (!reading.startsWith(r) || !committedText.startsWith(s)) shared.predictionIgnored(r, s) }
            lastPrediction = null
            shared.learn(reading, shown, committed, now, explicit)
        }
        return true
    }

    fun revertLast() {
        if (!enabled) return
        synchronized(shared) { shared.revertLast() }
    }

    fun forget(reading: String, surface: String) {
        synchronized(shared) { shared.forget(reading, surface) }
    }

    fun knows(reading: String, surface: String): Boolean = synchronized(shared) { shared.knows(reading, surface) }

    /** その読み・表記を確定で使った回数（文脈つき項目・確定表記・全文・予測の最大）。 */
    fun timesUsed(reading: String, surface: String): Int = synchronized(shared) { shared.timesUsed(reading, surface) }

    /** 覚えたチップの区切り（結合・分割）を区間の並びに当てる（[UserHistory.refineBoundaries]）。オフ・一致なしは null。 */
    fun refineBoundaries(reading: String, segs: List<UserHistory.Seg>): UserHistory.BoundaryRefinement? {
        if (!enabled) return null
        return synchronized(shared) { shared.refineBoundaries(reading, segs) }
    }

    /** 候補タップなどで明示的に選んだことがあるか（素通りの確定・自動直しは含まない）。 */
    fun explicitlyChosen(reading: String, surface: String): Boolean =
        synchronized(shared) { shared.explicitlyChosen(reading, surface) }

    /** 表記好み学習の設定（既定オフ）。IMEService が設定値を反映する。 */
    var notationPreferenceEnabled: Boolean
        get() = UserHistory.notationPreferenceEnabled
        set(value) { UserHistory.notationPreferenceEnabled = value }

    /** 明示修正で結ばれた表記対（読み to 表記）。NotationLayer の束ね用。 */
    fun explicitNotationPairs(): Set<Pair<String, String>> =
        synchronized(shared) { shared.explicitNotationPairs().map { it.first to it.second }.toSet() }

    /** 自分の表記傾向 0..1（NotationLayer.Variant.ownTendency の供給元）。 */
    fun ownTendency(reading: String, surface: String): Double =
        synchronized(shared) { shared.ownTendency(reading, surface) }

    fun clear() {
        synchronized(shared) { shared.clear() }
    }

    /** 履歴予測の先頭 1 個（無ければ null）。出したものは覚えておき、別の確定をしたら「使われなかった」と数える。 */
    fun predictionCandidate(prefix: String): Candidate? {
        if (!enabled) return null
        val p = synchronized(shared) { shared.predict(prefix) } ?: return null
        lastPrediction = p
        return Candidate(
            string = p.second,
            type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
            length = p.first.length.toUByte(),
            score = 0,
            yomi = p.first,
        )
    }

    /**
     * 履歴予測の複数件（使いたい順、2026-12-29）。続きが複数あっても出し、2字から効く。
     * 先頭だけ「使われなかった」追跡の対象にする（全部を罰すると並びの探索ができない）。
     */
    fun predictionCandidates(prefix: String, limit: Int = 6): List<Candidate> {
        if (!enabled) return emptyList()
        val list = synchronized(shared) { shared.predictList(prefix, limit, clock()) }
        lastPrediction = list.firstOrNull()
        return list.map { (reading, surface) ->
            Candidate(
                string = surface,
                type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
                length = reading.length.toUByte(),
                score = 0,
                yomi = reading,
            )
        }
    }

    /**
     * 文の途中の予測（チップ層＋旧履歴）。[prevOf] は接頭辞の開始位置 → 直前チップ。
     * 返り値は（開始位置, 候補）。オフなら空。
     */
    fun tailChipPredictions(
        reading: String,
        prevOf: (Int) -> Pair<String, String>?,
        limit: Int = 6,
    ): List<Pair<Int, UserHistory.ChipPrediction>> {
        if (!enabled) return emptyList()
        return synchronized(shared) { shared.tailChipPredictions(reading, prevOf, limit, clock()) }
    }

    /**
     * 後続語の影計測（表示しない）。確定チップ列を学習する前に呼ぶ。
     * オフなら null。
     */
    fun successorShadow(
        reading: String,
        committed: List<UserHistory.Seg>,
    ): UserHistory.SuccessorShadow? {
        if (!enabled) return null
        return synchronized(shared) { shared.successorShadow(committed, reading, clock()) }
    }

    const val CLEAR_MARKER = "user_history.clear"

    /** 設定画面の「学習をすべて削除」: ファイルを消し、IME に消すよう印を置く（IME は別プロセスのことがあるため）。 */
    fun requestClear(dir: File) {
        File(dir, FILE_NAME).delete()
        File(dir, CLEAR_MARKER).writeText("1")
    }

    /** 印があればメモリの履歴を消して印を消す（IME が確定・読み込みの前に呼ぶ）。消したら true。 */
    fun consumeClearRequest(dir: File): Boolean {
        val marker = File(dir, CLEAR_MARKER)
        if (!marker.exists()) return false
        clear()
        File(dir, FILE_NAME).delete()
        marker.delete()
        return true
    }

    fun loadFrom(file: File) {
        if (!file.exists()) return
        val text = file.readText()
        synchronized(shared) { shared.loadFrom(text) }
    }

    fun saveTo(file: File) {
        val text = synchronized(shared) { shared.serialize() }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }
}
