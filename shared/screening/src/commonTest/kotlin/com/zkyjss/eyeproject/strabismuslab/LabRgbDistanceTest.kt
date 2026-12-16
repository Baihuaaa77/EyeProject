package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.domain.DepthFromIris
import com.zkyjss.eyeproject.core.model.BoundingBox
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class LabRgbDistanceTest {
    private val engine = StrabismusLabEngine()
    private val intrinsics = LabCameraIntrinsics(fx = 1000.0, fy = 1000.0)

    private fun frame(left: Float, right: Float, leftVisible: Boolean = true, rightVisible: Boolean = true): FaceLandmarkFrame {
        fun eye(label: String, refined: Float) = EyeLandmarks(
            label, emptyList(), emptyList(), irisDiameterPx = 44f, refinedIrisDiameterPx = refined,
        )
        fun optics(visible: Boolean) = OpticalEyeMeasurement(
            null, null, 44f, 0f, 0f, null, irisVisibilityContrast = if (visible) 20f else 0f,
        )
        val face = FaceMetrics(
            BoundingBox(100f, 150f, 800f, 900f), eye("LEFT", left), eye("RIGHT", right),
            optics(leftVisible), optics(rightVisible),
        )
        return FaceLandmarkFrame(listOf(face), 1080, 1920, 0L, 1L, 30f)
    }

    @Test
    fun guidedDistanceRecoveryRetainsTheSameStageAndArchivesRejectedFrames() {
        val cfg = LabProtocolConfig(includeNear = true, includeFar = true, targetDistanceCm = 30f, reactionBufferMs = 0)
        engine.startGuidedSession(cfg, 1000L)
        engine.confirmStageReady(1000L)
        for (time in 1000L..2200L step 100) engine.onFrameWithIntrinsics(frame(55f, 55f), intrinsics, time)
        assertEquals(true, engine.live.value.recoveringDistance)
        assertEquals("距离过近，请拿远一点", engine.live.value.stageBriefingBody)
        engine.confirmStageReady(2200L)
        assertEquals(true, engine.live.value.stageWaitingConfirm)
        for (time in 2300L..3900L step 100) engine.onFrameWithIntrinsics(frame(39f, 39f), intrinsics, time)
        assertFalse(engine.live.value.stageWaitingConfirm)
        assertEquals(LabStage.NEAR_FIXATION, engine.live.value.stage)
        val report = engine.stopAndBuildReport(4000L)
        assertEquals(true, report.frames.any { !it.valid && it.rejectionReason == RETRIED_STAGE })
        assertEquals(true, report.frames.any { it.valid && it.timestampMs >= 3000L })
    }

    @Test
    fun glareRetryEscalatesAndTheDatasetEntryRemainsUnguided() {
        val cfg = LabProtocolConfig(targetDistanceCm = 30f, nearDurationSec = 1, includeCover = false, reactionBufferMs = 0)
        engine.startGuidedSession(cfg, 1000L)
        var now = 1000L
        for (message in listOf(LOWER_PHONE, CHANGE_LIGHT)) {
            engine.confirmStageReady(now)
            repeat(12) {
                engine.recordDisplayTick(now)
                engine.onFrameWithIntrinsics(frame(39f,39f), intrinsics, now)
                now += 100
            }
            assertEquals(true, engine.live.value.stageWaitingConfirm)
            assertEquals(message, engine.live.value.stageBriefingBody)
        }
        engine.startSession(cfg, now)
        engine.confirmStageReady(now)
        engine.onFrameWithIntrinsics(frame(39f,39f), intrinsics, now+1_100)
        assertEquals(LabStage.COMPLETED, engine.live.value.stage)
    }

    @Test
    fun liveAndDatasetUseRefinedSizeWithoutChangingOpticalScale() {
        val input = frame(38f, 40f)
        val raw = engine.instantDistanceCm(input, intrinsics)
        assertEquals(DepthFromIris.distanceCm(39f, 1000f), raw)
        engine.onFrameWithIntrinsics(input, intrinsics, 1000)
        assertEquals(raw, engine.live.value.distanceCm)
        assertEquals(44f, engine.live.value.leftIrisDiameterPx)
        // 右眼无可靠边缘，只回退该眼。
        assertEquals(DepthFromIris.distanceCm(41f, 1000f), engine.instantDistanceCm(frame(38f, 0f), intrinsics))
    }

    @Test
    fun coverUsesOnlyVisibleEyeAndClearsOnLoss() {
        engine.startSession(LabProtocolConfig(includeNear = false, includeCover = true), 0)
        assertEquals(LabStage.COVER_TEST, engine.live.value.stage)
        val leftCovered = frame(60f, 39f, leftVisible = false)
        val rightCovered = frame(39f, 60f, rightVisible = false)
        val expected = DepthFromIris.distanceCm(39f, 1000f)
        assertEquals(expected, engine.instantDistanceCm(leftCovered, intrinsics))
        assertEquals(expected, engine.instantDistanceCm(rightCovered, intrinsics))
        engine.onFrameWithIntrinsics(leftCovered, intrinsics, 100)
        assertEquals(expected, engine.live.value.distanceCm)
        engine.onFrameWithIntrinsics(frame(39f, 39f, false, false), intrinsics, 133)
        assertEquals(0f, engine.live.value.distanceCm)
        assertFalse(engine.live.value.distanceOk)
        engine.onFrameWithIntrinsics(frame(50f, 50f), intrinsics, 166)
        assertEquals(DepthFromIris.distanceCm(50f, 1000f), engine.live.value.distanceCm)
    }
}
