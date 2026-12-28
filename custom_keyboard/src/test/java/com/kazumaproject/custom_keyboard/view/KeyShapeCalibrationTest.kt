package com.kazumaproject.custom_keyboard.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class KeyShapeCalibrationTest {

    @Before
    fun setUp() {
        AdaptiveKeyShape.reset()
        AdaptiveKeyShape.mode = AdaptiveKeyShape.Mode.OFF
        AdaptiveKeyShape.onlineLearning = false
    }

    @Test
    fun undoAndReset() {
        val c = KeyShapeCalibration()
        assertFalse(c.undo())
        val first = c.nextPrompt()
        c.record(0.1, 0.0)
        c.record(0.1, 0.0)
        assertEquals(2, c.done)
        assertTrue(c.undo())
        assertEquals(1, c.done)
        assertTrue(c.undo())
        assertEquals(0, c.done)
        assertEquals(first, c.nextPrompt())
        c.record(0.1, 0.0)
        c.reset()
        assertEquals(0, c.done)
        assertEquals(first, c.nextPrompt())
    }

    @Test
    fun fullRunIsAccepted() {
        val c = KeyShapeCalibration()
        while (!c.isFinished) {
            val prompt = c.nextPrompt()!!
            val (fx, fy) = when (prompt.direction) {
                AdaptiveKeyShape.Cardinal.TAP -> 0.0 to 0.0
                AdaptiveKeyShape.Cardinal.LEFT -> -0.5 to 0.0
                AdaptiveKeyShape.Cardinal.TOP -> 0.0 to -0.5
                AdaptiveKeyShape.Cardinal.RIGHT -> 0.5 to 0.0
                AdaptiveKeyShape.Cardinal.BOTTOM -> 0.0 to 0.5
            }
            c.record(0.1, -0.05, fx, fy)
        }
        assertEquals(c.total, c.done)
        assertTrue(c.finish().accepted)
    }
}
