package com.zkyjss.eyeproject.feature.services

/**
 * 仅改变送给 TTS 的文本，屏幕上的医学与测量数据保持原样；两端共用，读法一致。
 * 数字读成中文、量词前的 2 读「两」、符号换成停顿，句末补句号让语调自然落下。
 * 单独的字母 E（视标）读作「视标」：中文发声人会把它读成「鹅」或英文字母，都不自然。
 */
fun screeningSpeechText(text: String): String {
    val tolerance = Regex("""(\d+(?:\.\d+)?)\s*±\s*(\d+(?:\.\d+)?)\s*(?:cm|厘米)""")
    val range = Regex("""(\d+(?:\.\d+)?)\s*[-–—~～]\s*(\d+(?:\.\d+)?)""")
    val number = Regex("""\d+(?:\.\d+)?""")
    val spaced = text
        .replace(tolerance) { "${it.groupValues[1]}厘米，上下浮动${it.groupValues[2]}厘米" }
        .replace(range) { "${countWord(it.groupValues[1])} 到 ${countWord(it.groupValues[2])}" }
        .replace("cm", "厘米", ignoreCase = true)
        .replace("lux", "勒克斯", ignoreCase = true)
        .replace(OPTOTYPE_LETTER, "视标")
    val spoken = number.replace(spaced) { match ->
        // 量词前的 2 读「两」（两秒、两次），序数「第 2」仍读「二」。
        val before = spaced.substring(0, match.range.first).trimEnd()
        val after = spaced.substring(match.range.last + 1).trimStart()
        if (match.value == "2" && !before.endsWith("第") && MEASURE_WORDS.any { after.startsWith(it) }) "两"
        else spokenNumber(match.value)
    }
    return spoken
        .replace('：', '，').replace(':', '，').replace('；', '，').replace(';', '，')
        .replace('·', '，').replace('（', '，').replace('）', '，').replace('(', '，').replace(')', '，')
        .replace("→", "，然后").replace('／', '或').replace('/', '或')
        .replace(Regex("""\s+"""), "")
        .replace("厘米约", "厘米，约")
        .replace("视标视标", "视标")
        .replace("看视标选方向", "看清视标，再选方向")
        .replace("「", "").replace("」", "")
        .replace(Regex("""([。！？])，+"""), "$1")
        .replace(Regex("""，+"""), "，")
        .replace(Regex("""，([。！？])"""), "$1")
        .trim('，')
        .let { if (it.isEmpty() || it.last() in "。！？…") it else "$it。" }
}

private val OPTOTYPE_LETTER = Regex("""(?<![A-Za-z])E(?![A-Za-z])""")

private val MEASURE_WORDS = listOf("秒", "次", "分钟", "个", "只", "下", "遍", "级", "题", "步", "厘米", "米")

private fun countWord(value: String) = if (value == "2") "两" else spokenNumber(value)

private fun spokenNumber(value: String): String {
    val parts = value.split('.')
    val integer = parts[0].toIntOrNull() ?: return value
    if (integer > 999) return value
    val digits = "零一二三四五六七八九"
    fun underHundred(number: Int): String = when {
        number < 10 -> digits[number].toString()
        number < 20 -> "十" + if (number % 10 == 0) "" else digits[number % 10]
        else -> digits[number / 10].toString() + "十" + if (number % 10 == 0) "" else digits[number % 10]
    }
    val whole = if (integer < 100) underHundred(integer) else {
        digits[integer / 100].toString() + "百" +
            if (integer % 100 == 0) "" else if (integer % 100 < 10) "零${digits[integer % 10]}" else
                if (integer % 100 < 20) "一${underHundred(integer % 100)}" else underHundred(integer % 100)
    }
    return if (parts.size == 1) whole else whole + "点" + parts[1].map { digits[it - '0'] }.joinToString("")
}

/**
 * 需要语音提醒的距离区间：眼位按实际距离区间判断，其余项目保留 1 cm 语音缓冲。
 * 返回 -1 太近、1 太远、2 看不到双眼、3 单眼右眼未对准、4 单眼左眼未对准、0 合适；当前任务不要求固定距离时返回 null。
 */
fun spokenDistanceZone(
    distanceCm: Float,
    faceVisible: Boolean,
    target: Pair<Float, Float>?,
    monocularEye: VisionEye? = null,
    extraToleranceCm: Float = 1f,
): Int? = when {
    target == null -> null
    !faceVisible || !distanceCm.isFinite() || distanceCm <= 0f -> when (monocularEye) {
        VisionEye.RIGHT -> 3
        VisionEye.LEFT -> 4
        else -> 2
    }
    kotlin.math.abs(distanceCm - target.first) <= target.second + extraToleranceCm -> 0
    distanceCm < target.first -> -1
    else -> 1
}

/**
 * 遮盖任务的播报：只读动作名称。保持期间仍返回刚执行的动作（与上次相同，不会重复播报），
 * 保持结束时变为下一动作，由震动与音效配合提示，不再反复说「保持两秒」。
 */
fun coverSpokenPrompt(s: ScreeningState): String {
    if (s.reflectionPreparing) return "请睁开双眼看亮点，暂时不要遮眼"
    val index = if (s.coverHolding) s.coverMarks.size - 1 else s.coverMarks.size
    return StrabismusProtocol.COVER_SEQUENCE.getOrNull(index)?.label ?: "遮盖完成"
}

/** 口语化的播报短句：重复提醒时换一种说法，回到合适距离时给一句肯定，听起来更像真人引导。 */
object SpokenPrompts {
    /** 回到合适距离后的肯定。 */
    const val DISTANCE_OK = "好，就保持这个距离。"

    /** [zone]：-1 太近、1 太远、2 看不到双眼、3 单眼右眼未对准、4 单眼左眼未对准；[repeat] 为同一情况已提醒的次数。 */
    fun distance(zone: Int, repeat: Int): String? {
        val variants = when (zone) {
            -1 -> listOf("太近了，请把手机往远处移一点。", "还是有点近，再往远一点。", "再远一些，马上就好。")
            1 -> listOf("太远了，请把手机靠近一点。", "还是有点远，再近一点。", "再近一些，马上就好。")
            2 -> listOf("请正对屏幕。", "请把脸对准屏幕，让摄像头看到双眼。", "请正对屏幕，露出双眼。")
            3 -> listOf("保持遮住左眼，让右眼正对屏幕。", "不用移开手，把右眼对准摄像头就行。")
            4 -> listOf("保持遮住右眼，让左眼正对屏幕。", "不用移开手，把左眼对准摄像头就行。")
            else -> return null
        }
        return variants[repeat.coerceAtLeast(0) % variants.size]
    }
}

/** 以当前任务为播报单位。等待就位、正在作答和每帧更新不重读同一段教学。 */
fun screeningVoiceCue(s: ScreeningState): String {
    if (s.pausedForBackground || s.step == ScreeningStep.PROFILE || s.alignmentCountdown > 0) return ""
    if (s.stabilityInterrupted) return s.stabilityReason ?: s.instruction
    if (s.glassesCheckPending) return screeningGuideText(s)
    if (s.resolutionAdvancePending) return "已测到手机能显示的最小视标，请继续。"
    if (s.step == ScreeningStep.FIXATION) return "盯住屏幕中央的萤火虫。"
    if (s.step == ScreeningStep.FAR_FIXATION) return ScreeningInstructions.farTarget
    if (s.step == ScreeningStep.COVER && s.guidePending) return "盯住屏幕中央的萤火虫，按语音提示遮盖和移开。"
    if (s.step == ScreeningStep.COVER && !s.guidePending) {
        // 动作间隔仅约一秒半，只读动作口令，避免跨到下一步。
        return when (val cue = coverSpokenPrompt(s)) {
            "遮住右眼" -> "遮右眼"
            "遮住左眼" -> "遮左眼"
            "移开遮盖，双眼注视" -> "移开"
            else -> cue
        }
    }
    if (s.guidePending) return when (s.step) {
        ScreeningStep.NEAR_VISION -> "请遮住左眼，选择视标的开口方向。"
        ScreeningStep.DISTANCE_CURVE -> "请用双眼看视标。够不到六十七厘米，可以跳过这一段。"
        ScreeningStep.FLIPPER -> "请在五十厘米和二十五厘米之间切换，停稳后选择方向。"
        ScreeningStep.PUSH_UP -> "请睁开双眼。持续看不清时，说模糊，或点按屏幕。"
        else -> screeningGuideText(s)
    }
    if (s.step == ScreeningStep.PUSH_UP && s.pushStage == PushStage.APPROACH) {
        return when {
            s.pushAlignmentHint != null -> s.pushAlignmentHint
            !s.pushDistanceReady -> ScreeningInstructions.pushDistanceLost
            (s.pushSpeedCmPerSec ?: 0f) > PresbyopiaProtocol.PUSH_SLOW_DOWN_CM_S -> "请慢一点。"
            else -> "" // 开始移近的口令由界面在首次进入时播报一次。
        }
    }
    if (s.step == ScreeningStep.NEAR_VISION && s.nearRetryRequired) return s.coverPreparationCue()
    if (s.step == ScreeningStep.PUSH_UP && s.pushDistanceRetry) return "本次移近没有记录，请重新对准。"
    (s.gazeWarning ?: s.warning ?: s.presbyopiaCoverHint)?.let { return it }
    return when (s.step) {
        ScreeningStep.ENVIRONMENT -> if (s.kind == ScreeningKind.PRESBYOPIA) "请正对手机，保持四十厘米。" else "请正对手机，保持三十三厘米，看着中央的萤火虫。"
        ScreeningStep.NEAR_VISION -> if (!s.presbyopiaCoverReady || s.nearAwaitingEyeReady) s.coverPreparationCue() else ""
        ScreeningStep.PUSH_UP -> s.coverPreparationCue()
        ScreeningStep.PURSUIT -> "头部保持不动，眼睛跟着萤火虫移动。"
        ScreeningStep.RESULT -> "测试完成。"
        else -> ""
    }
}
