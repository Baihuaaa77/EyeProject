package com.zkyjss.eyeproject.core.camera

import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.EyeRegion
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import com.zkyjss.eyeproject.core.model.Point2f
import com.zkyjss.eyeproject.core.model.ReflexCandidate
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 眼区局部灰度分割基线。候选反光点必须通过对比度与面积检查，否则拒绝测量。
 * 瞳孔与虹膜灰度差不足时（可见光下深色虹膜很常见），改以 MediaPipe 虹膜中心（角膜缘中心）作参照：
 * Hirschberg 法本可用「映光点相对角膜缘中心」，左右眼共同的瞳孔偏心在鼻侧差中相互抵消。
 */
object EyeOpticalAlgorithm {

    fun measure(bitmap: GrayImage, eye: EyeLandmarks?): OpticalEyeMeasurement? = measure(bitmap, eye, 0.75f)

    /** 旧版光码实验的全虹膜基线；保留供历史回放比较，主 App 使用 measureScreenPoint。 */
    fun measureFullIris(bitmap: GrayImage, eye: EyeLandmarks?): OpticalEyeMeasurement? = measure(bitmap, eye, 1f)

    /** 主 App 的黑屏白点分支：原像素局部峰，默认搜索范围为虹膜半径的 60%；科研模式可放宽至 0.80f 并可选采样等比例眼区。 */
    fun measureScreenPoint(
        bitmap: GrayImage,
        eye: EyeLandmarks?,
        searchRadiusFraction: Float = ScreenGlintDetection.DEFAULT_SEARCH_RADIUS,
        expectedDiameterPx: Float? = null,
        captureNormalizedPatch: Boolean = false,
    ): OpticalEyeMeasurement? =
        measure(
            bitmap = bitmap,
            eye = eye,
            searchRadiusFraction = searchRadiusFraction,
            screenPoint = true,
            expectedDiameterPx = expectedDiameterPx,
            captureNormalizedPatch = captureNormalizedPatch,
        )

    /** 先按相机像素做面积降采样，不能按估计的虹膜直径缩放网络输入。 */
    internal fun sampleEyeRegion(bitmap: GrayImage, center: Point2f): EyeRegion? {
        if (!center.x.isFinite() || !center.y.isFinite()) return null
        val w = EyeRegion.WIDTH
        val h = EyeRegion.HEIGHT
        val scale = minOf(1f, 1920f / maxOf(bitmap.width, bitmap.height))
        val x = (center.x * scale).roundToInt() - w / 2
        val y = (center.y * scale).roundToInt() - h / 2
        val x0 = floor(x / scale).toInt()
        val y0 = floor(y / scale).toInt()
        val rw = kotlin.math.ceil((x + w) / scale).toInt() - x0
        val rh = kotlin.math.ceil((y + h) / scale).toInt() - y0
        if (x0 < 0 || y0 < 0 || x0 + rw > bitmap.width || y0 + rh > bitmap.height) return null
        val region = bitmap.grayRegion(x0, y0, rw, rh)
        if (region.size != rw * rh) return null
        val gray = ByteArray(w * h)
        if (scale == 0.5f) {
            for (j in 0 until h) for (i in 0 until w) {
                val a = 2 * (j * rw + i)
                gray[j * w + i] = ((region[a] + region[a+1] + region[a+rw] + region[a+rw+1] + 2) / 4).toByte()
            }
        } else {
            for (j in 0 until h) for (i in 0 until w) {
                val a = ((x + i + 0.5f) / scale).toInt() - x0
                val b = ((y + j + 0.5f) / scale).toInt() - y0
                gray[j * w + i] = region[b * rw + a].toByte()
            }
        }
        return EyeRegion(x, y, scale, gray)
    }

    private fun measure(
        bitmap: GrayImage,
        eye: EyeLandmarks?,
        searchRadiusFraction: Float = 0.75f,
        screenPoint: Boolean = false,
        expectedDiameterPx: Float? = null,
        captureNormalizedPatch: Boolean = false,
    ): OpticalEyeMeasurement? {
        eye ?: return null
        val iris = eye.irisPoints.firstOrNull() ?: return null
        val diameter = eye.irisDiameterPx
        // 光学测量拒判与遮盖像素证据分开：被遮后预测虹膜缩小，仍可能有足够的眼区可见性像素。
        fun reject(reason: String) = rejected(diameter, reason).copy(irisVisibilityContrast = visibilityContrast(bitmap, eye, null))
        if (diameter < 12f) return reject("虹膜像素不足")
        val radius = diameter * 0.5f
        val x0 = (iris.x - radius).roundToInt().coerceAtLeast(0)
        val x1 = (iris.x + radius).roundToInt().coerceAtMost(bitmap.width - 1)
        val y0 = (iris.y - radius).roundToInt().coerceAtLeast(0)
        val y1 = (iris.y + radius).roundToInt().coerceAtMost(bitmap.height - 1)
        if (x1 - x0 < 10 || y1 - y0 < 10) return reject("虹膜区域被裁切")

        val width = x1 - x0 + 1
        val height = y1 - y0 + 1
        val gray = bitmap.grayRegion(x0, y0, width, height)
        val central = ArrayList<Int>()
        val irisValues = ArrayList<Int>()
        for (y in 0 until height) for (x in 0 until width) {
            val d = hypot(x + x0 - iris.x, y + y0 - iris.y)
            if (d <= radius * 0.8f) irisValues.add(gray[y * width + x])
            if (d <= radius * 0.52f) central.add(gray[y * width + x])
        }
        if (central.size < 15 || irisValues.size < 30) return reject("眼区像素不足")
        central.sort(); irisValues.sort()
        val dark = central[(central.size * 0.30f).toInt()]
        val median = irisValues[irisValues.size / 2]
        val bright = irisValues[(irisValues.size * 0.90f).toInt()]
        val pupilContrast = (median - dark).toFloat()
        var pupilX = 0f; var pupilY = 0f; var pupilWeight = 0f
        for (y in 0 until height) for (x in 0 until width) {
            if (hypot(x + x0 - iris.x, y + y0 - iris.y) > radius * 0.58f) continue
            val value = gray[y * width + x]
            val weight = (dark + 8 - value).coerceAtLeast(0).toFloat()
            pupilX += (x + x0) * weight
            pupilY += (y + y0) * weight
            pupilWeight += weight
        }
        val pupil = if (pupilContrast >= 12f && pupilWeight >= 8f) Point2f(pupilX / pupilWeight, pupilY / pupilWeight) else null
        val visibility = visibilityContrast(bitmap, eye, dark)
        if (screenPoint) {
            val candidates = ScreenGlintDetection.find(
                gray = gray,
                width = width,
                height = height,
                center = Point2f(iris.x - x0, iris.y - y0),
                radius = radius,
                lid = eye.earPoints.map { Point2f(it.x - x0, it.y - y0) },
                searchRadiusFraction = searchRadiusFraction,
                expectedDiameterPx = expectedDiameterPx,
            ).map {
                it.copy(point = Point2f(it.point.x + x0, it.point.y + y0))
            }
            val best = candidates.firstOrNull()?.takeIf { it.quality >= 0.32f }
            val patch = if (captureNormalizedPatch) sampleEyeRegion(bitmap, iris) else null
            return OpticalEyeMeasurement(
                pupilCenter = pupil ?: iris,
                cornealReflex = best?.point,
                irisDiameterPx = diameter,
                pupilContrast = pupilContrast,
                reflexContrast = best?.contrast ?: 0f,
                rejectionReason = if (best == null) "未识别到可靠角膜反光点" else null,
                referenceFromIris = pupil == null,
                irisVisibilityContrast = visibility,
                reflexCandidates = candidates,
                reflexConfidence = best?.quality,
                eyeRegion = patch,
            )
        }

        // 仅接受虹膜内部很小的高亮连通域，避免把眼白、镜片反射或整屏亮斑当作角膜反光点。
        val threshold = maxOf(205, median + 55, bright - 8)
        val visited = BooleanArray(gray.size)
        var bestScore = Float.NEGATIVE_INFINITY
        var glint: Point2f? = null
        var glintContrast = 0f
        fun search(x: Int,y: Int): Boolean {
            val px = (x+x0).toFloat(); val py = (y+y0).toFloat()
            return hypot(px-iris.x,py-iris.y) <= radius*searchRadiusFraction
        }
        val queue = IntArray(gray.size)
        val maxArea = maxOf(2, (kotlin.math.PI * radius * radius * 0.10).toInt())
        for (start in gray.indices) {
            if (visited[start] || gray[start] < threshold) continue
            val sx = start % width; val sy = start / width
            if (!search(sx,sy)) continue
            var head = 0; var tail = 0
            queue[tail++] = start; visited[start] = true
            var sumX = 0f; var sumY = 0f; var sumBrightness = 0f
            while (head < tail) {
                val index = queue[head++]
                val x = index % width; val y = index / width
                sumX += x + x0; sumY += y + y0; sumBrightness += gray[index]
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val next = ny * width + nx
                    if (!visited[next] && gray[next] >= threshold && search(nx,ny)) {
                        visited[next] = true; queue[tail++] = next
                    }
                }
            }
            if (tail !in 1..maxArea) continue
            val candidate = Point2f(sumX / tail, sumY / tail)
            val brightness = sumBrightness / tail
            val contrast = brightness - median
            val score = contrast - 2f * hypot(candidate.x - iris.x, candidate.y - iris.y)
            if (contrast >= 55f && score > bestScore) {
                bestScore = score; glint = candidate; glintContrast = contrast
            }
        }
        val reason = if (glint == null) "未识别到可靠角膜反光点" else null
        return OpticalEyeMeasurement(pupil ?: iris, glint, diameter, pupilContrast, glintContrast, reason,
            referenceFromIris = pupil == null, irisVisibilityContrast = visibility,
            reflexConfidence = glint?.let { (glintContrast / 150f).coerceIn(0.15f, 0.65f) })
    }

    /**
     * 只比较同一帧的局部灰度，不保存眼区图像；反光点缺失不等于被遮盖。
     *
     * v0.9.4 双侧对称与虹膜核心均匀度约束：
     * - 分别评估虹膜鼻侧与颞侧眼白中位灰度，取较小侧对比度；
     * - 用虹膜核心 75% 分位（而非 30% 极暗值）作暗基准，并抑制核心内亮度分裂（p75 - p30 > 35）：
     *   当手指半遮盖眼睛时，一侧明亮皮肤与另一侧指缝阴影会制造出虚假高对比度，双侧取小 + 均匀度约束可将其直接归零，
     *   同时对正常睁眼（核心暗虹膜均匀，角膜反光仅占 <2% 面积不影响 75% 分位）保持零损失。
     */
    private fun visibilityContrast(bitmap: GrayImage, eye: EyeLandmarks, irisDark: Int?): Float? {
        val iris = eye.irisPoints.firstOrNull() ?: return null
        val a = eye.earPoints.getOrNull(0) ?: return null
        val b = eye.earPoints.getOrNull(3) ?: return null
        val radius = eye.irisDiameterPx * 0.5f
        if (!radius.isFinite() || radius < 3f) return null
        val x0 = minOf(a.x, b.x).roundToInt().coerceIn(0, bitmap.width - 1)
        val x1 = maxOf(a.x, b.x).roundToInt().coerceIn(0, bitmap.width - 1)
        val y0 = (iris.y - radius * 0.25f).roundToInt().coerceIn(0, bitmap.height - 1)
        val y1 = (iris.y + radius * 0.25f).roundToInt().coerceIn(0, bitmap.height - 1)
        if (x1 <= x0 || y1 <= y0) return null
        val width = x1 - x0 + 1
        val gray = bitmap.grayRegion(x0, y0, width, y1 - y0 + 1)
        val center = ArrayList<Int>()
        val leftSide = ArrayList<Int>()
        val rightSide = ArrayList<Int>()
        for (i in gray.indices) {
            val dx = (i % width + x0) - iris.x
            when {
                kotlin.math.abs(dx) <= radius * 0.52f -> center.add(gray[i])
                dx < -radius * 1.1f -> leftSide.add(gray[i])
                dx > radius * 1.1f -> rightSide.add(gray[i])
            }
        }
        if (center.size < 6 || leftSide.size < 6 || rightSide.size < 6) return null
        center.sort()
        leftSide.sort()
        rightSide.sort()
        val centerP30 = irisDark?.let { minOf(it, center[(center.size * 0.30f).toInt()]) } ?: center[(center.size * 0.30f).toInt()]
        val centerP75 = center[((center.size - 1) * 0.75f).toInt()]
        val leftMed = leftSide[leftSide.size / 2]
        val rightMed = rightSide[rightSide.size / 2]
        val minSideContrast = minOf(leftMed - centerP75, rightMed - centerP75).coerceAtLeast(0).toFloat()
        // 正常睁眼虹膜核心 p75 - p30 通常 10..27；半遮盖手指切入虹膜圆时同一区域一半阴影一半亮肤色，分裂度 > 55
        val irisSpread = (centerP75 - centerP30).coerceAtLeast(0)
        val uniformity = ((55f - irisSpread) / 20f).coerceIn(0f, 1f)
        return minSideContrast * uniformity
    }

    private fun rejected(diameter: Float, reason: String) =
        OpticalEyeMeasurement(null, null, diameter, 0f, 0f, reason)
}
