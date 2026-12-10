package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.Node
import org.junit.Assert.assertEquals
import org.junit.Test

/** 同点の候補はグラフへの登録順によらず同じ順・同じ N-best 上限で出る（本家 #1389 のテストを移植）。 */
class FindPathTieOrderTest {
    private fun node(tango: String, l: Short, len: Short, sPos: Int, yomi: String = tango, score: Int = 0) =
        Node(l = l, r = l, score = score, f = 0, g = 0, tango = tango, len = len, yomiUsed = yomi, sPos = sPos, adjustedScore = score)

    @Test
    fun backwardSearchBreaksCostTiesConsistentlyAtCandidateLimit() {
        val words = listOf("郷", "京", "強", "教", "経")
        for (order in listOf(words, words.reversed())) {
            fun graph(): MutableMap<Int, MutableList<Node>> = mutableMapOf(
                0 to mutableListOf(node("BOS", 0, 0, 0)),
                1 to (order.map { node(it, 1, 1, 0, yomi = "きょう") } + node("今日", 1, 1, 0, yomi = "きょう", score = -100)).toMutableList(),
                2 to mutableListOf(node("EOS", 0, 0, 2)),
            )
            val costs = ShortArray(4)
            val expected = listOf("今日", "京", "強")
            val plain = FindPath().backwardAStar(graph = graph(), length = 1, connectionIds = costs, connectionMatrixSize = 2, n = 3)
            val bunsetsu = FindPath().backwardAStarWithBunsetsu(graph = graph(), length = 1, connectionIds = costs, connectionMatrixSize = 2, n = 3)
            assertEquals("order=$order plain", expected, plain.map { it.string })
            assertEquals("order=$order bunsetsu", expected, bunsetsu.candidates.map { it.string })
        }
    }
}
