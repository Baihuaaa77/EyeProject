package com.zkyjss.eyeproject.feature.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 防止遮眼图片与教学时序错配，尤其不能通过镜像把协助遮眼变成自行遮眼。 */
class GuideDemoTest {
    @Test fun selfCoverFollowsTheFourProtocolActions() {
        val expected = listOf(GuidePose.RIGHT, GuidePose.OPEN, GuidePose.LEFT, GuidePose.OPEN)
        assertEquals(expected.size, ScreeningInstructions.coverActions.size)
        assertEquals(12000, guideCycleMs(GuideMotion.COVER_SELF))
        expected.forEachIndexed { index, pose ->
            assertEquals(pose, guidePoseAt(GuideMotion.COVER_SELF, index.toFloat() / expected.size))
            assertEquals(pose, guidePoseAt(GuideMotion.COVER_SELF, (index + 0.99f) / expected.size))
        }
    }

    @Test fun onlyOpticalStagesPreviewLampsOrDistantTarget() {
        assertEquals(setOf(ScreeningStep.FIXATION, ScreeningStep.FAR_FIXATION, ScreeningStep.COVER),
            ScreeningStep.entries.filter { it.hasAlignmentPreview }.toSet())
        assertTrue(guideCue(ScreeningStep.FIXATION).contains("中间"))
        assertTrue(guideCue(ScreeningStep.FAR_FIXATION).contains(ScreeningInstructions.farTarget))
        assertTrue("遮" in guideCue(ScreeningStep.COVER) && "压眼球" !in guideCue(ScreeningStep.COVER))
    }

    @Test fun captionsAndCuesUseTheSameInstructionsAsTheTest() {
        assertTrue(guideCue(ScreeningStep.PUSH_UP).contains(ScreeningInstructions.pushReady))
        assertTrue(ScreeningInstructions.practiceCue.contains(ScreeningInstructions.trialWindow))
        assertTrue(ScreeningInstructions.formalCue(DryEyeProtocol.NATURAL_SECONDS).contains("我明白了"))
        assertEquals("手机保持 33 cm，目光越过手机，看 6 米外的远处。", guideCue(ScreeningStep.FAR_FIXATION))
    }

    @Test fun eyePreparationNamesOnlyTheCoveredEyeAndDistance() {
        val binocular = ScreeningState(step = ScreeningStep.PUSH_UP, visionEye = VisionEye.BOTH)
        assertEquals("请露出双眼，保持40cm", binocular.coverPreparationCue())
        val left = ScreeningState(step = ScreeningStep.NEAR_VISION, visionEye = VisionEye.LEFT)
        assertEquals("请遮住右眼，保持40cm", left.coverPreparationCue())
        assertEquals("请遮住左眼，保持40cm", left.copy(visionEye = VisionEye.RIGHT).coverPreparationCue())
        assertEquals("请露出双眼，保持40cm", left.copy(step = ScreeningStep.NEAR_VISION, visionEye = VisionEye.BOTH).coverPreparationCue())
        assertEquals("请露出双眼", left.copy(presbyopiaCoverHint = "请露出双眼").coverPreparationCue())
    }

    @Test fun helperChoiceNeverShowsHelperCoveringEyes() {
        for (helper in listOf("家长", "医生或护士", "其他", "自己完成")) {
            assertEquals(GuideMotion.COVER_SELF, guideMotion(ScreeningStep.COVER, mapOf("协助测试者" to helper)))
        }
        for (second in 0..11) {
            val phase = (second + 0.5f) / 12
            assertEquals(guidePoseAt(GuideMotion.COVER_SELF, phase), guidePoseAt(GuideMotion.COVER, phase))
            assertFalse(guidePoseLabel(guidePoseAt(GuideMotion.COVER, phase)).contains("协助者遮"))
        }
    }

    @Test fun nearVisionStartsWithLeftEyeCoveredAndBlinkingStopsInOpenPhase() {
        assertEquals(GuidePose.LEFT, guidePoseAt(GuideMotion.NEAR, 0.35f))
        assertEquals(GuidePose.OPEN, guidePoseAt(GuideMotion.NEAR, 0.65f))
        assertEquals(GuidePose.RIGHT, guidePoseAt(GuideMotion.NEAR, 0.8f))
        assertEquals(GuidePose.SIDE_NEAR, guidePoseAt(GuideMotion.MOVE, 0.5f))
        assertEquals(GuidePose.BLINK, guidePoseAt(GuideMotion.FVA, 0.2f))
        for (phase in listOf(0.7f, 0.8f, 0.9f)) assertEquals(GuidePose.OPEN, guidePoseAt(GuideMotion.FVA, phase))
        for (motion in listOf(GuideMotion.BLINK, GuideMotion.OPEN, GuideMotion.FVA)) {
            assertEquals(GuidePose.OPEN, guidePoseAt(motion, guideScene(motion).keyframe))
        }
    }
}
