package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.strabismuslab.SymmetricStageAnalysis
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 风险等级仅供研究原型演示；UNKNOWN（数据无效）不能解释为正常或低风险。
 * 斜视报告将 UNCERTAIN 显示为「风险未定」。其他自测沿用各自的风险用语。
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
    /**
     * 斜视 rules-2：眼位按中位数误差判定、再注视扣除噪声底、双眼协调受屏幕幅度限制时不评估；新增「结果不确定」。
     */
    const val VERSION = "strabismuslab-sym-v40-3d-core"

    /**
     * 老视 rules-3（专家 2026-11-02）：按测前戴镜问卷分 A1 / A2 / B / C 检查路径；只有 A1 / A2 做单眼移近法
     * （每眼 3 次有效测量、调节幅度取算术平均）、与同龄参考比较并估算初步 ADD；B、C 只评价当前戴镜状态下的近视觉；
     * 多距离视力改为 67 / 50 / 33 cm；远近切换可选，只描述不判定。
     */
    const val PRESBYOPIA_VERSION = "presbyopia-11.02-rules-3"

    fun version(kind: ScreeningKind): String = if (kind == ScreeningKind.PRESBYOPIA) PRESBYOPIA_VERSION else VERSION

    // region 老视

    /** 一只眼的调节幅度：每次近点按 100 / 近点（cm）换算为 D，三次取算术平均；近点 < 12 cm 按可测上限计。 */
    private class EyeAmplitude(val eye: VisionEye, points: List<NearPoint>) {
        val count = points.size
        private val censored = points.count { it.censored }
        val values = points.map { if (it.censored || it.distanceCm <= 0f) PresbyopiaProtocol.MAX_AMPLITUDE_D else 100.0 / it.distanceCm }
        val mean: Double? = values.takeIf { it.isNotEmpty() }?.average()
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
        fun threshold(eye: VisionEye): Double? = near.filter { it.eye == eye }.groupBy { it.level }
            .filterValues { it.size >= 4 && it.count(VisionAnswer::correct) >= 3 }.keys.maxOrNull()?.toDouble()
        val right = threshold(VisionEye.RIGHT)
        val left = threshold(VisionEye.LEFT)
        val both = threshold(VisionEye.BOTH)
        val reducedEyes = listOf(VisionEye.RIGHT to right, VisionEye.LEFT to left, VisionEye.BOTH to both)
            .filter { (_, value) -> value == null || value < 0.5 }.map { it.first }
        val age = state.fields["年龄"]?.toDoubleOrNull()
        val minAmp = age?.let(PresbyopiaProtocol::minimumAmplitude)
        val avgAmp = age?.let(PresbyopiaProtocol::averageAmplitude)
        val eyes = if (standard) PresbyopiaProtocol.PUSH_EYES.map { eye -> EyeAmplitude(eye, state.nearPoints.filter { it.eye == eye }) } else emptyList()
        // 与同龄比较、阅读储备与 ADD 按调节幅度较低的一只眼
        val worse = eyes.filter { it.mean != null }.minByOrNull { it.mean!! }
        val amplitude = worse?.mean
        val ampAge = amplitude?.let(PresbyopiaProtocol::amplitudeAge)
        val addD = amplitude?.let(PresbyopiaProtocol::tentativeAdd)
        val flipDone = standard && state.flipperIncomplete == null && flip.isNotEmpty()
        val cycles = PresbyopiaProtocol.flipperCycles(flip)
        val curve = state.curvePoints
        fun curveAt(cm: Float) = curve.firstOrNull { it.distanceCm == cm }?.thresholdDecimal?.toDouble()
        fun eye(e: VisionEye) = eyes.firstOrNull { it.eye == e }
        val features = linkedMapOf<String, Double?>(
            "age_years" to age,
            "near_right_decimal" to right, "near_left_decimal" to left, "near_both_decimal" to both,
            "amplitude_right_d" to eye(VisionEye.RIGHT)?.mean, "amplitude_left_d" to eye(VisionEye.LEFT)?.mean,
            "amplitude_right_sd_d" to eye(VisionEye.RIGHT)?.sd, "amplitude_left_sd_d" to eye(VisionEye.LEFT)?.sd,
            "amplitude_d" to amplitude,
            "amplitude_low_d" to worse?.range?.first, "amplitude_high_d" to worse?.range?.second,
            "near_point_cm" to amplitude?.let { 100.0 / it },
            "push_speed_cm_s" to median(eyes.mapNotNull { it.speed }),
            "hofstetter_min_d" to minAmp,
            "hofstetter_mean_d" to avgAmp,
            "amplitude_age_years" to ampAge,
            "add_d" to addD,
            "flipper_cycles_per_min" to if (flipDone) cycles.toDouble() else null,
            "flipper_errors" to if (flipDone) flip.count { !it.correct }.toDouble() else null,
            "flipper_completed" to if (flipDone) 1.0 else 0.0,
            "curve_67_decimal" to curveAt(67f), "curve_50_decimal" to curveAt(50f), "curve_33_decimal" to curveAt(33f),
            "path_standard_amplitude" to if (standard) 1.0 else 0.0,
            "path_near_glasses" to if (path == PresbyopiaPath.B) 1.0 else 0.0,
            "path_limited" to if (path == PresbyopiaPath.C) 1.0 else 0.0,
            "invalid_trials" to state.invalidTrialCount.toDouble(),
        )
        val qualityReasons = buildList {
            if (VisionEye.entries.any { eye -> near.count { it.eye == eye } < 4 }) add("单眼或双眼近视力题数不足")
            if (curve.count { it.thresholdDecimal != null } < 2) add("多距离视力有效距离不足 2 个")
            if (standard) {
                eyes.filter { it.count < PresbyopiaProtocol.PUSH_REPEATS }
                    .forEach { add("${it.eye.label}有效移近测量不足 ${PresbyopiaProtocol.PUSH_REPEATS} 次") }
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
        val eyeStatus = eyes.associate { e -> e.eye to guardBand(e.mean!!, e.range.first, e.range.second, normalMin = minAmp!!) }
        val ampStatus = if (standard) combineStatus(eyeStatus.values.toList()) else EvidenceStatus.UNAVAILABLE
        // 较早老视样下降：45 岁前、可靠地低于同龄最小值且不足舒适阅读所需（误差范围上界都不够）
        val early = ampStatus == EvidenceStatus.ABNORMAL && age!! < 45 && worse!!.range.second < PresbyopiaProtocol.COMFORT_RESERVE_D
        val status = when {
            path == PresbyopiaPath.B -> if (reducedEyes.isEmpty()) "戴现有眼镜时看近基本够用" else "戴现有眼镜时看近仍较吃力"
            path == PresbyopiaPath.C -> if (reducedEyes.isEmpty()) "当前戴镜状态下看近基本够用" else "当前戴镜状态下看近较吃力"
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
                    early -> "调节能力明显低于同龄最低参考，也不够舒适阅读"
                    ampStatus == EvidenceStatus.ABNORMAL -> "调节能力明显低于同龄最低参考（${fmt(minAmp!!)} D）"
                    ampStatus == EvidenceStatus.UNCERTAIN -> "调节能力略低于同龄参考，但在测量误差范围内"
                    else -> "调节能力不低于同龄最低参考（${fmt(minAmp!!)} D）"
                },
                if (!standard) listOf("检查路径 ${path.code}：${path.title}") else buildList {
                    eyes.forEach { e ->
                        add("${e.eye.label}：${e.values.joinToString(" / ") { fmt(it) }} D → 平均 ${fmt(e.mean!!)} D" +
                            "（标准差 ${e.sd?.let(::fmt) ?: "—"} D，考虑测距误差 ${e.rangeText}）")
                    }
                    add("同龄参考：最低 ${fmt(minAmp!!)} D、平均 ${fmt(avgAmp!!)} D（Hofstetter 公式，${age!!.toInt()} 岁）")
                    add("40 cm 阅读需调节 ${fmt(PresbyopiaProtocol.READING_DEMAND_D)} D，舒适阅读约需 ${fmt(PresbyopiaProtocol.COMFORT_RESERVE_D)} D")
                    add("判定：每只眼的误差范围整体低于同龄最低参考才算偏低；两只眼取较差的结论")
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
                    add("每档 4 题、对 3 题算通过；老视手机初筛参考 ≥ 0.5")
                    if (state.nearResolutionLimitedEyes.isNotEmpty() || curve.any { it.resolutionLimited }) {
                        add("注：标有「屏限」表示已达到本机屏幕清晰显示的最小视标极限，并非您的实际视力上限；老视初筛重点识别 0.5 以下近视力下降。")
                    }
                },
                components = VisionEye.entries.associate { eye ->
                    eye.name.lowercase() to if (eye in reducedEyes) EvidenceStatus.ABNORMAL else EvidenceStatus.NORMAL
                }),
        )
        val findings = buildList {
            if (standard) {
                add("$status：${eyes.joinToString("、") { "${it.eye.label}调节幅度约 ${fmt(it.mean!!)} D" }}（每眼 ${PresbyopiaProtocol.PUSH_REPEATS} 次平均），" +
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
            if (standard) add(if (flipDone) "远近切换 60 秒完成 $cycles 个正确完整循环（50 → 25 → 50 cm）、答错 ${flip.count { !it.correct }} 次；" +
                "受手持移动速度影响，为探索性参考指标，暂无正常范围，不参与判断。" else "远近切换未完成：${state.flipperIncomplete ?: "未进行"}。")
            ampAge?.let { add("调节年龄参考约 ${it.toInt()} 岁（按平均调节幅度公式反推，未经验证，仅供参考）。") }
        }
        val riskLevel = when {
            early || (ampStatus == EvidenceStatus.ABNORMAL && nearStatus == EvidenceStatus.ABNORMAL) -> ScreeningRiskLevel.HIGH
            ampStatus == EvidenceStatus.ABNORMAL || nearStatus == EvidenceStatus.ABNORMAL -> ScreeningRiskLevel.MEDIUM
            ampStatus == EvidenceStatus.UNCERTAIN -> ScreeningRiskLevel.UNCERTAIN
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

    fun strabismus(
        state: ScreeningState,
        samples: List<EyeMotionSample>,
        eligible: Int,
        eligibleValid: Int,
        nearSym: SymmetricStageAnalysis? = null,
        farSym: SymmetricStageAnalysis? = null,
    ): ScreeningAssessment {
        val m = StrabismusMeasures.compute(samples, state.coverMarks, emptySet())
        val qualityRate = if (eligible > 0) eligibleValid.toDouble() / eligible else 0.0
        val nearHde = nearSym?.hde3dPrism ?: m.hdePrism
        val nearVde = nearSym?.vde3dPrism ?: m.vdePrism
        val farHde = farSym?.hde3dPrism ?: m.farHdePrism
        val farVde = farSym?.vde3dPrism ?: m.farVdePrism
        val nearFrames = nearSym?.effectiveFrames ?: m.fixationFrames
        val farFrames = farSym?.effectiveFrames ?: m.farFrames
        val nearCodeConfirmed = nearSym?.fullyVerified ?: m.nearCodeConfirmed
        val farCodeConfirmed = farSym?.fullyVerified ?: m.farCodeConfirmed
        val features = linkedMapOf<String, Double?>(
            "age_years" to state.fields["年龄"]?.toDoubleOrNull(),
            "quality_rate" to qualityRate,
            "fixation_hde_prism" to nearHde,
            "fixation_vde_prism" to nearVde,
            "fixation_hde_sd_prism" to (nearSym?.sigmaGeomHdePrism ?: m.hdeSdPrism),
            "fixation_vde_sd_prism" to (nearSym?.sigmaGeomVdePrism ?: m.vdeSdPrism),
            "fixation_frames" to nearFrames.toDouble(),
            "fixation_continuous_ms" to m.fixationContinuousMs.toDouble(),
            "near_delta_l1_l2_prism" to nearSym?.deltaL1L2Prism,
            "near_lag_ms" to nearSym?.lagMs,
            "far_hde_prism" to farHde,
            "far_vde_prism" to farVde,
            "far_hde_sd_prism" to (farSym?.sigmaGeomHdePrism ?: m.farHdeSdPrism),
            "far_vde_sd_prism" to (farSym?.sigmaGeomVdePrism ?: m.farVdeSdPrism),
            "far_frames" to farFrames.toDouble(),
            "far_distance_rejected_frames" to m.farDistanceRejectedFrames.toDouble(),
            "far_continuous_ms" to m.farContinuousMs.toDouble(),
            "far_delta_l1_l2_prism" to farSym?.deltaL1L2Prism,
            "cover_refix_median_prism" to median(m.refixations.map { it.amplitudePrism }),
            "cover_refix_events" to m.refixations.size.toDouble(),
            "symmetric_dual_used" to if (nearSym != null || farSym != null) 1.0 else 0.0,
        )
        val nearMeasured = nearSym != null || (m.fixationFrames >= 12 && m.fixationObservedMs >= 1_200L)
        val farMeasured = farSym != null || (m.farFrames >= 12 && m.farObservedMs >= 1_200L)
        val riskScope = "看近（33 cm）与看远 3D 眼位偏斜及动态遮盖复位"
        val qualityReasons = buildList {
            if (eligible > 0 && qualityRate < 0.5 && nearSym == null) add("可测阶段有效帧率低于 50%")
            if (!nearMeasured) add("看近对称双灯有效数据不足")
            else if (nearSym == null && m.fixationObservedMs < 3_000L) add("看近可观测映光累计不足 3 秒")
            if (!farMeasured) add(if (m.farDistanceRejectedFrames > 0)
                "看远时有 ${m.farDistanceRejectedFrames} 帧因手机距离超出 33±5 厘米而排除，合格映光数据不足"
                else "看远对称双灯有效数据不足")
            else if (farSym == null && m.farObservedMs < 2_000L) add("看远可观测映光累计不足 2 秒")
            if (m.refixations.size < 2) add("相机确认且可测量的解除遮盖事件不足 2 次")
            if (!nearCodeConfirmed && nearMeasured) add("看近上下对称光码未获双眼时空双重确认")
            if (!farCodeConfirmed && farMeasured) add("看远上下对称光码未获双眼时空双重确认")
        }

        val h = abs(nearHde ?: 0.0)
        val v = abs(nearVde ?: 0.0)
        val hHalf = nearSym?.sigmaGeomHdePrism?.let { 1.96 * it } ?: (1.96 * (m.hdeSePrism ?: 0.0))
        val vHalf = nearSym?.sigmaGeomVdePrism?.let { 1.96 * it } ?: (1.96 * (m.vdeSePrism ?: 0.0))
        val stable = if (nearSym != null) {
            nearSym.deltaL1L2Prism <= 6.0 && (nearSym.sigmaGeomHdePrism ?: 0.0) <= StrabismusProtocol.STABLE_SD_H_PRISM
        } else {
            (m.hdeSdPrism ?: Double.MAX_VALUE) <= StrabismusProtocol.STABLE_SD_H_PRISM &&
                (m.vdeSdPrism ?: Double.MAX_VALUE) <= StrabismusProtocol.STABLE_SD_V_PRISM
        }
        val nearHStatus = if (!nearMeasured) EvidenceStatus.UNAVAILABLE else horizontalStatus(h, hHalf, stable)
        val nearVStatus = if (!nearMeasured) EvidenceStatus.UNAVAILABLE else verticalStatus(v, vHalf, stable)
        val eyeStatus = when {
            nearHStatus == EvidenceStatus.ABNORMAL || nearVStatus == EvidenceStatus.ABNORMAL -> EvidenceStatus.ABNORMAL
            nearHStatus == EvidenceStatus.UNCERTAIN || nearVStatus == EvidenceStatus.UNCERTAIN -> EvidenceStatus.UNCERTAIN
            nearMeasured -> EvidenceStatus.NORMAL
            else -> EvidenceStatus.UNAVAILABLE
        }
        val farH = abs(farHde ?: 0.0)
        val farV = abs(farVde ?: 0.0)
        val farHHalf = farSym?.sigmaGeomHdePrism?.let { 1.96 * it } ?: (1.96 * (m.farHdeSePrism ?: 0.0))
        val farVHalf = farSym?.sigmaGeomVdePrism?.let { 1.96 * it } ?: (1.96 * (m.farVdeSePrism ?: 0.0))
        val farStable = if (farSym != null) {
            farSym.deltaL1L2Prism <= 6.0 && (farSym.sigmaGeomHdePrism ?: 0.0) <= StrabismusProtocol.STABLE_SD_H_PRISM
        } else {
            (m.farHdeSdPrism ?: Double.MAX_VALUE) <= StrabismusProtocol.STABLE_SD_H_PRISM &&
                (m.farVdeSdPrism ?: Double.MAX_VALUE) <= StrabismusProtocol.STABLE_SD_V_PRISM
        }
        val farHStatus = if (!farMeasured) EvidenceStatus.UNAVAILABLE else horizontalStatus(farH, farHHalf, farStable)
        val farVStatus = if (!farMeasured) EvidenceStatus.UNAVAILABLE else verticalStatus(farV, farVHalf, farStable)
        val farStatus = combineStatus(listOf(farHStatus, farVStatus))
        val refixMedian = median(m.refixations.map { it.amplitudePrism }) ?: 0.0
        val noiseFloor = m.refixNoisePrism
        val coverThresh = maxOf(StrabismusProtocol.COVER_SIGNIFICANT_MIN_PRISM, StrabismusProtocol.REFIX_PRISM, noiseFloor ?: 9.0)
        val coverStatus = when {
            m.refixations.isEmpty() -> EvidenceStatus.UNAVAILABLE
            refixMedian < coverThresh -> if (m.refixations.size >= 2) EvidenceStatus.NORMAL else EvidenceStatus.UNCERTAIN
            else -> EvidenceStatus.ABNORMAL
        }
        val dualCheckStatus = when {
            nearSym == null -> EvidenceStatus.UNAVAILABLE
            nearSym.fullyVerified && nearSym.deltaL1L2Prism <= 5.0 -> EvidenceStatus.NORMAL
            nearSym.bothCodeVerified -> EvidenceStatus.UNCERTAIN
            else -> EvidenceStatus.ABNORMAL
        }
        val evidence = listOf(
            Evidence("alignment", "看近 3D 眼位（上下对称双灯）", eyeStatus,
                when (eyeStatus) {
                    EvidenceStatus.ABNORMAL -> "看近时双眼 3D 光轴持续不对称（水平约 ${fmt(h)}Δ、垂直约 ${fmt(v)}Δ）"
                    EvidenceStatus.UNCERTAIN -> "眼位偏差接近判定线，或测量不确定度较大，建议复测"
                    EvidenceStatus.UNAVAILABLE -> "看近时双眼对称映光数据不足"
                    EvidenceStatus.NORMAL -> "看近时未见明显眼位偏斜（水平 ${fmt(h)}Δ、垂直 ${fmt(v)}Δ）"
                },
                if (!nearMeasured) listOf("双眼有效观测 $nearFrames 帧")
                else buildList {
                    add("水平偏斜 ${fmt(h)}Δ（95% 误差 ±${fmt(hHalf)}Δ，判定线 ${StrabismusProtocol.HIGH_H_PRISM.toInt()}Δ）")
                    add("垂直偏斜 ${fmt(v)}Δ（95% 误差 ±${fmt(vHalf)}Δ，防上睑误报判定线 ${StrabismusProtocol.HIGH_V_PRISM.toInt()}Δ）")
                    if (nearSym != null) {
                        add("上下双灯独立 3D 解算：上灯 L1 ${fmt(nearSym.hdeL1Prism)}Δ · 下灯 L2 ${fmt(nearSym.hdeL2Prism)}Δ（跨灯自检差 ${fmt(nearSym.deltaL1L2Prism)}Δ）")
                        add("63 错位码留出验证：左眼 r=${decimalString(nearSym.left.heldOutR, 2)} · 右眼 r=${decimalString(nearSym.right.heldOutR, 2)}（延迟 ${fmt(nearSym.lagMs)} ms）")
                    } else {
                        add("逐帧标准差 ${fmt(m.hdeSdPrism ?: 0.0)}/${fmt(m.vdeSdPrism ?: 0.0)}Δ，有效 $nearFrames 帧")
                    }
                    add("3D 球面角膜镜反演（Rc=7.8 mm）自动抵消对称生理 κ 角与离轴偏置；孤立垂直越线不单独判高度疑似")
                },
                components = mapOf("horizontal" to nearHStatus, "vertical" to nearVStatus)),
            Evidence("far", "看远 3D 眼位（越屏 6 米）", farStatus,
                when (farStatus) {
                    EvidenceStatus.ABNORMAL -> "看远时双眼 3D 映光不对称（水平约 ${fmt(farH)}Δ），需结合复查"
                    EvidenceStatus.UNCERTAIN -> "看远时眼位偏差接近判定线，建议复测"
                    EvidenceStatus.UNAVAILABLE -> if (m.farDistanceRejectedFrames > 0)
                        "手机距离合格的映光画面不足" else "看远时双眼映光画面不足"
                    EvidenceStatus.NORMAL -> "看远时双眼眼位在参考范围内（水平 ${fmt(farH)}Δ）"
                },
                buildList {
                    if (farMeasured) {
                        add("水平映光差 ${fmt(farH)}Δ（95% 误差 ±${fmt(farHHalf)}Δ，判定线 ${StrabismusProtocol.HIGH_H_PRISM.toInt()}Δ）")
                        add("垂直映光差 ${fmt(farV)}Δ（95% 误差 ±${fmt(farVHalf)}Δ）")
                        if (farSym != null) add("上下双灯跨灯自检差 ${fmt(farSym.deltaL1L2Prism)}Δ（有效 $farFrames 帧）")
                    } else add("有效 $farFrames 帧（越过手机注视 ${StrabismusProtocol.FAR_TARGET_M} 米外目标，前 ${fmt(StrabismusProtocol.FAR_SETTLE_MS / 1000.0)} 秒调节放松不计入）")
                    if (m.farDistanceRejectedFrames > 0) add("排除 ${m.farDistanceRejectedFrames} 帧手机距离超出 33±5 厘米的映光")
                },
                components = mapOf("horizontal" to farHStatus, "vertical" to farVStatus)),
            Evidence("cover", "动态遮盖 4 步复位", coverStatus,
                when (coverStatus) {
                    EvidenceStatus.ABNORMAL -> "移开遮盖后眼睛明显复位移动（中位约 ${fmt(refixMedian)}Δ）"
                    EvidenceStatus.UNCERTAIN -> "可测遮盖事件不足，建议复测"
                    EvidenceStatus.UNAVAILABLE -> "未取得可判读的去遮盖事件"
                    EvidenceStatus.NORMAL -> "4 步上下对称双灯动态遮盖中未见明显去遮盖眼位复位"
                },
                buildList {
                    if (m.refixations.isNotEmpty()) add("再注视中位偏移 ${fmt(refixMedian)}Δ（${m.refixations.size} 次，动态显著门槛 ${fmt(coverThresh)}Δ）")
                    m.refixations.forEach { add("${it.eye.label}：${fmt(it.amplitudePrism)}Δ、${fmt(it.speedDegPerSec)}°/s、残余 ${fmt(it.residualPrism)}Δ") }
                    add("动态遮盖与去遮盖阶段同样应用上下对称双灯映光编码，提升复杂环境抗干扰能力")
                }),
            Evidence("symmetricCheck", "上下对称双灯自检", dualCheckStatus,
                when {
                    nearSym == null -> "本次未取得对称双灯全帧眼区，已回退基础映光解算"
                    nearSym.fullyVerified -> "上下双灯时空双重验证通过（跨灯差 ${fmt(nearSym.deltaL1L2Prism)}Δ）"
                    nearSym.bothCodeVerified -> "时间 63 错码通过，空间位移残差偏大（左 ${fmt(nearSym.left.shiftResidualPx)} / 右 ${fmt(nearSym.right.shiftResidualPx)} px）"
                    else -> "上下对称光码未通过双眼验证，结果仅供参考"
                },
                buildList {
                    if (nearSym != null) {
                        add("上灯 L1 / 下灯 L2 间距 40 mm，单侧亮灯 ≤ 125 ms 防止追视眼跳")
                        add("三弧避上睑 OFF 虹膜精修 + 方向性盈余匹配，有效抑制静态窗斑与眼镜片鬼影")
                        add("跨灯自检差 ΔL1–L2 = ${fmt(nearSym.deltaL1L2Prism)}Δ（越小越可信）")
                    } else {
                        add("基础映光路径：看近 ${m.fixationFrames} 帧、看远 ${m.farFrames} 帧")
                    }
                }),
        )
        val measurements = buildList {
            if (nearMeasured) add("看近 3D 眼位：水平偏斜约 ${fmt(h)}Δ、垂直约 ${fmt(v)}Δ${nearSym?.let { "（L1/L2 融合，跨灯差 ${fmt(it.deltaL1L2Prism)}Δ）" } ?: ""}。")
            add(if (farMeasured) "看远 3D 眼位：水平约 ${fmt(farH)}Δ、垂直约 ${fmt(farV)}Δ。" else "看远 3D 眼位：合格画面不足，本次未评估。")
            if (m.refixations.isNotEmpty()) add("动态遮盖复位：中位偏移 ${fmt(refixMedian)}Δ（${m.refixations.size} 次事件）。")
            if (farStatus == EvidenceStatus.ABNORMAL) add("看远时映光不对称，建议由眼科在远距视标下核查眼位。")
            if (m.farDistanceRejectedFrames > 0) add("看远时有 ${m.farDistanceRejectedFrames} 帧因手机距离超出 33±5 厘米而排除。")
        }
        // 对齐 StrabismusLab：孤立垂直越线绝不单独触发 HIGH_RISK，须伴水平异常或遮盖异常；看远偏斜作复核线索不单判中风险
        val highTriggered = nearHStatus == EvidenceStatus.ABNORMAL ||
            (nearVStatus == EvidenceStatus.ABNORMAL && (nearHStatus == EvidenceStatus.ABNORMAL || coverStatus == EvidenceStatus.ABNORMAL))
        val riskLevel = when {
            highTriggered && nearCodeConfirmed -> ScreeningRiskLevel.HIGH
            eyeStatus == EvidenceStatus.ABNORMAL || coverStatus == EvidenceStatus.ABNORMAL -> ScreeningRiskLevel.MEDIUM
            eyeStatus == EvidenceStatus.NORMAL && farStatus == EvidenceStatus.NORMAL && coverStatus == EvidenceStatus.NORMAL &&
                nearCodeConfirmed && farCodeConfirmed && stable && farStable -> ScreeningRiskLevel.LOW
            else -> ScreeningRiskLevel.UNCERTAIN
        }
        val confidence = when {
            !nearMeasured && !farMeasured && m.refixations.isEmpty() -> 0
            qualityReasons.isEmpty() && nearCodeConfirmed && stable && farStable && riskLevel != ScreeningRiskLevel.UNCERTAIN -> 2
            else -> 1
        }
        val confidenceLabel = when (confidence) { 2 -> "中等"; 1 -> "低"; else -> "极低" }
        val reasons = buildList {
            if (nearHStatus == EvidenceStatus.ABNORMAL) add("看近 3D 水平眼位偏斜超出参考线（≥ ${StrabismusProtocol.HIGH_H_PRISM.toInt()}Δ）")
            if (nearVStatus == EvidenceStatus.ABNORMAL) add("看近 3D 垂直偏斜偏大（≥ ${StrabismusProtocol.HIGH_V_PRISM.toInt()}Δ）")
            if (farStatus == EvidenceStatus.ABNORMAL) add("看远 3D 映光不对称，需结合复查")
            if (coverStatus == EvidenceStatus.ABNORMAL) add("动态遮盖去遮盖后出现明显眼位复位")
            if (riskLevel == ScreeningRiskLevel.LOW) add("看近/看远 3D 眼位与动态遮盖均在参考范围内，且上下对称双灯验真通过")
            if (riskLevel == ScreeningRiskLevel.UNCERTAIN) addAll(qualityReasons.ifEmpty { listOf("眼位偏差接近参考线或不确定度较大，建议复测") })
        }
        features["risk_evidence_confidence"] = confidence.toDouble()
        features["fixation_hde_ci_half_prism"] = hHalf.takeIf { nearMeasured }
        features["fixation_vde_ci_half_prism"] = vHalf.takeIf { nearMeasured }
        features["far_hde_ci_half_prism"] = if (farMeasured) farHHalf else null
        features["far_vde_ci_half_prism"] = if (farMeasured) farVHalf else null
        features["cover_noise_floor_prism"] = noiseFloor
        return ScreeningAssessment(VERSION, "StrabismusLab 对称双灯 3D 评估 · 置信度$confidenceLabel", riskLevel, riskScope, riskLevel.labelFor(ScreeningKind.STRABISMUS),
            features, listOf("分级理由：${reasons.joinToString("；")}。") + measurements,
            listOf("采用 3D 球面角膜镜反演（Rc=7.8 mm）抵消对称生理 κ 角与光源离轴偏置；非对称 κ 角仍需临床三棱镜遮盖试验确诊。"),
            evidence + Evidence("riskConfidence", "风险估计置信度",
                if (confidence == 0) EvidenceStatus.UNAVAILABLE else if (confidence == 1) EvidenceStatus.UNCERTAIN else EvidenceStatus.NORMAL,
                "置信度$confidenceLabel",
                buildList {
                    add("精简三环节完成：看近 $nearFrames 帧、看远 $farFrames 帧、可测去遮盖 ${m.refixations.size} 次。")
                    addAll(qualityReasons)
                    add("这是当前采集证据的可信程度，尚未标定为患病概率，仅供就诊参考。")
                }))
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
        ): StrabismusMeasures {
            val k = StrabismusProtocol.PRISM_PER_IRIS_UNIT
            val fixed = samples.filter {
                it.step == ScreeningStep.FIXATION && it.leftNasal != null && it.rightNasal != null &&
                    it.leftVertical != null && it.rightVertical != null
            }
            val hde = fixed.map { (it.leftNasal!! - it.rightNasal!!).toDouble() * k }
            val vde = fixed.map { (it.leftVertical!! - it.rightVertical!!).toDouble() * k }
            val baselineL = ScreeningAssessmentModel.median(fixed.map { it.leftNasal!!.toDouble() })
            val baselineR = ScreeningAssessmentModel.median(fixed.map { it.rightNasal!!.toDouble() })

            val cover = samples.filter { it.step == ScreeningStep.COVER }
            val refix = marks.mapNotNull { mark ->
                if (mark.source == "TIMEOUT" || mark.source == "USER_CONFIRMED") return@mapNotNull null
                val eye = mark.uncovered ?: return@mapNotNull null
                val eventFrames = cover.filter { it.timeMs in mark.timeMs..(mark.timeMs + StrabismusProtocol.REFIX_SEARCH_MS) }
                val window = eventFrames.mapNotNull { s ->
                        val n = if (eye == VisionEye.LEFT) s.leftNasal else s.rightNasal
                        val v = if (eye == VisionEye.LEFT) s.leftVertical else s.rightVertical
                        if (n != null && v != null) Triple(s.timeMs, n.toDouble(), v.toDouble()) else null
                    }
                if (window.size < 2) return@mapNotNull null
                val first = window.first()
                val last = window.last()
                if (first.first - mark.timeMs > 160L || last.first - first.first < 100L) return@mapNotNull null
                val early = window.takeWhile { it.first - first.first <= 65L }
                val late = window.takeLastWhile { last.first - it.first <= 120L }
                val finalNasal = ScreeningAssessmentModel.median(late.map { it.second })!!
                val amp = hypot(finalNasal - ScreeningAssessmentModel.median(early.map { it.second })!!,
                    ScreeningAssessmentModel.median(late.map { it.third })!! - ScreeningAssessmentModel.median(early.map { it.third })!!) * k
                val dt = (last.first - first.first) / 1000.0
                val baseline = if (eye == VisionEye.LEFT) baselineL else baselineR
                Refixation(
                    eye, amp,
                    if (dt > 0) amp * StrabismusProtocol.DEG_PER_PRISM / dt else 0.0,
                    baseline?.let { abs(finalNasal - it) * k } ?: 0.0,
                    eventFrames.count { it.reflectionCodeMatched } * 2 >= window.size,
                )
            }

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
            val far = farReflections.filter { StrabismusProtocol.farCameraDistanceOk(it.distanceCm) }
            val farHde = far.map { (it.leftNasal!! - it.rightNasal!!).toDouble() * k }
            val farVde = far.map { (it.leftVertical!! - it.rightVertical!!).toDouble() * k }

            fun se(values: List<Double>, frames: List<EyeMotionSample>) = sd(values)?.let { 1.2533 * it / sqrt(effectiveFrames(frames)) }
            fun se(values: List<Double>) = se(values, fixed)
            return StrabismusMeasures(
                hdePrism = ScreeningAssessmentModel.median(hde),
                vdePrism = ScreeningAssessmentModel.median(vde),
                hdeSdPrism = sd(hde), vdeSdPrism = sd(vde),
                hdeSePrism = se(hde), vdeSePrism = se(vde),
                refixNoisePrism = noiseFloor(fixed, k),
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
