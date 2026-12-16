package com.zkyjss.eyeproject.core.domain

import com.zkyjss.eyeproject.core.model.EyeLandmarks
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Depth-from-Iris 单目测距。实际精度取决于相机有效焦距、裁切和虹膜关键点，需按设备验证。
 *
 * 原理：人眼虹膜水平直径约 11.7±0.5 mm，配合相机焦距与虹膜像素直径，
 * 由相似三角形估算镜头到人眼的距离；研究报告的误差不能直接套用到本项目或模拟器。
 *
 * 距离(mm) = 虹膜物理直径(mm) × 焦距(px) / 虹膜像素直径(px)
 */
object DepthFromIris {
    const val IRIS_DIAMETER_MM = 11.7f

    /**
     * 只传入当前可见的眼。偏航或眼睑截断时，一侧圆弧可能落在虹膜内部；
     * 双侧都有精修且宽度相差超过较大值的 10% 时，回退本帧关键点，避免过估距离。
     * 不拿遮盖眼或历史帧的尺寸修正单眼。
     */
    fun diametersPx(left: EyeLandmarks?, right: EyeLandmarks?): List<Float> {
        val l = left?.refinedIrisDiameterPx ?: 0f
        val r = right?.refinedIrisDiameterPx ?: 0f
        val conflict = l > 0f && r > 0f && minOf(l, r) < .90f * maxOf(l, r)
        if (!conflict && l > 0f && r > 0f && left != null && right != null) {
            val projection = horizontalProjection(left, right)
            return listOf(l / projection, r / projection)
        }
        return listOfNotNull(left, right).mapNotNull { eye ->
            val diameter = if (conflict) eye.irisDiameterPx else eye.distanceIrisDiameterPx
            diameter.takeIf { it.isFinite() && it > 0f }
        }
    }

    /** 用眼角连线消除图像缩放和头部平面内旋转，向同一侧看时横向投影变短。 */
    private fun offset(eye: EyeLandmarks): Float? {
        val center = eye.irisPoints.firstOrNull() ?: return null
        if (eye.earPoints.size != 6) return null
        val a = eye.earPoints[0]
        val b = eye.earPoints[3]
        val dx = b.x - a.x
        val dy = b.y - a.y
        val span2 = dx * dx + dy * dy
        if (span2 < eye.irisDiameterPx * eye.irisDiameterPx) return null
        val shift = ((center.x - (a.x + b.x) / 2) * dx + (center.y - (a.y + b.y) / 2) * dy) / span2
        return shift.takeIf { it.isFinite() && abs(it) < .25f }
    }

    private fun horizontalProjection(left: EyeLandmarks, right: EyeLandmarks): Float {
        val l = offset(left) ?: return 1f
        val r = offset(right) ?: return 1f
        if (l * r <= 0f) return 1f
        // 经验近似：用双眼共同偏移估计侧看引起的投影缩短。保留中央 6% 死区，
        // 避免近距集合或轻微晃动触发。修正上限约 7%，单眼、缺角点和冲突帧都不使用。
        val shift = (l + r) * .5f
        val sin2 = ((shift * shift - .06f * .06f) * 2.5f * 2.5f).coerceIn(0f, .13f)
        return sqrt(1f - sin2)
    }

    /** 默认全视野的输出流裁到目标宽高比后再等比缩放，焦距用裁切后的有效尺寸换算。 */
    fun focalLengthForCenterCrop(focalMm: Float, activeWidthMm: Float, activeHeightMm: Float, imageWidth: Int, imageHeight: Int): Float {
        if (!focalMm.isFinite() || focalMm <= 0f || !activeWidthMm.isFinite() || activeWidthMm <= 0f ||
            !activeHeightMm.isFinite() || activeHeightMm <= 0f || imageWidth <= 0 || imageHeight <= 0) return 0f
        val sensorLong = maxOf(activeWidthMm, activeHeightMm)
        val sensorShort = minOf(activeWidthMm, activeHeightMm)
        val longScale = maxOf(imageWidth, imageHeight) / sensorLong
        val shortScale = minOf(imageWidth, imageHeight) / sensorShort
        return focalMm * maxOf(longScale, shortScale)
    }

    /** @param irisDiameterPx 虹膜水平直径（像素） @param focalLengthPx 相机焦距（像素） */
    fun distanceCm(irisDiameterPx: Float, focalLengthPx: Float): Float {
        if (!focalLengthPx.isFinite() || !irisDiameterPx.isFinite() ||
            focalLengthPx <= 0f || irisDiameterPx <= 0f) return 0f
        return IRIS_DIAMETER_MM * (focalLengthPx / irisDiameterPx) / 10f
    }
}
