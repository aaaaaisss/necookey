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

    /** 足す語（辞書に無いか、あっても経路に乗らない語）。 */
    val ENTRIES: List<Entry> = listOf(
        // 〜民（辞書に 田舎民 はあるが 都会民 が無い）: 都会＋民 の 2 語では「と快眠」に負ける
        Entry("とかいみん", "都会民", NOUN, NOUN, 5500),
        // 辞書の デコーディング は名詞 7684 と、左 ID が助詞デ（381）の誤った語（3026）だけで、「でコーディング」に負ける。
        // サ変名詞で エンコーディング（5922）より少し安く置く
        Entry("でこーでぃんぐ", "デコーディング", SAHEN, SAHEN, 4500),
        // 一から（最初から）の副詞。算用数字（ユーザー方針）。位置から・市から に負けていた
        Entry("いちから", "1から", ADVERB, ADVERB, 3000, arabic = true),
    )

    private val BY_FIRST: Map<Char, List<Entry>> = ENTRIES.groupBy { it.yomi[0] }

    /** str[i..) から始まる補いの語。 */
    fun at(str: String, i: Int): List<Entry> {
        if (!enabled || i >= str.length) return emptyList()
        val c = BY_FIRST[str[i]] ?: return emptyList()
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
