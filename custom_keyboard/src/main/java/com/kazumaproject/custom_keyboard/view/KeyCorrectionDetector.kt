package com.kazumaproject.custom_keyboard.view

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * 「入力ミスを直した」瞬間をキー形状学習の弱い教師にするための判定。
 *
 * ユーザー指摘: 修正したときこそヒント。問題はどう判定するか。
 *
 * 教師にできるのは、修正が「キー／フリック方向の判定ミス」を示す場合だけ。
 * 変換候補の選び直しや確定後の打ち直し（同じ読みで表記を変える）は
 * 読み自体は意図どおりなので、キー形状の教師にはしない（変換学習の仕事）。
 * 安全化しても言い換えとの区別は完全ではない（合成評価で precision 約8割）ため、
 * 教師は「弱い教師」として重み [Teacher.weight] 付きで渡し、学習側で小さく扱う。
 *
 * 採用する型は2つ:
 *   かなキー打鍵 → すぐ Backspace 1回 → すぐ隣キー（または同キーの別方向）で打ち直し
 *   かなキー打鍵 → 次の文字 → Backspace 2回 → 隣キーで打ち直し
 *   （1文字目のミスに2文字目を打ってから気づく型。教師は1文字目だけ）
 *
 * 誤検出で壊さないための条件（全部満たしたときだけ教師にする）:
 * - 時間: 打鍵→削除 1.5秒以内、削除→打ち直し 2.5秒以内（考え直し・文章の推敲を除く）
 * - 削除は短いタップ1回だけ。長押し削除・削除フリック・複数回削除は除く
 * - 間に他のキー操作（確定・変換・カーソル等）が入ったら除く
 * - 打ち直し先は隣キー（中心間距離 1.6キー以内）か同キーの別方向だけ。
 *   遠いキーへの打ち直しは意図の変更とみなして除く
 * - 隣キー教師は元のフリック方向と打ち直しの方向が一致する場合だけ。
 *   方向まで変わる打ち直しは言い換えの可能性が高いので除く
 * - 境界の証拠: 元のタッチが打ち直し先の方向へ寄っていた（投影が
 *   [BOUNDARY_PROJECTION_MIN] 超。中心付近の打鍵は形状の問題ではない）。
 *   同キー方向違いでは、元のフリックが方向境界の近くか、
 *   短いフリックだった場合だけ
 * - 候補バー選択・確定・カーソル移動など、検出器にジェスチャとして
 *   渡らない操作が挟まったら [onInterveningOperation] で状態を捨てること。
 *   渡らないままだと表記変更の打ち直しが教師化する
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

    /**
     * 弱い教師として使える修正。座標は打ち直し先キー中心基準・キー寸法単位。
     * [weight] は証拠の強さ（0.3–0.6）。学習側はこれで反映量を絞ること。
     */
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
        val weight: Double = 0.4,
    )

    private var lastKana: Gesture? = null
    /** 1つ前の文字（2文字目を打ってから気づく型の教師候補）。 */
    private var prevKana: Gesture? = null
    private var deletedAtMs: Long? = null
    /** 削除が2回続いた（[prevKana] まで消えた）時刻。 */
    private var secondDeletedAtMs: Long? = null

    /**
     * ジェスチャを1つ食わせる。修正と判定できたら [Teacher] を返す。
     * それ以外は null（状態だけ進める）。
     */
    fun onGesture(gesture: Gesture): Teacher? {
        val pending = lastKana
        val deletedAt = deletedAtMs
        when {
            gesture.isDeleteKey -> {
                stats.fed++
                // かな打鍵直後の短い削除タップ1回だけを候補にする。
                val ok = pending != null && deletedAt == null &&
                    gesture.upTimeMs - pending.upTimeMs in 0..DELETE_WINDOW_MS &&
                    gesture.durationMs <= DELETE_MAX_DURATION_MS &&
                    hypot(gesture.flickDx, gesture.flickDy) < FLICK_THRESHOLD
                if (ok) {
                    deletedAtMs = gesture.upTimeMs
                    stats.deleteCandidates++
                    return null
                }
                // 2回目の削除: 1文字目まで消えた。直前の削除から間が空いていない
                // 短いタップだけを、2文字目で気づく型の候補にする。
                val okSecond = pending != null && deletedAt != null &&
                    secondDeletedAtMs == null && prevKana != null &&
                    gesture.upTimeMs - deletedAt in 0..DELETE_WINDOW_MS &&
                    gesture.durationMs <= DELETE_MAX_DURATION_MS &&
                    hypot(gesture.flickDx, gesture.flickDy) < FLICK_THRESHOLD
                if (okSecond) {
                    secondDeletedAtMs = gesture.upTimeMs
                    stats.deleteCandidates++
                    return null
                }
                if (pending != null) stats.rejectedDeleteShape++
                lastKana = null
                prevKana = null
                deletedAtMs = null
                secondDeletedAtMs = null
                return null
            }
            gesture.isKanaKey && gesture.keyId != null -> {
                stats.fed++
                val teacher = when {
                    pending != null && secondDeletedAtMs != null && prevKana != null ->
                        evaluate(prevKana!!, secondDeletedAtMs!!, gesture)
                    pending != null && deletedAt != null ->
                        evaluate(pending, deletedAt, gesture)
                    else -> null
                }
                if (teacher != null) stats.accepted++
                // 打ち直し自体が次の修正の元にもなりうるので保持する。
                // ただし削除済みの文字を prevKana に残すと、後の2回削除で
                // 既に消えた文字基準の教師が捏造される。削除が挟まった場合は
                // 実際に残っている文字だけを前文字にする:
                // 2回削除なら両方消えたので null、1回削除なら元の prevKana が残る。
                prevKana = when {
                    secondDeletedAtMs != null -> null
                    deletedAt != null -> prevKana
                    else -> pending
                }
                lastKana = gesture
                deletedAtMs = null
                secondDeletedAtMs = null
                return teacher
            }
            else -> {
                // 確定・変換・カーソル等の操作が挟まったら修正とはみなさない。
                if (pending != null && deletedAt != null) stats.rejectedIntervening++
                lastKana = null
                prevKana = null
                deletedAtMs = null
                secondDeletedAtMs = null
                return null
            }
        }
    }

    /**
     * 候補バー選択・確定・変換・カーソル移動など、キー打鍵ではない操作が
     * 挟まったときに呼ぶ。状態を捨て、以後の打ち直しを教師にしない。
     * 呼び出し側がこれを呼ばないと、確定後の表記変更が「修正」と誤判定される。
     */
    fun onInterveningOperation() {
        if (lastKana != null && deletedAtMs != null) stats.rejectedIntervening++
        lastKana = null
        prevKana = null
        deletedAtMs = null
        secondDeletedAtMs = null
    }

    private fun evaluate(original: Gesture, deletedAtMs: Long, retype: Gesture): Teacher? {
        if (retype.upTimeMs - deletedAtMs !in 0..RETYPE_WINDOW_MS) {
            stats.rejectedTiming++
            return null
        }
        val intendedKeyId = retype.keyId ?: return null
        val sameKey = original.keyId == intendedKeyId
        if (sameKey && original.direction == retype.direction) {
            stats.rejectedSameKeySameDirection++
            return null
        }

        val centerDist = hypot(
            retype.centerX - original.centerX,
            retype.centerY - original.centerY,
        )
        if (!sameKey && centerDist > NEIGHBOR_MAX_DIST) {
            stats.rejectedFarKey++
            return null
        }
        // 隣キー教師はフリック方向まで一致する場合だけ。方向も変わる
        // 打ち直し（例: 上フリック→消して隣キータップ）は言い換えが濃厚。
        if (!sameKey && original.direction != retype.direction) {
            stats.rejectedNeighborDirectionMismatch++
            return null
        }

        var weight = 0.4
        val boundaryEvidence = if (sameKey) {
            directionBoundaryEvidence(original, retype.direction)
        } else {
            // 元タッチが打ち直し先の方向へ寄っていたか（投影のみで判定）。
            // 旧条件の OR（打ち直し先中心から1.0以内）は隣キーではほぼ常に
            // 真になり投影閾値を無効化していたため外した。
            val toIntendedX = retype.centerX - original.centerX
            val toIntendedY = retype.centerY - original.centerY
            val len = hypot(toIntendedX, toIntendedY)
            if (len == 0.0) {
                false
            } else {
                val touchDx = original.touchX - original.centerX
                val touchDy = original.touchY - original.centerY
                val projection = (touchDx * toIntendedX + touchDy * toIntendedY) / len
                // 投影が境界（0.5）に近いほど証拠は強いが、弱い教師の範囲に留める。
                weight = 0.3 + 0.3 *
                    ((projection - BOUNDARY_PROJECTION_MIN) / 0.22).coerceIn(0.0, 1.0)
                projection > BOUNDARY_PROJECTION_MIN
            }
        }
        if (!boundaryEvidence) {
            stats.rejectedNoBoundaryEvidence++
            return null
        }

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
            weight = weight,
        )
    }

    /**
     * 同キーの方向違い: 元フリックが方向境界の近くか、
     * 短いフリック（タップ判定との境目）だった場合だけ形状の証拠にする。
     * 範囲は合成評価で precision が上がった安全側の値（境界45°±約15°）。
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
            return dist in FLICK_THRESHOLD * 0.72..FLICK_THRESHOLD * 1.45
        }
        val angle = Math.toDegrees(atan2(original.flickDy, original.flickDx))
        val intendedAngle = AdaptiveKeyShape.baseAngleDeg(intended)
        var diff = abs(angle - intendedAngle)
        if (diff > 180) diff = 360 - diff
        // 本来方向から45°（境界）前後にあるフリックだけ。
        return diff in 30.0..62.0
    }

    companion object {
        /**
         * 検出の集計（数字のみ、文字列・キー順序・時刻は残さない）。
         * 「入力ミスして直した判断ができてるか」は実機のこの数字で見る:
         * delete_candidates に対して accepted がどれだけか、棄却理由の内訳。
         */
        class Stats {
            var fed = 0
            var deleteCandidates = 0
            var accepted = 0
            var rejectedDeleteShape = 0
            var rejectedIntervening = 0
            var rejectedTiming = 0
            var rejectedSameKeySameDirection = 0
            var rejectedFarKey = 0
            var rejectedNoBoundaryEvidence = 0
            var rejectedNeighborDirectionMismatch = 0
            fun reset() {
                fed = 0; deleteCandidates = 0; accepted = 0
                rejectedDeleteShape = 0; rejectedIntervening = 0; rejectedTiming = 0
                rejectedSameKeySameDirection = 0; rejectedFarKey = 0
                rejectedNoBoundaryEvidence = 0; rejectedNeighborDirectionMismatch = 0
            }
        }

        val stats = Stats()

        fun statsLine(): String = with(stats) {
            "correction_detector fed=$fed delete_candidates=$deleteCandidates " +
                "accepted=$accepted rejected_delete_shape=$rejectedDeleteShape " +
                "rejected_intervening=$rejectedIntervening rejected_timing=$rejectedTiming " +
                "rejected_same_key_same_dir=$rejectedSameKeySameDirection " +
                "rejected_far_key=$rejectedFarKey " +
                "rejected_no_boundary=$rejectedNoBoundaryEvidence " +
                "rejected_neighbor_dir_mismatch=$rejectedNeighborDirectionMismatch"
        }

        const val FLICK_THRESHOLD = 0.25
        const val DELETE_WINDOW_MS = 1_500L
        const val RETYPE_WINDOW_MS = 2_500L
        const val DELETE_MAX_DURATION_MS = 400L
        const val NEIGHBOR_MAX_DIST = 1.6
        const val BOUNDARY_PROJECTION_MIN = 0.28
    }
}
