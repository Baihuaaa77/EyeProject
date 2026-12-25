package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.DepthFromIris
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.strabismuslab.EyeNetworks
import kotlinx.coroutines.flow.Flow

data class DisplayGeometry(val widthPixels: Int, val heightPixels: Int, val xdpi: Float, val ydpi: Float)
/** 尺量校准只作用于观看距离。双灯反演始终读取真实像素焦距。 */
data class CameraGeometry(
    val imageWidth: Int,
    val imageHeight: Int,
    val focalLengthPx: Float,
    val version: Long = 0,
    val distanceScale: Float = 1f,
) {
    fun distanceCm(diameterPx: Float): Float = DepthFromIris.distanceCm(diameterPx, focalLengthPx) * distanceScale
}

/** 系统能力端口。流程、计时、质量判断和记录格式都留在共用引擎。 */
interface ScreeningPlatform {
    fun eyeNetworks(): EyeNetworks? = null
    val display: DisplayGeometry
    val platformName: String get() = "Android"
    val displaySizeSource: String get() = "ANDROID_DISPLAY_METRICS"
    val distanceSource: String get() = "UNCALIBRATED_FRONT_CAMERA_IRIS"
    fun nowMs(): Long
    fun epochMs(): Long
    fun cameraGeometry(width: Int, height: Int): CameraGeometry
    fun startCamera(onFrame: (FaceLandmarkFrame) -> Unit, onError: (Throwable) -> Unit)
    fun stopCamera()
    fun feedback(cue: ScreeningFeedbackCue) {}
    fun startLight(onLux: (Float) -> Unit): Boolean
    suspend fun saveRecord(name: String, json: String)
    /** 保存运行中的轻量检查点。默认空实现，保证旧平台测试替身仍可工作。 */
    suspend fun saveCheckpoint(sessionId: String, json: String) {}
    /** 清理已完成或主动放弃的检查点。 */
    suspend fun clearCheckpoint(sessionId: String) {}
    suspend fun compareHistory(state: ScreeningState, assessment: ScreeningAssessment): List<String>
    /** 本机诊断事件；平台异步保存视频，不阻塞测试，也不上传原视频。 */
    fun diagnosticEvent(json: String) {}
    /** 斜视对称双灯采集期间锁定前置相机曝光与白平衡，避免亮暗切换引发 AE 震荡。 */
    fun setExposureLocked(locked: Boolean) {}
    /** 前置相机最近一帧实测曝光时长（秒），用于精确曝光窗口三态分类。 */
    fun latestExposureSec(): Double = 0.016
}

object OptotypeGeometry {
    data class Size(val sizePx: Float, val strokePx: Float, val displayable: Boolean)
    fun calculate(display: DisplayGeometry, decimalAcuity: Float, distanceCm: Float): Size {
        val pixelsPerMm = display.xdpi / 25.4f
        if (decimalAcuity <= 0f || distanceCm <= 0f || pixelsPerMm <= 0f || display.widthPixels <= 0 || display.heightPixels <= 0)
            return Size(0f, 0f, false)
        val angle = 5.0 / decimalAcuity / 60.0 * kotlin.math.PI / 180.0
        val pixels = (2.0 * distanceCm * 10.0 * kotlin.math.tan(angle / 2) * pixelsPerMm).toFloat()
        val stroke = pixels * 0.2f
        return Size(pixels, stroke, pixels.isFinite() && stroke >= 3f && pixels <= minOf(display.widthPixels, display.heightPixels) / 3f)
    }
}
