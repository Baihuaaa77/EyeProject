package com.zkyjss.eyeproject.feature.services

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 分项按采集时的眼别与方向展示，不能用整组判定替代。 */
class EvidenceComponentsTest {
    private fun ScreeningAssessment.item(key: String) = evidence.single { it.key == key }

    private fun fixation(step: ScreeningStep, horizontal: Float, vertical: Float) = List(60) { index ->
        val start = if (step == ScreeningStep.FIXATION) 0L else 8_000L
        EyeMotionSample(start + index * 100L, step, 0f, 0f, 0f, 0f, StrabismusProtocol.DISTANCE_CM,
            leftNasal = horizontal, rightNasal = 0f, leftVertical = vertical, rightVertical = 0f,
            reflectionCodeMatched = true)
    }

    @Test fun nearAndFarKeepIndependentAxisStatusWithoutChangingOverallGrade() {
        val samples = releaseFrames()
        val result = ScreeningAssessmentModel.strabismus(
            ScreeningState(kind = ScreeningKind.STRABISMUS, coverMarks = releaseMarks()), samples, samples.size, samples.size,
            verifiedStage(v = 22.8), verifiedStage(h = 17.5))
        assertEquals(mapOf("horizontal" to EvidenceStatus.NORMAL, "vertical" to EvidenceStatus.ABNORMAL),
            result.item("alignment").components)
        assertEquals(mapOf("horizontal" to EvidenceStatus.ABNORMAL, "vertical" to EvidenceStatus.NORMAL),
            result.item("far").components)
        assertEquals(EvidenceStatus.ABNORMAL, result.item("far").status)
        // 看近仅垂直偏大、看远水平偏大，仍不单独触发高风险。
        assertEquals(ScreeningRiskLevel.MEDIUM, result.riskLevel)
        assertTrue(result.item("cover").components.isEmpty())
        assertTrue("components" !in result.evidence.toRecordArray().toString())
        val report = ResultReports.screening(ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.RESULT,
            riskLevel = result.riskLevel, evidence = result.evidence, features = result.features))!!
        assertEquals(listOf("看远水平偏斜", "看近垂直偏斜"), report.readings.take(2).map { it.label })
        assertTrue(report.readings.take(2).all { it.verdict == "偏高" && it.value.endsWith(" Δ") })
        assertEquals("正常", report.readings.single { it.label == "看近水平偏斜" }.verdict)
        assertEquals("正常", report.readings.last().verdict)
        val snapshot = Json.parseToJsonElement(report.toRecordObject().toString()).jsonObject
        assertEquals(report.readings.size, snapshot.getValue("readings").jsonArray.size)
        val visible = snapshot.getValue("userSections").toString()
        assertTrue(" Δ" in visible)
        assertTrue(listOf("3D", "判定线", "标准差", "反演", "有效帧", "°").none { it in visible })
        assertTrue("逐帧标准差" !in snapshot.getValue("sections").toString())
    }

    @Test fun measuredAxesKeepPrismDioptersAndPreserveTheOriginalSignInStorage() {
        val items = listOf(Evidence("alignment", "看近", EvidenceStatus.ABNORMAL, "",
            components = mapOf("horizontal" to EvidenceStatus.ABNORMAL, "vertical" to EvidenceStatus.NORMAL)))
        val state = ScreeningState(kind = ScreeningKind.STRABISMUS, evidence = items, features = mapOf(
            "fixation_hde_prism" to -100.0, "fixation_hde_ci_half_prism" to 0.5,
            "fixation_vde_prism" to 0.2, "far_hde_prism" to 0.0,
        ))
        val readings = state.eyePositionReadings()
        assertEquals("100.0 Δ", readings.first().value)
        assertEquals(-100.0, state.features["fixation_hde_prism"])
        assertTrue(readings.drop(1).all { it.value == "—" && it.verdict == "未测到" })
    }

    @Test fun insufficientFramesLeaveBothAxesUnavailableEvenWithRawValues() {
        val samples = fixation(ScreeningStep.FIXATION, 0.1f, 0f).take(2)
        val result = ScreeningAssessmentModel.strabismus(
            ScreeningState(kind = ScreeningKind.STRABISMUS), samples, samples.size, samples.size)
        assertEquals(null, result.features["fixation_hde_prism"])
        for (key in listOf("alignment", "far")) {
            assertEquals(mapOf("horizontal" to EvidenceStatus.UNAVAILABLE, "vertical" to EvidenceStatus.UNAVAILABLE),
                result.item(key).components)
            assertEquals(EvidenceStatus.UNAVAILABLE, result.item(key).status)
        }
    }

    private fun nearState(path: PresbyopiaPath) = ScreeningState(
        presbyopiaPath = path,
        fields = mapOf("年龄" to "50"),
        answers = VisionEye.entries.flatMap { eye ->
            val level = if (eye == VisionEye.LEFT) 0.3f else 0.8f
            List(4) { VisionAnswer(ScreeningStep.NEAR_VISION, 40f, level, 0, 0, true, 500, 20f, eye) }
        },
        nearPoints = if (path.standardAmplitude) PresbyopiaProtocol.PUSH_EYES.flatMap { eye ->
            List(PresbyopiaProtocol.PUSH_REPEATS) { NearPoint(if (eye == VisionEye.RIGHT) 41f else 25f, eye = eye) }
        } else emptyList(),
        curvePoints = listOf(CurvePoint(50f, 0.8f), CurvePoint(33f, 0.8f)),
    )

    @Test fun nearVisionAndAmplitudeAreGradedSeparatelyForEachEyeAndPath() {
        for (path in PresbyopiaPath.entries) {
            val result = ScreeningAssessmentModel.presbyopia(nearState(path))
            assertEquals(mapOf("right" to EvidenceStatus.NORMAL, "left" to EvidenceStatus.ABNORMAL,
                "both" to EvidenceStatus.NORMAL), result.item("near").components)
            val readings = nearState(path).copy(features = result.features, evidence = result.evidence).nearReadings(path)
            assertEquals("左眼近视力", readings.first().label)
            assertEquals("偏低", readings.first().verdict)
            assertEquals("正常", readings.single { it.label == "右眼近视力" }.verdict)
            assertEquals(if (path.standardAmplitude) 5 else 3, readings.size)
            val amplitude = result.item("amplitude")
            if (path.standardAmplitude) {
                assertEquals(mapOf("right" to EvidenceStatus.UNCERTAIN, "left" to EvidenceStatus.NORMAL), amplitude.components)
                assertEquals(EvidenceStatus.UNCERTAIN, amplitude.status)
            } else {
                assertEquals(mapOf("right" to EvidenceStatus.UNAVAILABLE, "left" to EvidenceStatus.UNAVAILABLE), amplitude.components)
            }
            assertEquals(ScreeningRiskLevel.MEDIUM, result.riskLevel)
        }
    }

    @Test fun incompleteNearVisionHasNoComponentGrades() {
        val state = nearState(PresbyopiaPath.A1)
        val result = ScreeningAssessmentModel.presbyopia(state.copy(answers = state.answers.drop(1)))
        assertEquals(ScreeningRiskLevel.UNKNOWN, result.riskLevel)
        assertTrue(result.evidence.isEmpty())
    }
}
