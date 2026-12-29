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
    val corners = AdaptiveKeyShape.roundedPolygonCorners(inset, cornerRadiusPx.toDouble())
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
