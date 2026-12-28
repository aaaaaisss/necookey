package com.kazumaproject.custom_keyboard.view

/**
 * キー形状キャリブレーション（セットアップ）の進行管理。
 *
 * 提示されたキー（とフリック方向）を順に打ってもらい、実際の打鍵位置との
 * ずれから [AdaptiveKeyShape.calibrate] で判定形状を決める。
 * UI 側は [nextPrompt] を表示し、打鍵を [record] へ渡すだけ。
 * 既定では何も始まらない（設定から明示的に開始する）。
 */
class KeyShapeCalibration(
    private val prompts: List<Prompt> = defaultPrompts(),
) {
    data class Prompt(
        val keyId: String,
        val label: String,
        /** 1段目の方向（TAP ならタップ提示）。 */
        val direction: AdaptiveKeyShape.Cardinal = AdaptiveKeyShape.Cardinal.TAP,
        /** 2段階フリックの2段目方向。null ならタップ／1段階フリック提示。 */
        val secondDirection: AdaptiveKeyShape.Cardinal? = null,
    ) {
        val isTwoStep: Boolean get() = secondDirection != null
    }

    private val samples = mutableListOf<AdaptiveKeyShape.CalibrationSample>()
    private var index = 0

    val total: Int get() = prompts.size
    val done: Int get() = index
    val isFinished: Boolean get() = index >= prompts.size

    fun nextPrompt(): Prompt? = prompts.getOrNull(index)

    /**
     * 提示キーに対する打鍵を記録する。座標はキー中心基準・キー寸法で正規化済み。
     * 2段階提示では [flickDxNorm] が1段目（開始点→中間点）、
     * [secondFlickDxNorm] が2段目（中間点→終了点）の移動量。
     */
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
        )
        index++
        return true
    }

    /** 直前の試行を取り消して1つ戻る（押し間違いのやり直し用）。 */
    fun undo(): Boolean {
        if (index <= 0) return false
        index--
        if (samples.isNotEmpty()) samples.removeAt(samples.lastIndex)
        return true
    }

    /** 最初からやり直す。記録済みの試行はすべて捨てる。 */
    fun reset() {
        samples.clear()
        index = 0
    }

    /** 全試行が終わったら採用ゲート付きで取り込む。 */
    fun finish(): AdaptiveKeyShape.CalibrationResult =
        AdaptiveKeyShape.calibrate(samples)

    companion object {
        /**
         * 既定の提示列（計64回）:
         * - 12キーのタップ各2回（24）
         * - 代表4キーの1段階フリック4方向（16）
         * - 全12キーの2段階フリック各2回（24）。各キーに2段階フリックが
         *   ある前提で、1段目→2段目の向きの組み合わせを回して提示する。
         *   2段目は1段目と同方向にしない（同方向は「そのまま離す」と
         *   区別がつかず、角度の教師にならないため）。
         * keyId はレイアウト側の keyId と一致させる前提で、UI が実キーへ対応付ける。
         */
        fun defaultPrompts(): List<Prompt> {
            val keys = listOf(
                "あ" to "あ", "か" to "か", "さ" to "さ",
                "た" to "た", "な" to "な", "は" to "は",
                "ま" to "ま", "や" to "や", "ら" to "ら",
                "小" to "小", "わ" to "わ", "、" to "、",
            )
            val dirs = listOf(
                AdaptiveKeyShape.Cardinal.LEFT, AdaptiveKeyShape.Cardinal.TOP,
                AdaptiveKeyShape.Cardinal.RIGHT, AdaptiveKeyShape.Cardinal.BOTTOM,
            )
            val taps = (0 until 2).flatMap { keys.map { (id, label) -> Prompt(id, label) } }
            val flicks = listOf("あ", "か", "さ", "た").flatMap { id ->
                dirs.map { dir -> Prompt(id, id, dir) }
            }
            // 1周目は時計回りに曲がる組み合わせ、2周目は反時計回り。
            val twoStep = (0 until 2).flatMap { round ->
                keys.mapIndexed { index, (id, label) ->
                    val first = dirs[(index + round) % dirs.size]
                    val second = if (round == 0) {
                        dirs[(index + round + 1) % dirs.size]
                    } else {
                        dirs[(index + round + dirs.size - 1) % dirs.size]
                    }
                    Prompt(id, label, first, second)
                }
            }
            return taps + flicks + twoStep
        }
    }
}
