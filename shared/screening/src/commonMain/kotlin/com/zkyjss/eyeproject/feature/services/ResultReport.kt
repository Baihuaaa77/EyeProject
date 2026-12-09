package com.zkyjss.eyeproject.feature.services

/** 三项测试共用：记录没能写入本机时结果页显示的一句话。 */
internal fun saveFailureText(error: Throwable): String =
    "这次的记录没有保存成功" + (error.message?.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: "") + "，历史里不会出现这次结果。"

/*
 * 结果页的展示模型：安卓 Compose 与苹果 SwiftUI 渲染同一份内容，文案与判定只在这里写一次。
 *
 * 排版约定（两端一致）：结论卡（等级 + 一句结论 + 可选的突出结果，如老视「你的眼睛年龄」+ 风险分段条 + 一句建议）→ 至多 4 个关键指标 →
 * 判断依据（每族一行，点开看明细）→ 操作按钮（延长/复测/重测、查看数据、导出）→ 一行说明。
 * 明细与原始数据全部收在「本次测试数据」里，首屏不出现成段小字。
 */

/** 结论卡的语气（按等级；旧版用于吉祥物神情）。 */
enum class ResultMood { HAPPY, THINKING, CONCERNED, SLEEPY }

data class ResultMetric(val label: String, val value: String, val status: EvidenceStatus)
data class ResultRow(val label: String, val value: String)
data class ResultSection(val title: String, val rows: List<ResultRow>)
/** 结论卡上的一项突出结果（如老视的「你的眼睛年龄」）：名称、大号数值、一句说明。 */
data class ResultHighlight(val label: String, val value: String, val note: String)

data class ResultReport(
    val kind: String,
    val level: ScreeningRiskLevel,
    val badge: String,
    val title: String,
    val advice: String,
    val mood: ResultMood,
    val metrics: List<ResultMetric>,
    val evidence: List<Evidence>,
    /** 数据无效时「没测好的原因」，此时不展示指标与依据。 */
    val problems: List<String>,
    val sections: List<ResultSection>,
    val version: String,
    val qualityNotes: List<String> = emptyList(),
    /** 结论卡上的突出结果；没有可靠数据时为 null，界面不显示这一项。 */
    val highlight: ResultHighlight? = null,
) {
    val valid: Boolean get() = level != ScreeningRiskLevel.UNKNOWN
}

object ResultReports {
    const val FOOTNOTE = "手机初筛结果仅供参考，不能代替医院检查。"

    private fun mood(level: ScreeningRiskLevel) = when (level) {
        ScreeningRiskLevel.LOW -> ResultMood.HAPPY
        ScreeningRiskLevel.UNCERTAIN -> ResultMood.THINKING
        ScreeningRiskLevel.MEDIUM, ScreeningRiskLevel.HIGH -> ResultMood.CONCERNED
        ScreeningRiskLevel.UNKNOWN -> ResultMood.SLEEPY
    }

    // region 干眼

    fun dryEye(state: DryEyeTestUiState): ResultReport? {
        val report = state.report ?: return null
        val f = report.features
        val level = report.riskLevel
        val title = when (level) {
            ScreeningRiskLevel.LOW -> "干眼评估：健康"
            ScreeningRiskLevel.UNCERTAIN -> "干眼评估：低风险"
            ScreeningRiskLevel.MEDIUM -> "干眼评估：中风险"
            ScreeningRiskLevel.HIGH -> "干眼评估：高风险"
            ScreeningRiskLevel.UNKNOWN -> "这次数据无效"
        }
        val fps = f["analysis_fps"]
        val blinkOk = fps == null || fps >= DryEyeProtocol.MIN_BLINK_FPS
        val rate = report.blinkRatePerMin
        val rateLow = f["blink_rate_low"] ?: rate
        // 眨眼次数过低不判为干眼风险，仅高于上限判异常/低风险。
        val rateStatus = if (!blinkOk || rate == null || rateLow == null) EvidenceStatus.UNAVAILABLE else when {
            rate <= DryEyeProtocol.BLINK_RATE_MAX -> EvidenceStatus.NORMAL
            rateLow > DryEyeProtocol.BLINK_RATE_MAX -> EvidenceStatus.ABNORMAL
            else -> EvidenceStatus.UNCERTAIN
        }
        val open = report.longestOpenSec
        val openStatus = if (!blinkOk || open == null) EvidenceStatus.UNAVAILABLE else {
            val margin = maxOf(0.3, 2.0 / (fps ?: 30.0))
            guardBand(open, open - margin, open + margin, DryEyeProtocol.OPEN_INTERVAL_MIN_SEC)
        }
        val visual = report.evidence.firstOrNull { it.key == "visual" }
        val change = listOfNotNull(f["natural_change_logmar"], f["open_change_logmar"]).maxOrNull()
        val metrics = listOf(
            ResultMetric("眨眼频率", rate?.let { "${it.toInt()} 次/分" } ?: "—", rateStatus),
            ResultMetric("最长坚持睁眼", open?.let { "${it.toInt()} 秒" } ?: "—", openStatus),
            ResultMetric("看 E 时视力", change?.let(VisualStability::lines) ?: "—", visual?.status ?: EvidenceStatus.UNAVAILABLE),
            ResultMetric("看 E 答对率", pct(listOfNotNull(report.accuracyNatural, report.accuracyOpen).takeIf { it.isNotEmpty() }?.average()), EvidenceStatus.UNAVAILABLE),
        )
        val sections = buildList {
            add(ResultSection("眨眼", listOf(
                ResultRow("自然眨眼时长", "${state.naturalSeconds} 秒"),
                ResultRow("自然眨眼次数", "${state.phase1BlinkCount} 次"),
                ResultRow("眨眼频率", rate?.let { "${fmt1(it)} 次/分（误差 ${fmt1(f["blink_rate_low"])}–${fmt1(f["blink_rate_high"])}）" } ?: "—"),
                ResultRow("坚持睁眼段眨眼", "${state.phase2BlinkCount} 次"),
                ResultRow("最长坚持睁眼", open?.let { "${fmt1(it)} 秒" } ?: "—"),
                ResultRow("相机分析帧率", fps?.let { "${fmt1(it)} 帧/秒" } ?: "—"),
            )))
            add(ResultSection("看 E 作答", listOf(
                ResultRow("答对率（自然眨眼）", pct(report.accuracyNatural)),
                ResultRow("答对率（坚持睁眼）", pct(report.accuracyOpen)),
                ResultRow("正确作答平均反应", report.meanRtMs?.let { "${it.toInt()} 毫秒" } ?: "—"),
                ResultRow("连续未作答比例", pct(f["unanswered_ratio"])),
                ResultRow("起始视力估计", f["theta_start_logmar"]?.let { VisualStability.acuityText(it, f["best_correct_decimal"]) } ?: "—"),
                ResultRow("自然眨眼段视力变化", f["natural_change_logmar"]?.let(VisualStability::lines) ?: "—"),
                ResultRow("坚持睁眼段视力变化", f["open_change_logmar"]?.let(VisualStability::lines) ?: "—"),
                ResultRow("视觉维持率（旧指标）", f["vmr"]?.let { decimalString(it, 2) } ?: "—"),
                ResultRow("眨眼前 → 后 2 秒答对率", if (f["blink_recovery_before"] != null) "${pct(f["blink_recovery_before"])} → ${pct(f["blink_recovery_after"])}" else "—"),
            )))
            if (report.intervalRows.isNotEmpty()) add(ResultSection("距上次眨眼的作答（描述性，不参与判断）", report.intervalRows))
            add(ResultSection("数据可靠性", report.qualityRows.ifEmpty { listOf(
                ResultRow("双眼可见的帧", pct(f["valid_frame_ratio"])),
                ResultRow("距离在 40 cm 附近", pct(f["distance_in_range_ratio"])),
                ResultRow("头部明显偏转", pct(f["head_turn_ratio"])),
            ) }))
            state.previousReport?.let { previous -> add(ResultSection("与上一次对比", listOf(
                ResultRow("眨眼频率", "${fmt1(previous.blinkRatePerMin)} → ${fmt1(report.blinkRatePerMin)} 次/分"),
                ResultRow("最长坚持睁眼", "${fmt1(previous.longestOpenSec)} → ${fmt1(report.longestOpenSec)} 秒"),
                ResultRow("坚持睁眼答对率", "${pct(previous.accuracyOpen)} → ${pct(report.accuracyOpen)}"),
                ResultRow("结论", "${previous.riskLevel.label} → ${report.riskLevel.label}"),
            ))) }
            profileSection(state.fields, state.subject)?.let(::add)
            add(ResultSection("完整指标", report.indicators.map { ResultRow("", it) }))
        }
        return ResultReport(
            kind = "DRY_EYE", level = level,
            badge = if (level == ScreeningRiskLevel.UNKNOWN) "需要重测" else level.label,
            title = if (state.afterRest) "休息后复测：$title" else title,
            advice = report.advice, mood = mood(level), metrics = metrics, evidence = report.evidence,
            problems = if (report.valid) emptyList() else report.validityReasons,
            sections = sections, version = DryEyeAssessment.VERSION, qualityNotes = report.qualityNotes,
        )
    }

    // endregion

    // region 老视与斜视

    fun screening(s: ScreeningState): ResultReport? {
        if (s.step != ScreeningStep.RESULT) return null
        val strabismus = s.kind == ScreeningKind.STRABISMUS
        val path = s.presbyopiaPath ?: if (s.mode.startsWith("标准")) PresbyopiaPath.A1 else PresbyopiaPath.B
        val level = s.riskLevel
        val valid = level != ScreeningRiskLevel.UNKNOWN
        val badge = if (!valid) "需要重测" else level.label
        val title = when {
            !valid -> "数据不足，暂时无法判断"
            strabismus -> when (level) {
                ScreeningRiskLevel.LOW -> "眼位评估：健康"
                ScreeningRiskLevel.UNCERTAIN -> "斜视评估：低风险"
                ScreeningRiskLevel.MEDIUM -> "斜视评估：中风险"
                else -> "斜视评估：高风险"
            }
            else -> when (level) {
                ScreeningRiskLevel.LOW -> "老视评估：健康"
                ScreeningRiskLevel.UNCERTAIN -> "老视评估：低风险"
                ScreeningRiskLevel.MEDIUM -> "老视评估：中风险"
                else -> "老视评估：高风险"
            }
        }
        val advice = when {
            !valid -> "关键数据不足，请改善测试条件并重新完成测试。"
            level == ScreeningRiskLevel.UNCERTAIN -> if (strabismus) "本次未发现明显异常眼位，属低风险；如日常有歪头、重影等情况建议在光线均匀处复测。"
                else "当前调节能力属低风险范围，建议定期复查并保持良好用眼习惯。"
            strabismus && level == ScreeningRiskLevel.HIGH -> "建议尽快到斜视专科就诊，做遮盖试验与三棱镜检查。"
            strabismus && level == ScreeningRiskLevel.MEDIUM -> "建议近期到眼科复查眼位；平时留意孩子是否歪头、眯眼或一只眼往外飘。"
            strabismus -> "本次采集未见明显眼位异常。"
            path == PresbyopiaPath.B -> if (level == ScreeningRiskLevel.LOW) "戴这副眼镜看近基本够用；如果看近处不舒服，仍建议到眼科检查。"
                else "戴现有眼镜看近仍吃力，建议到眼科验光，看看眼镜度数是否合适。"
            path == PresbyopiaPath.C -> if (level == ScreeningRiskLevel.LOW) "当前状态下看近基本够用；建议验光确认看远的矫正后，再做一次标准测试。"
                else "看近较吃力，建议到眼科验光，确认看远和看近的矫正。"
            level == ScreeningRiskLevel.HIGH -> "建议到眼科验光并检查调节功能，评估是否需要配老花镜。"
            level == ScreeningRiskLevel.MEDIUM -> "建议用同样的眼镜再测一次；看近处吃力时请到眼科检查。"
            else -> "调节能力与年龄基本相符；如果看近处不舒服，仍建议到眼科检查。"
        }
        val f = s.features
        fun status(key: String) = s.evidence.firstOrNull { it.key == key }?.status ?: EvidenceStatus.UNAVAILABLE
        fun nearMetricValue(eye: VisionEye, value: Double?): String = when {
            value == null -> "< 0.1"
            eye in s.nearResolutionLimitedEyes -> "≥ ${decimalString(value, 1)}（屏限）"
            else -> decimalString(value, 1)
        }
        val metrics = if (strabismus) listOf(
            ResultMetric("看近 3D 水平偏斜", f["fixation_hde_prism"]?.let { "${fmt1(kotlin.math.abs(it))} Δ" } ?: "—", status("alignment")),
            ResultMetric("看远 3D 水平偏斜", f["far_hde_prism"]?.takeIf { status("far") != EvidenceStatus.UNAVAILABLE }
                ?.let { "${fmt1(kotlin.math.abs(it))} Δ" } ?: "—", status("far")),
            ResultMetric("动态遮盖复位", f["cover_refix_median_prism"]?.let { "${fmt1(it)} Δ" } ?: "—", status("cover")),
            ResultMetric("双灯对称自检", f["near_delta_l1_l2_prism"]?.let { "Δ ${fmt1(it)} Δ" } ?: "—", status("symmetricCheck")),
        ) else if (path.standardAmplitude) listOf(
            ResultMetric("调节能力（较差眼）", f["amplitude_d"]?.let { "${fmt1(it)} D" } ?: "—", status("amplitude")),
            ResultMetric("初步 ADD", f["add_d"]?.let { if (it > 0.0) "+${decimalString(it, 2)} D" else "暂不需要" } ?: "—", EvidenceStatus.UNAVAILABLE),
            ResultMetric("40 cm 双眼视力", nearMetricValue(VisionEye.BOTH, f["near_both_decimal"]), status("near")),
            ResultMetric("看清最近距离", f["near_point_cm"]?.let { "${it.toInt()} cm" } ?: "—", status("amplitude")),
        ) else listOf(
            ResultMetric("40 cm 右眼", nearMetricValue(VisionEye.RIGHT, f["near_right_decimal"]), status("near")),
            ResultMetric("40 cm 左眼", nearMetricValue(VisionEye.LEFT, f["near_left_decimal"]), status("near")),
            ResultMetric("40 cm 双眼", nearMetricValue(VisionEye.BOTH, f["near_both_decimal"]), status("near")),
            ResultMetric("检查方式", "${path.code} ${path.short}", EvidenceStatus.UNAVAILABLE),
        )
        val sections = buildList {
            if (strabismus) {
                s.evidence.firstOrNull { it.key == "riskConfidence" }?.let {
                    add(ResultSection("风险估计置信度", listOf(ResultRow("等级", it.summary)) +
                        it.details.map { reason -> ResultRow("依据", reason) }))
                }
                add(ResultSection("注视眼位", listOf(
                    ResultRow("水平偏斜", "${fmt1(f["fixation_hde_prism"])} Δ（误差 ±${fmt1(f["fixation_hde_ci_half_prism"])}）"),
                    ResultRow("垂直偏斜", "${fmt1(f["fixation_vde_prism"])} Δ（误差 ±${fmt1(f["fixation_vde_ci_half_prism"])}）"),
                    ResultRow("逐帧标准差", "${fmt1(f["fixation_hde_sd_prism"])} / ${fmt1(f["fixation_vde_sd_prism"])} Δ"),
                    ResultRow("有效帧 / 最长连续", "${f["fixation_frames"]?.toInt() ?: 0} 帧 / ${fmt1((f["fixation_continuous_ms"] ?: 0.0) / 1000)} 秒"),
                )))
                add(ResultSection("看远映光差", listOf(
                    ResultRow("水平偏斜", f["far_hde_ci_half_prism"]?.let { "${fmt1(f["far_hde_prism"])} Δ（误差 ±${fmt1(it)}）" } ?: "未评估"),
                    ResultRow("垂直偏斜", f["far_vde_ci_half_prism"]?.let { "${fmt1(f["far_vde_prism"])} Δ（误差 ±${fmt1(it)}）" } ?: "未评估"),
                    ResultRow("有效帧 / 最长连续", "${f["far_frames"]?.toInt() ?: 0} 帧 / ${fmt1((f["far_continuous_ms"] ?: 0.0) / 1000)} 秒"),
                )))
                add(ResultSection("动态遮盖（4 步对称双灯）", listOf(
                    ResultRow("再注视中位偏移", "${fmt1(f["cover_refix_median_prism"])} Δ"),
                    ResultRow("可用事件", "${f["cover_refix_events"]?.toInt() ?: 0} 次"),
                    ResultRow("无遮盖时的抖动", f["cover_noise_floor_prism"]?.let { "${fmt1(it)} Δ" } ?: "—"),
                    ResultRow("相机识别动作", "${s.coverMarks.count { it.source == "CAMERA" }}/${StrabismusProtocol.COVER_SEQUENCE.size} 个动作"),
                )))
                if (f["symmetric_dual_used"] == 1.0) {
                    add(ResultSection("上下对称双灯 3D 自检", listOf(
                        ResultRow("看近跨灯差 ΔL1–L2", f["near_delta_l1_l2_prism"]?.let { "${fmt1(it)} Δ" } ?: "—"),
                        ResultRow("看远跨灯差 ΔL1–L2", f["far_delta_l1_l2_prism"]?.let { "${fmt1(it)} Δ" } ?: "—"),
                        ResultRow("拟合硬件显示延迟", f["near_lag_ms"]?.let { "${fmt1(it)} ms" } ?: "—"),
                    )))
                }
                add(ResultSection("数据质量", listOf(
                    ResultRow("可测阶段有效帧", pct(f["quality_rate"])),
                    ResultRow("光学测量有效帧", "${s.opticalValidFrames} 帧"),
                    ResultRow("相机帧", "${s.cameraFrames} 帧"),
                )))
            } else {
                val near = s.answers.filter { it.step == ScreeningStep.NEAR_VISION }
                add(ResultSection("40 cm 近视力", listOf(
                    ResultRow("右眼", f["near_right_decimal"]?.let { nearMetricValue(VisionEye.RIGHT, it) } ?: "未通过最大档"),
                    ResultRow("左眼", f["near_left_decimal"]?.let { nearMetricValue(VisionEye.LEFT, it) } ?: "未通过最大档"),
                    ResultRow("双眼", f["near_both_decimal"]?.let { nearMetricValue(VisionEye.BOTH, it) } ?: "未通过最大档"),
                    ResultRow("作答", "${near.size} 题，答对 ${near.count { it.correct }} 题"),
                )))
                add(ResultSection("不同距离的视力（双眼）", PresbyopiaProtocol.CURVE_DISTANCES.map { cm ->
                    if (cm in s.curveSkippedDistances) {
                        ResultRow("${cm.toInt()} cm", "单人跳过")
                    } else {
                        val c = s.curvePoints.firstOrNull { it.distanceCm == cm }
                        val text = when {
                            c?.thresholdDecimal == null -> "未通过"
                            c.resolutionLimited -> "≥ ${decimalString(c.thresholdDecimal.toDouble(), 1)}（屏限）"
                            else -> decimalString(c.thresholdDecimal.toDouble(), 1)
                        }
                        ResultRow("${cm.toInt()} cm", text)
                    }
                }))
                if (path.standardAmplitude) {
                    add(ResultSection("单眼移近法（看清最近距离）", s.nearPoints.groupBy { it.eye }.flatMap { (eye, points) ->
                        points.mapIndexed { i, p ->
                            ResultRow("${eye.label}第 ${i + 1} 次", if (p.censored) "< ${PresbyopiaProtocol.PUSH_MIN_CM.toInt()} cm 仍清晰" else
                                "${fmt1(p.distanceCm.toDouble())} cm（${fmt1(100.0 / p.distanceCm)} D）· 速度 ${p.speedCmPerSec?.let { fmt1(it.toDouble()) } ?: "—"} cm/秒")
                        }
                    } + listOf(
                        ResultRow("右眼调节幅度", "${fmt1(f["amplitude_right_d"])} D（标准差 ${fmt1(f["amplitude_right_sd_d"])}）"),
                        ResultRow("左眼调节幅度", "${fmt1(f["amplitude_left_d"])} D（标准差 ${fmt1(f["amplitude_left_sd_d"])}）"),
                        ResultRow("同龄参考", "最低 ${fmt1(f["hofstetter_min_d"])} D · 平均 ${fmt1(f["hofstetter_mean_d"])} D"),
                        ResultRow("初步 ADD", f["add_d"]?.let { "+${decimalString(it, 2)} D（仅供参考，配镜以验光为准）" } ?: "—"),
                    )))
                    add(ResultSection("远近切换（探索性，受手持移动速度影响仅供参考）", if (f["flipper_completed"] == 1.0) listOf(
                        ResultRow("60 秒正确完整循环", "${f["flipper_cycles_per_min"]?.toInt() ?: 0} 个"),
                        ResultRow("答错", "${f["flipper_errors"]?.toInt() ?: 0} 题"),
                    ) else listOf(ResultRow("未完成", s.flipperIncomplete ?: "未进行"))))
                }
                add(ResultSection("测试条件", buildList {
                    add(ResultRow("检查路径", "${path.code} ${path.title}"))
                    PresbyopiaIntake.questions.forEach { q -> s.fields[q.key]?.let { add(ResultRow(q.key, it)) } }
                    if (path.standardAmplitude) add(ResultRow("作废的移近", "${s.invalidTrialCount} 次"))
                }))
            }
            if (s.history.isNotEmpty()) add(ResultSection("与上次对比", s.history.map { ResultRow("", it) }))
            profileSection(s.fields, s.subject)?.let(::add)
            add(ResultSection("完整报告", s.result.map { ResultRow("", it) }))
        }
        return ResultReport(
            kind = s.kind.name, level = level, badge = badge, title = title, advice = advice, mood = mood(level),
            metrics = metrics, evidence = s.evidence, problems = if (valid) emptyList() else s.findings,
            sections = sections, version = ScreeningAssessmentModel.version(s.kind),
            qualityNotes = if (strabismus) s.evidence.firstOrNull { it.key == "riskConfidence" }?.let { confidence ->
                listOf(listOfNotNull(confidence.summary, s.findings.firstOrNull()).joinToString("。"))
            }.orEmpty() else emptyList(),
            highlight = if (valid && !strabismus && path.standardAmplitude) eyeAge(f) else null,
        )
    }

    /**
     * 老视「你的眼睛年龄」：按较差眼的调节幅度用 Hofstetter 平均公式（18.5 − 0.3 × 年龄）反推。
     * 只有 A1 / A2 路径做了单眼移近法才有；近点比可测下限还近（调节幅度到上限）时只能说「不超过」某个年龄。
     */
    internal fun eyeAge(f: Map<String, Double?>): ResultHighlight? {
        val ampAge = f["amplitude_age_years"] ?: return null
        val amplitude = f["amplitude_d"] ?: return null
        val atLimit = amplitude >= PresbyopiaProtocol.MAX_AMPLITUDE_D - 1e-6
        val years = kotlin.math.round(ampAge).toInt()
        val value = if (atLimit) "不超过 $years 岁" else "约 $years 岁"
        val compare = f["age_years"]?.takeIf { !atLimit }?.let { real ->
            val diff = years - kotlin.math.round(real).toInt()
            when {
                diff >= 3 -> "比实际年龄大 $diff 岁"
                diff <= -3 -> "比实际年龄小 ${-diff} 岁"
                else -> "与实际年龄相当"
            }
        }
        return ResultHighlight("你的眼睛年龄", value, listOfNotNull(compare, "按看近调节能力推算，仅供参考").joinToString(" · "))
    }

    // endregion

    /** 本次使用的被测者资料（来自「我的」）；年龄由出生年份换算。 */
    private fun profileSection(fields: Map<String, String>, subject: TestSubject?): ResultSection? {
        val rows = listOfNotNull(subject?.let { ResultRow("被测者", "${it.name}（${SubjectProfiles.relationLabel(it.relation)}）") },
            fields["年龄"]?.let { ResultRow("年龄", "$it 岁") }) +
            SubjectProfiles.questions.filter { it.key != SubjectProfiles.BIRTH_YEAR && !fields[it.key].isNullOrBlank() }
                .map { ResultRow(it.title, fields[it.key].orEmpty()) }
        return rows.takeIf { it.isNotEmpty() }?.let { ResultSection("被测者资料", it) }
    }

    private fun fmt1(v: Double?) = v?.let { decimalString(it, 1) } ?: "—"
    private fun pct(v: Double?) = v?.let { "${(it * 100).toInt()}%" } ?: "—"
}

/** 苹果端经快照 JSON 读取结果页。 */
internal fun ResultReport.toRecordObject(): RecordObject = RecordObject().apply {
    put("kind", kind); put("level", level.name); put("badge", badge); put("title", title); put("advice", advice)
    put("mood", mood.name); put("valid", valid); put("version", version); put("footnote", ResultReports.FOOTNOTE)
    put("metrics", RecordArray(metrics.map { m -> RecordObject().apply {
        put("label", m.label); put("value", m.value); put("status", m.status.name)
    } }))
    put("evidence", evidence.toRecordArray())
    put("problems", RecordArray(problems))
    put("qualityNotes", RecordArray(qualityNotes))
    highlight?.let { h -> put("highlight", RecordObject().apply { put("label", h.label); put("value", h.value); put("note", h.note) }) }
    put("sections", RecordArray(sections.map { section -> RecordObject().apply {
        put("title", section.title)
        put("rows", RecordArray(section.rows.map { r -> RecordObject().apply { put("label", r.label); put("value", r.value) } }))
    } }))
}
