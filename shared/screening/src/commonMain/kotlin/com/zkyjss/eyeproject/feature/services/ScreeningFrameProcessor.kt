package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.*
import com.zkyjss.eyeproject.core.model.*
import com.zkyjss.eyeproject.strabismuslab.LabCameraIntrinsics
import com.zkyjss.eyeproject.strabismuslab.SymmetricObsFrame
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** 原始帧和回调在同一时钟域，扣除二者差值后与暂停过的灯光时间对齐。 */
internal fun FaceLandmarkFrame.opticalTimeMs(sessionTimeMs: Long): Long? {
    val callback = sourceElapsedRealtimeMs ?: return null
    val captured = sourceTimestampMs?.takeIf { it > 0 } ?: return null
    val delayMs = (callback - captured).takeIf { it in 0L..1_000L } ?: return null
    return sessionTimeMs - delayMs
}

/** 相机帧处理与质量门控，向病种工作流提供观测。 */
internal class ScreeningFrameProcessor(private val host: ScreeningEngine) {
    private val leftSmoother = GazeSmoother()
    private val rightSmoother = GazeSmoother()
    private val leftBlink = GazeBlinkGate()
    private val rightBlink = GazeBlinkGate()
    private val coverIris = CoverIrisScale()
    private var smoothingStep: ScreeningStep? = null


    fun processFrame(time: Long, step: ScreeningStep, frame: FaceLandmarkFrame) {
        with(host) {
            cameraFrameCount++
            lastCameraFrameMs = time
            val face = frame.faces.singleOrNull()
            val left = face?.leftEye?.toNormalized()
            val right = face?.rightEye?.toNormalized()
            val pose = face?.headPose
            val coverQuality = face != null && (pose == null || abs(pose.yawDeg) < 40f && abs(pose.pitchDeg) < 40f)
            val state = _state.value
            if (state.kind == ScreeningKind.STRABISMUS &&
                (state.step != step ||
                    (!state.guidePending && !state.farWaiting && time < stepStartMs))) return
            // 等待恢复期间手可能尚未移开，继续用可见眼测距，双眼重新可见才允许开测。
            val coverActive = state.kind == ScreeningKind.STRABISMUS && step == ScreeningStep.COVER &&
                state.step == step && !state.guidePending
            if (!coverActive) coverIris.clear()
            if (state.step == step && state.kind == ScreeningKind.PRESBYOPIA) {
                presbyopia.superviseCover(time, face, coverQuality)
            }
            val calibrationVersion = platform.cameraGeometry(frame.sourceWidth, frame.sourceHeight).version
            if (cachedFocalWidth != frame.sourceWidth || cachedGeometry?.imageHeight != frame.sourceHeight ||
                cachedCalibrationVersion != calibrationVersion) {
                distanceTracker.clear()
                alignmentDistance.clear()
                coverIris.clear()
                cachedFocalWidth = frame.sourceWidth
                cachedCalibrationVersion = calibrationVersion
                cachedGeometry = platform.cameraGeometry(frame.sourceWidth, frame.sourceHeight)
                cachedFocalPx = cachedGeometry?.focalLengthPx ?: 0f
            }
            val eyePosition = state.kind == ScreeningKind.STRABISMUS
            val testEye = if (presbyopia.needsCoverCheck(state) && !state.guidePending) state.visionEye else VisionEye.BOTH
            val pushing = state.step == ScreeningStep.PUSH_UP && !state.guidePending
            val gate = alignmentDistance.blinkGate
            val distanceBlink = gate.blinking(time, face, coverActive, testEye)
            var pushHint: String? = null
            var rejection = if (distanceBlink) "BLINK" else null
            val iris = if (distanceBlink) emptyList() else if (pushing) {
                // 只用本帧可见且睁开的眼。近处若一侧出框，另一眼仍可提供距离。
                fun usable(eye: EyeLandmarks?, contrast: Float?): EyeLandmarks? {
                    val center = eye?.irisPoints?.firstOrNull() ?: return null
                    val diameter = eye.distanceIrisDiameterPx
                    val inside = center.x >= 0f && center.x < frame.sourceWidth &&
                        center.y >= 0f && center.y < frame.sourceHeight
                    val edges = eye.refinedIrisDiameterPx > 0f && diameter / eye.irisDiameterPx in 0.90f..1.10f &&
                        center.x in diameter * 0.55f..frame.sourceWidth - diameter * 0.55f &&
                        center.y in diameter * 0.25f..frame.sourceHeight - diameter * 0.25f &&
                        cachedGeometry?.distanceCm(diameter)?.let { it in 10f..25f } == true
                    val reason = when {
                        !inside -> "OUT_OF_FRAME"
                        (BlinkDetector.ear(eye.earPoints) ?: 0f) < (if (edges) 0.14f else 0.16f) -> "LID_CLOSED"
                        !edges && (contrast == null || !contrast.isFinite() || contrast < 4f) -> "LOW_IRIS_CONTRAST"
                        else -> return eye
                    }
                    rejection = reason
                    return null
                }
                val l = usable(face?.leftEye, face?.leftOptical?.irisVisibilityContrast)
                val r = usable(face?.rightEye, face?.rightOptical?.irisVisibilityContrast)
                if (l == null && r == null) {
                    if (face == null) rejection = "NO_SINGLE_FACE"
                    else if (rejection == null) rejection = "TEST_EYE_MISSING"
                    pushHint = "请稍微拿远，正对前摄"
                } else rejection = null
                DepthFromIris.diametersPx(l, r)
            } else if (testEye != VisionEye.BOTH) {
                val eye = if (testEye == VisionEye.LEFT) face?.leftEye else face?.rightEye
                listOfNotNull(eye?.distanceIrisDiameterPx?.takeIf { it.isFinite() && it > 0f })
            } else if (coverActive) {
                coverIris.diameters(time, face, state.coverMarks.lastOrNull()?.covered)
            } else DepthFromIris.diametersPx(face?.leftEye, face?.rightEye)
            val focalPx = cachedFocalPx
            val diameterPx = if (iris.isNotEmpty()) iris.average().toFloat() else 0f
            val distance = cachedGeometry?.distanceCm(diameterPx) ?: 0f
            val smoothedDistance = when {
                eyePosition -> alignmentDistance.observe(time, distance, left != null && right != null && iris.size == 2, distanceBlink)
                state.step == ScreeningStep.PUSH_UP -> {
                    val current = _state.value
                    val tracking = current.pushStage == PushStage.APPROACH || current.presbyopiaCoverReady
                    distanceTracker.addPushFrame(time, if (tracking || current.guidePending) distance else 0f, distanceBlink)
                    if (current.pushStage == PushStage.APPROACH && distanceTracker.pushDistance(time) == null) {
                        val reason = rejection ?: if (distance !in 10f..100f) "DISTANCE_RANGE" else "REACQUIRING"
                        pushRejects[reason] = (pushRejects[reason] ?: 0) + 1
                    }
                    presbyopia.checkPushDistance(time, fromFrame = true)
                    distanceTracker.pushDistance(time) ?: distanceTracker.heldPushDistance(time) ?: 0f
                }
                distanceBlink -> distanceTracker.heldDistance(time) ?: 0f
                face != null -> {
                    if (!presbyopia.needsCoverCheck(state) || state.guidePending || _state.value.presbyopiaCoverReady) {
                        distanceTracker.add(time, distance)
                    }
                    distanceTracker.estimate(time)?.distanceCm ?: 0f
                }
                else -> 0f
            }
            val blinkPaused = eyePosition && alignmentDistance.blinkPaused
            val alignmentReady = eyePosition && alignmentDistance.ready(time)
            var dualBuffered = false
            val opticalTime = frame.opticalTimeMs(time)
            val exposureSec = frame.exposureSec ?: platform.latestExposureSec()
            if (_state.value.kind == ScreeningKind.STRABISMUS && !state.guidePending && !state.farWaiting &&
                !state.stabilityInterrupted && state.step == step && opticalTime != null && opticalTime >= stepStartMs &&
                (step == ScreeningStep.FIXATION || step == ScreeningStep.FAR_FIXATION)) {
                val targetList = if (step == ScreeningStep.FIXATION) nearSymFrames else farSymFrames
                if (StrabismusProtocol.cameraDistanceOk(smoothedDistance) && targetList.size < 450 &&
                    opticalTime > (targetList.lastOrNull()?.timeMs ?: Long.MIN_VALUE) &&
                    face != null && (face.leftOptical?.eyeRegion != null || face.rightOptical?.eyeRegion != null)) {
                    val lCenter = face.leftEye?.irisPoints?.firstOrNull()
                    val rCenter = face.rightEye?.irisPoints?.firstOrNull()
                    if (lCenter != null && rCenter != null) nasalSign = if (rCenter.x > lCenter.x) 1f else -1f
                    val lOpen = face.leftEye?.let { (BlinkDetector.ear(it.earPoints) ?: 0f) >= 0.14f } == true
                    val rOpen = face.rightEye?.let { (BlinkDetector.ear(it.earPoints) ?: 0f) >= 0.14f } == true
                    targetList += SymmetricObsFrame(
                        timeMs = opticalTime,
                        distanceCm = smoothedDistance,
                        exposureSec = exposureSec,
                        nasalSign = nasalSign,
                        imageWidth = frame.sourceWidth,
                        imageHeight = frame.sourceHeight,
                        leftIrisX = lCenter?.x,
                        leftIrisY = lCenter?.y,
                        leftIrisDiameterPx = face.leftEye?.irisDiameterPx,
                        leftPatch = face.leftOptical?.eyeRegion,
                        leftOpen = lOpen,
                        rightIrisX = rCenter?.x,
                        rightIrisY = rCenter?.y,
                        rightIrisDiameterPx = face.rightEye?.irisDiameterPx,
                        rightPatch = face.rightOptical?.eyeRegion,
                        rightOpen = rOpen,
                    )
                    dualBuffered = true
                }
            }
            val coding = reflectionCoding(step, time)
            if (coding && !distanceBlink) reflectionCode.observe(step, time, face)
            val opticalState = _state.value
            val applyCode = !distanceBlink && !coding && opticalState.step == step && !opticalState.guidePending &&
                !opticalState.farWaiting && !opticalState.stabilityInterrupted && time >= stepStartMs
            val rawLeft = if (applyCode) reflectionCode.measure(step, time, face?.leftEye, face?.leftOptical, true) else face?.leftOptical
            val rawRight = if (applyCode) reflectionCode.measure(step, time, face?.rightEye, face?.rightOptical, false) else face?.rightOptical
            val near = if (step == ScreeningStep.COVER && applyCode) readyNearReference() else null
            val coverSlot = if (near != null && opticalTime != null)
                codedCover.position(opticalTime, near.lagMs, exposureSec) else null
            fun track(eye: EyeLandmarks?, raw: OpticalEyeMeasurement?, isLeft: Boolean): OpticalEyeMeasurement? {
                if (distanceBlink || near == null || raw == null) return raw
                val tracker = if (isLeft) leftCoverTrack else rightCoverTrack
                val center = eye?.irisPoints?.firstOrNull()
                if (center == null || (raw.irisVisibilityContrast ?: 0f) < 8f ||
                    (BlinkDetector.ear(eye.earPoints) ?: 0f) < .16f) {
                    tracker.clear()
                    return raw.copy(cornealReflex = null, reflexConfidence = null, reflexContrast = 0f,
                        rejectionReason = "眼区不可见")
                }
                val lamp = if (isLeft) near.left else near.right
                val spot = coverSlot?.let { slot ->
                    val reference = tracker.reference(center, raw.irisDiameterPx, lamp, slot)
                    tracker.select(time, reference, raw.irisDiameterPx, lamp.glint1RelX, lamp.glint1RelY,
                        raw.reflexCandidates)
                }
                return raw.copy(cornealReflex = spot?.point, reflexConfidence = spot?.quality,
                    reflexContrast = spot?.contrast ?: 0f, reflexCodeMatched = false,
                    rejectionReason = if (spot == null) "反光不连续" else null)
            }
            val leftOptical = track(face?.leftEye, rawLeft, true)
            val rightOptical = track(face?.rightEye, rawRight, false)
            fun opticalQuality(eye: com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement?): String =
                eye?.let {
                    "虹膜 ${decimalString(it.irisDiameterPx.toDouble(), 1)} px；瞳孔对比 ${decimalString(it.pupilContrast.toDouble(), 0)}；反光对比 ${decimalString(it.reflexContrast.toDouble(), 0)}"
                } ?: "眼区像素不可用"
            val opticalReady = leftOptical?.usable == true && rightOptical?.usable == true
            val pitchLimit = if (step == ScreeningStep.FAR_FIXATION) 30f else 25f
            val poseStable = pose != null && abs(pose.yawDeg) <= 25f &&
                abs(pose.pitchDeg) <= pitchLimit && abs(pose.rollDeg) <= 20f
            val opticalStatus = when {
                face == null -> "等待人脸"
                pose == null -> "头姿不可用"
                leftOptical?.usable != true -> "左眼：${leftOptical?.rejectionReason ?: "眼区不可用"}"
                rightOptical?.usable != true -> "右眼：${rightOptical?.rejectionReason ?: "眼区不可用"}"
                !poseStable -> "头姿偏转过大"
                else -> "双眼光学测量可用"
            }
            if (_state.value.kind == ScreeningKind.STRABISMUS && opticalStatus != "双眼光学测量可用") {
                // 两只眼分别计数：原先只记先失败的左眼，右眼是否可用无从得知
                val reasons = buildList {
                    if (face == null || pose == null || !poseStable) add(opticalStatus)
                    else {
                        if (leftOptical?.usable != true) add("左眼：${leftOptical?.rejectionReason ?: "眼区不可用"}")
                        if (rightOptical?.usable != true) add("右眼：${rightOptical?.rejectionReason ?: "眼区不可用"}")
                    }
                }
                reasons.forEach { opticalRejectionCounts[it] = (opticalRejectionCounts[it] ?: 0) + 1 }
            }
            if (_state.value.kind == ScreeningKind.STRABISMUS)
                opticalIrisReferenceFrames += listOfNotNull(leftOptical, rightOptical).count { it.usable && it.referenceFromIris }
            if (_state.value.kind == ScreeningKind.STRABISMUS && opticalContrasts.size < 20_000) {
                listOfNotNull(leftOptical, rightOptical).forEach {
                    opticalContrasts += it.pupilContrast; opticalIrisPx += it.irisDiameterPx
                }
            }
            val trackingStatus = when {
                face == null -> "相机已工作，未识别人脸"
                left == null || right == null -> "相机已工作，双眼关键点不完整"
                focalPx <= 0f -> "已识别双眼，但前置相机焦距参数不可用"
                smoothedDistance <= 0f -> "已识别双眼，但虹膜测距失败"
                else -> "双眼跟踪与测距正常"
            }
            if (headStep != step) {
                headStep = step
                faceCenterBaseline = null
            }
            val center = face?.faceBox?.let { ((it.left + it.right) / 2f) to ((it.top + it.bottom) / 2f) }
            if (faceCenterBaseline == null && center != null) faceCenterBaseline = center
            val baseline = faceCenterBaseline
            val headStable = center != null && baseline != null &&
                abs(center.first - baseline.first) <= frame.sourceWidth * 0.08f &&
                abs(center.second - baseline.second) <= frame.sourceHeight * 0.08f
            val distanceInRange = !eyePosition || StrabismusProtocol.cameraDistanceOk(smoothedDistance)
            val before = _state.value
            if (!blinkPaused && before.kind == ScreeningKind.STRABISMUS && before.step == step && !before.guidePending && !before.farWaiting &&
                step in setOf(ScreeningStep.FIXATION,ScreeningStep.FAR_FIXATION,ScreeningStep.COVER,ScreeningStep.PURSUIT)) {
                if (stabilityStep != step) {
                    stabilityStep = step; stability.clear()
                    stabilityCounts = ScreeningEngine.StabilityCounts(totalFrames,validFrames,qualityEligibleFrames,qualityEligibleValidFrames,opticalValidFrames)
                }
                val knownCovered = if (step == ScreeningStep.COVER && !before.stabilityInterrupted) before.coverMarks.lastOrNull()?.covered else null
                val positions = listOf(Triple(face?.leftEye,face?.leftOptical,VisionEye.LEFT),Triple(face?.rightEye,face?.rightOptical,VisionEye.RIGHT))
                    .mapNotNull { (eye,optical,which) ->
                        val visibleEye = eye ?: return@mapNotNull null
                        if ((which == knownCovered && optical?.irisVisibilityContrast == null) || (BlinkDetector.ear(visibleEye.earPoints) ?: 0f)<0.16f ||
                            ((!before.stabilityInterrupted || step == ScreeningStep.COVER) &&
                                optical?.irisVisibilityContrast?.let { it < 8f } == true)) null
                        else eyeFramePosition(visibleEye,frame.sourceWidth,frame.sourceHeight)
                    }
                if (alignmentDistance.resumedAfterMs > 0) stability.excludeBlink(alignmentDistance.resumedAfterMs)
                val stabilityReading = stability.observe(time, step, positions, smoothedDistance,
                    poseStable && (if (before.stabilityInterrupted) positions.size == 2 else headStable),
                    before.stabilityInterrupted)
                if (before.stabilityInterrupted) {
                    val ready = stabilityReading.ready && alignmentReady && positions.size == 2
                    val message = when {
                        !distanceInRange -> AlignmentGuidance.distance(smoothedDistance)
                        positions.size != 2 -> AlignmentGuidance.CAMERA
                        !poseStable -> "请正对手机"
                        else -> AlignmentGuidance.distance(smoothedDistance)
                    }
                    if (step == ScreeningStep.COVER && positions.size == 2 && distanceInRange)
                        coverDetector.observe(time, face, coverQuality, true)
                    _state.update { it.copy(stabilityReady = ready, stabilityReason = message,
                        instruction = message, distanceCm = smoothedDistance, alignmentDistanceReady = alignmentReady,
                        faceDetected = left != null && right != null, headPose = pose,
                        faceCenterX = center?.first?.let { x -> x / frame.sourceWidth.coerceAtLeast(1) },
                        faceCenterY = center?.second?.let { y -> y / frame.sourceHeight.coerceAtLeast(1) }) }
                    if (ready) restartStableStage()
                    return
                }
                // 短暂越界只丢弃对应帧。持续偏离时保留已完成的其他环节。
                if (!distanceInRange && stabilityReading.reason != null) {
                    interruptStability(stabilityReading.reason,time,smoothedDistance)
                    return
                } else if (stabilityReading.reason != before.stabilityReason) {
                    _state.update { it.copy(stabilityReason = stabilityReading.reason) }
                }
            }
            val valid = smoothedDistance in 10f..100f &&
                !_state.value.stabilityInterrupted && distanceInRange &&
                (_state.value.kind != ScreeningKind.PRESBYOPIA || (left != null || right != null)) &&
                (_state.value.kind != ScreeningKind.STRABISMUS ||
                    ((if (step == ScreeningStep.COVER) left != null || right != null else left != null && right != null) &&
                        poseStable))
            if (state.kind == ScreeningKind.STRABISMUS && step == _state.value.step &&
                !_state.value.guidePending && !_state.value.stabilityInterrupted)
                observeCover(time, face, coverQuality && distanceInRange, step)
            val rendered = renderedTargets.lastOrNull { it.timeMs <= time && it.step == step }
            val covered = if (step == ScreeningStep.COVER) {
                if (coverDetector.hasObservation) coverDetector.coveredEye else _state.value.coverMarks.lastOrNull()?.covered
            } else null
            if (smoothingStep != step) {
                leftSmoother.clear(); rightSmoother.clear()
                leftBlink.clear(); rightBlink.clear(); smoothingStep = step
            }
            fun ear(eye: EyeLandmarks?, which: VisionEye) =
                eye?.takeUnless { covered == which }?.let { BlinkDetector.ear(it.earPoints) }
            val leftEar = ear(face?.leftEye, VisionEye.LEFT)
            val rightEar = ear(face?.rightEye, VisionEye.RIGHT)
            val leftBlinking = leftBlink.isBlinking(time,leftEar)
            val rightBlinking = rightBlink.isBlinking(time,rightEar)
            val gazeLeft = left?.takeIf { !leftBlinking && leftEar != null }?.let { GazePoint(it.first,it.second) }
            val gazeRight = right?.takeIf { !rightBlinking && rightEar != null }?.let { GazePoint(it.first,it.second) }
            if (leftBlinking) leftSmoother.heldDuringBlink(time)
            if (rightBlinking) rightSmoother.heldDuringBlink(time)
            // 追踪用相对眼动的时序信号，映光偏移单独从当前帧测量。
            val smoothLeft = if (leftBlinking) null else leftSmoother.update(time,gazeLeft)
            val smoothRight = if (rightBlinking) null else rightSmoother.update(time,gazeRight)
            if (_state.value.kind == ScreeningKind.STRABISMUS) diagnostics.frame(frame,
                _state.value.copy(distanceCm = smoothedDistance), valid, opticalReady,
                coding, time, gazeLeft, gazeRight, leftOptical, rightOptical, leftBlinking, rightBlinking, exposureSec,
                stageStartMs = stepStartMs.takeIf { !state.guidePending && !state.farWaiting && step == state.step },
                focalLengthPx = focalPx, dualBuffered = dualBuffered, distanceIrisDiameterPx = diameterPx,
                distanceScale = cachedGeometry?.distanceScale ?: 1f, blinkPaused = blinkPaused)
            if (blinkPaused) return
            if (!coding && !_state.value.stabilityInterrupted && !_state.value.guidePending && !_state.value.farWaiting && step == _state.value.step && time >= stepStartMs && step != ScreeningStep.PROFILE && step != ScreeningStep.ENVIRONMENT && step != ScreeningStep.RESULT) {
                totalFrames++
                // 看远与追踪单独评估，两者的帧率分别于各自证据中反映。
                val eligible = step != ScreeningStep.FAR_FIXATION && step != ScreeningStep.PURSUIT && (step != ScreeningStep.COVER ||
                    _state.value.coverMarks.lastOrNull()?.label?.let { it.startsWith("移开") || it.startsWith("完全") } == true)
                if (eligible) qualityEligibleFrames++
                if (valid) {
                    validFrames++
                    if (eligible) qualityEligibleValidFrames++
                    if (_state.value.kind == ScreeningKind.STRABISMUS && opticalReady) opticalValidFrames++
                    val elapsed = (time - stepStartMs) / 1000f
                    val pursuit = if (step == ScreeningStep.PURSUIT) StrabismusProtocol.pursuitTarget(elapsed) else null
                    val target = pursuit?.let { it.first to it.second } ?: (0f to 0f)
                    val leftCenter = face?.leftEye?.irisPoints?.firstOrNull()?.x
                    val rightCenter = face?.rightEye?.irisPoints?.firstOrNull()?.x
                    if (leftCenter != null && rightCenter != null) nasalSign = if (rightCenter > leftCenter) 1f else -1f
                    // 鼻侧轴左右相反。解除遮盖要多帧确认，按当前眼区像素和眼睑开度判断可见性。
                    fun aligned(offset: GazePoint?, isLeft: Boolean): GazePoint? {
                        if (offset == null || near == null || coverSlot != 2) return offset
                        val lamp = if (isLeft) near.left else near.right
                        return GazePoint(offset.x - ((lamp.glint2RelX-lamp.glint1RelX)*.5).toFloat(),
                            offset.y - ((lamp.glint2RelY-lamp.glint1RelY)*.5).toFloat())
                    }
                    val leftOffset = aligned(reflectionOffset(face?.leftEye, leftOptical, step, leftBlinking), true)
                    val rightOffset = aligned(reflectionOffset(face?.rightEye, rightOptical, step, rightBlinking), false)
                    if (step == ScreeningStep.COVER && opticalTime != null && face != null && distanceInRange) {
                        val intr = LabCameraIntrinsics(focalPx.toDouble(),focalPx.toDouble(),
                            frame.sourceWidth * .5,frame.sourceHeight * .5)
                        // 只用实测候选。验码不接收当前灯位、移位后的轨迹或尚未通过验证的看近参考。
                        val blindLeft = codedCover.independentSpot(time,true,face.leftEye,rawLeft,near?.left)
                        val blindRight = codedCover.independentSpot(time,false,face.rightEye,rawRight,near?.right)
                        if (reflectionOffset(face.leftEye, blindLeft, step, leftBlinking) != null)
                            codedCover.observe(time,opticalTime,true,face.leftEye,blindLeft,intr,nasalSign.toDouble(),pose?.rollDeg)
                        if (reflectionOffset(face.rightEye, blindRight, step, rightBlinking) != null)
                            codedCover.observe(time,opticalTime,false,face.rightEye,blindRight,intr,nasalSign.toDouble(),pose?.rollDeg)
                    }
                    val leftNasal = leftOffset?.x?.times(nasalSign)
                    val rightNasal = rightOffset?.x?.times(-nasalSign)
                    val leftVertical = leftOffset?.y
                    val rightVertical = rightOffset?.y
                    if (_state.value.kind == ScreeningKind.STRABISMUS && (left != null || right != null)) {
                        samples.add(EyeMotionSample(time, step, smoothLeft?.x?.times(nasalSign) ?: Float.NaN, smoothLeft?.y ?: Float.NaN,
                            smoothRight?.x?.times(nasalSign) ?: Float.NaN, smoothRight?.y ?: Float.NaN,
                            smoothedDistance, target.first, target.second,
                            if (opticalReady) leftOptical?.horizontalIrisUnits else null,
                            if (opticalReady) leftOptical?.verticalIrisUnits else null,
                            if (opticalReady) rightOptical?.horizontalIrisUnits else null,
                            if (opticalReady) rightOptical?.verticalIrisUnits else null,
                            pose?.yawDeg, pose?.pitchDeg, pose?.rollDeg,
                            leftOptical?.pupilCenter?.x, leftOptical?.pupilCenter?.y,
                            leftOptical?.cornealReflex?.x, leftOptical?.cornealReflex?.y,
                            rightOptical?.pupilCenter?.x, rightOptical?.pupilCenter?.y,
                            rightOptical?.cornealReflex?.x, rightOptical?.cornealReflex?.y,
                            leftNasal, rightNasal, leftVertical, rightVertical, pursuit?.third ?: -1,
                            rendered?.point?.x, rendered?.point?.y,
                            reflectionCodeMatched = leftOffset != null && rightOffset != null &&
                                leftOptical?.reflexCodeMatched == true && rightOptical?.reflexCodeMatched == true))
                    }
                }
                if (_state.value.kind == ScreeningKind.STRABISMUS &&
                    step == ScreeningStep.PURSUIT) {
                    if (time - lastGazeFrameMs > 500L) gazeBadSinceMs = null
                    lastGazeFrameMs = time
                    if (time - lastPursuitCheckMs >= 500L) {
                        lastPursuitCheckMs = time
                        pursuitFollowing = PursuitMotionCheck.follows(samples.filter { it.timeMs >= time - 4_000L }, segment =
                            StrabismusProtocol.pursuitTarget((time - stepStartMs) / 1000f).third)
                    }
                    val offTarget = pursuitFollowing == false
                    if (offTarget) {
                        if (gazeBadSinceMs == null) gazeBadSinceMs = time
                    } else gazeBadSinceMs = null
                    val gazeWarning = when {
                        offTarget && gazeBadSinceMs?.let { time - it >= 2_500L } == true ->
                            "尚未检测到跟随，请用眼睛跟着圆点移动"
                        else -> null
                    }
                    _state.update { it.copy(gazeWarning = gazeWarning) }
                }
            }
            if (time - lastUiFrameMs >= DistanceGuide.REFRESH_MS || alignmentReady != _state.value.alignmentDistanceReady) {
                lastUiFrameMs = time
                val normCenterX = center?.first?.takeIf { frame.sourceWidth > 0 }?.let { (it / frame.sourceWidth).coerceIn(0f, 1f) }
                val normCenterY = center?.second?.takeIf { frame.sourceHeight > 0 }?.let { (it / frame.sourceHeight).coerceIn(0f, 1f) }
                val leftVis = face?.leftEye?.let { (BlinkDetector.ear(it.earPoints) ?: 0f) >= 0.14f } == true
                val rightVis = face?.rightEye?.let { (BlinkDetector.ear(it.earPoints) ?: 0f) >= 0.14f } == true
                _state.update { it.copy(faceDetected = left != null && right != null, distanceCm = smoothedDistance,
                    alignmentDistanceReady = alignmentReady,
                    guideReferenceWidth = DistanceGuide.referenceWidth(cachedGeometry),
                    pushAlignmentHint = pushHint,
                    faceCenterX = normCenterX, faceCenterY = normCenterY,
                    leftEyeVisible = leftVis, rightEyeVisible = rightVis,
                    frameCount = totalFrames, acceptedFrames = validFrames, cameraFrames = cameraFrameCount,
                    cameraSourceWidth = frame.sourceWidth,cameraSourceHeight = frame.sourceHeight,analysisFps = frame.fps,
                    cameraBrightness = frame.imageBrightness, trackingStatus = trackingStatus,
                    opticalStatus = opticalStatus, opticalValidFrames = opticalValidFrames,
                    opticalRejectionCounts = opticalRejectionCounts.toMap(),
                    leftOpticalQuality = opticalQuality(leftOptical),
                    rightOpticalQuality = opticalQuality(rightOptical),
                    leftOpticalX = if (opticalReady && poseStable) leftOptical?.horizontalIrisUnits else null,
                    leftOpticalY = if (opticalReady && poseStable) leftOptical?.verticalIrisUnits else null,
                    rightOpticalX = if (opticalReady && poseStable) rightOptical?.horizontalIrisUnits else null,
                    rightOpticalY = if (opticalReady && poseStable) rightOptical?.verticalIrisUnits else null,
                    headPose = pose,
                    warning = if (it.warning?.startsWith("未收到相机") == true ||
                        it.warning?.startsWith("相机数据已中断") == true ||
                        it.warning?.startsWith("相机错误") == true) null else it.warning,
                ) }
            }
            trackDistanceMove(smoothedDistance)
            val st = _state.value
            // 近视力、多距离与远近切换：容差内距离浮动时视标随实测距离实时缩放，保持视角不变；超出容差提醒回到目标距离。
            // 移近法（PUSH_UP）按方法要求保持视标物理尺寸不变，不在此列。
            if (st.trialVisible && smoothedDistance > 0f &&
                (step == ScreeningStep.NEAR_VISION || step == ScreeningStep.DISTANCE_CURVE || step == ScreeningStep.FLIPPER)) {
                trialTargetCm(st)?.let { target ->
                    if (abs(smoothedDistance - target) <= nearDistanceToleranceCm) {
                        val size = OptotypeGeometry.calculate(platform.display, st.visionLevel, smoothedDistance)
                        if (size.displayable && st.trialOptotypePx > 0f && abs(size.sizePx - st.trialOptotypePx) / st.trialOptotypePx > RESIZE_STEP)
                            _state.update { it.copy(trialOptotypePx = size.sizePx) }
                    }
                }
            }
            // 停稳后视标自动出现：免去点按「显示视标」带动手机
            if ((step == ScreeningStep.FLIPPER && st.secondsLeft > 0 || step == ScreeningStep.DISTANCE_CURVE ||
                    step == ScreeningStep.NEAR_VISION && !st.nearAwaitingEyeReady) &&
                !st.guidePending && !st.trialVisible) {
                trialTargetCm(st)?.let { target -> if (distanceStable(target, nearDistanceToleranceCm)) showTrial() }
            }
            if (step == ScreeningStep.PUSH_UP && st.pushStage == PushStage.APPROACH &&
                distanceTracker.heldPushDistance(time) == null) {
                if (questionStartMs == 0L && st.trialVisible) questionStartMs = time
                if (lastUiFrameMs == time && st.pushDistanceReady) _state.update { it.copy(pushSpeedCmPerSec = recentApproachSpeed(time)) }
                val traceSec = (time - pushTraceStartMs) / 1000f
                if (smoothedDistance > 0f && (pushTrace.isEmpty() || traceSec - pushTrace.last().first >= 0.1f) && pushTrace.size < 1_200)
                    pushTrace += traceSec to smoothedDistance
                if (st.pushDistanceReady && distanceTracker.belowPushMinimum(time) &&
                    questionStartMs > 0 && time - questionStartMs >= 1_000L) {
                    presbyopia.markPushStillClear(time)
                }

            }
        }
    }

    fun EyeLandmarks.toNormalized(): Pair<Float, Float>? {
        with(host) {
            val iris = irisPoints.firstOrNull() ?: return null
            val a = earPoints.getOrNull(0) ?: return null
            val b = earPoints.getOrNull(3) ?: return null
            val width = hypot(b.x - a.x, b.y - a.y)
            if (width < 2f) return null
            // 投影到每眼的眼角坐标轴，抵消图像平移、缩放和轻微手机滚转。
            val direction = if (b.x >= a.x) 1f else -1f
            val ux = direction * (b.x - a.x) / width
            val uy = direction * (b.y - a.y) / width
            val dx = (iris.x - (a.x + b.x) / 2f) / width
            val dy = (iris.y - (a.y + b.y) / 2f) / width
            return (dx * ux + dy * uy) to (dy * ux - dx * uy)
        }
    }
}

/** 以当前帧的虹膜中心为原点，直径作尺度，保留光码或连续像素跟踪找到的真实反光。 */
internal fun reflectionOffset(
    eye: EyeLandmarks?, optical: OpticalEyeMeasurement?, step: ScreeningStep, blinking: Boolean,
): GazePoint? {
    val iris = eye?.irisPoints?.firstOrNull() ?: return null
    val glint = optical?.cornealReflex ?: return null
    val diameter = optical.irisDiameterPx
    if (blinking || optical.rejectionReason != null || !diameter.isFinite() || diameter <= 0f ||
        (BlinkDetector.ear(eye.earPoints) ?: 0f) < 0.16f ||
        (step == ScreeningStep.COVER && (optical.irisVisibilityContrast ?: 0f) < 8f)) return null
    val x = (glint.x - iris.x) / diameter
    val y = (glint.y - iris.y) / diameter
    return if (x.isFinite() && y.isFinite()) GazePoint(x, y) else null
}
