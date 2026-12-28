package com.zkyjss.eyeproject.feature.services

/** 界面、语音和方法演示共用协议文案。演示循环长度与正式测试计时无关。 */
object ScreeningInstructions {
    val practiceDuration = "${DryEyeProtocol.PRACTICE_SECONDS} 秒"
    val openDuration = "${DryEyeProtocol.OPEN_SECONDS} 秒"
    val trialWindow = (DryEyeProtocol.TRIAL_TIMEOUT_MS / 1000.0).toString().removeSuffix(".0") + " 秒"
    val trialCue = "${trialWindow}内选 E 的开口方向"
    val practiceCue = "$trialCue。无法辨认点「看不清」。"
    private fun openPrompt(unit: String) = "下面${DryEyeProtocol.OPEN_SECONDS}${unit}请尽量保持睁眼"
    val openTransition = openPrompt("s")
    val openTransitionSpeech = openPrompt("秒")
    val countdownCue = "戴眼镜，保持${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()} cm"
    val openReady = "点「我明白了」后尽量保持睁眼 $openDuration。"
    fun formalCue(naturalSeconds: Int) =
        "看 E 选方向，每题 $trialWindow。自然眨眼 $naturalSeconds 秒，$openReady"

    val nearCue = "先遮住左眼，看 E 选方向。"
    fun coverCueFor(eye: VisionEye, distanceCm: Float): String {
        val action = when (eye) {
            VisionEye.LEFT -> "请遮住右眼"
            VisionEye.RIGHT -> "请遮住左眼"
            VisionEye.BOTH -> "请露出双眼"
        }
        return "$action，保持${distanceCm.toInt()}cm"
    }

    val pushDistanceLost = "测不到距离，请稍微拿远"
    val pushRetry = "测距中断，本次未记录"
    val pushTitle = "单眼移近 · 每眼 ${PresbyopiaProtocol.PUSH_REPEATS} 次"
    val pushReady = "手机离眼至少 ${PresbyopiaProtocol.PUSH_START_MIN_CM.toInt()} cm"
    val pushMove = "看 E 慢慢移近。模糊时停，仍看不清再点按"
    val pushCue = "遮一只眼，$pushReady。$pushMove。"
    private val curve = PresbyopiaProtocol.CURVE_DISTANCES.map { it.toInt() }
    val curveCue = "双眼看 E 选方向，依次停在 ${curve.joinToString("、")} cm。够不到可跳过 ${curve.first()} cm。"

    val farTarget = "越过手机看 ${StrabismusProtocol.FAR_TARGET_M} 米外"
    val farHold = "点开始后保持不动 ${StrabismusProtocol.FAR_FIXATION_SECONDS} 秒"
    val coverActions = StrabismusProtocol.COVER_SEQUENCE
    val coverTitle = "动态遮盖 · ${coverActions.size} 步"
    val coverCue = "保持${StrabismusProtocol.DISTANCE_CM.toInt()}cm，盯住萤火虫。按提示依次完成 ${coverActions.size} 步，别压眼球。"
}

/** 等待相机建立基线时要先露出双眼，其余准备时间只提示遮哪只眼和距离。 */
fun ScreeningState.coverPreparationCue(): String = presbyopiaCoverHint ?: ScreeningInstructions.coverCueFor(
    visionEye,
    if (step == ScreeningStep.PUSH_UP) PresbyopiaProtocol.PUSH_START_MIN_CM else PresbyopiaProtocol.NEAR_DISTANCE_CM,
)

fun stepTitle(step: ScreeningStep) = when (step) {
    ScreeningStep.PROFILE -> "基本信息"
    ScreeningStep.ENVIRONMENT -> "准备测试"
    ScreeningStep.NEAR_VISION -> "近视力"
    ScreeningStep.PUSH_UP -> ScreeningInstructions.pushTitle
    ScreeningStep.DISTANCE_CURVE -> "多距离视力"
    ScreeningStep.FLIPPER -> "远近切换（可选）"
    ScreeningStep.FIXATION -> "看近 · ${StrabismusProtocol.FIXATION_SECONDS} 秒"
    ScreeningStep.FAR_FIXATION -> "看远 · ${StrabismusProtocol.FAR_FIXATION_SECONDS} 秒"
    ScreeningStep.COVER -> ScreeningInstructions.coverTitle
    ScreeningStep.PURSUIT -> "跟随圆点"
    ScreeningStep.RESULT -> "测试结果"
}

/** 看远：等受试者看向 6 米外的目标（界面与语音共用）。 */
const val FAR_WAIT_PROMPT = "请看着 ${StrabismusProtocol.FAR_TARGET_M} 米外的目标。看好以后，点「已在看远处，开始」。"

/** 当前引导页要说的话：戴镜确认优先于步骤示范。 */
fun screeningGuideText(s: ScreeningState): String =
    if (s.glassesCheckPending) PresbyopiaIntake.glassesCheck(s.fields).prompt
    else if (s.step == ScreeningStep.COVER) coverGuideCue(s.fields) else guideCue(s.step)

fun guideCue(step: ScreeningStep) = when (step) {
    ScreeningStep.NEAR_VISION -> ScreeningInstructions.nearCue
    ScreeningStep.PUSH_UP -> ScreeningInstructions.pushCue
    ScreeningStep.DISTANCE_CURVE -> ScreeningInstructions.curveCue
    ScreeningStep.FLIPPER -> "在 ${PresbyopiaProtocol.FLIPPER_FAR_CM.toInt()} 和 ${PresbyopiaProtocol.FLIPPER_NEAR_CM.toInt()} cm 间切换，停稳后看 E 选方向。限时 ${PresbyopiaProtocol.FLIPPER_SECONDS} 秒，可跳过。"
    ScreeningStep.FIXATION -> "手机离眼约 ${StrabismusProtocol.DISTANCE_CM.toInt()} cm。全程盯住中间的萤火虫，不要跟着上下两盏灯看。"
    ScreeningStep.FAR_FIXATION -> "手机放在眼前约 ${StrabismusProtocol.DISTANCE_CM.toInt()} cm，顶边略低于视线。${ScreeningInstructions.farTarget}的固定目标，${ScreeningInstructions.farHold}。"
    ScreeningStep.COVER -> ScreeningInstructions.coverCue
    ScreeningStep.PURSUIT -> "手机保持${StrabismusProtocol.DISTANCE_CM.toInt()}cm，只用眼睛跟随圆点"
    else -> "正对屏幕，避免背光或强光直射"
}

/** 遮眼始终由本人操作；保留参数以兼容旧记录与双端调用。 */
@Suppress("UNUSED_PARAMETER")
fun usesSelfCover(fields: Map<String, String>): Boolean = true
@Suppress("UNUSED_PARAMETER")
fun coverGuideCue(fields: Map<String, String>): String =
    ScreeningInstructions.coverCue
