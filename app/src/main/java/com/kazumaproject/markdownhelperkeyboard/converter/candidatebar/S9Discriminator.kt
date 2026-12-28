package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import kotlin.math.exp
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min

/**
 * S9検証・修正型の判別器（2026-12-27、影統合）。
 *
 * 古典最終とS9が食い違う区間について、自動採用 / 印 / 古典維持の三択を決める
 * 小さなロジスティック回帰。重みは tools/eval_hark/s9_discriminator.py --extra の
 * 全データ学習（big＋最小対調整用126対＋既存セットscreen/in/reg/dia/names/hai、
 * 壊し2倍重み、報告用候補80対は未使用）をそのまま埋め込んだもの。
 * 交差検証 th=0.5 で文単位重み付き+35（big+8 / 最小対+23 / extra+4）、
 * 高い誤りは増えなかった。古典表記が画面にある素性（classical_in_screen）が
 * 人名表記の破壊を止め、画面品質素性（文らしさ・敵対型の交互作用
 * screen_adv_risk）が敵対的画面 adv の壊しを -6→-2 に減らした。
 *
 * 本番経路への配線は影のみ: [shadowEnabled] が false（既定）の間は計算自体をせず、
 * true でも判定を記録するだけで表記・確定・印は変えない。既定オンは実画面確認と
 * 保護区間の実データ確認の後（レポート「既定オン判断に必要な残り」参照）。
 *
 * 保護区間（[ProtectedSegments]）は判別器が自動採用と言っても古典維持に倒す。
 * 保護の実データは呼び出し側が渡す:
 * - candidateType 2/3（ユーザー辞書/学習辞書）由来の区間候補 sources
 * - 学習辞書に生きている行・ユーザー辞書・UserHistory確定表記の範囲
 */
object S9Discriminator {
    /** 影評価の有効化。既定オフ = 計算もしない（挙動・速度とも不変）。 */
    @Volatile
    @JvmStatic
    var shadowEnabled: Boolean = false

    /** 影判定の記録口（評価・デバッグ用）。端末では null。 */
    @Volatile
    var shadowSink: ((List<ShadowDecision>) -> Unit)? = null

    data class ShadowDecision(
        val start: Int,
        val end: Int,
        val classicalSurface: String,
        val s9Surface: String,
        val prob: Double,
        val protected: Boolean,
        val decision: ProtectedSegments.Decision,
        /** 区間候補記録が実データで取れたか（オフラインとの分布ずれ監視用）。 */
        val classicalRecordKnown: Boolean = false,
        val s9RecordKnown: Boolean = false,
        /** 保護の根拠（learned_dictionary / user_dictionary / history / confirmed /
         *  record:<source> / span）。診断でどの配線が発火したか数えるため。 */
        val protectedBy: Set<String> = emptySet(),
    )

    // s9_discriminator.py --export-json（2026-12-27）の全データ学習値。
    // 素性順は FEAT_NAMES と同じ。標準化（mean/sd）込みで再現する。
    private val WEIGHTS = doubleArrayOf(
        0.35324425215623034, 0.3465449638329, 0.4681465723465491, -0.412848198326268,
        -0.21290093579535604, 0.196549752078812, 0.5360310004095901, -0.6627839270167037,
        0.10981485674139754, -0.08934207903014522, 0.26583564031874374, 0.2077622115434358,
        0.3887331814176542, 0.3388598901367419, -0.09353049053810808, 0.05803580328227749,
        0.5689766466835391, 0.0, -0.13752359859581814, -0.2525856804656897,
        0.0, 0.0, 0.31733213623422113, 0.23510029899771256,
        -0.5797967915059438, 0.3887331814176542, 0.0, -0.5672575884449375,
        0.5357100122223833, 0.0, 0.31510843499382457, -0.058325441403161274,
        0.2956071493565358, -1.1868935505483234,
    )
    private const val BIAS = -0.20014552141153422
    private val MEAN = doubleArrayOf(
        7.513094942378784, 0.7772727272727272, 0.37272727272727274, 1.019712425847411,
        0.8363636363636363, -1.2625783500857362, 0.14654545454545437, 0.21218181818181825,
        1.5681818181818181, 1.6181818181818182, -0.05, 0.013621723484848485,
        0.07727272727272727, 0.2545454545454545, 0.24675370005305217, 0.4836647727272727,
        0.9636363636363636, 0.0, 0.031818181818181815, 0.02727272727272727,
        1.0, 0.0, 0.11818181818181818, 0.004545454545454545,
        0.013636363636363636, 0.07727272727272727, 0.0, 0.09375787241250151,
        0.0933097236324301, 0.0, 0.05227272727272727, 0.048939393939393935,
        0.03636363636363636, 0.021171720849014378,
    )
    private val SD = doubleArrayOf(
        2.1818585942320716, 0.416076718337974, 0.48353040634444366, 1.7108016917998805,
        0.3699452728068325, 1.7762521777893072, 0.24840742426646403, 0.3750936422009965,
        0.5476282455371823, 0.6027485266091201, 0.42879323364673355, 0.08135119386096375,
        0.267023694504082, 0.43560540284403393, 0.25641213116868267, 0.22081901460707798,
        0.18719327629067214, 1e-09, 0.17551576987552545, 0.16287702706517168,
        1e-09, 1e-09, 0.322823290173903, 0.06726658548613071,
        0.11597591756520988, 0.267023694504082, 1e-09, 0.22631295086223166,
        0.24175302688943592, 1e-09, 0.1592513630880695, 0.2025690723068945,
        0.18719327629067267, 0.1156318449644856,
    )

    /** 素性ベクトル（FEAT_NAMES 順）から自動採用確率を出す。 */
    fun prob(features: DoubleArray): Double {
        require(features.size == WEIGHTS.size)
        var z = BIAS
        for (i in WEIGHTS.indices) z += WEIGHTS[i] * (features[i] - MEAN[i]) / SD[i]
        return 1.0 / (1.0 + exp(-z))
    }

    private fun surfaceKind(s: String): DoubleArray = doubleArrayOf(
        if (s.any { it in '一'..'鿿' || it == '々' }) 1.0 else 0.0,
        if (s.any { it in 'ァ'..'ヺ' || it == 'ー' }) 1.0 else 0.0,
        if (s.any { it in 'ぁ'..'ゖ' }) 1.0 else 0.0,
        if (s.any { it.isDigit() }) 1.0 else 0.0,
    )

    /**
     * 食い違う1区間の素性を作る。オフライン学習（s9_discriminator.py extract）と
     * 同じ定義。区間候補記録が無い素性は学習時と同じ既定値（rank=1.0 等）にする。
     */
    fun features(
        classicalSurface: String,
        s9Surface: String,
        s9SpanMargin: Double,
        classicalRecord: SegmentCandidateRecord?,
        s9Record: SegmentCandidateRecord?,
        inScreen: Boolean,
        classicalInScreen: Boolean = false,
        hasContext: Boolean,
        posRatio: Double,
        readingLength: Int,
        screenText: String = "",
        classicalFull: String = "",
        chunkStartInClassical: Int = 0,
        chunkEndInClassical: Int = 0,
    ): DoubleArray {
        val margin = min(max(s9SpanMargin, 0.0), 1e6)
        val base = doubleArrayOf(
            ln1p(margin),
            if (margin >= 500) 1.0 else 0.0,
            if (margin >= 2000) 1.0 else 0.0,
            classicalRecord?.marginVsRival ?: 0.0,
            if (classicalRecord?.marginVsRival != null) 1.0 else 0.0,
            if (s9Record != null && classicalRecord != null) s9Record.bestScore - classicalRecord.bestScore else 0.0,
            if (s9Record != null) s9Record.bestPoolRank / 50.0 else 1.0,
            if (classicalRecord != null) classicalRecord.bestPoolRank / 50.0 else 1.0,
            s9Surface.length.toDouble(),
            classicalSurface.length.toDouble(),
            (s9Surface.length - classicalSurface.length).toDouble(),
            s9Record?.expressionFeature ?: 0.0,
            if (inScreen) 1.0 else 0.0,
            if (hasContext) 1.0 else 0.0,
            posRatio,
            readingLength / 32.0,
        )
        return base + surfaceKind(s9Surface) + surfaceKind(classicalSurface) +
            doubleArrayOf(if (classicalInScreen) 1.0 else 0.0) +
            screenQualityFeats(screenText, classicalSurface, s9Surface, classicalFull,
                chunkStartInClassical, chunkEndInClassical)
    }

    private val uiWords = listOf(
        "送信", "戻る", "設定", "検索", "ホーム", "メニュー", "キャンセル",
        "保存", "削除", "編集", "共有", "通知", "プロフィール", "フォロー",
        "いいね", "コメント", "投稿", "ログイン", "次へ", "完了", "閉じる",
    )

    /**
     * 画面品質素性（敵対的画面 adv/unr の切り分け、2026-12-27）。
     * tools/eval_hark/s9_discriminator.py screen_quality_feats と同一定義。
     * 相手/自分はこの経路では分からないため、文らしさ・UIらしさ・
     * 競合語だけが短いラベル様画面の長い語の一部にある敵対型で近似する。
     */
    fun screenQualityFeats(
        screen: String,
        classicalSurface: String,
        s9Surface: String,
        classicalFull: String = "",
        chunkStart: Int = 0,
        chunkEnd: Int = 0,
    ): DoubleArray {
        if (screen.isEmpty()) return DoubleArray(9)
        fun isKanji(c: Char) = c in '一'..'鿿' || c == '々'
        fun isKata(c: Char) = c in 'ァ'..'ヺ' || c == 'ー'
        val sIn = s9Surface.isNotEmpty() && s9Surface in screen
        val cIn = classicalSurface.isNotEmpty() && classicalSurface in screen
        val kana = screen.count { it in 'ぁ'..'ゖ' || isKata(it) }
        var sentenceLike = kana.toDouble() / max(screen.length, 1)
        if (screen.any { it in "。！？!?、" }) sentenceLike = min(1.0, sentenceLike + 0.3)
        val uiLike = if (uiWords.any { it in screen } || (screen.length <= 8 && kana == 0)) 1.0 else 0.0
        fun contentChars(x: String): Set<Char> =
            x.filter { isKanji(it) || isKata(it) }.toSet()
        val both = contentChars(classicalSurface) + contentChars(s9Surface)
        val overlap = (contentChars(screen) intersect both).size.toDouble() / max(both.size, 1)
        val rest = if (classicalFull.isNotEmpty() && chunkStart in 0..chunkEnd &&
            chunkEnd <= classicalFull.length
        ) {
            classicalFull.substring(0, chunkStart) + classicalFull.substring(chunkEnd)
        } else {
            ""
        }
        val restChars = contentChars(rest)
        val restOverlap = if (restChars.isEmpty()) {
            0.0
        } else {
            (contentChars(screen) intersect restChars).size.toDouble() / restChars.size
        }
        var embedded = 0.0
        if (sIn) {
            val j = screen.indexOf(s9Surface)
            val before = screen.getOrNull(j - 1)
            val after = screen.getOrNull(j + s9Surface.length)
            if ((before != null && isKanji(before)) || (after != null && isKanji(after))) {
                embedded = 1.0
            }
        }
        return doubleArrayOf(
            if (sIn && !cIn) 1.0 else 0.0,
            if (sIn && cIn) 1.0 else 0.0,
            kotlin.math.ln1p(screen.length.toDouble()) / 4.0,
            sentenceLike,
            uiLike,
            overlap,
            restOverlap,
            embedded,
            (if (sIn && !cIn) 1.0 else 0.0) * (1.0 - sentenceLike) * embedded,
        )
    }

    /**
     * 影評価: AiMarks が付けた区間ごとに判別器の三択を記録するだけ。
     * [protectedSpans] は実データ由来の保護範囲（学習辞書・ユーザー辞書・
     * UserHistory確定表記）。[segmentRecords] があれば candidateType 2/3 由来の
     * sources も保護に使う。戻り値は記録用で、呼び出し側は表記を変えない。
     */
    fun shadowEvaluate(
        reading: String,
        classicalWords: List<ChipWord>,
        marks: List<AiMark>,
        ai: AiTop,
        protectedSpans: Set<Pair<Int, Int>>,
        segmentRecords: List<SegmentCandidateRecord> = emptyList(),
        protectedSpanSources: Map<Pair<Int, Int>, Set<String>> = emptyMap(),
        confirmedSurfaces: Set<Pair<String, String>> = emptySet(),
        hasContext: Boolean = false,
        screenText: String = "",
    ): List<ShadowDecision> {
        if (!shadowEnabled || marks.isEmpty()) return emptyList()
        val perSpan = ai.spanMargins?.takeIf { it.size == ai.words.size }
        val out = marks.map { mark ->
            val classicalSurface = classicalWords
                .filter { it.start >= mark.start && it.end <= mark.end }
                .joinToString("") { it.output }
            val aiIdx = ai.words.indices.filter { ai.words[it].start >= mark.start && ai.words[it].end <= mark.end }
            val spanMargin = if (perSpan != null) {
                aiIdx.minOfOrNull { perSpan[it] } ?: ai.margin
            } else {
                ai.margin
            }
            // 記録の照合はオフライン学習（s9_discriminator.py load_segment_records）と
            // 同じ分布にする: まず読み範囲×表記の完全一致、無ければ表記だけの最良点記録。
            // chunk が複数区間にまたがる場合も表記一致で拾える。保護判定だけは
            // 誤保護を避けるため完全一致の記録でのみ行う。
            fun exactRecord(start: Int, end: Int, surface: String): SegmentCandidateRecord? =
                segmentRecords.firstOrNull {
                    it.inputStart == start && it.inputEnd == end && it.surface == surface
                }
            // chunkが複数語にまたがると連結表記の記録は無く known が落ちていた。
            // 構成語すべての完全一致記録があれば合成記録を作る（rankは最悪、scoreは
            // 候補全体の点の二重計上を避けて最小、marginは最小）。
            fun composedRecord(words: List<ChipWord>, surface: String): SegmentCandidateRecord? {
                if (words.size < 2) return null
                val recs = words.map { exactRecord(it.start, it.end, it.output) }
                if (recs.any { it == null }) return null
                val rs = recs.filterNotNull()
                return SegmentCandidateRecord(
                    inputStart = mark.start, inputEnd = mark.end,
                    reading = reading.substring(mark.start, mark.end),
                    surface = surface,
                    sources = rs.flatMap { it.sources }.toSet(),
                    bestPoolRank = rs.maxOf { it.bestPoolRank },
                    bestScore = rs.minOf { it.bestScore },
                    latticeCost = rs.sumOf { it.latticeCost },
                    candidateType = rs.first().candidateType,
                    expressionFeature = rs.maxOf { it.expressionFeature },
                    marginVsRival = rs.mapNotNull { it.marginVsRival }.minOrNull(),
                )
            }
            fun recordFor(surface: String, words: List<ChipWord>): SegmentCandidateRecord? =
                exactRecord(mark.start, mark.end, surface)
                    ?: composedRecord(words, surface)
                    ?: segmentRecords.filter { it.surface == surface }.maxByOrNull { it.bestScore }
            val classicalChunkWords = classicalWords.filter { it.start >= mark.start && it.end <= mark.end }
            val aiChunkWords = ai.words.filter { it.start >= mark.start && it.end <= mark.end }
            val classicalExact = exactRecord(mark.start, mark.end, classicalSurface)
            val classicalRecord = recordFor(classicalSurface, classicalChunkWords)
            val s9Record = recordFor(mark.surface, aiChunkWords)
            // 保護の根拠を集める。範囲・構成語の記録・確定表記のどれでも守る。
            val protectedBy = LinkedHashSet<String>()
            val spanKeys = listOf(mark.start to mark.end) +
                classicalChunkWords.map { it.start to it.end }
            for (key in spanKeys) {
                if (key in protectedSpans) {
                    val src = protectedSpanSources[key]
                    if (src.isNullOrEmpty()) protectedBy += "span" else protectedBy += src
                }
            }
            val classicalWordRecords = classicalChunkWords.mapNotNull {
                exactRecord(it.start, it.end, it.output)
            }
            for (rec in listOfNotNull(classicalExact) + classicalWordRecords +
                listOfNotNull(classicalRecord?.takeIf { it.inputStart == mark.start && it.inputEnd == mark.end })) {
                for (src in rec.sources) {
                    if (src == "user_dictionary" || src == "learned_dictionary") {
                        protectedBy += "record:$src"
                    }
                }
            }
            if ((reading.substring(mark.start, mark.end) to classicalSurface) in confirmedSurfaces ||
                classicalChunkWords.any {
                    (reading.substring(it.start, it.end) to it.output) in confirmedSurfaces
                }
            ) {
                protectedBy += "confirmed"
            }
            val protected = protectedBy.isNotEmpty()
            // pos_ratio はオフライン定義（古典表記中の chunk 開始位置 / 古典表記長）に合わせる。
            // 以前は読み位置 / 読み長で、学習分布とずれていた。
            val classicalTotalLen = classicalWords.sumOf { it.output.length }
            val classicalPos = classicalWords.filter { it.end <= mark.start }.sumOf { it.output.length }
            val p = prob(
                features(
                    classicalSurface = classicalSurface,
                    s9Surface = mark.surface,
                    s9SpanMargin = spanMargin,
                    classicalRecord = classicalRecord,
                    s9Record = s9Record,
                    inScreen = screenText.isNotEmpty() && mark.surface in screenText,
                    classicalInScreen = screenText.isNotEmpty() &&
                        classicalSurface.isNotEmpty() && classicalSurface in screenText,
                    hasContext = hasContext,
                    posRatio = classicalPos.toDouble() / max(classicalTotalLen, 1),
                    readingLength = reading.length,
                    screenText = screenText,
                    classicalFull = classicalWords.joinToString("") { it.output },
                    chunkStartInClassical = classicalPos,
                    chunkEndInClassical = classicalPos + classicalSurface.length,
                )
            )
            ShadowDecision(
                start = mark.start,
                end = mark.end,
                classicalSurface = classicalSurface,
                s9Surface = mark.surface,
                prob = p,
                protected = protected,
                decision = ProtectedSegments.decide(p, protected),
                classicalRecordKnown = classicalRecord != null,
                s9RecordKnown = s9Record != null,
                protectedBy = protectedBy,
            )
        }
        shadowSink?.invoke(out)
        return out
    }
}
