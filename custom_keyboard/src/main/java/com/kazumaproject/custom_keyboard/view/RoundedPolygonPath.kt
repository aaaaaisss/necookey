package com.kazumaproject.custom_keyboard.view

import android.graphics.Path

/**
 * 適応キー形状のセル（power diagram の凸多角形）を、等間隔の狭い隙間と
 * 角丸のあるキーとして描くための Path。2026-12-29 からはセルに収まる軸平行の
 * 角丸長方形で描く（多角形のままの描画は長方形が取れないときの予備）。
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
    // 2026-12-29 ユーザー要望: セルの形のまま描くと斜めの辺・鋭い角で尖って見えるので、
    // セルに収まる軸平行の角丸長方形で描く（判定はセルのまま、見た目だけ通常キーと同じ形）。
    AdaptiveKeyShape.inscribedAxisRect(inset)?.let { r ->
        reuse.reset()
        val w = (r.right - r.left).toFloat()
        val h = (r.bottom - r.top).toFloat()
        val radius = minOf(cornerRadiusPx, w / 2f, h / 2f)
        reuse.addRoundRect(
            r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(),
            radius, radius, Path.Direction.CW,
        )
        return reuse
    }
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
