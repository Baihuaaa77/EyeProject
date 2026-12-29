package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.feature.services.CoverDetector
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/** 临床 S1 固定协议。手机页和实际记录使用同一个单调时钟原点。 */
object ClinicalS1 {
    const val PROTOCOL = "S1-33-CENTER-8-V1"
    internal const val TARGET_CM = 33f
    internal const val TOLERANCE_CM = 3f
    const val COUNTDOWN_MS = 5000L
    const val BUFFER_MS = 500L
    const val LIGHT_MS = 8000L
    const val END_MS = COUNTDOWN_MS + BUFFER_MS + LIGHT_MS
    const val PROMPT = "请在采集过程中盯住蓝色点"
    private val plan = LabFixedPlan(dual = false, fixationXMm = 0.0)

    fun subject(site: String, number: Int): String {
        require(site.matches(Regex("[A-F0-9]{4}")) && number in 1..9999)
        return "S1-$site-" + number.toString().padStart(4, '0')
    }

    fun configuration(subject: String, glasses: Boolean, xMm: Double): LabProtocolConfig {
        require(subject.matches(Regex("S1-[A-F0-9]{4}-[0-9]{4}")) && !subject.endsWith("-0000"))
        return LabProtocolConfig(
            subjectId = subject, glassesState = if (glasses) "框架眼镜" else "裸眼",
            lightingCondition = "未标注", targetDistanceCm = TARGET_CM, distanceToleranceCm = TOLERANCE_CM,
            includeNear = true, includeFar = false, includeCover = false, includePursuit = false,
            nearDurationSec = 8, reactionBufferMs = BUFFER_MS, autoStartWhenReady = false,
            searchRadiusFraction = .8f, codingScheme = LabCodingScheme.M_SEQUENCE,
            chipDurationMs = plan.chipMs.toLong(), lightOffsetXMm = xMm, lightOffsetYMm = plan.fixationYMm,
            stimulusDiameterMm = plan.diameterMm, fixationDotDiameterMm = 2.8,
        )
    }

    fun countdown(elapsedMs: Long): Int = when {
        elapsedMs < 0L || elapsedMs >= COUNTDOWN_MS -> 0
        else -> ((COUNTDOWN_MS - elapsedMs + 999L) / 1000L).toInt()
    }

    /** 绘制线程只查冻结灯序，不等待相机线程的末帧分析。引导和反应缓冲常亮。 */
    fun illuminated(elapsedMs: Long): Boolean {
        val relative = elapsedMs - COUNTDOWN_MS - BUFFER_MS
        if (relative < 0) return true
        if (relative >= LIGHT_MS) return false
        return plan.slot((relative / plan.chipMs).toInt()) == 1
    }

    fun timeoutMs(): Long = END_MS + 2200L

    fun progress(elapsedMs: Long): Float =
        ((elapsedMs - COUNTDOWN_MS - BUFFER_MS).toFloat() / LIGHT_MS).coerceIn(0f, 1f)

    fun guidance(live: LabLiveState): ClinicalGuide {
        val distance = live.distanceCm.takeIf { live.faceDetected && it.isFinite() && it > 0f }
        val hint = when {
            distance == null -> "请正对手机，露出双眼"
            !live.poseReady -> "请摆正头部"
            live.distanceOk -> "距离合适"
            distance < TARGET_CM -> "太近了，请稍微后退"
            else -> "太远了，请稍微靠近"
        }
        return ClinicalGuide(
            hint = hint, ready = live.readyForCapture && distance != null,
            // 21～45 cm，绿色区间 30～36 cm。显示一位小数，判定始终使用原始数值。
            position = distance?.let { ((it - 21f) / 24f).coerceIn(0f, 1f) } ?: -1f,
            reading = distance?.let { val d = (it * 10).roundToInt(); "${d / 10}.${d % 10} cm" } ?: "— cm",
        )
    }
}

/** 沿用 EXP-156 的三帧中位数。引导时前后移动应及时反映，孤立跳点不能推动滑块。 */
internal class AlignmentMedian {
    private val recent = ArrayDeque<Float>(3)
    private var lastMs = -1L

    fun clear() {
        recent.clear()
        lastMs = -1L
    }

    fun observe(nowMs: Long, cm: Float): Float {
        if (lastMs >= 0 && nowMs - lastMs !in 0L..CoverDetector.MAX_FRAME_GAP_MS) clear()
        if (recent.size == 3) recent.removeFirst()
        recent.addLast(cm)
        lastMs = nowMs
        return when (recent.size) {
            1 -> recent.first()
            2 -> (recent.first() + recent.last()) * .5f
            else -> recent.sorted()[1]
        }
    }
}

data class ClinicalGuide(val hint: String, val ready: Boolean, val position: Float, val reading: String)

/** 临床与全屏共用同一帧边界、时效和姿态判据。每次重试重新对准。 */
internal class ClinicalAlignment {
    private var lastPreview = -1L
    private var eyeOutside = false
    fun guide(live: LabLiveState): ClinicalGuide {
        val guidance = ClinicalS1.guidance(live)
        // 部分人脸也能补出一只位于画面外的眼。只在准备时提示重新居中，已开录绝不中断。
        return if (eyeOutside) guidance.copy(hint = "请将双眼移到画面中间", ready = false) else guidance
    }

    fun observe(frame: FaceLandmarkFrame, nowMs: Long, aligning: Boolean): Boolean {
        if (nowMs <= lastPreview) return false
        lastPreview = nowMs
        if (aligning) {
            val face = frame.faces.singleOrNull()
            eyeOutside = listOfNotNull(face?.leftEye, face?.rightEye).any { eye ->
                val point = eye.irisPoints.firstOrNull() ?: return@any false
                val margin = eye.irisDiameterPx.coerceAtLeast(0f) * .5f
                point.x !in margin..(frame.sourceWidth - margin) || point.y !in margin..(frame.sourceHeight - margin)
            }
        }
        return true
    }

    fun fresh(nowMs: Long) = lastPreview >= 0 && nowMs - lastPreview in -80L..650L

    fun canPress(live: LabLiveState, nowMs: Long) = fresh(nowMs) && guide(live).ready
}

/**
 * 每条尝试单独实例化。平台把所有输入串行送入，计时使用取帧/显示回调时刻。
 * 双眼未检出、验码拒判和验码通过走完全相同的归档路径。界面不订阅数值报告。
 */
class ClinicalRun(
    val subject: String,
    val glasses: Boolean,
    val take: Int,
    val platform: String,
    val model: String,
    val version: String,
    val revision: String,
    xMm: Double,
    nowMs: Long,
) {
    val config = ClinicalS1.configuration(subject, glasses, xMm)
    private val engine = StrabismusLabEngine(platform, model).also { it.alignmentWindow = AlignmentMedian() }
    private val sessionId: String
    private val alignment = ClinicalAlignment()
    var pressedMs = -1L
        private set
    var sampleId = ""
        private set
    var report: LabSessionReport? = null
        private set
    val guide: ClinicalGuide get() = alignment.guide(engine.live.value)
    val frameCount: Int get() = engine.lastLoggedFrameIndex
    private var brightnessChecks = 0
    private var belowMax = 0
    private var minimumSetting = 1.0
    private var confirmed = false
    private var epochMs = 0L

    init {
        require(take in 1..2)
        val clock = if (platform == "iOS") "systemUptime" else "elapsedRealtime"
        engine.configureAuditContext(version, revision, clock, clock)
        sessionId = engine.startFixedNearSession(config, nowMs, dual = false)
    }

    fun press(nowMs: Long, wallTimeMs: Long): Boolean {
        if (pressedMs >= 0 || report != null || !alignment.canPress(engine.live.value, nowMs)) return false
        epochMs = wallTimeMs
        pressedMs = nowMs
        sampleId = subject + "_33cm_" + (if (glasses) "glasses_" else "bare_") + epochMs
        return true
    }

    private fun confirmIfDue(nowMs: Long) {
        if (!confirmed && pressedMs >= 0 && nowMs >= pressedMs + ClinicalS1.COUNTDOWN_MS) {
            engine.confirmStageReady(pressedMs + ClinicalS1.COUNTDOWN_MS)
            confirmed = true
        }
    }

    fun display(nowMs: Long, brightness: Double) {
        if (pressedMs < 0 || report != null || nowMs - pressedMs >= ClinicalS1.END_MS) return
        confirmIfDue(nowMs)
        brightnessChecks++
        if (brightness < .999) belowMax++
        minimumSetting = minOf(minimumSetting, brightness)
        if (confirmed) engine.recordDisplayTick(nowMs, brightness)
    }

    /** 返回与原片配对的眼区行，未进入录制或重复回调返回空。 */
    fun frame(frame: FaceLandmarkFrame, intrinsics: LabCameraIntrinsics, nowMs: Long, meta: LabFrameCaptureMeta): String? {
        if (report != null || !alignment.observe(frame, nowMs, pressedMs < 0)) return null
        confirmIfDue(nowMs)
        if (confirmed && nowMs < pressedMs + ClinicalS1.COUNTDOWN_MS) return null
        val before = frameCount
        // 采集时只认可相机提供的时间。通用帧的默认时刻可能只是开始分析的时刻。
        val paired = if (frame.sourceElapsedRealtimeMs == meta.sourceTimestampMs) frame else
            frame.copy(sourceElapsedRealtimeMs = meta.sourceTimestampMs)
        report = engine.onFrameWithAudit(paired, intrinsics, nowMs, meta)
        return if (before < frameCount) engine.eyePatchRecord(frame) else null
    }

    fun interrupt(nowMs: Long, reason: String) {
        if (pressedMs < 0 || report != null) return
        report = engine.cancelAndBuildReport(nowMs, reason)
    }

    private var spct: SpctInput? = null

    fun attachSpct(entry: SpctInput) {
        check(pressedMs < 0 && entry.ready)
        spct = entry
    }

    fun metadata(): String = buildJsonObject {
        spct?.let { put("spct", it.json()) }
        put("schema", 1)
        put("protocol", ClinicalS1.PROTOCOL)
        put("subjectId", subject)
        put("take", take)
        put("sampleId", sampleId)
        put("sessionId", sessionId)
        put("glasses", if (glasses) "glasses" else "bare")
        put("glassesLabel", config.glassesState)
        put("targetDistanceCm", 33)
        put("distanceToleranceCm", 3)
        put("platform", platform)
        put("deviceModel", model)
        put("appVersion", version)
        put("gitCommit", revision)
        put("pressedAtEpochMs", epochMs)
        put("pressedHostMs", pressedMs)
        put("countdownMs", ClinicalS1.COUNTDOWN_MS)
        put("startHostMs", pressedMs + ClinicalS1.COUNTDOWN_MS + ClinicalS1.BUFFER_MS)
        put("durationMs", ClinicalS1.LIGHT_MS)
        put("mirrored", false)
        put("guideDistance", "RGB_IRIS_EDGE_MEDIAN3")
        put("brightnessRequest", 1.0)
        put("brightnessSource", if (platform == "iOS") "UIScreen.brightness" else "Window.screenBrightness")
        put("fixationXMm", config.lightOffsetXMm)
        put("fixationYMm", config.lightOffsetYMm)
        put("diameterMm", config.stimulusDiameterMm)
        put("dotDiameterMm", config.fixationDotDiameterMm)
        put("chipMs", config.chipDurationMs)
    }.toString()

    /** 编码器只登记实际写入的帧。不能根据平均帧率推测丢失的位置。 */
    fun videoRow(videoIndex: Int, frameIndex: Int, hostMs: Long, ptsUs: Long): String? {
        val row = report?.frames?.getOrNull(frameIndex - 1) ?: return null
        if (row.index != frameIndex || row.timestampMs != hostMs) return null
        return buildJsonObject {
            put("videoFrameIndex", videoIndex)
            put("engineFrameIndex", frameIndex)
            put("hostTimeMs", hostMs)
            put("ptsUs", ptsUs)
            put("sourceTimestampMs", row.sourceTimestampMs)
            put("stage", row.stage.name)
            put("exposureSec", row.exposureSec)
            put("exposureSource", row.exposureSource)
            put("exposureLocked", row.exposureLocked)
            put("distanceCm", row.distanceCm.takeIf { it.isFinite() && it > 0 })
        }.toString()
    }

    fun fullDuration(): Boolean = report?.let {
        it.sessionStatus == LabSessionStatus.COMPLETED && it.attempts.singleOrNull()?.let { a ->
            a.startMs == pressedMs + ClinicalS1.COUNTDOWN_MS + ClinicalS1.BUFFER_MS &&
                a.endMs - a.startMs >= ClinicalS1.LIGHT_MS
        } == true
    } == true

    fun status(videoCount: Int, patchCount: Int, width: Int, height: Int, issue: String): String {
        val expected = report?.frames?.size ?: 0
        val complete = expected > 0 && expected == videoCount && patchCount == expected && issue.isBlank()
        return buildJsonObject {
            put("schema", 1)
            put("sampleId", sampleId)
            put("protocol", ClinicalS1.PROTOCOL)
            put("take", take)
            put("complete", fullDuration() && complete)
            put("fullDuration", fullDuration())
            put("sessionStatus", report?.sessionStatus?.name ?: "INTERRUPTED")
            put("engineFrames", expected)
            put("patchRows", patchCount)
            put("videoFrames", videoCount)
            put("videoWidth", width)
            put("videoHeight", height)
            put("brightnessChecks", brightnessChecks)
            put("belowMaxCallbacks", belowMax)
            put("minBrightnessSetting", minimumSetting.takeIf { brightnessChecks > 0 })
            put("storageIssue", issue)
        }.toString()
    }
}
