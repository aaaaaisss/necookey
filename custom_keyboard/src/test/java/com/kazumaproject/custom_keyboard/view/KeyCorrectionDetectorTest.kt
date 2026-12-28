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
        AdaptiveKeyShape.visualMorph = false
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
        // 弱い教師: 誤教師が数件混ざっても中心は大きく動かない
        repeat(3) { AdaptiveKeyShape.learnFromCorrection(teacher) }
        AdaptiveKeyShape.applyPending()
        val dx3 = AdaptiveKeyShape.shapeOf("か").centerDx
        assertTrue(dx3 < 0.0 && dx3 >= -0.06)
        // 本物の教師が積み重なれば効く（ただし上限内）
        repeat(17) { AdaptiveKeyShape.learnFromCorrection(teacher) }
        AdaptiveKeyShape.applyPending()
        val dx = AdaptiveKeyShape.shapeOf("か").centerDx
        assertTrue(dx < -0.1 && dx >= -0.2)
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
    fun projectionThresholdIsNotBypassedByDistanceOr() {
        // 投影0.10（中心寄り）でも打ち直し先中心から0.90以内なので、
        // 旧OR条件では教師化していた。投影だけで判定する今は棄却される。
        val weak = KeyCorrectionDetector()
        weak.onGesture(kana("あ", 0.0, touchDx = 0.10, upTimeMs = 0))
        weak.onGesture(delete(500))
        assertNull(weak.onGesture(kana("か", 1.0, upTimeMs = 900)))

        val strong = KeyCorrectionDetector()
        strong.onGesture(kana("あ", 0.0, touchDx = 0.45, upTimeMs = 0))
        strong.onGesture(delete(500))
        val teacher = strong.onGesture(kana("か", 1.0, upTimeMs = 900))
        assertNotNull(teacher)
        // 弱い教師の重み範囲に留まり、境界に近いほど重い
        assertTrue(teacher!!.weight in 0.3..0.6)
        assertTrue(teacher.weight > 0.5)
    }

    @Test
    fun deletedCharDoesNotFabricateTeacherViaStalePrev() {
        // 本物の修正（あ→か）の直後に か とその前の文字を消して か を打つ。
        // 削除済みの あ が prevKana に残っていると教師が捏造される。
        val d = KeyCorrectionDetector()
        d.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        d.onGesture(delete(400))
        assertNotNull(d.onGesture(kana("か", 1.0, upTimeMs = 800)))
        d.onGesture(delete(1_200))
        d.onGesture(delete(1_500))
        assertNull(d.onGesture(kana("か", 1.0, upTimeMs = 1_900)))
    }

    @Test
    fun survivingPrevCharStillWorksForTwoCharNotice() {
        // あ・さ と打って さ だけ消して か（棄却）→ か と あ を消して か。
        // 前文字 あ は実際に残っていたので、2文字目で気づく型として教師になる。
        val d = KeyCorrectionDetector()
        d.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        d.onGesture(kana("さ", 2.0, upTimeMs = 300))
        d.onGesture(delete(600))
        assertNull(d.onGesture(kana("か", 1.0, upTimeMs = 900)))
        d.onGesture(delete(1_200))
        d.onGesture(delete(1_500))
        val teacher = d.onGesture(kana("か", 1.0, upTimeMs = 1_900))
        assertNotNull(teacher)
        assertEquals(-0.6, teacher!!.dxNorm, 1e-9)
    }

    @Test
    fun neighborRetypeWithDifferentDirectionIsNotTeacher() {
        // 上フリック→消して隣キータップは言い換えが濃厚なので教師にしない
        val mismatch = KeyCorrectionDetector()
        mismatch.onGesture(
            kana("あ", 0.0, touchDx = 0.4, flickDy = -0.6, upTimeMs = 0)
        )
        mismatch.onGesture(delete(500))
        assertNull(mismatch.onGesture(kana("か", 1.0, upTimeMs = 900)))
        assertEquals(
            1, KeyCorrectionDetector.stats.rejectedNeighborDirectionMismatch,
        )

        // 方向まで一致する隣キー打ち直しは教師になる
        val match = KeyCorrectionDetector()
        match.onGesture(
            kana("あ", 0.0, touchDx = 0.4, flickDy = -0.6, upTimeMs = 0)
        )
        match.onGesture(delete(500))
        assertNotNull(
            match.onGesture(kana("か", 1.0, flickDy = -0.6, upTimeMs = 900))
        )
    }

    @Test
    fun interveningOperationClearsCandidate() {
        // 候補バー確定などが挟まったら、以後の打ち直しは教師にしない
        val d = KeyCorrectionDetector()
        d.onGesture(kana("あ", 0.0, touchDx = 0.4, upTimeMs = 0))
        d.onGesture(delete(500))
        d.onInterveningOperation()
        assertNull(d.onGesture(kana("か", 1.0, upTimeMs = 900)))
        assertEquals(1, KeyCorrectionDetector.stats.rejectedIntervening)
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
