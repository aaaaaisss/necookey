package com.kazumaproject.custom_keyboard.view

import kotlin.math.atan2
import kotlin.math.hypot

/**
 * 打鍵証拠の記録口（2026-12-28、既定オフ）。
 *
 * 適応キー形状・フリック角度補正の材料として、キー中心からの正規化オフセットと
 * フリックベクトル（角度・距離）を集計だけ残す。入力文字列・順序・時刻は残さない。
 * キーごとの集計は keyId 単位の平均と件数だけで、打鍵列は再構成できない。
 * 読みは1つに決まる前提（複数読みの補正候補は作らない）で、将来の判定補正に使う。
 */
object KeystrokeEvidenceRecorder {
    @Volatile
    @JvmStatic
    var enabled: Boolean = false

    class KeyAgg {
        var n: Int = 0
        var sumDx: Double = 0.0
        var sumDy: Double = 0.0
        var sumDist: Double = 0.0
    }

    private val lock = Any()
    private val perKey = HashMap<String, KeyAgg>()
    private var gestures = 0
    private var taps = 0
    private var flicks = 0
    private var edgeTouches = 0 // 中心から正規化距離 > 0.4（境界寄り）
    private val angleBuckets = IntArray(8) // フリック角度 45度刻み
    private val distBuckets = IntArray(4) // 正規化距離 <0.25/<0.5/<1.0/以上
    private var durationSumMs = 0L

    fun reset() = synchronized(lock) {
        perKey.clear(); gestures = 0; taps = 0; flicks = 0; edgeTouches = 0
        angleBuckets.fill(0); distBuckets.fill(0); durationSumMs = 0
    }

    /**
     * 1ジェスチャを記録する。座標はキー中心基準・キー寸法で正規化済み
     * （dx/dy は -0.5..0.5 がキー内、flickDx/flickDy はキー幅単位）。
     */
    fun record(
        keyId: String?,
        dxNorm: Float,
        dyNorm: Float,
        flickDxNorm: Float,
        flickDyNorm: Float,
        durationMs: Long,
    ) {
        if (!enabled) return
        synchronized(lock) {
            gestures++
            durationSumMs += durationMs.coerceAtLeast(0)
            val centerDist = hypot(dxNorm.toDouble(), dyNorm.toDouble())
            if (centerDist > 0.4) edgeTouches++
            val flickDist = hypot(flickDxNorm.toDouble(), flickDyNorm.toDouble())
            if (flickDist < 0.25) {
                taps++
            } else {
                flicks++
                val deg = (Math.toDegrees(atan2(-flickDyNorm.toDouble(), flickDxNorm.toDouble())) + 360) % 360
                angleBuckets[(deg / 45).toInt().coerceIn(0, 7)]++
            }
            distBuckets[when {
                flickDist < 0.25 -> 0
                flickDist < 0.5 -> 1
                flickDist < 1.0 -> 2
                else -> 3
            }]++
            if (!keyId.isNullOrEmpty()) {
                val a = perKey.getOrPut(keyId) { KeyAgg() }
                a.n++; a.sumDx += dxNorm; a.sumDy += dyNorm; a.sumDist += centerDist
            }
        }
    }

    /** 集計だけを返す（文字列・順序・時刻なし）。 */
    fun summary(): String = synchronized(lock) {
        val sb = StringBuilder()
        sb.appendLine("keystroke evidence (aggregates only, no text/order/time)")
        sb.appendLine(
            "gestures=$gestures taps=$taps flicks=$flicks edge_rate=" +
                if (gestures == 0) "n/a" else "%.3f".format(edgeTouches.toDouble() / gestures) +
                " avg_duration_ms=" + if (gestures == 0) "n/a" else (durationSumMs / gestures).toString()
        )
        sb.appendLine("flick_angle_buckets=${angleBuckets.joinToString(",")}")
        sb.appendLine("flick_dist_buckets=${distBuckets.joinToString(",")}")
        // キー別は件数の多い順に上限20件（平均オフセットだけ）
        for ((id, a) in perKey.entries.sortedByDescending { it.value.n }.take(20)) {
            sb.appendLine(
                "key[$id]: n=${a.n} mean_dx=${"%.3f".format(a.sumDx / a.n)} " +
                    "mean_dy=${"%.3f".format(a.sumDy / a.n)} mean_dist=${"%.3f".format(a.sumDist / a.n)}"
            )
        }
        sb.toString().trimEnd()
    }
}
