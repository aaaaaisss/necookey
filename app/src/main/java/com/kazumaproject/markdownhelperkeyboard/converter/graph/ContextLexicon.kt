package com.kazumaproject.markdownhelperkeyboard.converter.graph

/**
 * 画面文脈の語の集合（2026-11-15、ラティスの文脈ノード加点 A1 と画面のカタカナ語の一時辞書 A2）。
 *
 * 文脈の層（ScreenContextStore の EDITOR / COMMIT / SCREEN と他アプリの確定）の文字列から、**文脈が変わったときに 1 回だけ**作る
 * （変換ごとには作らない）。メモリだけで保存しない。期限は元の層と同じ（[expiresAt] を過ぎたら作り直す）。
 *
 *  - [words]: 漢字・カタカナの連続（2 字以上）の長さ 2..[MAX_SUBSTRING] の全部分文字列 → 層のビット。
 *    ラティスは入力の読みから作れる (読み, 表記) を全部並べるので、ノードの表記をここで引けば「画面の語を読みに逆引きして
 *    語ごと加点」と同じ（逆引き辞書は不要、候補の語分割にも左右されない）。1 字の漢字・ひらがなだけの語は入らない。
 *  - [stems]: 「漢字 + ひらがな」の漢字の部分（溜める → 溜）→ 層のビット。表記が 漢字 + ひらがな のノード（活用語）だけに、半分の加点。
 *  - [katakana]: カタカナだけの連続（[MIN_KATAKANA] 字以上）。読み = ひらがなに直したもの。ラティスのノードと前方一致の予測に使う。
 *  - [hiragana]: 画面のひらがなだけの語（[hiraganaWordsOf]、2026-12-13）→ 層のビット。表記がひらがなだけのノードがこれと
 *    一致すれば [words] と同じ加点（画面に ねむい とあれば ねむい、眠い とあれば 眠い）。漢字の語の加点はそのまま。
 *  - [partnerKanaForms]: 相手（話者分離で確信が高いものだけ）がかなで書いた語の形とその辞書形
 *    （[partnerKanaFormsOf]、2026-12-29）。2 字の語（つく）や活用違い（相手 つく → 自分 ついた/つい）にも
 *    効かせるため、画面全体の [hiragana]（3 字以上・完全一致のみ）とは別に持つ。自分の文・確信の弱い
 *    相手判定では作らない（呼び出し側で絞る）。加点は [B_SCREEN] と同じで、学習・ユーザー辞書の
 *    ノード自体には付けない（GraphBuilder）。
 *
 * 加点 B（コスト単位、大きいほど強い）は層の最大: 最近の確定 [B_COMMIT]・入力欄の前後 [B_EDITOR]・画面 [B_SCREEN]・他アプリの確定 [B_OTHER]。
 * 参考: ラティス LM の同音の差 川に/革に ≈780、丸め/丸目 ≈510、時期/次期 ≈700（ctx-learning-review-1115）。辞書の語コストは 3000〜8000。
 */
class ContextLexicon private constructor(
    val revision: Long,
    val expiresAt: Long,
    private val words: HashMap<String, Int>,
    private val stems: HashMap<String, Int>,
    /** カタカナ語（読みの先頭の字ごと）。 */
    private val katakanaByFirst: HashMap<Char, MutableList<KanaWord>>,
    /** 独立した漢字 1 字（前が数字なら数字ごと: 版・極・41文）。[pairToken] だけが使う（ラティスの加点には使わない）。 */
    private val singles: Set<String> = emptySet(),
    /** 画面の人名・地名（[ScreenNames]、画面の層だけ）。GraphBuilder が読みを探し、最終の 1 位で画面の表記にする。 */
    val names: List<ScreenNames.Name> = emptyList(),
    /** 画面のひらがなだけの語（[hiraganaWordsOf]）→ 層のビット。 */
    private val hiragana: Map<String, Int> = emptyMap(),
    /** 層のビット → 文字列（作ったときの [build] の texts）。雰囲気ベクトル（TopicCue）が文脈の語を取るのに使う。 */
    val texts: Map<Int, String> = emptyMap(),
    /** 相手がかなで書いた語の形＋辞書形（[partnerKanaFormsOf]）。空なら相手表記同調は発火しない。 */
    private val partnerKanaForms: Set<String> = emptySet(),
) {
    /** 画面のカタカナ語 [surface]（読み [reading]、層のビット [layers]）。 */
    class KanaWord(val reading: String, val surface: String, val layers: Int)

    val isEmpty: Boolean get() =
        words.isEmpty() && stems.isEmpty() && names.isEmpty() && hiragana.isEmpty() && partnerKanaForms.isEmpty()

    val size: Int get() = words.size

    /** 表記 [tango] のノードに足す加点（コスト単位、0 = なし）。 */
    fun nodeBonus(tango: String): Int {
        if (tango.length >= 2) {
            words[tango]?.let { return bonusOf(it) }
        }
        hiraganaBonus(tango).takeIf { it > 0 }?.let { return it }
        partnerKanaBonus(tango).takeIf { it > 0 }?.let { return it }
        val stem = stemOf(tango) ?: return 0
        val m = stems[stem] ?: return 0
        return bonusOf(m) / 2
    }

    /**
     * 表記 [tango] そのものが文脈の語（漢字・カタカナの連続の部分文字列）にあるときの加点（活用語の漢字部の半分の加点は含まない）。
     * [includePartnerKana] = false のときは相手かな表記同調の分を含めない（学習の語を文脈の語で上書きする
     * GraphBuilder.preferContextOverLearned では、学習済みの自分の表記を尊重するため相手かなだけでは上書きしない）。
     */
    fun wordBonus(tango: String, includePartnerKana: Boolean = true): Int {
        if (tango.length < 2) return 0
        words[tango]?.let { return bonusOf(it) }
        hiraganaBonus(tango).takeIf { it > 0 }?.let { return it }
        return if (includePartnerKana) partnerKanaBonus(tango) else 0
    }

    /**
     * 相手がかなで書いた語への同調加点。表記 [tango] がひらがなだけで、その形そのものか辞書形
     * （[inflectionBases]）が相手文のかな表記（[partnerKanaForms]）に実在するときだけ [B_SCREEN]。
     * 相手文に無い語・機能語・1 字には付かない（全部かな化の逃げにしない）。
     */
    fun partnerKanaBonus(tango: String): Int {
        if (partnerKanaForms.isEmpty() || tango.length !in 2..MAX_HIRAGANA) return 0
        if (!tango.all(::isHiraganaOrBar)) return 0
        if (tango in PARTNER_KANA_FUNCTION || isOkuriganaLikeKana(tango)) return 0
        if (tango in partnerKanaForms) return B_SCREEN
        return if (inflectionBases(tango).any { it in partnerKanaForms }) B_SCREEN else 0
    }

    /** 表記 [tango] がひらがなだけで、画面のひらがなの語（[hiraganaWordsOf]）と一致するときの加点（漢字の語と同じ大きさ）。 */
    fun hiraganaBonus(tango: String): Int {
        if (hiragana.isEmpty() || tango.length < MIN_HIRAGANA || !tango.all(::isHiraganaOrBar)) return 0
        hiragana[tango]?.let { return bonusOf(it) }
        // 2026-12-29 実機: 画面の「おなかぽよぽよ」は助詞の切れ目が無く 1 語として拾われ、「ぽよぽよ」と打っても
        // 一致せずカタカナに負けた。4 字以上なら、画面のかなの語の頭か尻に丸ごと現れるときも同じ加点にする。
        if (tango.length < MIN_HIRAGANA_EDGE) return 0
        return hiraganaEdges[tango]?.let { bonusOf(it) } ?: 0
    }

    /**
     * 読み [str] の位置 [start] から始まる画面のかなの語（[MIN_HIRAGANA_EDGE] 字以上）。表記 = 読み。
     * 2026-12-29 実機: 画面の「いきたいとこ」は辞書の 1 語ではなく いき|たい|とこ に割れるので、語ごとの加点
     * （[hiraganaBonus]）では一致せず漢字に負けた。カタカナ語と同じく、かなの句を丸ごと 1 つのノードとして足す。
     */
    fun hiraganaAt(str: String, start: Int): List<KanaWord> {
        val list = hiraganaByFirst[str[start]] ?: return emptyList()
        return list.filter { str.startsWith(it.reading, start) }
    }

    private val hiraganaByFirst: Map<Char, List<KanaWord>> by lazy {
        val out = HashMap<Char, MutableList<KanaWord>>()
        for ((w, layers) in hiragana) {
            if (w.length < MIN_HIRAGANA_EDGE) continue
            out.getOrPut(w[0]) { ArrayList() }.add(KanaWord(w, w, layers))
        }
        out
    }

    /** 画面のかなの語の頭・尻（[MIN_HIRAGANA_EDGE] 字以上、語そのものより短いもの）→ 層のビット。 */
    private val hiraganaEdges: Map<String, Int> by lazy {
        val out = HashMap<String, Int>()
        for ((w, layers) in hiragana) {
            for (n in MIN_HIRAGANA_EDGE until w.length) {
                val head = w.substring(0, n)
                val tail = w.substring(w.length - n)
                out[head] = (out[head] ?: 0) or layers
                out[tail] = (out[tail] ?: 0) or layers
            }
        }
        out
    }

    /**
     * 画面の「同音の対」（ScreenPairSelector）で使う、語 [token] が文脈にあるか。2 字以上は [wordBonus] と同じ語の集合、
     * 1 字の漢字（数字つき可）は文脈の文で独立して出てきたもの。[prev] が数字だけなら 数字＋[token]（41 + 文）でも引く。
     */
    fun pairToken(token: String, prev: String = ""): Boolean {
        if (token.isEmpty()) return false
        if (token.length >= 2 && words.containsKey(token)) return true
        if (singles.isEmpty()) return false
        if (isSingleForm(token) && token in singles) return true
        if (prev.isNotEmpty() && prev.all(::isDigit) && isKanji(token.last()) && token.length == 1) return (prev + token) in singles
        return false
    }

    /** 層ごとの語の数（部分文字列の集合のうち、その層のビットを持つもの。設定の状態表示用）。 */
    fun layerCounts(): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        for (m in words.values) for (b in intArrayOf(LAYER_EDITOR, LAYER_COMMIT, LAYER_SCREEN, LAYER_OTHER_COMMIT)) {
            if (m and b != 0) out[b] = (out[b] ?: 0) + 1
        }
        return out
    }

    /** 表記 [text] の語（漢字・カタカナの連続、または活用語の漢字部）がどの層にあるか（ビット）。記録の ctx 列用。 */
    fun layersOf(text: String): Int = layersOf(runsOf(text), stemRunsOf(text))

    /** 語 [runs]（漢字・カタカナの連続）と漢字部 [stemList] がどの層にあるか（ビット）。 */
    fun layersOf(runs: Collection<String>, stemList: Collection<String>): Int {
        var m = 0
        for (run in runs) {
            val w = words[run]
            if (w != null) { m = m or w; continue }
            // 9 字以上のカタカナ語は部分文字列の集合に入らないので、カタカナ語の一覧で引く
            val r = toHiragana(run) ?: continue
            katakanaByFirst[r[0]]?.firstOrNull { it.surface == run }?.let { m = m or it.layers }
        }
        for (s in stemList) m = m or (stems[s] ?: 0)
        return m
    }

    /** [str] の位置 [start] から読みが一致するカタカナ語。 */
    fun katakanaAt(str: String, start: Int): List<KanaWord> {
        val list = katakanaByFirst[str[start]] ?: return emptyList()
        return list.filter { str.regionMatches(start, it.reading, 0, it.reading.length) }
    }

    /** 読みが [prefix] で始まり、[prefix] より長いカタカナ語（前方一致の予測）。 */
    fun katakanaCompletions(prefix: String): List<KanaWord> {
        if (prefix.isEmpty()) return emptyList()
        val list = katakanaByFirst[prefix[0]] ?: return emptyList()
        return list.filter { it.reading.length > prefix.length && it.reading.startsWith(prefix) }
    }

    companion object {
        const val LAYER_EDITOR = 1
        const val LAYER_COMMIT = 2
        const val LAYER_SCREEN = 4
        const val LAYER_OTHER_COMMIT = 8

        const val B_COMMIT = 1500
        const val B_EDITOR = 1200
        const val B_SCREEN = 1000
        const val B_OTHER = 800

        const val MAX_SUBSTRING = 8

        /** ひらがなの語の長さ（2 字の語は助詞・助動詞や あめ/かう のような同音が多いので入れない）。 */
        const val MIN_HIRAGANA_EDGE = 4
        const val MIN_HIRAGANA = 3
        const val MAX_HIRAGANA = 8
        /** 1 回の作り直しで入れるひらがなの語の上限。 */
        const val MAX_HIRAGANA_WORDS = 4000

        /** 語の前に来る助詞（漢字・カタカナのすぐ後のひらがなは、これで始まるときだけ語の始まりを探す: 今日は|ねむい）。 */
        private const val LEAD_PARTICLES = "はがをにでもとへやの"
        /** ひらがなの並びの中で、語の始まりとみなす区切り（まじで|やばい・いつも|やさしい・めっちゃ|かわいい）。 */
        private val INNER_BREAKS = listOf(
            "めっちゃ", "めちゃ", "まじで", "ほんとに", "ほんと", "すごく", "とても", "ちょっと", "なんか", "かなり",
            "もう", "まだ", "でも", "けど", "から", "ので", "は", "が", "を", "に", "で", "も", "と",
        )
        /** 語の終わりとみなす後ろ（文末の助詞・つなぎ）。 */
        private val STRONG_ENDS = listOf("って", "けど", "じゃん", "やん", "から", "ので", "のに", "です", "でしょ", "じゃ", "ね", "よ", "わ", "さ", "ぞ", "な", "だ")
        /** 並びの始まりの語のあとに来てよい助詞（きょう|も・ほんと|に）。 */
        private const val PARTICLE_ENDS = "はがをにでもとへのかや"
        /** 機能語・ごく一般的な語（これで始まる語は入れない）。 */
        private val HIRAGANA_STOP_PREFIXES = listOf(
            "して", "する", "した", "され", "させ", "しま", "しな", "です", "ます", "ない", "なか", "ませ", "でし", "だっ", "だけ", "ござ",
            "くだ", "いる", "いた", "いま", "ある", "あっ", "あり", "なる", "なっ", "なり", "とい", "って", "けど", "から", "まで",
            "より", "ので", "のに", "こと", "もの", "ため", "よう", "そう", "ところ", "これ", "それ", "あれ", "どれ", "この", "その",
            "あの", "どの", "ここ", "そこ", "あそこ", "どこ", "でき", "みた", "てる", "てい", "ちゃ", "じゃ", "でも", "まだ", "もう",
            "けれ", "だから", "なので", "ちょっと", "なんか", "とても", "すごく", "かなり", "めっちゃ", "まじで", "ほんとに", "ほんと",
        )

        private fun isHiraganaOrBar(c: Char): Boolean = c in 'ぁ'..'ゖ' || c == 'ー'

        /**
         * 漢字2字以上の直後のひらがな並びも語の始まりとして拾うか（影評価、既定オフ）。
         * 「学校いった」の「いった」「昨日ねむい」の「ねむい」のように、漢字複合語（多くは名詞）の
         * 直後に助詞なしで続くかな表記の語が対象。漢字1字の直後は送り仮名（見ている・溜める・
         * 美味しい の し等）が大半なので対象にしない。評価ノブ hexpr で切り替える。
         */
        @Volatile
        @JvmStatic
        var kanaAfterKanjiCompoundEnabled: Boolean = false

        /** 漢字複合語の直後でも語として拾わない送り仮名・助動詞・接尾辞型の始まり。 */
        private val OKURIGANA_LIKE_PREFIXES = listOf(
            // 形容詞の送り仮名（美味しかった・美味しく・美味しさ・美味しげ・美味しそう）
            "しかった", "しく", "しさ", "しげ", "しそう", "しい",
            // 過去・推量・様態の接尾（残念だった は だっ で止まる。漢字2字+かった型）
            "かった", "らしい", "みたい", "っぽい", "すぎ", "がち",
            // 丁寧・付属語（勉強しました・学校かも/かな・先生ばかり/ほど/くらい）
            "まし", "かも", "かな", "かね", "ばかり", "ほど", "くらい", "ぐらい", "なんて",
        )

        /** 人名の敬称接尾辞（田中さんが の さんが を語として拾わない）。 */
        private val HONORIFIC_SUFFIXES = listOf("さん", "くん", "ちゃん", "さま", "たち", "ども")

        /** [w] が送り仮名・助動詞・接尾辞の断片らしいか（表現バンクの抽出でも共用）。 */
        fun isOkuriganaLikeKana(w: String): Boolean {
            // ありがとう・ありがたい は あり（機能語）で始まるが独立した語
            if (w.startsWith("ありがと") || w.startsWith("ありがた")) return false
            if (OKURIGANA_LIKE_PREFIXES.any { w.startsWith(it) }) return true
            if (HIRAGANA_STOP_PREFIXES.any { w.startsWith(it) }) return true
            // 敬称＋助詞の断片（さんが・さんの・さんから・くんのお）。
            // さんぽ のような独立した語は後ろが助詞でないので拾う。
            for (suf in HONORIFIC_SUFFIXES) {
                if (w == suf) return true
                if (w.startsWith(suf) && w.length > suf.length &&
                    (w[suf.length] in LEAD_PARTICLES || w.startsWith("から", suf.length) ||
                        w.startsWith("けど", suf.length))
                ) {
                    return true
                }
            }
            return false
        }

        /**
         * 文 [text] の中のひらがなだけの語（[MIN_HIRAGANA]..[MAX_HIRAGANA] 字）。形態素解析は無いので、誤って当たらないよう狭く取る:
         *  - 始まり: ひらがなの並びの先頭（前が漢字・カタカナなら先頭の助詞 1 字の後だけ。漢字の後の並びは送り仮名・助動詞が多い）、
         *    または並びの中の区切り（[INNER_BREAKS]）の後。
         *    [includeAfterKanjiCompound] のときだけ、漢字2字以上の直後の並び先頭も始まりにする
         *    （学校いった・昨日ねむい。送り仮名型は [OKURIGANA_LIKE_PREFIXES] で除く）。
         *  - 終わり: 並びの終わり、または文末の助詞・つなぎ（[STRONG_ENDS]）の前。並びの先頭からの語は助詞（[PARTICLE_ENDS]）の前でもよい。
         *  - 機能語・ごく一般的な語で始まるもの（[HIRAGANA_STOP_PREFIXES]）・っ ー で終わるものは入れない。
         */
        fun hiraganaWordsOf(
            text: String,
            includeAfterKanjiCompound: Boolean = kanaAfterKanjiCompoundEnabled,
        ): Set<String> {
            val out = LinkedHashSet<String>()
            var i = 0
            while (i < text.length) {
                if (!isHiragana(text[i])) { i++; continue }
                var j = i + 1
                while (j < text.length && isHiraganaOrBar(text[j])) j++
                val run = text.substring(i, j)
                val afterWord = i > 0 && (isKanji(text[i - 1]) || isKatakana(text[i - 1]))
                val afterKanji = i > 0 && isKanji(text[i - 1])
                // 直前の漢字の並びの長さ（学校=2、見=1）。2字以上は名詞複合語が多く、
                // 直後のかなは送り仮名より独立した語（いった・ねむい）である割合が高い。
                var prevKanjiRun = 0
                if (afterKanji) {
                    var p = i - 1
                    while (p >= 0 && isKanji(text[p])) { prevKanjiRun++; p-- }
                }
                val heads = LinkedHashMap<Int, Boolean>() // 始まり → 助詞の前で終わってよいか
                val guardedHeads = HashSet<Int>() // 漢字複合語直後から拾う始まり（送り仮名型を除く）
                if (!afterWord) heads[0] = true
                else if (run[0] in LEAD_PARTICLES) heads[1] = true
                else if (!afterKanji) heads[0] = true
                else if (includeAfterKanjiCompound && prevKanjiRun >= 2) {
                    heads[0] = true
                    guardedHeads += 0
                }
                // 区切りは位置の順に見る。1 字の助詞は、その前に直前の始まりから 2 字以上の語があるときだけ（いつ|も|やさしい は区切るが、
                // おもしろい の も・はしって の は では区切らない: 白い・知って に当てない）
                val breaks = ArrayList<Triple<Int, Int, Boolean>>() // 位置, 長さ, 送り仮名型除去つきか
                for (b in INNER_BREAKS) {
                    var p = run.indexOf(b)
                    while (p >= 0) { breaks.add(Triple(p, b.length, false)); p = run.indexOf(b, p + 1) }
                }
                if (includeAfterKanjiCompound) {
                    // それかわいいね の かわいい（指示詞の直後）。既定抽出は変えないため影側だけ。
                    for (b in listOf("それ", "これ", "あれ")) {
                        var p = run.indexOf(b)
                        while (p >= 0) { breaks.add(Triple(p, b.length, true)); p = run.indexOf(b, p + 1) }
                    }
                }
                breaks.sortWith(compareBy({ it.first }, { -it.second }))
                for ((p, len, guarded) in breaks) {
                    val h = p + len
                    if (h >= run.length) continue
                    // 漢字の直後の並びでは、先頭が送り仮名なので 2 字以下の区切りは先頭の助詞以降だけ（見|ても の でも を区切りにしない。旅行|ほんとに は区切る）
                    if (afterKanji && p == 0 && run[0] !in LEAD_PARTICLES && len < 3) continue
                    if (len == 1) {
                        val last = heads.keys.filter { it <= p }.maxOrNull()
                        val prevLen = if (last != null) p - last else if (afterWord) p + 1 else -1
                        if (prevLen < 2) continue
                    }
                    heads.putIfAbsent(h, false)
                    if (guarded) guardedHeads += h
                }
                for ((h, particleEnd) in heads) {
                    for (e in h + MIN_HIRAGANA..minOf(run.length, h + MAX_HIRAGANA)) {
                        val ok = e == run.length || STRONG_ENDS.any { run.startsWith(it, e) } || (particleEnd && run[e] in PARTICLE_ENDS)
                        if (!ok) continue
                        val w = run.substring(h, e)
                        if (w.last() == 'っ' || w.last() == 'ー' || w.first() == 'ー' || w.first() in "ぁぃぅぇぉっゃゅょゎんを") continue
                        // 影側の始まりでは文末助詞つきの全体（かわいいね）も入れない（かわいい だけでよい）
                        if (h in guardedHeads && e == run.length && w.length >= 4 &&
                            w.last() in "ねよなわさぞ"
                        ) continue
                        val arigato = includeAfterKanjiCompound &&
                            (w.startsWith("ありがと") || w.startsWith("ありがた"))
                        if (!arigato && HIRAGANA_STOP_PREFIXES.any { w.startsWith(it) }) continue
                        if (h in guardedHeads && isOkuriganaLikeKana(w)) continue
                        out.add(w)
                    }
                }
                i = j
            }
            return out
        }
        // ---- 相手かな表記同調（2026-12-29） ----

        /** 相手かな表記の形の上限（1 回の作り直し）。 */
        const val MAX_PARTNER_KANA_FORMS = 4000

        /** 同調の対象にしない機能語（ノード表記そのもの）。 */
        private val PARTNER_KANA_FUNCTION = setOf(
            "たら", "たり", "ても", "でも", "のに", "ので", "から", "けど", "って", "じゃ", "なの", "かも", "かな",
        )

        /** かな並びの中で語の始まりとみなす直前の字（助詞・連用形の終わり）。もち|つく・あめが|ふる。 */
        private const val PARTNER_KANA_HEAD_AFTER =
            "はがをにでもとへやの" + // 助詞
            "いきぎしじちぢにびみりえけげせぜてでねへべめれ" // 連用形（もち・とり・かき・たべ）
        private val PARTNER_KANA_HEAD_AFTER_WORDS = listOf("から", "けど", "ので", "のに", "って", "ても", "たら", "たり", "じゃん")
        private val PARTNER_KANA_BOUNDARY_AFTER = listOf(
            "から", "けど", "のに", "って", "と思う", "とおもう", "じゃん", "よね", "かも", "かな",
            "です", "でしょ", "だよ", "だね", "ても", "たら", "たり", "ので", "なら", "し、", "し。",
            // 補助動詞の前（ふって|きた・たべて|いく・かいて|ある）
            "きた", "きて", "いく", "いった", "いる", "いた", "ある", "あった", "しまう", "ちゃう", "じゃう",
        )
        private const val PARTNER_KANA_PARTICLE_AFTER = "はがをにでもとへやのよねなか、。、！？!?・ "

        /**
         * 相手文 [texts]（話者分離で相手と確信が高いものだけを呼び出し側で絞る）から、
         * かなで書かれた語の形とその辞書形を集める。
         *
         * ひらがなの並びの中で、語として切り分けられる位置だけを取る:
         *  - 始まり: 並びの先頭、または直前が助詞・連用形の終わり（でもち|つく の つく）。
         *    かぞく の ぞく のように直前が名詞の途中（か）では始まらない。
         *  - 終わり: 並びの終わり、助詞・句読点の前、接続の始まりの前。つくえ の つく は取らない。
         *  - 2 字以上。機能語・送り仮名型（[isOkuriganaLikeKana]）は除く。
         * 形そのものに加えて辞書形（[inflectionBases]）も入れるので、相手 いった → 自分 いく、
         * 相手 つく → 自分 ついた（辞書形 つく で一致）の両方向に効く。
         */
        fun partnerKanaFormsOf(texts: Collection<String>): Set<String> {
            val out = LinkedHashSet<String>()
            for (text in texts) {
                var i = 0
                while (i < text.length) {
                    if (!isHiragana(text[i])) { i++; continue }
                    var j = i + 1
                    while (j < text.length && isHiraganaOrBar(text[j])) j++
                    val run = text.substring(i, j)
                    for (s in run.indices) {
                        if (out.size >= MAX_PARTNER_KANA_FORMS) return out
                        if (s > 0 && run[s - 1] !in PARTNER_KANA_HEAD_AFTER &&
                            PARTNER_KANA_HEAD_AFTER_WORDS.none { run.startsWith(it, s - it.length) }
                        ) continue
                        if (run[s] in "ぁぃぅぇぉっゃゅょゎんをー") continue
                        for (e in s + 2..minOf(run.length, s + MAX_HIRAGANA)) {
                            val boundary = e == run.length || run[e] in PARTNER_KANA_PARTICLE_AFTER ||
                                PARTNER_KANA_BOUNDARY_AFTER.any { run.startsWith(it, e) }
                            if (!boundary) continue
                            val form = run.substring(s, e)
                            if (form.last() == 'っ' || form.last() == 'ー') continue
                            if (form in PARTNER_KANA_FUNCTION || isOkuriganaLikeKana(form)) continue
                            out.add(form)
                            out.addAll(inflectionBases(form))
                        }
                    }
                    i = j
                }
            }
            return out
        }

        private val RENYOU_TO_DICT = mapOf(
            'き' to 'く', 'ぎ' to 'ぐ', 'し' to 'す', 'ち' to 'つ', 'に' to 'ぬ',
            'び' to 'ぶ', 'み' to 'む', 'り' to 'る', 'い' to 'う',
        )
        private val A_ROW_TO_U_ROW = mapOf(
            'か' to 'く', 'が' to 'ぐ', 'さ' to 'す', 'た' to 'つ', 'な' to 'ぬ',
            'ば' to 'ぶ', 'ま' to 'む', 'ら' to 'る', 'わ' to 'う',
        )

        /**
         * かな表記 [form]（活用形かもしれない）の辞書形の候補。形態素解析は無いので規則で広めに返すが、
         * 相手文に実在する形と一致したときだけ加点に使うため、候補が余分でも相手がその辞書形を
         * かなで書いていない限り発火しない。例: ついた→つく、つい→つく/つぐ/つう、かかった→かかる/かう/かつ、
         * たべた→たべる、ねむかった→ねむい、かかない→かく。
         */
        fun inflectionBases(form: String): Set<String> {
            if (form.length < 2) return emptySet()
            val out = LinkedHashSet<String>()
            fun add(base: String) {
                if (base.length >= 2 && base != form && base.first() !in "ぁぃぅぇぉっゃゅょゎんをー") out.add(base)
            }
            // 不規則（行った→行く は促音便で規則に乗らない。来た・した も語幹が短い）
            when (form) {
                "いった", "いって" -> add("いく")
                "きた", "きて" -> add("くる")
                "した", "して" -> add("する")
            }
            // 音便＋た/て（ついた・泳いで・読んだ・買った）
            for ((suffix, endings) in listOf(
                "いた" to listOf("く"), "いて" to listOf("く"),
                "いだ" to listOf("ぐ"), "いで" to listOf("ぐ"),
                "した" to listOf("す", "する"), "して" to listOf("す", "する"),
                "った" to listOf("う", "つ", "る"), "って" to listOf("う", "つ", "る"),
                "んだ" to listOf("ぬ", "ぶ", "む"), "んで" to listOf("ぬ", "ぶ", "む"),
            )) {
                if (form.endsWith(suffix) && form.length > suffix.length) {
                    val stem = form.dropLast(suffix.length)
                    for (ending in endings) add(stem + ending)
                }
            }
            // 形容詞（ねむかった・ねむくて・ねむく）
            if (form.endsWith("かった")) add(form.dropLast(3) + "い")
            if (form.endsWith("くて")) add(form.dropLast(2) + "い")
            if (form.length >= 3 && form.endsWith("く")) add(form.dropLast(1) + "い")
            // ない・ます（かかない→かく、たべない→たべる、かきます→かく）
            for (suffix in listOf("ない", "ます")) {
                if (!form.endsWith(suffix) || form.length <= suffix.length) continue
                val stem = form.dropLast(suffix.length)
                when {
                    stem == "こ" -> add("くる")
                    stem == "し" -> add("する")
                    stem.last() in A_ROW_TO_U_ROW ->
                        add(stem.dropLast(1) + A_ROW_TO_U_ROW.getValue(stem.last()))
                    stem.last() in "えけげせぜてでねへべぺめれ" -> add(stem + "る")
                }
            }
            // たい（たべたい→たべる、かきたい→かく）
            if (form.endsWith("たい") && form.length > 2) {
                val stem = form.dropLast(2)
                if (stem.last() in "えけげせぜてでねへべぺめれ") add(stem + "る")
                RENYOU_TO_DICT[stem.last()]?.let { add(stem.dropLast(1) + it) }
            }
            // 一段のた/て（たべた・みた・おきた→たべる・みる・おきる）
            if ((form.endsWith("た") || form.endsWith("て")) && form.length >= 2) {
                val stem = form.dropLast(1)
                if (stem.last() in "えけげせぜてでねへべぺめれいきぎしじちぢにひびぴみり") add(stem + "る")
            }
            // 連用形・音便の幹だけのノード（つき・つい・かっ・よん・たべ）
            val last = form.last()
            RENYOU_TO_DICT[last]?.let { add(form.dropLast(1) + it) }
            if (last == 'い') { // つい→つく、およい→およぐ（音便の幹）
                add(form.dropLast(1) + "く")
                add(form.dropLast(1) + "ぐ")
            }
            if (last == 'っ') for (ending in listOf("う", "つ", "る")) add(form.dropLast(1) + ending)
            if (last == 'ん') for (ending in listOf("ぬ", "ぶ", "む")) add(form.dropLast(1) + ending)
            if (last in "えけげせぜてでねへべぺめれ") add(form + "る") // 一段連用（たべ→たべる）
            return out
        }

        // 2026-12-30: 画面の 2 字カタカナ（タイ・パン）も拾う（3 字からだと拾えなかった）
        const val MIN_KATAKANA = 2
        /** 1 回の作り直しで入れる部分文字列の上限（画面 6000 字でも数万件まで）。 */
        const val MAX_WORDS = 40_000
        /** カタカナ語の一時辞書のノードコスト（加点の前。辞書のカタカナ語並み）。 */
        const val KATAKANA_NODE_COST = 5000
        /** 名詞,一般（id.def 1851）。 */
        const val KATAKANA_NODE_POS: Short = 1851

        /** 変換で使う文脈（IMEService が入れる。入力欄が使えない・文脈なしは null、テストは null）。 */
        @Volatile
        @JvmStatic
        var provider: (() -> ContextLexicon?)? = null

        /** いま使う文脈（[provider] が無い・失敗したら null）。 */
        fun current(): ContextLexicon? = try {
            provider?.invoke()?.takeIf { !it.isEmpty }
        } catch (_: Exception) {
            null
        }

        fun bonusOf(layers: Int): Int {
            var b = 0
            if (layers and LAYER_COMMIT != 0) b = maxOf(b, B_COMMIT)
            if (layers and LAYER_EDITOR != 0) b = maxOf(b, B_EDITOR)
            if (layers and LAYER_SCREEN != 0) b = maxOf(b, B_SCREEN)
            if (layers and LAYER_OTHER_COMMIT != 0) b = maxOf(b, B_OTHER)
            return b
        }

        /**
         * 層ごとの文字列から作る。[texts] = 層のビット → 文字列（改行区切りでよい）。[screenStems] は画面の層の漢字部
         * （画面の層は語だけを残しているので、元の文字列から取った漢字部を別に渡す）。
         */
        fun build(
            revision: Long,
            expiresAt: Long,
            texts: Map<Int, String>,
            screenStems: Collection<String> = emptyList(),
            screenSingles: Collection<String> = emptyList(),
            screenNames: List<ScreenNames.Name> = emptyList(),
            screenHiragana: Collection<String> = emptyList(),
            /** 相手（確信が高い話者分離のみ）の本文。相手かな表記同調の材料。自分の文は渡さない。 */
            partnerTexts: Collection<String> = emptyList(),
        ): ContextLexicon {
            val singles = HashSet<String>()
            for ((_, text) in texts) singles.addAll(isolatedSinglesOf(text))
            singles.addAll(screenSingles.filter { it.isNotEmpty() })
            val words = HashMap<String, Int>()
            val stems = HashMap<String, Int>()
            val kata = LinkedHashMap<String, Int>()
            for ((layer, text) in texts) {
                if (text.isEmpty()) continue
                for (run in runsOf(text)) {
                    val n = run.length
                    for (i in 0 until n) {
                        if (run[i] == 'ー') continue
                        for (j in i + 2..minOf(n, i + MAX_SUBSTRING)) {
                            val s = run.substring(i, j)
                            // カタカナだけの部分はカタカナの並び全体のときだけ（カワサキ の カワ で かわ → カワ にしない）
                            if (s.all(::isKatakana) &&
                                ((i > 0 && isKatakana(run[i - 1])) || (j < n && isKatakana(run[j])))
                            ) continue
                            val prev = words[s]
                            if (prev == null && words.size >= MAX_WORDS) continue
                            words[s] = (prev ?: 0) or layer
                        }
                    }
                    for (k in katakanaRunsOf(run)) kata[k] = (kata[k] ?: 0) or layer
                }
                for (s in stemRunsOf(text)) stems[s] = (stems[s] ?: 0) or layer
            }
            for (s in screenStems) if (s.isNotEmpty()) stems[s] = (stems[s] ?: 0) or LAYER_SCREEN
            // ひらがなの語は画面の層だけ（画面の表記に合わせる、2026-12-13）
            val hira = HashMap<String, Int>()
            for (w in screenHiragana) {
                if (w.length !in MIN_HIRAGANA..MAX_HIRAGANA || !w.all(::isHiraganaOrBar)) continue
                if (hira.size >= MAX_HIRAGANA_WORDS) break
                hira[w] = (hira[w] ?: 0) or LAYER_SCREEN
            }
            val byFirst = HashMap<Char, MutableList<KanaWord>>()
            for ((surface, layers) in kata) {
                val reading = toHiragana(surface) ?: continue
                byFirst.getOrPut(reading[0]) { ArrayList() }.add(KanaWord(reading, surface, layers))
            }
            return ContextLexicon(
                revision, expiresAt, words, stems, byFirst, singles,
                screenNames.take(ScreenNames.MAX_NAMES), hira, texts,
                partnerKanaForms = if (partnerTexts.isEmpty()) emptySet() else partnerKanaFormsOf(partnerTexts),
            )
        }

        internal fun isKanji(c: Char): Boolean = c in '\u4E00'..'\u9FFF' || c == '々'
        internal fun isDigit(c: Char): Boolean = c in '0'..'9' || c in '０'..'９'

        /** 数字（0 字以上）＋漢字 1 字。 */
        internal fun isSingleForm(s: String): Boolean =
            s.isNotEmpty() && isKanji(s.last()) && (0 until s.length - 1).all { isDigit(s[it]) }

        /**
         * 文 [text] の中の独立した漢字 1 字（前後が漢字・カタカナでなく、後ろがひらがなら助詞）。前が数字なら数字ごと（41文・3時）にして、数字なしの
         * 形では入れない（3時 の 時 を 字/時 の対に効かせない）。
         */
        private const val SINGLE_FOLLOWERS = "のとがはをでにもやへかよねって"

        fun isolatedSinglesOf(text: String): Set<String> {
            val out = LinkedHashSet<String>()
            for (i in text.indices) {
                val c = text[i]
                if (!isKanji(c)) continue
                if (i > 0 && (isKanji(text[i - 1]) || isKatakana(text[i - 1]))) continue
                if (i + 1 < text.length && (isKanji(text[i + 1]) || isKatakana(text[i + 1]))) continue
                // 後ろがひらがなのときは助詞だけ（版と・極が）。送り仮名（新しい・見た）の漢字は 1 字の語として数えない
                if (i + 1 < text.length && isHiragana(text[i + 1]) && text[i + 1] !in SINGLE_FOLLOWERS) continue
                var j = i
                while (j > 0 && isDigit(text[j - 1])) j--
                out.add(text.substring(j, i + 1))
            }
            return out
        }
        internal fun isKatakana(c: Char): Boolean = c in 'ァ'..'ヺ' || c == 'ー'
        private fun isHiragana(c: Char): Boolean = c in 'ぁ'..'ゖ'

        /** 漢字・カタカナ（ー 含む）の 2 字以上の連続。 */
        fun runsOf(text: String): List<String> {
            val out = ArrayList<String>()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (!(isKanji(c) || (isKatakana(c) && c != 'ー'))) { i++; continue }
                var j = i + 1
                while (j < text.length && (isKanji(text[j]) || isKatakana(text[j]))) j++
                if (j - i >= 2) out.add(text.substring(i, j))
                i = j
            }
            return out
        }

        /** [run] の中のカタカナだけの連続（[MIN_KATAKANA] 字以上、ー だけは除く）。 */
        fun katakanaRunsOf(run: String): List<String> {
            val out = ArrayList<String>()
            var i = 0
            while (i < run.length) {
                if (!isKatakana(run[i]) || run[i] == 'ー') { i++; continue }
                var j = i + 1
                while (j < run.length && isKatakana(run[j])) j++
                if (j - i >= MIN_KATAKANA) out.add(run.substring(i, j))
                i = j
            }
            return out
        }

        /** 漢字の並びのすぐあとにひらがなが続くものの漢字の部分（溜める → 溜）。 */
        fun stemRunsOf(text: String): Set<String> {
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

        /** 表記が「漢字 + ひらがな」（溜め・言っ）ならその漢字の部分。 */
        fun stemOf(tango: String): String? {
            if (tango.length < 2 || !isKanji(tango[0])) return null
            var j = 1
            while (j < tango.length && isKanji(tango[j])) j++
            if (j >= tango.length) return null
            for (k in j until tango.length) if (!isHiragana(tango[k])) return null
            return tango.substring(0, j)
        }

        /** カタカナ → ひらがな（ー はそのまま）。ひらがなの無い字（ヷ〜ヺ）を含めば null。 */
        fun toHiragana(kata: String): String? {
            val sb = StringBuilder(kata.length)
            for (c in kata) {
                when {
                    c == 'ー' -> sb.append(c)
                    c in 'ァ'..'ヶ' -> sb.append(c - 0x60)
                    else -> return null
                }
            }
            return sb.toString()
        }
    }
}
