package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node

/**
 * ラティスの小さな一般規則（2026-12-15、h1215 COSTDECOMP）。辺コストに足す（前向き DP・N-best・診断で同じ）。
 *  R1（[r1]、既定オフ・NK_LR1=1 で入れる。pairs で大きい崩れ 1 件・得が小さいため 12-15 に既定オフ）: 読み 3 字以上で助詞の一音（かもやがはとにでをへ）で終わる、辞書コスト 4000 以上の
 *  システム辞書のカタカナ名詞 +2000（トスカ＝鳥栖|か、ドコモ＝どこ|も）。実測（h1215 rc/r1）: big pain 3125→3104（直り 5・崩れ 3、
 *  大きい崩れ 0）、pairs 2454→2449、小 12 セット・regress_*・歯止め不変。
 *  R2（LM 未知の名詞の同形 +2000）・R3（名詞→自立動詞/形容詞 -500）・R4（LM 未知の漢字語 +500）は実測で big の大きい崩れ 4〜6 件のため不採用。
 */
object LatticeRules {
    @Volatile @JvmStatic var r1: Boolean = System.getenv("NK_LR1") == "1"

    private const val SWALLOW_PEN = 2000
    private const val SWALLOW_MIN_COST = 4000
    private const val PARTICLE_MORA = "かもやがはとにでをへ"

    private fun isNoun(id: Int) = id in 1841..2195
    private fun isKatakana(s: String) = s.isNotEmpty() && s.all { it in '\u30A1'..'\u30FA' || it == 'ー' }

    @JvmStatic
    fun cost(@Suppress("UNUSED_PARAMETER") prev: Node, node: Node): Int {
        if (!r1) return 0
        if (node.mozcNodeType == MozcNodeType.EOS || node.tango == "EOS") return 0
        if (node.candidateSource != CandidateSource.SYSTEM) return 0
        if (isNoun(node.l.toInt()) && node.adjustedScore >= SWALLOW_MIN_COST && node.yomiUsed.length >= 3 &&
            node.yomiUsed.last() in PARTICLE_MORA && isKatakana(node.tango)
        ) return SWALLOW_PEN
        return 0
    }
}
