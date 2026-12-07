package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.Node

/**
 * 文脈の小さな規則（辺コストに足す。2026-12-06）。ID は assets/id.def。
 *
 * 1. 言う/行く: 「を」「と（引用）」の直後の 行く（いっ・いか・いけ…）に [iuPenalty] を足す。
 *    「〜を言った」「〜と言った」を「〜を行った」「〜と行った」にしない。「友達と行った」の と は 格助詞,一般（371）で対象外。
 * 2. 時刻: 数の後の助数詞「時」（読み じ）の直後が に/から/まで/ごろ/だ/ね（寝）/まえ … のとき [timeFollowBonus] を引く。
 *    （まえ は 2026-12-08 追加: 余裕でごじまえに が 誤字前 になっていた）
 *    「2時だから」「2時寝」が 虹だから・虹値 に負けていた（2/時 の経路は 140 点差）。
 * 3. 〜せん（しない）: サ変名詞の直後の 1 字の「せん」の名詞（線・戦・選…）に [senPenalty] を足す。
 *    「料理せん」「干渉せんから」が 料理線・鑑賞線 になっていた。辞書にある複合語（防衛線・決勝戦）は 1 語なので対象外。
 * 値 0 で無効。
 */
internal object ContextRules {
    const val DEFAULT_IU_PENALTY = 1000
    const val DEFAULT_TIME_FOLLOW_BONUS = 500
    const val DEFAULT_SEN_PENALTY = 3000

    @Volatile
    @JvmStatic
    var senPenalty: Int = DEFAULT_SEN_PENALTY

    @Volatile
    @JvmStatic
    var iuPenalty: Int = DEFAULT_IU_PENALTY

    @Volatile
    @JvmStatic
    var timeFollowBonus: Int = DEFAULT_TIME_FOLLOW_BONUS

    /** を（379）・ヲ（384）・引用の と（386 っと・387 と）。 */
    private fun quoteOrObject(r: Int): Boolean = r == 379 || r == 384 || r == 386 || r == 387

    /** 動詞,自立,五段・カ行促音便,*,行く（728..735）。 */
    private fun iku(l: Int): Boolean = l in 728..735

    private const val TIME_COUNTER_ID = 2015
    private val TIME_FOLLOW = arrayOf("に", "から", "まで", "ごろ", "くらい", "ぐらい", "すぎ", "だ", "です", "じゃ", "ね", "おき", "の", "や", "か", "はん", "まえ")

    @JvmStatic
    fun cost(prev: Node, node: Node): Int = iuCost(prev, node) + tfbCost(prev, node) + senCost(prev, node)

    @JvmStatic
    fun iuCost(prev: Node, node: Node): Int {
        val ip = iuPenalty
        return if (ip != 0 && iku(node.l.toInt()) && quoteOrObject(prev.r.toInt()) && node.tango.startsWith("行") && node.yomiUsed.startsWith("い")) ip else 0
    }

    @JvmStatic
    fun tfbCost(prev: Node, node: Node): Int {
        val tb = timeFollowBonus
        if (tb != 0 && prev.l.toInt() == TIME_COUNTER_ID && prev.yomiUsed == "じ") {
            if (node.tango != "EOS" && TIME_FOLLOW.any { node.yomiUsed.startsWith(it) } &&
                // ね は 寝（動詞）のときだけ（2時値 などの名詞を押さない）
                (!node.yomiUsed.startsWith("ね") || node.l.toInt() in 577..856)
            ) return -tb
        }
        return 0
    }

    @JvmStatic
    fun senCost(prev: Node, node: Node): Int {
        val sp = senPenalty
        return if (sp != 0 && prev.r.toInt() == 1841 && node.yomiUsed == "せん" && node.tango.length == 1 && node.tango[0] != 'せ' &&
            (node.l.toInt() == 1949 || node.l.toInt() == 1851)
        ) sp else 0
    }
}
