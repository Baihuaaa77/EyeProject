package com.zkyjss.eyeproject.feature.services

/** 方法演示与正式测试时钟相互独立，左右均以被测者自身为准。 */
internal enum class GuideMotion { POSTURE, ACUITY, FVA, BLINK, OPEN, NEAR, MOVE, CURVE, SWITCH, FIXATE, FAR, COVER, COVER_SELF, FOLLOW, REST, LIGHTING }
internal data class GuideScene(val motion: GuideMotion, val cycleMs: Int, val keyframe: Float)
internal enum class GuidePose { OPEN, BLINK, LEFT, RIGHT, LIGHTING_OPEN, LIGHTING_LEFT, LIGHTING_RIGHT, SIDE_FAR, SIDE_NEAR }

internal fun guideScene(motion: GuideMotion): GuideScene = when (motion) {
    GuideMotion.LIGHTING -> GuideScene(motion, 5000, 0.5f)
    GuideMotion.REST -> GuideScene(motion, 4000, 0.5f)
    GuideMotion.POSTURE -> GuideScene(motion, 5200, 0.7f)
    GuideMotion.BLINK -> GuideScene(motion, 4200, 0.6f)
    GuideMotion.OPEN -> GuideScene(motion, 4800, 0.5f)
    GuideMotion.NEAR -> GuideScene(motion, 5600, 0.35f)
    GuideMotion.MOVE -> GuideScene(motion, 7600, 0.66f)
    GuideMotion.SWITCH -> GuideScene(motion, 6400, 0.45f)
    GuideMotion.FIXATE -> GuideScene(motion, 4000, 0.5f)
    GuideMotion.FAR -> GuideScene(motion, 5200, 0.5f)
    GuideMotion.COVER_SELF, GuideMotion.COVER -> GuideScene(motion, 12000, 0.12f)
    GuideMotion.FOLLOW -> GuideScene(motion, 7200, 0.2f)
    GuideMotion.ACUITY -> GuideScene(motion, 6000, 0.12f)
    GuideMotion.FVA -> GuideScene(motion, 7000, 0.3f)
    GuideMotion.CURVE -> GuideScene(motion, 6600, 0.2f)
}

/** 遮眼演示按协议动作依次示范，均分教学时间，正式测试根据相机和操作进度切换。 */
internal fun guidePoseAt(motion: GuideMotion, phase: Float): GuidePose {
    val p = phase.coerceIn(0f, 0.999999f)
    if (motion == GuideMotion.REST) return GuidePose.BLINK
    if (motion == GuideMotion.LIGHTING) return GuidePose.OPEN
    if (motion == GuideMotion.COVER || motion == GuideMotion.COVER_SELF) {
        val actions = ScreeningInstructions.coverActions
        return when (actions[(p * actions.size).toInt()].covered) {
            VisionEye.RIGHT -> GuidePose.RIGHT
            VisionEye.LEFT -> GuidePose.LEFT
            else -> GuidePose.OPEN
        }
    }
    if (motion == GuideMotion.NEAR) return when {
        p < 0.06f || p in 0.62f..0.68f || p >= 0.94f -> GuidePose.OPEN
        p < 0.62f -> GuidePose.LEFT
        else -> GuidePose.RIGHT
    }
    if (motion == GuideMotion.MOVE) return if (p in 0.45f..0.8f) GuidePose.SIDE_NEAR else GuidePose.SIDE_FAR
    val blinkTimes = when (motion) {
        GuideMotion.BLINK -> listOf(0.2f, 0.5f, 0.8f)
        GuideMotion.FVA -> if (p < 0.68f) listOf(0.2f, 0.45f) else emptyList()
        GuideMotion.OPEN -> listOf(0.92f)
        else -> emptyList()
    }
    // 闭眼图片只短暂出现，保留自然眨眼节奏；减弱动态效果时停在睁眼关键帧。
    return if (blinkTimes.any { kotlin.math.abs(p - it) < 0.025f }) GuidePose.BLINK else GuidePose.OPEN
}

internal fun guidePoseLabel(pose: GuidePose) = when (pose) {
    GuidePose.LEFT -> "遮左眼"
    GuidePose.RIGHT -> "遮右眼"
    GuidePose.LIGHTING_LEFT -> "本人遮左眼 · 屏幕映光"
    GuidePose.LIGHTING_RIGHT -> "本人遮右眼 · 屏幕映光"
    GuidePose.LIGHTING_OPEN -> "双眼注视 · 屏幕映光"
    GuidePose.SIDE_FAR -> "双眼看 E · ${ScreeningInstructions.pushReady}"
    GuidePose.SIDE_NEAR -> "双眼看 E · 缓慢移近手机"
    GuidePose.BLINK -> "自然眨眼"
    GuidePose.OPEN -> "双眼注视"
}

internal fun guideCycleMs(motion: GuideMotion): Int = guideScene(motion).cycleMs

internal fun guideMotion(step: ScreeningStep, fields: Map<String, String> = emptyMap()) = when (step) {
    ScreeningStep.NEAR_VISION -> GuideMotion.NEAR
    ScreeningStep.PUSH_UP -> GuideMotion.MOVE
    ScreeningStep.DISTANCE_CURVE -> GuideMotion.CURVE
    ScreeningStep.FLIPPER -> GuideMotion.SWITCH
    ScreeningStep.FIXATION -> GuideMotion.FIXATE
    ScreeningStep.FAR_FIXATION -> GuideMotion.FAR
    ScreeningStep.COVER -> GuideMotion.COVER_SELF
    ScreeningStep.PURSUIT -> GuideMotion.FOLLOW
    else -> GuideMotion.POSTURE
}
