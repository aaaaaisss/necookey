package com.kazumaproject.markdownhelperkeyboard.converter.graph

/**
 * システム辞書の語彙の補い（2026-12-06）。LOUDS 辞書は作り直さず、読み込み時にノードを足す・語コストを直す。
 * 辞書を作り直すときは元データへ移してここから消す。個人名・固有の名前は入れない。ID は assets/id.def。
 */
internal object SupplementLexicon {
    @Volatile
    @JvmStatic
    var enabled: Boolean = true

    data class Entry(val yomi: String, val tango: String, val l: Short, val r: Short, val cost: Int, val arabic: Boolean = false)

    private const val NOUN: Short = 1851 // 名詞,一般
    private const val SAHEN: Short = 1841 // 名詞,サ変接続
    private const val ADVERB: Short = 12 // 副詞,一般
    private const val INTERJ: Short = 2591 // 感動詞
    private const val ORG: Short = 1929 // 名詞,固有名詞,組織
    private const val KEIDOU: Short = 1931 // 名詞,形容動詞語幹
    private const val GODAN_TA_CONN: Short = 841 // 動詞,自立,五段動詞,連用タ接続
    private const val ICHIDAN_BASE: Short = 680 // 動詞,自立,一段,基本形（ら抜きの可能: 変えれる・出れる・寝れる）
    private const val ADJ_BASE: Short = 2425 // 形容詞,自立,アウオ段,基本形
    private const val ADJ_TE: Short = 2454 // 形容詞,自立,アウオ段,連用テ接続
    private const val ADJ_TA: Short = 2449 // 形容詞,自立,アウオ段,連用タ接続
    private const val SUFFIX_PERSON: Short = 1999 // 名詞,接尾,人名（〜ニキ）

    /** 足す語（辞書に無いか、あっても経路に乗らない語）。 */
    val ENTRIES: List<Entry> = listOf(
        // 〜民（辞書に 田舎民 はあるが 都会民 が無い）: 都会＋民 の 2 語では「と快眠」に負ける
        Entry("とかいみん", "都会民", NOUN, NOUN, 5500),
        // 辞書の デコーディング は名詞 7684 と、左 ID が助詞デ（381）の誤った語（3026）だけで、「でコーディング」に負ける。
        // サ変名詞で エンコーディング（5922）より少し安く置く
        Entry("でこーでぃんぐ", "デコーディング", SAHEN, SAHEN, 4500),
        // 一から（最初から）の副詞。算用数字（ユーザー方針）。位置から・市から に負けていた
        Entry("いちから", "1から", ADVERB, ADVERB, 3000, arabic = true),
        // --- 2026-12-10 absent-1210: 正解が N-best（50）に一度も出なかった語（語が辞書に無い・読みが無い）---
        // クレカ（クレジットカードの略）: 辞書に無く 呉か・暮か・呉家 になっていた
        Entry("くれか", "クレカ", NOUN, NOUN, 5000),
        // 進研（ベネッセの 進研模試・進研ゼミ）: 辞書には人名（姓）の 進研 しか無く 一般の変換に出なかった。
        // 単独は 親権（5319）・真剣（3308）より高く、複合語は 1 語で置く
        Entry("しんけん", "進研", ORG, ORG, 5600),
        Entry("しんけんもし", "進研模試", NOUN, NOUN, 5000),
        Entry("しんけんぜみ", "進研ゼミ", ORG, ORG, 5000),
        // 明部（写真・画像の明るい部分、暗部 の対）: 辞書の めいぶ は メイブ（7921）だけ
        Entry("めいぶ", "明部", NOUN, NOUN, 6200),
        // チャリ（自転車の口語）・ガチ（本気の口語、ガチで・ガチな）: 辞書はひらがなの ちゃり と 接尾 がち だけ
        Entry("ちゃり", "チャリ", NOUN, NOUN, 6000),
        Entry("がち", "ガチ", KEIDOU, KEIDOU, 5000),
        // はよ（早く の口語・西日本: はよせんと・はよ来て）: 辞書は はよう（早う）だけで は＋寄せんと に崩れていた
        Entry("はよ", "はよ", ADVERB, ADVERB, 4500),
        // だいじょぶ（大丈夫 の口語）: 辞書はカタカナの ダイジョブ だけで、ひらがなの だいじょぶ が候補に無かった
        Entry("だいじょぶ", "だいじょぶ", KEIDOU, KEIDOU, 6000),
        // 怒っ（五段 連用タ接続）: 怒る の活用形のうち おこっ だけが無く 怒った・怒って・怒ってる が一度も候補に出なかった
        // （2026-11-19 fix-1118 T5 から移植）。起こっ（2775）より少し高く、文脈のない おこった は 起こった のまま
        Entry("おこっ", "怒っ", GODAN_TA_CONN, GODAN_TA_CONN, 2800),
        // --- 2026-12-11 辞書の監査 4a: 誤り行と口語コーパス（Open2ch）で多いのに辞書に無い一般語・口語（固有名詞は入れない）---
        Entry("ばんごはん", "晩ご飯", NOUN, NOUN, 5000),
        Entry("かえれる", "変えれる", ICHIDAN_BASE, ICHIDAN_BASE, 4300),
        Entry("しかたない", "仕方ない", ADJ_BASE, ADJ_BASE, 4250),
        Entry("しかたなく", "仕方なく", ADJ_TE, ADJ_TE, 4350),
        Entry("しかたなかっ", "仕方なかっ", ADJ_TA, ADJ_TA, 4400),
        Entry("こみゅ", "コミュ", NOUN, NOUN, 6000),
        Entry("こみゅしょう", "コミュ障", NOUN, NOUN, 5500),
        Entry("ふるえごえ", "震え声", NOUN, NOUN, 5500),
        Entry("のーこん", "ノーコン", NOUN, NOUN, 6000),
        Entry("しもねた", "下ネタ", NOUN, NOUN, 5000),
        Entry("なまごみ", "生ゴミ", NOUN, NOUN, 5000),
        Entry("ばいとさき", "バイト先", NOUN, NOUN, 5000),
        Entry("もとねた", "元ネタ", NOUN, NOUN, 5000),
        Entry("かちぐみ", "勝ち組", NOUN, NOUN, 5000),
        Entry("まけぐみ", "負け組", NOUN, NOUN, 5000),
        Entry("でれる", "出れる", ICHIDAN_BASE, ICHIDAN_BASE, 4500),
        Entry("ねれる", "寝れる", ICHIDAN_BASE, ICHIDAN_BASE, 4500),
        Entry("なげれる", "投げれる", ICHIDAN_BASE, ICHIDAN_BASE, 5000),
        Entry("みれる", "観れる", ICHIDAN_BASE, ICHIDAN_BASE, 5500),
    )

    /**
     * 2026-12-13 ユーザーログ（正解が候補に出なかった一般語）。[entries1213] = false で入れない。
     * - 他責（たせき）: 辞書には誤った読み たせめ の 他責 と 他責的 しか無く、たせき は 田堰（人名）だけ（結局他責するや → 結局た席するや）。
     *   自責（じせき、サ変 5772）と同じ品詞・ほぼ同じコスト。
 * - 準1級・準2級（下）。
     */
    val ENTRIES_1213: List<Entry> = listOf(
        Entry("たせき", "他責", SAHEN, SAHEN, 5800),
        // 準1級・準2級（検定の級。一般語）: 準（接頭）＋2級 の経路は 順に急 よりラティスで約 5000 高く、展開しないと出なかった
        Entry("じゅんいっきゅう", "準1級", NOUN, NOUN, 4500, arabic = true),
        Entry("じゅんにきゅう", "準2級", NOUN, NOUN, 4500, arabic = true),
    )

    @Volatile
    @JvmStatic
    var entries1213: Boolean = true

    /**
     * 2026-12-13 語彙の掘り出し（nk-dia/h1213/STUDY_VOCAB.md、Open2ch 口語コーパスで多く、辞書に無い一般語）の 1 回目。
     * 入れたのは「今は候補に出せない」「同じ読みの別表記（かな・カナ）が辞書に無い」「かな乗っ取りの危険が小さい」語だけ。
     * 固有名詞・愛称・卑語・差別語、普通の語を奪う語（フツー デカイ サイコー 逝ける など）は入れない。
     * 同じ読みの普通の語（満喫・改正・重心 など）があるものは、それより十分高いコストに置く。[vocab1213] = false で入れない。
     */
    val ENTRIES_VOCAB_1213: List<Entry> = listOf(
        // ネット・ゲーム・PC の口語（辞書に無く、同じ読みの語も無いか遠い）
        Entry("なついべ", "夏イベ", NOUN, NOUN, 6000),
        Entry("ねとげ", "ネトゲ", NOUN, NOUN, 5500),
        Entry("あふぃ", "アフィ", NOUN, NOUN, 6000),
        Entry("ぐらぼ", "グラボ", NOUN, NOUN, 5500),
        Entry("のーぱそ", "ノーパソ", NOUN, NOUN, 5800),
        Entry("さむね", "サムネ", NOUN, NOUN, 5500),
        Entry("いんすこ", "インスコ", SAHEN, SAHEN, 6000),
        Entry("えみゅ", "エミュ", NOUN, NOUN, 6000),
        Entry("わろた", "ワロタ", INTERJ, INTERJ, 5500),
        Entry("わらた", "ワラタ", INTERJ, INTERJ, 6000),
        Entry("まじぎれ", "マジギレ", SAHEN, SAHEN, 5800),
        // 漢字の一般語（同じ読みの普通の語より高く置く: 改正 3814・テンパ 7699・油石 8690・大典 6734）
        Entry("てんぱ", "天パ", NOUN, NOUN, 6000),
        Entry("すんどめ", "寸止め", SAHEN, SAHEN, 6000),
        Entry("つりびと", "釣り人", NOUN, NOUN, 5500),
        Entry("おおだすかり", "大助かり", KEIDOU, KEIDOU, 5500),
        Entry("たいてん", "退店", SAHEN, SAHEN, 6000),
        Entry("ゆうせき", "有責", NOUN, NOUN, 5800),
        Entry("かいせい", "海棲", NOUN, NOUN, 6800),
        Entry("ほいつ", "捕逸", SAHEN, SAHEN, 6500),
        Entry("じゃひ", "邪飛", NOUN, NOUN, 6500),
    )

    @Volatile
    @JvmStatic
    var vocab1213: Boolean = true

    /**
     * 2026-12-15 ネット語（nk-dia/h1215/combo の big 大きい誤り「S」行と pairs の同じ語）。big・pairs・小 12 セット・regress_*・歯止めで
     * 直りがあり崩れ 0 の語だけ残す（nk-dia/h1215/S9MARK_APP.md。big pain 3125→2956・pairs 2454→2349（最終の 9 語で実測）、崩れ 0、小 12・regress_*・
     * 歯止め不変）。直りの無かった ネキ・着エロ・ンゴ・陽キャ は外した。[slang1215] = false で入れない。
     */
    val ENTRIES_SLANG_1215: List<Entry> = listOf(
        Entry("がいじ", "ガイジ", NOUN, NOUN, 5800),
        Entry("にき", "ニキ", SUFFIX_PERSON, SUFFIX_PERSON, 4500),
        Entry("にき", "ニキ", NOUN, NOUN, 5500),
        Entry("いっち", "イッチ", NOUN, NOUN, 5500),
        Entry("さんがつ", "サンガツ", INTERJ, INTERJ, 5000),
        Entry("のんけ", "ノンケ", NOUN, NOUN, 5000),
        Entry("ねとうよ", "ネトウヨ", NOUN, NOUN, 5000),
        Entry("やきう", "やきう", NOUN, NOUN, 5500),
        Entry("やきうみん", "やきう民", NOUN, NOUN, 5500),
        Entry("ついかす", "ツイカス", NOUN, NOUN, 6000),
    )

    @Volatile
    @JvmStatic
    var slang1215: Boolean = true

    private fun group(vararg l: List<Entry>): Map<Char, List<Entry>> = l.toList().flatten().groupBy { it.yomi[0] }
    private val BY_FIRST: Map<Char, List<Entry>> = group(ENTRIES)
    private val BY_FIRST_ALL: Map<Char, List<Entry>> = group(ENTRIES, ENTRIES_1213)
    private val BY_FIRST_V: Map<Char, List<Entry>> = group(ENTRIES, ENTRIES_VOCAB_1213)
    private val BY_FIRST_ALL_V: Map<Char, List<Entry>> = group(ENTRIES, ENTRIES_1213, ENTRIES_VOCAB_1213)
    private val BY_FIRST_SLANG: Map<Char, List<Entry>> = group(ENTRIES_SLANG_1215)

    /** str[i..) から始まる補いの語。 */
    fun at(str: String, i: Int): List<Entry> {
        if (!enabled || i >= str.length) return emptyList()
        val m = if (entries1213) (if (vocab1213) BY_FIRST_ALL_V else BY_FIRST_ALL) else (if (vocab1213) BY_FIRST_V else BY_FIRST)
        val base = m[str[i]]?.filter { str.startsWith(it.yomi, i) }.orEmpty()
        if (!slang1215) return base
        val sl = BY_FIRST_SLANG[str[i]]?.filter { str.startsWith(it.yomi, i) }.orEmpty()
        return if (sl.isEmpty()) base else base + sl
    }

    /**
     * 語コストの下限（読み, 表記, 左 ID）→ 下限。辞書の語コストが安すぎて普通の語を押しのける語。
     * - かみ → 上（名詞,一般,上 1856）: 740 で 紙・神・髪（4000 台）より 3000 以上安く、「〜の紙」が「〜の上」になっていた。
     * - けい → 型（名詞,接尾,一般,型 1962）: 「型」を けい と読むのは 典型・模型 などの語の中だけ。接尾の 系（けい）に勝っていた（c系言語 → c型言語）。
     */
    private val COST_FLOOR: Map<Triple<String, String, Short>, Int> = mapOf(
        Triple("かみ", "上", 1856.toShort()) to 4500,
        Triple("けい", "型", 1962.toShort()) to 2500,
    )
    private val FLOOR_YOMI: Set<String> = COST_FLOOR.keys.mapTo(HashSet()) { it.first }

    fun adjustCost(yomi: String, tango: String, leftId: Short, cost: Int): Int {
        if (!enabled || yomi !in FLOOR_YOMI) return cost
        val f = COST_FLOOR[Triple(yomi, tango, leftId)] ?: return cost
        return maxOf(cost, f)
    }
}
