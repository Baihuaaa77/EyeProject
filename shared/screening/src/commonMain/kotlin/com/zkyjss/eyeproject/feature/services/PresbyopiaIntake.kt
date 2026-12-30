package com.zkyjss.eyeproject.feature.services

/**
 * 老视测试的检查路径（专家 2026-11-02《老视-回复》第三节）。由测前问卷与本次实际戴镜状态决定，
 * 决定做哪些检查、怎样判定：
 * - A1 / A2 满足标准调节幅度条件：近视力 → 多距离视力 → 双眼移近法（调节幅度、初步 ADD）→ 可选远近切换；
 * - B 戴老花镜或多焦点眼镜：只评价现有眼镜下的近视觉表现；
 * - C 远用矫正不充分、不明确或不符合标准条件：只评价当前状态下的近视觉功能。
 * B、C 不做标准调节幅度，也不估算 ADD；不同戴镜状态的结果分别记录、分别解释。
 */
enum class PresbyopiaPath(val code: String, val title: String, val short: String, val scope: String) {
    A1("A1", "远用矫正条件下筛查", "戴远用镜", "标准远用矫正下的老视及调节功能筛查"),
    A2("A2", "裸眼条件下筛查", "裸眼", "无需远用矫正人群的老视及调节功能筛查"),
    B("B", "现有眼镜功能评价", "现有眼镜", "现有近用眼镜下的近视觉表现"),
    C("C", "限制性视觉功能筛查", "限制筛查", "当前戴镜状态下的近视觉功能");

    /** 满足标准调节幅度（AA）测量条件：最佳远用矫正（或无需远用矫正）、未加近用度数。 */
    val standardAmplitude: Boolean get() = this == A1 || this == A2

    /** 写入记录的模式文字（旧记录为「标准模式 / 日常模式」，评估仍按前缀兼容）。 */
    val modeLabel: String get() = when (this) {
        A1, A2 -> "标准模式（$code）"
        B -> "日常模式（B）"
        C -> "限制模式（C）"
    }
}

/** 先问本次戴镜状态与看远清晰度，只追问分流需要的屈光或镜片信息。旧记录仍按原键判读。 */
object PresbyopiaIntake {
    const val REFRACTION = "已知屈光不正"
    const val GLASSES_USE = "眼镜使用方式"
    const val LENS_ZONES = "眼镜镜片分区"
    const val DISTANCE_NEED = "看远是否需要眼镜"
    const val TEST_STATE = "本次戴镜状态"
    const val REFRACTION_YES = "有"
    const val REFRACTION_NO = "没有"
    const val REFRACTION_UNKNOWN = "不清楚"

    // 仅用于兼容旧问卷。
    const val USE_NONE = "平时不戴眼镜"
    const val USE_DISTANCE = "主要戴眼镜看远，看近时摘掉"
    const val USE_READING = "主要戴老花镜看近，看远不戴"
    const val USE_SAME = "看远看近用同一副眼镜"
    const val USE_SEPARATE = "看远看近分别用不同的眼镜"
    const val USE_OTHER = "其他情况或不清楚"

    const val ZONES_NO = "单光镜片"
    const val ZONES_YES = "渐进或多焦点镜片"
    const val ZONES_UNKNOWN = "不清楚"
    const val NEED_CLEAR_WITH = "戴眼镜后能看清"
    const val NEED_NONE = "不戴眼镜就能看清"
    const val NEED_UNCLEAR_WITH = "戴眼镜后仍看不清"
    const val NEED_UNSURE = "不确定"
    const val STATE_DISTANCE = "近视眼镜"
    const val STATE_CORRECTION = "远视或散光眼镜"
    const val STATE_NONE = "不戴眼镜"
    const val STATE_READING = "老花镜（阅读时戴）"
    const val STATE_MULTIFOCAL = "渐进或多焦点眼镜"
    const val STATE_OTHER = "其他眼镜或不确定"
    const val OTHER_TYPE = "远视或散光矫正"
    const val OTHER_SINGLE = "是，单光镜片"
    const val OTHER_MULTI = "是，渐进或多焦点镜片"
    const val OTHER_UNKNOWN = "是，但不清楚镜片类型"
    const val OTHER_UNSURE = "不是或不确定"

    const val READING = "阅读困难频率"
    const val OFTEN = "经常"
    val readingChoices = listOf("从不", "偶尔", OFTEN, "不确定")

    val questions = listOf(
        Question(TEST_STATE, "这次测试，您会戴哪种眼镜？",
            listOf(STATE_NONE, STATE_DISTANCE, STATE_READING, STATE_MULTIFOCAL, STATE_OTHER)),
        Question(OTHER_TYPE, "您戴的是远视或散光眼镜吗？",
            listOf(OTHER_SINGLE, OTHER_MULTI, OTHER_UNKNOWN, OTHER_UNSURE),
            visibleWhen = { it[TEST_STATE] == STATE_OTHER }),
        Question(DISTANCE_NEED, "您平时看远清楚吗？",
            listOf(NEED_NONE, NEED_CLEAR_WITH, NEED_UNCLEAR_WITH, NEED_UNSURE)),
        Question(REFRACTION, "您有近视、远视或散光吗？", listOf(REFRACTION_YES, REFRACTION_NO, REFRACTION_UNKNOWN),
            visibleWhen = { it[DISTANCE_NEED] == NEED_NONE && it[TEST_STATE] in setOf(STATE_NONE, STATE_READING, STATE_MULTIFOCAL) }),
        Question(LENS_ZONES, "这副眼镜用的是哪种镜片？", listOf(ZONES_NO, ZONES_YES, ZONES_UNKNOWN),
            visibleWhen = { it[TEST_STATE] == STATE_DISTANCE && it[DISTANCE_NEED] == NEED_CLEAR_WITH }),
        Question(READING, "最近看手机或书上的小字时，您是否需要拿远一些才能看清？", readingChoices),
    )

    /** 包括旧版的眼镜使用方式，防止换镜重测时带入上一副眼镜的答案。 */
    val keys: Set<String> = questions.map { it.key }.toSet() + GLASSES_USE

    /** 首题只列常见戴镜方式。其他眼镜的追问同时确认矫正用途与镜片，另询阅读困难。 */
    fun testState(fields: Map<String, String>): String? = when (val raw = fields[TEST_STATE]) {
        "戴平时看远用的眼镜" -> STATE_DISTANCE
        "老花镜", "戴现在用的老花镜" -> STATE_READING
        "戴平时用的远近多焦点眼镜" -> STATE_MULTIFOCAL
        "其他或不确定" -> STATE_OTHER
        STATE_OTHER -> when (fields[OTHER_TYPE]) {
            OTHER_SINGLE, OTHER_UNKNOWN -> STATE_CORRECTION
            OTHER_MULTI -> STATE_MULTIFOCAL
            else -> STATE_OTHER
        }
        else -> raw
    }

    /**
     * 按文档 3.1 对应表与补充规则分流；没回答（未选成员直接测试）时按 C。
     * - 本次戴老花镜 / 多焦点 → B；戴镜后看远仍不清楚时不进入标准 AA；
     * - 戴看远的眼镜且自述戴上清楚 → A1；同一副眼镜要用不同区域看远看近 → B，说不清 → C；
     * - 不戴眼镜：只有无已知屈光不正且自述裸眼看远清楚才是 A2；自述有屈光不正（未经专业确认）或「不清楚」→ C。
     */
    fun route(fields: Map<String, String>): PresbyopiaPath {
        val state = testState(fields) ?: return PresbyopiaPath.C
        val refraction = fields[REFRACTION]
        val use = fields[GLASSES_USE]
        val need = when (val raw = fields[DISTANCE_NEED]) {
            "需要，戴上眼镜后看远清楚" -> NEED_CLEAR_WITH
            "不需要，不戴眼镜也能看清" -> NEED_NONE
            else -> raw
        }
        val zones = if (fields[TEST_STATE] == STATE_OTHER) {
            if (fields[OTHER_TYPE] == OTHER_SINGLE) ZONES_NO else ZONES_UNKNOWN
        } else when (val raw = fields[LENS_ZONES]) {
            "需要，看远看近用镜片的不同区域" -> ZONES_YES
            "不需要，正常透过镜片看远看近" -> ZONES_NO
            else -> raw
        }
        return when (state) {
            STATE_READING, STATE_MULTIFOCAL -> PresbyopiaPath.B
            STATE_DISTANCE, STATE_CORRECTION -> when {
                zones == ZONES_YES -> PresbyopiaPath.B
                (use == null || use == USE_SAME) && zones != ZONES_NO -> PresbyopiaPath.C
                use == USE_OTHER -> PresbyopiaPath.C
                need == NEED_CLEAR_WITH -> PresbyopiaPath.A1
                else -> PresbyopiaPath.C
            }
            STATE_NONE -> if (refraction == REFRACTION_NO && need == NEED_NONE) PresbyopiaPath.A2 else PresbyopiaPath.C
            else -> PresbyopiaPath.C
        }
    }

    /** B 路径下摘掉近用眼镜就符合 A2 条件的人：结果页建议摘镜再测一次标准调节检查。 */
    fun a2WithoutGlasses(fields: Map<String, String>): Boolean =
        fields[REFRACTION] == REFRACTION_NO && fields[DISTANCE_NEED] == NEED_NONE

    /** C 路径的原因（结果页一句话）。 */
    fun limitedReason(fields: Map<String, String>): String {
        val state = testState(fields)
        return when {
            state == null -> "没有回答测试前的戴镜问题，无法确认矫正条件"
            fields[DISTANCE_NEED] == NEED_UNCLEAR_WITH -> "戴上眼镜看远仍不清楚，远用矫正可能不充分"
            state == STATE_NONE && fields[REFRACTION] == REFRACTION_YES -> "有已知的近视、远视或散光，不戴眼镜测试时无法确认是否需要矫正"
            state == STATE_NONE && fields[REFRACTION] == REFRACTION_UNKNOWN -> "不清楚自己有没有屈光不正，不能确认为标准测试条件"
            state == STATE_NONE -> "平时看远需要眼镜或不确定，不戴眼镜测试时远用矫正条件不明确"
            state == STATE_OTHER -> "无法确认这副眼镜的矫正用途"
            fields[OTHER_TYPE] == OTHER_UNKNOWN -> "不清楚这副眼镜是否含看近的度数"
            fields[LENS_ZONES] == ZONES_UNKNOWN || fields[GLASSES_USE] == USE_SAME -> "说不清这副眼镜是否含看近的度数"
            else -> "远用矫正条件不明确"
        }
    }

    /** 开始前的戴镜确认页：标题、要说的话、按钮。整组测试要保持同一戴镜状态（文档 1.2）。 */
    data class GlassesCheck(val title: String, val prompt: String, val button: String)

    fun glassesCheck(fields: Map<String, String>): GlassesCheck = when (testState(fields)) {
        STATE_DISTANCE -> GlassesCheck("戴镜确认", "请戴好近视眼镜", "已戴好")
        STATE_CORRECTION -> GlassesCheck("戴镜确认", "请戴好这副眼镜", "已戴好")
        STATE_NONE -> GlassesCheck("戴镜确认", "这次不戴眼镜测试", "确认")
        STATE_READING -> GlassesCheck("戴镜确认", "请戴好老花镜", "已戴好")
        STATE_MULTIFOCAL -> GlassesCheck("戴镜确认", "请戴好多焦点眼镜", "已戴好")
        else -> GlassesCheck("戴镜确认", "请保持当前戴镜方式", "继续")
    }
}
