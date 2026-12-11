package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.Node

/**
 * 固有名詞だけの語の区間（2026-12-11）。ラティスを作るたびに、読みの区間 [start,end) と表記の組のうち、
 * システム辞書の項目が全部 固有名詞（Mozc 品詞 ID 1920〜1929: 人名・地名・組織）のものを覚えておく。
 * ユーザー辞書・学習・画面の名前のノードが同じ組にあれば固有名詞だけとはみなさない。
 * 並べ替え（SumireLmGate.avoidIntroducedProperNoun）が、ラティス 1 位に無い新しい名前（鳥羽・保田・宇野）を持ち込むのを止めるのに使う。
 */
object ProperNounSpans {
    @Volatile
    @JvmStatic
    var enabled: Boolean = true

    private const val KEEP = 8
    private val recent = object : LinkedHashMap<String, Set<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Set<String>>?): Boolean = size > KEEP
    }

    fun isProperPos(id: Short): Boolean = id in 1920..1929

    /**
     * サ変（Mozc 1841 の素の 名詞,サ変接続）に紛れた中黒入りの項目（約 2.7 万: ビル・ゲイツ、ヴャチェスラフ・モロトフ、〜中学校・高等学校）。
     * 中黒入りの 1841 はほぼ全部が外国人名・作品名・学校名なので、固有名詞と同じに扱う（2026-12-11）。
     */
    fun isProperLike(id: Short, tango: String): Boolean = isProperPos(id) || (id.toInt() == 1841 && tango.indexOf('・') >= 0)

    private fun key(start: Int, end: Int, tango: String) = "$start\t$end\t$tango"

    fun record(input: String, graph: Map<Int, List<Node>>) {
        if (!enabled) return
        val state = HashMap<String, Boolean>()
        for ((end, list) in graph) {
            for (n in list) {
                if (n.tango.isEmpty()) continue
                val k = key(n.sPos, end, n.tango)
                val proper = n.candidateSource == CandidateSource.SYSTEM && isProperLike(n.l, n.tango)
                val prev = state[k]
                state[k] = if (prev == null) proper else prev && proper
            }
        }
        val set = HashSet<String>()
        for ((k, v) in state) if (v) set += k
        synchronized(recent) { recent[input] = set }
    }

    fun isProperOnly(input: String, start: Int, end: Int, tango: String): Boolean {
        val set = synchronized(recent) { recent[input] } ?: return false
        return key(start, end, tango) in set
    }

    fun clear() { synchronized(recent) { recent.clear() } }
}
