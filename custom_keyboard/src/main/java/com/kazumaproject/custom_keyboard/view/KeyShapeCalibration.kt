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
        val direction: AdaptiveKeyShape.Cardinal = AdaptiveKeyShape.Cardinal.TAP,
    )

    private val samples = mutableListOf<AdaptiveKeyShape.CalibrationSample>()
    private var index = 0

    val total: Int get() = prompts.size
    val done: Int get() = index
    val isFinished: Boolean get() = index >= prompts.size

    fun nextPrompt(): Prompt? = prompts.getOrNull(index)

    /** 提示キーに対する打鍵を記録する。座標はキー中心基準・キー寸法で正規化済み。 */
    fun record(
        dxNorm: Double,
        dyNorm: Double,
        flickDxNorm: Double = 0.0,
        flickDyNorm: Double = 0.0,
    ): Boolean {
        val prompt = nextPrompt() ?: return false
        samples += AdaptiveKeyShape.CalibrationSample(
            keyId = prompt.keyId,
            dxNorm = dxNorm,
            dyNorm = dyNorm,
            direction = prompt.direction,
            flickDxNorm = flickDxNorm,
            flickDyNorm = flickDyNorm,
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
         * 既定の提示列: 12キーのタップ各2回＋代表キーの4方向フリック。
         * keyId はレイアウト側の keyId と一致させる前提で、UI が実キーへ対応付ける。
         */
        fun defaultPrompts(): List<Prompt> {
            val keys = listOf(
                "あ" to "あ", "か" to "か", "さ" to "さ",
                "た" to "た", "な" to "な", "は" to "は",
                "ま" to "ま", "や" to "や", "ら" to "ら",
                "小" to "小", "わ" to "わ", "、" to "、",
            )
            val taps = (0 until 2).flatMap { keys.map { (id, label) -> Prompt(id, label) } }
            val flicks = listOf("あ", "か", "さ", "た").flatMap { id ->
                listOf(
                    AdaptiveKeyShape.Cardinal.LEFT, AdaptiveKeyShape.Cardinal.TOP,
                    AdaptiveKeyShape.Cardinal.RIGHT, AdaptiveKeyShape.Cardinal.BOTTOM,
                ).map { dir -> Prompt(id, id, dir) }
            }
            return taps + flicks
        }
    }
}
