package com.zkyjss.eyeproject.feature.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DistanceFeedbackTest {
    @Test fun zonesAndMoveAmounts() {
        val near = distanceStatus(28f, true, 40f, 5f)
        assertEquals(DistanceZone.TOO_CLOSE, near.zone)
        assertEquals(7, near.moveCm)
        val far = distanceStatus(53f, true, 40f, 5f)
        assertEquals(DistanceZone.TOO_FAR, far.zone)
        assertEquals(8, far.moveCm)
        assertEquals(DistanceZone.OK, distanceStatus(45f, true, 40f, 5f).zone)
        assertEquals(DistanceZone.UNKNOWN, distanceStatus(40f, false, 40f, 5f).zone)
    }

    @Test fun alignmentGuidesBackToCenterAndWaitsForStableDistance() {
        val state = ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.ENVIRONMENT,
            distanceCm = 37.7f, faceDetected = true)
        val far = checkNotNull(state.screeningDistanceStatus())
        assertEquals(DistanceZone.TOO_FAR, far.zone)
        assertEquals(5, far.moveCm)
        assertTrue(far.clearlyOff())
        val near = checkNotNull(state.copy(distanceCm = 28.4f).screeningDistanceStatus())
        assertEquals(DistanceZone.TOO_CLOSE, near.zone)
        assertEquals(5, near.moveCm)
        assertTrue(near.clearlyOff())
        assertFalse(checkNotNull(state.copy(distanceCm = 35.1f).screeningDistanceStatus()).clearlyOff())
        assertFalse(checkNotNull(state.copy(distanceCm = 36.6f).screeningDistanceStatus()).clearlyOff())
        val centered = state.copy(distanceCm = 33f)
        val settling = checkNotNull(centered.screeningDistanceStatus())
        assertEquals(DistanceZone.SETTLING, settling.zone)
        assertNull(settling.spoken)
        assertEquals(DistanceZone.OK, centered.copy(alignmentDistanceReady = true).screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.TOO_FAR, state.copy(step = ScreeningStep.PURSUIT).screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.OK, centered.copy(step = ScreeningStep.PURSUIT).screeningDistanceStatus()?.zone)
    }

    @Test fun alignmentChecksDistanceBeforeEveryStageConfirmation() {
        val guide = ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.FIXATION,
            guidePending = true, distanceCm = 38.5f, faceDetected = true)
        assertEquals(DistanceZone.TOO_FAR, guide.screeningDistanceStatus()?.zone)
        val cover = guide.copy(step = ScreeningStep.COVER)
        assertEquals(DistanceZone.TOO_FAR, cover.screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.UNKNOWN, cover.copy(faceDetected = false).screeningDistanceStatus()?.zone)
        val far = guide.copy(step = ScreeningStep.FAR_FIXATION)
        assertEquals(DistanceZone.TOO_FAR, far.screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.TOO_FAR, far.copy(guidePending = false, farWaiting = true).screeningDistanceStatus()?.zone)
        assertEquals(40f, guide.copy(kind = ScreeningKind.PRESBYOPIA, step = ScreeningStep.NEAR_VISION).screeningDistanceStatus()?.targetCm)
    }

    @Test fun spokenConfirmationWaitsForActualReturnAndSkipsMoves() {
        val memory = SpokenMemory()
        fun prompt(s: DistanceStatus) = memory.next("请看屏幕", s, s.takeIf { it.clearlyOff() }?.spoken)
        val ok = distanceStatus(40f, true, 40f, 5f)
        val far = distanceStatus(48f, true, 40f, 5f)
        assertEquals("请看屏幕", prompt(ok))
        assertEquals(far.spoken, prompt(far))
        assertEquals("", prompt(distanceStatus(45.5f, true, 40f, 5f)))
        assertEquals(SpokenPrompts.DISTANCE_OK, prompt(distanceStatus(45f, true, 40f, 5f)))
        assertEquals("", prompt(ok))
        prompt(far)
        prompt(distanceStatus(40f, true, 40f, 5f, moving = true))
        assertEquals("", prompt(ok))
        prompt(distanceStatus(38f, true, 33f, 2.5f, alignment = true))
        assertEquals("", prompt(distanceStatus(33f, true, 33f, 2.5f, alignment = true, settling = true)))
        assertEquals(SpokenPrompts.DISTANCE_OK, prompt(distanceStatus(33f, true, 33f, 2.5f, alignment = true)))
    }

    @Test fun presbyopiaRequiresValidMeasurementAndCompletedMove() {
        val state = ScreeningState(kind = ScreeningKind.PRESBYOPIA, step = ScreeningStep.DISTANCE_CURVE,
            curveIndex = 2, distanceCm = 33f, faceDetected = true)
        assertEquals(DistanceZone.OK, state.screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.UNKNOWN, state.copy(distanceCm = 0f).screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.UNKNOWN, state.copy(faceDetected = false).screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.TOO_FAR, state.copy(distanceCm = 40f).screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.MOVE_TO, state.copy(distanceMoveToCm = 33f).screeningDistanceStatus()?.zone)
        val near = state.copy(step = ScreeningStep.NEAR_VISION, distanceCm = 40f, faceDetected = false)
        assertEquals(DistanceZone.UNKNOWN, near.copy(visionEye = VisionEye.BOTH).screeningDistanceStatus()?.zone)
        assertEquals(DistanceZone.OK, near.copy(visionEye = VisionEye.LEFT).screeningDistanceStatus()?.zone)
    }

    @Test fun spokenOnlyWhenClearlyOff() {
        assertNull(distanceStatus(42f, true, 40f, 5f).spoken)
        // 刚越过容差 0.5 cm 不反复播报
        assertFalse(distanceStatus(34.5f, true, 40f, 5f).clearlyOff())
        assertTrue(distanceStatus(30f, true, 40f, 5f).clearlyOff())
    }
}
