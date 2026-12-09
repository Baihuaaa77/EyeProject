package com.zkyjss.eyeproject.core.camera

import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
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
    const val DEFAULT_PATCH_SIZE = 96
    const val DEFAULT_PATCH_HALF_RADIUS = 1.45f

    fun measure(bitmap: GrayImage, eye: EyeLandmarks?): OpticalEyeMeasurement? = measure(bitmap, eye, 0.75f)

    /** 旧版光码实验的全虹膜基线；保留供历史回放比较，主 App 使用 measureScreenPoint。 */
    fun measureFullIris(bitmap: GrayImage, eye: EyeLandmarks?): OpticalEyeMeasurement? = measure(bitmap, eye, 1f)

    /** 主 App 的黑屏白点分支：原像素局部峰，默认搜索范围为虹膜半径的 60%；科研模式可放宽至 0.80f 并可选采样归一化眼区。 */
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

    /**
     * 以虹膜中心为原点，双线性采样覆盖 [-halfRadius*R, +halfRadius*R] 的 size×size 归一化灰度眼区。
     * 仅约 4 KB/帧，覆盖完整虹膜及左右巩膜弧段，供 PTMF 光码解调与 OFF 水平虹膜缘圆心精修共用。
     */
    fun sampleNormalizedPatch(
        bitmap: GrayImage,
        irisCenter: Point2f,
        irisRadiusPx: Float,
        size: Int = DEFAULT_PATCH_SIZE,
        halfRadius: Float = DEFAULT_PATCH_HALF_RADIUS,
    ): NormalizedEyePatch? {
        if (size < 16 || !irisRadiusPx.isFinite() || irisRadiusPx < 5f || bitmap.width < 8 || bitmap.height < 8) return null
        val span = irisRadiusPx * halfRadius
        val x0 = floor((irisCenter.x - span).toDouble()).toInt().coerceIn(0, bitmap.width - 1)
        val y0 = floor((irisCenter.y - span).toDouble()).toInt().coerceIn(0, bitmap.height - 1)
        val x1 = (kotlin.math.ceil((irisCenter.x + span).toDouble()).toInt()).coerceIn(x0, bitmap.width - 1)
        val y1 = (kotlin.math.ceil((irisCenter.y + span).toDouble()).toInt()).coerceIn(y0, bitmap.height - 1)
        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        if (rw < 4 || rh < 4) return null
        val region = bitmap.grayRegion(x0, y0, rw, rh)
        if (region.size < rw * rh) return null

        val out = ByteArray(size * size)
        val invHalfN = 2.0f / size.toFloat()
        val maxX = (rw - 1).toFloat()
        val maxY = (rh - 1).toFloat()
        for (py in 0 until size) {
            val ny = (py + 0.5f) * invHalfN - 1.0f // [-1, +1]
            val srcY = (irisCenter.y + ny * span - y0).coerceIn(0f, maxY)
            val iy0 = srcY.toInt().coerceIn(0, rh - 1)
            val iy1 = (iy0 + 1).coerceAtMost(rh - 1)
            val fy = srcY - iy0
            val row0 = iy0 * rw
            val row1 = iy1 * rw
            val outRow = py * size
            for (px in 0 until size) {
                val nx = (px + 0.5f) * invHalfN - 1.0f
                val srcX = (irisCenter.x + nx * span - x0).coerceIn(0f, maxX)
                val ix0 = srcX.toInt().coerceIn(0, rw - 1)
                val ix1 = (ix0 + 1).coerceAtMost(rw - 1)
                val fx = srcX - ix0
                val v00 = region[row0 + ix0]
                val v10 = region[row0 + ix1]
                val v01 = region[row1 + ix0]
                val v11 = region[row1 + ix1]
                val top = v00 + (v10 - v00) * fx
                val bot = v01 + (v11 - v01) * fx
                val valInt = (top + (bot - top) * fy).roundToInt().coerceIn(0, 255)
                out[outRow + px] = valInt.toByte()
            }
        }
        return NormalizedEyePatch(size = size, halfRadius = halfRadius, pixels = out)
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
            val patch = if (captureNormalizedPatch) sampleNormalizedPatch(bitmap, iris, radius) else null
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
                normalizedPatch = patch,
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
