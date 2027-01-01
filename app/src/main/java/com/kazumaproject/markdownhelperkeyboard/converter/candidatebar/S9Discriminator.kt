package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import kotlin.math.exp
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min

/**
 * S9検証・修正型の判別器（2026-12-27、影統合）。
 *
 * 古典最終とS9が食い違う区間について、自動採用 / 印 / 古典維持の三択を決める
 * 小さなロジスティック回帰。重みは tools/eval_hark/s9_discriminator.py の全データ学習
 * （combined条件 big pool200＋最小対調整用126対、壊し2倍重み、
 * 報告用候補80対は未使用、extra教師は旧古典と分布がずれるため除外）を
 * そのまま埋め込んだもの。交差検証 th=0.5 で文単位重み付き+24
 * （big+6 / 最小対+18）、th=0.6 の chunk 重み付きは+31。
 * 全部かな化は増えなかった。
 *
 * 本番経路への配線は、自動採用・印については影のみ: [shadowEnabled] が false（既定）の間は
 * 記録せず、true でも判定を記録するだけで表記・確定・印は変えない。既定オンは実画面確認と
 * 保護区間の実データ確認の後（レポート「既定オン判断に必要な残り」参照）。
 * 例外は下段の並びだけ（2026-12-29）: S9 の印計算が既に走った停止時に限り [evaluate] で
 * 食い違い全部（印ゲート未満含む）を採点し、p ≥ 0.3・非保護の S9 表記をチップ候補の
 * 2 番目（今の表記の次）に置く（[AiMarks.suggestionsFrom]）。1 位・確定・印・タップ受け入れは
 * 変えず、今まで出ていた候補も落とさない（並びだけが変わる）。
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
        /** S9文全体margin（教師ラベルとの突き合わせ用。集計では帯だけ使う）。 */
        val margin: Double = Double.NaN,
        /** 区間margin。null = spanMargins未充填/不一致で文全体marginに落とした。 */
        val spanMargin: Double? = null,
        /** 印の範囲に重なる古典の語全体の表記（教師照合用。範囲をまたぐ語を含む）。 */
        val classicalOverlapSurface: String = "",
    )

    // s9_discriminator.py --export-json（2026-12-28、combined pool200）の全データ学習値。
    // 素性順は FEAT_NAMES と同じ。標準化（mean/sd）込みで再現する。
    private val WEIGHTS = doubleArrayOf(
        0.29607961102374736, 0.21481957851061304, 0.4406620470127577, -0.302444055509438,
        -0.12918517085993736, 0.6172038376468791, 0.9423008701372136, -0.7184564700652062,
        0.23581254025905785, -0.05752094068439713, 0.3562050303818076, 0.13354986168055186,
        0.1442615028837279, 0.42951430401852664, -0.11750589479884727, 0.026499377629571583,
        0.5400549175447902, 0.0, -0.18223515406187393, -0.6007822380226225,
        -0.33260628789254904, 0.0, 0.420752116080515, 0.44450420307722627,
        0.0, 0.1442615028837279, 0.0, -0.21812071169161223,
        0.11631921910464195, 0.0, 0.34596449325289985, 0.2059083557979768,
        0.0, 0.0,
    )
    private const val BIAS = -0.23490922005225234
    private val MEAN = doubleArrayOf(
        7.557641203707258, 0.7688172043010753, 0.3387096774193548, 1.2441394567846653,
        0.8333333333333334, -1.6201229867245894, 0.21096774193548384, 0.24967741935483873,
        1.586021505376344, 1.6129032258064515, -0.026881720430107527, 0.005376164874551972,
        0.03763440860215054, 0.1935483870967742, 0.2568402679880584, 0.5280577956989247,
        0.956989247311828, 0.0, 0.03763440860215054, 0.043010752688172046,
        0.9838709677419355, 0.0, 0.13440860215053763, 0.021505376344086023,
        0.0, 0.03763440860215054, 0.0, 0.04283818495794954,
        0.05877185836863258, 0.0, 0.02329749103942652, 0.016129032258064516,
        0.0, 0.0,
    )
    private val SD = doubleArrayOf(
        2.3906519963506523, 0.42158903154011496, 0.47327099297165204, 2.165565430398614,
        0.3726779972499653, 2.199438849313214, 0.4029142892681131, 0.40299537601789476,
        0.5732554466689723, 0.6227282691965704, 0.4800626727478072, 0.05156636296000695,
        0.1903104313271812, 0.39507899177148054, 0.2661782738250785, 0.22779240957473898,
        0.20288131566788342, 1e-09, 0.1903104313271809, 0.20288131566788345,
        0.1259717699662365, 1e-09, 0.34109079509810486, 0.1450616952283016,
        1e-09, 0.1903104313271812, 1e-09, 0.15028584004699158,
        0.20829513039285424, 1e-09, 0.10067394816445593, 0.12597176996623638,
        1e-09, 1e-09,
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
        if (!shadowEnabled) return emptyList()
        val out = evaluate(
            reading, classicalWords, marks, ai, protectedSpans, segmentRecords,
            protectedSpanSources, confirmedSurfaces, hasContext, screenText,
        )
        if (out.isNotEmpty()) shadowSink?.invoke(out)
        return out
    }

    /**
     * [spans]（食い違う区間。印ゲート未満・保護区間を含んでよい）を採点する本体。
     * 影記録の可否は呼び出し側（[shadowEvaluate] / IMEService）が決める。下段の並び用に
     * 影がオフでも呼ぶため、ここでは [shadowEnabled] を見ないし記録もしない。
     */
    fun evaluate(
        reading: String,
        classicalWords: List<ChipWord>,
        spans: List<AiMark>,
        ai: AiTop,
        protectedSpans: Set<Pair<Int, Int>>,
        segmentRecords: List<SegmentCandidateRecord> = emptyList(),
        protectedSpanSources: Map<Pair<Int, Int>, Set<String>> = emptyMap(),
        confirmedSurfaces: Set<Pair<String, String>> = emptySet(),
        hasContext: Boolean = false,
        screenText: String = "",
    ): List<ShadowDecision> {
        if (spans.isEmpty()) return emptyList()
        val perSpan = ai.spanMargins?.takeIf { it.size == ai.words.size }
        val out = spans.map { mark ->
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
                margin = ai.margin,
                spanMargin = if (perSpan != null) spanMargin else null,
                classicalOverlapSurface = classicalWords
                    .filter { it.start < mark.end && it.end > mark.start }
                    .joinToString("") { it.output },
            )
        }
        return out
    }
}
