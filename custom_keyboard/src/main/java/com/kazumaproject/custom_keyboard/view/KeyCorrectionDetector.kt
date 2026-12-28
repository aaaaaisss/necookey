package com.kazumaproject.custom_keyboard.view

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * 「入力ミスを直した」瞬間をキー形状学習の強い教師にするための判定。
 *
 * ユーザー指摘: 修正したときこそヒント。問題はどう判定するか。
 *
 * 強い教師にできるのは、修正が「キー／フリック方向の判定ミス」を示す場合だけ。
 * 変換候補の選び直しや確定後の打ち直し（同じ読みで表記を変える）は
 * 読み自体は意図どおりなので、キー形状の教師にはしない（変換学習の仕事）。
 *
 * 採用する型は1つだけ:
 *   かなキー打鍵 → すぐ Backspace 1回 → すぐ隣キー（または同キーの別方向）で打ち直し
 *
 * 誤検出で壊さないための条件（全部満たしたときだけ教師にする）:
 * - 時間: 打鍵→削除 1.5秒以内、削除→打ち直し 2.5秒以内（考え直し・文章の推敲を除く）
 * - 削除は短いタップ1回だけ。長押し削除・削除フリック・複数回削除は除く
 * - 間に他のキー操作（確定・変換・カーソル等）が入ったら除く
 * - 打ち直し先は隣キー（中心間距離 1.6キー以内）か同キーの別方向だけ。
 *   遠いキーへの打ち直しは意図の変更とみなして除く
 * - 境界の証拠: 元のタッチが打ち直し先の方向へ寄っていた（中心付近の打鍵は
 *   形状の問題ではないので除く）。同キー方向違いでは、元のフリックが
 *   方向境界の近くか、短いフリックだった場合だけ
 * - 同じキー・同じ方向の打ち直しは除く（二度打ち・意図した繰り返しと区別できない）
 *
 * 教師の内容: 「本当は打ち直し先のキーを狙っていたのに、元のタッチ位置が
 * 別キーに判定された」。打ち直し先キーの中心を元のタッチ位置へ寄せる材料になる。
 * 文字列・読みは保持しない（キーIDと座標と時刻だけ、判定後は捨てる）。
 */
class KeyCorrectionDetector {

    /** キーボード上の1ジェスチャ。座標はキー寸法で正規化した絶対座標。 */
    data class Gesture(
        val keyId: String?,
        val isKanaKey: Boolean,
        val isDeleteKey: Boolean,
        val centerX: Double,
        val centerY: Double,
        val touchX: Double,
        val touchY: Double,
        val flickDx: Double,
        val flickDy: Double,
        val durationMs: Long,
        val upTimeMs: Long,
        val normalizedCenterX: Double = 0.5,
        val normalizedCenterY: Double = 0.5,
        val keyTypeName: String? = null,
    ) {
        val direction: AdaptiveKeyShape.Cardinal
            get() = AdaptiveKeyShape.fixedCardinal(flickDx, flickDy, FLICK_THRESHOLD)
    }

    /** 強い教師として使える修正。座標は打ち直し先キー中心基準・キー寸法単位。 */
    data class Teacher(
        val intendedKeyId: String,
        val dxNorm: Double,
        val dyNorm: Double,
        val flickDxNorm: Double,
        val flickDyNorm: Double,
        val intendedDirection: AdaptiveKeyShape.Cardinal,
        val sameKeyDirectionFix: Boolean,
        val normalizedCenterX: Double = 0.5,
        val normalizedCenterY: Double = 0.5,
        val keyTypeName: String? = null,
    )

    private var lastKana: Gesture? = null
    private var deletedAtMs: Long? = null

    /**
     * ジェスチャを1つ食わせる。修正と判定できたら [Teacher] を返す。
     * それ以外は null（状態だけ進める）。
     */
    fun onGesture(gesture: Gesture): Teacher? {
        val pending = lastKana
        val deletedAt = deletedAtMs
        when {
            gesture.isDeleteKey -> {
                // かな打鍵直後の短い削除タップ1回だけを候補にする。
                val ok = pending != null && deletedAt == null &&
                    gesture.upTimeMs - pending.upTimeMs in 0..DELETE_WINDOW_MS &&
                    gesture.durationMs <= DELETE_MAX_DURATION_MS &&
                    hypot(gesture.flickDx, gesture.flickDy) < FLICK_THRESHOLD
                deletedAtMs = if (ok) gesture.upTimeMs else null
                if (!ok) lastKana = null
                return null
            }
            gesture.isKanaKey && gesture.keyId != null -> {
                val teacher = if (pending != null && deletedAt != null) {
                    evaluate(pending, deletedAt, gesture)
                } else {
                    null
                }
                // 打ち直し自体が次の修正の元にもなりうるので保持する。
                lastKana = gesture
                deletedAtMs = null
                return teacher
            }
            else -> {
                // 確定・変換・カーソル等の操作が挟まったら修正とはみなさない。
                lastKana = null
                deletedAtMs = null
                return null
            }
        }
    }

    private fun evaluate(original: Gesture, deletedAtMs: Long, retype: Gesture): Teacher? {
        if (retype.upTimeMs - deletedAtMs !in 0..RETYPE_WINDOW_MS) return null
        val intendedKeyId = retype.keyId ?: return null
        val sameKey = original.keyId == intendedKeyId
        if (sameKey && original.direction == retype.direction) return null

        val centerDist = hypot(
            retype.centerX - original.centerX,
            retype.centerY - original.centerY,
        )
        if (!sameKey && centerDist > NEIGHBOR_MAX_DIST) return null

        val boundaryEvidence = if (sameKey) {
            directionBoundaryEvidence(original, retype.direction)
        } else {
            // 元タッチが打ち直し先の方向へ寄っていたか（投影が外側半分）。
            val toIntendedX = retype.centerX - original.centerX
            val toIntendedY = retype.centerY - original.centerY
            val len = hypot(toIntendedX, toIntendedY)
            if (len == 0.0) {
                false
            } else {
                val touchDx = original.touchX - original.centerX
                val touchDy = original.touchY - original.centerY
                val projection = (touchDx * toIntendedX + touchDy * toIntendedY) / len
                projection > BOUNDARY_PROJECTION_MIN ||
                    hypot(original.touchX - retype.centerX, original.touchY - retype.centerY) < 1.0
            }
        }
        if (!boundaryEvidence) return null

        return Teacher(
            intendedKeyId = intendedKeyId,
            dxNorm = original.touchX - retype.centerX,
            dyNorm = original.touchY - retype.centerY,
            flickDxNorm = original.flickDx,
            flickDyNorm = original.flickDy,
            intendedDirection = retype.direction,
            sameKeyDirectionFix = sameKey,
            normalizedCenterX = retype.normalizedCenterX,
            normalizedCenterY = retype.normalizedCenterY,
            keyTypeName = retype.keyTypeName,
        )
    }

    /**
     * 同キーの方向違い: 元フリックが方向境界の近く（±25°）か、
     * 短いフリック（タップ判定との境目）だった場合だけ形状の証拠にする。
     */
    private fun directionBoundaryEvidence(
        original: Gesture,
        intended: AdaptiveKeyShape.Cardinal,
    ): Boolean {
        val dist = hypot(original.flickDx, original.flickDy)
        if (original.direction == AdaptiveKeyShape.Cardinal.TAP ||
            intended == AdaptiveKeyShape.Cardinal.TAP
        ) {
            // タップ↔フリックの取り違えは、短いフリック／弱いフリックのときだけ。
            return dist in FLICK_THRESHOLD * 0.6..FLICK_THRESHOLD * 1.8
        }
        val angle = Math.toDegrees(atan2(original.flickDy, original.flickDx))
        if (intended == AdaptiveKeyShape.Cardinal.TAP) return false
        val intendedAngle = AdaptiveKeyShape.baseAngleDeg(intended)
        var diff = abs(angle - intendedAngle)
        if (diff > 180) diff = 360 - diff
        // 本来方向から45°（境界）前後にあるフリックだけ。
        return diff in 20.0..70.0
    }

    companion object {
        const val FLICK_THRESHOLD = 0.25
        const val DELETE_WINDOW_MS = 1_500L
        const val RETYPE_WINDOW_MS = 2_500L
        const val DELETE_MAX_DURATION_MS = 400L
        const val NEIGHBOR_MAX_DIST = 1.6
        const val BOUNDARY_PROJECTION_MIN = 0.25
    }
}
