package com.kazumaproject.custom_keyboard.view

import com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Cardinal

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

    /** ユーザーが自由に配置・割り当てしたキーボードを模した対象。 */
    private fun customTargets(): List<KeyShapeCalibration.CalibrationTarget> {
        val labels = listOf("あ", "か", "さ", "た", "な", "は", "ま", "や", "ら", "わ", "記号", "英字")
        return labels.mapIndexed { i, label ->
            val col = i % 4
            val row = i / 4
            KeyShapeCalibration.CalibrationTarget(
                keyId = "layout1:item$i",
                label = label,
                tapOutput = label,
                firstOutputs = mapOf(
                    AdaptiveKeyShape.Cardinal.LEFT to "い",
                    AdaptiveKeyShape.Cardinal.TOP to "う",
                    AdaptiveKeyShape.Cardinal.RIGHT to "え",
                    AdaptiveKeyShape.Cardinal.BOTTOM to "お",
                ),
                // 実操作の方向（内部スロットではない）。右→下で「ぜ」の型。
                twoStepOutputs = mapOf(
                    (AdaptiveKeyShape.Cardinal.LEFT to AdaptiveKeyShape.Cardinal.TOP) to "き",
                    (AdaptiveKeyShape.Cardinal.RIGHT to AdaptiveKeyShape.Cardinal.BOTTOM) to "ぜ",
                    (AdaptiveKeyShape.Cardinal.TOP to AdaptiveKeyShape.Cardinal.RIGHT) to "け",
                ),
                normalizedCenterX = 0.125 + col * 0.25,
                normalizedCenterY = 0.17 + row * 0.33,
                normalizedWidth = 0.25,
                normalizedHeight = 0.33,
                keyTypeName = "TWO_STEP_FLICK",
                leftPx = col * 100,
                topPx = row * 100,
                widthPx = 100,
                heightPx = 100,
            )
        } + KeyShapeCalibration.CalibrationTarget(
            // 出力のない機能キーは対象にならない
            keyId = "layout1:delete",
            label = "Del",
            tapOutput = "",
            normalizedCenterX = 0.9,
            normalizedCenterY = 0.9,
        )
    }

    @Test
    fun promptsRepeatEachOperationThreeTimes() {
        val prompts = KeyShapeCalibration.promptsFor(customTargets())
        // 基本12種類 × 3回連続
        assertEquals(36, prompts.size)
        for (chunk in prompts.chunked(3)) {
            assertEquals(3, chunk.size)
            assertTrue(chunk.all {
                it.keyId == chunk[0].keyId &&
                    it.direction == chunk[0].direction &&
                    it.secondDirection == chunk[0].secondDirection &&
                    it.outputLabel == chunk[0].outputLabel &&
                    it.repeatCount == 3
            })
            assertEquals(listOf(0, 1, 2), chunk.map { it.repeatIndex })
        }
    }

    @Test
    fun promptsUseRealAssignmentsAndStayShort() {
        val targets = customTargets()
        val prompts = KeyShapeCalibration.promptsFor(targets)
        assertTrue(prompts.size in 12..36)
        val byId = targets.associateBy { it.keyId }
        // 出力のないキーは提示しない
        assertTrue(prompts.none { it.keyId == "layout1:delete" })
        // 提示する出力は実割り当てそのもの
        for (prompt in prompts) {
            val target = byId.getValue(prompt.keyId)
            val expected = when {
                prompt.secondDirection != null ->
                    target.twoStepOutputs[prompt.direction to prompt.secondDirection]
                prompt.direction == AdaptiveKeyShape.Cardinal.TAP -> target.tapOutput
                else -> target.firstOutputs[prompt.direction]
            }
            assertEquals(expected, prompt.outputLabel)
            assertEquals(target.label, prompt.label)
        }
        // 2段階提示は実操作の方向（右→下）で、斜めスロット表記にならない
        assertTrue(prompts.any { it.isTwoStep })
        assertTrue(
            prompts.filter { it.isTwoStep }.all {
                it.secondDirection in AdaptiveKeyShape.CARDINAL_DIRECTIONS
            },
        )
        // タップ代表は空間的に散らばる（1か所に固まらない）
        val taps = prompts.filter { it.direction == AdaptiveKeyShape.Cardinal.TAP }
        assertTrue(taps.map { it.normalizedCenterX }.distinct().size >= 3)
        assertTrue(taps.map { it.normalizedCenterY }.distinct().size >= 2)
    }

    @Test
    fun twoStepSlotDecodesToActualGesture() {
        // 右フリック→下フリック（内部スロットは RIGHT + BOTTOM_RIGHT）
        assertEquals(Cardinal.BOTTOM, AdaptiveKeyShape.actualSecondDirection(Cardinal.RIGHT, Cardinal.BOTTOM_RIGHT))
        assertEquals(Cardinal.TOP, AdaptiveKeyShape.actualSecondDirection(Cardinal.RIGHT, Cardinal.TOP_RIGHT))
        assertEquals(Cardinal.BOTTOM, AdaptiveKeyShape.actualSecondDirection(Cardinal.LEFT, Cardinal.BOTTOM_LEFT))
        assertEquals(Cardinal.TOP, AdaptiveKeyShape.actualSecondDirection(Cardinal.LEFT, Cardinal.TOP_LEFT))
        assertEquals(Cardinal.RIGHT, AdaptiveKeyShape.actualSecondDirection(Cardinal.TOP, Cardinal.TOP_RIGHT))
        assertEquals(Cardinal.LEFT, AdaptiveKeyShape.actualSecondDirection(Cardinal.TOP, Cardinal.TOP_LEFT))
        assertEquals(Cardinal.RIGHT, AdaptiveKeyShape.actualSecondDirection(Cardinal.BOTTOM, Cardinal.BOTTOM_RIGHT))
        assertEquals(Cardinal.LEFT, AdaptiveKeyShape.actualSecondDirection(Cardinal.BOTTOM, Cardinal.BOTTOM_LEFT))
        // 同方向は曲げていないので1段階フリック
        assertEquals(null, AdaptiveKeyShape.actualSecondDirection(Cardinal.RIGHT, Cardinal.RIGHT))
        assertEquals(null, AdaptiveKeyShape.actualSecondDirection(Cardinal.BOTTOM_RIGHT, Cardinal.BOTTOM_RIGHT))
    }

    @Test
    fun promptsAreGroupedByKeyInReadingOrder() {
        val prompts = KeyShapeCalibration.promptsFor(customTargets())
        // 同じキーは連続する（バラバラに飛ばない）
        val seen = mutableSetOf<String>()
        var previousKey: String? = null
        for (prompt in prompts) {
            if (prompt.keyId != previousKey) {
                assertFalse("key revisited: ${prompt.keyId}", prompt.keyId in seen)
                seen += prompt.keyId
                previousKey = prompt.keyId
            }
        }
        // キーの初出順は左上→右下（行優先）
        val firstOccurrence = prompts.distinctBy { it.keyId }
        val positions = firstOccurrence.map {
            (it.normalizedCenterY * 10).toInt() to it.normalizedCenterX
        }
        assertEquals(positions.sortedWith(compareBy({ it.first }, { it.second })), positions)
        // 同じキー内はタップ→1段階→2段階
        for ((_, keyPrompts) in prompts.groupBy { it.keyId }) {
            val kinds = keyPrompts.map {
                when {
                    it.isTwoStep -> 2
                    it.direction == AdaptiveKeyShape.Cardinal.TAP -> 0
                    else -> 1
                }
            }
            assertEquals(kinds.sorted(), kinds)
        }
    }

    @Test
    fun undoAndReset() {
        val c = KeyShapeCalibration(KeyShapeCalibration.promptsFor(customTargets()))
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

    private fun prompt(
        direction: Cardinal,
        second: Cardinal? = null,
    ) = KeyShapeCalibration.Prompt(
        keyId = "k", label = "あ", outputLabel = "い",
        direction = direction, secondDirection = second,
    )

    private fun path(vararg points: Pair<Double, Double>) =
        points.map { AdaptiveKeyShape.Pt(it.first, it.second) }

    @Test
    fun analyzeGestureAcceptsProductionLikeFlicks() {
        // 右へ少し下がりながら（約20°）: 本番では右フリック。旧・8方向最近傍では落ちていた。
        val right = KeyShapeCalibration.analyzeGesture(
            prompt(Cardinal.RIGHT), path(0.0 to 0.0, 0.3 to 0.11, 0.55 to 0.2),
        )
        assertTrue(right.accepted)
        // 上へ少し右へ寄りながら（約25°）
        assertTrue(
            KeyShapeCalibration.analyzeGesture(
                prompt(Cardinal.TOP), path(0.0 to 0.0, 0.12 to -0.3, 0.22 to -0.5),
            ).accepted,
        )
        // 逆方向・小さすぎは落ちる
        assertEquals(
            KeyShapeCalibration.GestureReject.WRONG_DIRECTION,
            KeyShapeCalibration.analyzeGesture(
                prompt(Cardinal.RIGHT), path(0.0 to 0.0, -0.5 to 0.0),
            ).reject,
        )
        assertEquals(
            KeyShapeCalibration.GestureReject.TOO_SMALL,
            KeyShapeCalibration.analyzeGesture(
                prompt(Cardinal.RIGHT), path(0.0 to 0.0, 0.08 to 0.0),
            ).reject,
        )
        // タップは多少動いてもよい、フリックしたら落ちる
        assertTrue(
            KeyShapeCalibration.analyzeGesture(
                prompt(Cardinal.TAP), path(0.0 to 0.0, 0.1 to 0.05, 0.08 to 0.02),
            ).accepted,
        )
        assertEquals(
            KeyShapeCalibration.GestureReject.TAP_MOVED,
            KeyShapeCalibration.analyzeGesture(
                prompt(Cardinal.TAP), path(0.0 to 0.0, 0.55 to 0.0),
            ).reject,
        )
    }

    @Test
    fun analyzeGestureTwoStepFindsCornerFromPath() {
        // 右→下。MOVEが粗く、曲がり角の点が無くても2段目を拾う。
        val verdict = KeyShapeCalibration.analyzeGesture(
            prompt(Cardinal.RIGHT, Cardinal.BOTTOM),
            path(0.0 to 0.0, 0.45 to 0.05, 0.5 to 0.45),
        )
        assertTrue(verdict.accepted)
        assertTrue(verdict.secondDyNorm > 0.2)
        // 2段目が逆（右→上）なら2段目の理由で落ちる
        assertEquals(
            KeyShapeCalibration.GestureReject.SECOND_DIRECTION,
            KeyShapeCalibration.analyzeGesture(
                prompt(Cardinal.RIGHT, Cardinal.BOTTOM),
                path(0.0 to 0.0, 0.45 to 0.0, 0.5 to -0.45),
            ).reject,
        )
        // 1段目が逆なら1段目の理由で落ちる
        assertEquals(
            KeyShapeCalibration.GestureReject.FIRST_DIRECTION,
            KeyShapeCalibration.analyzeGesture(
                prompt(Cardinal.RIGHT, Cardinal.BOTTOM),
                path(0.0 to 0.0, -0.45 to 0.0, -0.5 to 0.45),
            ).reject,
        )
    }

    private fun vector(dir: AdaptiveKeyShape.Cardinal?): Pair<Double, Double> = when (dir) {
        null, AdaptiveKeyShape.Cardinal.TAP -> 0.0 to 0.0
        AdaptiveKeyShape.Cardinal.LEFT -> -0.5 to 0.0
        AdaptiveKeyShape.Cardinal.TOP -> 0.0 to -0.5
        AdaptiveKeyShape.Cardinal.RIGHT -> 0.5 to 0.0
        AdaptiveKeyShape.Cardinal.BOTTOM -> 0.0 to 0.5
        AdaptiveKeyShape.Cardinal.TOP_LEFT -> -0.35 to -0.35
        AdaptiveKeyShape.Cardinal.TOP_RIGHT -> 0.35 to -0.35
        AdaptiveKeyShape.Cardinal.BOTTOM_LEFT -> -0.35 to 0.35
        AdaptiveKeyShape.Cardinal.BOTTOM_RIGHT -> 0.35 to 0.35
    }

    @Test
    fun fullRunIsAccepted() {
        val c = KeyShapeCalibration(KeyShapeCalibration.promptsFor(customTargets()))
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
        // 領域モデルが学ばれている（配置変更後も位置で効く）
        assertFalse(AdaptiveKeyShape.summary().contains("regional_samples=0"))
    }
}
