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
                twoStepOutputs = mapOf(
                    (AdaptiveKeyShape.Cardinal.LEFT to AdaptiveKeyShape.Cardinal.TOP) to "き",
                    // 同方向の2段目も実割り当てなら提示する
                    (AdaptiveKeyShape.Cardinal.RIGHT to AdaptiveKeyShape.Cardinal.RIGHT) to "く",
                    (AdaptiveKeyShape.Cardinal.TOP_LEFT to AdaptiveKeyShape.Cardinal.BOTTOM) to "け",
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
    fun promptsUseRealAssignmentsAndStayShort() {
        val targets = customTargets()
        val prompts = KeyShapeCalibration.promptsFor(targets)
        assertTrue(prompts.size in 12..32)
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
        // 2段階提示があり、斜め・同方向の組み合わせも候補になる
        assertTrue(prompts.any { it.isTwoStep })
        // タップ代表は空間的に散らばる（1か所に固まらない）
        val taps = prompts.filter { it.direction == AdaptiveKeyShape.Cardinal.TAP }
        assertTrue(taps.map { it.normalizedCenterX }.distinct().size >= 3)
        assertTrue(taps.map { it.normalizedCenterY }.distinct().size >= 2)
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
