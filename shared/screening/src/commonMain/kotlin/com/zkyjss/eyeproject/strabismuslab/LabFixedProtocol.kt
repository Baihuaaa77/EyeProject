package com.zkyjss.eyeproject.strabismuslab

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot

/** 固视点和光源的坐标均相对前摄。单灯对照保持固视、亮度、时长和 32 个亮码完全相同。 */
@Serializable
data class LabFixedPlan(
    val dual: Boolean,
    val fixationXMm: Double,
    val pilotIndex: Int = 0,
    val fixationYMm: Double = 47.0,
    val separationMm: Double = if (dual) 40.0 else 0.0,
    val delayMs: Int = 46,
    val diameterMm: Double = 32.0,
    val chipMs: Int = 125,
    val slots: List<Int> = buildList {
        var on = 0
        for (bit in StimulusCodeV8.bits) add(if (bit < 0) 0 else if (dual) 1 + on++ % 2 else 1)
    },
) {
    val title: String get() = if (dual) "固定双灯" else "中心单灯"
    fun slot(chip: Int): Int = slots.getOrNull(chip) ?: 0
    fun yMm(slot: Int): Double = fixationYMm + if (slot == 2) separationMm / 2 else -separationMm / 2
    internal fun matches(event: LabDisplayEvent): Boolean {
        val slot = slot(event.chip)
        if (event.activeLightSlot != slot || (event.intensity > .5) != (slot > 0)) return false
        if (slot == 0) return event.activeLightOffsetXMm == null && event.activeLightOffsetYMm == null
        val dx = event.activeLightOffsetXMm ?: return false
        val dy = event.activeLightOffsetYMm ?: return false
        return abs(dx - fixationXMm) < .001 && abs(dy - yMm(slot)) < .001
    }
}

/** 逐眼坐标均为未镜像相机图的像素。对齐后以窗口中位虹膜位置为原点，保留实测峰。 */
@Serializable
data class LabPeak(
    val dxPx: Double, val dyPx: Double, val amplitude: Double, val widthR: Double,
    val heldAuc: Double?, val foldGapR: Double?, val score: Double, val verified: Boolean,
)

@Serializable
data class LabLampEvidence(
    val slot: Int, val chips: Int, val candidates: List<LabPeak>, val selected: Int?,
    val reason: String, val rival: Boolean = false,
)

@Serializable
data class LabIrisReview(
    val refX: Double, val refY: Double, val radiusPx: Double,
    val centerDxPx: Double, val centerDyPx: Double,
    val darkDxPx: Double?, val darkDyPx: Double?, val darkRadiusPx: Double?,
    val support: Int, val phaseShiftR: Double?, val registered: Int, val warnings: List<String>,
    val lowContrastFrames: Int = 0, val glareFraction: Double = 0.0,
)

@Serializable
data class LabEyeWitness(
    val visible: Int, val darkChips: Int, val iris: LabIrisReview?,
    val lamps: List<LabLampEvidence>, val state: String,
    val expectedDyPx: Double? = null, val observedDyPx: Double? = null,
    val motionErrorPx: Double? = null, val staticErrorPx: Double? = null, val reverseErrorPx: Double? = null,
)

@Serializable
data class LabRawPrism(val h: Double, val c: Double, val v: Double) {
    internal fun gap(other: LabRawPrism) = maxOf(abs(h - other.h), abs(c - other.c), abs(v - other.v))
}

@Serializable
data class LabSlotReading(
    val slot: Int, val prism: LabRawPrism, val jointFrames: Int,
    val jointChips: Int, val normalReviewV: Double? = null,
)

@Serializable
data class LabFixedWindow(
    val beginMs: Int, val endMs: Int, val left: LabEyeWitness, val right: LabEyeWitness,
    val readings: List<LabSlotReading>, val warnings: List<String>,
)

@Serializable
data class LabFixedEstimate(
    val durationMs: Int, val commonSlots: List<Int>,
    val full: LabRawPrism?, val first: LabRawPrism?, val last: LabRawPrism?,
    val halfGap: Double?, val fullGap: Double?, val stable: Boolean, val warnings: List<String>,
    val reason: String, val jointFrames: Int,
) {
    val gapLabel: String get() = halfGap?.let { "${fmt2(it)}Δ" } ?: "无共同读数"
    val statusLabel: String get() = when (reason) {
        "STABLE" -> if (warnings.isEmpty()) "两半一致" else "两半一致 · 有复核项"
        "HALF_DISAGREEMENT" -> "两半读数差异较大"
        "MOTION_CONFLICT" -> "映光移动与灯位不符"
        "RIVAL_PATHS", "RIVAL_PEAK" -> "存在竞争亮斑"
        "FEW_CHIPS" -> "有效亮暗码不足"
        "NO_INTRINSICS" -> "缺少相机内参"
        "IRIS_UNRESOLVED" -> "可见虹膜边缘不足"
        "NO_VERIFIED_PEAK" -> "亮斑未通过验码"
        "NO_COMMON_LAMP" -> "未找到共同灯位"
        else -> "读数待复核"
    }
}

/** 6 秒决定只由 [0,6) 三个窗口产生。与全段差值是事后的独立比较，不参与该决定。 */
@Serializable
data class LabFixedReview(
    val plan: LabFixedPlan, val windows: List<LabFixedWindow>,
    val six: LabFixedEstimate, val eight: LabFixedEstimate,
    val tail: LabFixedEstimate?,
    val suggestStopAtSix: Boolean, val sixVsEightGap: Double?,
    val shownChips: Int, val shownUpper: Int, val shownLower: Int,
    val shownBySix: Int, val stopReason: String,
    val limitPrism: Double = 2.0, val actualStopEnabled: Boolean = false,
) {
    val prefixLabel: String get() = windows.firstOrNull { it.endMs == 2000 }?.let {
        when {
            it.left.state == "CROSS" && it.right.state == "CROSS" -> "双眼跨灯一致"
            it.readings.isNotEmpty() -> "已有同灯证据"
            else -> "证据待积累"
        }
    } ?: "未计算"
    val lampLabel: String get() = when {
        eight.commonSlots.isEmpty() -> "没有可复核的共同灯位"
        !plan.dual -> "中心单灯验码"
        eight.commonSlots.size == 2 -> "双眼跨灯一致"
        eight.commonSlots.single() == 1 -> "仅上灯通过三窗复核"
        else -> "仅下灯通过三窗复核"
    }
    val irisLabel: String get() = when {
        eight.warnings.any { it.startsWith("IRIS_") } -> "虹膜定位待复核"
        windows.filter { it.beginMs == 0 && it.endMs == 8000 }.none {
            it.left.iris != null && it.right.iris != null
        } -> "虹膜证据不足"
        else -> "虹膜复核未见冲突"
    }
    val shadowLabel: String get() = when {
        !suggestStopAtSix -> "6 秒模拟建议继续"
        !usable -> "6 秒模拟可停 · 8 秒未通过"
        sixVsEightGap == null -> "6 秒模拟可停 · 全段无读数"
        else -> "6 秒模拟可停 · 与全段最大差 ${fmt1(sixVsEightGap)}Δ"
    }
    val detail: String get() = "${plan.title} · $lampLabel · $irisLabel"
    val displayLabel: String get() = if (plan.dual) "上 $shownUpper · 下 $shownLower" else "中心 $shownUpper"
    val leftMotion: String get() = motionLabel(true)
    val rightMotion: String get() = motionLabel(false)
    private fun motionLabel(left: Boolean): String {
        val full = windows.find { it.beginMs == 0 && it.endMs == 8000 } ?: return "未计算"
        val eye = if (left) full.left else full.right
        if (eye.state == "SINGLE") return "仅一灯可用"
        if (eye.state == "RIVAL_PATHS") return "多组候选"
        if (eye.state == "MOTION_CONFLICT") return "位移不符"
        val expected = eye.expectedDyPx ?: return "证据不足"
        val measured = eye.observedDyPx ?: return "无成对映光"
        return "${fmt2(measured)} / ${fmt2(expected)} px"
    }
    val doseComplete: Boolean get() = shownChips == 64 && shownUpper == (if (plan.dual) 16 else 32) &&
        shownLower == (if (plan.dual) 16 else 0)
    val mainLabel: String get() = if (doseComplete) eight.statusLabel else "显示回调不完整"
    val usable: Boolean get() = doseComplete && eight.stable
    val shadowAgrees: Boolean get() = suggestStopAtSix && usable &&
        sixVsEightGap != null && sixVsEightGap <= limitPrism
    val warningLabel: String get() = buildList {
        val notes = eight.warnings
        if ("IRIS_PHASE" in notes) add("明暗相圆心不一致")
        if ("IRIS_NORMAL_CONFLICT" in notes) add("双眼轮廓复核有分歧")
        if ("IRIS_DARK_DISAGREEMENT" in notes) add("暗相独立拟圆有分歧")
        if ("IRIS_WEAK_ARC" in notes || "IRIS_UNRESOLVED" in notes) add("可见弧段不足")
        if ("IRIS_SCALE" in notes) add("虹膜尺度异常")
        if ("IRIS_REGISTRATION" in notes) add("配准证据不足")
        if ("FULL_HALF_CONFLICT" in notes) add("整段与两半均值差异较大")
        if ("LAMP_DISAGREEMENT" in notes) add("两灯读数差异较大")
        if ("GLINT_RIVAL" in notes) add("存在竞争亮斑")
    }.joinToString(" · ")
}

internal const val FIXED_VERSION = "lab-near-1.6-fixed-p0"

/** 预排配对，编号只用于这一批。遇到缺口先显示最早空位，失败条也占用序号。 */
data class LabPilotStep(val index: Int, val dual: Boolean, val correction: String, val order: String) {
    val finished: Boolean get() = index > 4
    val title: String get() = if (finished) "本组四条已记录" else
        "第 $index 条 / 4 · " + if (dual) "固定双灯" else "中心单灯"
    val instruction: String get() = when (index) {
        1 -> "保持自然坐姿，手机竖放在约 33 cm 处。"
        2, 4 -> "保持刚才的座位、光线与手机位置。"
        3 -> "先离开座位，再自然坐回原处。手机和照明保持不变。"
        else -> "请核对归档，下一位请换编号。"
    }
    fun ready(glasses: String): Boolean = !finished && glasses == correction
}

object LabPilot {
    private val code = Regex("P16-([GN])0([1-4])")
    fun invalidId(subjectId: String): Boolean {
        val key = subjectId.trim().uppercase()
        return key.startsWith("P16") && !code.matches(key)
    }
    fun next(subjectId: String, mask: Int): LabPilotStep? {
        val match = code.matchEntire(subjectId.trim().uppercase()) ?: return null
        val glasses = match.groupValues[1] == "G"
        val odd = match.groupValues[2].toInt() % 2 == 1
        val index = (1..4).firstOrNull { mask and (1 shl (it - 1)) == 0 } ?: 5
        return LabPilotStep(index, (index == 1 || index == 4) == odd,
            if (glasses) "框架眼镜" else "裸眼", if (odd) "双 · 单  /  单 · 双" else "单 · 双  /  双 · 单")
    }
}
internal data class FixedPoint(val x: Double, val y: Double) {
    operator fun minus(q: FixedPoint) = FixedPoint(x - q.x, y - q.y)
    operator fun plus(q: FixedPoint) = FixedPoint(x + q.x, y + q.y)
    operator fun times(k: Double) = FixedPoint(x * k, y * k)
    val norm get() = hypot(x, y)
}
