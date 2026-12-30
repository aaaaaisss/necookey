package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.Node
import com.kazumaproject.graph.NodeProvenance

/**
 * カタカナ語幹の形容詞（キモい・ウザい・ダルい・エグい・キモかっ …）を、同じ読み・同じ品詞のひらがなの語（きもい …）より
 * 後ろにする（2026-12-13 ユーザーログ: どこがきもい → どこがキモい、「キモい/ウザい等のカタカナ化が嫌い」）。
 * 辞書は キモい 3504 < きもい 4308 のように口語の形容詞でカタカナ語幹の方が安いことがある。ひらがなの双子があるときだけ、
 * カタカナ語幹の語のコストを「双子 + [margin]」まで上げる（候補には残る。双子が無い語・文脈（画面・入力欄）にある語は触らない）。
 * margin はラティス LM の差（どこがキモい/きもい で約 1100）を越える 1500（200 では 1 位が変わらなかった）。
 */
internal object KatakanaStemAdjective {
    @Volatile
    @JvmStatic
    var enabled: Boolean = true

    @Volatile
    @JvmStatic
    var margin: Int = 1500

    private const val ADJ_FIRST = 2196
    private const val ADJ_LAST = 2590

    private fun isKatakana(c: Char) = c in '\u30A1'..'\u30FA' || c == 'ー'
    private fun isHiragana(c: Char) = c in '\u3041'..'\u3096'

    /** 表記がカタカナ（1 字以上）＋ひらがな（1 字以上）で、ひらがなに直すと読みと同じ。 */
    fun isKatakanaStem(tango: String, yomi: String): Boolean {
        if (tango.length != yomi.length || tango.isEmpty() || !isKatakana(tango[0])) return false
        var k = 0
        while (k < tango.length && isKatakana(tango[k])) k++
        if (k == tango.length) return false
        for (j in k until tango.length) if (!isHiragana(tango[j])) return false
        for (j in 0 until k) {
            val c = tango[j]
            val h = if (c == 'ー') 'ー' else (c - 0x60)
            if (h != yomi[j]) return false
        }
        return tango.substring(k) == yomi.substring(k)
    }

    /**
     * 位置 [i] から始まるノード（[graph] の各終わり位置）のうち、形容詞のカタカナ語幹の語を、同じ区間・同じ品詞のひらがなの語の後ろへ。
     * [isContextWord] が true の語（文脈にある表記）は動かさない。
     */
    fun apply(graph: Map<Int, MutableList<Node>>, i: Int, maxEnd: Int, isContextWord: (String) -> Boolean) {
        if (!enabled) return
        for (end in i + 2..maxEnd) {
            val nodes = graph[end] ?: continue
            for (n in nodes) {
                if (n.sPos != i || n.candidateSource != CandidateSource.SYSTEM) continue
                if (n.l < ADJ_FIRST || n.l > ADJ_LAST) continue
                if (!isKatakanaStem(n.tango, n.yomiUsed)) continue
                val twin = nodes.firstOrNull {
                    it.sPos == i && it.candidateSource == CandidateSource.SYSTEM && it.l == n.l && it.r == n.r && it.tango == n.yomiUsed
                } ?: continue
                // 文脈（画面・入力欄・確定）に表記そのもの、またはカタカナの語幹（画面の キモい → キモ）があれば動かさない
                val stem = n.tango.takeWhile { isKatakana(it) }
                if (isContextWord(n.tango) || (stem.length >= 2 && isContextWord(stem))) continue
                val target = twin.score + margin
                if (n.score >= target) continue
                val d = target - n.score
                n.score += d
                // f/g が未確定（Int.MAX_VALUE 等）のときに足すと桁あふれするので飽和させる。
                if (n.f != Int.MAX_VALUE) n.f += d
                if (n.g != Int.MAX_VALUE) n.g += d
                n.adjustedScore = n.score
                n.provenance = n.provenance or NodeProvenance.KATAKANA_STEM_ADJ
            }
        }
    }
}
