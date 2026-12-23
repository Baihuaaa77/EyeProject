package com.zkyjss.strabismuslab

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp

// 保持原始物理遮挡范围，中心不再随白灯消失。暗对照不调用此绘制。
internal fun DrawScope.drawNearFocus(radius: Float) {
    if (radius >= 2.dp.toPx()) drawCircle(LabColors.stimulusBlack, radius)
    val core = if (radius >= 4.dp.toPx()) 2.dp.toPx() else 1.25.dp.toPx()
    drawCircle(LabColors.accent.copy(alpha = 0.85f), core)
}

internal fun DrawScope.drawCoverFocus(mid: Offset, radius: Float) {
    if (radius <= 0f) return
    drawCircle(LabColors.accent.copy(alpha = 0.78f), radius, mid)
    drawCircle(LabColors.stimulusBlack, radius * 0.62f, mid)
    drawCircle(LabColors.accent, radius * 0.26f, mid)
}
