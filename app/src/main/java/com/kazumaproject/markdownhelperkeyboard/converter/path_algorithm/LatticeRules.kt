package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node

/**
 * ラティスの小さな一般規則（2026-12-15、h1215 COSTDECOMP の R1〜R4）。辺コストに足す（前向き DP・N-best・診断で同じ）。
 * 各規則は NK_LR1..NK_LR4=0 で切れる（[r1]..[r4]）。
 *  R1: 読み 3 字以上で助詞の一音（かもやがはとにでをへ）で終わる、辞書コスト 4000 以上のカタカナ名詞 +2000（トスカ＝鳥栖|か）
 *  R2: 同じ形で、ラティス LM が知らない（表に無い）カタカナ以外の名詞 +2000（自信家＝地震|か）
 *  R3: 助詞の省略: 名詞（一般・サ変・形動語幹）→ 自立の動詞・形容詞の辺 -500
 *  R4: ラティス LM が知らない漢字を含む 2 字以上のシステム辞書語 +500
 */
object LatticeRules {
    @Volatile @JvmStatic var r1: Boolean = System.getenv("NK_LR1") != "0"
    @Volatile @JvmStatic var r2: Boolean = System.getenv("NK_LR2") != "0"
    @Volatile @JvmStatic var r3: Boolean = System.getenv("NK_LR3") != "0"
    @Volatile @JvmStatic var r4: Boolean = System.getenv("NK_LR4") != "0"

    private const val SWALLOW_PEN = 2000
    private const val SWALLOW_MIN_COST = 4000
    private const val OMIT_BONUS = 500
    private const val OOV_KANJI_PEN = 500
    private const val PARTICLE_MORA = "かもやがはとにでをへ"

    private fun isNoun(id: Int) = id in 1841..2195
    private fun isPlainNoun(id: Int) = id in 1841..1849 || id in 1851..1898 || id in 1931..1935
    private fun isIndependentVerbAdj(id: Int) = id in 577..856 || id in 2391..2472
    private fun isKatakana(s: String) = s.isNotEmpty() && s.all { it in '\u30A1'..'\u30FA' || it == 'ー' }

    @JvmStatic
    fun cost(prev: Node, node: Node): Int {
        if (!(r1 || r2 || r3 || r4)) return 0
        if (node.mozcNodeType == MozcNodeType.EOS || node.tango == "EOS") return 0
        var c = 0
        if (r3 && prev.tango != "BOS" && isPlainNoun(prev.r.toInt()) && isIndependentVerbAdj(node.l.toInt())) c -= OMIT_BONUS
        if (node.candidateSource != CandidateSource.SYSTEM) return c
        val kata = isKatakana(node.tango)
        if ((r1 || r2) && isNoun(node.l.toInt()) && node.adjustedScore >= SWALLOW_MIN_COST && node.yomiUsed.length >= 3 &&
            node.yomiUsed.last() in PARTICLE_MORA
        ) {
            if (kata) { if (r1) c += SWALLOW_PEN } else if (r2 && LatticeLmCost.knownWord(node) == false) c += SWALLOW_PEN
        }
        if (r4 && node.tango.length >= 2 && LatticeLmCost.hasKanji(node.tango) && LatticeLmCost.knownWord(node) == false) c += OOV_KANJI_PEN
        return c
    }
}
