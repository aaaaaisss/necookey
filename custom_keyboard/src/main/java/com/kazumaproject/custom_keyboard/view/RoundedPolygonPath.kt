package com.kazumaproject.custom_keyboard.view

import android.graphics.Path

/**
 * 適応キー形状のセル（power diagram の凸多角形）を、等間隔の狭い隙間と
 * 角丸のあるキーとして描くための Path。
 *
 * セル同士は境界を共有するので、各セルを [insetPx] だけ内側へ縮めれば
 * 隣との隙間はどこも 2×[insetPx] で等しくなる。角は二次曲線で丸める。
 * 直線タイルのまま隙間ゼロで満たすと直線的になる、という実機フィードバック対応。
 */
internal fun roundedCellPath(
    polygon: List<AdaptiveKeyShape.Pt>,
    insetPx: Float,
    cornerRadiusPx: Float,
    reuse: Path = Path(),
): Path {
    val inset = AdaptiveKeyShape.insetConvexPolygon(polygon, insetPx.toDouble())
    // 二次曲線（制御点=頂点）は同じ切り取り量でも円弧より角が残る。
    // 直角では実効半径が切り取り量の約 0.85 倍になるので、その分だけ
    // 切り取り量を増やして、通常キーの角丸半径と見た目を揃える。
    val corners = AdaptiveKeyShape.roundedPolygonCorners(
        inset, cornerRadiusPx.toDouble() * QUAD_CORNER_COMPENSATION
    )
    reuse.reset()
    if (corners.isEmpty()) {
        if (inset.isNotEmpty()) {
            reuse.moveTo(inset[0].x.toFloat(), inset[0].y.toFloat())
            for (i in 1 until inset.size) {
                reuse.lineTo(inset[i].x.toFloat(), inset[i].y.toFloat())
            }
            reuse.close()
        }
        return reuse
    }
    reuse.moveTo(corners[0].start.x.toFloat(), corners[0].start.y.toFloat())
    for (i in corners.indices) {
        val corner = corners[i]
        reuse.quadTo(
            corner.control.x.toFloat(), corner.control.y.toFloat(),
            corner.end.x.toFloat(), corner.end.y.toFloat(),
        )
        val next = corners[(i + 1) % corners.size]
        reuse.lineTo(next.start.x.toFloat(), next.start.y.toFloat())
    }
    reuse.close()
    return reuse
}

/** 二次曲線の角を円弧の半径と同じ見た目にする補正係数。 */
private const val QUAD_CORNER_COMPENSATION: Double = 1.17

/**
 * 本体キー用（2026-12-29 ユーザー要望「石垣みたいに」）: セルの多角形の形は保ち、隙間は等間隔、
 * 角はどれも少しだけ丸める。短い辺とほぼ直線の頂点は先に間引く（頂点を落とすだけなので
 * 凸多角形は内側に縮むだけで、隣との隙間が狭くなることはない）。
 * キーボード外枠の角（[outerCorners]）に接する角だけは外枠と同心の大きい半径 [outerRadiusPx] にする。
 * ポップアップは [roundedCellPath] のまま（見た目を変えない）。
 */
internal fun stoneCellPath(
    polygon: List<AdaptiveKeyShape.Pt>,
    insetPx: Float,
    cornerRadiusPx: Float,
    minEdgePx: Float,
    outerCorners: List<AdaptiveKeyShape.Pt> = emptyList(),
    outerRadiusPx: Float = cornerRadiusPx,
    outerReachPx: Float = 0f,
    reuse: Path = Path(),
): Path {
    val pts = simplifyPolygon(
        AdaptiveKeyShape.insetConvexPolygon(polygon, insetPx.toDouble()),
        minEdgePx.toDouble(),
    )
    reuse.reset()
    if (pts.size < 3) return reuse
    val n = pts.size
    val starts = ArrayList<AdaptiveKeyShape.Pt>(n)
    val ends = ArrayList<AdaptiveKeyShape.Pt>(n)
    for (i in 0 until n) {
        val v = pts[i]
        val prev = pts[(i + n - 1) % n]
        val next = pts[(i + 1) % n]
        val nearOuter = outerCorners.any {
            kotlin.math.hypot(it.x - v.x, it.y - v.y) <= outerReachPx.toDouble()
        }
        val r = (if (nearOuter) outerRadiusPx else cornerRadiusPx).toDouble() * QUAD_CORNER_COMPENSATION
        val pl = kotlin.math.hypot(v.x - prev.x, v.y - prev.y)
        val nl = kotlin.math.hypot(next.x - v.x, next.y - v.y)
        val t = minOf(r, pl / 2.0, nl / 2.0)
        starts += if (pl > 1e-9) AdaptiveKeyShape.Pt(v.x - (v.x - prev.x) / pl * t, v.y - (v.y - prev.y) / pl * t) else v
        ends += if (nl > 1e-9) AdaptiveKeyShape.Pt(v.x + (next.x - v.x) / nl * t, v.y + (next.y - v.y) / nl * t) else v
    }
    reuse.moveTo(starts[0].x.toFloat(), starts[0].y.toFloat())
    for (i in 0 until n) {
        reuse.quadTo(pts[i].x.toFloat(), pts[i].y.toFloat(), ends[i].x.toFloat(), ends[i].y.toFloat())
        val ns = starts[(i + 1) % n]
        reuse.lineTo(ns.x.toFloat(), ns.y.toFloat())
    }
    reuse.close()
    return reuse
}

/** 短い辺の片方の頂点（角度がより緩い方）と、ほぼ一直線（曲がり 8° 未満）の頂点を落とす。3 点未満にはしない。 */
internal fun simplifyPolygon(poly: List<AdaptiveKeyShape.Pt>, minEdge: Double): List<AdaptiveKeyShape.Pt> {
    fun turnCos(pts: List<AdaptiveKeyShape.Pt>, i: Int): Double {
        val p = pts[(i + pts.size - 1) % pts.size]
        val v = pts[i]
        val n = pts[(i + 1) % pts.size]
        val ax = v.x - p.x; val ay = v.y - p.y
        val bx = n.x - v.x; val by = n.y - v.y
        val la = kotlin.math.hypot(ax, ay); val lb = kotlin.math.hypot(bx, by)
        if (la < 1e-9 || lb < 1e-9) return 1.0
        return (ax * bx + ay * by) / (la * lb)
    }
    var pts = poly
    val straight = kotlin.math.cos(Math.toRadians(8.0))
    var changed = true
    while (changed && pts.size > 3) {
        changed = false
        for (i in pts.indices) {
            val j = (i + 1) % pts.size
            val a = pts[i]
            val b = pts[j]
            if (kotlin.math.hypot(b.x - a.x, b.y - a.y) < minEdge) {
                // 曲がりの小さい（直線に近い）方を落とす
                val drop = if (turnCos(pts, i) >= turnCos(pts, j)) i else j
                pts = pts.filterIndexed { k, _ -> k != drop }
                changed = true
                break
            }
        }
        if (changed || pts.size <= 3) continue
        for (i in pts.indices) {
            if (turnCos(pts, i) > straight) {
                pts = pts.filterIndexed { k, _ -> k != i }
                changed = true
                break
            }
        }
    }
    return pts
}
