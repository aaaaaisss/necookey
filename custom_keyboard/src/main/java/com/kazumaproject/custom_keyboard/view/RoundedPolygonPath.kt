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
 * 角はどれも少しだけ丸める。短い辺（[minEdgePx] 未満）とほぼ直線の頂点を先に間引くので、
 * 細かい頂点のせいで一部の角だけ尖る・一部だけ大きく丸まる、ということが起きない。
 * ポップアップは [roundedCellPath] のまま（見た目を変えない）。
 */
internal fun stoneCellPath(
    polygon: List<AdaptiveKeyShape.Pt>,
    insetPx: Float,
    cornerRadiusPx: Float,
    minEdgePx: Float,
    reuse: Path = Path(),
): Path {
    val inset = simplifyPolygon(
        AdaptiveKeyShape.insetConvexPolygon(polygon, insetPx.toDouble()),
        minEdgePx.toDouble(),
    )
    reuse.reset()
    if (inset.size < 3) return reuse
    val corners = AdaptiveKeyShape.roundedPolygonCorners(
        inset, cornerRadiusPx.toDouble() * QUAD_CORNER_COMPENSATION,
    )
    reuse.moveTo(corners[0].start.x.toFloat(), corners[0].start.y.toFloat())
    for (i in corners.indices) {
        val c = corners[i]
        reuse.quadTo(c.control.x.toFloat(), c.control.y.toFloat(), c.end.x.toFloat(), c.end.y.toFloat())
        val next = corners[(i + 1) % corners.size]
        reuse.lineTo(next.start.x.toFloat(), next.start.y.toFloat())
    }
    reuse.close()
    return reuse
}

/** 短い辺の端点を中点にまとめ、ほぼ一直線（曲がり 8° 未満）の頂点を落とす。3 点未満にはしない。 */
internal fun simplifyPolygon(poly: List<AdaptiveKeyShape.Pt>, minEdge: Double): List<AdaptiveKeyShape.Pt> {
    var pts = poly
    var changed = true
    while (changed && pts.size > 3) {
        changed = false
        // 短い辺を 1 本ずつ潰す
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            if (kotlin.math.hypot(b.x - a.x, b.y - a.y) < minEdge) {
                val m = AdaptiveKeyShape.Pt((a.x + b.x) / 2.0, (a.y + b.y) / 2.0)
                val out = ArrayList<AdaptiveKeyShape.Pt>(pts.size - 1)
                for (j in pts.indices) {
                    when (j) {
                        i -> out += m
                        (i + 1) % pts.size -> Unit
                        else -> out += pts[j]
                    }
                }
                pts = out
                changed = true
                break
            }
        }
        if (changed || pts.size <= 3) continue
        for (i in pts.indices) {
            val p = pts[(i + pts.size - 1) % pts.size]
            val v = pts[i]
            val n = pts[(i + 1) % pts.size]
            val ax = v.x - p.x; val ay = v.y - p.y
            val bx = n.x - v.x; val by = n.y - v.y
            val la = kotlin.math.hypot(ax, ay); val lb = kotlin.math.hypot(bx, by)
            if (la < 1e-9 || lb < 1e-9) continue
            val cos = (ax * bx + ay * by) / (la * lb)
            if (cos > kotlin.math.cos(Math.toRadians(8.0))) {
                pts = pts.filterIndexed { j, _ -> j != i }
                changed = true
                break
            }
        }
    }
    return pts
}
