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
    private const val ORG: Short = 1929 // 名詞,固有名詞,組織
    private const val KEIDOU: Short = 1931 // 名詞,形容動詞語幹
    private const val GODAN_TA_CONN: Short = 841 // 動詞,自立,五段動詞,連用タ接続
    private const val ICHIDAN_BASE: Short = 680 // 動詞,自立,一段,基本形（ら抜きの可能: 変えれる・出れる・寝れる）
    private const val ADJ_BASE: Short = 2425 // 形容詞,自立,アウオ段,基本形
    private const val ADJ_TE: Short = 2454 // 形容詞,自立,アウオ段,連用テ接続
    private const val ADJ_TA: Short = 2449 // 形容詞,自立,アウオ段,連用タ接続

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

    private val BY_FIRST: Map<Char, List<Entry>> = ENTRIES.groupBy { it.yomi[0] }
    private val BY_FIRST_ALL: Map<Char, List<Entry>> = (ENTRIES + ENTRIES_1213).groupBy { it.yomi[0] }

    /** str[i..) から始まる補いの語。 */
    fun at(str: String, i: Int): List<Entry> {
        if (!enabled || i >= str.length) return emptyList()
        val c = (if (entries1213) BY_FIRST_ALL else BY_FIRST)[str[i]] ?: return emptyList()
        return c.filter { str.startsWith(it.yomi, i) }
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
