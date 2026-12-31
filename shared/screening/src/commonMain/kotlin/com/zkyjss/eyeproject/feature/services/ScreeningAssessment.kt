package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.strabismuslab.SymmetricDualCodeProtocol
import com.zkyjss.eyeproject.strabismuslab.SymmetricStageAnalysis
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 风险等级仅供研究原型演示；UNKNOWN（数据无效）不能解释为正常或低风险。
 * 眼位各环节未通过验真时用 UNKNOWN，已验真的单项可单独显示。
 * UNCERTAIN（rules-2 起）：数据有效，但指标落在测量误差范围内、无法区分正常与异常——建议延长测试或复测，
 * 不给出居中等级，也不能当作正常。
 */
enum class ScreeningRiskLevel(val label: String) {
    LOW("健康"), MEDIUM("中风险"), HIGH("高风险"), UNCERTAIN("低风险"), UNKNOWN("无法评估"),
}

/** 所有自测统一明确四级诊断结论：健康 / 低风险 / 中风险 / 高风险。 */
fun ScreeningRiskLevel.labelFor(kind: ScreeningKind): String = when (this) {
    ScreeningRiskLevel.LOW -> "健康"
    ScreeningRiskLevel.UNCERTAIN -> "低风险"
    ScreeningRiskLevel.MEDIUM -> "中风险"
    ScreeningRiskLevel.HIGH -> "高风险"
    ScreeningRiskLevel.UNKNOWN -> "无法评估"
}

/** 未经临床标定的探索性评估；所有数值都保持原始物理或归一化单位。 */
data class ScreeningAssessment(
    val version: String,
    val quality: String,
    val riskLevel: ScreeningRiskLevel,
    val riskScope: String,
    val category: String,
    val features: Map<String, Double?>,
    val findings: List<String>,
    val limitations: List<String>,
    /** 判定依据（证据族）；结果页「判断依据」与导出记录据此展示。 */
    val evidence: List<Evidence> = emptyList(),
) {
    fun displayLines(): List<String> = buildList {
        add("评估依据：$category（数据质量：$quality；$version）")
        addAll(findings)
        addAll(limitations)
    }
}

object ScreeningAssessmentModel {
    /** 双眼时空验真、恒亮遮盖跟踪和分段拒判。 */
    const val VERSION = "strabismuslab-sym-v46-v40-motion-cover"

    /**
     * 老视规则 4。双眼移近两次，按调节幅度取均值。阅读困难辅助提示复核，不改变分流。
     */
    const val PRESBYOPIA_VERSION = "presbyopia-binocular-rules-5"

    fun version(kind: ScreeningKind): String = if (kind == ScreeningKind.PRESBYOPIA) PRESBYOPIA_VERSION else VERSION

    // region 老视

    /** 双眼调节幅度：每次近点按 100 / 近点（cm）换算为 D，两次取算术平均；近点 < 12 cm 按可测上限计。 */
    private class EyeAmplitude(val eye: VisionEye, points: List<NearPoint>) {
        val count = points.size
        private val censored = points.count { it.censored }
        val clearBelowMin = censored == PresbyopiaProtocol.PUSH_REPEATS && count == censored
        val values = points.map { if (it.censored || it.distanceCm <= 0f) PresbyopiaProtocol.MAX_AMPLITUDE_D else 100.0 / it.distanceCm }
        val mean: Double? = values.takeIf { count == PresbyopiaProtocol.PUSH_REPEATS }?.average()
        val sd: Double? = mean?.takeIf { values.size >= 2 }?.let { m -> sqrt(values.sumOf { (it - m) * (it - m) } / (values.size - 1)) }
        val range = PresbyopiaProtocol.amplitudeRange(points.filter { !it.censored }.map { it.distanceCm.toDouble() }, censored > 0)
        val speed = median(points.mapNotNull { it.speedCmPerSec?.toDouble() })
        val rangeText get() = "${fmt(range.first)}–${if (range.second >= PresbyopiaProtocol.MAX_AMPLITUDE_D) "${fmt(range.second)}+" else fmt(range.second)} D"
    }

    fun presbyopia(state: ScreeningState): ScreeningAssessment {
        // 旧状态（无路径）按原「标准 / 日常模式」对应 A1 / B
        val path = state.presbyopiaPath ?: if (state.mode.startsWith("标准")) PresbyopiaPath.A1 else PresbyopiaPath.B
        val standard = path.standardAmplitude
        val near = state.answers.filter { it.step == ScreeningStep.NEAR_VISION }
        val flip = state.answers.filter { it.step == ScreeningStep.FLIPPER }
        fun threshold(eye: VisionEye) = NearAcuity.threshold(near, eye)?.toDouble()
        val reading = state.fields[PresbyopiaIntake.READING]
        val often = reading == PresbyopiaIntake.OFTEN
        val right = threshold(VisionEye.RIGHT)
        val left = threshold(VisionEye.LEFT)
        val both = threshold(VisionEye.BOTH)
        val reducedEyes = listOf(VisionEye.RIGHT to right, VisionEye.LEFT to left, VisionEye.BOTH to both)
            .filter { (_, value) -> value == null || value < 0.5 }.map { it.first }
        val age = state.fields["年龄"]?.toDoubleOrNull()
        val minAmp = age?.let(PresbyopiaProtocol::minimumAmplitude)
        val avgAmp = age?.let(PresbyopiaProtocol::averageAmplitude)
        val eyes = if (standard && !state.pushSkipped) PresbyopiaProtocol.PUSH_EYES.map { eye -> EyeAmplitude(eye, state.nearPoints.filter { it.eye == eye }) } else emptyList()
        val binocular = eyes.singleOrNull()
        val amplitude = binocular?.mean
        val clearBelowMin = binocular?.clearBelowMin == true
        val ampAge = amplitude?.takeUnless { clearBelowMin }?.let(PresbyopiaProtocol::amplitudeAge)
        val addD = amplitude?.let(PresbyopiaProtocol::tentativeAdd)
        val flipDone = standard && state.flipperIncomplete == null && flip.isNotEmpty()
        val cycles = PresbyopiaProtocol.flipperCycles(flip)
        val curve = state.curvePoints
        fun curveAt(cm: Float) = curve.firstOrNull { it.distanceCm == cm }?.thresholdDecimal?.toDouble()
        val features = linkedMapOf<String, Double?>(
            "age_years" to age,
            "near_right_decimal" to right, "near_left_decimal" to left, "near_both_decimal" to both,
            "amplitude_both_d" to amplitude, "amplitude_both_sd_d" to binocular?.sd,
            "reading_difficulty" to PresbyopiaIntake.readingChoices.take(3).indexOf(reading).takeIf { it >= 0 }?.toDouble(),
            "amplitude_d" to amplitude,
            "amplitude_low_d" to binocular?.range?.first, "amplitude_high_d" to binocular?.range?.second,
            "both_clear_below_min" to if (clearBelowMin) 1.0 else 0.0,
            "near_point_cm" to amplitude?.let { 100.0 / it },
            "push_speed_cm_s" to median(eyes.mapNotNull { it.speed }),
            "hofstetter_min_d" to minAmp,
            "hofstetter_mean_d" to avgAmp,
            "amplitude_age_years" to ampAge,
            "add_d" to addD,
            "flipper_seconds" to if (flipDone) PresbyopiaProtocol.FLIPPER_SECONDS.toDouble() else null,
            "flipper_cycles" to if (flipDone) cycles.toDouble() else null,
            "flipper_cycles_per_min" to if (flipDone) cycles * 60.0 / PresbyopiaProtocol.FLIPPER_SECONDS else null,
            "flipper_errors" to if (flipDone) flip.count { !it.correct }.toDouble() else null,
            "flipper_completed" to if (flipDone) 1.0 else 0.0,
            "curve_67_decimal" to curveAt(67f), "curve_50_decimal" to curveAt(50f), "curve_33_decimal" to curveAt(33f),
            "path_standard_amplitude" to if (standard) 1.0 else 0.0,
            "path_near_glasses" to if (path == PresbyopiaPath.B) 1.0 else 0.0,
            "path_limited" to if (path == PresbyopiaPath.C) 1.0 else 0.0,
            "invalid_trials" to state.invalidTrialCount.toDouble(),
        )
        val qualityReasons = buildList {
            for (eye in VisionEye.entries) {
                val count = near.count { it.eye == eye }
                if (eye in state.nearResolutionLimitedEyes && (threshold(eye) ?: 0.0) < 0.5)
                    add("${eye.label}近视力：屏幕无法显示 0.5 档，无法确认看近视力")
                else if (!NearAcuity.complete(near, eye)) add("${eye.label}近视力：有效作答 $count 题，尚未确认视力档位")
            }
            if (curve.count { it.thresholdDecimal != null } < 2) {
                val missing = PresbyopiaProtocol.CURVE_DISTANCES.mapNotNull { cm ->
                    val reason = when {
                        cm in state.curveSkippedDistances -> "已跳过"
                        curve.none { it.distanceCm == cm } -> "未完成"
                        curveAt(cm) == null -> "未测得视力阈值"
                        else -> return@mapNotNull null
                    }
                    "${cm.toInt()} cm $reason"
                }
                add("多距离视力有效距离不足 2 个：${missing.joinToString("，")}")
            }
            if (standard) {
                if (state.pushSkipped) add("双眼移近：测距中断，已跳过移近")
                else eyes.filter { it.count != PresbyopiaProtocol.PUSH_REPEATS }
                    .forEach { add("${it.eye.label}有效移近测量不足 ${PresbyopiaProtocol.PUSH_REPEATS} 次，已记录 ${it.count} 次") }
                if (age == null) add("缺少年龄，无法与同龄参考对照")
            }
        }
        if (qualityReasons.isNotEmpty()) return ScreeningAssessment(PRESBYOPIA_VERSION, "不足", ScreeningRiskLevel.UNKNOWN,
            path.scope, "暂无法评估，请复测", features, qualityReasons,
            listOf("前置相机测距未经实物校准；近点为主观首次持续模糊终点。"))

        val nearStatus = if (reducedEyes.isEmpty()) EvidenceStatus.NORMAL else EvidenceStatus.ABNORMAL
        fun nearValueLabel(eye: VisionEye, value: Double?): String {
            if (value == null) return "未通过最大档"
            val limited = eye in state.nearResolutionLimitedEyes
            return if (limited) "≥ ${fmt(value)}（屏限）" else fmt(value)
        }
        val nearText = "右眼 ${nearValueLabel(VisionEye.RIGHT, right)} · 左眼 ${nearValueLabel(VisionEye.LEFT, left)} · 双眼 ${nearValueLabel(VisionEye.BOTH, both)}"
        val curveText = PresbyopiaProtocol.CURVE_DISTANCES.joinToString(" · ") { cm ->
            when {
                cm in state.curveSkippedDistances -> "${cm.toInt()} cm 已跳过（单人测试）"
                else -> {
                    val pt = curve.firstOrNull { it.distanceCm == cm }
                    val v = pt?.thresholdDecimal?.toDouble()
                    val label = when {
                        v == null -> "未通过"
                        pt.resolutionLimited -> "≥ ${fmt(v)}（屏限）"
                        else -> fmt(v)
                    }
                    "${cm.toInt()} cm $label"
                }
            }
        }
        // 原文：以 15 − 0.25×年龄 为最小调节幅度参考；误差范围整体低于参考才算偏低，越线但范围覆盖参考线 → 不确定。
        // 两次都在 12 cm 内仍清晰时，封顶值只是下界，不能当成实测模糊点判弱。
        val eyeStatus = eyes.associate { e ->
            e.eye to if (e.clearBelowMin) EvidenceStatus.NORMAL
            else guardBand(e.mean!!, e.range.first, e.range.second, normalMin = minAmp!!)
        }
        val ampStatus = if (standard) combineStatus(eyeStatus.values.toList()) else EvidenceStatus.UNAVAILABLE
        // 较早老视样下降：45 岁前、可靠地低于同龄最小值且不足舒适阅读所需（误差范围上界都不够）
        val early = ampStatus == EvidenceStatus.ABNORMAL && age!! < 45 && binocular!!.range.second < PresbyopiaProtocol.COMFORT_RESERVE_D
        val reviewReading = often && reducedEyes.isEmpty() && ampStatus != EvidenceStatus.ABNORMAL
        val status = when {
            reviewReading -> "自述经常阅读困难，建议复核近用视力"
            path == PresbyopiaPath.B -> if (reducedEyes.isEmpty()) "戴现有眼镜时看近基本够用" else "戴现有眼镜时看近仍较吃力"
            path == PresbyopiaPath.C -> if (reducedEyes.isEmpty()) "当前戴镜状态下看近基本够用" else "当前戴镜状态下看近较吃力"
            clearBelowMin && reducedEyes.isEmpty() -> "双眼调焦正常"
            clearBelowMin -> "双眼调焦正常，近视力需关注"
            early -> "存在较早老视样功能下降"
            ampStatus == EvidenceStatus.ABNORMAL -> "调节功能较同龄人偏低"
            ampStatus == EvidenceStatus.UNCERTAIN -> "调节能力接近同龄参考线，建议复测"
            else -> "调节能力与实际年龄基本匹配"
        }
        val evidence = listOf(
            Evidence("amplitude", "调节能力与同龄人比较", ampStatus,
                when {
                    path == PresbyopiaPath.B -> "戴近用眼镜测试，不做标准调节幅度测量"
                    path == PresbyopiaPath.C -> "远用矫正条件不符合标准，不做标准调节幅度测量"
                    clearBelowMin -> "两次移近均在 12 cm 以内仍清晰，双眼调焦正常"
                    early -> "调节能力明显低于同龄最低参考，也不够舒适阅读"
                    ampStatus == EvidenceStatus.ABNORMAL -> "调节能力明显低于同龄最低参考（${fmt(minAmp!!)} D）"
                    ampStatus == EvidenceStatus.UNCERTAIN -> "调节能力略低于同龄参考，但在测量误差范围内"
                    else -> "调节能力不低于同龄最低参考（${fmt(minAmp!!)} D）"
                },
                if (clearBelowMin) listOf("双眼两次均 < 12 cm，未测到模糊点，不用 12 cm 反推调节年龄。")
                else if (!standard) listOf("检查路径 ${path.code}：${path.title}") else buildList {
                    eyes.forEach { e ->
                        add("${e.eye.label}：${e.values.joinToString(" / ") { fmt(it) }} D → 平均 ${fmt(e.mean!!)} D" +
                            "（标准差 ${e.sd?.let(::fmt) ?: "—"} D，考虑测距误差 ${e.rangeText}）")
                    }
                    add("同龄参考：最低 ${fmt(minAmp!!)} D、平均 ${fmt(avgAmp!!)} D（Hofstetter 公式，${age!!.toInt()} 岁）")
                    add("40 cm 阅读需调节 ${fmt(PresbyopiaProtocol.READING_DEMAND_D)} D，舒适阅读约需 ${fmt(PresbyopiaProtocol.COMFORT_RESERVE_D)} D")
                    add("判定：双眼两次测量的误差范围整体低于同龄参考才提示偏低，仅供筛查参考")
                },
                components = PresbyopiaProtocol.PUSH_EYES.associate { eye ->
                    eye.name.lowercase() to (eyeStatus[eye] ?: EvidenceStatus.UNAVAILABLE)
                }),
            Evidence("near", "40 cm 看近视力", nearStatus,
                if (reducedEyes.isEmpty()) "右眼、左眼、双眼在 40 cm 都能看清 0.5 及以上"
                else "${reducedEyes.joinToString("、") { it.label }}在 40 cm 看近视力低于 0.5",
                buildList {
                    add(nearText)
                    add("不同距离双眼视力：$curveText")
                    add("每档最多 4 题，答对 3 题通过，试探档不单独计分；老视手机初筛参考 ≥ 0.5")
                    if (state.nearResolutionLimitedEyes.isNotEmpty() || curve.any { it.resolutionLimited }) {
                        add("注：标有「屏限」表示已达到本机屏幕清晰显示的最小视标极限，并非您的实际视力上限；老视初筛重点识别 0.5 以下近视力下降。")
                    }
                },
                components = VisionEye.entries.associate { eye ->
                    eye.name.lowercase() to if (eye in reducedEyes) EvidenceStatus.ABNORMAL else EvidenceStatus.NORMAL
                }),
        )
        val findings = buildList {
            if (often) add("您经常需要把小字拿远才能看清，建议结合日常阅读距离和戴镜情况复查。")
            if (clearBelowMin) {
                add("双眼两次移近至 12 cm 以内仍能看清，调焦正常。")
            } else if (standard) {
                add("$status：${eyes.joinToString("、") { "${it.eye.label}调节幅度约 ${fmt(it.mean!!)} D" }}（${PresbyopiaProtocol.PUSH_REPEATS} 次平均），" +
                    "同龄最低参考 ${fmt(minAmp!!)} D、平均 ${fmt(avgAmp!!)} D。")
                add("40 cm 阅读需调节 ${fmt(PresbyopiaProtocol.READING_DEMAND_D)} D；舒适阅读一般需约 ${fmt(PresbyopiaProtocol.COMFORT_RESERVE_D)} D（保留一半储备），" +
                    "本次${if (amplitude!! >= PresbyopiaProtocol.COMFORT_RESERVE_D) "可满足" else "不足"}。")
                add(if (addD!! > 0.0) "初步 ADD 约 +${decimalString(addD, 2)} D（40 cm 阅读需求减去一半调节幅度估算，仅供参考，配镜以验光为准）。"
                    else "按调节幅度估算，40 cm 阅读暂不需要加光（初步估算，仅供参考）。")
            } else {
                add("$status：40 cm 近视力 $nearText（${path.title}）。")
                add("不同距离双眼视力：$curveText。")
            }
            if (reducedEyes.isNotEmpty()) add("${reducedEyes.joinToString("、") { it.label }}在 40 cm 处看近的视力低于 0.5，看小字可能吃力。")
            if (standard) add(if (flipDone) "远近切换 ${PresbyopiaProtocol.FLIPPER_SECONDS} 秒完成 $cycles 个正确完整循环（50 → 25 → 50 cm）、答错 ${flip.count { !it.correct }} 次；" +
                "受手持移动速度影响，为探索性参考指标，暂无正常范围，不参与判断。" else "远近切换未完成：${state.flipperIncomplete ?: "未进行"}。")
            ampAge?.let { add("调节年龄参考约 ${it.toInt()} 岁（按平均调节幅度公式反推，未经验证，仅供参考）。") }
        }
        val riskLevel = when {
            early || (ampStatus == EvidenceStatus.ABNORMAL && nearStatus == EvidenceStatus.ABNORMAL) -> ScreeningRiskLevel.HIGH
            ampStatus == EvidenceStatus.ABNORMAL || nearStatus == EvidenceStatus.ABNORMAL -> ScreeningRiskLevel.MEDIUM
            reviewReading || ampStatus == EvidenceStatus.UNCERTAIN -> ScreeningRiskLevel.UNCERTAIN
            else -> ScreeningRiskLevel.LOW
        }
        return ScreeningAssessment(PRESBYOPIA_VERSION, "可用于探索性评估", riskLevel, path.scope, status, features, findings,
            buildList {
                when (path) {
                    PresbyopiaPath.B -> {
                        add("戴着现有的近用眼镜测试，结果反映戴镜后的效果，不代表眼睛本身的调节能力，也不估算 ADD。")
                        add(if (PresbyopiaIntake.a2WithoutGlasses(state.fields)) "您摘下老花镜后符合裸眼标准测试条件，可「换一种戴镜方式再测」选不戴眼镜，评估调节能力。"
                            else "可「换一种戴镜方式再测」，对比不同戴镜状态下的看近表现。")
                    }
                    PresbyopiaPath.C -> add("${PresbyopiaIntake.limitedReason(state.fields)}；本次只评价当前状态下的近视觉，" +
                        "不做标准调节幅度测量，也不估算 ADD。建议验光确认看远的矫正后再测。")
                    else -> Unit
                }
                add("前置相机测距及屏幕像素密度未经实物校准；分级规则未经临床验证，需结合验光与调节检查解释。")
            }, evidence)
    }

    // endregion

    // region 斜视

    private fun stageProblem(stage: String, sample: SymmetricStageAnalysis?): String {
        if (sample == null) return "${stage}时没能连续识别双眼反光"
        fun which(left: Boolean, right: Boolean) = when {
            !left && !right -> "双眼"
            !left -> "左眼"
            else -> "右眼"
        }
        return with(sample) {
            when {
                !bothCodeVerified -> "${stage}时${which(left.codeVerified, right.codeVerified)}反光未能匹配双灯变化"
                left.spatialVerified && right.spatialVerified && !bothSpatialVerified -> "${stage}时双灯反光方向不稳定"
                !bothSpatialVerified -> "${stage}时${which(left.spatialVerified, right.spatialVerified)}反光位置不稳定"
                effectiveFrames < SymmetricDualCodeProtocol.MIN_LIT_FRAMES -> "${stage}仅取得 $effectiveFrames 帧，需要至少 ${SymmetricDualCodeProtocol.MIN_LIT_FRAMES} 帧"
                originalAsymmetry != null && !calibrated -> "${stage}双眼反光已确认（$effectiveFrames 帧），缺少遮盖参考，暂不能计算眼位"
                else -> "${stage}眼位不稳定"
            }
        }
    }

    fun strabismus(
        state: ScreeningState,
        samples: List<EyeMotionSample>,
        eligible: Int,
        eligibleValid: Int,
        nearSym: SymmetricStageAnalysis? = null,
        farSym: SymmetricStageAnalysis? = null,
        coverIssue: String? = null,
    ): ScreeningAssessment {
        // 分段验真先于提取任何数值。保留原始样本用于复核，禁止将旧单点解算补进正式报告。
        val near = nearSym?.takeIf { it.reportable() }
        val far = farSym?.takeIf { it.reportable() }
        val m = StrabismusMeasures.compute(samples, state.coverMarks, emptySet(), near)
        val qualityRate = if (eligible > 0) eligibleValid.toDouble() / eligible else 0.0
        val refixations = m.refixations
        val refixMedian = if (refixations.size == 2 && refixations[0].eye != refixations[1].eye) {
            median(refixations.map { it.amplitudePrism })
        } else null
        val coverThresh = maxOf(StrabismusProtocol.COVER_SIGNIFICANT_MIN_PRISM, StrabismusProtocol.REFIX_PRISM,
            m.refixNoisePrism ?: 9.0)
        val coverStatus = when {
            refixMedian == null -> EvidenceStatus.UNAVAILABLE
            refixMedian >= coverThresh -> EvidenceStatus.ABNORMAL
            else -> EvidenceStatus.NORMAL
        }
        val nearEvidence = alignmentEvidence("alignment", "看近", near)
        val farEvidence = alignmentEvidence("far", "看远", far)
        val qualityReasons = buildList {
            // 误差过大而不能确认超限时，需要重测该段，不按低风险分级。
            if (EvidenceStatus.UNCERTAIN in nearEvidence.components.values) add("看近眼位需要复测")
            if (EvidenceStatus.UNCERTAIN in farEvidence.components.values) add("看远眼位需要复测")
            val missingZero = listOfNotNull(nearSym,farSym).any { it.originalAsymmetry != null && !it.calibrated }
            if (missingZero || coverIssue != null) add(coverIssue ?: "遮盖时未取得稳定的单眼参考，请重测")
            // 缺少单眼零位并不解释所有失败，仍须逐段检查双灯信号。
            if (near == null) add(stageProblem("看近", nearSym))
            if (far == null) add(if (farSym == null && m.farDistanceRejectedFrames > 0)
                "看远时手机距离超出范围" else stageProblem("看远", farSym))
            if (near != null && refixMedian == null) add(when (refixations.singleOrNull()?.eye) {
                VisionEye.RIGHT -> "移开遮盖时没看清左眼"
                VisionEye.LEFT -> "移开遮盖时没看清右眼"
                else -> "移开遮盖时没能连续看清双眼"
            })
        }
        val highTriggered = nearEvidence.components["horizontal"] == EvidenceStatus.ABNORMAL ||
            (nearEvidence.components["vertical"] == EvidenceStatus.ABNORMAL && coverStatus == EvidenceStatus.ABNORMAL)
        // 采集不足时只能重测。保留通过验证的单项，不能把缺测当作低风险。
        val riskLevel = when {
            qualityReasons.isNotEmpty() -> ScreeningRiskLevel.UNKNOWN
            highTriggered -> ScreeningRiskLevel.HIGH
            nearEvidence.status == EvidenceStatus.ABNORMAL || coverStatus == EvidenceStatus.ABNORMAL -> ScreeningRiskLevel.MEDIUM
            nearEvidence.status == EvidenceStatus.NORMAL && farEvidence.status == EvidenceStatus.NORMAL &&
                coverStatus == EvidenceStatus.NORMAL -> ScreeningRiskLevel.LOW
            else -> ScreeningRiskLevel.UNCERTAIN
        }
        val confidence = when {
            near == null && far == null -> 0
            qualityReasons.isEmpty() && near?.stable() == true && far?.stable() == true -> 2
            else -> 1
        }
        val features = linkedMapOf<String, Double?>(
            "age_years" to state.fields["年龄"]?.toDoubleOrNull(),
            "quality_rate" to qualityRate,
            "near_raw_frames" to nearSym?.effectiveFrames?.toDouble(),
            "far_raw_frames" to farSym?.effectiveFrames?.toDouble(),
            "fixation_hde_prism" to near?.hde3dPrism,
            "fixation_vde_prism" to near?.vde3dPrism,
            "fixation_hde_sd_prism" to near?.sigmaGeomHdePrism,
            "fixation_vde_sd_prism" to near?.sigmaGeomVdePrism,
            "fixation_hde_ci_half_prism" to near?.sigmaGeomHdePrism?.times(1.96),
            "fixation_vde_ci_half_prism" to near?.sigmaGeomVdePrism?.times(1.96),
            "fixation_frames" to (near?.effectiveFrames ?: 0).toDouble(),
            "near_delta_l1_l2_prism" to near?.deltaL1L2Prism,
            "near_lag_ms" to near?.lagMs,
            "far_hde_prism" to far?.hde3dPrism,
            "far_vde_prism" to far?.vde3dPrism,
            "far_hde_sd_prism" to far?.sigmaGeomHdePrism,
            "far_vde_sd_prism" to far?.sigmaGeomVdePrism,
            "far_hde_ci_half_prism" to far?.sigmaGeomHdePrism?.times(1.96),
            "far_vde_ci_half_prism" to far?.sigmaGeomVdePrism?.times(1.96),
            "far_frames" to (far?.effectiveFrames ?: 0).toDouble(),
            "far_distance_rejected_frames" to m.farDistanceRejectedFrames.toDouble(),
            "far_delta_l1_l2_prism" to far?.deltaL1L2Prism,
            "cover_refix_median_prism" to refixMedian,
            "cover_refix_events" to refixations.size.toDouble(),
            "cover_noise_floor_prism" to m.refixNoisePrism?.takeIf { refixMedian != null },
            "symmetric_dual_used" to if (near != null || far != null) 1.0 else 0.0,
            "risk_evidence_confidence" to confidence.toDouble(),
        )
        val complete = riskLevel != ScreeningRiskLevel.UNKNOWN
        val evidence = listOf(
            nearEvidence,
            farEvidence,
            Evidence("cover", "移开遮盖后眼动", coverStatus,
                when {
                    refixMedian == null -> "没有取得连续的眼动记录"
                    coverStatus == EvidenceStatus.ABNORMAL -> "移开遮盖后眼动偏大"
                    else -> "移开遮盖后眼动在参考范围内"
                },
                if (refixMedian == null) emptyList() else refixations.map { "${it.eye.label} ${fmt(it.amplitudePrism)} Δ" }),
            Evidence("symmetricCheck", "双眼反光验证",
                if (near != null && far != null) EvidenceStatus.NORMAL else EvidenceStatus.UNAVAILABLE,
                if (near != null && far != null) "看近和看远的反光均已确认" else "双眼反光验证不完整"),
            Evidence("riskConfidence", "数据质量",
                when (confidence) { 0 -> EvidenceStatus.UNAVAILABLE; 1 -> EvidenceStatus.UNCERTAIN; else -> EvidenceStatus.NORMAL },
                if (complete) "已完成检测" else "需要重测", qualityReasons),
        )
        val findings = if (!complete) qualityReasons else buildList {
            add(nearEvidence.summary)
            add(farEvidence.summary)
            add(evidence.first { it.key == "cover" }.summary)
        }
        return ScreeningAssessment(VERSION, if (complete) "已验证" else "不足", riskLevel,
            "看近与看远眼位及移开遮盖后眼动", riskLevel.labelFor(ScreeningKind.STRABISMUS), features, findings,
            listOf("手机自测不能代替眼科检查。"), evidence)
    }

    private fun SymmetricStageAnalysis.stable() =
        (sigmaGeomHdePrism ?: Double.MAX_VALUE) <= StrabismusProtocol.STABLE_SD_H_PRISM &&
            (sigmaGeomVdePrism ?: Double.MAX_VALUE) <= StrabismusProtocol.STABLE_SD_V_PRISM

    private fun alignmentEvidence(key: String, label: String, stage: SymmetricStageAnalysis?): Evidence {
        val horizontal = stage?.let {
            horizontalStatus(abs(it.hde3dPrism), 1.96 * it.sigmaGeomHdePrism!!, it.stable())
        } ?: EvidenceStatus.UNAVAILABLE
        val vertical = stage?.let {
            verticalStatus(abs(it.vde3dPrism), 1.96 * it.sigmaGeomVdePrism!!, it.stable())
        } ?: EvidenceStatus.UNAVAILABLE
        val status = combineStatus(listOf(horizontal, vertical))
        val summary = when (status) {
            EvidenceStatus.UNAVAILABLE -> "${label}时没有取得可靠的眼位数据"
            EvidenceStatus.NORMAL -> "${label}时眼位在参考范围内"
            EvidenceStatus.UNCERTAIN -> "${label}时眼位需要复测"
            EvidenceStatus.ABNORMAL -> "${label}时眼位偏斜偏高"
        }
        return Evidence(key, "${label}眼位", status, summary,
            if (stage == null) emptyList() else listOf("水平 ${fmt(abs(stage.hde3dPrism))} Δ", "垂直 ${fmt(abs(stage.vde3dPrism))} Δ"),
            components = mapOf("horizontal" to horizontal, "vertical" to vertical))
    }

    private fun horizontalStatus(h: Double, hHalf: Double, stable: Boolean) = when {
        stable && h >= StrabismusProtocol.HIGH_H_PRISM -> EvidenceStatus.ABNORMAL
        h - hHalf >= StrabismusProtocol.HIGH_H_PRISM -> EvidenceStatus.ABNORMAL
        h >= StrabismusProtocol.HIGH_H_PRISM -> EvidenceStatus.UNCERTAIN
        else -> EvidenceStatus.NORMAL
    }

    private fun verticalStatus(v: Double, vHalf: Double, stable: Boolean) = when {
        stable && v >= StrabismusProtocol.HIGH_V_PRISM && v - vHalf >= 12.0 -> EvidenceStatus.ABNORMAL
        v - vHalf >= StrabismusProtocol.HIGH_V_PRISM -> EvidenceStatus.ABNORMAL
        v >= StrabismusProtocol.HIGH_V_PRISM -> EvidenceStatus.UNCERTAIN
        else -> EvidenceStatus.NORMAL
    }

    // endregion

    fun median(values: List<Double>): Double? = values.takeIf { it.isNotEmpty() }
        ?.sorted()?.let { if (it.size % 2 == 0) (it[it.size / 2 - 1] + it[it.size / 2]) / 2 else it[it.size / 2] }

    private fun fmt(value: Double): String = decimalString(value, 1)
}

/** 一次遮盖解除后的再注视测量。 */
data class Refixation(val eye: VisionEye, val amplitudePrism: Double, val speedDegPerSec: Double, val residualPrism: Double,
    val codeConfirmed: Boolean = false)

/** 斜视任务的客观测量（原文研究内容三（2）②③④）。 */
data class StrabismusMeasures(
    val hdePrism: Double?,
    val vdePrism: Double?,
    val hdeSdPrism: Double?,
    val vdeSdPrism: Double?,
    val fixationFrames: Int,
    val fixationContinuousMs: Long,
    val refixations: List<Refixation>,
    val rH: Double?,
    val rV: Double?,
    val dNorm: Double?,
    val bsi: Double?,
    /** 注视偏斜中位数的标准误（Δ），按约 200 ms 的相关时间折算有效独立帧数。 */
    val hdeSePrism: Double? = null,
    val vdeSePrism: Double? = null,
    /** 无遮盖时同长度窗口内「首末帧位移」的 95% 分位（Δ）：再注视幅度须超过这一测量噪声底。 */
    val refixNoisePrism: Double? = null,
    /** 看远眼位（越过手机注视 6 米外目标）：与注视同一算法，不要求屏幕注视 */
    val farHdePrism: Double? = null,
    val farVdePrism: Double? = null,
    val farHdeSdPrism: Double? = null,
    val farVdeSdPrism: Double? = null,
    val farHdeSePrism: Double? = null,
    val farVdeSePrism: Double? = null,
    val farFrames: Int = 0,
    val farContinuousMs: Long = 0L,
    val fixationObservedMs: Long = 0L,
    val farObservedMs: Long = 0L,
    val farDistanceRejectedFrames: Int = 0,
    val nearCodeConfirmed: Boolean = false,
    val farCodeConfirmed: Boolean = false,
) {
    companion object {
        /**
         * - 注视：每帧 HDE = 左右眼映光鼻侧偏心之差，VDE = 垂直偏心之差（只能消除左右一致的鼻侧偏移；共同偏离目标及个体 κ 角差异仍可造成伪偏斜）
         * - 看远：同样的差值，取看远阶段去掉开头 [StrabismusProtocol.FAR_SETTLE_MS] 后的帧。光源在 33 cm 处、
         *   视线平行看远时，光源偏在两眼鼻侧的角度相同，鼻侧坐标下两眼映光偏心相同、差值仍为零
         * - 遮盖：被解除遮盖的眼在点按后 [StrabismusProtocol.REFIX_SEARCH_MS] 内的偏心变化幅度、速度，以及相对注视基线的残余；
         *   同长度的注视段窗口给出噪声底
         * - 追踪：BSI = 0.5·r_h + 0.3·r_v + 0.2·(1 − d_norm)（原文初版公式）；r_h 取水平与斜向段、
         *   r_v 取垂直与斜向段的双眼速度相关；d_norm 为双眼相对位置波动 RMS / 眼动幅度，截断到 [0,1]
         */
        fun compute(
            samples: List<EyeMotionSample>, marks: List<CoverMark>, pursuitSegments: Set<Int> = setOf(0, 1, 2),
            nearReference: SymmetricStageAnalysis? = null,
        ): StrabismusMeasures {
            val k = StrabismusProtocol.PRISM_PER_IRIS_UNIT
            val fixed = samples.filter {
                it.step == ScreeningStep.FIXATION && it.leftNasal != null && it.rightNasal != null &&
                    it.leftVertical != null && it.rightVertical != null
            }
            val hde = fixed.map { (it.leftNasal!! - it.rightNasal!!).toDouble() * k }
            val vde = fixed.map { (it.leftVertical!! - it.rightVertical!!).toDouble() * k }
            val refix = refixations(samples, marks, nearReference)

            val pursuit = samples.filter { it.step == ScreeningStep.PURSUIT && it.pursuitSegment in pursuitSegments && it.leftX.isFinite() && it.leftY.isFinite() && it.rightX.isFinite() && it.rightY.isFinite() }
            fun velocityCorr(segments: Set<Int>, horizontal: Boolean): Double? {
                // 用约 400 ms 的位移算速度，减少逐帧虹膜抖动；丢帧或换段时重新起算。
                val pairs = buildList {
                    for (segment in segments) {
                        val frames = pursuit.filter { it.pursuitSegment == segment }
                        var start = 0
                        for (end in frames.indices) {
                            if (end > 0 && frames[end].timeMs - frames[end - 1].timeMs !in 1L..200L) start = end
                            while (start < end && frames[end].timeMs - frames[start].timeMs > 500L) start++
                            if (frames[end].timeMs - frames[start].timeMs in 400L..500L) add(frames[start] to frames[end])
                        }
                    }
                }
                if (pairs.size < 10) return null
                val l = pairs.map { (a, b) -> ((if (horizontal) b.leftX - a.leftX else b.leftY - a.leftY) / (b.timeMs - a.timeMs)).toDouble() }
                val r = pairs.map { (a, b) -> ((if (horizontal) b.rightX - a.rightX else b.rightY - a.rightY) / (b.timeMs - a.timeMs)).toDouble() }
                // 一眼有明显追踪、另一眼的速度接近常量时，按无速度相关处理。
                return correlation(l, r) ?: if ((sd(l) ?: 0.0) + (sd(r) ?: 0.0) >= 1e-6) 0.0 else null
            }
            val rH = velocityCorr(setOf(0, 2), horizontal = true)
            val rV = velocityCorr(setOf(1, 2), horizontal = false)
            val diffs = pursuit.map { (it.leftX - it.rightX).toDouble() to (it.leftY - it.rightY).toDouble() }
            val dNorm = if (diffs.size >= 10) {
                val mx = diffs.map { it.first }.average()
                val my = diffs.map { it.second }.average()
                val rms = sqrt(diffs.map { (it.first - mx) * (it.first - mx) + (it.second - my) * (it.second - my) }.average())
                val horizontal = pursuit.filter { it.pursuitSegment in setOf(0, 2) }
                val amplitude = if (horizontal.size >= 5) {
                    val left = horizontal.maxOf { it.leftX } - horizontal.minOf { it.leftX }
                    val right = horizontal.maxOf { it.rightX } - horizontal.minOf { it.rightX }
                    maxOf(left, right).toDouble() / 2
                } else null
                amplitude?.takeIf { it > 0.01 }?.let { (rms / it).coerceIn(0.0, 1.0) }
            } else null
            val bsi = if (rH != null && rV != null && dNorm != null) 0.5 * rH + 0.3 * rV + 0.2 * (1 - dNorm) else null

            val farAll = samples.filter { it.step == ScreeningStep.FAR_FIXATION }
            val farStart = farAll.firstOrNull()?.timeMs ?: 0L
            val farReflections = farAll.filter {
                it.timeMs >= farStart + StrabismusProtocol.FAR_SETTLE_MS && it.leftNasal != null && it.rightNasal != null &&
                    it.leftVertical != null && it.rightVertical != null
            }
            val far = farReflections.filter { StrabismusProtocol.cameraDistanceOk(it.distanceCm) }
            val farHde = far.map { (it.leftNasal!! - it.rightNasal!!).toDouble() * k }
            val farVde = far.map { (it.leftVertical!! - it.rightVertical!!).toDouble() * k }

            fun se(values: List<Double>, frames: List<EyeMotionSample>) = sd(values)?.let { 1.2533 * it / sqrt(effectiveFrames(frames)) }
            fun se(values: List<Double>) = se(values, fixed)
            return StrabismusMeasures(
                hdePrism = ScreeningAssessmentModel.median(hde),
                vdePrism = ScreeningAssessmentModel.median(vde),
                hdeSdPrism = sd(hde), vdeSdPrism = sd(vde),
                hdeSePrism = se(hde), vdeSePrism = se(vde),
                refixNoisePrism = noiseFloor(fixed.filter { it.reflectionCodeMatched }, k),
                fixationFrames = fixed.size,
                fixationContinuousMs = longestContinuousMs(fixed),
                refixations = refix,
                rH = rH, rV = rV, dNorm = dNorm, bsi = bsi,
                farHdePrism = ScreeningAssessmentModel.median(farHde),
                farVdePrism = ScreeningAssessmentModel.median(farVde),
                farHdeSdPrism = sd(farHde), farVdeSdPrism = sd(farVde),
                farHdeSePrism = se(farHde, far), farVdeSePrism = se(farVde, far),
                farFrames = far.size,
                farContinuousMs = longestContinuousMs(far),
                fixationObservedMs = observedMs(fixed),
                farObservedMs = observedMs(far),
                farDistanceRejectedFrames = farReflections.size - far.size,
                nearCodeConfirmed = fixed.isNotEmpty() && fixed.count { it.reflectionCodeMatched } * 2 >= fixed.size,
                farCodeConfirmed = far.isNotEmpty() && far.count { it.reflectionCodeMatched } * 2 >= far.size,
            )
        }

        /**
         * 只比较相机确认移开遮盖后已换算到同一灯位的反光。双灯解算横坐标向图像右侧为正、以半径计；
         * 帧记录向鼻侧为正、以直径计。左右顺序取自同一视频里可见的双眼，不能假定前摄已镜像。
         */
        private fun refixations(
            samples: List<EyeMotionSample>, marks: List<CoverMark>, near: SymmetricStageAnalysis?,
        ): List<Refixation> {
            if (near == null || !near.fullyVerified) return emptyList()
            return releaseTracks(samples, marks, near)
        }

        /** 采集中只检查反光轨迹是否可用。出报告仍须通过完整标定、双灯和遮盖验码。 */
        internal fun needsReleaseRetry(
            samples: List<EyeMotionSample>, mark: CoverMark, near: SymmetricStageAnalysis,
        ): Boolean = mark.source == "CAMERA" && mark.uncovered != null &&
            near.bothCodeVerified && near.bothSpatialVerified && near.effectiveFrames >= SymmetricDualCodeProtocol.MIN_LIT_FRAMES &&
            releaseTracks(samples, listOf(mark), near).isEmpty()

        private fun releaseTracks(
            samples: List<EyeMotionSample>, marks: List<CoverMark>, near: SymmetricStageAnalysis,
        ): List<Refixation> {
            val cover = samples.filter { it.step == ScreeningStep.COVER }
            val sign = cover.firstNotNullOfOrNull { f ->
                val l = f.leftReflexX ?: return@firstNotNullOfOrNull null
                val r = f.rightReflexX ?: return@firstNotNullOfOrNull null
                when {
                    !l.isFinite() || !r.isFinite() || l == r -> null
                    r > l -> 1.0
                    else -> -1.0
                }
            } ?: return emptyList()
            return marks.mapNotNull { mark ->
                if (mark.source != "CAMERA") return@mapNotNull null
                val eye = mark.uncovered?.takeIf { it != VisionEye.BOTH } ?: return@mapNotNull null
                val left = eye == VisionEye.LEFT
                val lamp = if (left) near.left else near.right
                val anchorX = lamp.glint1RelX * (if (left) sign else -sign) / 2.0
                val anchorY = lamp.glint1RelY / 2.0
                if (!anchorX.isFinite() || !anchorY.isFinite()) return@mapNotNull null
                val window = mutableListOf<Triple<Long, Double, Double>>()
                for (frame in cover) {
                    if (frame.timeMs !in mark.timeMs..(mark.timeMs + StrabismusProtocol.REFIX_SEARCH_MS)) continue
                    if (!StrabismusProtocol.cameraDistanceOk(frame.distanceCm) ||
                        frame.headYawDeg?.let { abs(it) > 18f } == true ||
                        frame.headPitchDeg?.let { abs(it) > 22f } == true ||
                        frame.headRollDeg?.let { abs(it) > 15f } == true) continue
                    val x = (if (left) frame.leftNasal else frame.rightNasal)?.toDouble() ?: continue
                    val y = (if (left) frame.leftVertical else frame.rightVertical)?.toDouble() ?: continue
                    if (!x.isFinite() || !y.isFinite()) continue
                    // 实验的 0.32R 锚点门和原有遮盖跟踪门。拒绝整次跳点，避免删掉中间几帧后跨光源拼接。
                    if (hypot(x - anchorX, y - anchorY) > 0.16) return@mapNotNull null
                    val previous = window.lastOrNull()
                    if (previous != null && (frame.timeMs - previous.first !in 1L..180L ||
                            hypot(x - previous.second, y - previous.third) > 0.095)) return@mapNotNull null
                    window += Triple(frame.timeMs, x, y)
                }
                val first = window.firstOrNull() ?: return@mapNotNull null
                val last = window.last()
                if (first.first - mark.timeMs > 160L) return@mapNotNull null
                val early = window.takeWhile { it.first - first.first <= 100L }
                val late = window.takeLastWhile { last.first - it.first <= 120L }
                if (early.size < 2 || late.size < 2 || late.first().first <= early.last().first ||
                    last.first < mark.timeMs + StrabismusProtocol.REFIX_SEARCH_MS - 120L) return@mapNotNull null

                // 与研究版去遮盖同侧眼一致，只用水平位移，避免把上眼睑回弹当成复位。
                val finalX = ScreeningAssessmentModel.median(late.map { it.second })!!
                val k = StrabismusProtocol.PRISM_PER_IRIS_UNIT
                val amp = abs(finalX - ScreeningAssessmentModel.median(early.map { it.second })!!) * k
                val dt = (last.first - first.first) / 1000.0
                Refixation(eye, amp, amp * StrabismusProtocol.DEG_PER_PRISM / dt, abs(finalX - anchorX) * k,
                    codeConfirmed = true)
            }
        }

        private fun observedMs(frames: List<EyeMotionSample>): Long =
            frames.zipWithNext().sumOf { (a, b) -> (b.timeMs - a.timeMs).takeIf { it in 1L..250L } ?: 0L }

        /** 中位数标准误 ≈ 1.2533·SD/√n_eff；相邻帧高度相关，按每 200 ms 一个独立样本折算。 */
        private fun effectiveFrames(frames: List<EyeMotionSample>): Double {
            return minOf(frames.size.toDouble(), maxOf(1.0, observedMs(frames) / 200.0))
        }

        /** 注视段内每只眼、每个 [StrabismusProtocol.REFIX_SEARCH_MS] 滑动窗口的首末帧位移，取 95% 分位；窗口不足 10 个时为 null。 */
        private fun noiseFloor(fixed: List<EyeMotionSample>, k: Double): Double? {
            val displacements = mutableListOf<Double>()
            for (left in listOf(true, false)) {
                var start = 0
                while (start < fixed.size) {
                    val first = fixed[start]
                    val end = fixed.indexOfLast { it.timeMs <= first.timeMs + StrabismusProtocol.REFIX_SEARCH_MS }
                    if (end > start) {
                        val last = fixed[end]
                        val dx = (if (left) last.leftNasal!! - first.leftNasal!! else last.rightNasal!! - first.rightNasal!!).toDouble()
                        val dy = (if (left) last.leftVertical!! - first.leftVertical!! else last.rightVertical!! - first.rightVertical!!).toDouble()
                        displacements += hypot(dx, dy) * k
                    }
                    start = maxOf(start + 1, fixed.indexOfFirst { it.timeMs > first.timeMs + StrabismusProtocol.REFIX_SEARCH_MS / 2 }.takeIf { it > 0 } ?: fixed.size)
                }
            }
            if (displacements.size < 10) return null
            return displacements.sorted()[((displacements.size - 1) * 0.95).toInt()]
        }

        private fun sd(values: List<Double>): Double? {
            if (values.size < 2) return null
            val m = values.average()
            return sqrt(values.sumOf { (it - m) * (it - m) } / values.size)
        }

        private fun longestContinuousMs(samples: List<EyeMotionSample>): Long {
            var best = 0L
            var start = 0L
            var previous = 0L
            for (sample in samples) {
                if (start == 0L || sample.timeMs - previous > 500L) start = sample.timeMs
                previous = sample.timeMs
                best = maxOf(best, previous - start)
            }
            return best
        }

        fun correlation(a: List<Double>, b: List<Double>): Double? {
            if (a.size < 3 || a.size != b.size) return null
            val ma = a.average(); val mb = b.average()
            val va = a.sumOf { (it - ma) * (it - ma) }; val vb = b.sumOf { (it - mb) * (it - mb) }
            if (va < 1e-12 || vb < 1e-12) return null
            return a.indices.sumOf { (a[it] - ma) * (b[it] - mb) } / sqrt(va * vb)
        }
    }
}

internal fun SymmetricStageAnalysis.reportable() =
        (originalAsymmetry == null || calibrated) && fullyVerified && effectiveFrames >= SymmetricDualCodeProtocol.MIN_LIT_FRAMES && deltaL1L2Prism in 0.0..6.0 &&
            hde3dPrism.isFinite() && vde3dPrism.isFinite() &&
            sigmaGeomHdePrism?.let { it.isFinite() && it >= 0.0 } == true &&
            sigmaGeomVdePrism?.let { it.isFinite() && it >= 0.0 } == true
