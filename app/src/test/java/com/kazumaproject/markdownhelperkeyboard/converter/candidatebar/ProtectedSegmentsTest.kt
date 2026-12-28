package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectedSegmentsTest {
    private fun record(sources: Set<String>, reading: String = "いった", surface: String = "いった") =
        SegmentCandidateRecord(
            inputStart = 0, inputEnd = reading.length, reading = reading,
            surface = surface, sources = sources, bestPoolRank = 0,
            bestScore = 0.0, latticeCost = 0, candidateType = 1,
            expressionFeature = 0.0, marginVsRival = null,
        )

    @Test
    fun userDictionaryAndLearnedAreProtected() {
        assertTrue(ProtectedSegments.isProtected(record(setOf("user_dictionary"))))
        assertTrue(ProtectedSegments.isProtected(record(setOf("lattice", "learned_dictionary"))))
        assertFalse(ProtectedSegments.isProtected(record(setOf("lattice"))))
        assertFalse(ProtectedSegments.isProtected(null))
    }

    @Test
    fun confirmedSurfaceIsProtected() {
        val confirmed = setOf("いった" to "いった")
        assertTrue(ProtectedSegments.isProtected(record(setOf("lattice")), confirmed))
        assertFalse(ProtectedSegments.isProtected(record(setOf("lattice"), surface = "行った"), confirmed))
    }

    @Test
    fun decideThreeWayAndProtectionWins() {
        assertEquals(
            ProtectedSegments.Decision.KEEP_CLASSICAL,
            ProtectedSegments.decide(0.99, protected = true),
        )
        assertEquals(
            ProtectedSegments.Decision.AUTO_ADOPT,
            ProtectedSegments.decide(0.8, protected = false),
        )
        assertEquals(
            ProtectedSegments.Decision.MARK,
            ProtectedSegments.decide(0.4, protected = false),
        )
        assertEquals(
            ProtectedSegments.Decision.KEEP_CLASSICAL,
            ProtectedSegments.decide(0.1, protected = false),
        )
    }
}
