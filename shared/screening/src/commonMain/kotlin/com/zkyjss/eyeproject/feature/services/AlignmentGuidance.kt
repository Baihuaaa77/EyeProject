package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import com.zkyjss.eyeproject.strabismuslab.SymmetricStageAnalysis
import kotlin.math.abs

internal object AlignmentGuidance {
    const val LOWER = "请尝试把手机拿低一些，并微微低头"
    const val LIGHT = "请尝试到光线均匀处重新测试"
    const val COVER = "请移开遮盖，重新按提示遮眼"
    const val CAMERA = "请正对手机，露出双眼"
    const val STEADY = "请稳住手机，再测本环节"
    const val CHECK = "正在检查眼位数据"

    fun distance(cm: Float): String = when {
        cm <= 0f || !cm.isFinite() -> "请正对手机"
        StrabismusProtocol.cameraDistanceOk(cm) -> "请保持稳定，即将自动重测"
        cm < StrabismusProtocol.DISTANCE_CM -> "距离过近，请拿远一点"
        else -> "距离过远，请拿近一点"
    }

    /** 零位来自后续遮盖，不能提前要求 calibrated 或使用未标定的旧水平差。 */
    fun problem(stage: SymmetricStageAnalysis?): String? {
        if (stage == null || !stage.bothCodeVerified || !stage.bothSpatialVerified ||
            stage.effectiveFrames < 12) return LOWER
        val upper = stage.vergenceL1
        val lower = stage.vergenceL2
        if (upper == null || lower == null || !upper.isFinite() || !lower.isFinite() ||
            abs(upper - lower) > 6 || !stage.vde3dPrism.isFinite() ||
            stage.sigmaGeomHdePrism?.let { it.isFinite() && it >= 0 } != true ||
            stage.sigmaGeomVdePrism?.let { it.isFinite() && it >= 0 } != true) return STEADY
        return null
    }
}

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
