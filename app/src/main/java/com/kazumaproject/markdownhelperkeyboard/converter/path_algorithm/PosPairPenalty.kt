package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.Node

/**
 * 連接コストだけでは抑えきれない品詞の並びへの追加コスト（前ノード＋現ノードで決まる）。
 * FindPath の全探索（前向き DP・後ろ向き A*・文節）で同じ値を足す。
 * ID は app/src/main/assets/id.def（Mozc）に対応。
 */
internal object PosPairPenalty {
    /** 読み 1 文字の数詞（よ→四, し→四, に→二…）を数の文脈以外で選ばせない。候補としては残る。 */
    const val ONE_KANA_NUMERAL_PENALTY = 3000

    /**
     * 動詞（自立）連用形の直後のサ変「する」（話し＋した → 話＋した / 話した を優先）。
     * お＋連用形＋する（お待ちします）も同じ並びなので、文頭以外で前の前が「お/ご」でも区別できない点に注意（値は控えめ）。
     */
    const val RENYOU_SURU_PENALTY = 1000

    // 動詞,自立,*,*,*,連用形,* の ID（id.def から生成）。
    private val VERB_RENYOU_IDS: IntArray = intArrayOf(
        596, 597, 615, 616, 626, 638, 644, 701, 702, 703, 704, 705, 706, 707, 717, 727, 735, 742,
        783, 784, 785, 786, 796, 803, 829, 830, 831, 832, 842, 847, 856,
    )
    // 動詞,自立,*,*,サ変・スル,*,* (627..638)。
    private const val SURU_FIRST = 627
    private const val SURU_LAST = 638

    // 名詞,数,* (2043..2055) と 接頭詞,数接続 (2639..2642: 何・第…)。
    private const val NUMBER_FIRST = 2043
    private const val NUMBER_LAST = 2055
    private const val NUMBER_PREFIX_FIRST = 2639
    private const val NUMBER_PREFIX_LAST = 2642

    /**
     * はいる→入る 対策（SUMIRE-LM、既定 [HAIRU_PENALTY]、0 で無効）。読み「はい…」の「入…」に対して:
     *  - 接続助詞「て」「で」の直後の「入る」（わかって|入る → わかって|は|いる、心がけて|は|いる）。
     *    「入って」（熱くて入って・決して入ってみ）は対象外。
     *  - 「と」「そう」「こう」「ああ」「どう」の直後の「入っ」（そう|入っても → そうは言っても、とは言ったが）。
     *    「ぐっと」「ちょっと」等の副詞は 1 ノードなので対象外。
     * 語ごとの LM 補正（LatticeLmCost の MU）は 1 語の「入る」を有利にするので、ここで逆向きに足す。
     */
    const val HAIRU_PENALTY = 8000

    @Volatile
    @JvmStatic
    var hairuPenalty: Int = HAIRU_PENALTY

    private const val TE_CONJ_ID = 348 // 助詞,接続助詞,て
    private const val DE_CONJ_ID = 349 // 助詞,接続助詞,で
    private val HAIRU_QUOTE_PREV = setOf("と", "そう", "こう", "ああ", "どう")

    fun hairuCost(prev: Node, node: Node): Int {
        val p = hairuPenalty
        if (p == 0) return 0
        val t = node.tango
        if (t.isEmpty() || t[0] != '入' || !node.yomiUsed.startsWith("はい")) return 0
        if (t.startsWith("入る") && node.yomiUsed.startsWith("はいる")) {
            val r = prev.r.toInt()
            if ((r == TE_CONJ_ID && prev.tango == "て") || (r == DE_CONJ_ID && prev.tango == "で")) return p
        } else if (t.startsWith("入っ") && prev.tango in HAIRU_QUOTE_PREV) {
            return p
        }
        return 0
    }

    /**
     * は-merge 対策（駅前|は|混んでる → 駅前|運んでる、既定 [HA_MERGE_PENALTY]、0 で無効）。名詞の直後の、読みが「は」で始まり
     * 表記が漢字で始まる動詞（自立）に足す。名詞の直後の「は」は係助詞のことが多いが、語幹に吸われると 運ん・履い・吐い のように
     * 別の動詞になって直しにくい。助詞抜き（荷物運んでる）も同じ並びなので値は控えめ。[haMergeTimeOnly] なら名詞,副詞可能（昨日・今日）の直後だけ。
     */
    const val HA_MERGE_PENALTY = 0

    @Volatile
    @JvmStatic
    var haMergePenalty: Int = HA_MERGE_PENALTY

    @Volatile
    @JvmStatic
    var haMergeTimeOnly: Boolean = false

    private const val VERB_JIRITSU_FIRST = 577
    private const val VERB_JIRITSU_LAST = 856
    private const val NOUN_FIRST = 1841
    private const val NOUN_LAST = 2195
    private const val NOUN_ADVERBIAL_FIRST = 1909 // 名詞,副詞可能
    private const val NOUN_ADVERBIAL_LAST = 1918

    fun haMergeCost(prev: Node, node: Node): Int {
        val p = haMergePenalty
        if (p == 0) return 0
        val y = node.yomiUsed
        if (y.length < 2 || y[0] != 'は') return 0
        val t = node.tango
        if (t.isEmpty() || t[0] < '\u4E00' || t[0] > '\u9FFF' || t[0] == '入') return 0 // 入る は hairuCost の担当
        if (node.l.toInt() !in VERB_JIRITSU_FIRST..VERB_JIRITSU_LAST) return 0
        val r = prev.r.toInt()
        val ok = if (haMergeTimeOnly) r in NOUN_ADVERBIAL_FIRST..NOUN_ADVERBIAL_LAST else r in NOUN_FIRST..NOUN_LAST
        return if (ok) p else 0
    }

    /**
     * 文末の短い名詞（既定 [EOS_NOUN_PENALTY]、2026-12-05 採用、0 で無効）: 2 語以上の文で、EOS の直前が読み [eosNounMaxYomi] 字以下の内容語の名詞なら足す。
     * 話し言葉の文末は終助詞・助動詞（ね・かい・きた・いこう）が普通で、それが短い名詞（値・海・北・以降）に吸われる誤りが多い。
     */
    const val EOS_NOUN_PENALTY = 1000

    @Volatile
    @JvmStatic
    var eosNounPenalty: Int = EOS_NOUN_PENALTY

    @Volatile
    @JvmStatic
    var eosNounMaxYomi: Int = 3

    fun eosNounCost(prev: Node, node: Node): Int {
        val p = eosNounPenalty
        if (p == 0 || node.tango != "EOS" || prev.sPos <= 0) return 0
        val r = prev.r.toInt()
        val noun = r in 1841..1849 || r in 1851..1898 || r in 1920..1929
        return if (noun && prev.yomiUsed.length <= eosNounMaxYomi) p else 0
    }

    fun cost(prev: Node, node: Node): Int =
        hairuCost(prev, node) + haMergeCost(prev, node) + eosNounCost(prev, node) + oneKanaCost(prev, node) + renyouSuruCost(prev, node)

    /** 1 字の数詞（数の文脈の外）への罰（学習の特徴にも使う）。 */
    fun oneKanaCost(prev: Node, node: Node): Int =
        if (isOneKanaNumeral(node) && !isNumberContext(prev)) ONE_KANA_NUMERAL_PENALTY else 0

    /** 連用形→する への罰（学習の特徴にも使う）。 */
    fun renyouSuruCost(prev: Node, node: Node): Int =
        if (node.l.toInt() in SURU_FIRST..SURU_LAST && VERB_RENYOU_IDS.binarySearch(prev.r.toInt()) >= 0) RENYOU_SURU_PENALTY else 0

    private fun isNumber(id: Int): Boolean = id in NUMBER_FIRST..NUMBER_LAST

    private fun isOneKanaNumeral(node: Node): Boolean =
        node.len.toInt() == 1 && isNumber(node.l.toInt())

    /** 文頭（BOS r=0）・数詞・数接続の接頭詞の直後は数の文脈として扱う（にせんにじゅうご 等）。 */
    private fun isNumberContext(prev: Node): Boolean {
        val r = prev.r.toInt()
        return r == 0 || isNumber(r) || r in NUMBER_PREFIX_FIRST..NUMBER_PREFIX_LAST
    }
}
