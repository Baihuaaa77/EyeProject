package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.domain.BlinkDetector
import com.zkyjss.eyeproject.core.domain.DepthFromIris
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.EyeRegion
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import kotlin.math.roundToInt

/**
 * 单眼遮盖优先使用当前帧的精修直径。精修失败时按双眼睁开期间的“测距直径 / 边缘宽度”
 * 和当前可见眼的边缘恢复同一尺度。只保留比例，不保存图像或历史距离。
 */
internal class CoverIrisScale {
    private val left = Scale()
    private val right = Scale()
    private var lastTime: Long? = null

    fun clear() {
        left.ratios.clear()
        right.ratios.clear()
        lastTime = null
    }

    fun diameters(time: Long, face: FaceMetrics?, covered: VisionEye?): List<Float> {
        if (lastTime?.let { time - it !in 0L..CoverDetector.MAX_FRAME_GAP_MS } == true) clear()
        lastTime = time
        face ?: return emptyList()

        fun visible(eye: EyeLandmarks?, optical: OpticalEyeMeasurement?, which: VisionEye): EyeLandmarks? {
            val diameter = eye?.irisDiameterPx ?: return null
            if (!diameter.isFinite() || diameter <= 0f || (BlinkDetector.ear(eye.earPoints) ?: 0f) < 0.16f) return null
            // 可见性缺测时，仅延续已知动作的未遮眼监督，不能据此学习比例或确认新动作。
            val contrast = optical?.irisVisibilityContrast
            val open = if (contrast != null) contrast.isFinite() && contrast >= 8f
                else covered != null && covered != which
            return eye.takeIf { open }
        }
        val l = visible(face.leftEye, face.leftOptical, VisionEye.LEFT)
        val r = visible(face.rightEye, face.rightOptical, VisionEye.RIGHT)
        if (l != null && r != null) {
            val pair = DepthFromIris.diametersPx(l, r)
            if (covered == null && pair.size == 2) {
                val mean = pair.average().toFloat()
                left.learn(l.irisDiameterPx, mean, face.leftOptical)
                right.learn(r.irisDiameterPx, mean, face.rightOptical)
            }
            return pair
        }
        return when {
            l != null -> listOf(left.adjust(l, face.leftOptical))
            r != null -> listOf(right.adjust(r, face.rightOptical))
            else -> emptyList()
        }
    }

    private class Scale {
        val ratios = ArrayDeque<Float>(21)

        fun learn(raw: Float, mean: Float, optical: OpticalEyeMeasurement?) {
            val width = edgeWidth(raw, optical) ?: return
            val ratio = mean / width
            if (ratio !in 0.8f..1.25f) return
            if (ratios.size == 21) ratios.removeFirst()
            ratios.addLast(ratio)
        }

        fun adjust(eye: EyeLandmarks, optical: OpticalEyeMeasurement?): Float {
            val current = eye.distanceIrisDiameterPx
            if (eye.refinedIrisDiameterPx > 0f || ratios.size < 5) return current
            val width = edgeWidth(eye.irisDiameterPx, optical) ?: return current
            val adjusted = width * ratios.sorted()[ratios.size / 2]
            return adjusted.takeIf { it / eye.irisDiameterPx in 0.8f..1.2f } ?: current
        }
    }
}

/** 在既有眼区图中央逐行寻找从暗虹膜到亮眼白的两条边，保留足够一致的较长弦，避开眼睑。 */
private fun edgeWidth(diameterPx: Float, optical: OpticalEyeMeasurement?): Float? {
    if (optical?.irisVisibilityContrast == null) return null
    val patch = optical.eyeRegion ?: return null
    val pixels = patch.pixels
    val w = EyeRegion.WIDTH
    val h = EyeRegion.HEIGHT
    val radius = diameterPx * patch.scale / 2f
    if (pixels.size != w * h || radius !in 6f..48f) return null
    val rows = (0.44f * radius).roundToInt()
    val delta = (0.10f * radius).roundToInt().coerceAtLeast(1)
    val start = (0.20f * radius).roundToInt()
    val end = (1.65f * radius).roundToInt()
    fun edge(center: Int, sign: Int): Float? {
        fun gradient(x: Int) = (pixels[center + sign * (x + delta)].toInt() and 255) -
            (pixels[center + sign * (x - delta)].toInt() and 255)
        var best = start
        var peak = 0
        for (x in start until end) {
            val contrast = gradient(x)
            if (contrast > peak) {
                peak = contrast
                best = x
            }
        }
        if (peak < 12) return null
        var sum = 0
        var weight = 0
        for (x in maxOf(start, best - delta)..minOf(end - 1, best + delta)) {
            val strength = gradient(x).coerceAtLeast(0)
            sum += x * strength
            weight += strength
        }
        return sum.toFloat() / weight
    }

    val widths = FloatArray(2 * rows + 1)
    var n = 0
    for (y in -rows..rows) {
        val center = (h / 2 + y) * w + w / 2
        val left = edge(center, -1) ?: continue
        val right = edge(center, 1) ?: continue
        val width = (left + right) / patch.scale
        if (width / diameterPx in 0.72f..1.20f) widths[n++] = width
    }
    if (n < rows) return null
    widths.sort(0, n)
    val q1 = widths[(n - 1) / 4]
    val q3 = widths[3 * (n - 1) / 4]
    return q3.takeIf { q3 - q1 <= diameterPx * 0.12f }
}
