package com.zkyjss.eyeproject.feature.services

/**
 * 干眼流程阶段：问卷 → 准备（35 cm 门禁）→ 练习说明 → 练习 → 正式说明 → 倒计时 →
 * 自然眨眼 → 手动确认 → 持续睁眼 → 结果。可选闭眼休息后复测，计时参数见 [DryEyeProtocol]。
 */
enum class DryEyePhase { Profile, Setup, PracticeGuide, Practice, FormalGuide, Countdown, Natural, OpenCue, Open, Rest, Result }

/** 单个距离采样：相对正式测试开始的秒数 + 距离。 */
data class DryEyeDistanceSample(val tSec: Float, val cm: Float)

data class DryEyeTestUiState(
    val phase: DryEyePhase = DryEyePhase.Profile,
    /** 一次干眼自测的稳定编号，保存检查点和最终记录共用。 */
    val sessionId: String = "",
    val sessionStartedAtMs: Long = 0L,
    val contextEvent: String? = null,
    val contextEventAtMs: Long = 0L,
    val receivedFrameCount: Int = 0,
    val processedFrameCount: Int = 0,
    val droppedFrameCount: Int = 0,
    val fields: Map<String, String> = emptyMap(),
    /** 本次被测者（在「我的」维护资料）；为空表示未选成员直接测试。 */
    val subject: TestSubject? = null,
    /** 未选成员、没有资料直接测试；记录中注明。 */
    val profileSkipped: Boolean = false,
    val instruction: String = "",
    val remainingSeconds: Int = 0,
    val progressFraction: Float = 0f,
    // 门禁与质量
    val faceDetected: Boolean = false,
    val distanceCm: Float = 0f,
    val guideReferenceWidth: Float = 0.5f,
    val gateReady: Boolean = false,
    val headTurned: Boolean = false,
    val faceCenterX: Float? = null,
    val faceCenterY: Float? = null,
    val headYawDeg: Float? = null,
    val headPitchDeg: Float? = null,
    val headRollDeg: Float? = null,
    val lux: Float? = null,
    val qualityWarning: String? = null,
    /**
     * 测试中出现异常（看不到双眼、距离超出 35±5 cm）持续片刻即暂停：计时停止、不出题，弹窗说明原因；
     * 恢复正常（[gateReady]）后由用户点「继续」接着计时与作答（专家确认的方案二）。
     */
    val paused: Boolean = false,
    val pauseReason: String? = null,
    // 视标
    val trialVisible: Boolean = false,
    val trialId: Int = 0,
    val direction: Int = 0,
    val level: Float = DryEyeProtocol.LEVELS[DryEyeProtocol.START_LEVEL_INDEX],
    val optotypePx: Float = 0f,
    val wateredThisStage: Boolean = false,
    val lastAnswerCorrect: Boolean? = null,
    val gestureFeedback: GestureFeedback = GestureFeedback(),
    // 数据
    val phase1Blinks: List<Float> = emptyList(),
    val phase2Blinks: List<Float> = emptyList(),
    val phase1BlinkCount: Int = 0,
    val phase2BlinkCount: Int = 0,
    val trialCount: Int = 0,
    val correctCount: Int = 0,
    val wrongCount: Int = 0,
    val distanceSamples: List<DryEyeDistanceSample> = emptyList(),
    val naturalSeconds: Int = DryEyeProtocol.NATURAL_SECONDS,
    val afterRest: Boolean = false,
    val report: DryEyeReport? = null,
    val previousReport: DryEyeReport? = null,
    val savedFile: String? = null,
    /** 记录没能写入本机时的说明；结果页据此提示。 */
    val saveError: String? = null,
    val error: String? = null,
) {
    /** 本段首次浇水后开始伴奏，转段、暂停和离开作答场景时静音。 */
    val playWateringMusic: Boolean get() = wateredThisStage && !paused &&
        (phase == DryEyePhase.Practice || phase == DryEyePhase.Natural || phase == DryEyePhase.Open)

    /** 临界或中风险的标准时长结果才可延长自然眨眼；两端按钮与引擎共用同一判定。 */
    val canExtend: Boolean get() = phase == DryEyePhase.Result && report?.valid == true &&
        (report.borderline || report.riskLevel == ScreeningRiskLevel.MEDIUM ||
            report.riskLevel == ScreeningRiskLevel.UNCERTAIN) && naturalSeconds == DryEyeProtocol.NATURAL_SECONDS
    /** 有效结果且尚未做过休息复测。 */
    val canRestRetest: Boolean get() = phase == DryEyePhase.Result && report?.valid == true && !afterRest
}
