package com.zkyjss.eyeproject.feature.services

import kotlin.math.roundToInt

/** 三项测试共用的前摄距离标尺。中间四分之一是允许范围，不用旧读数填补缺测。 */
object DistanceGuide {
    const val REFRESH_MS = 100L
    const val GRACE_MS = 1_500L
    const val REMINDER_MARGIN_CM = 1f
    const val LOW_LUX = 5f
    const val LIGHT_HINT = "环境偏暗，建议增加正面照明，可继续测试"

    internal fun reading(recent: List<Float>): Float = when (recent.size) {
        0 -> 0f
        1 -> recent.first()
        2 -> (recent.first() + recent.last()) * 0.5f
        else -> recent.takeLast(3).sorted()[1]
    }

    fun position(cm: Float, target: Float, tolerance: Float, minimumOnly: Boolean = false): Float {
        if (!cm.isFinite() || cm <= 0f || target <= 0f || tolerance <= 0f) return -1f
        val center = if (minimumOnly) 0.375f else 0.5f
        return (center + (cm - target) / (8f * tolerance)).coerceIn(0f, 1f)
    }

    fun label(cm: Float): String {
        if (!cm.isFinite() || cm <= 0f) return "测距中"
        val tenths = (cm * 10f).roundToInt()
        return "当前 ${tenths / 10}.${tenths % 10} cm"
    }

    // 按前摄的水平视场和测距校准系数投影约 16 cm 头宽。无内参时沿用 40 cm 占半幅的基准。
    internal fun referenceWidth(geometry: CameraGeometry?): Float {
        if (geometry == null || geometry.imageWidth <= 0) return 0.5f
        val width = 16f * geometry.focalLengthPx * geometry.distanceScale / (40f * geometry.imageWidth)
        return width.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.36f, 0.66f) ?: 0.5f
    }

    fun outlineScale(targetCm: Float, referenceWidth: Float = 0.5f): Float =
        if (targetCm > 0f) (referenceWidth * 80f / targetCm).coerceIn(0.42f, 1.65f) else 1f
}

/** 移近时只在准备页显示起点下限，不在主动靠近时提示拿远。 */
fun distanceGuideTarget(state: ScreeningState): Pair<Float, Float>? =
    if (state.step == ScreeningStep.PUSH_UP && (state.guidePending || state.pushStage == PushStage.READY))
        PresbyopiaProtocol.PUSH_START_MIN_CM to PresbyopiaProtocol.DISTANCE_TOLERANCE_CM
    else screeningDistanceTarget(state)
