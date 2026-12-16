package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement

internal const val LOWER_PHONE = "请尝试把手机拿低一些，并微微低头"
internal const val CHANGE_LIGHT = "请尝试到光线均匀处重新测试"
internal const val RETRIED_STAGE = "重测前的记录"

internal fun distanceMessage(distance: Float, target: Float, good: Boolean, visible: Boolean) = when {
    distance <= 0f || !distance.isFinite() -> "请正对手机"
    !good && distance < target -> "距离过近，请拿远一点"
    !good -> "距离过远，请拿近一点"
    !visible -> "请正对手机，露出双眼"
    else -> "请保持稳定，即将自动重测"
}

/** 跟踪使用上灯参考系。光学反演仍用原始像素和实际光源位置。 */
internal fun LabFrameLog.cameraForLamp(camera: LabCameraIntrinsics): LabCameraIntrinsics =
    if ((coverLeftShiftPx ?: 0.0) > 0.0 || (coverRightShiftPx ?: 0.0) > 0.0)
        camera.copy(lightOffsetYMm = camera.lightOffsetYMm + CodedCover.SEPARATION_MM) else camera

/** 只检测持续缺点。静止干扰光可能很亮，最终仍要检查真实时序、错码和空间位置。 */
internal class GlintWatch {
    private class Watch {
        var first = 0L
        var last = 0L
        var count = 0
        var lastChip = -1
        var chips = 0

        fun clear() { count = 0; chips = 0; lastChip = -1 }

        fun missed(time: Long, chip: Int, seen: Boolean): Boolean {
            if (seen || time - last > 1_200L || time <= last) clear()
            last = time
            if (seen) return false
            if (count++ == 0) first = time
            if (lastChip != chip) { chips++; lastChip = chip }
            return time - first >= 2_400L && count >= 12 && chips >= 4
        }
    }

    private val left = Watch()
    private val right = Watch()

    fun clear() { left.clear(); right.clear() }

    fun missing(time: Long, chip: Int, cover: Boolean, leftSeen: Boolean, rightSeen: Boolean): Boolean {
        // 遮盖时不向被遮眼索要映光，换手或眨眼不足以触发。
        val l = left.missed(time, chip, leftSeen || cover && rightSeen)
        val r = right.missed(time, chip, rightSeen || cover && leftSeen)
        return l || r
    }

    fun visible(eye: OpticalEyeMeasurement?): Boolean = eye?.cornealReflex != null ||
        eye?.reflexCandidates?.any { it.quality >= .17f && it.contrast >= 14f && it.snr >= 6f } == true
}
