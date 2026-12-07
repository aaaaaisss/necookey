package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix

/**
 * 助詞落ち（話し言葉の「返信(が)くる」「服(を)着よ」「お風呂(に)行けた」「こと(に)なっとる」）の連接。
 * 内容語の名詞の直後の自立動詞・自立形容詞は、間に「を/が/に/は」が省かれた並びとして、
 * 「名詞→助詞→動詞」の連接コスト＋[penalty] を上限にする（直接の連接のほうが安ければそのまま）。
 * Mozc の連接表は書き言葉で、名詞→動詞の直結が重く、助詞落ちの文を語の吸い込み（返信車で・注ぎ行こ）に負けさせていた。
 * 読みが は/が/に/を で始まる動詞は対象外（駅は混んでる → 駅運んでる を防ぐ）。[penalty] < 0 で無効。ID は assets/id.def。
 */
internal object ParticleDropConnection {
    /** 既定 0（2026-12-05 採用: 名詞→助詞→動詞 の連接をそのまま上限に）。 */
    const val DEFAULT_PENALTY = 0

    @Volatile
    @JvmStatic
    var penalty: Int = DEFAULT_PENALTY

    /** 1 なら名詞,非自立,一般（こと・もの・ところ）の後ろも対象。 */
    @Volatile
    @JvmStatic
    var includeNonIndependent: Int = 1

    private val PARTICLES = intArrayOf(379, 369, 372, 283) // を が に は

    private fun contentNoun(r: Int): Boolean =
        r in 1841..1849 || r in 1851..1918 || r in 1920..1929 || r in 1949..1998 ||
            (includeNonIndependent == 1 && r in 2057..2129)

    private fun predicate(l: Int): Boolean = l in 577..856 || l in 2391..2472

    @JvmStatic
    fun cost(prev: Node, node: Node, cm: ConnectionMatrix.CostTable, direct: Int): Int {
        val p = penalty
        if (p < 0) return direct
        val r = prev.r.toInt(); val l = node.l.toInt()
        if (!contentNoun(r) || !predicate(l)) return direct
        // 読みが助詞のかなで始まる動詞（はこんでる・がんばる）は、その助詞が実際に打たれている読み（駅は混んでる）を
        // 動詞に吸わせないよう対象外（は-merge の再発を防ぐ）
        val y0 = node.yomiUsed.firstOrNull()
        if (y0 == 'は' || y0 == 'が' || y0 == 'に' || y0 == 'を') return direct
        var best = direct
        for (id in PARTICLES) {
            val v = cm.cost(r, id) + cm.cost(id, l) + p
            if (v < best) best = v
        }
        return best
    }
}
