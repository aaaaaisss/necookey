package com.kazumaproject.custom_keyboard.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class KeyCorrectionDetectorTest {

    @Before
    fun setUp() {
        AdaptiveKeyShape.reset()
        AdaptiveKeyShape.mode = AdaptiveKeyShape.Mode.OFF
        AdaptiveKeyShape.onlineLearning = false
    }

    private fun kana(
        keyId: String, centerX: Double, touchDx: Double = 0.0,
        flickDx: Double = 0.0, flickDy: Double = 0.0, upTimeMs: Long,
    ) = KeyCorrectionDetector.Gesture(
        keyId = keyId, isKanaKey = true, isDeleteKey = false,
        centerX = centerX, centerY = 0.0,
        touchX = centerX + touchDx, touchY = 0.0,
        flickDx = flickDx, flickDy = flickDy,
        durationMs = 80, upTimeMs = upTimeMs,
    )

    private fun delete(upTimeMs: Long, durationMs: Long = 80) =
        KeyCorrectionDetector.Gesture(
            keyId = "delete_key", isKanaKey = false, isDeleteKey = true,
            centerX = 4.0, centerY = 0.0, touchX = 4.0, touchY = 0.0,
            flickDx = 0.0, flickDy = 0.0,
            durationMs = durationMs, upTimeMs = upTimeMs,
        )

    @Test
    fun neighborRetypeNearBoundaryIsTeacher() {
        val d = KeyCorrectionDetector()
        // 「あ」(中心0) の右寄り 0.4 を打って、すぐ消して「か」(中心1) を打ち直し
        assertNull(d.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0)))
        assertNull(d.onGesture(delete(500)))
        val teacher = d.onGesture(kana("か", 1.0, upTimeMs = 900))
        assertNotNull(teacher)
        assertEquals("か", teacher!!.intendedKeyId)
        assertEquals(-0.6, teacher.dxNorm, 1e-9)
    }

    @Test
    fun centerTouchIsNotTeacher() {
        val d = KeyCorrectionDetector()
        // 中心を打ったのに消して隣を打つのは意図の変更とみなす
        d.onGesture(kana("あ", 0.0, touchDx = 0.0, upTimeMs = 0))
        d.onGesture(delete(500))
        assertNull(d.onGesture(kana("か", 1.0, upTimeMs = 900)))
    }

    @Test
    fun farKeyAndSlowAndInterveningAreNotTeachers() {
        val far = KeyCorrectionDetector()
        far.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        far.onGesture(delete(500))
        assertNull(far.onGesture(kana("ら", 3.0, upTimeMs = 900)))

        val slow = KeyCorrectionDetector()
        slow.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        slow.onGesture(delete(5_000))
        assertNull(slow.onGesture(kana("か", 1.0, upTimeMs = 5_500)))

        val intervening = KeyCorrectionDetector()
        intervening.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        intervening.onGesture(delete(500))
        intervening.onGesture(
            KeyCorrectionDetector.Gesture(
                keyId = "enter_key", isKanaKey = false, isDeleteKey = false,
                centerX = 4.0, centerY = 1.0, touchX = 4.0, touchY = 1.0,
                flickDx = 0.0, flickDy = 0.0, durationMs = 80, upTimeMs = 700,
            )
        )
        assertNull(intervening.onGesture(kana("か", 1.0, upTimeMs = 900)))
    }

    @Test
    fun longPressDeleteAndDoubleDeleteAreNotTeachers() {
        val longPress = KeyCorrectionDetector()
        longPress.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        longPress.onGesture(delete(500, durationMs = 900))
        assertNull(longPress.onGesture(kana("か", 1.0, upTimeMs = 1_200)))

        val twice = KeyCorrectionDetector()
        twice.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        twice.onGesture(delete(400))
        twice.onGesture(delete(700))
        assertNull(twice.onGesture(kana("か", 1.0, upTimeMs = 1_000)))
    }

    @Test
    fun sameKeyDirectionFixNearBoundaryIsTeacher() {
        val d = KeyCorrectionDetector()
        // 右フリックのつもりが斜め上（境界近く）で上判定→消して右フリックで打ち直し
        d.onGesture(kana("あ", 0.0, flickDx = 0.35, flickDy = -0.35, upTimeMs = 0))
        d.onGesture(delete(500))
        val teacher = d.onGesture(kana("あ", 0.0, flickDx = 0.6, upTimeMs = 900))
        assertNotNull(teacher)
        assertTrue(teacher!!.sameKeyDirectionFix)
        assertEquals(AdaptiveKeyShape.Cardinal.RIGHT, teacher.intendedDirection)
    }

    @Test
    fun sameKeySameDirectionIsNotTeacher() {
        val d = KeyCorrectionDetector()
        d.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        d.onGesture(delete(500))
        assertNull(d.onGesture(kana("あ", 0.0, touchDx = 0.1, upTimeMs = 900)))
    }

    @Test
    fun learnFromCorrectionOnlyWhenLearningEnabled() {
        val teacher = KeyCorrectionDetector.Teacher(
            intendedKeyId = "か", dxNorm = -0.6, dyNorm = 0.0,
            flickDxNorm = 0.0, flickDyNorm = 0.0,
            intendedDirection = AdaptiveKeyShape.Cardinal.TAP,
            sameKeyDirectionFix = false,
        )
        AdaptiveKeyShape.learnFromCorrection(teacher)
        AdaptiveKeyShape.applyPending()
        assertEquals(0.0, AdaptiveKeyShape.shapeOf("か").centerDx, 1e-9)
        assertTrue(AdaptiveKeyShape.summary().contains("corrections_detected=1"))

        AdaptiveKeyShape.onlineLearning = true
        repeat(10) { AdaptiveKeyShape.learnFromCorrection(teacher) }
        AdaptiveKeyShape.applyPending()
        val dx = AdaptiveKeyShape.shapeOf("か").centerDx
        assertTrue(dx < -0.1 && dx >= -0.35)
    }

    @Test
    fun noticeAfterSecondCharIsTeacherForFirstChar() {
        val d = KeyCorrectionDetector()
        // 「あ」の右寄りを打って「さ」まで打ってから気づき、2回消して「か」で打ち直し
        d.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        d.onGesture(kana("さ", 2.0, upTimeMs = 300))
        d.onGesture(delete(600))
        d.onGesture(delete(800))
        val teacher = d.onGesture(kana("か", 1.0, upTimeMs = 1200))
        assertNotNull(teacher)
        assertEquals("か", teacher!!.intendedKeyId)
        assertEquals(-0.6, teacher.dxNorm, 1e-9)
        assertEquals(1, KeyCorrectionDetector.stats.accepted)
    }

    @Test
    fun statsRecordRejectionReasons() {
        val d = KeyCorrectionDetector()
        // 中心タッチ→削除→隣キー: 境界証拠なしで棄却され、理由が集計に残る
        d.onGesture(kana("あ", 0.0, touchDx = 0.0, upTimeMs = 0))
        d.onGesture(delete(500))
        assertNull(d.onGesture(kana("か", 1.0, upTimeMs = 900)))
        assertEquals(1, KeyCorrectionDetector.stats.deleteCandidates)
        assertEquals(0, KeyCorrectionDetector.stats.accepted)
        assertEquals(1, KeyCorrectionDetector.stats.rejectedNoBoundaryEvidence)
        assertTrue(KeyCorrectionDetector.statsLine().contains("rejected_no_boundary=1"))
    }

}
