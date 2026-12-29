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
        AdaptiveKeyShape.visualMorph = false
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
        assertTrue(AdaptiveKeyShape.effectiveShape(twoKeys()[0]).centerDx > 0.1)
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
        assertTrue(AdaptiveKeyShape.effectiveShape(twoKeys()[0]).centerDx > 0.05)
    }

    @Test
    fun calibrationSessionPrompts() {
        val session = KeyShapeCalibration()
        assertTrue(session.total >= 12)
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

    @Test
    fun regionalModelInterpolatesToUnseenKeysAndSurvivesLayoutChange() {
        // 左側では左寄り、右側では右寄りに打つ人（位置依存の癖）
        val samples = mutableListOf<AdaptiveKeyShape.CalibrationSample>()
        for (x in listOf(0.1, 0.3, 0.7, 0.9)) {
            repeat(6) {
                samples += AdaptiveKeyShape.CalibrationSample(
                    keyId = "layout1:item$x",
                    dxNorm = (x - 0.5) * 0.5,
                    dyNorm = 0.0,
                    normalizedCenterX = x,
                    normalizedCenterY = 0.5,
                    normalizedWidth = 0.2,
                    normalizedHeight = 0.25,
                )
            }
        }
        assertTrue(AdaptiveKeyShape.calibrate(samples).accepted)
        // セットアップで押していないキー（別レイアウトの新ID）にも位置で効く
        val unseenRight = AdaptiveKeyShape.KeyCandidate(
            "layout2:new", 900.0, 50.0, 100.0, 100.0,
            normalizedCenterX = 0.9, normalizedCenterY = 0.5,
        )
        val unseenLeft = AdaptiveKeyShape.KeyCandidate(
            "layout2:other", 100.0, 50.0, 100.0, 100.0,
            normalizedCenterX = 0.1, normalizedCenterY = 0.5,
        )
        assertTrue(AdaptiveKeyShape.effectiveShape(unseenRight).centerDx > 0.05)
        assertTrue(AdaptiveKeyShape.effectiveShape(unseenLeft).centerDx < -0.05)
        // 保存・復元でも領域モデルが保たれる
        val text = AdaptiveKeyShape.serialize()
        AdaptiveKeyShape.reset()
        AdaptiveKeyShape.deserialize(text)
        assertTrue(AdaptiveKeyShape.effectiveShape(unseenRight).centerDx > 0.05)
}

    @Test
    fun twoStepTotalDisplacementDoesNotPoisonDirectionLearning() {
        // 右→下の2段階フリックは合計移動が斜めになる。意図方向が不明な
        // 日常学習でこれを繰り返しても、方向セクターが潰れてはいけない。
        AdaptiveKeyShape.onlineLearning = true
        repeat(300) {
            AdaptiveKeyShape.learnFromGesture(
                "か", 0.0, 0.0, flickDxNorm = 0.5, flickDyNorm = 0.5,
            )
        }
        AdaptiveKeyShape.applyPending()
        assertEquals(
            AdaptiveKeyShape.Cardinal.RIGHT,
            AdaptiveKeyShape.classifyCardinal(0.5, 0.0, 0.25, keyId = "か"),
        )
        assertEquals(
            AdaptiveKeyShape.Cardinal.BOTTOM,
            AdaptiveKeyShape.classifyCardinal(0.0, 0.5, 0.25, keyId = "か"),
        )
        assertTrue(
            AdaptiveKeyShape.summary()
                .contains("guard_rejected_unknown_direction=300"),
        )
    }

    @Test
    fun runawayProfileStillLeavesEveryDirectionAndKeyCenterReachable() {
        // 旧学習で暴走したプロファイルを読み込んでも安全範囲へ戻る。
        AdaptiveKeyShape.deserialize(
            """
            adaptive_key_shape v2 tilt=35.0
            region 0.3 0.5 0.5 0.3 0.5 0.5 0.65 100
            key あ 0.3 0.3 0.65 35.0 100
            key か -0.3 -0.3 1.45 -35.0 100
            dir か|FIRST|RIGHT 40.0
            dir か|FIRST|BOTTOM -40.0
            stagedir FIRST|RIGHT 35.0
            typedir NORMAL|FIRST|RIGHT 35.0
            """.trimIndent(),
        )
        // 基本角へフリックすれば必ずその方向になる（「が」が打てない状態の再発防止）。
        assertEquals(
            AdaptiveKeyShape.Cardinal.RIGHT,
            AdaptiveKeyShape.classifyCardinal(
                0.5, 0.0, 0.25, keyId = "か", keyTypeName = "NORMAL",
            ),
        )
        assertEquals(
            AdaptiveKeyShape.Cardinal.BOTTOM,
            AdaptiveKeyShape.classifyCardinal(
                0.0, 0.5, 0.25, keyId = "か", keyTypeName = "NORMAL",
            ),
        )
        // キー中心そのものも隣キーに奪われない。
        assertEquals("あ", AdaptiveKeyShape.decide(50.0, 50.0, twoKeys()).winnerKeyId)
        assertEquals("か", AdaptiveKeyShape.decide(150.0, 50.0, twoKeys()).winnerKeyId)
    }

    @Test
    fun explicitDirectionLearningIsCappedAndPendingUntilSessionBoundary() {
        AdaptiveKeyShape.onlineLearning = true
        repeat(300) {
            AdaptiveKeyShape.learnFromGesture(
                "か", 0.0, 0.0,
                flickDxNorm = 0.42, flickDyNorm = 0.24, // 右から約30°
                firstDirection = AdaptiveKeyShape.Cardinal.RIGHT,
            )
        }
        // セッション境界までは判定に反映されない（自己強化の遮断）。
        assertEquals(
            AdaptiveKeyShape.Cardinal.BOTTOM,
            AdaptiveKeyShape.classifyCardinal(0.32, 0.38, 0.25, keyId = "か"),
        )
        AdaptiveKeyShape.applyPending()
        assertEquals(
            AdaptiveKeyShape.Cardinal.RIGHT,
            AdaptiveKeyShape.classifyCardinal(0.32, 0.38, 0.25, keyId = "か"),
        )
        // 反映後も総量上限で、基本角の右・下は到達可能なまま。
        assertEquals(
            AdaptiveKeyShape.Cardinal.RIGHT,
            AdaptiveKeyShape.classifyCardinal(0.5, 0.0, 0.25, keyId = "か"),
        )
        assertEquals(
            AdaptiveKeyShape.Cardinal.BOTTOM,
            AdaptiveKeyShape.classifyCardinal(0.0, 0.5, 0.25, keyId = "か"),
        )
    }

    @Test
    fun visualCellPolygonsTileWithoutGapsAndFollowLearning() {
        val keys = twoKeys()
        val bounds = doubleArrayOf(0.0, 0.0, 200.0, 100.0)
        fun area(poly: List<AdaptiveKeyShape.Pt>): Double {
            var a = 0.0
            for (i in poly.indices) {
                val p = poly[i]
                val q = poly[(i + 1) % poly.size]
                a += p.x * q.y - q.x * p.y
            }
            return kotlin.math.abs(a) / 2.0
        }
        // 学習なし: 2セルで全体を隙間なく覆う（境界は中央 x=100）。
        val left = AdaptiveKeyShape.visualCellPolygon(keys[0], keys, bounds)
        val right = AdaptiveKeyShape.visualCellPolygon(keys[1], keys, bounds)
        assertEquals(20000.0, area(left) + area(right), 1.0)
        assertEquals(100.0, left.maxOf { it.x }, 1e-6)

        // 「か」の中心が左へ学習されると、境界も左へ寄る（見た目と判定が一緒に動く）。
        AdaptiveKeyShape.deserialize(
            "adaptive_key_shape v2 tilt=0.0\n" +
                "region 0.0 0.0 0.0 0.0 0.0 0.0 1.0 0\n" +
                "key か -0.2 0.0 1.0 0.0 10",
        )
        val left2 = AdaptiveKeyShape.visualCellPolygon(keys[0], keys, bounds)
        val right2 = AdaptiveKeyShape.visualCellPolygon(keys[1], keys, bounds)
        assertEquals(20000.0, area(left2) + area(right2), 1.0)
        assertTrue(left2.maxOf { it.x } < 100.0)
    }

    @Test
    fun insetCellsLeaveEqualGapAndRoundedCornersTrim() {
        val keys = twoKeys()
        val bounds = doubleArrayOf(0.0, 0.0, 200.0, 100.0)
        val left = AdaptiveKeyShape.visualCellPolygon(keys[0], keys, bounds)
        val right = AdaptiveKeyShape.visualCellPolygon(keys[1], keys, bounds)
        // 両セルを 2 だけ縮めると、共有境界 x=100 の両側に 2 ずつ、
        // 外周にも 2 の隙間ができ、どこも等間隔になる。
        val leftInset = AdaptiveKeyShape.insetConvexPolygon(left, 2.0)
        val rightInset = AdaptiveKeyShape.insetConvexPolygon(right, 2.0)
        assertEquals(98.0, leftInset.maxOf { it.x }, 1e-6)
        assertEquals(102.0, rightInset.minOf { it.x }, 1e-6)
        assertEquals(2.0, leftInset.minOf { it.x }, 1e-6)
        assertEquals(2.0, leftInset.minOf { it.y }, 1e-6)
        assertEquals(98.0, leftInset.maxOf { it.y }, 1e-6)

        // 角丸: 切り取り点は頂点から radius だけ辺上に戻り、
        // 短い辺では辺の半分で止まる。
        val corners = AdaptiveKeyShape.roundedPolygonCorners(leftInset, 14.0)
        assertEquals(leftInset.size, corners.size)
        for (corner in corners) {
            val dStart = kotlin.math.hypot(
                corner.start.x - corner.control.x, corner.start.y - corner.control.y,
            )
            val dEnd = kotlin.math.hypot(
                corner.end.x - corner.control.x, corner.end.y - corner.control.y,
            )
            assertEquals(14.0, dStart, 1e-6)
            assertEquals(14.0, dEnd, 1e-6)
        }
        val tiny = listOf(
            AdaptiveKeyShape.Pt(0.0, 0.0), AdaptiveKeyShape.Pt(10.0, 0.0),
            AdaptiveKeyShape.Pt(10.0, 10.0), AdaptiveKeyShape.Pt(0.0, 10.0),
        )
        val tinyCorners = AdaptiveKeyShape.roundedPolygonCorners(tiny, 14.0)
        assertEquals(5.0, tinyCorners[0].end.x, 1e-6)
        // 縮めすぎたら元の形に戻る（キーが消えない）。
        assertEquals(tiny, AdaptiveKeyShape.insetConvexPolygon(tiny, 100.0))
    }

    @Test
    fun popupShiftFollowsLearnedDirectionOffset() {
        // 学習なしではずれなし。
        val none = AdaptiveKeyShape.popupDirectionShift(AdaptiveKeyShape.Cardinal.RIGHT)
        assertEquals(0.0, none.x, 1e-9)
        assertEquals(0.0, none.y, 1e-9)
        // 右フリックが下寄り（+12°上限）と学習されると、ポップアップの右セルも下へ寄る。
        AdaptiveKeyShape.deserialize(
            "adaptive_key_shape v2 tilt=0.0\n" +
                "region 0.0 0.0 0.0 0.0 0.0 0.0 1.0 0\n" +
                "stagedir FIRST|RIGHT 6.0\n" +
                "typedir NORMAL|FIRST|RIGHT 6.0",
        )
        val shift = AdaptiveKeyShape.popupDirectionShift(
            AdaptiveKeyShape.Cardinal.RIGHT, keyTypeName = "NORMAL",
        )
        assertTrue(shift.y > 0.1)
        assertTrue(shift.x < 0.0)
        assertEquals(
            12.0,
            AdaptiveKeyShape.directionOffsetDeg(
                AdaptiveKeyShape.Cardinal.RIGHT, keyTypeName = "NORMAL",
            ),
            1e-9,
        )
    }

    private fun directionSamples(angleDeg: Double, n: Int) =
        List(n) {
            val rad = Math.toRadians(angleDeg)
            AdaptiveKeyShape.CalibrationSample(
                "あ", 0.0, 0.0, AdaptiveKeyShape.Cardinal.RIGHT,
                flickDxNorm = 0.6 * kotlin.math.cos(rad),
                flickDyNorm = 0.6 * kotlin.math.sin(rad),
            )
        }

    @Test
    fun directionHierarchyResidualDoesNotOvercorrect() {
        // 真のずれ+6°。旧方式は3階層合算で上限12°に張り付いていた。
        // 残差学習では合算が6°近傍に収まる。
        assertTrue(AdaptiveKeyShape.calibrate(directionSamples(6.0, 40)).accepted)
        val total = AdaptiveKeyShape.directionOffsetDeg(
            AdaptiveKeyShape.Cardinal.RIGHT, keyId = "あ",
            keyTypeName = "NORMAL",
        )
        assertTrue("total=$total", total in 4.0..7.5)
    }

    @Test
    fun directionHierarchyStillClampsAtTotalCap() {
        // 真のずれ+18°でも総量上限12°を超えない（到達可能性の砦は維持）
        assertTrue(AdaptiveKeyShape.calibrate(directionSamples(18.0, 40)).accepted)
        val total = AdaptiveKeyShape.directionOffsetDeg(
            AdaptiveKeyShape.Cardinal.RIGHT, keyId = "あ",
            keyTypeName = "NORMAL",
        )
        assertTrue("total=$total", total in 9.0..12.0)
    }

    @Test
    fun secondStageSeedingAvoidsDoubleCountingFirstStage() {
        // 1段目で+6°学習済みの状態から2段目を学び始めても、
        // フォールバック分と新規学習分の二重計上で跳ねない。
        assertTrue(AdaptiveKeyShape.calibrate(directionSamples(6.0, 40)).accepted)
        AdaptiveKeyShape.onlineLearning = true
        val rad = Math.toRadians(6.0)
        repeat(5) {
            AdaptiveKeyShape.learnFromGesture(
                "あ", 0.0, 0.0, 0.0, 0.0,
                secondDirection = AdaptiveKeyShape.Cardinal.RIGHT,
                secondFlickDxNorm = 0.6 * kotlin.math.cos(rad),
                secondFlickDyNorm = 0.6 * kotlin.math.sin(rad),
                keyTypeName = "NORMAL",
            )
        }
        AdaptiveKeyShape.applyPending()
        val second = AdaptiveKeyShape.directionOffsetDeg(
            AdaptiveKeyShape.Cardinal.RIGHT, keyId = "あ",
            stage = AdaptiveKeyShape.FlickStage.SECOND,
            keyTypeName = "NORMAL",
        )
        assertTrue("second=$second", second in 4.0..7.5)
    }

    @Test
    fun visualMorphDampsOnlineLearningAgainstClosedLoopDrift() {
        AdaptiveKeyShape.onlineLearning = true
        repeat(200) {
            AdaptiveKeyShape.learnFromGesture("あ", 0.15, 0.0, 0.0, 0.0)
        }
        AdaptiveKeyShape.applyPending()
        val plain = AdaptiveKeyShape.shapeOf("あ").centerDx

        AdaptiveKeyShape.reset()
        AdaptiveKeyShape.onlineLearning = true
        AdaptiveKeyShape.visualMorph = true
        repeat(200) {
            AdaptiveKeyShape.learnFromGesture("あ", 0.15, 0.0, 0.0, 0.0)
        }
        AdaptiveKeyShape.applyPending()
        val morphed = AdaptiveKeyShape.shapeOf("あ").centerDx
        // 変形ONでは同じ入力でも中心の移動が半分以下に抑えられる
        assertTrue("plain=$plain morphed=$morphed", morphed > 0.0)
        assertTrue("plain=$plain morphed=$morphed", morphed < plain * 0.6)
    }

    @Test
    fun inscribedAxisRectStaysInsideSlantedCell() {
        val P = AdaptiveKeyShape::Pt
        // 斜めの辺を持つ凸四角形（実機で尖って見えたセルの形）。
        val cell = listOf(P(0.0, 0.0), P(100.0, 8.0), P(92.0, 90.0), P(6.0, 100.0))
        val r = AdaptiveKeyShape.inscribedAxisRect(cell)!!
        assertTrue(r.left < r.right && r.top < r.bottom)
        // 4 隅がセルの内側（凸なので全体が内側）。
        val corners = listOf(P(r.left, r.top), P(r.right, r.top), P(r.right, r.bottom), P(r.left, r.bottom))
        for (c in corners) {
            for (i in cell.indices) {
                val p = cell[i]
                val q = cell[(i + 1) % cell.size]
                val cross = (q.x - p.x) * (c.y - p.y) - (q.y - p.y) * (c.x - p.x)
                assertTrue("corner $c edge $i cross=$cross", cross >= -1e-3)
            }
        }
        // 小さくなりすぎない（セル面積の半分以上）。
        assertTrue((r.right - r.left) * (r.bottom - r.top) > 0.5 * 90.0 * 90.0)
        // 長方形のセルはそのまま。
        val sq = AdaptiveKeyShape.inscribedAxisRect(listOf(P(0.0, 0.0), P(50.0, 0.0), P(50.0, 40.0), P(0.0, 40.0)))!!
        assertEquals(0.0, sq.left, 1e-3)
        assertEquals(50.0, sq.right, 1e-3)
        assertEquals(40.0, sq.bottom, 1e-3)
    }
}
