package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ExactInputCandidatePromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ElongationNodes
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.CandidateReranker
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.SumireLmReranker

/**
 * 変換エンジン「sumire_lm」: Sumire の全読み候補（文節分離の N-best、最大 [POOL_SIZE]）をリランカー
 * （[CandidateReranker]）で採点して 1 位を決める。表（リランカー）が無ければ Sumire の順のまま。
 * zenz は削除済み。マージン（1 位と 2 位のスコア差）は表示・ログ用に返すだけで、追加の判定はしない。
 * [DEFAULT_MARGIN_THRESHOLD_CENTS] は旧 zenz ゲートの設定値の既定（設定キー互換のため残す）。
 * 差し替え手順は docs/RERANKER_HOOKUP.md。
 */
object SumireLmGate {
    const val POOL_SIZE = 50

    /** 2026-11-07 の並べ替えの歯止め（1 字漢字への差し替え・文頭の助詞・長い読みの 1 字漢字）。評価用に切り替え可能。 */
    @Volatile
    @JvmStatic
    var guards1107: Boolean = true
    /** カタカナ化差し戻しガード（A/B 検証用）。 */
    @Volatile
    @JvmStatic
    var katakanaSwapGuard: Boolean = true
    /** ガード適用の上限読み長（A/B 検証用。実測で 16+ 文字が変更の 66.3% / net -57）。既定は制限なし。 */
    @Volatile
    @JvmStatic
    var maxGuardReadingLen: Int = Int.MAX_VALUE
    /** 設定値（百分の一単位）の既定 = マージン 0.50。 */
    const val DEFAULT_MARGIN_THRESHOLD_CENTS = 50

    class Decision(
        /** リランカーの 1 位（Sumire の候補そのもの）。 */
        val top: Candidate,
        /** 1 位と 2 位のスコア差。候補が 1 つなら null。 */
        val margin: Double?,
        /** 並べ替えた全読み候補（スコア降順）。 */
        val ranked: List<Candidate>,
        /** [ranked] と同じ順のリランカースコア（線形モデルの単位、大きいほど良い）。 */
        val scores: List<Double> = emptyList(),
    )

    /**
     * [candidates] のうち読み全体を覆う候補（重複なし、先頭から [POOL_SIZE] 件、Sumire の順 = rank）を採点する。
     * 全読み候補が無い・ユーザー辞書か学習辞書の候補が先頭（守る）なら null。
     */
    /** 評価用（JVM のダンプ）: プール・入力・特徴量・点・並べ替え後の順を受け取る。端末では null。 */
    @Volatile
    var debugSink: ((List<Candidate>, List<SumireLmReranker.Input>, List<Map<String, Double>>?, DoubleArray, List<Int>) -> Unit)? = null

    /**
     * 数字の歯止め（2026-12-09）: ラティス 1 位にある数字（5時・41分）を、並べ替えが数字の無い表記（誤字・よんじゅう…）に
     * 替えるのを止める（h56 の ndig は数字入りの候補を罰するので、時刻・数量の読みで数字を消していた: ごじななー→誤字なな）。
     */
    @Volatile
    var numberGuard: Boolean = true

    /** 係り受けの決め手（[DependencyCue]）。評価用に切り替え可能。 */
    @Volatile
    var dependencyCue: Boolean = true

    fun rerank(
        reranker: CandidateReranker,
        input: String,
        leftContext: String,
        candidates: List<Candidate>,
        segmentsOf: (Candidate) -> List<CandidateConversionSegment>,
        isExcluded: (Candidate) -> Boolean = { false },
        contextBonus: ScreenContextBonus? = null,
        isContextWord: ((String) -> Boolean)? = null,
    ): Decision? {
        val seen = HashSet<String>()
        val pool = candidates.asSequence()
            .filter { it.length.toInt() == input.length && isRerankable(it) && !isExcluded(it) && seen.add(it.string) }
            .take(POOL_SIZE)
            .toList()
        // ユーザー辞書・学習辞書の語を含む経路が先頭なら守る（学習はラティスの中で効くので、学習した文は Sumire 自身の
        // 1 位になる。ここで差し替えると、直した変換が次も LM の好みに戻されて学習が効かない）。
        if (pool.isEmpty() || pool[0].type == CANDIDATE_TYPE_USER_DICTIONARY || pool[0].type == CANDIDATE_TYPE_LEARNED_DICTIONARY) return null
        // 入力そのもの（はい 等、ExactInputCandidatePromotionPolicy の対象）が先頭なら並べ替えない。本家 #1442 は左文脈で
        // はい→肺 に替わるのを、並べ替えの後に先頭へ戻して防いだ。ここでは並べ替え自体をしない。
        if (pool[0].string == input && ExactInputCandidatePromotionPolicy.isPromotedInput(input)) return null
        val inputs = pool.mapIndexed { rank, c ->
            val segs = segmentsOf(c)
            SumireLmReranker.Input(
                surface = c.string,
                cost = c.score,
                rank = rank,
                nseg = segs.size,
                type = c.type.toInt(),
                tokens = segs.map { it.output },
                readings = segs.map { if (it.inputStart in 0..it.inputEnd && it.inputEnd <= input.length) input.substring(it.inputStart, it.inputEnd) else "" },
            )
        }
        val typed = reranker as? com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.SumireLmTyped
        val feats: List<Map<String, Double>>?
        val scores = if (typed != null && debugSink != null) {
            val (sc, fs) = typed.scoreWithFeatures(leftContext, inputs); feats = fs; sc
        } else { feats = null; reranker.score(leftContext, inputs) }
        // 画面文脈（入力欄の前後・最近の確定・任意のユーザー補助）にある語への小さな加点。上位・僅差の候補だけ（ScreenContextBonus）。
        var bonusApplied = false
        var topWithoutBonus = -1
        contextBonus?.let { bonus ->
            val add = bonus.bonuses(inputs.map { it.tokens }, scores)
            topWithoutBonus = pool.indices.maxWithOrNull(compareBy<Int> { scores[it] }.thenByDescending { it }) ?: -1
            for (k in scores.indices) scores[k] += add[k]
            bonusApplied = add.any { it > 0.0 }
        }
        // 係り受けの決め手（2026-12-10）: 同じ読みで漢字だけ違う候補どうしだけ、名詞＋格助詞→用言 の PPMI で加点（表が無ければ何もしない）。
        if (dependencyCue) DependencyCue.promote(inputs.map { it.tokens }, inputs.map { it.readings }, scores)
        // 雰囲気（話題）ベクトル（2026-12-11、[TopicCue]）: 左文脈・最近の確定・画面の語の話題と、漢字だけ違う候補の語の近さで加点（表が無ければ何もしない）。
        TopicCue.promote(inputs.map { it.tokens }, inputs.map { it.readings }, scores, leftContext,
            com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon.current()) { k ->
            pool[k].type == CANDIDATE_TYPE_USER_DICTIONARY || pool[k].type == CANDIDATE_TYPE_LEARNED_DICTIONARY
        }
        // 同点は Sumire の順を保つ。
        var order = pool.indices.sortedWith(compareByDescending<Int> { scores[it] }.thenBy { it })
        if (blocksRareSingleKanji(input, pool, order[0])) {
            // 短い読み（2〜3 字）を、Sumire が 1 位にしていない 1 字漢字（おけ→岡、くさ→日 のような稀な読み）に替えない。
            order = listOf(0) + order.filter { it != 0 }
        }
        val withinGuardLen = input.length <= maxGuardReadingLen
        if (katakanaSwapGuard && withinGuardLen) keepHiraganaOverKatakanaSwap(pool, order, scores)?.let { order = it }
        if (guards1107 && withinGuardLen) {
            val toks = inputs.map { it.tokens }
            keepHiraganaOverSingleKanjiSwap(toks, order, scores)?.let { order = it }
            avoidSentenceInitialParticle(leftContext, toks, inputs.map { it.readings }, order, scores)?.let { order = it }
            avoidLoneLongReadingKanji(input, pool, order, scores)?.let { order = it }
            avoidShortKatakanaToken(pool, toks, order, scores)?.let { order = it }
            keepFinalParticleKana(pool, order, scores)?.let { order = it }
        }
        keepTrailingElongation(input, pool, order)?.let { order = it }
        var contextKept = false
        if (isContextWord != null) {
            keepContextWordTop(inputs.map { it.tokens }, order, isContextWord)?.let {
                order = it
                contextKept = true
                ScreenContextStore.rerankKeptContext++
            }
        }
        // 確認用の数（メモリだけ）: 加点が付いたか・加点で 1 位が変わったか（設定「画面の文脈」の状態表示）
        val withBonusTop = if (bonusApplied) pool.indices.sortedWith(compareByDescending<Int> { scores[it] }.thenBy { it }).first() else -1
        // 端末では加点はラティス（ContextLexicon）に移したので contextBonus は渡されない。渡されたときだけ数える。
        if (contextBonus != null) {
            ScreenContextStore.noteConversion(input, bonusApplied, bonusApplied && topWithoutBonus >= 0 && withBonusTop != topWithoutBonus)
        }
        if (numberGuard) keepLatticeNumber(pool, order)?.let { order = it }
        if (oddReadingGuard) avoidIntroducedOddReading(inputs.map { it.tokens }, inputs.map { it.readings }, order)?.let { order = it }
        // 識別学習の並べ替え段（2026-12-10、[DiscRerank]）: 表が無ければ何もしない。歯止めが 1 位を替えた文には使わない。
        val discTable = DiscRerank.weights
        val discOrder = DiscRerank.apply(pool.map { it.string }, inputs.map { it.tokens }, inputs.map { it.readings }, scores, order, discTable)
        if (discOrder != null) order = discOrder
        // ラティス 1 位を守る道（2026-12-11）: 識別学習の確信度が高いときだけ、並べ替えが替えたラティス 1 位に戻す。
        else DiscRerank.keepLattice(
            pool.map { it.string }, inputs.map { it.tokens }, inputs.map { it.readings }, scores, order,
            if (DiscRerank.singleWeightRead) discTable else DiscRerank.weights,
        )?.let { order = it }
        // 歯止めの学習版（2026-12-13、[GuardLearn]）: 歯止めが点の 1 位を替えた文で、学習の確率が高ければ点の 1 位に戻す（画面文脈で守った文は除く）。
        if (!contextKept && !com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.GuardLearn.overProperNoun) com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.GuardLearn.apply(
            pool.map { it.string }, inputs.map { it.readings }, scores, order,
        )?.let { order = it }
        // 固有名詞の歯止め（2026-12-11）: 最後の 1 位が、ラティス 1 位に無い固有名詞だけの語（鳥羽・保田・宇野）を持ち込むなら、
        // 持ち込まない最上位の候補を 1 位にする。画面・最近の確定にある語（isContextWord / ContextLexicon）、ユーザー辞書・学習の語は許す。
        if (properNounGuard) {
            val ctx = isContextWord ?: com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon.current()?.let { lex -> { t: String -> lex.wordBonus(t) > 0 } }
            avoidIntroducedProperNoun(input, inputs.map { it.tokens }, inputs.map { it.readings }, order, ctx) { k ->
                pool[k].type == CANDIDATE_TYPE_USER_DICTIONARY || pool[k].type == CANDIDATE_TYPE_LEARNED_DICTIONARY
            }?.let { order = it }
        }
        // 歯止めの学習版を固有名詞の歯止めの後にも効かせる（既定オフ、[GuardLearn.overProperNoun]）。
        // 条件つき（2026-12-14、[GuardLearn.pnLatticeKanjiOnly]）: 戻した 1 位が持ち込む固有名詞の区間で、ラティス 1 位が漢字を含まない
        // （かな・ひらがな: とりま→鳥羽、ほたえな→保田）なら戻さず、固有名詞の歯止めの順のまま。
        if (!contextKept && com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.GuardLearn.overProperNoun) com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.GuardLearn.apply(
            pool.map { it.string }, inputs.map { it.readings }, scores, order,
        )?.let { restored ->
            val blocked = properNounGuard && com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.GuardLearn.pnLatticeKanjiOnly && run {
                val ctx = isContextWord ?: com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon.current()?.let { lex -> { t: String -> lex.wordBonus(t) > 0 } }
                avoidIntroducedProperNoun(input, inputs.map { it.tokens }, inputs.map { it.readings }, restored, ctx, onlyKanaLatticeSpans = true) { k ->
                    pool[k].type == CANDIDATE_TYPE_USER_DICTIONARY || pool[k].type == CANDIDATE_TYPE_LEARNED_DICTIONARY
                } != null
            }
            if (!blocked) order = restored
        }
        // 同音異義語はひらがな優先（2026-12-13、既定オフ、[HomophoneHiragana]）: 1 位と同音の別漢字が僅差なら、その語をひらがなにした候補を 1 位に。
        com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.HomophoneHiragana.apply(
            pool.map { it.string }, inputs.map { it.tokens }, inputs.map { it.readings }, scores, order,
        ) { k -> pool[k].type == CANDIDATE_TYPE_USER_DICTIONARY || pool[k].type == CANDIDATE_TYPE_LEARNED_DICTIONARY }?.let { order = it }
        // 点数表（2026-12-17、[NkScoreStage]）: 歯止めまで済んだ並びの上位 12 件だけを新しい採点モデル（強制デコードの点＋古典の順位）で
        // 並べ替える。候補は増やさない。先頭がユーザー辞書・学習なら何もしない。表（files/sumire_lm/nks/）が無い・無効なら従来どおり。
        val preNkOrder = order
        var nkReordered = false
        if (!contextKept) {
            com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScoreStage.apply(input, pool.map { it.string }, order) { k ->
                pool[k].type == CANDIDATE_TYPE_USER_DICTIONARY || pool[k].type == CANDIDATE_TYPE_LEARNED_DICTIONARY
            }?.let { order = it; nkReordered = (it != preNkOrder) }
        }
        debugSink?.invoke(pool, inputs, feats, scores, order)
        val margin = if (order.size > 1) {
            if (nkReordered) {
                val fs = com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScoreStage.model?.lastScores
                if (fs != null && fs.size >= 2) {
                    val s = fs.sortedArrayDescending()
                    s[0] - s[1]
                } else null
            } else scores[order[0]] - scores[order[1]]
        } else null
        return Decision(top = pool[order[0]], margin = margin, ranked = order.map { pool[it] }, scores = order.map { scores[it] })
    }

    /**
     * 変な読みの歯止め（2026-12-09 訂正ログ）: 並べ替えが、ラティス 1 位に無い「変な読みの語」（odd_a/odd_b の 読み・表記の組:
     * 文＝かざり・木＝すなお・器町 など、ラティスでは罰を受けている名前読み）を持ち込むなら、持ち込まない最上位の候補を 1 位にする。
     * ラティスは odd 表で罰を足しているのに、リランカーは表を知らずに戻していた（端末: もちろんかざりにはしない → もちろん文にはしない、
     * すなお！ → 木！）。表が読み込まれていなければ（oddCost が常に 0）何もしない。変えないなら null。
     */
    @Volatile
    var oddReadingGuard: Boolean = true

    /** 固有名詞の歯止め（[avoidIntroducedProperNoun]）。評価用に切り替え可能。 */
    @Volatile
    var properNounGuard: Boolean = true

    /**
     * 並べ替え後の 1 位が、ラティス 1 位（order 0 = pool 0）に無い「読み区間・表記」の組で、システム辞書では固有名詞だけ
     * （[com.kazumaproject.markdownhelperkeyboard.converter.graph.ProperNounSpans]）の語を含むなら、含まない最上位の候補を 1 位にする。
     * 画面文脈の語（[isContextWord]）と、ユーザー辞書・学習の候補（[protectedAt]）は許す。変えないなら null。
     */
    internal fun avoidIntroducedProperNoun(
        input: String,
        tokens: List<List<String>>,
        readings: List<List<String>>,
        order: List<Int>,
        isContextWord: ((String) -> Boolean)?,
        onlyKanaLatticeSpans: Boolean = false,
        protectedAt: (Int) -> Boolean = { false },
    ): List<Int>? {
        if (order.isEmpty() || order[0] == 0) return null
        fun spans(c: Int): List<Triple<Int, Int, String>> {
            val out = ArrayList<Triple<Int, Int, String>>()
            var p = 0
            val r = readings[c]
            for (k in tokens[c].indices) {
                val y = r.getOrElse(k) { "" }
                out += Triple(p, p + y.length, tokens[c][k])
                p += y.length
            }
            return out
        }
        val latticeList = spans(0)
        val lattice = latticeList.toHashSet()
        fun latticeHasKanji(from: Int, to: Int): Boolean = latticeList.any { l ->
            l.first < to && l.second > from && l.third.any { ch -> ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' || ch == '々' }
        }
        // 画面の名前（ScreenNames）が読める区間は許す（後段の名前の差し替えが、並べ替えの選んだ名前の表記を画面の表記に直す: 西城→西條）
        val nameSpans = com.kazumaproject.markdownhelperkeyboard.converter.graph.ScreenNames.matchesFor(input).mapTo(HashSet()) { it.start to it.end }
        fun introduces(c: Int): Boolean {
            if (c == 0 || protectedAt(c)) return false
            for (s in spans(c)) {
                if (s.first == s.second || s in lattice || (s.first to s.second) in nameSpans) continue
                // onlyKanaLatticeSpans: ラティス 1 位のその区間（重なる語）が漢字を含むなら持ち込みとみなさない（漢字→漢字の置き換えは許す）
                if (onlyKanaLatticeSpans && latticeHasKanji(s.first, s.second)) continue
                // ひらがなだけの語（えいが 等、人名の読みだけの項目）は名前の持ち込みとみなさない
                if (s.third.all { it in '\u3041'..'\u309F' || it == 'ー' }) continue
                if (!com.kazumaproject.markdownhelperkeyboard.converter.graph.ProperNounSpans.isProperOnly(input, s.first, s.second, s.third)) continue
                if (isContextWord != null && isContextWord(s.third)) continue
                return true
            }
            return false
        }
        if (!introduces(order[0])) return null
        val keep = order.firstOrNull { !introduces(it) } ?: return null
        return listOf(keep) + order.filter { it != keep }
    }

    internal fun avoidIntroducedOddReading(tokens: List<List<String>>, readings: List<List<String>>, order: List<Int>): List<Int>? {
        if (order.isEmpty() || order[0] == 0) return null
        val lattice = HashSet<String>()
        for (k in tokens[0].indices) lattice += readings[0].getOrElse(k) { "" } + "\t" + tokens[0][k]
        fun introducesOdd(c: Int): Boolean {
            val t = tokens[c]; val r = readings[c]
            for (k in t.indices) {
                val y = r.getOrElse(k) { "" }
                if (y.isEmpty() || (y + "\t" + t[k]) in lattice) continue
                if (com.kazumaproject.markdownhelperkeyboard.converter.graph.SystemDictionaryErrata.oddCost(y, t[k]) > 0) return true
            }
            return false
        }
        if (!introducesOdd(order[0])) return null
        val keep = order.firstOrNull { !introducesOdd(it) } ?: return null
        return listOf(keep) + order.filter { it != keep }
    }

    private fun isDigitChar(c: Char) = c in '0'..'9' || c in '０'..'９'
    private const val NUMBER_CHARS = "0123456789０１２３４５６７８９〇一二三四五六七八九十百千万億"

    /**
     * ラティス 1 位（pool[0]）と並べ替え後の 1 位の違う区間（共通の頭と尾を除いた真ん中）で、ラティス側に算用数字があり、
     * 並べ替え側に数字（算用・漢数字）が 1 つも無ければ、ラティス 1 位を先頭に戻す。変えないなら null。
     */
    internal fun keepLatticeNumber(pool: List<Candidate>, order: List<Int>): List<Int>? {
        if (order.isEmpty() || order[0] == 0) return null
        val a = pool[0].string
        val b = pool[order[0]].string
        var p = 0
        while (p < a.length && p < b.length && a[p] == b[p]) p++
        var q = 0
        while (q < a.length - p && q < b.length - p && a[a.length - 1 - q] == b[b.length - 1 - q]) q++
        val ma = a.substring(p, a.length - q)
        val mb = b.substring(p, b.length - q)
        if (ma.none { isDigitChar(it) } || mb.any { it in NUMBER_CHARS }) return null
        return listOf(0) + order.filter { it != 0 }
    }

    /**
     * リランカーで採点してよい候補か。表は Sumire のラティス経路（N-best）だけで学習していて、コストは経路コスト。
     * かなそのまま・カタカナ（種別 3/4、コスト 6000 固定）・半角カタカナ（31）・絵文字/顔文字/記号（11/12/13/21）・
     * 単漢字辞書（7）・読み一致の単語（2）・読み誤り補正（15）・UT 辞書などは経路コストと尺度が違う（ずっと小さい）ので、
     * dcost の重みで大きく持ち上がって 1 位になっていた（端末報告: 半角カナ・🈚・岡 が先頭）。これらは採点せず Sumire の並びのまま。
     * 経路由来の種別: 1（通常）、28/34（ユーザー辞書・学習を含む経路）、30/31（全角/半角の数字記号だけの経路）。
     */
    fun isRerankable(c: Candidate): Boolean {
        val t = c.type.toInt()
        if (t != 1 && t != 28 && t != 34 && t != 30 && t != 31) return false
        return c.string.none { it in '\uFF61'..'\uFF9F' }
    }

    /**
     * 語末の母音の伸ばし（よくないのおお・そうなのおお）をかなのまま残す。表は伸ばしの母音を語として学習しておらず
     * （語彙外）、の＋大・の＋王 のような漢字 1 字の名詞を選んでいた（端末報告）。リランカー 1 位が伸ばしを崩していて、
     * プールに伸ばしをかなで残す候補があれば、その中でスコアが一番高いものを 1 位にする（残りの順はそのまま）。
     * 変えないなら null。
     */
    internal fun keepTrailingElongation(input: String, pool: List<Candidate>, order: List<Int>): List<Int>? {
        if (order.isEmpty()) return null
        val run = ElongationNodes.trailingRun(input) ?: return null
        if (pool[order[0]].string.endsWith(run)) return null
        val keep = order.firstOrNull { pool[it].string.endsWith(run) } ?: return null
        return listOf(keep) + order.filter { it != keep }
    }

    /**
     * 画面文脈の語（入力欄の前後・画面・最近の確定にある語、[isContextWord]）を含む Sumire の 1 位を、その語を含まない候補に
     * 差し替えない（2026-11-15 端末: 入力欄に 中野 があっても なかの → 中の）。文脈の加点はラティスの中で付けていて
     * （ContextLexicon）、リランカー自身は文脈の語を知らない。左文脈に 中野 があると LM は 中野中野 の繰り返しを嫌って
     * 中の を選ぶので、学習の経路を守るのと同じく文脈の語の経路を守る。差し替え先も別の文脈の語を含むなら（文脈どうし）
     * リランカーに任せる。変えないなら null。
     */
    internal fun keepContextWordTop(tokens: List<List<String>>, order: List<Int>, isContextWord: (String) -> Boolean): List<Int>? {
        if (order.isEmpty() || order[0] == 0) return null
        val sumire = tokens[0]
        val picked = tokens[order[0]].toSet()
        val ctxInSumire = sumire.filter { it !in picked && isContextWord(it) }
        if (ctxInSumire.isEmpty()) return null
        val sumireSet = sumire.toSet()
        if (picked.any { it !in sumireSet && isContextWord(it) }) return null
        return listOf(0) + order.filter { it != 0 }
    }

    /** カタカナをひらがなに畳んだ文字列（ー はそのまま）。 */
    internal fun foldKatakana(s: String): String = buildString(s.length) {
        for (ch in s) append(if (ch in '\u30A1'..'\u30F6') ch - 0x60 else ch)
    }

    /** ひらがな→カタカナの書き換えだけの差し替えを止めるリランカーの差（これ未満なら Sumire の 1 位のまま）。 */
    const val KATAKANA_SWAP_MARGIN = 1.5

    /**
     * リランカー 1 位が、Sumire の 1 位のひらがなの部分をカタカナにしただけ（カタカナを畳むと Sumire の 1 位と同じ）で、
     * スコアの差が [KATAKANA_SWAP_MARGIN] 未満なら Sumire の 1 位に戻す（端末報告: かわいそすぎやろ → カワイソスぎやろ。
     * 表はネット語のカタカナ語を語彙に持ち、Sumire の口語のかなの語は語彙外で低く出る。ひらがなの出力は良い、強制は悪い）。
     * 変えないなら null。
     */
    internal fun keepHiraganaOverKatakanaSwap(pool: List<Candidate>, order: List<Int>, scores: DoubleArray): List<Int>? {
        if (order.isEmpty() || order[0] == 0) return null
        val top = pool[order[0]].string
        val sumire = pool[0].string
        if (top == sumire || top.none { it in '\u30A1'..'\u30F6' } || foldKatakana(top) != sumire) return null
        if (scores[order[0]] - scores[0] >= KATAKANA_SWAP_MARGIN) return null
        return listOf(0) + order.filter { it != 0 }
    }

    /** 短いカタカナの語を、その部分だけがカタカナでない候補に替えるリランカーの差（これ未満なら替える）。 */
    const val SHORT_KATAKANA_MARGIN = 1.5

    private fun isKatakanaWord(s: String): Boolean = s.length in 2..4 && s.all { it in '\u30A1'..'\u30FA' }

    /**
     * 1 位に読み 2〜4 字のカタカナだけの語（ツクヨ・タスカ・ソラン・トンカ・チョト・クライン・ヤバ、ー を含まない）があり、
     * その語のところだけがカタカナでない（前後の表記は同じ）候補（ひらがなを含む表記）が差 [SHORT_KATAKANA_MARGIN] 未満にあれば、その最上位を 1 位にする
     * （2026-11-07 端末: 10分もあったらツクヨ・繋がっトンカ・帰りクラインちゃう。辞書の固有名詞のカタカナがかなの並びを取っていた。
     * 分からない語はひらがなでよく、強制のカタカナは悪い）。変えないなら null。
     */
    internal fun avoidShortKatakanaToken(pool: List<Candidate>, tokens: List<List<String>>, order: List<Int>, scores: DoubleArray): List<Int>? {
        if (order.size < 2) return null
        val t = tokens[order[0]]
        val k = t.indexOfFirst(::isKatakanaWord)
        if (k < 0) return null
        val prefix = t.subList(0, k).joinToString("")
        val suffix = t.subList(k + 1, t.size).joinToString("")
        val best = scores[order[0]]
        for (j in order.drop(1)) {
            if (best - scores[j] >= SHORT_KATAKANA_MARGIN) break
            val s = pool[j].string
            if (s.length <= prefix.length + suffix.length || !s.startsWith(prefix) || !s.endsWith(suffix)) continue
            val mid = s.substring(prefix.length, s.length - suffix.length)
            // 替え先にカタカナがある・漢字だけ（マジ → 本気 のような当て字）は採らない。ひらがなを含む表記だけ。
            if (mid.any { it in '\u30A1'..'\u30FA' } || mid.none { it in '\u3041'..'\u3096' }) continue
            return listOf(j) + order.filter { it != j }
        }
        return null
    }

    /** 1 字漢字への差し替え・文頭の助詞・長い読みの 1 字漢字を止めるリランカーの差（これ未満なら止める）。 */
    const val SINGLE_KANJI_SWAP_MARGIN = 1.5
    const val INITIAL_PARTICLE_MARGIN = 3.0
    const val LONE_KANJI_MARGIN = 1.0

    private fun isAllHiragana(s: String): Boolean = s.isNotEmpty() && s.all { it in '\u3041'..'\u3096' || it == 'ー' }

    /**
     * リランカー 1 位が、Sumire の 1 位と同じ語分割で、Sumire のひらがなの語を 1 字漢字に替えただけ（しとく→し得）で、
     * 差が [SINGLE_KANJI_SWAP_MARGIN] 未満なら Sumire の 1 位に戻す（2026-11-07 端末: めちゃたのしみしとく → し得）。
     * 補助動詞・縮約（とく・とる・ちゃう）はひらがなで書くのが普通で、表は稀な 1 字漢字の語に引っ張られる。変えないなら null。
     */
    internal fun keepHiraganaOverSingleKanjiSwap(tokens: List<List<String>>, order: List<Int>, scores: DoubleArray): List<Int>? {
        if (order.isEmpty() || order[0] == 0) return null
        val top = tokens[order[0]]
        val sumire = tokens[0]
        if (top.size != sumire.size || top.isEmpty()) return null
        var swapped = false
        for (k in top.indices) {
            if (top[k] == sumire[k]) continue
            if (!(isSingleKanji(top[k]) && isAllHiragana(sumire[k]) && sumire[k].length >= 2)) return null
            swapped = true
        }
        if (!swapped || scores[order[0]] - scores[0] >= SINGLE_KANJI_SWAP_MARGIN) return null
        return listOf(0) + order.filter { it != 0 }
    }

    private val INITIAL_PARTICLES = setOf("は", "が", "を", "に", "へ")

    /**
     * 文頭（左文脈なし・文末記号や改行の直後）の 1 字の助詞（は|磨いて）は日本語として来ない。1 位がそうなら、先頭の語が
     * 違う候補のうち一番スコアの高いもの（歯磨いて）を、差が [INITIAL_PARTICLE_MARGIN] 未満なら 1 位にする（2026-11-07 端末）。
     * 変えないなら null。
     */
    internal fun avoidSentenceInitialParticle(
        leftContext: String,
        tokens: List<List<String>>,
        readings: List<List<String>>,
        order: List<Int>,
        scores: DoubleArray,
    ): List<Int>? {
        if (order.isEmpty()) return null
        val left = leftContext.trimEnd(' ', '\u3000')
        if (left.isNotEmpty() && left.last() !in "。！？!?\n") return null
        val t0 = tokens[order[0]].firstOrNull() ?: return null
        if (t0 !in INITIAL_PARTICLES || readings[order[0]].firstOrNull() != t0) return null
        // 助詞の字だけを替えた候補（は|磨いて→歯|磨いて）に限る。残りまで変わる候補（はよしてや→羽吉手や）は採らない。
        val rest = tokens[order[0]].joinToString("").substring(t0.length)
        val alt = order.drop(1).firstOrNull {
            val f = tokens[it].firstOrNull()
            f != null && f !in INITIAL_PARTICLES && tokens[it].joinToString("").endsWith(rest) &&
                tokens[it].joinToString("").length - rest.length == 1
        } ?: return null
        if (scores[order[0]] - scores[alt] >= INITIAL_PARTICLE_MARGIN) return null
        return listOf(alt) + order.filter { it != alt }
    }

    /**
     * 入力全体（4 字以下）が読み 3 字以上の 1 字漢字（うれし→嬉）になったら、その漢字を含む送り仮名つきの表記（嬉し）のうち
     * 一番スコアの高いものを、差が [LONE_KANJI_MARGIN] 未満なら 1 位にする（2026-11-07 端末）。
     * 変えないなら null。
     */
    internal fun avoidLoneLongReadingKanji(input: String, pool: List<Candidate>, order: List<Int>, scores: DoubleArray): List<Int>? {
        if (order.isEmpty() || input.length !in 3..4) return null
        val top = pool[order[0]].string
        if (!isSingleKanji(top)) return null
        // 送り仮名つきの表記（嬉し）があるときだけ替える。名詞として 1 字で立つ漢字（さかな→魚）にはそれが無いので変わらない。
        val alt = order.drop(1).firstOrNull { val s = pool[it].string; s.length >= 2 && s.startsWith(top) && isAllHiragana(s.substring(1)) }
            ?: return null
        if (scores[order[0]] - scores[alt] >= LONE_KANJI_MARGIN) return null
        return listOf(alt) + order.filter { it != alt }
    }

    /** 文末の終助詞を漢字の名詞に替えた 1 位を、かなの終助詞の候補に戻すリランカーの差（これ未満なら戻す）。 */
    const val FINAL_PARTICLE_MARGIN = 2.0

    private const val FINAL_PUNCT = "。！？!?ー～〜…"
    private val FINAL_PARTICLE_HEADS = setOf("", "や", "よ", "だ", "か")

    private fun isKanji(c: Char) = c in '\u4E00'..'\u9FFF' || c == '々'

    /**
     * 文末（後ろの 。！？ー〜 は除く）で、1 位が終助詞の読みを漢字 1〜2 字の名詞にしている（なさそ屋根・関与に値・関与に寝）とき、
     * 同じ前半のまま末尾を かな の終助詞（ね・やね・よ・だね・かな …、末字が ね/よ/な/わ）にした候補が差 [FINAL_PARTICLE_MARGIN]
     * 未満にあれば、その最上位を 1 位にする（2026-11-08 端末: 使うメリットなさそ屋根）。漢字が送り仮名つき（帰るね）・
     * 末尾が名詞＋ね（家ね）・前半が無い（船 → ふね）なら替えない。変えないなら null。
     */
    internal fun keepFinalParticleKana(pool: List<Candidate>, order: List<Int>, scores: DoubleArray): List<Int>? {
        if (order.size < 2) return null
        val top = pool[order[0]].string
        val punct = top.takeLastWhile { it in FINAL_PUNCT }
        val t = top.dropLast(punct.length)
        val best = scores[order[0]]
        for (j in order.drop(1)) {
            if (best - scores[j] >= FINAL_PARTICLE_MARGIN) break
            val s = pool[j].string
            if (!s.endsWith(punct)) continue
            val a = s.dropLast(punct.length)
            var p = 0
            while (p < t.length && p < a.length && t[p] == a[p]) p++
            if (p == 0) continue
            val dT = t.substring(p)
            val dA = a.substring(p)
            if (dT.length !in 1..2 || !dT.all(::isKanji)) continue
            if (dA.length !in 1..3 || !isAllHiragana(dA) || dA.last() !in "ねよなわ") continue
            if (dA.dropLast(1) !in FINAL_PARTICLE_HEADS) continue
            return listOf(j) + order.filter { it != j }
        }
        return null
    }

    private fun isSingleKanji(s: String): Boolean =
        s.length == 1 && (s[0] in '\u4E00'..'\u9FFF' || s[0] == '々')

    /** 稀な 1 字漢字への差し替えを止めるか（[pool] は Sumire の順、[top] はリランカー 1 位の位置）。 */
    internal fun blocksRareSingleKanji(input: String, pool: List<Candidate>, top: Int): Boolean {
        if (top == 0 || input.length !in 2..3 || !isSingleKanji(pool[top].string)) return false
        // Sumire の 1 位も 1 字漢字（はし→橋/箸）で、その近く（上位 4 件）の 1 字漢字どうしなら文脈で選び直してよい。
        return !(isSingleKanji(pool[0].string) && top <= 3)
    }

}
