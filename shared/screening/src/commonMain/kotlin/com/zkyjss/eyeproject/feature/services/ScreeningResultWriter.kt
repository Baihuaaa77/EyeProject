package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.*
import com.zkyjss.eyeproject.core.model.*
import com.zkyjss.eyeproject.strabismuslab.*
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** 冻结结果快照并在应用级作用域完成持久化。 */
internal class ScreeningResultWriter(private val host: ScreeningEngine) {
    fun finish(rawNear: SymmetricStageAnalysis?, rawFar: SymmetricStageAnalysis?) {
        with(host) {
            timer?.cancel()
            platform.setExposureLocked(false)
            val s = _state.value
            val cover = if (s.kind == ScreeningKind.STRABISMUS) {
                val holds = s.coverMarks.zipWithNext().mapNotNull { (on,off) ->
                    if (on.source != "CAMERA" || off.source != "CAMERA" || on.covered == null ||
                        off.uncovered != on.covered) null
                    else MonoHold(on.covered == VisionEye.RIGHT,on.timeMs,off.timeMs)
                }
                codedCover.finish(holds)
            } else null
            val nearSym = rawNear?.calibrate(cover?.zero)
            val farSym = rawFar?.calibrate(cover?.zero)
            val assessment = if (s.kind == ScreeningKind.PRESBYOPIA) ScreeningAssessmentModel.presbyopia(s)
            else ScreeningAssessmentModel.strabismus(s, samples, qualityEligibleFrames, qualityEligibleValidFrames, nearSym, farSym)
            // 动态遮盖未通过时保留看近、看远，不写入一个假装已完成的结果。
            if (s.kind == ScreeningKind.STRABISMUS && (s.step == ScreeningStep.COVER || s.recheckingAlignment) &&
                assessment.riskLevel == ScreeningRiskLevel.UNKNOWN) {
                // 只有遮盖零位齐全后，才能判断看近、看远在标定后的精度。保留其余已验真的环节。
                if (cover?.zero != null) {
                    val retry = assessment.evidence.firstOrNull { evidence ->
                        evidence.key in setOf("alignment", "far") && (evidence.status == EvidenceStatus.UNAVAILABLE ||
                            EvidenceStatus.UNCERTAIN in evidence.components.values)
                    }
                    if (retry != null) {
                        val phase = if (retry.key == "alignment") ScreeningStep.FIXATION else ScreeningStep.FAR_FIXATION
                        _state.update { it.copy(step = phase, recheckingAlignment = true) }
                        interruptStability("${if (phase == ScreeningStep.FIXATION) "看近" else "看远"}时请稳住手机", manual = true)
                        return
                    }
                }
                if (s.recheckingAlignment) _state.update { it.copy(step = ScreeningStep.COVER, recheckingAlignment = false) }
                val reason = when {
                    s.coverMarks.size != coverSequence.size || s.coverMarks.any { it.source != "CAMERA" } ->
                        AlignmentGuidance.COVER
                    cover?.verified != true || cover.zero == null -> AlignmentGuidance.LOWER
                    nearSym?.reportable() != true || farSym?.reportable() != true -> AlignmentGuidance.STEADY
                    else -> AlignmentGuidance.LOWER
                }
                interruptStability(reason, manual = true)
                return
            }
            val metrics = if (s.kind == ScreeningKind.PRESBYOPIA) PresbyopiaMetrics.summarize(s.answers, s.nearPoints, s.curvePoints, s.nearResolutionLimitedEyes, s.flipperIncomplete)
            else emptyList()
            val result = assessment.displayLines() + metrics
            val capturedSamples = samples.toList()
            val capturedReflectionCode = reflectionCode.record()
            val capturedTotal = totalFrames
            val capturedValid = validFrames
            val capturedQualityEligible = qualityEligibleFrames
            val capturedQualityValid = qualityEligibleValidFrames
            // 下面在后台线程写记录：相机停下前排队的帧仍会在主线程往这些列表里追加，必须先拷贝，
            // 否则遍历时被修改会抛异常、整条记录保存失败
            val capturedContrasts = opticalContrasts.map(Float::toDouble)
            val capturedIrisPx = opticalIrisPx.map(Float::toDouble)
            val capturedIrisReferenceFrames = opticalIrisReferenceFrames
            _state.update { it.copy(step = ScreeningStep.RESULT, result = result,
                riskLevel = assessment.riskLevel, riskScope = assessment.riskScope, secondsLeft = 0,
                category = assessment.category, findings = assessment.findings, limitations = assessment.limitations,
                features = assessment.features, evidence = assessment.evidence) }
            val resultState = _state.value
            val capturedDiagnosticSessionId = diagnostics.sessionId
            diagnostics.finish(assessment.displayLines().joinToString("；"))
            stopCamera()
            recordScope.launch(recordDispatcher) {
                runCatching {
                    val data = RecordObject().apply {
                        put("protocolVersion", if (s.kind == ScreeningKind.STRABISMUS) 12 else 4)
                        if (s.kind == ScreeningKind.STRABISMUS) {
                            put("stimulusSource", "symmetric-vertical-dual-pos-v40")
                            put("acquisitionVersion", "strabismuslab-v40-source-time-2")
                            put("opticsAlgorithm", "v43-dual-cover")
                            put("coverCode", RecordObject().apply {
                                put("scheme",CodedCover.SCHEME)
                                put("verified",cover?.verified == true)
                                put("calibrated",cover?.zero != null)
                                cover?.zero?.let { put("leftZero",it.left); put("rightZero",it.right); put("noise",it.noise) }
                                listOf("left" to cover?.left,"right" to cover?.right).forEach { (key,c) ->
                                    if (c != null) put(key,RecordObject().apply {
                                        put("lagMs",c.lag); put("trainR",c.train); put("heldOutR",c.held)
                                        put("wrongR",c.wrong); put("verified",c.verified)
                                    })
                                }
                            })
                            put("sourceIdentityVerified", capturedReflectionCode)
                            nearSym?.let { put("symmetricNear", it.diagnosticRecord()) }
                            farSym?.let { put("symmetricFar", it.diagnosticRecord()) }
                            put("stabilityInterruptions", s.stabilityInterruptions)
                            put("stabilityEvents", RecordArray(s.stabilityEvents.map { event -> RecordObject().apply {
                                put("step",event.step.name); put("timeMs",event.timeMs); put("reason",event.reason); put("distanceCm",event.distanceCm)
                            } }))
                        }
                        if (s.kind == ScreeningKind.STRABISMUS) put("coverDetectionVersion", "camera-cover-3-completion")
                        put("kind", s.kind.name)
                        put("sessionId", s.sessionId)
                        put("sessionStartedAtMs", s.sessionStartedAtMs)
                        put("contextEvent", s.contextEvent ?: RecordObject.NULL)
                        put("receivedFrameCount", s.receivedFrameCount)
                        put("processedFrameCount", host.processedFrames)
                        put("droppedFrameCount", s.droppedFrameCount)
                        if (s.kind == ScreeningKind.STRABISMUS) put("diagnosticSessionId", capturedDiagnosticSessionId)
                        put("assessment", RecordObject().apply {
                            put("modelVersion", assessment.version)
                            put("quality", assessment.quality)
                            put("riskLevel", assessment.riskLevel.name)
                            put("riskScope", assessment.riskScope)
                            put("category", assessment.category)
                            put("features", RecordObject().apply { assessment.features.forEach { (key, value) ->
                                put(key, value?.takeIf(Double::isFinite) ?: RecordObject.NULL)
                            } })
                            put("findings", RecordArray(assessment.findings))
                            put("limitations", RecordArray(assessment.limitations))
                            put("evidence", assessment.evidence.toRecordArray())
                        })
                        put("mode", s.mode)
                        s.presbyopiaPath?.let { put("presbyopiaPath", it.code) }
                        put("glassesConfirmed", s.glassesConfirmed)
                        put("flipperIncomplete", s.flipperIncomplete ?: RecordObject.NULL)
                        put("profile", RecordObject(s.fields))
                        s.subject?.let { put("subject", it.toRecordObject()) }
                        put("profileSkipped", s.profileSkipped)
                        put("ambientLux", s.lux?.toDouble() ?: RecordObject.NULL)
                        put("lightSensorAvailable", s.lightSensorAvailable ?: RecordObject.NULL)
                        put("cameraBrightness", s.cameraBrightness?.toDouble() ?: RecordObject.NULL)
                        put("cameraFrames", s.cameraFrames)
                        put("cameraImageWidth",s.cameraSourceWidth); put("cameraImageHeight",s.cameraSourceHeight)
                        put("analysisFpsAtFinish",s.analysisFps)
                        put("opticalValidFrames", s.opticalValidFrames)
                        put("opticalIrisReferenceFrames", capturedIrisReferenceFrames)
                        put("opticalRejectionCounts", RecordObject(s.opticalRejectionCounts))
                        // 排查用：瞳孔对比度门槛为 12（灰度级），虹膜直径不足 12 像素时直接拒绝。
                        put("opticalPupilContrastMedian", ScreeningAssessmentModel.median(capturedContrasts) ?: RecordObject.NULL)
                        put("opticalIrisDiameterMedianPx", ScreeningAssessmentModel.median(capturedIrisPx) ?: RecordObject.NULL)
                        put("nearResolutionLimitedEyes", RecordArray(s.nearResolutionLimitedEyes.map { it.name }))
                        put("invalidTrialCount", s.invalidTrialCount)
                        put("lastDistanceCm", s.distanceCm.toDouble())
                        val display = platform.display
                        put("displayWidthPx", display.widthPixels)
                        put("displayHeightPx", display.heightPixels)
                        put("displayXdpi", display.xdpi.toDouble())
                        put("displayYdpi", display.ydpi.toDouble())
                        put("platform", platform.platformName)
                        put("distanceSource", platform.distanceSource)
                        put("displaySizeSource", platform.displaySizeSource)
                        put("totalFrames", capturedTotal)
                        put("validFrames", capturedValid)
                        put("qualityEligibleFrames", capturedQualityEligible)
                        put("qualityEligibleValidFrames", capturedQualityValid)
                        put("answers", RecordArray().apply { s.answers.forEach { a -> put(RecordObject().apply {
                            put("step", a.step.name); put("distanceCm", a.distanceCm.toDouble()); put("level", a.level.toDouble())
                            put("expectedDirection", a.expectedDirection); put("selectedDirection", a.selectedDirection)
                            put("correct", a.correct); put("latencyMs", a.latencyMs)
                            put("optotypePx", a.optotypePx.toDouble())
                            put("eye", a.eye.name); put("presentedAtElapsedRealtimeMs", a.presentedAtMs)
                            put("movementMs", a.movementMs ?: RecordObject.NULL)
                            put("clarityMs", a.clarityMs ?: RecordObject.NULL)
                            put("distanceSpreadCm", a.distanceSpreadCm.toDouble())
                            put("answerDistanceCm", a.answerDistanceCm.toDouble()); put("byVoice", a.byVoice); put("byGesture", a.byGesture)
                        }) } })
                        if (s.pushSkipped) put("pushSkipped", true)
                        put("nearPoints", RecordArray().apply { s.nearPoints.forEach { p -> put(RecordObject().apply {
                            put("distanceCm", p.distanceCm.toDouble())
                            put("speedCmPerSec", p.speedCmPerSec?.toDouble() ?: RecordObject.NULL)
                            put("startCm", p.startCm?.toDouble() ?: RecordObject.NULL)
                            put("censored", p.censored); put("eye", p.eye.name)
                            put("trace", RecordArray(p.trace.map { (t, d) -> RecordArray(listOf(t.toDouble(), d.toDouble())) }))
                        }) } })
                        put("curvePoints", RecordArray().apply { s.curvePoints.forEach { c -> put(RecordObject().apply {
                            put("distanceCm", c.distanceCm.toDouble())
                            put("thresholdDecimal", c.thresholdDecimal?.toDouble() ?: RecordObject.NULL)
                            put("resolutionLimited", c.resolutionLimited)
                        }) } })
                        put("pursuitMaxDeg", s.pursuitMaxDeg?.let { RecordArray(listOf(it.first.toDouble(), it.second.toDouble())) } ?: RecordObject.NULL)
                        put("coverMarks", RecordArray().apply { s.coverMarks.forEach { mark -> put(RecordObject().apply {
                            put("label", mark.label); put("elapsedRealtimeMs", mark.timeMs)
                            put("source", mark.source); put("confirmedAtMs", mark.confirmedAtMs)
                            put("uncovered", mark.uncovered?.name ?: RecordObject.NULL); put("covered", mark.covered?.name ?: RecordObject.NULL)
                        }) } })
                        put("eyeSamples", RecordArray().apply { capturedSamples.forEach { sample -> put(RecordObject().apply {
                            put("elapsedRealtimeMs", sample.timeMs); put("step", sample.step.name)
                            put("leftX", sample.leftX.takeIf(Float::isFinite)?.toDouble() ?: RecordObject.NULL)
                            put("leftY", sample.leftY.takeIf(Float::isFinite)?.toDouble() ?: RecordObject.NULL)
                            put("rightX", sample.rightX.takeIf(Float::isFinite)?.toDouble() ?: RecordObject.NULL)
                            put("rightY", sample.rightY.takeIf(Float::isFinite)?.toDouble() ?: RecordObject.NULL)
                            put("distanceCm", sample.distanceCm.toDouble())
                            put("targetX", sample.targetX.toDouble()); put("targetY", sample.targetY.toDouble())
                            put("targetScreenX", sample.targetScreenX?.toDouble() ?: RecordObject.NULL)
                            put("targetScreenY", sample.targetScreenY?.toDouble() ?: RecordObject.NULL)
                            put("leftOpticalX", sample.leftOpticalX?.toDouble() ?: RecordObject.NULL)
                            put("leftOpticalY", sample.leftOpticalY?.toDouble() ?: RecordObject.NULL)
                            put("rightOpticalX", sample.rightOpticalX?.toDouble() ?: RecordObject.NULL)
                            put("rightOpticalY", sample.rightOpticalY?.toDouble() ?: RecordObject.NULL)
                            put("headYawDeg", sample.headYawDeg?.toDouble() ?: RecordObject.NULL)
                            put("headPitchDeg", sample.headPitchDeg?.toDouble() ?: RecordObject.NULL)
                            put("headRollDeg", sample.headRollDeg?.toDouble() ?: RecordObject.NULL)
                            put("leftPupilX", sample.leftPupilX?.toDouble() ?: RecordObject.NULL)
                            put("leftPupilY", sample.leftPupilY?.toDouble() ?: RecordObject.NULL)
                            put("leftReflexX", sample.leftReflexX?.toDouble() ?: RecordObject.NULL)
                            put("leftReflexY", sample.leftReflexY?.toDouble() ?: RecordObject.NULL)
                            put("rightPupilX", sample.rightPupilX?.toDouble() ?: RecordObject.NULL)
                            put("rightPupilY", sample.rightPupilY?.toDouble() ?: RecordObject.NULL)
                            put("rightReflexX", sample.rightReflexX?.toDouble() ?: RecordObject.NULL)
                            put("rightReflexY", sample.rightReflexY?.toDouble() ?: RecordObject.NULL)
                            put("leftNasal", sample.leftNasal?.toDouble() ?: RecordObject.NULL)
                            put("rightNasal", sample.rightNasal?.toDouble() ?: RecordObject.NULL)
                            put("leftVertical", sample.leftVertical?.toDouble() ?: RecordObject.NULL)
                            put("rightVertical", sample.rightVertical?.toDouble() ?: RecordObject.NULL)
                            put("pursuitSegment", sample.pursuitSegment)
                            put("reflectionCodeMatched", sample.reflectionCodeMatched)
                        }) } })
                        put("summary", RecordArray(result))
                    }
                    val history = platform.compareHistory(s, assessment)
                    _state.update { if (it.step == ScreeningStep.RESULT && it.result === resultState.result) it.copy(history = history) else it }
                    ResultReports.screening(resultState.copy(history = history))?.let { data.put("report", it.toRecordObject()) }
                    val name = "${s.kind.name.lowercase()}_${platform.epochMs()}.json"
                    val json = data.toString()
                    if (_state.value.result === resultState.result) lastRecordJson = json
                    platform.saveRecord(name, json)
                    name
                }.onSuccess { name ->
                    _state.update { if (it.step == ScreeningStep.RESULT && it.result === resultState.result) it.copy(savedFile = name) else it }
                    recordContextEvent("RECORD_SAVED", ScreeningStep.RESULT.name, "COMPLETED")
                    clearSessionCheckpoint()
                }.onFailure { error ->
                    _state.update { if (it.step == ScreeningStep.RESULT && it.result === resultState.result) it.copy(saveError = saveFailureText(error)) else it }
                    recordContextEvent("RECORD_SAVE_FAILED", ScreeningStep.RESULT.name, "SAVE_FAILED", error.message)
                }
            }
        }
    }
}


/** 仅保留验真信息和通过后的值，区分识别失败和真正的零值。 */
private fun SymmetricStageAnalysis.diagnosticRecord() = RecordObject().apply {
    put("lagMs",lagMs)
    put("bothCodeVerified",bothCodeVerified)
    put("bothSpatialVerified",bothSpatialVerified)
    put("horizontalConsistent",horizontalConsistent)
    put("calibrated",calibrated)
    originalAsymmetry?.takeIf { it.isFinite() }?.let { put("rawAsymmetry",it) }
    vergenceL1?.takeIf { it.isFinite() }?.let { put("rawVergenceL1",it) }
    vergenceL2?.takeIf { it.isFinite() }?.let { put("rawVergenceL2",it) }
    put("effectiveFrames",effectiveFrames)
    put("deltaL1L2Prism",deltaL1L2Prism)
    if (reportable()) {
        put("hde3dPrism",hde3dPrism)
        put("vde3dPrism",vde3dPrism)
    }
    for ((side,eye) in listOf("left" to left,"right" to right)) {
        put(side,RecordObject().apply {
            put("lagMs",eye.verificationLagMs)
            put("neuralTracking",eye.neuralTracking)
            put("neuralGlint",eye.neuralGlint)
            put("irisConfidence",eye.irisConfidence)
            put("trainR",eye.trainR)
            put("heldOutR",eye.heldOutR)
            put("maxWrongR",eye.maxWrongR)
            put("shiftResidualPx",eye.shiftResidualPx)
            put("glint1RelX",eye.glint1RelX); put("glint1RelY",eye.glint1RelY)
            put("glint2RelX",eye.glint2RelX); put("glint2RelY",eye.glint2RelY)
            put("irisRefineShiftRelX",eye.irisRefineShiftRelX); put("irisRefineShiftRelY",eye.irisRefineShiftRelY)
            put("codeVerified",eye.codeVerified)
            put("spatialVerified",eye.spatialVerified)
        })
    }
}
