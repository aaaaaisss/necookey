package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.graph.Node
import com.kazumaproject.graph.NodeProvenance
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 合成ノード provenance タグと品詞校正接続口（既定オフ）の土台確認。 */
class NodeProvenanceTest {

    private fun node(provenance: Int) = Node(
        l = 1851, r = 1851, score = 5000, f = 5000, g = 5000,
        tango = "いった", yomiUsed = "いった", len = 3, sPos = 0,
        provenance = provenance,
    )

    @Test
    fun sourceStringsMapToDistinctBits() {
        val sources = listOf(
            "SYSTEM", "SYSTEM_USER", "USER", "LEARN", "CONTEXT", "SUPPLEMENT",
            "NUMBER", "NUMBER_COUNTER", "RENYOU_MOTION", "DIALECT_INFLECTION",
            "U_ONBIN_PAST", "DROPPED_U_STEM", "ELONGATION", "LONG_VOWEL",
            "VOWEL_INTERJECTION", "DIALECT", "ENGLISH_READING", "WIKI", "WEB",
            "PERSON", "NEOLOGD", "KANA", "UNKNOWN",
        )
        val bits = sources.map { NodeProvenance.fromSource(it) }
        assertTrue(bits.all { it != NodeProvenance.NONE })
        assertEquals(bits.size, bits.toSet().size)
        assertEquals(NodeProvenance.NONE, NodeProvenance.fromSource("NOPE"))
    }

    @Test
    fun syntheticMaskCoversSyntheticOnly() {
        assertTrue(NodeProvenance.SYNTHETIC_MASK and NodeProvenance.SUPPLEMENT != 0)
        assertTrue(NodeProvenance.SYNTHETIC_MASK and NodeProvenance.KANA_DIALECT != 0)
        assertEquals(0, NodeProvenance.SYNTHETIC_MASK and NodeProvenance.SYSTEM_DICT)
        assertEquals(0, NodeProvenance.SYNTHETIC_MASK and NodeProvenance.USER_DICT)
    }

    @Test
    fun offsetsAreOffByDefault() {
        assertTrue(FindPath.provenanceOffsets.isEmpty())
        val n = node(NodeProvenance.SUPPLEMENT or NodeProvenance.SYSTEM_DICT)
        assertEquals(0, FindPath.provenanceOffset(n))
        assertEquals(n.adjustedScore, FindPath.calibratedWordCost(n))
    }

    @Test
    fun offsetUsesMinimumOfMergedOriginsOnly() {
        val n = node(NodeProvenance.SUPPLEMENT or NodeProvenance.SYSTEM_DICT)
        try {
            FindPath.provenanceOffsets = mapOf(
                NodeProvenance.SUPPLEMENT to -300,
                NodeProvenance.SYSTEM_DICT to 100,
            )
            // 合流した出自の最小だけ（二重計上しない）
            assertEquals(-300, FindPath.provenanceOffset(n))
            assertEquals(n.adjustedScore - 300, FindPath.calibratedWordCost(n))
        } finally {
            FindPath.provenanceOffsets = emptyMap()
        }
    }
}
