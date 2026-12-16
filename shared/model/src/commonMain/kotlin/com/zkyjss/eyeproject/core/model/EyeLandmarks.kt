package com.zkyjss.eyeproject.core.model

/**
 * 单只眼睛的疲劳检测关键点。
 *
 * @param label 眼睛标识（LEFT / RIGHT）
 * @param earPoints 用于 EAR 眨眼检测的 6 个点（p1..p6，像素坐标）
 * @param irisPoints 虹膜 5 个关键点（中心 + 4 边界，像素坐标）
 * @param irisDiameterPx 原始关键点直径（像素），保留给眼位光学、眨眼与诊断
 * @param refinedIrisDiameterPx 当前帧可见虹膜的精修直径，用于测距和单眼零位。无可靠边缘时为 0。
 */
data class EyeLandmarks(
    val label: String,
    val earPoints: List<Point2f>,
    val irisPoints: List<Point2f>,
    val irisDiameterPx: Float,
    val refinedIrisDiameterPx: Float = 0f,
    /** 与精修直径配对的左右边缘中点，遮盖标定时避免拿被遮眼补全的中心作参考。 */
    val refinedIrisCenterX: Float? = null,
    /** 与单眼标定中心配套，复查结果不得改变测距直径。 */
    val calibrationIrisDiameterPx: Float = refinedIrisDiameterPx,
) {
    /** 缺少边缘时回退到本帧模型值，不沿用上一次读数。可见性仍由对应测试独立检查。 */
    val distanceIrisDiameterPx: Float
        get() = refinedIrisDiameterPx.takeIf { it.isFinite() && it > 0f } ?: irisDiameterPx
}
