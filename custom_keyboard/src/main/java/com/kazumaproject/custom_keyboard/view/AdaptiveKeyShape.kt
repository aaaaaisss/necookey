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
 * 通常確定は自己確認ループになるため弱く（EMA 小）、補正（打ち直し）も
 * 言い換えと完全には区別できないため弱い教師として小さく扱う。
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

    /**
     * 見た目の形も学習に合わせるか（既定オフ、mode とは別スイッチ）。
     * Panta-Morphe の「12キーの形を指に合わせる」のようにキー自体の形を変え、
     * 一歩強めて押下時ポップアップのセル形も同じ学習（方向オフセット）で変える。
     * 判定は mode（STEALTH）側の仕事で、このスイッチは描画だけを切り替える。
     * 形は判定と同じ実効形状（中心ずれ・判定半径・方向オフセット）から作るので、
     * 学習が進むほど見た目と判定が一緒に寄っていく。
     */
    @Volatile
    @JvmStatic
    var visualMorph: Boolean = false

    enum class Cardinal { TAP, LEFT, TOP, RIGHT, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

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
        /** キーボード全体に対する中心位置（0..1）。配置が変わっても使える領域モデルの入力。 */
        val normalizedCenterX: Double = 0.5,
        val normalizedCenterY: Double = 0.5,
        val normalizedWidth: Double = 0.2,
        val normalizedHeight: Double = 0.2,
        val keyTypeName: String = "NORMAL",
        /** 旧プロファイル（かなラベル等）のキーID。移行期間だけ残差のフォールバックに使う。 */
        val legacyKeyId: String? = null,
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
    // 配置自由を前提にした方向学習: 全体（段階別）→キー種別→個別キーの順に足す。
    private val stageDirOffsetDeg = HashMap<String, Double>() // "STAGE|CARDINAL"
    private val typeDirOffsetDeg = HashMap<String, Double>() // "TYPE|STAGE|CARDINAL"
    private var globalTiltDeg = 0.0

    /**
     * キーボード上の位置から中心ずれを予測する領域モデル。
     * セットアップで全キーを打たせなくても、代表キーから未提示キーへ補間できる。
     * レイアウト変更後も「画面のどこにあるキーか」で効くため、個別キー残差より長持ちする。
     * centerDx = dx[0] + dx[1]*(x-0.5) + dx[2]*(y-0.5)（dy も同様）。
     */
    data class RegionalModel(
        val dx: DoubleArray = DoubleArray(3),
        val dy: DoubleArray = DoubleArray(3),
        val sizeWeight: Double = 1.0,
        val samples: Int = 0,
    ) {
        fun predictDx(x: Double, y: Double): Double =
            (dx[0] + dx[1] * (x - 0.5) + dx[2] * (y - 0.5)).coerceIn(-MAX_CENTER_OFFSET, MAX_CENTER_OFFSET)
        fun predictDy(x: Double, y: Double): Double =
            (dy[0] + dy[1] * (x - 0.5) + dy[2] * (y - 0.5)).coerceIn(-MAX_CENTER_OFFSET, MAX_CENTER_OFFSET)
    }

    private var regionalModel = RegionalModel()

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
    // 暴走ガードの集計（影モードでも見える。数字のみ）。
    private var guardRejectedUnknownDirection = 0
    private var guardRejectedAngle = 0
    private var guardClampedOffset = 0

    /**
     * 方向中心の総オフセット上限（度）。
     * 隣り合う方向中心の最小間隔は35°（主軸と斜め）なので、総量を12°に
     * 抑えれば、どの方向も「基本角へフリックすれば必ずその方向になる」
     * 到達可能性が保たれる。旧プロファイルの過大な値も判定時にここで止まる。
     */
    private const val MAX_DIR_OFFSET_TOTAL_DEG = 12.0
    /**
     * 見た目変形ON時の日常学習の減衰。変形した見た目中心をユーザーが狙うと
     * タッチ平均が見た目を追い、学習がそれを追う閉ループで中心が上限まで
     * 漂いうる（合成: 追随率0.5以上で上限0.22に張り付く）。学習率を1/4にし
     * prior pull を強めると、追随率1でも平衡点が真バイアスの近傍に留まる。
     * 代償として変形ON中の適応は遅く・控えめになる（安全側）。
     */
    private const val VISUAL_MORPH_LEARNING_DAMP = 0.25
    private const val VISUAL_MORPH_PRIOR_PULL = 0.99
    private const val PRIOR_PULL = 0.995
    /** 実効中心ずれの上限（キー寸法比）。キー中心そのものが隣キーに奪われない範囲。 */
    private const val MAX_CENTER_OFFSET = 0.22
    private const val MIN_SIZE_WEIGHT = 0.85
    private const val MAX_SIZE_WEIGHT = 1.20

    // 方向学習も形状と同じく pending に溜め、セッション境界でだけ反映する。
    // 打鍵のたびに即反映すると、誤判定が次の判定をさらに寄せる自己強化になる。
    private var pendingDirOffsetDeg: HashMap<Cardinal, Double>? = null
    private var pendingKeyDirOffsetDeg: HashMap<String, Double>? = null
    private var pendingStageDirOffsetDeg: HashMap<String, Double>? = null
    private var pendingTypeDirOffsetDeg: HashMap<String, Double>? = null

    fun reset() = synchronized(lock) {
        shapes.clear(); pendingShapes.clear(); dirOffsetDeg.clear(); keyDirOffsetDeg.clear()
        stageDirOffsetDeg.clear(); typeDirOffsetDeg.clear(); regionalModel = RegionalModel()
        globalTiltDeg = 0.0
        shadowGestures = 0; shadowWouldChangeKey = 0; shadowWouldChangeDir = 0
        shadowMarginSum = 0.0; learnedGestures = 0; correctionGestures = 0; calibrations = 0
        correctionsDetected = 0; correctionsLearned = 0
        guardRejectedUnknownDirection = 0; guardRejectedAngle = 0; guardClampedOffset = 0
        pendingDirOffsetDeg = null; pendingKeyDirOffsetDeg = null
        pendingStageDirOffsetDeg = null; pendingTypeDirOffsetDeg = null
        KeyCorrectionDetector.stats.reset()
    }

    fun shapeOf(keyId: String): KeyShape = synchronized(lock) {
        shapes[keyId]?.copy() ?: KeyShape()
    }

    fun regionalModel(): RegionalModel = synchronized(lock) {
        RegionalModel(
            regionalModel.dx.copyOf(), regionalModel.dy.copyOf(),
            regionalModel.sizeWeight, regionalModel.samples,
        )
    }

    /**
     * 実効形状 = 領域モデルの予測 + 個別キー残差。
     * 残差が無いキーは領域モデルだけで判定でき、配置変更にも追随する。
     */
    fun effectiveShape(candidate: KeyCandidate): KeyShape = synchronized(lock) {
        val residual = shapes[candidate.keyId]
            ?: candidate.legacyKeyId?.let { shapes[it] }
        val baseDx = regionalModel.predictDx(
            candidate.normalizedCenterX, candidate.normalizedCenterY,
        )
        val baseDy = regionalModel.predictDy(
            candidate.normalizedCenterX, candidate.normalizedCenterY,
        )
        KeyShape(
            centerDx = (baseDx + (residual?.centerDx ?: 0.0))
                .coerceIn(-MAX_CENTER_OFFSET, MAX_CENTER_OFFSET),
            centerDy = (baseDy + (residual?.centerDy ?: 0.0))
                .coerceIn(-MAX_CENTER_OFFSET, MAX_CENTER_OFFSET),
            sizeWeight = ((residual?.sizeWeight ?: regionalModel.sizeWeight))
                .coerceIn(MIN_SIZE_WEIGHT, MAX_SIZE_WEIGHT),
            tiltDeg = residual?.tiltDeg ?: 0.0,
            samples = residual?.samples ?: regionalModel.samples,
        )
    }

    /**
     * カプセル Voronoi 判定。タッチ点 (x,y) に対し、各キーの
     * 「傾いた線分（中心±軸方向半長）への距離 / sizeWeight」をスコアとし最小を勝者にする。
     * 次点との差がマージン（境界の近さ）。
     */
    fun decide(x: Double, y: Double, candidates: List<KeyCandidate>): Decision {
        if (candidates.isEmpty()) return Decision(null, null, 0.0)
        val scored = candidates.map { c ->
            val s = effectiveShape(c)
            val cx = c.centerX + s.centerDx * c.width
            val cy = c.centerY + s.centerDy * c.height
            val tilt = Math.toRadians(s.tiltDeg + synchronized(lock) { globalTiltDeg })
            val halfLen = 0.25 * minOf(c.width, c.height)
            val ax = cx - cos(tilt) * halfLen
            val ay = cy - sin(tilt) * halfLen
            val bx = cx + cos(tilt) * halfLen
            val by = cy + sin(tilt) * halfLen
            val d = distanceToSegment(x, y, ax, ay, bx, by)
            c.keyId to d / s.sizeWeight.coerceIn(MIN_SIZE_WEIGHT, MAX_SIZE_WEIGHT)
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
        candidates: Set<Cardinal> = CARDINAL_DIRECTIONS,
        keyTypeName: String? = null,
        legacyKeyId: String? = null,
    ): Cardinal {
        if (hypot(dx, dy) < threshold) return Cardinal.TAP
        val dirs = candidates.filter { it != Cardinal.TAP }.ifEmpty { CARDINAL_DIRECTIONS }
        val angle = Math.toDegrees(atan2(dy, dx)) // 右0、下90、左180、上-90
        return dirs.maxByOrNull { dir ->
            val offset = directionOffsetDeg(dir, keyId, stage, keyTypeName, legacyKeyId)
            cos(Math.toRadians(angle - (baseAngleDeg(dir) + offset)))
        } ?: Cardinal.TAP
    }

    /** 本番の方向中心角。2段階フリックの斜めは ±35°/±125° が中心（Tfbi と同じ）。 */
    fun baseAngleDeg(dir: Cardinal): Double = when (dir) {
        Cardinal.RIGHT -> 0.0; Cardinal.BOTTOM_RIGHT -> 35.0; Cardinal.BOTTOM -> 90.0
        Cardinal.BOTTOM_LEFT -> 125.0; Cardinal.LEFT -> 180.0
        Cardinal.TOP_LEFT -> -125.0; Cardinal.TOP -> -90.0
        Cardinal.TOP_RIGHT -> -35.0; Cardinal.TAP -> 0.0
    }

    /**
     * 学習済みの方向中心オフセット（度、総量上限でクランプ済み）。
     * 判定（[classifyCardinal]）とポップアップの形変形が同じ値を使う。
     */
    fun directionOffsetDeg(
        dir: Cardinal,
        keyId: String? = null,
        stage: FlickStage = FlickStage.FIRST,
        keyTypeName: String? = null,
        legacyKeyId: String? = null,
    ): Double = synchronized(lock) {
        fun keyOffset(id: String?, st: FlickStage): Double? = id?.let {
            keyDirOffsetDeg["$it|${st.name}|${dir.name}"]
        }
        // 個別キー（無ければ旧ID、2段目未学習なら1段目）＋種別＋段階全体。
        val individual = keyOffset(keyId, stage)
            ?: keyOffset(legacyKeyId, stage)
            ?: if (stage == FlickStage.SECOND) {
                keyOffset(keyId, FlickStage.FIRST)
                    ?: keyOffset(legacyKeyId, FlickStage.FIRST)
            } else null
        val typeOffset = keyTypeName?.let {
            typeDirOffsetDeg["$it|${stage.name}|${dir.name}"]
                ?: if (stage == FlickStage.SECOND) {
                    typeDirOffsetDeg["$it|${FlickStage.FIRST.name}|${dir.name}"]
                } else null
        } ?: 0.0
        val stageOffset = stageDirOffsetDeg["${stage.name}|${dir.name}"]
            ?: if (stage == FlickStage.SECOND) {
                stageDirOffsetDeg["${FlickStage.FIRST.name}|${dir.name}"]
            } else null
        val raw = (individual ?: 0.0) + typeOffset + (stageOffset ?: 0.0) +
            (dirOffsetDeg[dir] ?: 0.0)
        if (kotlin.math.abs(raw) > MAX_DIR_OFFSET_TOTAL_DEG) {
            guardClampedOffset++
        }
        raw.coerceIn(-MAX_DIR_OFFSET_TOTAL_DEG, MAX_DIR_OFFSET_TOTAL_DEG)
    }

    /** 描画用の点（ピクセル等の任意単位）。 */
    data class Pt(val x: Double, val y: Double)

    /**
     * 見た目のキー形: 実効中心と判定半径から作る power diagram のセル。
     * 隣キー同士が境界を共有する（Panta-Morphe と同じ考え方）。描画時は
     * [insetConvexPolygon] で等距離だけ縮めて角を丸め、等間隔の狭い
     * 隙間と丸みのあるキーにする。
     * [bounds] はキーボード全体の矩形 (left, top, right, bottom)。
     * 学習が無いキーは通常の矩形セルに近い形になる。
     */
    fun visualCellPolygon(
        self: KeyCandidate,
        others: List<KeyCandidate>,
        bounds: DoubleArray,
        /** false なら中心・半径をそのまま使う（ポップアップ用。中心は呼び出し側でずらす）。 */
        applyShape: Boolean = true,
    ): List<Pt> {
        fun centerAndRadius(c: KeyCandidate): Triple<Double, Double, Double> {
            if (!applyShape) {
                return Triple(c.centerX, c.centerY, minOf(c.width, c.height) / 2.0)
            }
            val shape = effectiveShape(c)
            val cx = c.centerX + shape.centerDx * c.width
            val cy = c.centerY + shape.centerDy * c.height
            val r = shape.sizeWeight.coerceIn(MIN_SIZE_WEIGHT, MAX_SIZE_WEIGHT) *
                minOf(c.width, c.height) / 2.0
            return Triple(cx, cy, r)
        }
        val (ax, ay, ar) = centerAndRadius(self)
        var poly = listOf(
            Pt(bounds[0], bounds[1]), Pt(bounds[2], bounds[1]),
            Pt(bounds[2], bounds[3]), Pt(bounds[0], bounds[3]),
        )
        for (other in others) {
            if (other.keyId == self.keyId) continue
            val (bx, by, br) = centerAndRadius(other)
            // |p-a|^2 - ar^2 <= |p-b|^2 - br^2  ⇔  2(b-a)·p <= |b|^2-|a|^2 - br^2 + ar^2
            val nx = 2.0 * (bx - ax)
            val ny = 2.0 * (by - ay)
            if (nx == 0.0 && ny == 0.0) continue
            val c = bx * bx + by * by - br * br - (ax * ax + ay * ay - ar * ar)
            poly = clipHalfPlane(poly, nx, ny, c)
            if (poly.isEmpty()) break
        }
        return poly
    }

    /**
     * 凸多角形を各辺から等距離だけ内側へ縮める（描画用）。
     * power diagram のセル同士は境界を共有するので、両側を同じ距離だけ
     * 縮めれば、隣キーとの間に等間隔の狭い隙間ができる。
     * 縮めすぎて形が潰れる場合は元の多角形を返す（キーが消えないように）。
     */
    fun insetConvexPolygon(poly: List<Pt>, distance: Double): List<Pt> {
        if (poly.size < 3 || distance <= 0.0) return poly
        // 連続する重複点を落とす（clip の結果に混ざることがある）。
        val pts = poly.filterIndexed { i, p ->
            val prev = poly[(i + poly.size - 1) % poly.size]
            hypot(p.x - prev.x, p.y - prev.y) > 1e-9
        }
        if (pts.size < 3) return poly
        var signedArea = 0.0
        for (i in pts.indices) {
            val p = pts[i]
            val q = pts[(i + 1) % pts.size]
            signedArea += p.x * q.y - q.x * p.y
        }
        if (signedArea == 0.0) return poly
        // 画面座標（y 下向き）で面積が正の並びでは内側は辺の左手側。
        val side = if (signedArea > 0.0) 1.0 else -1.0
        // 各辺を内側へ distance だけ平行移動した直線（点 + 方向）。
        val linePoints = ArrayList<Pt>(pts.size)
        val lineDirs = ArrayList<Pt>(pts.size)
        for (i in pts.indices) {
            val p = pts[i]
            val q = pts[(i + 1) % pts.size]
            val dx = q.x - p.x
            val dy = q.y - p.y
            val len = hypot(dx, dy)
            if (len <= 1e-9) return poly
            val nx = -dy / len * side
            val ny = dx / len * side
            linePoints += Pt(p.x + nx * distance, p.y + ny * distance)
            lineDirs += Pt(dx / len, dy / len)
        }
        val out = ArrayList<Pt>(pts.size)
        for (i in pts.indices) {
            val prev = (i + pts.size - 1) % pts.size
            val a = linePoints[prev]
            val u = lineDirs[prev]
            val b = linePoints[i]
            val v = lineDirs[i]
            val cross = u.x * v.y - u.y * v.x
            if (kotlin.math.abs(cross) <= 1e-12) {
                // 平行な隣辺（直線上の頂点）: 移動後の点をそのまま使う。
                out += Pt(pts[i].x + (b.x - pts[i].x), pts[i].y + (b.y - pts[i].y))
                continue
            }
            val t = ((b.x - a.x) * v.y - (b.y - a.y) * v.x) / cross
            out += Pt(a.x + u.x * t, a.y + u.y * t)
        }
        var outArea = 0.0
        for (i in out.indices) {
            val p = out[i]
            val q = out[(i + 1) % out.size]
            outArea += p.x * q.y - q.x * p.y
        }
        // 向きが反転した・潰れたら縮めすぎなので元に戻す。
        if (outArea == 0.0 || (outArea > 0.0) != (signedArea > 0.0)) return poly
        // 縮めすぎると点対称に裏返って向きが同じまま外へはみ出すことがある（正方形など）。
        // 縮めた点はすべて元の多角形の内側にあるはずなので、外に出たら元に戻す。
        for (o in out) {
            for (i in pts.indices) {
                val p = pts[i]
                val q = pts[(i + 1) % pts.size]
                val cross = (q.x - p.x) * (o.y - p.y) - (q.y - p.y) * (o.x - p.x)
                if (cross * side < -1e-6) return poly
            }
        }
        return out
    }

    /** 軸に平行な長方形（描画用、left < right・top < bottom）。 */
    data class AxisRect(val left: Double, val top: Double, val right: Double, val bottom: Double)

    /**
     * 凸多角形の内側に収まる、軸に平行な長方形（2026-12-29 ユーザー要望: キーが斜めに尖らない）。
     * 外接矩形を重心まわりに縮めて収まる最大の倍率を二分探索で求め、その後に横・縦を
     * それぞれ収まる限り伸ばす。凸なので 4 隅が中にあれば長方形全体が中にある。
     * 多角形が潰れていれば null。
     */
    fun inscribedAxisRect(poly: List<Pt>): AxisRect? {
        if (poly.size < 3) return null
        var area = 0.0
        var cx = 0.0
        var cy = 0.0
        for (i in poly.indices) {
            val p = poly[i]
            val q = poly[(i + 1) % poly.size]
            val c = p.x * q.y - q.x * p.y
            area += c
            cx += (p.x + q.x) * c
            cy += (p.y + q.y) * c
        }
        if (kotlin.math.abs(area) <= 1e-9) return null
        cx /= 3.0 * area
        cy /= 3.0 * area
        val sign = if (area > 0.0) 1.0 else -1.0
        fun inside(x: Double, y: Double): Boolean {
            for (i in poly.indices) {
                val p = poly[i]
                val q = poly[(i + 1) % poly.size]
                val cross = (q.x - p.x) * (y - p.y) - (q.y - p.y) * (x - p.x)
                if (cross * sign < -1e-6) return false
            }
            return true
        }
        val minX = poly.minOf { it.x }
        val maxX = poly.maxOf { it.x }
        val minY = poly.minOf { it.y }
        val maxY = poly.maxOf { it.y }
        // 半幅・半高さ（重心から外接矩形の近い側まで）を上限に探す。
        val hwMax = minOf(cx - minX, maxX - cx)
        val hhMax = minOf(cy - minY, maxY - cy)
        if (hwMax <= 0.0 || hhMax <= 0.0) return null
        fun fits(hw: Double, hh: Double): Boolean =
            inside(cx - hw, cy - hh) && inside(cx + hw, cy - hh) &&
                inside(cx + hw, cy + hh) && inside(cx - hw, cy + hh)
        fun search(lo0: Double, hi0: Double, ok: (Double) -> Boolean): Double {
            var lo = lo0
            var hi = hi0
            if (ok(hi)) return hi
            repeat(24) {
                val mid = (lo + hi) / 2.0
                if (ok(mid)) lo = mid else hi = mid
            }
            return lo
        }
        val s = search(0.0, 1.0) { fits(hwMax * it, hhMax * it) }
        if (s <= 0.0) return null
        var hw = hwMax * s
        var hh = hhMax * s
        hw = search(hw, hwMax) { fits(it, hh) }
        hh = search(hh, hhMax) { fits(hw, it) }
        return AxisRect(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    /** 角丸の1角: [start] から [control]（元の頂点）を制御点に [end] へ二次曲線でつなぐ。 */
    data class RoundedCorner(val start: Pt, val control: Pt, val end: Pt)

    /**
     * 多角形の各頂点を角丸にするための切り取り点。
     * 切り取り量は [radius] を上限に、隣の辺の半分を超えないよう抑える
     * （短い辺でも曲線同士が重ならない）。
     */
    fun roundedPolygonCorners(poly: List<Pt>, radius: Double): List<RoundedCorner> {
        if (poly.size < 3 || radius <= 0.0) return emptyList()
        return poly.indices.map { i ->
            val v = poly[i]
            val prev = poly[(i + poly.size - 1) % poly.size]
            val next = poly[(i + 1) % poly.size]
            val prevLen = hypot(v.x - prev.x, v.y - prev.y)
            val nextLen = hypot(next.x - v.x, next.y - v.y)
            val trim = minOf(radius, prevLen / 2.0, nextLen / 2.0)
            val start = if (prevLen > 1e-9) {
                Pt(v.x - (v.x - prev.x) / prevLen * trim, v.y - (v.y - prev.y) / prevLen * trim)
            } else {
                v
            }
            val end = if (nextLen > 1e-9) {
                Pt(v.x + (next.x - v.x) / nextLen * trim, v.y + (next.y - v.y) / nextLen * trim)
            } else {
                v
            }
            RoundedCorner(start, v, end)
        }
    }

    /** Sutherland–Hodgman: n·p <= c の半平面で多角形を切る。 */
    private fun clipHalfPlane(poly: List<Pt>, nx: Double, ny: Double, c: Double): List<Pt> {
        if (poly.isEmpty()) return poly
        val out = ArrayList<Pt>(poly.size + 1)
        for (i in poly.indices) {
            val cur = poly[i]
            val prev = poly[(i + poly.size - 1) % poly.size]
            val curD = nx * cur.x + ny * cur.y - c
            val prevD = nx * prev.x + ny * prev.y - c
            val curIn = curD <= 0.0
            val prevIn = prevD <= 0.0
            if (curIn != prevIn) {
                val t = prevD / (prevD - curD)
                out += Pt(prev.x + (cur.x - prev.x) * t, prev.y + (cur.y - prev.y) * t)
            }
            if (curIn) out += cur
        }
        return out
    }

    /**
     * ポップアップのセル中心のずれ（セル寸法で正規化）。
     * 学習した方向中心（基本角＋オフセット）の単位ベクトルと基本方向の差。
     * 指が自然に寄る方向へセル自体が寄るので、見た目と判定が一致する。
     */
    fun popupDirectionShift(
        dir: Cardinal,
        keyId: String? = null,
        stage: FlickStage = FlickStage.FIRST,
        keyTypeName: String? = null,
        legacyKeyId: String? = null,
    ): Pt {
        if (dir == Cardinal.TAP) return Pt(0.0, 0.0)
        val base = Math.toRadians(baseAngleDeg(dir))
        val learned = Math.toRadians(
            baseAngleDeg(dir) + directionOffsetDeg(dir, keyId, stage, keyTypeName, legacyKeyId),
        )
        // ずれはセル半分を超えない範囲に抑える（隣セルを潰さない）。
        return Pt(
            (cos(learned) - cos(base)).coerceIn(-0.35, 0.35),
            (sin(learned) - sin(base)).coerceIn(-0.35, 0.35),
        )
    }

    /**
     * 2段階フリックの内部スロットを、実際の指の動きの方向へ読み替える。
     *
     * 割り当て表の2段目は「1段目の方向を含む斜めスロット」で符号化されている。
     * 例: RIGHT + BOTTOM_RIGHT は「右へフリックしてから右下へ」ではなく
     * 「右へフリックしてから下へ曲げる」操作で、2段目の実方向は BOTTOM。
     * 同方向の組（RIGHT + RIGHT、斜め同士も含む）は曲げていないので
     * 1段階フリックであり、null を返す。
     */
    fun actualSecondDirection(first: Cardinal, slot: Cardinal): Cardinal? = when {
        first == slot -> null
        first == Cardinal.RIGHT && slot == Cardinal.BOTTOM_RIGHT -> Cardinal.BOTTOM
        first == Cardinal.RIGHT && slot == Cardinal.TOP_RIGHT -> Cardinal.TOP
        first == Cardinal.LEFT && slot == Cardinal.BOTTOM_LEFT -> Cardinal.BOTTOM
        first == Cardinal.LEFT && slot == Cardinal.TOP_LEFT -> Cardinal.TOP
        first == Cardinal.TOP && slot == Cardinal.TOP_RIGHT -> Cardinal.RIGHT
        first == Cardinal.TOP && slot == Cardinal.TOP_LEFT -> Cardinal.LEFT
        first == Cardinal.BOTTOM && slot == Cardinal.BOTTOM_RIGHT -> Cardinal.RIGHT
        first == Cardinal.BOTTOM && slot == Cardinal.BOTTOM_LEFT -> Cardinal.LEFT
        else -> slot
    }

    val CARDINAL_DIRECTIONS: Set<Cardinal> = setOf(
        Cardinal.LEFT, Cardinal.TOP, Cardinal.RIGHT, Cardinal.BOTTOM,
    )
    val ALL_DIRECTIONS: Set<Cardinal> = Cardinal.entries.filter { it != Cardinal.TAP }.toSet()

    /** 固定判定（シャドー比較・セットアップの合否用）。候補方向の中で最も近い中心を選ぶ。 */
    fun fixedCardinal(
        dx: Double, dy: Double, threshold: Double,
        candidates: Set<Cardinal> = CARDINAL_DIRECTIONS,
    ): Cardinal {
        if (hypot(dx, dy) < threshold) return Cardinal.TAP
        val angle = Math.toDegrees(atan2(dy, dx))
        return candidates.filter { it != Cardinal.TAP }
            .maxByOrNull { cos(Math.toRadians(angle - baseAngleDeg(it))) }
            ?: Cardinal.TAP
    }

    fun recordShadowDirection(
        dx: Double, dy: Double, threshold: Double, keyId: String?,
        keyTypeName: String? = null, legacyKeyId: String? = null,
    ) {
        if (mode == Mode.OFF) return
        val fixed = fixedCardinal(dx, dy, threshold)
        if (fixed == Cardinal.TAP) return
        val adapted = classifyCardinal(
            dx, dy, threshold, keyId,
            keyTypeName = keyTypeName, legacyKeyId = legacyKeyId,
        )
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
        /** 実キーボード上の位置・大きさ・種別。配置自由でも補間できる領域モデルの入力。 */
        val normalizedCenterX: Double = 0.5,
        val normalizedCenterY: Double = 0.5,
        val normalizedWidth: Double = 0.2,
        val normalizedHeight: Double = 0.2,
        val keyTypeName: String = "NORMAL",
        val legacyKeyId: String? = null,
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
        val valid = samples.filter { hypot(it.dxNorm, it.dyNorm) <= 0.6 }
        if (valid.size < 12) {
            return CalibrationResult(false, 0, 0.0, "samples<12")
        }
        val byKey = valid.groupBy { it.keyId }
        val meanOffset = valid.map { hypot(it.dxNorm, it.dyNorm) }.average()
        synchronized(lock) {
            // 1) 領域モデル: 代表キーから位置依存のずれを学ぶ（未提示キー・配置変更へ補間）。
            regionalModel = fitRegionalModelLocked(valid)
            // 2) 個別残差: 領域モデルで説明できない分だけを、強く縮小してキー別に残す。
            for ((keyId, list) in byKey) {
                val residualDx = list.map {
                    it.dxNorm - regionalModel.predictDx(it.normalizedCenterX, it.normalizedCenterY)
                }.average()
                val residualDy = list.map {
                    it.dyNorm - regionalModel.predictDy(it.normalizedCenterX, it.normalizedCenterY)
                }.average()
                val shrink = list.size / (list.size + 6.0)
                val shape = pendingShapes.getOrPut(keyId) {
                    shapes[keyId]?.copy() ?: KeyShape()
                }
                shape.centerDx = (residualDx * shrink).coerceIn(-0.18, 0.18)
                shape.centerDy = (residualDy * shrink).coerceIn(-0.18, 0.18)
                val meanDx = list.map { it.dxNorm }.average()
                val meanDy = list.map { it.dyNorm }.average()
                val spread = list.map {
                    hypot(it.dxNorm - meanDx, it.dyNorm - meanDy)
                }.average()
                shape.sizeWeight = (0.9 + spread * 0.7).coerceIn(MIN_SIZE_WEIGHT, MAX_SIZE_WEIGHT)
                shape.samples += list.size
                if (list.size >= 4 && hypot(meanDx, meanDy) > 0.05) {
                    shape.tiltDeg = (Math.toDegrees(atan2(meanDy, meanDx)) * 0.15)
                        .coerceIn(-25.0, 25.0)
                }
            }
            // 3) 方向: 全体（段階別）→種別→個別キーの階層で学習する。
            for (sample in valid) {
                if (sample.direction != Cardinal.TAP) {
                    learnDirectionOffsetLocked(
                        sample.keyId, sample.direction, FlickStage.FIRST,
                        sample.flickDxNorm, sample.flickDyNorm, weight = 0.35,
                        keyTypeName = sample.keyTypeName,
                    )
                }
                val second = sample.secondDirection
                if (second != null && second != Cardinal.TAP) {
                    learnDirectionOffsetLocked(
                        sample.keyId, second, FlickStage.SECOND,
                        sample.secondFlickDxNorm, sample.secondFlickDyNorm, weight = 0.35,
                        keyTypeName = sample.keyTypeName,
                    )
                }
            }
            calibrations++
        }
        applyPending()
        return CalibrationResult(true, byKey.size, meanOffset, "ok")
    }

    /** リッジ回帰で中心ずれの位置依存性を推定する（lock 保持前提）。 */
    private fun fitRegionalModelLocked(samples: List<CalibrationSample>): RegionalModel {
        // 特徴 [1, x-0.5, y-0.5]。位置のばらつきが無い旧サンプルでは定数項だけになる。
        val lambda = 2.0
        val a = Array(3) { DoubleArray(3) }
        val bx = DoubleArray(3)
        val by = DoubleArray(3)
        for (sample in samples) {
            val f = doubleArrayOf(
                1.0,
                sample.normalizedCenterX.coerceIn(0.0, 1.0) - 0.5,
                sample.normalizedCenterY.coerceIn(0.0, 1.0) - 0.5,
            )
            for (i in 0..2) {
                for (j in 0..2) a[i][j] += f[i] * f[j]
                bx[i] += f[i] * sample.dxNorm
                by[i] += f[i] * sample.dyNorm
            }
        }
        for (i in 0..2) a[i][i] += if (i == 0) 1.0 else lambda
        fun solve(rhs: DoubleArray): DoubleArray {
            val m = Array(3) { i -> doubleArrayOf(a[i][0], a[i][1], a[i][2], rhs[i]) }
            for (col in 0..2) {
                val pivot = (col..2).maxByOrNull { kotlin.math.abs(m[it][col]) } ?: col
                val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
                val div = m[col][col].takeIf { kotlin.math.abs(it) > 1e-9 } ?: return DoubleArray(3)
                for (j in col..3) m[col][j] /= div
                for (row in 0..2) {
                    if (row == col) continue
                    val factor = m[row][col]
                    for (j in col..3) m[row][j] -= factor * m[col][j]
                }
            }
            return doubleArrayOf(
                m[0][3].coerceIn(-0.3, 0.3),
                m[1][3].coerceIn(-0.5, 0.5),
                m[2][3].coerceIn(-0.5, 0.5),
            )
        }
        val meanDx = samples.map { it.dxNorm }.average()
        val meanDy = samples.map { it.dyNorm }.average()
        val spread = samples.map { hypot(it.dxNorm - meanDx, it.dyNorm - meanDy) }.average()
        return RegionalModel(
            dx = solve(bx),
            dy = solve(by),
            sizeWeight = (0.92 + spread * 0.6).coerceIn(MIN_SIZE_WEIGHT, MAX_SIZE_WEIGHT),
            samples = samples.size,
        )
    }

    /**
     * 方向オフセットを全体・種別・個別の階層で更新する（lock 保持前提）。
     *
     * 残差学習: 各階層は「diff 全体」ではなく「他階層で説明できない残り」を学ぶ。
     * 旧方式は3階層がそれぞれ diff へ寄るため合算が過補正し、真のずれ6°でも
     * 総量が9–11°に達して総量上限12°だけが砦になっていた。残差化すると
     * 合算は diff へ収束し、上限は異常値の最後の歯止めに戻る。
     * diff 自体はクランプしない（ノイズの大きい diff を先に丸めると
     * EMA の到達点が0側へ偏って過小補正になる。合成で確認済み）。
     */
    private fun learnDirectionOffsetLocked(
        keyId: String, dir: Cardinal, stage: FlickStage,
        flickDxNorm: Double, flickDyNorm: Double, weight: Double,
        keyTypeName: String? = null,
    ) {
        if (dir == Cardinal.TAP || hypot(flickDxNorm, flickDyNorm) < 0.1) return
        val angle = Math.toDegrees(atan2(flickDyNorm, flickDxNorm))
        var diff = angle - baseAngleDeg(dir)
        while (diff > 180) diff -= 360
        while (diff < -180) diff += 360
        // 基本角から30°以上ずれたサンプルは、別方向・2段階フリックの
        // 合計移動など「意図した方向」の証拠にならないので教師にしない。
        if (kotlin.math.abs(diff) > 30) {
            guardRejectedAngle++
            return
        }
        // 反映は pending 経由（セッション境界）で、打鍵中の自己強化を断つ。
        val pendingStage = pendingStageDirOffsetDeg
            ?: HashMap(stageDirOffsetDeg).also { pendingStageDirOffsetDeg = it }
        val pendingType = pendingTypeDirOffsetDeg
            ?: HashMap(typeDirOffsetDeg).also { pendingTypeDirOffsetDeg = it }
        val pendingKey = pendingKeyDirOffsetDeg
            ?: HashMap(keyDirOffsetDeg).also { pendingKeyDirOffsetDeg = it }
        val stageKey = "${stage.name}|${dir.name}"
        val typeKey = keyTypeName?.takeIf { it.isNotBlank() }
            ?.let { "$it|${stage.name}|${dir.name}" }
        val keyKey = "$keyId|${stage.name}|${dir.name}"
        // 2段目が未学習の間、判定は1段目の値をフォールバックで使う。
        // 2段目を初めて学ぶときは1段目の現在値で種付けしてから残差を学び、
        // 「フォールバック分＋新規学習分」の二重計上による跳ねを防ぐ。
        if (stage == FlickStage.SECOND) {
            fun seed(map: HashMap<String, Double>, secondKey: String, firstKey: String) {
                if (secondKey !in map) map[firstKey]?.let { map[secondKey] = it }
            }
            seed(pendingStage, stageKey, "${FlickStage.FIRST.name}|${dir.name}")
            if (typeKey != null) {
                seed(
                    pendingType, typeKey,
                    "$keyTypeName|${FlickStage.FIRST.name}|${dir.name}",
                )
            }
            seed(pendingKey, keyKey, "$keyId|${FlickStage.FIRST.name}|${dir.name}")
        }
        val legacy = pendingDirOffsetDeg?.get(dir) ?: dirOffsetDeg[dir] ?: 0.0
        var stageCur = pendingStage[stageKey] ?: 0.0
        var typeCur = typeKey?.let { pendingType[it] } ?: 0.0
        var keyCur = pendingKey[keyKey] ?: 0.0
        // 粗い階層から順に、他階層の現在値を引いた残差へ EMA で寄せる。
        fun residualUpdate(cur: Double, others: Double, w: Double, cap: Double): Double =
            (cur * (1 - w) + (diff - others) * w).coerceIn(-cap, cap)
        stageCur = residualUpdate(
            stageCur, legacy + typeCur + keyCur, weight * 0.35, cap = 6.0,
        )
        pendingStage[stageKey] = stageCur
        if (typeKey != null) {
            typeCur = residualUpdate(
                typeCur, legacy + stageCur + keyCur, weight * 0.5, cap = 8.0,
            )
            pendingType[typeKey] = typeCur
        }
        keyCur = residualUpdate(
            keyCur, legacy + stageCur + typeCur, weight, cap = 12.0,
        )
        pendingKey[keyKey] = keyCur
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
        normalizedCenterX: Double = 0.5,
        normalizedCenterY: Double = 0.5,
        keyTypeName: String? = null,
        firstDirection: Cardinal? = null,
    ) {
        if (!onlineLearning || keyId.isNullOrEmpty()) return
        if (hypot(dxNorm, dyNorm) > 0.6) return
        // 見た目変形ONでは閉ループ漂いを避けるため日常学習を減衰させる。
        val damp = if (visualMorph) VISUAL_MORPH_LEARNING_DAMP else 1.0
        val pull = if (visualMorph) VISUAL_MORPH_PRIOR_PULL else PRIOR_PULL
        val alpha = (if (correction) 0.25 else 0.03) * damp
        synchronized(lock) {
            val s = pendingShapes.getOrPut(keyId) { shapes[keyId]?.copy() ?: KeyShape() }
            // 領域モデルで説明できる分を除いた残差だけを個別キーへ学習する。
            val residualDx = dxNorm - regionalModel.predictDx(normalizedCenterX, normalizedCenterY)
            val residualDy = dyNorm - regionalModel.predictDy(normalizedCenterX, normalizedCenterY)
            s.centerDx = ((s.centerDx * (1 - alpha) + residualDx * alpha) * pull)
                .coerceIn(-0.2, 0.2)
            s.centerDy = ((s.centerDy * (1 - alpha) + residualDy * alpha) * pull)
                .coerceIn(-0.2, 0.2)
            s.samples++
            if (hypot(flickDxNorm, flickDyNorm) >= 0.25) {
                // 意図した方向が明示された場合だけ方向を学ぶ。
                // 開始→終了の合計移動だけでは、2段階フリック（右→下など）の
                // 斜め移動を1方向の癖と誤学習し、方向セクターが潰れる。
                val dir = firstDirection?.takeIf { it != Cardinal.TAP }
                if (dir == null) {
                    guardRejectedUnknownDirection++
                } else {
                    learnDirectionOffsetLocked(
                        keyId, dir, FlickStage.FIRST, flickDxNorm, flickDyNorm,
                        weight = alpha, keyTypeName = keyTypeName,
                    )
                }
            }
            // 2段階フリックの2段目も段階別に学習する（呼び出し側が渡した場合のみ）。
            if (secondDirection != null && secondDirection != Cardinal.TAP &&
                hypot(secondFlickDxNorm, secondFlickDyNorm) >= 0.25
            ) {
                learnDirectionOffsetLocked(
                    keyId, secondDirection, FlickStage.SECOND,
                    secondFlickDxNorm, secondFlickDyNorm, weight = alpha,
                    keyTypeName = keyTypeName,
                )
            }
            learnedGestures++
            if (correction) correctionGestures++
        }
    }

    /**
     * 修正検出（[KeyCorrectionDetector]）からの弱い教師。
     * 「打ち直し先のキーを狙っていたのに元のタッチが別判定された」証拠だが、
     * 言い換えとの区別は完全ではないため、証拠の強さ [KeyCorrectionDetector.Teacher.weight]
     * で反映量を絞り、目標も裾サンプルに引っ張られない範囲へ丸める。
     * 日常学習スイッチがオフの間は集計だけして形は変えない（影で検出率を測れる）。
     * 誤教師1件の中心移動は最大でも約0.02キー寸法（旧方式の約1/5）。
     */
    fun learnFromCorrection(teacher: KeyCorrectionDetector.Teacher) {
        synchronized(lock) { correctionsDetected++ }
        if (!onlineLearning) return
        // 目標を±0.30に丸める（隣キー中心から遠いタッチで引っ張りすぎない）。
        val dx = teacher.dxNorm.coerceIn(-0.30, 0.30)
        val dy = teacher.dyNorm.coerceIn(-0.30, 0.30)
        val damp = if (visualMorph) VISUAL_MORPH_LEARNING_DAMP else 1.0
        val pull = if (visualMorph) VISUAL_MORPH_PRIOR_PULL else PRIOR_PULL
        val weight = teacher.weight.coerceIn(0.1, 0.6)
        synchronized(lock) {
            val s = pendingShapes.getOrPut(teacher.intendedKeyId) {
                shapes[teacher.intendedKeyId]?.copy() ?: KeyShape()
            }
            val alpha = 0.15 * weight * damp
            val residualDx = dx - regionalModel.predictDx(
                teacher.normalizedCenterX, teacher.normalizedCenterY,
            )
            val residualDy = dy - regionalModel.predictDy(
                teacher.normalizedCenterX, teacher.normalizedCenterY,
            )
            s.centerDx = ((s.centerDx * (1 - alpha) + residualDx * alpha) * pull)
                .coerceIn(-0.2, 0.2)
            s.centerDy = ((s.centerDy * (1 - alpha) + residualDy * alpha) * pull)
                .coerceIn(-0.2, 0.2)
            s.samples++
            if (teacher.sameKeyDirectionFix &&
                teacher.intendedDirection != Cardinal.TAP &&
                hypot(teacher.flickDxNorm, teacher.flickDyNorm) >= 0.25
            ) {
                learnDirectionOffsetLocked(
                    teacher.intendedKeyId, teacher.intendedDirection, FlickStage.FIRST,
                    teacher.flickDxNorm, teacher.flickDyNorm,
                    weight = 0.2 * weight * damp,
                    keyTypeName = teacher.keyTypeName,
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
        pendingDirOffsetDeg?.let { dirOffsetDeg.clear(); dirOffsetDeg.putAll(it) }
        pendingKeyDirOffsetDeg?.let { keyDirOffsetDeg.clear(); keyDirOffsetDeg.putAll(it) }
        pendingStageDirOffsetDeg?.let {
            stageDirOffsetDeg.clear(); stageDirOffsetDeg.putAll(it)
        }
        pendingTypeDirOffsetDeg?.let { typeDirOffsetDeg.clear(); typeDirOffsetDeg.putAll(it) }
        pendingDirOffsetDeg = null; pendingKeyDirOffsetDeg = null
        pendingStageDirOffsetDeg = null; pendingTypeDirOffsetDeg = null
    }

    // ---- 永続化（パラメータのみ、文字列・順序・時刻なし） ----

    fun serialize(): String = synchronized(lock) {
        val sb = StringBuilder()
        sb.appendLine("adaptive_key_shape v2 tilt=$globalTiltDeg")
        sb.appendLine(
            "region ${regionalModel.dx[0]} ${regionalModel.dx[1]} ${regionalModel.dx[2]} " +
                "${regionalModel.dy[0]} ${regionalModel.dy[1]} ${regionalModel.dy[2]} " +
                "${regionalModel.sizeWeight} ${regionalModel.samples}"
        )
        for ((id, s) in shapes.toSortedMap()) {
            sb.appendLine(
                "key $id ${s.centerDx} ${s.centerDy} ${s.sizeWeight} ${s.tiltDeg} ${s.samples}"
            )
        }
        for ((k, v) in keyDirOffsetDeg.toSortedMap()) sb.appendLine("dir $k $v")
        for ((k, v) in stageDirOffsetDeg.toSortedMap()) sb.appendLine("stagedir $k $v")
        for ((k, v) in typeDirOffsetDeg.toSortedMap()) sb.appendLine("typedir $k $v")
        sb.toString().trimEnd()
    }

    fun deserialize(text: String) = synchronized(lock) {
        shapes.clear(); pendingShapes.clear(); keyDirOffsetDeg.clear()
        stageDirOffsetDeg.clear(); typeDirOffsetDeg.clear(); regionalModel = RegionalModel()
        pendingDirOffsetDeg = null; pendingKeyDirOffsetDeg = null
        pendingStageDirOffsetDeg = null; pendingTypeDirOffsetDeg = null
        for (line in text.lineSequence()) {
            val parts = line.split(' ')
            when {
                line.startsWith("adaptive_key_shape") ->
                    globalTiltDeg = line.substringAfter("tilt=", "0").toDoubleOrNull() ?: 0.0
                // 旧プロファイルが暴走していても、読み込み時点で安全範囲へ戻す。
                parts.size == 7 && parts[0] == "key" -> shapes[parts[1]] = KeyShape(
                    centerDx = (parts[2].toDoubleOrNull() ?: 0.0).coerceIn(-0.2, 0.2),
                    centerDy = (parts[3].toDoubleOrNull() ?: 0.0).coerceIn(-0.2, 0.2),
                    sizeWeight = (parts[4].toDoubleOrNull() ?: 1.0)
                        .coerceIn(MIN_SIZE_WEIGHT, MAX_SIZE_WEIGHT),
                    tiltDeg = (parts[5].toDoubleOrNull() ?: 0.0).coerceIn(-20.0, 20.0),
                    samples = parts[6].toIntOrNull() ?: 0,
                )
                parts.size == 9 && parts[0] == "region" -> regionalModel = RegionalModel(
                    dx = doubleArrayOf(
                        (parts[1].toDoubleOrNull() ?: 0.0).coerceIn(-0.3, 0.3),
                        (parts[2].toDoubleOrNull() ?: 0.0).coerceIn(-0.5, 0.5),
                        (parts[3].toDoubleOrNull() ?: 0.0).coerceIn(-0.5, 0.5),
                    ),
                    dy = doubleArrayOf(
                        (parts[4].toDoubleOrNull() ?: 0.0).coerceIn(-0.3, 0.3),
                        (parts[5].toDoubleOrNull() ?: 0.0).coerceIn(-0.5, 0.5),
                        (parts[6].toDoubleOrNull() ?: 0.0).coerceIn(-0.5, 0.5),
                    ),
                    sizeWeight = (parts[7].toDoubleOrNull() ?: 1.0)
                        .coerceIn(MIN_SIZE_WEIGHT, MAX_SIZE_WEIGHT),
                    samples = parts[8].toIntOrNull() ?: 0,
                )
                parts.size == 3 && parts[0] == "stagedir" ->
                    stageDirOffsetDeg[parts[1]] =
                        (parts[2].toDoubleOrNull() ?: 0.0).coerceIn(-6.0, 6.0)
                parts.size == 3 && parts[0] == "typedir" ->
                    typeDirOffsetDeg[parts[1]] =
                        (parts[2].toDoubleOrNull() ?: 0.0).coerceIn(-8.0, 8.0)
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
                        (parts[2].toDoubleOrNull() ?: 0.0).coerceIn(-12.0, 12.0)
                }
            }
        }
    }

    /** 評価用集計（数字のみ）。would_change 率が壊しリスクの先行指標。 */
    fun summary(): String = synchronized(lock) {
        val sb = StringBuilder()
        sb.appendLine("adaptive key shape (aggregates only, no text/order/time)")
        sb.appendLine("mode=$mode online_learning=$onlineLearning visual_morph=$visualMorph keys=${shapes.size}")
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
            "regional_samples=${regionalModel.samples} regional_dx=" +
                regionalModel.dx.joinToString(",") { "%.3f".format(it) } +
                " regional_dy=" + regionalModel.dy.joinToString(",") { "%.3f".format(it) }
        )
        sb.appendLine(
            "dir_offsets_first=${keyDirOffsetDeg.keys.count { "|FIRST|" in it }} " +
                "dir_offsets_second=${keyDirOffsetDeg.keys.count { "|SECOND|" in it }}"
        )
        val maxCenter = shapes.values.maxOfOrNull {
            hypot(it.centerDx, it.centerDy)
        } ?: 0.0
        val maxDir = (keyDirOffsetDeg.values + typeDirOffsetDeg.values +
            stageDirOffsetDeg.values).maxOfOrNull { kotlin.math.abs(it) } ?: 0.0
        sb.appendLine(
            "guard_rejected_unknown_direction=$guardRejectedUnknownDirection " +
                "guard_rejected_angle=$guardRejectedAngle " +
                "guard_clamped_offset=$guardClampedOffset " +
                "max_center_offset=${"%.3f".format(maxCenter)} " +
                "max_dir_offset_deg=${"%.1f".format(maxDir)} " +
                "pending_dir=${pendingKeyDirOffsetDeg?.size ?: 0}"
        )
        sb.appendLine(
            "learned=$learnedGestures corrections=$correctionGestures calibrations=$calibrations " +
                "corrections_detected=$correctionsDetected corrections_learned=$correctionsLearned"
        )
        sb.appendLine(KeyCorrectionDetector.statsLine())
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
