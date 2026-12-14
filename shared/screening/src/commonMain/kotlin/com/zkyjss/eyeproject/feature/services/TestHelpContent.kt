package com.zkyjss.eyeproject.feature.services

/** 两端共用当前环节的演示类型与说明，不把下一环节的做法提前展示。 */
data class TestHelpContent(val motion: String, val title: String, val cue: String)

fun screeningHelp(s: ScreeningState): TestHelpContent = TestHelpContent(
    motion = when (s.step) {
        ScreeningStep.ENVIRONMENT -> if (s.kind == ScreeningKind.STRABISMUS) "LIGHTING" else "POSTURE"
        ScreeningStep.NEAR_VISION -> "NEAR"
        ScreeningStep.PUSH_UP -> "MOVE"
        ScreeningStep.DISTANCE_CURVE -> "CURVE"
        ScreeningStep.FLIPPER -> "SWITCH"
        ScreeningStep.FIXATION -> "FIXATE"
        ScreeningStep.FAR_FIXATION -> "FAR"
        ScreeningStep.COVER -> "COVER_SELF"
        ScreeningStep.PURSUIT -> "FOLLOW"
        else -> "POSTURE"
    },
    title = stepTitle(s.step),
    cue = if (s.step == ScreeningStep.COVER) coverGuideCue(s.fields)
        else if (s.step == ScreeningStep.ENVIRONMENT && s.kind == ScreeningKind.STRABISMUS)
            "手机固定在眼前约 ${StrabismusProtocol.DISTANCE_CM.toInt()} cm，双眼光照均匀。"
        else guideCue(s.step),
)

fun dryEyeHelp(s: DryEyeTestUiState): TestHelpContent = when (s.phase) {
    DryEyePhase.Practice, DryEyePhase.PracticeGuide -> TestHelpContent("ACUITY", "视标练习", ScreeningInstructions.practiceCue)
    DryEyePhase.OpenCue -> TestHelpContent("OPEN", "准备持续睁眼", ScreeningInstructions.openReady)
    DryEyePhase.Open -> TestHelpContent("OPEN", "持续睁眼", "看 E 选方向，尽量保持睁眼。不舒服就眨眼或停止。")
    DryEyePhase.Natural -> TestHelpContent("BLINK", "自然眨眼", "自然眨眼，看 E 选方向。")
    DryEyePhase.Rest -> TestHelpContent("REST", "闭眼休息", "闭眼休息，倒计时结束后睁眼复测。")
    DryEyePhase.Countdown, DryEyePhase.FormalGuide -> TestHelpContent("FVA", "正式测试", ScreeningInstructions.formalCue(s.naturalSeconds))
    else -> TestHelpContent("POSTURE", "准备干眼自测", "戴眼镜，保持${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()} cm。")
}

fun colorVisionHelp() = TestHelpContent("POSTURE", "色觉自测", "在明亮室内关闭护眼和夜间模式。手机离眼约 40 cm，选看到的数字或「看不出」。")
