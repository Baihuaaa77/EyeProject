package com.zkyjss.eyeproject.core.model

/** FaceLandmarker 逐帧输出（人脸框 + 头姿 + 双眼 EAR/虹膜关键点）。 */
data class FaceLandmarkFrame(
    val faces: List<FaceMetrics>,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val timestampMillis: Long,
    val detectionLatencyMillis: Long,
    val fps: Float,
    /** 相机图像采样亮度 0–255；仅作无 lux 传感器时的相对光照参考。 */
    val imageBrightness: Float? = null,
    /** 图像进入分析器的单调时钟时间，早于异步模型回调；尚非相机曝光时间。 */
    val analysisElapsedRealtimeMs: Long? = null,
    /** 未扣除帮助页暂停的回调时间，保留为录像配对键。 */
    val sourceElapsedRealtimeMs: Long? = analysisElapsedRealtimeMs,
    /** 相机帧时间戳，已映射到平台单调时钟，未扣除帮助页暂停。无法确定来源时留空。 */
    val sourceTimestampMs: Long? = null,
    /** 与本帧一起采集的曝光时长，单位秒。 */
    val exposureSec: Double? = null,
) {
    val faceDetected: Boolean get() = faces.isNotEmpty()
}
