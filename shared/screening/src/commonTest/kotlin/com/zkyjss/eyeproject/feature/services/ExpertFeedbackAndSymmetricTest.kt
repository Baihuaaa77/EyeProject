package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.strabismuslab.SymmetricDualCodeProtocol
import kotlin.test.*

/** 覆盖本次眼科专家体验反馈与 StrabismusLab 上下对称编码精简三环节的核心回归单测。 */
class ExpertFeedbackAndSymmetricTest {

    @Test fun dryEyeSymptomaticUserIsNeverRatedLowRisk() {
        val trials = List(20) { i ->
            DryEyeTrial(
                stage = if (i < 14) DryEyeStage.NATURAL else DryEyeStage.OPEN,
                onsetSec = i * 2f,
                level = 0.5f,
                direction = 0,
                answer = 0,
                rtMs = 900L,
                distanceCm = 40f,
                optotypePx = 18f,
            )
        }
        val session = DryEyeSession(
            naturalSeconds = DryEyeProtocol.NATURAL_SECONDS,
            baselineLevel = 0.5f,
            trials = trials,
            blinks = listOf(4f, 9f, 15f, 21f, 27f),
            validFrameRatio = 0.95,
            distanceInRangeRatio = 0.95,
            headTurnRatio = 0.02,
            resolutionLimited = false,
            completed = true,
            afterRest = false,
            analysisFps = 30.0,
        )
        val frequentSymptoms = mapOf(
            "干眼症状" to "眼干、异物感",
            "症状频率" to "经常",
        )
        val report = DryEyeAssessment.evaluate(session, frequentSymptoms)
        assertTrue(report.riskLevel == ScreeningRiskLevel.MEDIUM || report.riskLevel == ScreeningRiskLevel.HIGH,
            "有频繁或多项明显干眼症状时不应判为正常/低风险，实际：${report.riskLevel}")
    }

    @Test fun monocularSpokenAndGuidanceNeverMentionBothEyes() {
        val rightZone = spokenDistanceZone(0f, false, 40f to 4f, monocularEye = VisionEye.RIGHT)
        val leftZone = spokenDistanceZone(0f, false, 40f to 4f, monocularEye = VisionEye.LEFT)
        assertEquals(3, rightZone)
        assertEquals(4, leftZone)
        for (rep in 0..3) {
            val rText = SpokenPrompts.distance(rightZone!!, rep)!!
            val lText = SpokenPrompts.distance(leftZone!!, rep)!!
            assertFalse("双眼" in rText, "右眼单眼提示不应提双眼：$rText")
            assertFalse("双眼" in lText, "左眼单眼提示不应提双眼：$lText")
        }
        val state = ScreeningState(
            kind = ScreeningKind.PRESBYOPIA,
            step = ScreeningStep.NEAR_VISION,
            visionEye = VisionEye.RIGHT,
            faceDetected = false,
            distanceCm = 0f,
        )
        val guide = screeningGuidance(state)!!
        assertFalse("双眼" in guide, "单眼缺距引导不应提双眼：$guide")
        assertTrue("右眼" in guide)
    }

    @Test fun insufficientReportPreservesSuccessfulStagesAndNamesMissingEyes() {
        val state = ScreeningState(kind = ScreeningKind.PRESBYOPIA, step = ScreeningStep.RESULT,
            presbyopiaPath = PresbyopiaPath.B,
            answers = List(4) { VisionAnswer(ScreeningStep.NEAR_VISION, 40f, 0.5f, 1, 1, true, 700L, 18f, VisionEye.RIGHT) },
            curvePoints = listOf(CurvePoint(50f, 0.4f)), curveSkippedDistances = setOf(67f))
        val result = ScreeningAssessmentModel.presbyopia(state)
        val report = checkNotNull(ResultReports.screening(state.copy(riskLevel = result.riskLevel,
            features = result.features, evidence = result.evidence, findings = result.findings)))
        assertFalse(report.valid)
        assertTrue(report.problems.any { "左眼近视力" in it })
        assertTrue(report.problems.any { "67 cm 已跳过" in it })
        assertEquals(listOf("右眼近视力", "50 cm 视力"), report.readings.map { it.label })
        assertTrue(report.readings.all { it.verdict == "已测得" })
    }

    @Test fun voiceCuesStayStableAcrossFarGuideAndMatchCoverActions() {
        val far = ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.FAR_FIXATION)
        assertEquals(screeningVoiceCue(far), screeningVoiceCue(far.copy(guidePending = true)))
        assertEquals(screeningVoiceCue(far), screeningVoiceCue(far.copy(farWaiting = true)))
        assertTrue("顶边" !in screeningVoiceCue(far))
        val cover = far.copy(step = ScreeningStep.COVER, guidePending = false)
        assertTrue("压眼球" !in screeningVoiceCue(cover.copy(guidePending = true)))
        assertEquals("遮右眼", screeningVoiceCue(cover))
    }

    @Test fun displayLimitedPresbyopiaMarksScreenLimitClearly() {
        val answers = VisionEye.entries.flatMap { eye ->
            List(4) { idx ->
                VisionAnswer(ScreeningStep.NEAR_VISION, 40f, 0.5f, idx % 4, idx % 4, true, 700L, 18f, eye)
            }
        }
        val state = ScreeningState(
            kind = ScreeningKind.PRESBYOPIA,
            step = ScreeningStep.RESULT,
            presbyopiaPath = PresbyopiaPath.B,
            answers = answers,
            nearResolutionLimitedEyes = setOf(VisionEye.RIGHT, VisionEye.LEFT, VisionEye.BOTH),
            curvePoints = listOf(CurvePoint(50f, 0.5f, true), CurvePoint(33f, 0.5f, true)),
            curveSkippedDistances = setOf(67f),
        )
        val assessment = ScreeningAssessmentModel.presbyopia(state)
        assertNotEquals(ScreeningRiskLevel.UNKNOWN, assessment.riskLevel, "跳过 67 cm 后测完 50/33 cm 应有效")
        val report = ResultReports.screening(
            state.copy(
                riskLevel = assessment.riskLevel,
                category = assessment.category,
                findings = assessment.findings,
                limitations = assessment.limitations,
                features = assessment.features,
                evidence = assessment.evidence,
            ),
        )!!
        assertTrue(report.metrics.any { "屏限" in it.value }, "屏幕极限应明确标注屏限")
        assertTrue(assessment.evidence.first { it.key == "near" }.details.any { "非您的实际视力上限" in it })
    }

    @Test fun symmetricDualCodeProtocolIsBalancedAndStreamlined() {
        val slots = SymmetricDualCodeProtocol.PER_ON_CHIP_SLOTS
        assertEquals(64, slots.size)
        assertEquals(32, slots.count { it == 0 })
        assertEquals(16, slots.count { it == 1 })
        assertEquals(16, slots.count { it == 2 })
        // 前半程与后半程 L1/L2 各自严格平衡（各 8 码元）
        assertEquals(8, slots.take(32).count { it == 1 })
        assertEquals(8, slots.take(32).count { it == 2 })
        assertEquals(8, slots.drop(32).count { it == 1 })
        assertEquals(8, slots.drop(32).count { it == 2 })
        // 精简斜视 4 步遮盖
        assertEquals(4, StrabismusProtocol.COVER_SEQUENCE.size)
        assertEquals(8, StrabismusProtocol.FIXATION_SECONDS)
        assertEquals(8, StrabismusProtocol.FAR_FIXATION_SECONDS)
    }

    @Test fun lowBlinkRateIsNotRiskAndAllDiseasesUseUnifiedFourLevels() {
        assertEquals(4_000L, DryEyeProtocol.TRIAL_TIMEOUT_MS)
        // 眨眼 0 次（极低眨眼率）在视力稳定、无症状时不应判为风险
        val trials = List(16) { i ->
            DryEyeTrial(
                stage = if (i < 11) DryEyeStage.NATURAL else DryEyeStage.OPEN,
                onsetSec = i * 2.5f,
                level = 0.5f,
                direction = 0,
                answer = 0,
                rtMs = 800L,
                distanceCm = 40f,
                optotypePx = 18f,
            )
        }
        val zeroBlinkSession = DryEyeSession(
            naturalSeconds = DryEyeProtocol.NATURAL_SECONDS,
            baselineLevel = 0.5f,
            trials = trials,
            blinks = emptyList(),
            validFrameRatio = 0.96,
            distanceInRangeRatio = 0.96,
            headTurnRatio = 0.0,
            resolutionLimited = false,
            completed = true,
            analysisFps = 30.0,
        )
        val dryReport = DryEyeAssessment.evaluate(zeroBlinkSession, emptyMap())
        assertEquals(EvidenceStatus.NORMAL, dryReport.evidence.first { it.key == "blink" }.status)
        assertEquals(ScreeningRiskLevel.LOW, dryReport.riskLevel)

        // 所有眼病统一四级结论标签：健康 / 低风险 / 中风险 / 高风险，不再出现「未排除斜视风险」
        assertEquals(listOf("健康", "低风险", "中风险", "高风险"),
            listOf(ScreeningRiskLevel.LOW, ScreeningRiskLevel.UNCERTAIN, ScreeningRiskLevel.MEDIUM, ScreeningRiskLevel.HIGH).map { it.label })
        for (level in listOf(ScreeningRiskLevel.LOW, ScreeningRiskLevel.UNCERTAIN, ScreeningRiskLevel.MEDIUM, ScreeningRiskLevel.HIGH)) {
            val strabLabel = level.labelFor(ScreeningKind.STRABISMUS)
            assertFalse("未排除" in strabLabel, "斜视结论不应含未排除：$strabLabel")
            val view = ResultReports.screening(ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.RESULT, riskLevel = level))!!
            assertEquals(level.label, view.badge)
            assertFalse("未排除" in view.title, "斜视标题不应含未排除：${view.title}")
        }
    }
}
