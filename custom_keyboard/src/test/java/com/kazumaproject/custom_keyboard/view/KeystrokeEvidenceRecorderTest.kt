package com.kazumaproject.custom_keyboard.view

import org.junit.Assert.assertTrue
import org.junit.Test

class KeystrokeEvidenceRecorderTest {
    @Test
    fun disabledByDefaultAndAggregatesOnly() {
        KeystrokeEvidenceRecorder.enabled = false
        KeystrokeEvidenceRecorder.reset()
        KeystrokeEvidenceRecorder.record("k1", 0.4f, 0f, 0.8f, 0f, 100)
        assertTrue(KeystrokeEvidenceRecorder.summary().contains("gestures=0"))

        KeystrokeEvidenceRecorder.enabled = true
        try {
            KeystrokeEvidenceRecorder.record("k1", 0.4f, 0f, 0.8f, 0f, 100)
            KeystrokeEvidenceRecorder.record("k1", 0f, 0f, 0f, 0f, 50)
            val s = KeystrokeEvidenceRecorder.summary()
            assertTrue(s.contains("gestures=2 taps=1 flicks=1"))
            assertTrue(s.contains("key[k1]: n=2"))
        } finally {
            KeystrokeEvidenceRecorder.enabled = false
            KeystrokeEvidenceRecorder.reset()
        }
    }
}
