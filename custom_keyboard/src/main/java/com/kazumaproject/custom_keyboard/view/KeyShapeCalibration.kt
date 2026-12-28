package com.kazumaproject.custom_keyboard.view

import kotlin.math.hypot

/**
 * キー形状キャリブレーション（セットアップ）の進行管理。
 *
 * 旧方式は固定12キー配列を別画面に描いていたため、ユーザーが自由に変えた
 * 配置・割り当てと一致せず、学習したキーIDも本番とずれていた。
 *
 * 新方式は本当のキーボード（実レイアウト）から [CalibrationTarget] を作り、
 * 実際に割り当てられている出力（タップ／1段階／2段階）を提示する。
 * 全キーを打たせるのではなく、キーボード全体に散らばった代表キーを選び、
 * [AdaptiveKeyShape] の領域モデル＋個別残差で未提示キーへ補間する。
 * 配置を変えても領域モデルは位置で効き、個別残差はレイアウト指紋で分離される。
 */
class KeyShapeCalibration(
    private val prompts: List<Prompt> = defaultPrompts(),
) {
    data class Prompt(
        val keyId: String,
        val label: String,
        /** 実際にその操作で出る文字・文字列。ポップアップに大きく出す。 */
        val outputLabel: String = label,
        /** 1段目の方向（TAP ならタップ提示）。 */
        val direction: AdaptiveKeyShape.Cardinal = AdaptiveKeyShape.Cardinal.TAP,
        /** 2段階フリックの2段目方向。null ならタップ／1段階フリック提示。 */
        val secondDirection: AdaptiveKeyShape.Cardinal? = null,
        val normalizedCenterX: Double = 0.5,
        val normalizedCenterY: Double = 0.5,
        val normalizedWidth: Double = 0.2,
        val normalizedHeight: Double = 0.2,
        val keyTypeName: String = "NORMAL",
        val legacyKeyId: String? = null,
        /** 同じ操作の繰り返しの何回目か（0始まり）と総回数。 */
        val repeatIndex: Int = 0,
        val repeatCount: Int = 1,
    ) {
        val isTwoStep: Boolean get() = secondDirection != null
    }

    /**
     * 実キーボードの1キー。座標はキーボード全体に対する正規化値、
     * 出力はユーザーの割り当てそのもの。
     */
    data class CalibrationTarget(
        val keyId: String,
        val label: String,
        val tapOutput: String = "",
        val firstOutputs: Map<AdaptiveKeyShape.Cardinal, String> = emptyMap(),
        /** 実操作の方向の組（例: 右→下）。内部スロット表記ではない。 */
        val twoStepOutputs: Map<
            Pair<AdaptiveKeyShape.Cardinal, AdaptiveKeyShape.Cardinal>, String,
            > = emptyMap(),
        val normalizedCenterX: Double = 0.5,
        val normalizedCenterY: Double = 0.5,
        val normalizedWidth: Double = 0.2,
        val normalizedHeight: Double = 0.2,
        val keyTypeName: String = "NORMAL",
        val legacyKeyId: String? = null,
        /** 実キーボード View 内のピクセル矩形（色付け表示用）。 */
        val leftPx: Int = 0,
        val topPx: Int = 0,
        val widthPx: Int = 0,
        val heightPx: Int = 0,
    ) {
        val hasOutput: Boolean
            get() = tapOutput.isNotBlank() || firstOutputs.values.any { it.isNotBlank() } ||
                twoStepOutputs.values.any { it.isNotBlank() }
    }

    private val samples = mutableListOf<AdaptiveKeyShape.CalibrationSample>()
    private var index = 0

    val total: Int get() = prompts.size
    val done: Int get() = index
    val isFinished: Boolean get() = index >= prompts.size

    fun nextPrompt(): Prompt? = prompts.getOrNull(index)

    fun record(
        dxNorm: Double,
        dyNorm: Double,
        flickDxNorm: Double = 0.0,
        flickDyNorm: Double = 0.0,
        secondFlickDxNorm: Double = 0.0,
        secondFlickDyNorm: Double = 0.0,
    ): Boolean {
        val prompt = nextPrompt() ?: return false
        samples += AdaptiveKeyShape.CalibrationSample(
            keyId = prompt.keyId,
            dxNorm = dxNorm,
            dyNorm = dyNorm,
            direction = prompt.direction,
            flickDxNorm = flickDxNorm,
            flickDyNorm = flickDyNorm,
            secondDirection = prompt.secondDirection,
            secondFlickDxNorm = secondFlickDxNorm,
            secondFlickDyNorm = secondFlickDyNorm,
            normalizedCenterX = prompt.normalizedCenterX,
            normalizedCenterY = prompt.normalizedCenterY,
            normalizedWidth = prompt.normalizedWidth,
            normalizedHeight = prompt.normalizedHeight,
            keyTypeName = prompt.keyTypeName,
            legacyKeyId = prompt.legacyKeyId,
        )
        index++
        return true
    }

    fun undo(): Boolean {
        if (index <= 0) return false
        index--
        if (samples.isNotEmpty()) samples.removeAt(samples.lastIndex)
        return true
    }

    fun reset() {
        samples.clear()
        index = 0
    }

    fun finish(): AdaptiveKeyShape.CalibrationResult =
        AdaptiveKeyShape.calibrate(samples)

    companion object {
        /**
         * 実レイアウトから提示列を作る（最大32回）。
         * - タップ: キーボード全体に散らばった代表キー（領域モデルの材料）
         * - 1段階: 実際に割り当てのある方向だけ、方向の偏りを避けて選ぶ
         * - 2段階: 実際に割り当てのある組み合わせだけ（実操作の方向で提示する）
         *
         * 選ぶキーは学習のために散らばらせるが、提示順はバラバラにしない。
         * 左上から右下へキーごとにまとめ、同じキーでは
         * タップ→1段階→2段階の順に確認する。
         *
         * 1つの操作は続けて[repetitions]回（既定3回）打ってもらう。
         * 1回だけでは中心のずれもばらつきも測れず、縮小推定でほぼ消えてしまう。
         * 基本の操作は最大12種類（タップ6・1段階3・2段階3、足りない分は他で補う）。
         */
        fun promptsFor(
            targets: List<CalibrationTarget>,
            maxPrompts: Int = 36,
            repetitions: Int = 3,
        ): List<Prompt> {
            val eligible = targets.filter { it.hasOutput }
            if (eligible.isEmpty()) return emptyList()

            fun prompt(
                target: CalibrationTarget,
                output: String,
                direction: AdaptiveKeyShape.Cardinal,
                second: AdaptiveKeyShape.Cardinal? = null,
            ) = Prompt(
                keyId = target.keyId,
                label = target.label.ifBlank { output },
                outputLabel = output,
                direction = direction,
                secondDirection = second,
                normalizedCenterX = target.normalizedCenterX,
                normalizedCenterY = target.normalizedCenterY,
                normalizedWidth = target.normalizedWidth,
                normalizedHeight = target.normalizedHeight,
                keyTypeName = target.keyTypeName,
                legacyKeyId = target.legacyKeyId,
            )

            val taps = representative(eligible.filter { it.tapOutput.isNotBlank() }, 12)
                .map { prompt(it, it.tapOutput, AdaptiveKeyShape.Cardinal.TAP) }

            data class FlickChoice(
                val target: CalibrationTarget,
                val direction: AdaptiveKeyShape.Cardinal,
                val output: String,
            )
            val flickChoices = eligible.flatMap { target ->
                target.firstOutputs.entries
                    .filter { (dir, output) ->
                        dir != AdaptiveKeyShape.Cardinal.TAP && output.isNotBlank()
                    }
                    .map { (dir, output) -> FlickChoice(target, dir, output) }
            }
            val flicks = diverseChoices(
                flickChoices, 8,
                targetOf = { it.target }, directionOf = { it.direction },
            ).map { prompt(it.target, it.output, it.direction) }

            data class TwoStepChoice(
                val target: CalibrationTarget,
                val first: AdaptiveKeyShape.Cardinal,
                val second: AdaptiveKeyShape.Cardinal,
                val output: String,
            )
            val twoStepChoices = eligible.flatMap { target ->
                target.twoStepOutputs.entries
                    .filter { (dirs, output) ->
                        dirs.first != AdaptiveKeyShape.Cardinal.TAP &&
                            dirs.second != AdaptiveKeyShape.Cardinal.TAP &&
                            output.isNotBlank()
                    }
                    .map { (dirs, output) ->
                        TwoStepChoice(target, dirs.first, dirs.second, output)
                    }
            }
            val twoSteps = diverseChoices(
                twoStepChoices, 8,
                targetOf = { it.target }, directionOf = { it.first },
            ).map { prompt(it.target, it.output, it.first, it.second) }

            // 基本12種類: タップ6・1段階3・2段階3。割り当てが無い種類は
            // 残りの候補で補い、全体の回数は繰り返しで確保する。
            val base = mutableListOf<Prompt>()
            base += taps.take(6)
            base += flicks.take(3)
            base += twoSteps.take(3)
            val rest = taps.drop(6) + flicks.drop(3) + twoSteps.drop(3)
            for (candidate in rest) {
                if (base.size >= 12) break
                if (candidate !in base) base += candidate
            }
            if (base.isEmpty()) return emptyList()
            // キーが少ないレイアウトでは繰り返しを増やして材料（12サンプル以上）を確保する。
            var reps = repetitions.coerceAtLeast(1)
            while (base.size * reps < 24 && reps < 6) reps++
            val sorted = sortForDisplay(base)
            return sorted.flatMap { prompt ->
                (0 until reps).map { repeat ->
                    prompt.copy(repeatIndex = repeat, repeatCount = reps)
                }
            }.take(maxPrompts.coerceAtLeast(1))
        }

        /** 合否の理由。フィードバック文の出し分けに使う。 */
        enum class GestureReject {
            NONE, TOO_SMALL, WRONG_DIRECTION, FIRST_DIRECTION, SECOND_DIRECTION, TAP_MOVED,
        }

        data class GestureVerdict(
            val accepted: Boolean,
            val reject: GestureReject,
            val flickDxNorm: Double = 0.0,
            val flickDyNorm: Double = 0.0,
            val secondDxNorm: Double = 0.0,
            val secondDyNorm: Double = 0.0,
        )

        /**
         * 提示に対する実際の指の経路の合否。
         *
         * [points] は押した点を原点、キー寸法で正規化した経路（DOWN→MOVE…→UP）。
         * 本番判定（主軸4方向、境界は45°）より狭くしないこと。以前は8方向の
         * 最近傍で判定していたため、右フリックは±17.5°しか通らず、
         * 「やってるのに怒られて何回もやる」状態だった。
         * ここでは提示方向との角度差（主軸42°・斜め35°まで）と移動量だけを見る。
         * 2段階は1段目方向への射影が最大の8割に達した最早点を曲がり角とする
         * （MOVEの間隔が粗くても、曲がった後の移動を2段目として拾える）。
         */
        fun analyzeGesture(prompt: Prompt, points: List<AdaptiveKeyShape.Pt>): GestureVerdict {
            if (points.isEmpty()) {
                return GestureVerdict(false, GestureReject.TOO_SMALL)
            }
            val end = points.last()
            fun angleDiffDeg(dx: Double, dy: Double, dir: AdaptiveKeyShape.Cardinal): Double {
                val angle = Math.toDegrees(kotlin.math.atan2(dy, dx))
                var diff = angle - AdaptiveKeyShape.baseAngleDeg(dir)
                while (diff > 180) diff -= 360
                while (diff < -180) diff += 360
                return kotlin.math.abs(diff)
            }
            fun tolerance(dir: AdaptiveKeyShape.Cardinal): Double =
                if (dir in AdaptiveKeyShape.CARDINAL_DIRECTIONS) 42.0 else 35.0
            fun checkLeg(
                dx: Double, dy: Double, dir: AdaptiveKeyShape.Cardinal, minLength: Double,
            ): GestureReject = when {
                hypot(dx, dy) < minLength -> GestureReject.TOO_SMALL
                angleDiffDeg(dx, dy, dir) > tolerance(dir) -> GestureReject.WRONG_DIRECTION
                else -> GestureReject.NONE
            }

            if (prompt.direction == AdaptiveKeyShape.Cardinal.TAP) {
                val maxMove = points.maxOf { hypot(it.x, it.y) }
                return if (hypot(end.x, end.y) < 0.4 && maxMove < 0.65) {
                    GestureVerdict(true, GestureReject.NONE)
                } else {
                    GestureVerdict(false, GestureReject.TAP_MOVED)
                }
            }
            val second = prompt.secondDirection
            if (second == null) {
                val reject = checkLeg(end.x, end.y, prompt.direction, 0.18)
                return GestureVerdict(
                    reject == GestureReject.NONE, reject, end.x, end.y,
                )
            }
            val firstAngle = Math.toRadians(AdaptiveKeyShape.baseAngleDeg(prompt.direction))
            val ux = kotlin.math.cos(firstAngle)
            val uy = kotlin.math.sin(firstAngle)
            val projections = points.map { it.x * ux + it.y * uy }
            val maxProjection = projections.max()
            val cornerIndex = projections.indexOfFirst { it >= maxProjection * 0.8 }
                .takeIf { it >= 0 } ?: points.lastIndex
            val corner = points[cornerIndex]
            // 1段目方向へほとんど進んでいない場合、曲がり角は原点になり
            // 「小さすぎ」になってしまう。大きく別方向へ動いたなら方向違い。
            val firstReject = if (maxProjection < 0.18 &&
                hypot(end.x, end.y) >= 0.18 &&
                angleDiffDeg(end.x, end.y, prompt.direction) > tolerance(prompt.direction)
            ) {
                GestureReject.WRONG_DIRECTION
            } else {
                checkLeg(corner.x, corner.y, prompt.direction, 0.18)
            }
            if (firstReject != GestureReject.NONE) {
                return GestureVerdict(
                    false,
                    if (firstReject == GestureReject.TOO_SMALL) {
                        GestureReject.TOO_SMALL
                    } else {
                        GestureReject.FIRST_DIRECTION
                    },
                    corner.x, corner.y, end.x - corner.x, end.y - corner.y,
                )
            }
            val secondDx = end.x - corner.x
            val secondDy = end.y - corner.y
            val secondReject = checkLeg(secondDx, secondDy, second, 0.15)
            return GestureVerdict(
                secondReject == GestureReject.NONE,
                when (secondReject) {
                    GestureReject.NONE -> GestureReject.NONE
                    GestureReject.TOO_SMALL -> GestureReject.TOO_SMALL
                    else -> GestureReject.SECOND_DIRECTION
                },
                corner.x, corner.y, secondDx, secondDy,
            )
        }

        /**
         * 提示順を目で追える形にする: 行ごとに左→右、同じキーは連続させ、
         * キー内はタップ→1段階→2段階、方向は時計回り。
         * 選択（散らばり・方向の多様性）自体は変えない。
         */
        private fun sortForDisplay(prompts: List<Prompt>): List<Prompt> {
            if (prompts.size <= 1) return prompts
            val rowOf = IntArray(prompts.size)
            var row = 0
            var anchorY: Double? = null
            var anchorHeight = 0.0
            for ((index, prompt) in prompts.withIndex()
                .sortedBy { it.value.normalizedCenterY }) {
                val anchor = anchorY
                if (anchor == null) {
                    anchorY = prompt.normalizedCenterY
                    anchorHeight = prompt.normalizedHeight
                } else if (prompt.normalizedCenterY - anchor >
                    maxOf(0.04, minOf(anchorHeight, prompt.normalizedHeight) * 0.6)
                ) {
                    row++
                    anchorY = prompt.normalizedCenterY
                    anchorHeight = prompt.normalizedHeight
                }
                rowOf[index] = row
            }
            fun kindOrder(prompt: Prompt): Int = when {
                prompt.isTwoStep -> 2
                prompt.direction == AdaptiveKeyShape.Cardinal.TAP -> 0
                else -> 1
            }
            fun directionOrder(dir: AdaptiveKeyShape.Cardinal?): Int = when (dir) {
                AdaptiveKeyShape.Cardinal.TOP -> 0
                AdaptiveKeyShape.Cardinal.TOP_RIGHT -> 1
                AdaptiveKeyShape.Cardinal.RIGHT -> 2
                AdaptiveKeyShape.Cardinal.BOTTOM_RIGHT -> 3
                AdaptiveKeyShape.Cardinal.BOTTOM -> 4
                AdaptiveKeyShape.Cardinal.BOTTOM_LEFT -> 5
                AdaptiveKeyShape.Cardinal.LEFT -> 6
                AdaptiveKeyShape.Cardinal.TOP_LEFT -> 7
                else -> 8
            }
            return prompts.withIndex().sortedWith(
                compareBy(
                    { rowOf[it.index] },
                    { it.value.normalizedCenterX },
                    { it.value.normalizedCenterY },
                    { kindOrder(it.value) },
                    { directionOrder(it.value.direction) },
                    { directionOrder(it.value.secondDirection) },
                ),
            ).map { it.value }
        }

        /** 空間的に散らばる代表キーを farthest-point sampling で選ぶ。 */
        private fun representative(
            targets: List<CalibrationTarget>,
            max: Int,
        ): List<CalibrationTarget> {
            if (targets.size <= max) return targets
            val selected = mutableListOf(
                targets.minByOrNull {
                    hypot(it.normalizedCenterX - 0.5, it.normalizedCenterY - 0.5)
                } ?: return emptyList(),
            )
            while (selected.size < max) {
                val next = targets.filter { it !in selected }.maxByOrNull { candidate ->
                    selected.minOf {
                        hypot(
                            candidate.normalizedCenterX - it.normalizedCenterX,
                            candidate.normalizedCenterY - it.normalizedCenterY,
                        )
                    }
                } ?: break
                selected += next
            }
            // 提示順は左上→右下にそろえて目で追いやすくする。
            return selected.sortedWith(
                compareBy({ it.normalizedCenterY }, { it.normalizedCenterX }),
            )
        }

        /** 位置の散らばりと方向の多様性を両方見て選ぶ。 */
        private fun <T> diverseChoices(
            choices: List<T>,
            max: Int,
            targetOf: (T) -> CalibrationTarget,
            directionOf: (T) -> AdaptiveKeyShape.Cardinal,
        ): List<T> {
            if (choices.isEmpty()) return emptyList()
            val selected = mutableListOf<T>()
            val remaining = choices.toMutableList()
            while (selected.size < max && remaining.isNotEmpty()) {
                val next = remaining.maxByOrNull { candidate ->
                    val target = targetOf(candidate)
                    val spatial = if (selected.isEmpty()) {
                        1.0 - hypot(target.normalizedCenterX - 0.5, target.normalizedCenterY - 0.5)
                    } else {
                        selected.minOf {
                            val other = targetOf(it)
                            hypot(
                                target.normalizedCenterX - other.normalizedCenterX,
                                target.normalizedCenterY - other.normalizedCenterY,
                            )
                        }
                    }
                    val directionBonus =
                        if (selected.none { directionOf(it) == directionOf(candidate) }) 0.35 else 0.0
                    val sameKeyPenalty =
                        selected.count { targetOf(it).keyId == target.keyId } * 0.25
                    spatial + directionBonus - sameKeyPenalty
                } ?: break
                selected += next
                remaining.remove(next)
            }
            return selected
        }

        /** 実レイアウトが取れないときのフォールバック（旧・固定12キー）。 */
        fun defaultPrompts(): List<Prompt> {
            val keys = listOf(
                "あ", "か", "さ", "た", "な", "は",
                "ま", "や", "ら", "小", "わ", "、",
            )
            val targets = keys.mapIndexed { index, label ->
                CalibrationTarget(
                    keyId = label,
                    label = label,
                    tapOutput = label,
                    normalizedCenterX = (index % 3 + 0.5) / 3.0,
                    normalizedCenterY = (index / 3 + 0.5) / 4.0,
                    normalizedWidth = 1.0 / 3.0,
                    normalizedHeight = 0.25,
                    keyTypeName = "TWO_STEP_FLICK",
                    legacyKeyId = label,
                )
            }
            return promptsFor(targets)
        }
    }
}
