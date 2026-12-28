package com.kazumaproject.custom_keyboard.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AdaptiveKeyShapeTest {

    @Before
    fun setUp() {
        AdaptiveKeyShape.reset()
        AdaptiveKeyShape.mode = AdaptiveKeyShape.Mode.OFF
        AdaptiveKeyShape.onlineLearning = false
    }

    private fun twoKeys() = listOf(
        AdaptiveKeyShape.KeyCandidate("あ", 50.0, 50.0, 100.0, 100.0),
        AdaptiveKeyShape.KeyCandidate("か", 150.0, 50.0, 100.0, 100.0),
    )

    @Test
    fun decidePicksNearestAndReportsMargin() {
        val d = AdaptiveKeyShape.decide(60.0, 50.0, twoKeys())
        assertEquals("あ", d.winnerKeyId)
        assertEquals("か", d.runnerUpKeyId)
        assertTrue(d.margin > 0)
    }

    @Test
    fun calibrationShiftsCenterAndGateRejectsTooFew() {
        val few = List(5) {
            AdaptiveKeyShape.CalibrationSample("あ", 0.2, 0.0)
        }
        assertFalse(AdaptiveKeyShape.calibrate(few).accepted)

        // 「あ」をいつも右寄りに打つ人: 中心が右へ寄り、境界付近の打鍵が「あ」になる
        val samples = List(16) {
            AdaptiveKeyShape.CalibrationSample("あ", 0.25, 0.0)
        } + List(16) {
            AdaptiveKeyShape.CalibrationSample("か", 0.0, 0.0)
        }
        val result = AdaptiveKeyShape.calibrate(samples)
        assertTrue(result.accepted)
        assertTrue(AdaptiveKeyShape.shapeOf("あ").centerDx > 0.1)
        val d = AdaptiveKeyShape.decide(108.0, 50.0, twoKeys())
        assertEquals("あ", d.winnerKeyId)
    }

    @Test
    fun onlineLearningIsOffByDefaultAndClamped() {
        AdaptiveKeyShape.learnFromGesture("あ", 0.3, 0.0, 0.0, 0.0)
        AdaptiveKeyShape.applyPending()
        assertEquals(0.0, AdaptiveKeyShape.shapeOf("あ").centerDx, 1e-9)

        AdaptiveKeyShape.onlineLearning = true
        repeat(200) {
            AdaptiveKeyShape.learnFromGesture("あ", 0.5, 0.0, 0.0, 0.0, correction = true)
        }
        AdaptiveKeyShape.applyPending()
        val dx = AdaptiveKeyShape.shapeOf("あ").centerDx
        assertTrue(dx in 0.1..0.35)
    }

    @Test
    fun flickDirectionPersonalization() {
        // 右フリックがいつも少し下向き（+20°）の人
        val samples = List(12) {
            AdaptiveKeyShape.CalibrationSample(
                "あ", 0.0, 0.0, AdaptiveKeyShape.Cardinal.RIGHT,
                flickDxNorm = 0.94, flickDyNorm = 0.34,
            )
        }
        assertTrue(AdaptiveKeyShape.calibrate(samples).accepted)
        // 45°境界付近（下寄り右）でも右と判定される
        val dir = AdaptiveKeyShape.classifyCardinal(0.71, 0.71, 0.25, keyId = "あ")
        assertEquals(AdaptiveKeyShape.Cardinal.RIGHT, dir)
        assertEquals(
            AdaptiveKeyShape.Cardinal.TAP,
            AdaptiveKeyShape.classifyCardinal(0.1, 0.0, 0.25, keyId = "あ"),
        )
    }

    @Test
    fun shadowCountsWouldChangeWithoutApplying() {
        AdaptiveKeyShape.mode = AdaptiveKeyShape.Mode.SHADOW
        val samples = List(16) {
            AdaptiveKeyShape.CalibrationSample("あ", 0.25, 0.0)
        }
        AdaptiveKeyShape.calibrate(samples)
        val decision = AdaptiveKeyShape.decide(108.0, 50.0, twoKeys())
        AdaptiveKeyShape.recordShadow(actualKeyId = "か", decision = decision)
        assertTrue(AdaptiveKeyShape.summary().contains("would_change_key=1"))
    }

    @Test
    fun serializeRoundTrip() {
        val samples = List(16) {
            AdaptiveKeyShape.CalibrationSample("あ", 0.2, -0.1)
        }
        AdaptiveKeyShape.calibrate(samples)
        val text = AdaptiveKeyShape.serialize()
        AdaptiveKeyShape.reset()
        AdaptiveKeyShape.deserialize(text)
        assertTrue(AdaptiveKeyShape.shapeOf("あ").centerDx > 0.05)
    }

    @Test
    fun calibrationSessionPrompts() {
        val session = KeyShapeCalibration()
        assertTrue(session.total >= 24)
        while (!session.isFinished) {
            assertTrue(session.record(0.1, 0.0, 0.5, 0.0))
        }
        assertTrue(session.finish().accepted)
    }

    @Test
    fun secondStageDirectionLearnedSeparately() {
        // 2段目の右フリックだけいつも少し下向き（+20°）の人
        val samples = List(12) {
            AdaptiveKeyShape.CalibrationSample(
                "あ", 0.0, 0.0, AdaptiveKeyShape.Cardinal.TOP,
                flickDxNorm = 0.0, flickDyNorm = -0.5,
                secondDirection = AdaptiveKeyShape.Cardinal.RIGHT,
                secondFlickDxNorm = 0.94, secondFlickDyNorm = 0.34,
            )
        }
        assertTrue(AdaptiveKeyShape.calibrate(samples).accepted)
        // 45°境界付近でも2段目では右、1段目では下（学習が混ざらない）
        assertEquals(
            AdaptiveKeyShape.Cardinal.RIGHT,
            AdaptiveKeyShape.classifyCardinal(
                0.70, 0.72, 0.25, keyId = "あ",
                stage = AdaptiveKeyShape.FlickStage.SECOND,
            ),
        )
        assertEquals(
            AdaptiveKeyShape.Cardinal.BOTTOM,
            AdaptiveKeyShape.classifyCardinal(
                0.70, 0.72, 0.25, keyId = "あ",
                stage = AdaptiveKeyShape.FlickStage.FIRST,
            ),
        )
        // 保存・復元でも2段目の学習が保たれる
        val text = AdaptiveKeyShape.serialize()
        AdaptiveKeyShape.reset()
        AdaptiveKeyShape.deserialize(text)
        assertEquals(
            AdaptiveKeyShape.Cardinal.RIGHT,
            AdaptiveKeyShape.classifyCardinal(
                0.70, 0.72, 0.25, keyId = "あ",
                stage = AdaptiveKeyShape.FlickStage.SECOND,
            ),
        )
    }

    @Test
    fun oldDirectionProfileStillLoadsAsFirstStage() {
        AdaptiveKeyShape.deserialize("adaptive_key_shape v1 tilt=0.0\ndir あ|RIGHT 20.0")
        assertEquals(
            AdaptiveKeyShape.Cardinal.RIGHT,
            AdaptiveKeyShape.classifyCardinal(0.71, 0.71, 0.25, keyId = "あ"),
        )
    }
}
