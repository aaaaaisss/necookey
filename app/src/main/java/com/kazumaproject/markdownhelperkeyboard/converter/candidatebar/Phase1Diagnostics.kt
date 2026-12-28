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

    @Volatile var enabled: Boolean = false

    /** 受け入れ記録の由来（provenance）。長期学習への投入可否は由来で分ける。 */
    enum class Provenance { USER, S9_AUTO, S9_MARK, S9_REJECT, PARTNER, NOTATION }

    private const val MAX_SAMPLES = 512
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
    private val pauseMs = ArrayList<Long>()
    private val acceptance = HashMap<Provenance, IntArray>() // [accepted, rejected]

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
        s9Ms.clear(); pauseMs.clear(); acceptance.clear()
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

    fun recordS9Ms(ms: Long) {
        if (!enabled || ms < 0) return
        synchronized(lock) { if (s9Ms.size < MAX_SAMPLES) s9Ms += ms }
    }

    fun recordPause(ms: Long, topChanged: Boolean) {
        if (!enabled) return
        synchronized(lock) {
            pauseRuns++
            if (topChanged) pauseChanged++
            if (ms >= 0 && pauseMs.size < MAX_SAMPLES) pauseMs += ms
        }
    }

    /** 自動採用・印選択などの受け入れ/却下を由来つきで数える（本文は残さない）。 */
    fun recordAcceptance(provenance: Provenance, accepted: Boolean) {
        if (!enabled) return
        synchronized(lock) {
            val a = acceptance.getOrPut(provenance) { IntArray(2) }
            a[if (accepted) 0 else 1]++
        }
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
            "pause_pool: runs=$pauseRuns top_changed=$pauseChanged changed_rate=${ratio(pauseChanged, pauseRuns)}"
        )
        for (p in Provenance.values()) {
            val a = acceptance[p] ?: continue
            sb.appendLine("acceptance[$p]: accepted=${a[0]} rejected=${a[1]} rate=${ratio(a[0], a[0] + a[1])}")
        }
        sb.toString().trimEnd()
    }
}
