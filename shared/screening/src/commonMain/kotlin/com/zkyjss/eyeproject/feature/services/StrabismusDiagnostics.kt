package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.model.*
import kotlin.math.abs

/** 不改变判定的逐帧审计：失败帧也保留，眼区为未镜像原像素，目标用全屏坐标，眼动用各眼局部坐标。 */
internal class StrabismusDiagnostics(private val platform: ScreeningPlatform) {
    var sessionId: String? = null
        private set
    private var active = false
    private data class PresentedTarget(val step: ScreeningStep, val time: Long, val point: GazePoint)
    private val targets = ArrayDeque<PresentedTarget>()
    fun reportTarget(step: ScreeningStep, x: Float, y: Float, time: Long) {
        if (!active) return
        targets.addLast(PresentedTarget(step, time, GazePoint(x / platform.display.widthPixels, y / platform.display.heightPixels)))
        while (targets.size > 256) targets.removeFirst()
    }
    private data class PresentedLight(val step: ScreeningStep, val time: Long, val chip: Int, val on: Boolean, val slot: Int?)
    private val lights = ArrayDeque<PresentedLight>()
    fun reportLight(step: ScreeningStep, timeMs: Long, chip: Int, on: Boolean, slot: Int? = null) {
        if (!active || lights.lastOrNull()?.let { it.step == step && it.chip == chip && it.slot == slot && it.on == on } == true) return
        lights.addLast(PresentedLight(step, timeMs, chip, on, slot))
        while (lights.size > 256) lights.removeFirst()
        // 摄像头可能跳过完整的码元，回放时不能仅靠邻近视频帧推测实际灯光回调。
        if (slot != null) emit(RecordObject().apply {
            put("event", "light"); put("phase", step.name); put("lightRenderTimeMs", timeMs)
            put("lightChip", chip); put("lightSlot", slot)
        })
    }
    private var serial = 0
    private val reasons = mutableMapOf<String, Int>()
    private val phases = mutableMapOf<String, Int>()

    fun start() {
        if (active) return
        sessionId = "strabismus_${platform.epochMs()}_${serial++}"
        active = true; reasons.clear(); phases.clear(); lights.clear(); targets.clear()
        emit(RecordObject().apply {
            put("event", "start"); put("createdAtMs", platform.epochMs()); put("version", 3)
            put("displayWidth", platform.display.widthPixels); put("displayHeight", platform.display.heightPixels)
        })
    }

    fun frame(frame: FaceLandmarkFrame, state: ScreeningState, valid: Boolean, opticalReady: Boolean,
              coding: Boolean, sessionTime: Long,
              inputLeft: GazePoint? = null, inputRight: GazePoint? = null,
              leftMeasurement: OpticalEyeMeasurement? = frame.faces.singleOrNull()?.leftOptical,
              rightMeasurement: OpticalEyeMeasurement? = frame.faces.singleOrNull()?.rightOptical,
              leftBlinking: Boolean = false, rightBlinking: Boolean = false,
              effectiveExposureSec: Double = frame.exposureSec ?: platform.latestExposureSec(),
              stageStartMs: Long? = null, focalLengthPx: Float? = null, dualBuffered: Boolean = false,
              distanceIrisDiameterPx: Float? = null, distanceScale: Float = 1f, blinkPaused: Boolean = false) {
        if (!active || state.kind != ScreeningKind.STRABISMUS) return
        val opticalTime = frame.opticalTimeMs(sessionTime)
        val displayedAt = opticalTime ?: sessionTime
        val presented = targets.lastOrNull { it.step == state.step && it.time <= displayedAt }
        val actualTarget = presented?.point
        val face = frame.faces.singleOrNull()
        val pose = face?.headPose
        val rejected = buildList {
            if (face == null) add("未检测到单张人脸")
            if (face?.leftEye == null || face.rightEye == null) add("双眼关键点不完整")
            if (blinkPaused) add("眨眼，暂停测距")
            else if (!state.guidePending && !state.farWaiting && !StrabismusProtocol.cameraDistanceOk(state.distanceCm)) {
                val phase = when (state.step) {
                    ScreeningStep.FIXATION -> "看近"
                    ScreeningStep.FAR_FIXATION -> "看远"
                    ScreeningStep.COVER -> "遮盖"
                    ScreeningStep.PURSUIT -> "追踪"
                    else -> ""
                }
                add("${phase}手机距离超出 ${StrabismusProtocol.DISTANCE_CM.toInt()}±${StrabismusProtocol.DISTANCE_TOLERANCE_CM} 厘米")
            }
            if (pose == null) add("头姿不可用")
            if (pose != null && (abs(pose.yawDeg) > 25f || abs(pose.pitchDeg) > (if (state.step == ScreeningStep.FAR_FIXATION) 30f else 25f) || abs(pose.rollDeg) > 20f)) add("头姿偏离")
            if ((state.step == ScreeningStep.FIXATION || state.step == ScreeningStep.FAR_FIXATION) &&
                !state.farWaiting && !state.guidePending) {
                if (opticalTime == null) add("相机源帧时间不可用，跳过双灯解码")
            }
            if (!valid) add("采样质量门控未通过")
            if (inputLeft == null && inputRight == null) add("无可用的睁眼虹膜位置")
            if (actualTarget == null) add("目标绘制位置缺失")
            if (state.guidePending) add("方法演示中，不采样")
            if (state.stabilityInterrupted) add("稳定性中断")
            if (state.farWaiting) add("等待看远开始")
            if (coding) add("起始光码段，不计正式映光")
            if (!opticalReady) add("双眼映光不完整")
        }
        rejected.forEach { reasons[it] = (reasons[it] ?: 0) + 1 }
        phases[state.step.name] = (phases[state.step.name] ?: 0) + 1
        emit(RecordObject().apply {
            put("event", "frame"); put("captureTimeMs", frame.sourceElapsedRealtimeMs ?: frame.analysisElapsedRealtimeMs ?: sessionTime)
            // captureTimeMs 沿用旧版录像配对键。opticalTimeMs 与灯光回调都已扣除暂停。
            put("callbackTimeMs", frame.sourceElapsedRealtimeMs)
            put("sourceTimestampMs", frame.sourceTimestampMs); put("opticalTimeMs", opticalTime)
            put("exposureSec", frame.exposureSec); put("effectiveExposureSec", effectiveExposureSec)
            if (state.step == ScreeningStep.FIXATION || state.step == ScreeningStep.FAR_FIXATION) {
                // 同一段可能重试。记录真实分段与接收情况，避免回放时用首个亮灯时刻猜起点。
                put("stageStartMs", stageStartMs)
                put("dualBuffered", dualBuffered)
            }
            put("inputLeft", point(inputLeft)); put("inputRight", point(inputRight))
            put("sessionTimeMs", sessionTime); put("phase", state.step.name)
            put("imageWidth", frame.sourceWidth); put("imageHeight", frame.sourceHeight)
            put("displayWidth", platform.display.widthPixels); put("displayHeight", platform.display.heightPixels)
            put("targetRenderTimeMs", presented?.time)
            val light = lights.lastOrNull { it.step == state.step && it.time <= displayedAt }
            put("lightRenderTimeMs", light?.time)
            put("lightChip", light?.chip)
            put("lightSlot", light?.slot)
            put("targetVisible", actualTarget != null && !state.guidePending &&
                (state.step !in setOf(ScreeningStep.FIXATION, ScreeningStep.COVER, ScreeningStep.FAR_FIXATION) || light?.on == true))
            put("targetColor", if (state.step in setOf(ScreeningStep.FIXATION, ScreeningStep.COVER, ScreeningStep.FAR_FIXATION)) "white" else "orange")
            put("target", point(actualTarget))
            put("guidePending", state.guidePending)
            put("leftBlinking", leftBlinking); put("rightBlinking", rightBlinking)
            put("valid", valid); put("opticalReady", opticalReady); put("coding", coding)
            put("focalLengthPx", focalLengthPx); put("distanceScale", distanceScale)
            put("distanceIrisDiameterPx", distanceIrisDiameterPx?.takeIf { it > 0f })
            if (blinkPaused) put("distanceBlinkPaused", true)
            put("distanceCm", state.distanceCm); put("fps", frame.fps)
            put("warning", state.gazeWarning ?: state.warning ?: state.stabilityReason)
            put("reasons", RecordArray(rejected)); put("left", eye(face?.leftEye, leftMeasurement))
            put("right", eye(face?.rightEye, rightMeasurement))
            if (state.step == ScreeningStep.COVER && !state.guidePending) {
                // 录像帧率低于在线分析帧率。保存原始候选，后续可逐帧重放选点与丢点。
                fun peaks(optical: OpticalEyeMeasurement?) = RecordArray(optical?.reflexCandidates.orEmpty().map {
                    RecordArray(listOf(it.point.x, it.point.y, it.contrast, it.brightness, it.quality,
                        it.snr, it.diameterPx, it.shapeScore))
                })
                put("leftPeaks", peaks(face?.leftOptical))
                put("rightPeaks", peaks(face?.rightOptical))
            }
            put("coverCount", state.coverMarks.size); put("coverHolding", state.coverHolding)
            put("headYaw", pose?.yawDeg); put("headPitch", pose?.pitchDeg); put("headRoll", pose?.rollDeg)
        })
    }

    fun finish(reason: String) {
        if (!active) return
        emit(RecordObject().apply {
            put("event", "end"); put("reason", reason); put("endedAtMs", platform.epochMs())
            put("rejectionCounts", RecordObject(reasons)); put("phaseFrames", RecordObject(phases))
        })
        active = false
    }

    private fun emit(data: RecordObject) {
        data.put("sessionId", sessionId)
        // 诊断存储失败不得中断采集或改变疾病结论；平台保存自己的错误状态供回看。
        runCatching { platform.diagnosticEvent(data.toString()) }
    }
    private fun point(p: GazePoint?) = p?.let { RecordArray(listOf(it.x, it.y)) }
    private fun eye(eye: EyeLandmarks?, optical: OpticalEyeMeasurement?) = RecordObject().apply {
        put("lid", RecordArray(eye?.earPoints.orEmpty().map { RecordArray(listOf(it.x, it.y)) }))
        put("iris", RecordArray(eye?.irisPoints.orEmpty().map { RecordArray(listOf(it.x, it.y)) }))
        put("refinedIrisCenterX", eye?.refinedIrisCenterX)
        put("calibrationIrisDiameterPx", eye?.calibrationIrisDiameterPx?.takeIf { it > 0f })
        put("refinedIrisDiameterPx", eye?.refinedIrisDiameterPx?.takeIf { it > 0f })
        put("irisDiameter", eye?.irisDiameterPx); put("pupil", optical?.pupilCenter?.let { RecordArray(listOf(it.x, it.y)) })
        put("glint", optical?.cornealReflex?.let { RecordArray(listOf(it.x, it.y)) })
        put("glintConfidence", optical?.reflexConfidence); put("glintCodeMatched", optical?.reflexCodeMatched)
        put("usable", optical?.usable == true); put("rejection", optical?.rejectionReason ?: if (optical?.usable == true) "检测通过" else "无光学观测")
        put("pupilContrast", optical?.pupilContrast); put("glintContrast", optical?.reflexContrast)
        put("visibility", optical?.irisVisibilityContrast); put("referenceFromIris", optical?.referenceFromIris)
    }
}
