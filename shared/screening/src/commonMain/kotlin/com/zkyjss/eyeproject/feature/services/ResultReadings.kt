package com.zkyjss.eyeproject.feature.services

import kotlin.math.abs

/** 一行对应一个实测项目。判断来自该项的评估，不能把一组的结论套在每只眼或每个方向上。 */
data class ResultReading(
    val label: String,
    val value: String,
    val status: EvidenceStatus,
    val verdict: String,
    /** 按测量顺序排列，每轮连同单位独立排版，value 保留给旧版和纯文本导出。 */
    val rounds: List<String> = emptyList(),
)

private fun reading(label: String, value: String?, status: EvidenceStatus?, abnormal: String): ResultReading {
    if (value == null || status == null || status == EvidenceStatus.UNAVAILABLE) {
        return ResultReading(label, "—", EvidenceStatus.UNAVAILABLE, "未测到")
    }
    return ResultReading(label, value, status, when (status) {
        EvidenceStatus.NORMAL -> "正常"
        EvidenceStatus.ABNORMAL -> abnormal
        else -> "待确认"
    })
}

private fun List<ResultReading>.attentionFirst() = sortedBy {
    when (it.status) {
        EvidenceStatus.ABNORMAL -> 0
        EvidenceStatus.UNCERTAIN -> 1
        EvidenceStatus.NORMAL -> 2
        EvidenceStatus.UNAVAILABLE -> 3
    }
}

private fun Double?.number(unit: String) = this?.takeIf { it.isFinite() }?.let {
    decimalString(it, 1).removeSuffix(".0") + unit
}

internal fun DryEyeReport.readings(fields: Map<String, String>): List<ResultReading> {
    val blink = evidence.firstOrNull { it.key == "blink" }?.components.orEmpty()
    val visual = evidence.firstOrNull { it.key == "visual" }
    val symptom = evidence.firstOrNull { it.key == "symptom" }
    return buildList {
        add(reading("眨眼频率", blinkRatePerMin.number(" 次/分"), blink["rate"], "偏高"))
        add(reading("最长睁眼时间", longestOpenSec.number(" 秒"), blink["open"], "偏短"))
        if (visual != null) {
            fun change(key: String) = features[key]?.takeIf { it.isFinite() }?.let {
                if (abs(it) < 0.05) "稳定"
                else (if (it > 0) "降 " else "升 ") + (abs(it) / 0.1).number(" 行")
            }
            add(reading("自然眨眼时视力", change("natural_change_logmar"), visual.components["natural"], "下降明显"))
            add(reading("持续睁眼时视力", change("open_change_logmar"), visual.components["open"], "下降明显"))
        }
        if (symptom != null && symptom.status != EvidenceStatus.UNAVAILABLE) {
            val answer = fields["症状频率"]?.takeIf { it.isNotBlank() }
                ?: if (symptom.status == EvidenceStatus.NORMAL) "无" else "有不适"
            add(reading("眼部不适", answer, symptom.status, "需关注"))
        }
    }.attentionFirst().let { rows ->
        if (valid) rows else rows.filter {
            // 未完成、跟踪或距离质量不合格时不展示受影响的客观量。
            it.status != EvidenceStatus.UNAVAILABLE && (it.label == "眼部不适" ||
                validityReasons.all { reason -> "题数不足" in reason } && it.label in setOf("眨眼频率", "最长睁眼时间"))
        }.map { it.copy(status = EvidenceStatus.UNCERTAIN, verdict = "已记录") }
    }
}

/** 眼位报告统一用棱镜度显示偏斜大小，原始记录保留方向符号，判定沿用未取整的读数。 */
private fun Double?.prismText(): String? = this?.takeIf { it.isFinite() }?.let {
    decimalString(abs(it), 1) + " Δ"
}

internal fun ScreeningState.eyePositionReadings(): List<ResultReading> {
    val near = evidence.firstOrNull { it.key == "alignment" }
    val far = evidence.firstOrNull { it.key == "far" }
    val cover = evidence.firstOrNull { it.key == "cover" }
    fun axis(label: String, prefix: String, source: Evidence?, component: String): ResultReading {
        val measured = features[prefix + "_ci_half_prism"]?.isFinite() == true
        val value = if (measured) features[prefix + "_prism"].prismText() else null
        return reading(label, value, source?.components?.get(component), "偏高")
    }
    val movement = features["cover_refix_median_prism"]?.takeIf { (features["cover_refix_events"] ?: 0.0) >= 2 }
    return listOf(
        axis("看近水平偏斜", "fixation_hde", near, "horizontal"),
        axis("看远水平偏斜", "far_hde", far, "horizontal"),
        axis("看近垂直偏斜", "fixation_vde", near, "vertical"),
        axis("看远垂直偏斜", "far_vde", far, "vertical"),
        reading("移开遮盖后眼动", movement.prismText(), cover?.status, "偏大"),
    ).attentionFirst()
}

internal fun ScreeningState.nearReadings(path: PresbyopiaPath): List<ResultReading> {
    val near = evidence.firstOrNull { it.key == "near" }?.components.orEmpty()
    val amplitude = evidence.firstOrNull { it.key == "amplitude" }?.components.orEmpty()
    return buildList {
        for (eye in VisionEye.entries) {
            val key = eye.name.lowercase()
            val value = features["near_" + key + "_decimal"]
            val acuity = when {
                value != null && value.isFinite() -> (if (eye in nearResolutionLimitedEyes) "≥ " else "") + decimalString(value, 1)
                near[key] == EvidenceStatus.ABNORMAL -> "未看清"
                else -> null
            }
            add(reading(eye.label + "近视力", acuity, near[key], "偏低"))
        }
        if (path.standardAmplitude) {
            for (eye in PresbyopiaProtocol.PUSH_EYES) {
                val key = eye.name.lowercase()
                val power = features["amplitude_" + key + "_d"]?.takeIf { it.isFinite() && it > 0.0 }
                // 用相同平均调节幅度对应的最近清晰距离展示，触及设备下限时保留界限。
                val distance = power?.let {
                    if (it >= PresbyopiaProtocol.MAX_AMPLITUDE_D - 1e-6 && nearPoints.all { p -> p.censored }) "< " + PresbyopiaProtocol.PUSH_MIN_CM.toInt() + " cm"
                    else (100.0 / it).number(" cm")
                }
                add(reading(eye.label + "最近看清距离", distance, amplitude[key], "调焦偏弱"))
            }
        }
    }.attentionFirst()
}

internal fun ColorVisionReport.readings(): List<ResultReading> {
    if (!valid) return emptyList()
    fun group(type: ColorPlateType, label: String, errors: Int): ResultReading {
        val total = ColorVisionProtocol.screening.count { it.type == type }
        val result = evidence.firstOrNull { it.key == type.name.lowercase() }
        return reading(label, "答对 " + (total - errors) + "/" + total, result?.status, "错读较多")
    }
    return listOf(
        group(ColorPlateType.PROTAN, "红色觉图", protanErrors),
        group(ColorPlateType.DEUTAN, "绿色觉图", deutanErrors),
    ).attentionFirst()
}

/** 只挑选面向用户的补充信息。完整分析过程仍保存在原记录，供导出。 */
internal fun ResultReport.visibleSections(): List<ResultSection> = buildList {
    if (readings.isEmpty()) {
        add(ResultSection("本次结果", listOf(ResultRow("", title), ResultRow("", advice))))
        return@buildList
    }
    add(ResultSection("测试指标", readings.map { ResultRow(it.label, if (it.value == "—") it.verdict else it.value + " · " + it.verdict) }))
    for (section in sections) {
        when (section.title) {
            "眨眼" -> add(section.copy(rows = section.rows.filter { it.label in setOf("自然眨眼时长", "自然眨眼次数", "坚持睁眼段眨眼") }))
            "看 E 作答" -> add(section.copy(rows = section.rows.filter { it.label.startsWith("答对率") }))
            "与上一次对比", "不同距离的视力（双眼）", "逐张作答" -> add(section)
            "测试条件" -> section.rows.firstOrNull { it.label == PresbyopiaIntake.TEST_STATE }?.let {
                add(ResultSection("测试条件", listOf(it)))
            }
        }
    }
    highlight?.let { add(ResultSection(it.label, listOf(ResultRow("", it.value), ResultRow("", it.note)))) }
}

/** 整体无法分级时仍可报告已通过的视标、完成的轮次。单项只陈述读数，不推断总体风险。 */
internal fun ScreeningState.partialNearReadings(path: PresbyopiaPath): List<ResultReading> = buildList {
    fun record(label: String, value: String) {
        add(ResultReading(label, value, EvidenceStatus.UNCERTAIN, "已测得"))
    }
    for (eye in VisionEye.entries) {
        val value = features["near_${eye.name.lowercase()}_decimal"]?.takeIf { it.isFinite() && it > 0 }
        if (value != null) record(eye.label + "近视力",
            (if (eye in nearResolutionLimitedEyes) "≥ " else "") + decimalString(value, 1))
        else if (NearAcuity.complete(answers, eye)) {
            record(eye.label + "近视力", "未通过最大档")
        }
    }
    for (point in curvePoints) {
        val value = point.thresholdDecimal?.takeIf { it.isFinite() && it > 0 } ?: continue
        record("${point.distanceCm.toInt()} cm 视力", (if (point.resolutionLimited) "≥ " else "") + decimalString(value.toDouble(), 1))
    }
    if (path.standardAmplitude) {
        for (eye in PresbyopiaProtocol.PUSH_EYES) {
            val points = nearPoints.filter { it.eye == eye && it.distanceCm.isFinite() && it.distanceCm > 0f }
            if (points.isEmpty()) continue
            val values = points.map {
                (if (it.censored) "< " else "") + decimalString(it.distanceCm.toDouble(), 1)
            }
            add(ResultReading(eye.label + "移近记录", values.joinToString("、") + " cm",
                EvidenceStatus.UNCERTAIN, "已测得", rounds = values.map { "$it cm" }))
        }
        if (features["flipper_completed"] == 1.0) (features["flipper_cycles"] ?: features["flipper_cycles_per_min"])?.let {
            record("远近切换", "${it.toInt()} 个完整循环")
        }
    }
}
