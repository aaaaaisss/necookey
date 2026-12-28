package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.Assert.assertTrue
import java.io.File
import java.nio.file.Files
import org.junit.Test

class Phase1DiagnosticsTest {
    @Test
    fun disabledByDefaultAndAggregatesWithoutText() {
        Phase1Diagnostics.enabled = false
        Phase1Diagnostics.reset()
        Phase1Diagnostics.recordS9Ms(10)
        assertTrue(Phase1Diagnostics.summary().contains("s9 n=0"))

        Phase1Diagnostics.enabled = true
        try {
            Phase1Diagnostics.recordScreen(
                StructuredScreenContext.ScreenQuality(2, 1, 1, 0, 0.25, 0.8)
            )
            Phase1Diagnostics.recordDecisions(
                listOf(
                    S9Discriminator.ShadowDecision(
                        0, 2, "古典", "AI", 0.9, false,
                        ProtectedSegments.Decision.AUTO_ADOPT,
                        classicalRecordKnown = true, s9RecordKnown = true,
                    ),
                    S9Discriminator.ShadowDecision(
                        2, 4, "辞書", "別", 0.9, true,
                        ProtectedSegments.Decision.KEEP_CLASSICAL,
                        protectedBy = setOf("history"),
                    ),
                )
            )
            Phase1Diagnostics.recordProtectionCheck(2, mapOf("history" to 1, "user_dictionary" to 1))
            Phase1Diagnostics.recordProtectionCheck(0, emptyMap())
            Phase1Diagnostics.recordS9Ms(12)
            Phase1Diagnostics.recordPause(80, topChanged = false)
            Phase1Diagnostics.recordAcceptance(Phase1Diagnostics.Provenance.S9_AUTO, true)
            val s = Phase1Diagnostics.summary()
            assertTrue(s.contains("partner_rate=1.000"))
            assertTrue(s.contains("protected_rate=0.500"))
            assertTrue(s.contains("classical_known_rate=0.500"))
            assertTrue(s.contains("protection: checks=2 runs_with_protected=1 spans=2"))
            assertTrue(s.contains("user_dictionary=1"))
            assertTrue(s.contains("protected_by:"))
            assertTrue(s.contains("history=1"))
            assertTrue(s.contains("acceptance[S9_AUTO]: accepted=1"))
            assertTrue(!s.contains("古典"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun writeToSavesNumbersOnlyAndOnlyWhenEnabled() {
        val dir = Files.createTempDirectory("phase1").toFile()
        val file = File(dir, Phase1Diagnostics.FILE_NAME)
        Phase1Diagnostics.enabled = false
        Phase1Diagnostics.reset()
        Phase1Diagnostics.writeTo(file, 123L)
        assertTrue(!file.exists())

        Phase1Diagnostics.enabled = true
        try {
            Phase1Diagnostics.recordS9Ms(12)
            Phase1Diagnostics.writeTo(file, 456L)
            val text = file.readText()
            assertTrue(text.contains("epoch_ms=456"))
            assertTrue(text.contains("s9 n=1"))
            assertTrue(text.contains("partner_rate="))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
            dir.deleteRecursively()
        }
    }
}
