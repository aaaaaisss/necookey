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

    private fun vector(dir: AdaptiveKeyShape.Cardinal?): Pair<Double, Double> = when (dir) {
        null, AdaptiveKeyShape.Cardinal.TAP -> 0.0 to 0.0
        AdaptiveKeyShape.Cardinal.LEFT -> -0.5 to 0.0
        AdaptiveKeyShape.Cardinal.TOP -> 0.0 to -0.5
        AdaptiveKeyShape.Cardinal.RIGHT -> 0.5 to 0.0
        AdaptiveKeyShape.Cardinal.BOTTOM -> 0.0 to 0.5
    }

    @Test
    fun promptsCoverTwoStepFlickForEveryKey() {
        val prompts = KeyShapeCalibration.defaultPrompts()
        assertEquals(64, prompts.size)
        val twoStep = prompts.filter { it.isTwoStep }
        // 全12キーに2段階提示があり、2段目は1段目と同方向でない
        assertEquals(24, twoStep.size)
        assertEquals(12, twoStep.map { it.keyId }.toSet().size)
        assertTrue(twoStep.all { it.secondDirection != it.direction })
        assertTrue(twoStep.all { it.direction != AdaptiveKeyShape.Cardinal.TAP })
    }

    @Test
    fun fullRunIsAccepted() {
        val c = KeyShapeCalibration()
        while (!c.isFinished) {
            val prompt = c.nextPrompt()!!
            val (fx, fy) = vector(prompt.direction)
            val (sx, sy) = vector(prompt.secondDirection)
            c.record(0.1, -0.05, fx, fy, sx, sy)
        }
        assertEquals(c.total, c.done)
        assertTrue(c.finish().accepted)
        // 2段目の方向オフセットが段階別に記録されている
        assertTrue(AdaptiveKeyShape.summary().contains("dir_offsets_second="))
        assertFalse(AdaptiveKeyShape.summary().contains("dir_offsets_second=0"))
    }
}
