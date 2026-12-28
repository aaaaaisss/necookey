package com.kazumaproject.custom_keyboard.view

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * キー・フリック判定範囲の形の適応（2026-12-28、既定オフ）。
 *
 * ユーザー意向: セットアップ（キャリブレーション）をやって、日常入力から継続的に
 * 学習して判定の形を補正する。読みの可能性を複数持つタイプミス補正と違い、
 * 判定範囲そのものを直すので入力される読みは常に1つに決まる。
 *
 * 形: キー中心オフセット・判定半径（sizeWeight 0.65–1.45）・傾き（±35°）・
 * 線分カプセルによる加算重み付き Voronoi 判定（本家 Sumire「フィット」型、MIT）。
 * フリック方向は固定45°境界でなく、個人化した方向ベクトルとのコサイン類似度。
 * 見た目は標準のまま判定だけ適応させる（STEALTH）。表示形状は変えない。
 *
 * モード:
 * - OFF: 何もしない（既定）。
 * - SHADOW: 判定は変えず、反実仮想（適応判定ならどのキー/方向になったか）だけ集計。
 *   壊しが増えないかの評価はこの集計（would_change 率・マージン分布）で行う。
 * - STEALTH: 判定だけ適応させる。見た目は不変。
 *
 * 学習: キャリブレーション（強い教師）＋日常入力の継続学習。
 * 通常確定は自己確認ループになるため弱く（EMA 小）、補正（打ち直し）は強く。
 * prior pull とクランプで暴走を防ぎ、反映はセッション境界（applyPending）のみ。
 * 文字列・順序・時刻は保存しない。保存するのはキー別パラメータだけ。
 */
object AdaptiveKeyShape {

    enum class Mode { OFF, SHADOW, STEALTH }

    @Volatile
    @JvmStatic
    var mode: Mode = Mode.OFF

    /** 日常入力からの継続学習を有効にするか（既定オフ、mode とは別スイッチ）。 */
    @Volatile
    @JvmStatic
    var onlineLearning: Boolean = false

    enum class Cardinal { TAP, LEFT, TOP, RIGHT, BOTTOM }

    /**
     * フリックの段階。necookey の各キーには2段階フリックがあり、
     * 1段目が確定した点（中間点）から2段目の方向を判定する。
     * 指の角度の癖は段階で違いうるので、方向オフセットは段階別に持つ。
     */
    enum class FlickStage { FIRST, SECOND }

    /** キー1つの判定形状。座標はキー寸法で正規化（中心 0,0、キー内 ±0.5）。 */
    data class KeyShape(
        var centerDx: Double = 0.0,
        var centerDy: Double = 0.0,
        var sizeWeight: Double = 1.0,
        var tiltDeg: Double = 0.0,
        var samples: Int = 0,
    )

    data class KeyCandidate(
        val keyId: String,
        val centerX: Double,
        val centerY: Double,
        val width: Double,
        val height: Double,
    )

    data class Decision(
        val winnerKeyId: String?,
        val runnerUpKeyId: String?,
        val margin: Double,
    )

    private val lock = Any()
    private val shapes = HashMap<String, KeyShape>()
    private val pendingShapes = HashMap<String, KeyShape>()
    // フリック方向ベクトルの角度オフセット（度）。全体 + キー別。
    private val dirOffsetDeg = HashMap<Cardinal, Double>()
    private val keyDirOffsetDeg = HashMap<String, Double>() // "keyId|STAGE|CARDINAL"（旧形式 "keyId|CARDINAL" は FIRST として読む）
    private var globalTiltDeg = 0.0

    // シャドー集計（反実仮想のみ、文字列なし）
    private var shadowGestures = 0
    private var shadowWouldChangeKey = 0
    private var shadowWouldChangeDir = 0
    private var shadowMarginSum = 0.0
    private var learnedGestures = 0
    private var correctionGestures = 0
    private var correctionsDetected = 0
    private var correctionsLearned = 0
    private var calibrations = 0

    fun reset() = synchronized(lock) {
        shapes.clear(); pendingShapes.clear(); dirOffsetDeg.clear(); keyDirOffsetDeg.clear()
        globalTiltDeg = 0.0
        shadowGestures = 0; shadowWouldChangeKey = 0; shadowWouldChangeDir = 0
        shadowMarginSum = 0.0; learnedGestures = 0; correctionGestures = 0; calibrations = 0
        correctionsDetected = 0; correctionsLearned = 0
    }

    fun shapeOf(keyId: String): KeyShape = synchronized(lock) {
        shapes[keyId]?.copy() ?: KeyShape()
    }

    /**
     * カプセル Voronoi 判定。タッチ点 (x,y) に対し、各キーの
     * 「傾いた線分（中心±軸方向半長）への距離 / sizeWeight」をスコアとし最小を勝者にする。
     * 次点との差がマージン（境界の近さ）。
     */
    fun decide(x: Double, y: Double, candidates: List<KeyCandidate>): Decision {
        if (candidates.isEmpty()) return Decision(null, null, 0.0)
        val scored = candidates.map { c ->
            val s = synchronized(lock) { shapes[c.keyId]?.copy() } ?: KeyShape()
            val cx = c.centerX + s.centerDx * c.width
            val cy = c.centerY + s.centerDy * c.height
            val tilt = Math.toRadians(s.tiltDeg + synchronized(lock) { globalTiltDeg })
            val halfLen = 0.25 * minOf(c.width, c.height)
            val ax = cx - cos(tilt) * halfLen
            val ay = cy - sin(tilt) * halfLen
            val bx = cx + cos(tilt) * halfLen
            val by = cy + sin(tilt) * halfLen
            val d = distanceToSegment(x, y, ax, ay, bx, by)
            c.keyId to d / s.sizeWeight.coerceIn(0.65, 1.45)
        }.sortedBy { it.second }
        val margin = if (scored.size > 1) scored[1].second - scored[0].second else Double.MAX_VALUE
        return Decision(scored[0].first, scored.getOrNull(1)?.first, margin)
    }

    private fun distanceToSegment(
        px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double,
    ): Double {
        val abx = bx - ax; val aby = by - ay
        val len2 = abx * abx + aby * aby
        val t = if (len2 == 0.0) 0.0 else
            (((px - ax) * abx + (py - ay) * aby) / len2).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * abx), py - (ay + t * aby))
    }

    /** シャドー記録: 実際の判定キーと適応判定の勝者が違うかだけ数える。 */
    fun recordShadow(actualKeyId: String?, decision: Decision) {
        if (mode == Mode.OFF) return
        synchronized(lock) {
            shadowGestures++
            if (decision.winnerKeyId != null && decision.winnerKeyId != actualKeyId) {
                shadowWouldChangeKey++
            }
            if (decision.margin != Double.MAX_VALUE) shadowMarginSum += decision.margin
        }
    }

    /**
     * フリック方向の個人化判定。固定の主軸判定ではなく、方向ベクトル
     * （基本方向＋学習した角度オフセット）とのコサイン類似度で決める。
     */
    fun classifyCardinal(
        dx: Double, dy: Double, threshold: Double, keyId: String? = null,
        stage: FlickStage = FlickStage.FIRST,
    ): Cardinal {
        if (hypot(dx, dy) < threshold) return Cardinal.TAP
        val angle = Math.toDegrees(atan2(dy, dx)) // 右0、下90、左180、上-90
        val base = mapOf(
            Cardinal.RIGHT to 0.0, Cardinal.BOTTOM to 90.0,
            Cardinal.LEFT to 180.0, Cardinal.TOP to -90.0,
        )
        return base.entries.maxByOrNull { (dir, deg) ->
            val offset = synchronized(lock) {
                // 2段目の学習がまだ無いキーは1段目の癖を引き継ぐ（角度の癖は概ね共通）。
                val keyOffset = keyId?.let {
                    keyDirOffsetDeg["$it|${stage.name}|${dir.name}"]
                        ?: if (stage == FlickStage.SECOND) {
                            keyDirOffsetDeg["$it|${FlickStage.FIRST.name}|${dir.name}"]
                        } else {
                            null
                        }
                } ?: 0.0
                keyOffset + (dirOffsetDeg[dir] ?: 0.0)
            }
            cos(Math.toRadians(angle - (deg + offset)))
        }?.key ?: Cardinal.TAP
    }

    /** 固定主軸判定（シャドー比較用）。 */
    fun fixedCardinal(dx: Double, dy: Double, threshold: Double): Cardinal {
        if (hypot(dx, dy) < threshold) return Cardinal.TAP
        return if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
            if (dx > 0) Cardinal.RIGHT else Cardinal.LEFT
        } else {
            if (dy > 0) Cardinal.BOTTOM else Cardinal.TOP
        }
    }

    fun recordShadowDirection(dx: Double, dy: Double, threshold: Double, keyId: String?) {
        if (mode == Mode.OFF) return
        val fixed = fixedCardinal(dx, dy, threshold)
        if (fixed == Cardinal.TAP) return
        val adapted = classifyCardinal(dx, dy, threshold, keyId)
        synchronized(lock) { if (adapted != fixed) shadowWouldChangeDir++ }
    }

    // ---- キャリブレーション（セットアップ） ----

    /** キャリブレーションの1試行。提示されたキー/方向に対する実際の打鍵。 */
    data class CalibrationSample(
        val keyId: String,
        val dxNorm: Double, // キー中心基準・キー幅単位
        val dyNorm: Double,
        val direction: Cardinal = Cardinal.TAP,
        val flickDxNorm: Double = 0.0,
        val flickDyNorm: Double = 0.0,
        /** 2段階フリックの2段目方向。null ならタップ／1段階フリック。 */
        val secondDirection: Cardinal? = null,
        /** 2段目の移動量（1段目確定点＝中間点基準・キー寸法で正規化）。 */
        val secondFlickDxNorm: Double = 0.0,
        val secondFlickDyNorm: Double = 0.0,
    )

    data class CalibrationResult(
        val accepted: Boolean,
        val keysCalibrated: Int,
        val meanOffset: Double,
        val reason: String,
    )

    /**
     * キャリブレーション結果を採用ゲート付きで取り込む。
     * キーごとに平均オフセットを縮小推定（n/(n+4)）で中心へ反映し、
     * ばらつきから判定半径、フリック角度のずれから方向ベクトルを決める。
     * 試行が少なすぎる／オフセットが異常に大きい場合は採用しない。
     */
    fun calibrate(samples: List<CalibrationSample>): CalibrationResult {
        if (samples.size < 12) {
            return CalibrationResult(false, 0, 0.0, "samples<12")
        }
        val byKey = samples.groupBy { it.keyId }
        var offsetSum = 0.0
        synchronized(lock) {
            for ((keyId, list) in byKey) {
                val meanDx = list.map { it.dxNorm }.average()
                val meanDy = list.map { it.dyNorm }.average()
                offsetSum += hypot(meanDx, meanDy)
                if (hypot(meanDx, meanDy) > 0.6) continue // 異常値はキー単位で捨てる
                val shrink = list.size / (list.size + 4.0)
                val s = pendingShapes.getOrPut(keyId) { shapes[keyId]?.copy() ?: KeyShape() }
                s.centerDx = (meanDx * shrink).coerceIn(-0.35, 0.35)
                s.centerDy = (meanDy * shrink).coerceIn(-0.35, 0.35)
                val spread = list.map { hypot(it.dxNorm - meanDx, it.dyNorm - meanDy) }.average()
                // ばらつきが大きいキーほど判定半径を広げる（0.65–1.45）
                s.sizeWeight = (0.85 + spread).coerceIn(0.65, 1.45)
                s.samples += list.size
                // 傾き: オフセットの主方向を弱く反映
                if (list.size >= 4) {
                    s.tiltDeg = (Math.toDegrees(atan2(meanDy, meanDx)) * 0.2)
                        .coerceIn(-35.0, 35.0)
                }
            }
            // フリック方向ベクトル（1段目と2段目を段階別に学習する）
            for (sample in samples) {
                if (sample.direction != Cardinal.TAP) {
                    learnDirectionOffsetLocked(
                        sample.keyId, sample.direction, FlickStage.FIRST,
                        sample.flickDxNorm, sample.flickDyNorm, weight = 0.5,
                    )
                }
                val second = sample.secondDirection
                if (second != null && second != Cardinal.TAP) {
                    learnDirectionOffsetLocked(
                        sample.keyId, second, FlickStage.SECOND,
                        sample.secondFlickDxNorm, sample.secondFlickDyNorm, weight = 0.5,
                    )
                }
            }
            calibrations++
        }
        applyPending()
        val meanOffset = if (byKey.isEmpty()) 0.0 else offsetSum / byKey.size
        return CalibrationResult(true, byKey.size, meanOffset, "ok")
    }

    private fun baseAngleDeg(dir: Cardinal): Double = when (dir) {
        Cardinal.RIGHT -> 0.0; Cardinal.BOTTOM -> 90.0
        Cardinal.LEFT -> 180.0; Cardinal.TOP -> -90.0; Cardinal.TAP -> 0.0
    }

    /** 方向オフセットを段階別に更新する（lock 保持前提）。異常な角度は捨てる。 */
    private fun learnDirectionOffsetLocked(
        keyId: String, dir: Cardinal, stage: FlickStage,
        flickDxNorm: Double, flickDyNorm: Double, weight: Double,
    ) {
        if (dir == Cardinal.TAP || hypot(flickDxNorm, flickDyNorm) < 0.1) return
        val angle = Math.toDegrees(atan2(flickDyNorm, flickDxNorm))
        var diff = angle - baseAngleDeg(dir)
        while (diff > 180) diff -= 360
        while (diff < -180) diff += 360
        if (kotlin.math.abs(diff) > 60) return
        val key = "$keyId|${stage.name}|${dir.name}"
        val prev = keyDirOffsetDeg[key] ?: 0.0
        keyDirOffsetDeg[key] = (prev * (1 - weight) + diff * weight).coerceIn(-40.0, 40.0)
    }

    // ---- 日常入力からの継続学習 ----

    /**
     * 確定したジェスチャからの弱い学習（自己確認ループ回避のため EMA は小さい）。
     * [correction] が true（打ち直し等の補正を教師にする場合）は強く反映する。
     * 反映は pending に溜め、セッション境界の [applyPending] で切り替える。
     */
    fun learnFromGesture(
        keyId: String?,
        dxNorm: Double,
        dyNorm: Double,
        flickDxNorm: Double,
        flickDyNorm: Double,
        correction: Boolean = false,
        secondDirection: Cardinal? = null,
        secondFlickDxNorm: Double = 0.0,
        secondFlickDyNorm: Double = 0.0,
    ) {
        if (!onlineLearning || keyId.isNullOrEmpty()) return
        if (hypot(dxNorm, dyNorm) > 0.6) return
        val alpha = if (correction) 0.25 else 0.03
        synchronized(lock) {
            val s = pendingShapes.getOrPut(keyId) { shapes[keyId]?.copy() ?: KeyShape() }
            // prior pull: 0 へ弱く戻しながら観測へ寄せる
            s.centerDx = ((s.centerDx * (1 - alpha) + dxNorm * alpha) * 0.999)
                .coerceIn(-0.35, 0.35)
            s.centerDy = ((s.centerDy * (1 - alpha) + dyNorm * alpha) * 0.999)
                .coerceIn(-0.35, 0.35)
            s.samples++
            if (hypot(flickDxNorm, flickDyNorm) >= 0.25) {
                val dir = fixedCardinal(flickDxNorm, flickDyNorm, 0.25)
                learnDirectionOffsetLocked(
                    keyId, dir, FlickStage.FIRST, flickDxNorm, flickDyNorm, weight = alpha,
                )
            }
            // 2段階フリックの2段目も段階別に学習する（呼び出し側が渡した場合のみ）。
            if (secondDirection != null && secondDirection != Cardinal.TAP &&
                hypot(secondFlickDxNorm, secondFlickDyNorm) >= 0.25
            ) {
                learnDirectionOffsetLocked(
                    keyId, secondDirection, FlickStage.SECOND,
                    secondFlickDxNorm, secondFlickDyNorm, weight = alpha,
                )
            }
            learnedGestures++
            if (correction) correctionGestures++
        }
    }

    /**
     * 修正検出（[KeyCorrectionDetector]）からの強い教師。
     * 「打ち直し先のキーを狙っていたのに元のタッチが別判定された」証拠なので、
     * 打ち直し先の中心を元のタッチ位置へ寄せる。日常学習スイッチが
     * オフの間は集計だけして形は変えない（影で検出率を測れる）。
     * 1回の反映は小さく抑え、中心オフセットの上限で暴走を防ぐ。
     */
    fun learnFromCorrection(teacher: KeyCorrectionDetector.Teacher) {
        synchronized(lock) { correctionsDetected++ }
        if (!onlineLearning) return
        // サンプルを上限内に縮める（隣キー中心から遠いタッチで引っ張りすぎない）。
        val dist = hypot(teacher.dxNorm, teacher.dyNorm)
        val scale = if (dist > 0.6) 0.6 / dist else 1.0
        val dx = teacher.dxNorm * scale
        val dy = teacher.dyNorm * scale
        synchronized(lock) {
            val s = pendingShapes.getOrPut(teacher.intendedKeyId) {
                shapes[teacher.intendedKeyId]?.copy() ?: KeyShape()
            }
            val alpha = 0.15
            s.centerDx = (s.centerDx * (1 - alpha) + dx * alpha).coerceIn(-0.35, 0.35)
            s.centerDy = (s.centerDy * (1 - alpha) + dy * alpha).coerceIn(-0.35, 0.35)
            s.samples++
            if (teacher.sameKeyDirectionFix &&
                teacher.intendedDirection != Cardinal.TAP &&
                hypot(teacher.flickDxNorm, teacher.flickDyNorm) >= 0.25
            ) {
                learnDirectionOffsetLocked(
                    teacher.intendedKeyId, teacher.intendedDirection, FlickStage.FIRST,
                    teacher.flickDxNorm, teacher.flickDyNorm, weight = 0.2,
                )
            }
            correctionsLearned++
            correctionGestures++
        }
    }

    /** セッション境界で pending を反映する（打鍵途中で判定が跳ねないため）。 */
    fun applyPending() = synchronized(lock) {
        for ((k, v) in pendingShapes) shapes[k] = v.copy()
        pendingShapes.clear()
    }

    // ---- 永続化（パラメータのみ、文字列・順序・時刻なし） ----

    fun serialize(): String = synchronized(lock) {
        val sb = StringBuilder()
        sb.appendLine("adaptive_key_shape v1 tilt=$globalTiltDeg")
        for ((id, s) in shapes.toSortedMap()) {
            sb.appendLine(
                "key $id ${s.centerDx} ${s.centerDy} ${s.sizeWeight} ${s.tiltDeg} ${s.samples}"
            )
        }
        for ((k, v) in keyDirOffsetDeg.toSortedMap()) sb.appendLine("dir $k $v")
        sb.toString().trimEnd()
    }

    fun deserialize(text: String) = synchronized(lock) {
        shapes.clear(); pendingShapes.clear(); keyDirOffsetDeg.clear()
        for (line in text.lineSequence()) {
            val parts = line.split(' ')
            when {
                line.startsWith("adaptive_key_shape") ->
                    globalTiltDeg = line.substringAfter("tilt=", "0").toDoubleOrNull() ?: 0.0
                parts.size == 7 && parts[0] == "key" -> shapes[parts[1]] = KeyShape(
                    centerDx = parts[2].toDoubleOrNull() ?: 0.0,
                    centerDy = parts[3].toDoubleOrNull() ?: 0.0,
                    sizeWeight = (parts[4].toDoubleOrNull() ?: 1.0).coerceIn(0.65, 1.45),
                    tiltDeg = (parts[5].toDoubleOrNull() ?: 0.0).coerceIn(-35.0, 35.0),
                    samples = parts[6].toIntOrNull() ?: 0,
                )
                parts.size == 3 && parts[0] == "dir" -> {
                    // 旧形式 "keyId|CARDINAL" は1段目として読み替える。
                    val rawKey = parts[1]
                    val key = if (rawKey.count { it == '|' } == 1) {
                        val (id, dir) = rawKey.split('|')
                        "$id|${FlickStage.FIRST.name}|$dir"
                    } else {
                        rawKey
                    }
                    keyDirOffsetDeg[key] =
                        (parts[2].toDoubleOrNull() ?: 0.0).coerceIn(-40.0, 40.0)
                }
            }
        }
    }

    /** 評価用集計（数字のみ）。would_change 率が壊しリスクの先行指標。 */
    fun summary(): String = synchronized(lock) {
        val sb = StringBuilder()
        sb.appendLine("adaptive key shape (aggregates only, no text/order/time)")
        sb.appendLine("mode=$mode online_learning=$onlineLearning keys=${shapes.size}")
        sb.appendLine(
            "shadow_gestures=$shadowGestures would_change_key=$shadowWouldChangeKey " +
                "would_change_dir=$shadowWouldChangeDir " +
                "would_change_key_rate=" +
                if (shadowGestures == 0) "n/a"
                else "%.3f".format(shadowWouldChangeKey.toDouble() / shadowGestures) +
                " mean_margin=" +
                if (shadowGestures == 0) "n/a"
                else "%.1f".format(shadowMarginSum / shadowGestures)
        )
        sb.appendLine(
            "dir_offsets_first=${keyDirOffsetDeg.keys.count { "|FIRST|" in it }} " +
                "dir_offsets_second=${keyDirOffsetDeg.keys.count { "|SECOND|" in it }}"
        )
        sb.appendLine(
            "learned=$learnedGestures corrections=$correctionGestures calibrations=$calibrations " +
                "corrections_detected=$correctionsDetected corrections_learned=$correctionsLearned"
        )
        for ((id, s) in shapes.entries.sortedByDescending { it.value.samples }.take(20)) {
            sb.appendLine(
                "key[$id]: n=${s.samples} dx=${"%.3f".format(s.centerDx)} " +
                    "dy=${"%.3f".format(s.centerDy)} size=${"%.2f".format(s.sizeWeight)} " +
                    "tilt=${"%.1f".format(s.tiltDeg)}"
            )
        }
        sb.toString().trimEnd()
    }
}
