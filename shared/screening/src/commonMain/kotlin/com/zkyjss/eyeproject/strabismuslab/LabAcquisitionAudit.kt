package com.zkyjss.eyeproject.strabismuslab

import kotlinx.serialization.Serializable

/** 新流程只在独立科研 App 显式启用，原协议和主 App 仍走原路径。 */
internal const val RESEARCH_VERSION = "lab-near-1.5-lk"

/** 图像坐标下的增量，单位为原始相机像素。原始虹膜点始终单独保存。 */
@Serializable
data class LabCenterAdjustment(
    val flowX: Double = 0.0,
    val flowY: Double = 0.0,
    val limbX: Double = 0.0,
    val limbY: Double = 0.0,
)

/** 窗口的可见性、验码和物理门控。相关性缺失与零相关分开记录。 */
@Serializable
data class LabEyeQuality(
    val samples: Int,
    val visible: Int,
    val visibleTrain: Int,
    val visibleTest: Int,
    val registered: Int,
    val method: String?,
    val train: Double?,
    val heldOut: Double?,
    val wrong: Double?,
    val margin: Double?,
    val gate: String?,
    val verified: Boolean,
    val reason: String?,
    val anchorX: Double? = null,
    val anchorY: Double? = null,
)

@Serializable
data class LabWindowQuality(
    val mode: String,
    val offsetMs: Long,
    val durationMs: Long,
    val left: LabEyeQuality,
    val right: LabEyeQuality,
    val simultaneous: Int,
    val reason: String?,
)

/** 同一灯位在两个时间窗的亮灭差分能否复现。缺少时间戳或亮暗样本时不推断失败。 */
@Serializable
data class LabPrefixQuality(
    val leftOff: Int,
    val leftOffVisible: Int,
    val rightOff: Int,
    val rightOffVisible: Int,
    val leftRepeat: Boolean?,
    val rightRepeat: Boolean?,
    val tryTail: Boolean,
    val delayMs: Int = 46,
)

/** cueMs 是引擎发出界面/语音提示的时刻，不代表扬声器实际发声时刻。 */
@Serializable
data class LabActionCue(
    val cueMs: Long,
    val message: String,
    val eventMs: Long? = null,
    val confirmedMs: Long? = null,
    val source: String? = null,
)

@Serializable
data class LabStageAttempt(
    val stage: LabStage,
    val number: Int,
    val startMs: Long,
    val endMs: Long,
    val firstFrame: Int?,
    val lastFrame: Int?,
    val outcome: String,
    val reason: String?,
    val prompt: String?,
    val cues: List<LabActionCue>,
    val leftVisible: Int,
    val rightVisible: Int,
    val conflictFrames: Int,
    val prefix: LabPrefixQuality? = null,
    val windows: List<LabWindowQuality> = emptyList(),
    val selectedMode: String? = null,
    val accepted: Boolean = false,
    val leftCover: LabCoverCodeQuality? = null,
    val rightCover: LabCoverCodeQuality? = null,
)

@Serializable
data class LabCoverCodeQuality(
    val lagMs: Int,
    val train: Double,
    val heldOut: Double,
    val wrong: Double,
    val verified: Boolean,
)
