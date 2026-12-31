package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.sync.Explanations
import com.zkyjss.eyeproject.core.sync.RecordQuality
import com.zkyjss.eyeproject.core.sync.RecordSummaries
import com.zkyjss.eyeproject.strabismuslab.DualGlintEvidence
import com.zkyjss.eyeproject.strabismuslab.SymmetricEyeSolution
import com.zkyjss.eyeproject.strabismuslab.SymmetricStageAnalysis
import com.zkyjss.eyeproject.strabismuslab.HorizontalZero
import com.zkyjss.eyeproject.strabismuslab.calibrate
import kotlin.test.*

/** 输入已经解算的双灯结果，单独核对验真、分级、遮盖识别和报告，不伪造原始相机序列。 */
internal fun verifiedStage(h: Double = 0.0, v: Double = 0.0, sigma: Double = 1.0, frames: Int = 60): SymmetricStageAnalysis {
    val eye = SymmetricEyeSolution(
        glint1RelX = 0.0, glint1RelY = 0.0, glint2RelX = 0.0, glint2RelY = 0.08,
        irisRefineShiftRelX = 0.0, irisRefineShiftRelY = 0.0, jointScore = 3.0, shiftResidualPx = 0.2,
        trainR = 0.8, heldOutR = 0.75, maxWrongR = 0.2, codeVerified = true, spatialVerified = true,
        l1Frames = frames / 2, l2Frames = frames / 2, offFrames = frames,
        evidence = DualGlintEvidence(.7,.6,.6,1,2,1),
    )
    return SymmetricStageAnalysis(h, v, h, h, v, v, 0.0, sigma, 1.0, 40.0, eye, eye, frames)
}

internal fun releaseMarks() = listOf(
    CoverMark("移开遮盖", 15_000, uncovered = VisionEye.RIGHT, source = "CAMERA"),
    CoverMark("移开遮盖", 16_000, uncovered = VisionEye.LEFT, source = "CAMERA"),
)

internal fun releaseFrames() = releaseMarks().flatMap { mark ->
    (0..10).map {
        EyeMotionSample(mark.timeMs + it * 50L, ScreeningStep.COVER, 0f, 0f, 0f, 0f, 33f,
            leftNasal = 0f, rightNasal = 0f, leftVertical = 0f, rightVertical = 0f,
            leftReflexX = 1360f, leftReflexY = 1800f, rightReflexX = 900f, rightReflexY = 1800f)
    }
}

class VerifiedPositionTest {
    @Test fun verticalAxisNeedsThreeIndependentVotes() {
        val stage = verifiedStage()
        val one = stage.left.copy(evidence = stage.left.evidence!!.copy(axisVotes = 1))
        assertTrue(stage.copy(left = one).fullyVerified)
        assertFalse(stage.copy(left = one, right = one).fullyVerified)
        assertFalse(stage.copy(right = one.copy(evidence = null)).fullyVerified)
    }

    private fun assess(
        near: SymmetricStageAnalysis? = verifiedStage(), far: SymmetricStageAnalysis? = verifiedStage(),
        frames: List<EyeMotionSample> = releaseFrames(), marks: List<CoverMark> = releaseMarks(),
    ) = ScreeningAssessmentModel.strabismus(ScreeningState(kind = ScreeningKind.STRABISMUS, coverMarks = marks),
        frames, frames.size, frames.size, near, far)

    private fun ScreeningAssessment.report() = ResultReports.screening(ScreeningState(
        kind = ScreeningKind.STRABISMUS, step = ScreeningStep.RESULT, riskLevel = riskLevel, features = features,
        findings = findings, evidence = evidence, result = displayLines()))!!

    @Test fun failedCoverDoesNotHideSeparateFarFailureOrConfirmedNearSignals() {
        val near = verifiedStage(frames = 35).copy(originalAsymmetry = 1.0)
        val far = near.copy(left = near.left.copy(codeVerified = false))
        val result = ScreeningAssessmentModel.strabismus(ScreeningState(kind = ScreeningKind.STRABISMUS),
            emptyList(), 224, 224, near, far, "遮盖和移开动作已识别，右眼反光未通过双灯验证，无法校准")
        assertEquals(ScreeningRiskLevel.UNKNOWN, result.riskLevel)
        assertNull(result.features["fixation_hde_prism"])
        val report = result.report()
        assertTrue(report.problems.any { "右眼" in it })
        assertTrue(report.problems.any { "看远时左眼" in it })
        assertTrue(report.problems.any { "看近" in it && "35 帧" in it })
        assertTrue(report.qualityNotes.containsAll(report.problems))
    }

    @Test fun normalReadingsRemainHealthyAfterRetryWithModerateConfidence() {
        val near = verifiedStage(h=2.5899, v=4.0711, sigma=2.357, frames=34).copy(sigmaGeomVdePrism=3.00568)
        val far = verifiedStage(h=2.4446, v=-4.6490, sigma=2.449, frames=20).copy(sigmaGeomVdePrism=3.01337)
        val frames = releaseFrames().map {
            val delta = if (it.timeMs % 1000 >= 300) 7.68f / StrabismusProtocol.PRISM_PER_IRIS_UNIT.toFloat() else 0f
            it.copy(leftNasal=delta, rightNasal=delta)
        }
        val result = ScreeningAssessmentModel.strabismus(ScreeningState(kind=ScreeningKind.STRABISMUS,
            coverMarks=releaseMarks(), stabilityInterruptions=1), frames, frames.size, frames.size, near, far)
        assertEquals(1.0, result.features["risk_evidence_confidence"])
        assertEquals(ScreeningRiskLevel.LOW, result.riskLevel)
        assertEquals("健康", result.report().badge)
        assertTrue(result.report().readings.all { it.status == EvidenceStatus.NORMAL })
    }

    @Test fun rejectedDualResultsDoNotLeakPrismOrTriggerRiskEvenWithGoodFrameCounts() {
        val correct = verifiedStage(195.5, -4.2)
        val near = correct.copy(left = correct.left.copy(codeVerified = false))
        val far = verifiedStage(110.2, -4.3).copy(right = correct.right.copy(spatialVerified = false))
        val assessment = assess(near, far)
        assertEquals(ScreeningRiskLevel.UNKNOWN, assessment.riskLevel)
        assertEquals("不足", assessment.quality)
        assertTrue(assessment.features.filterKeys { it.endsWith("_prism") }.values.all { it == null })
        assertTrue(assessment.evidence.none { it.status == EvidenceStatus.ABNORMAL })
        val report = assessment.report()
        assertTrue(report.readings.isEmpty())
        assertTrue(report.metrics.isEmpty())
        assertEquals("需要重测", report.badge)
        val json = report.toRecordObject().toString()
        assertFalse(listOf("195.5", "110.2", "偏高", "中风险", "正常", "低风险").any { it in json })
    }

    @Test fun partialVerificationRetainsOnlyAcceptedReadingsAndWithholdsGrade() {
        val stage = verifiedStage(110.2, -4.3)
        for (bad in listOf(null, stage.copy(effectiveFrames = 11), stage.copy(deltaL1L2Prism = 21.6),
            stage.copy(horizontalConsistent = false),
            stage.copy(sigmaGeomVdePrism = null), stage.copy(hde3dPrism = Double.NaN),
            stage.copy(right = stage.right.copy(codeVerified = false)))) {
            val result = assess(far = bad)
            assertEquals(ScreeningRiskLevel.UNKNOWN, result.riskLevel)
            assertNull(result.features["far_hde_prism"])
            assertNull(result.features["far_vde_prism"])
            assertEquals(0.0, result.features["fixation_hde_prism"])
            val report = result.report()
            assertEquals("需要重测", report.badge)
            assertTrue(report.readings.filter { it.label.startsWith("看远") }.all { it.verdict == "未测到" })
            assertFalse("110.2" in report.toRecordObject().toString())
        }
    }

    @Test fun releaseChecksUseTheOriginalWindowEvenBeforeCalibration() {
        val near = verifiedStage().copy(horizontalConsistent = false)
        val (right, left) = releaseMarks()
        val good = releaseFrames()
        assertFalse(StrabismusMeasures.needsReleaseRetry(good, right, near))
        assertFalse(StrabismusMeasures.needsReleaseRetry(good, left, near))
        // 手移开后 132 ms 跳到邻近反光。即使很快回到原点，也不能把跳变当成眼动。
        val jump = (good + good.first().copy(timeMs = right.timeMs + 132,
            rightNasal = -.126f, rightVertical = -.19f)).sortedBy { it.timeMs }
        assertTrue(StrabismusMeasures.needsReleaseRetry(jump, right, near))
        assertFalse(StrabismusMeasures.needsReleaseRetry(jump, left, near))
        val delayed = good.map { if (it.timeMs >= left.timeMs) it.copy(timeMs = it.timeMs + 501) else it }
        assertTrue(StrabismusMeasures.needsReleaseRetry(delayed, left, near))
        assertFalse(StrabismusMeasures.needsReleaseRetry(delayed, left.copy(source = "TIMEOUT"), near))
        assertFalse(StrabismusMeasures.needsReleaseRetry(delayed, left, near.copy(
            right = near.right.copy(codeVerified = false))))
        assertNull(assess(near = near, frames = good).features["cover_refix_median_prism"])
    }

    @Test fun switchedGlintsGapsAndUnconfirmedReleasesNeverBecomeEyeMovement() {
        val cases = listOf(
            releaseFrames().map { if (it.timeMs in 15_150L..15_500L) it.copy(rightNasal = -0.321f) else it },
            releaseFrames().map { if (it.timeMs == 15_200L) it.copy(rightNasal = -0.12f) else it },
            releaseFrames().filterNot { it.timeMs in 15_100L..15_350L },
            releaseFrames().filterNot { it.timeMs == 15_050L || it.timeMs == 15_100L },
            releaseFrames().map { it.copy(distanceCm = 44f) },
        )
        for (frames in cases) {
            val result = assess(frames = frames)
            assertEquals(ScreeningRiskLevel.UNKNOWN, result.riskLevel)
            assertNull(result.features["cover_refix_median_prism"])
            assertEquals(EvidenceStatus.UNAVAILABLE, result.evidence.single { it.key == "cover" }.status)
        }
        assertNull(assess(marks = releaseMarks().map { it.copy(source = "TIMEOUT") }).features["cover_refix_median_prism"])
        assertNull(assess(marks = List(2) { releaseMarks().first() }).features["cover_refix_median_prism"])
    }

    @Test fun continuousMovementSurvivesTrackingAndUsesBothImageOrientations() {
        for (sign in listOf(1f, -1f)) {
            val stage = verifiedStage()
            val anchored = stage.copy(left = stage.left.copy(glint1RelX = 0.2), right = stage.right.copy(glint1RelX = 0.2))
            val frames = releaseFrames().map {
                val movement = ((it.timeMs % 1_000 - 50).toFloat() / 200).coerceIn(0f, 1f) * 0.07f
                it.copy(leftReflexX = 1000f - sign * 200, rightReflexX = 1000f + sign * 200,
                    leftNasal = sign * (0.1f - movement), rightNasal = -sign * (0.1f - movement))
            }
            val result = assess(near = anchored, frames = frames)
            assertEquals(ScreeningRiskLevel.MEDIUM, result.riskLevel)
            assertEquals(12.285, result.features["cover_refix_median_prism"]!!, 0.01)
            assertEquals(2.0, result.features["cover_refix_events"])
        }
        assertEquals(ScreeningRiskLevel.LOW, assess().riskLevel)
    }

    @Test fun oldRejectedDualRecordIsExcludedFromHistorySharingAiAndTrend() {
        val payload = """{"kind":"STRABISMUS","assessment":{"modelVersion":"strabismuslab-sym-v40-3d-core",
            "quality":"置信度低","riskLevel":"MEDIUM","features":{"fixation_hde_prism":195.5}},
            "symmetricNear":{"bothCodeVerified":false,"bothSpatialVerified":true},
            "symmetricFar":{"bothCodeVerified":true,"bothSpatialVerified":true},
            "summary":["水平偏斜 195.5 Δ"],"report":{"level":"MEDIUM","badge":"中风险","title":"中风险"}}"""
        val entry = LocalRecordCatalog.entry("strabismus_1.json", payload)!!
        assertEquals("需要重测", entry.badge)
        assertFalse("195.5" in entry.reportText("测试时间"))
        assertNull(Explanations.fromRecord(payload))
        val summary = RecordSummaries.parse(payload)
        assertEquals(RecordQuality.INSUFFICIENT, summary.quality)
        assertEquals("UNKNOWN", summary.riskLevel)
        assertNull(summary.features["fixation_hde_prism"])
        val accepted = payload.replace("false", "true")
        assertEquals("MEDIUM", RecordSummaries.parse(accepted).riskLevel)
        assertEquals("中风险", LocalRecordCatalog.entry("strabismus_1.json", accepted)!!.badge)
        assertNotNull(Explanations.fromRecord(accepted))
    }
}

class CalibratedPositionTest {
    @Test fun largeCommonMotionCannotBeReportedOrUsedAsHorizontalDeviation() {
        val raw = verifiedStage(-10.8).copy(originalAsymmetry = -10.8, horizontalConsistent = false,
            vergenceL1 = -1.92, vergenceL2 = -1.25)
        assertFalse(raw.calibrate(null).reportable())
        val zero = HorizontalZero(-1.0,-0.5,0.3)
        val stage = raw.calibrate(zero)
        assertTrue(stage.reportable())
        assertTrue(kotlin.math.abs(stage.hde3dPrism) < .1)
        assertFalse(raw.copy(vergenceL1 = 17.0).calibrate(zero).reportable())
        assertFalse(raw.copy(left = raw.left.copy(codeVerified = false)).calibrate(zero).reportable())
        assertTrue(raw.copy(vergenceL1 = 12.0, vergenceL2 = 13.0).calibrate(zero).hde3dPrism > 10.0)
    }
}
