package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.model.HeadPoseEstimate

enum class ScreeningKind { PRESBYOPIA, STRABISMUS }
enum class ScreeningStep { PROFILE, ENVIRONMENT, NEAR_VISION, PUSH_UP, DISTANCE_CURVE, FLIPPER, FIXATION, FAR_FIXATION, COVER, PURSUIT, RESULT }
enum class VisionEye(val label: String) { RIGHT("右眼"), LEFT("左眼"), BOTH("双眼") }
enum class PushStage { READY, APPROACH }

data class EyeMotionSample(
    val timeMs: Long,
    val step: ScreeningStep,
    val leftX: Float,
    val leftY: Float,
    val rightX: Float,
    val rightY: Float,
    val distanceCm: Float,
    val targetX: Float = 0f,
    val targetY: Float = 0f,
    val leftOpticalX: Float? = null,
    val leftOpticalY: Float? = null,
    val rightOpticalX: Float? = null,
    val rightOpticalY: Float? = null,
    val headYawDeg: Float? = null,
    val headPitchDeg: Float? = null,
    val headRollDeg: Float? = null,
    val leftPupilX: Float? = null,
    val leftPupilY: Float? = null,
    val leftReflexX: Float? = null,
    val leftReflexY: Float? = null,
    val rightPupilX: Float? = null,
    val rightPupilY: Float? = null,
    val rightReflexX: Float? = null,
    val rightReflexY: Float? = null,
    /** 映光点相对虹膜中心的鼻侧偏心（虹膜直径单位），正值偏鼻侧。 */
    val leftNasal: Float? = null,
    val rightNasal: Float? = null,
    /** 映光点相对虹膜中心的垂直偏心（虹膜直径单位）。 */
    val leftVertical: Float? = null,
    val rightVertical: Float? = null,
    /** 追踪段：0 水平 / 1 垂直 / 2 斜向；其他任务为 -1。 */
    val pursuitSegment: Int = -1,
    val targetScreenX: Float? = null,
    val targetScreenY: Float? = null,
    val reflectionCodeMatched: Boolean = false,
)

data class VisionAnswer(
    val step: ScreeningStep,
    val distanceCm: Float,
    val level: Float,
    val expectedDirection: Int,
    val selectedDirection: Int,
    val correct: Boolean,
    val latencyMs: Long,
    val optotypePx: Float,
    val eye: VisionEye = VisionEye.BOTH,
    val presentedAtMs: Long = 0L,
    val movementMs: Long? = null,
    val clarityMs: Long? = null,
    val distanceSpreadCm: Float = 0f,
    val answerDistanceCm: Float = distanceCm,
    /** 多距离任务的目标距离。 */
    val targetCm: Float? = null,
    /** true 表示语音作答（反应时包含语音识别延迟）。 */
    val byVoice: Boolean = false,
    val byGesture: Boolean = false,
)
/** 一次移近法测量：确认持续模糊时的距离与当时的移动速度（cm/秒，靠近为正）。 */
data class NearPoint(
    val distanceCm: Float,
    val speedCmPerSec: Float? = null,
    val startCm: Float? = null,
    val censored: Boolean = false,
    /** 本次移近的距离轨迹：(相对开始移近的秒数, 平滑距离 cm)，约每 100 ms 一点，用于离线评估反应延迟。 */
    val trace: List<Pair<Float, Float>> = emptyList(),
    /** 测的是哪只眼（单眼移近法）；旧记录为双眼。 */
    val eye: VisionEye = VisionEye.BOTH,
)

/** 距离—视觉表现曲线上的一点：该距离下双眼通过的最高小数视力。 */
data class CurvePoint(val distanceCm: Float, val thresholdDecimal: Float?, val resolutionLimited: Boolean = false)
data class CoverMark(val label: String, val timeMs: Long, val uncovered: VisionEye? = null, val covered: VisionEye? = null,
    val source: String = "MANUAL", val confirmedAtMs: Long = timeMs)
data class AcquisitionInterruption(val step: ScreeningStep, val timeMs: Long, val reason: String, val distanceCm: Float)

data class ScreeningState(
    val kind: ScreeningKind = ScreeningKind.PRESBYOPIA,
    /** 一次自测的稳定编号，跨页面和检查点保持不变。 */
    val sessionId: String = "",
    val sessionStartedAtMs: Long = 0L,
    val contextEvent: String? = null,
    val contextEventAtMs: Long = 0L,
    val receivedFrameCount: Int = 0,
    val processedFrameCount: Int = 0,
    val droppedFrameCount: Int = 0,
    val step: ScreeningStep = ScreeningStep.PROFILE,
    val guidePending: Boolean = false,
    val fields: Map<String, String> = emptyMap(),
    /** 本次被测者（在「我的」维护资料）；为空表示未选成员直接测试。 */
    val subject: TestSubject? = null,
    /** 未选成员、没有资料直接测试；记录中注明，依赖资料的评估（如同龄对照）会说明无法评估。 */
    val profileSkipped: Boolean = false,
    val mode: String = "",
    /** 老视检查路径（由测前问卷决定，见 [PresbyopiaIntake.route]）；眼位测试为空。 */
    val presbyopiaPath: PresbyopiaPath? = null,
    /** 老视开始前的戴镜确认页（按本次戴镜状态提示戴好或摘下眼镜，整组测试保持不变）。 */
    val glassesCheckPending: Boolean = false,
    /** 受试者已在戴镜确认页确认；写入记录。 */
    val glassesConfirmed: Boolean = false,
    val faceDetected: Boolean = false,
    val alignmentDistanceReady: Boolean = false,
    val distanceCm: Float = 0f,
    val lux: Float? = null,
    val lightSensorAvailable: Boolean? = null,
    val cameraBrightness: Float? = null,
    val cameraFrames: Int = 0,
    val cameraSourceWidth: Int = 0,
    val cameraSourceHeight: Int = 0,
    val analysisFps: Float = 0f,
    val trackingStatus: String = "等待相机启动",
    val opticalStatus: String = "等待双眼光学测量",
    val opticalValidFrames: Int = 0,
    val opticalRejectionCounts: Map<String, Int> = emptyMap(),
    val leftOpticalQuality: String = "等待眼区像素",
    val rightOpticalQuality: String = "等待眼区像素",
    val leftOpticalX: Float? = null,
    val leftOpticalY: Float? = null,
    val rightOpticalX: Float? = null,
    val rightOpticalY: Float? = null,
    val headPose: HeadPoseEstimate? = null,
    /** 人脸中心在原图中的归一化位置（0..1），用于界面实时头位/眼位对准框。 */
    val faceCenterX: Float? = null,
    val faceCenterY: Float? = null,
    val leftEyeVisible: Boolean = false,
    val rightEyeVisible: Boolean = false,
    /** 切后台或熄屏后暂停，保留当前环节进度以便回前台继续。 */
    val pausedForBackground: Boolean = false,
    /** 多距离视力中被用户主动跳过的距离（如单人够不到的 67 cm）。 */
    val curveSkippedDistances: Set<Float> = emptySet(),
    val frameCount: Int = 0,
    val acceptedFrames: Int = 0,
    val secondsLeft: Int = 0,
    val instruction: String = "",
    /** 距离恢复后自动重做本段。需要用户改变姿态或环境时才显示确认按钮。 */
    val alignmentChecking: Boolean = false,
    val recheckingAlignment: Boolean = false,
    val alignmentRetryLabel: String? = null,
    val reflectionRetryStep: ScreeningStep? = null,
    val stabilityInterrupted: Boolean = false,
    val stabilityReason: String? = null,
    val stabilityReady: Boolean = false,
    val stabilityInterruptions: Int = 0,
    val stabilityEvents: List<AcquisitionInterruption> = emptyList(),
    val direction: Int = 0,
    val visionLevel: Float = 0.5f,
    val trialIndex: Int = 0,
    val visionEye: VisionEye = VisionEye.RIGHT,
    val nearAwaitingEyeReady: Boolean = false,
    val presbyopiaCoverReady: Boolean = false,
    val presbyopiaCoverHint: String? = null,
    val nearRetryRequired: Boolean = false,
    val resolutionAdvancePending: Boolean = false,
    val nearDescending: Boolean = false,
    val nearStopReason: String? = null,
    val nearResolutionLimitedEyes: Set<VisionEye> = emptySet(),
    val trialVisible: Boolean = false,
    val trialId: Int = 0,
    val trialOptotypePx: Float = 0f,
    val gestureFeedback: GestureFeedback = GestureFeedback(),
    val trialDistanceCm: Float = 0f,
    val trialMovementMs: Long? = null,
    val trialDistanceSpreadCm: Float = 0f,
    val pushStage: PushStage = PushStage.READY,
    /** 移近中仅在测试眼连续测到距离时允许确认终点。 */
    val pushDistanceReady: Boolean = false,
    /** 本次因丢失测距未计入，回到同眼、同次的准备页。 */
    val pushDistanceRetry: Boolean = false,
    val pushSkipped: Boolean = false,
    val pushSpeedCmPerSec: Float? = null,
    val pushStartCm: Float? = null,
    val nearPoints: List<NearPoint> = emptyList(),
    /** 远近切换：计时前在 50 cm 与 25 cm 确认能看清视标。 */
    val flipperCheck: Boolean = false,
    /** 远近切换没有完成的原因（未达到测试条件、选择跳过）；为空表示已完成或未进行到这一步。 */
    val flipperIncomplete: String? = null,
    val curveIndex: Int = 0,
    val curvePoints: List<CurvePoint> = emptyList(),
    /**
     * 目标距离刚变化、还未到达时的新目标（cm）：此时提示「请移动到 xx 厘米处」，
     * 到达容差范围后清空，恢复「太近了 / 太远了」监督。仅多距离视力与远近切换会换目标距离。
     */
    val distanceMoveToCm: Float? = null,
    val pursuitMaxDeg: Pair<Float, Float>? = null,
    val history: List<String> = emptyList(),
    val invalidTrialCount: Int = 0,
    val answers: List<VisionAnswer> = emptyList(),
    val coverMarks: List<CoverMark> = emptyList(),
    /** 刚执行的遮盖动作仍在保持期内；保持结束时给震动与音效，并只播报下一动作。 */
    val coverHolding: Boolean = false,
    val reflectionPreparing: Boolean = false,
    /** 连续等待识别过久时可重新建立基线、重做本段；此操作不记录遮盖事件。 */
    val coverRetryAvailable: Boolean = false,
    val targetX: Float = 0f,
    val targetY: Float = 0f,
    /** 看远：示范已确认，等协助者确认受试者已经在看 6 米外的目标，之后才计时、采集 */
    val farWaiting: Boolean = false,
    val gazeWarning: String? = null,
    val warning: String? = null,
    val result: List<String> = emptyList(),
    val riskLevel: ScreeningRiskLevel = ScreeningRiskLevel.UNKNOWN,
    val riskScope: String = "",
    /** 结构化评估结果：报告页据此排版（结论、关键指标、需要关注）。 */
    val category: String = "",
    val findings: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
    val features: Map<String, Double?> = emptyMap(),
    /** 判定依据（证据族），见 [Evidence]。 */
    val evidence: List<Evidence> = emptyList(),
    val savedFile: String? = null,
    /** 记录没能写入本机时的说明；结果页据此提示，避免用户以为已经存好。 */
    val saveError: String? = null,
)
