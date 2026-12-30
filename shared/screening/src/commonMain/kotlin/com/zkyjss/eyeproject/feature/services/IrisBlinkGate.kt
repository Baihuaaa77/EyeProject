package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.BlinkDetector
import com.zkyjss.eyeproject.core.model.FaceMetrics

/** 在虹膜测距之前识别眨眼。与眼动轨迹分别维护基线，避免同一帧重复更新。 */
internal class IrisBlinkGate {
    private val left = GazeBlinkGate()
    private val right = GazeBlinkGate()
    private var lastFrame: Long? = null

    fun clear() {
        left.clear()
        right.clear()
        lastFrame = null
    }

    var blinkLeft = false
        private set
    var blinkRight = false
        private set

    fun blinking(time: Long, face: FaceMetrics?, cover: Boolean, testEye: VisionEye = VisionEye.BOTH,
                 binocularPush: Boolean = false): Boolean {
        if (face == null || lastFrame?.let { time - it !in 1L..500L } == true) clear()
        face ?: return false
        lastFrame = time
        val l = face.leftEye?.let { BlinkDetector.ear(it.earPoints) }
        val r = face.rightEye?.let { BlinkDetector.ear(it.earPoints) }
        val blinkL = left.isBlinking(time, l)
        val blinkR = right.isBlinking(time, r)
        blinkLeft = blinkL
        blinkRight = blinkR
        if (binocularPush) return blinkL && blinkR
        // 单眼检查只用测试眼。被手遮住的一侧不能让测距一直冻结。
        if (testEye == VisionEye.LEFT) return blinkL
        if (testEye == VisionEye.RIGHT) return blinkR
        if (!cover) return blinkL || blinkR

        // 手遮一眼时以另一眼为准。只有可见眼也闭合，才暂停本帧测距。
        val visibleL = (face.leftOptical?.irisVisibilityContrast ?: 10f) >= 8f && l != null
        val visibleR = (face.rightOptical?.irisVisibilityContrast ?: 10f) >= 8f && r != null
        return (blinkL && blinkR) || (blinkL && !visibleR) || (blinkR && !visibleL)
    }

    companion object {
        // 从最后一次实测算起，持续闭眼不能反复延长宽限期。
        const val MAX_HOLD_MS = 350L
    }
}
