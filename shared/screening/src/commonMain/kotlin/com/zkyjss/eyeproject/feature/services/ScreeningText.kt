package com.zkyjss.eyeproject.feature.services

fun stepTitle(step: ScreeningStep) = when (step) {
    ScreeningStep.PROFILE -> "基本信息"
    ScreeningStep.ENVIRONMENT -> "准备测试"
    ScreeningStep.NEAR_VISION -> "近视力"
    ScreeningStep.PUSH_UP -> "单眼调节幅度（移近法）"
    ScreeningStep.DISTANCE_CURVE -> "多距离视力"
    ScreeningStep.FLIPPER -> "远近切换（可选）"
    ScreeningStep.FIXATION -> "看近对称光码 · 8 秒"
    ScreeningStep.FAR_FIXATION -> "看远越屏光码 · 8 秒"
    ScreeningStep.COVER -> "动态遮盖 · 4 步"
    ScreeningStep.PURSUIT -> "跟随圆点"
    ScreeningStep.RESULT -> "测试结果"
}

/** 看远：等受试者看向 6 米外的目标（界面与语音共用）。 */
const val FAR_WAIT_PROMPT = "请看着 6 米外的目标。看好以后，点「已在看远处，开始」。"

/** 当前引导页要说的话：戴镜确认优先于步骤示范。 */
fun screeningGuideText(s: ScreeningState): String =
    if (s.glassesCheckPending) PresbyopiaIntake.glassesCheck(s.fields).prompt
    else if (s.step == ScreeningStep.COVER) coverGuideCue(s.fields) else guideCue(s.step)

fun guideCue(step: ScreeningStep) = when (step) {
    ScreeningStep.NEAR_VISION -> "先遮左眼，用右眼看 E，点选开口方向（可把手机立在桌面上，手更轻松）"
    ScreeningStep.PUSH_UP -> "遮住一只眼，从 40 cm 外看着 E，慢慢移近；E 模糊后停一下，仍看不清就点按。每只眼做 3 次"
    ScreeningStep.DISTANCE_CURVE -> "双眼同时观看（无需遮眼），依次在 67、50、33 cm 停稳看 E 选方向；单人够不到 67 cm 可立桌语音作答，或跳过 67 cm 直接测 50 与 33 cm"
    ScreeningStep.FLIPPER -> "探索性可选环节（约 1 分钟）：在 50 cm 和 25 cm 间来回移动看清 E；受手持移动速度影响仅供参考，可随时跳过直接看结果"
    ScreeningStep.FIXATION -> "手机稳在眼前约 33 厘米，盯住屏幕中央红绿动态准星，上下双灯会交替编码闪烁 8 秒，头和手机保持不动"
    ScreeningStep.FAR_FIXATION -> "手机离双眼约 33 厘米略低于视线，越过手机正上方盯住 6 米外固定目标 8 秒，头和手机保持不动"
    ScreeningStep.COVER -> "保持约 33 厘米盯住中央靶点，上下双灯交替编码闪烁，按语音依次完成 4 步：遮右眼、移开、遮左眼、移开（不要压眼球）"
    ScreeningStep.PURSUIT -> "把手机移到约 25 厘米并固定，只用眼睛跟随圆点"
    else -> "正对屏幕，保持光线均匀"
}

/** 遮眼始终由本人操作；保留参数以兼容旧记录与双端调用。 */
@Suppress("UNUSED_PARAMETER")
fun usesSelfCover(fields: Map<String, String>): Boolean = true
@Suppress("UNUSED_PARAMETER")
fun coverGuideCue(fields: Map<String, String>): String =
    "保持约 33 厘米盯住中央靶点，上下双灯交替编码闪烁，按提示依次完成 4 步：遮右眼、移开、遮左眼、移开。"
