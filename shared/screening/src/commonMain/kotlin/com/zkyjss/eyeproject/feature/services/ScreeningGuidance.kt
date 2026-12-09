package com.zkyjss.eyeproject.feature.services

/** 根据头姿角度给出明确的方向调整指引，便于用户直观摆正头部。 */
fun headPoseDirectionHint(
    yawDeg: Float?,
    pitchDeg: Float?,
    rollDeg: Float?,
    pitchLimitDeg: Float = 18f,
    yawLimitDeg: Float = 18f,
    rollLimitDeg: Float = 15f,
): String? = when {
    yawDeg != null && kotlin.math.abs(yawDeg) > yawLimitDeg ->
        if (yawDeg > 0f) "请把头稍微向右转正" else "请把头稍微向左转正"
    pitchDeg != null && kotlin.math.abs(pitchDeg) > pitchLimitDeg ->
        if (pitchDeg > 0f) "请稍微低一点头" else "请稍微抬一点头"
    rollDeg != null && kotlin.math.abs(rollDeg) > rollLimitDeg ->
        "请把头扶正，不要歪头"
    else -> null
}

/** 仅提供行动提示；开始、呈现和作答仍由原测量门控判断。 */
fun screeningGuidance(s: ScreeningState): String? {
    if (s.step == ScreeningStep.PROFILE || s.step == ScreeningStep.RESULT || s.guidePending) return null
    if (s.stabilityInterrupted) return s.stabilityReason
    // 遮盖阶段仍使用未遮眼测距；单眼不可见本身不要求用户移开手掌。
    if (s.step == ScreeningStep.COVER) {
        if (s.distanceCm <= 0f) return "请露出未遮眼并保持手机稳定"
        val target = screeningDistanceTarget(s) ?: return null
        return when {
            s.distanceCm < target.first - target.second -> "太近了，请把手机往远处移"
            s.distanceCm > target.first + target.second -> "太远了，请把手机靠近一点"
            else -> null
        }
    }
    val monocular = (s.step == ScreeningStep.NEAR_VISION && s.visionEye != VisionEye.BOTH) || s.step == ScreeningStep.PUSH_UP
    if ((!s.faceDetected && !monocular) || !s.distanceCm.isFinite() || s.distanceCm <= 0f) {
        return when {
            monocular && s.visionEye == VisionEye.RIGHT -> "保持遮住左眼，让右眼正对屏幕"
            monocular && s.visionEye == VisionEye.LEFT -> "保持遮住右眼，让左眼正对屏幕"
            else -> "请正对屏幕"
        }
    }
    if (s.kind != ScreeningKind.STRABISMUS && s.lux != null && s.lux < 15f) return "环境偏暗，建议补光（贴防窥膜可忽略）"
    // 看远时手机放在视线下方；移近法时贴近屏幕，均适度放宽头位角度
    val yawLimit = if (s.step == ScreeningStep.PUSH_UP) 25f else 18f
    val pitchLimit = when (s.step) {
        ScreeningStep.FAR_FIXATION -> StrabismusProtocol.FAR_PITCH_LIMIT_DEG + 5f
        ScreeningStep.PUSH_UP -> 25f
        else -> 18f
    }
    s.headPose?.let { pose ->
        headPoseDirectionHint(pose.yawDeg, pose.pitchDeg, pose.rollDeg, pitchLimitDeg = pitchLimit, yawLimitDeg = yawLimit)?.let { return it }
    }
    // 移近法：只提示速度，不提示距离
    if (s.step == ScreeningStep.PUSH_UP) {
        if (s.pushStage != PushStage.APPROACH) {
            return if (s.distanceCm < PresbyopiaProtocol.PUSH_START_MIN_CM) "先移到 ${PresbyopiaProtocol.PUSH_START_MIN_CM.toInt()} cm 以外" else "保持稳定"
        }
        val speed = s.pushSpeedCmPerSec ?: return "慢慢移近"
        return if (speed > PresbyopiaProtocol.PUSH_SLOW_DOWN_CM_S) "慢一点" else "慢慢移近"
    }
    s.distanceMoveToCm?.let { return moveToPrompt(it) }
    val (target, tolerance) = screeningDistanceTarget(s) ?: return "保持稳定"
    return when {
        s.distanceCm < target - tolerance -> "太近了，请把手机往远处移"
        s.distanceCm > target + tolerance -> "太远了，请把手机靠近一点"
        else -> "保持稳定"
    }
}

/** 当前步骤要求的（目标距离, 容差）；移近法、遮盖、问卷与结果页不做距离约束时返回 null。 */
fun screeningDistanceTarget(s: ScreeningState): Pair<Float, Float>? = when (s.step) {
    ScreeningStep.PROFILE, ScreeningStep.RESULT, ScreeningStep.PUSH_UP -> null
    ScreeningStep.PURSUIT -> if (s.kind == ScreeningKind.STRABISMUS) StrabismusProtocol.PURSUIT_DISTANCE_CM to StrabismusProtocol.DISTANCE_TOLERANCE_CM else null
    ScreeningStep.COVER -> if (s.kind == ScreeningKind.STRABISMUS) StrabismusProtocol.DISTANCE_CM to StrabismusProtocol.DISTANCE_TOLERANCE_CM else null
    ScreeningStep.FLIPPER -> (if (s.trialIndex % 2 == 0) PresbyopiaProtocol.FLIPPER_FAR_CM else PresbyopiaProtocol.FLIPPER_NEAR_CM) to
        PresbyopiaProtocol.DISTANCE_TOLERANCE_CM
    ScreeningStep.DISTANCE_CURVE -> PresbyopiaProtocol.CURVE_DISTANCES.getOrElse(s.curveIndex) { 40f } to PresbyopiaProtocol.DISTANCE_TOLERANCE_CM
    else -> if (s.kind == ScreeningKind.STRABISMUS) StrabismusProtocol.DISTANCE_CM to StrabismusProtocol.DISTANCE_TOLERANCE_CM
        else PresbyopiaProtocol.NEAR_DISTANCE_CM to PresbyopiaProtocol.DISTANCE_TOLERANCE_CM
}

/** 换目标距离时的提示（屏幕与语音共用）。 */
fun moveToPrompt(targetCm: Float) = "请移动到 ${targetCm.toInt()} 厘米处"
