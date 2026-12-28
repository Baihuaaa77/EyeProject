package com.zkyjss.eyeproject.feature.services

import kotlin.test.*

class StrabismusDistanceTest {
    @Test fun sliderAndOutlineFollowTheActualTargetAcrossAllThreeTests() {
        val targets = listOf(25f, 33f, 35f, 40f, 50f, 67f)
        for (target in targets) {
            assertEquals(0.5f, DistanceGuide.position(target, target, 4f))
            assertEquals(0.375f, DistanceGuide.position(target - 4, target, 4f))
            assertEquals(0.625f, DistanceGuide.position(target + 4, target, 4f))
            assertEquals(40f, DistanceGuide.outlineScale(target) * target, 0.001f)
        }
        assertEquals(0.375f, DistanceGuide.position(40f, 40f, 4f, minimumOnly = true))
        assertEquals(-1f, DistanceGuide.position(0f, 35f, 5f))
        assertEquals("当前 35.2 cm", DistanceGuide.label(35.19f))
        assertEquals(33f, DistanceGuide.reading(listOf(33f, 66f, 33f)))
        assertEquals(0.5f, DistanceGuide.referenceWidth(CameraGeometry(400, 600, 500f)))
    }

    @Test fun aBlinkPausesTheReadyClockAndCannotRefreshOldReadings() {
        val d = StrabismusDistance()
        for (t in 0L..400L step 100L) d.observe(t, 33f, true)
        assertEquals(0f, d.observe(600, 42f, true, blinking = true))
        assertFalse(d.ready(600))
        d.observe(700, 33f, true)
        assertEquals(300L, d.resumedAfterMs)
        assertFalse(d.ready(700))
        d.observe(900, 33f, true)
        assertEquals(0L, d.resumedAfterMs)
        assertTrue(d.ready(900))
        d.observe(1_200, 20f, true, blinking = true)
        assertTrue(d.blinkPaused)
        assertFalse(d.ready(1_251))
        d.observe(1_300, 20f, true, blinking = true)
        assertFalse(d.ready(1_300))
        assertFalse(d.blinkPaused)
    }

    @Test fun medianIgnoresOneSpikeButNotRealMovementAndResetsOnMissingData() {
        val meter = StrabismusDistance()
        for (t in 0L..500L step 100L) meter.observe(t, 33f, true)
        assertFalse(meter.ready(500))
        assertEquals(33f, meter.observe(600, 38f, true))
        assertTrue(meter.ready(600))
        assertEquals(38f, meter.observe(700, 38f, true))
        assertFalse(meter.ready(700))
        for (t in 800L..1_600L step 100L) meter.observe(t, 33f, true)
        assertTrue(meter.ready(1_600))
        assertEquals(0f, meter.observe(1_700, Float.NaN, false))
        assertFalse(meter.ready(1_700))
        for (t in 1_800L..2_400L step 100L) meter.observe(t, 33f, true)
        assertTrue(meter.ready(2_400))
        meter.observe(2_500, 33f, false)
        assertFalse(meter.ready(2_500))
        meter.observe(3_500, 33f, true)
        assertFalse(meter.ready(3_500))
    }

    @Test fun smallHandMovementsKeepTheStartButtonReadyButSustainedDriftDoesNot() {
        for (edge in listOf(30f, 36f)) {
            val meter = StrabismusDistance()
            for (t in 0L..1_000L step 100L) {
                meter.observe(t, if (t % 300L == 0L) 33f else edge, true)
                assertEquals(t >= 600L, meter.ready(t))
            }
            val outside = if (edge < 33f) 29.8f else 36.2f
            meter.observe(1_100L, outside, true)
            meter.observe(1_200L, outside, true)
            assertFalse(meter.ready(1_200L))
            meter.observe(1_300L, 33f, true)
            meter.observe(1_400L, 33f, true)
            assertFalse(meter.ready(1_400L))
        }
    }

    @Test fun allEyePositionGuidesUseTheSamePhoneDistance() {
        for (phase in listOf(ScreeningStep.FIXATION, ScreeningStep.FAR_FIXATION, ScreeningStep.COVER, ScreeningStep.PURSUIT)) {
            val state = ScreeningState(kind = ScreeningKind.STRABISMUS, step = phase, guidePending = true)
            assertTrue("33" in screeningGuideText(state))
            assertFalse("25" in screeningGuideText(state))
            assertTrue(state.alignmentDistanceRequired)
            assertEquals(phase == ScreeningStep.FAR_FIXATION,
                state.copy(guidePending = false, farWaiting = true).alignmentDistanceRequired)
        }
    }

    @Test fun cameraAndPromptsAgreeAcrossStagesAndKeepOtherTestsSeparate() {
        for (phase in listOf(ScreeningStep.ENVIRONMENT, ScreeningStep.FIXATION, ScreeningStep.FAR_FIXATION, ScreeningStep.COVER, ScreeningStep.PURSUIT)) {
            for ((cm, zone) in listOf(29.9f to -1, 30f to 0, 30.9f to 0, 33f to 0,
                35.1f to 0, 36f to 0, 36.1f to 1, 37.67f to 1, 38.52f to 1, 40f to 1)) {
                val s = ScreeningState(kind = ScreeningKind.STRABISMUS, step = phase, faceDetected = true, distanceCm = cm)
                val target = screeningDistanceTarget(s)
                assertEquals(33f to 3f, target)
                assertEquals(zone, spokenDistanceZone(cm, true, target, extraToleranceCm = 0f))
                assertEquals(zone, screeningFeedbackFrame(s).distanceZone)
                assertEquals(zone == 0, StrabismusProtocol.cameraDistanceOk(cm))
            }
        }
        assertEquals(40f to 4f, screeningDistanceTarget(ScreeningState(step = ScreeningStep.ENVIRONMENT)))
        assertEquals(0, spokenDistanceZone(44.8f, true, 40f to 4f))
    }
}
