package com.zkyjss.eyeproject.core.camera

import com.zkyjss.eyeproject.core.model.Point2f
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 用彩色相机的灰度小图定位虹膜与眼白的交界。只量横向两段弧，避开上下眼睑。
 * 关键点约束搜索区域，不把模型给出的直径当作可见宽度。每眼独立，遮盖时无需另一眼。
 * 输出 0 表示像素证据不足，不表示当前距离为零。此处不读取焦距、目标距离或历史帧。
 */
internal object IrisBoundary {
    private const val ROWS = 9
    private const val MIN_CONTRAST = 12f

    fun diameter(image: GrayImage, center: Point2f, predicted: Float): Float =
        measure(image, center, predicted)?.width ?: 0f

    data class Bounds(val width: Float, val centerX: Float)

    /**
     * 遮住另一眼时，可见眼的模型中心也可能偏移。向左右各试一次，只接受唯一的双边界解。
     * 不用映光位置引导搜索，避免把待测偏移拉向零。此处的宽度不回填测距。
     */
    fun recoverForCalibration(image: GrayImage, center: Point2f, predicted: Float): Bounds? {
        if (predicted !in 12f..384f) return null
        fun recover(offset: Float): Bounds? {
            val shifted = center.copy(x = center.x + offset * predicted)
            val b = measure(image, shifted, predicted) ?: return null
            if (abs(b.centerX - center.x) > .24f * predicted || b.width / predicted !in .84f..1.07f) return null
            return b
        }
        val left = recover(-.16f)
        val right = recover(.16f)
        return if (left != null && right != null) null else left ?: right
    }

    fun measure(image: GrayImage, center: Point2f, predicted: Float): Bounds? {
        if (predicted !in 12f..384f || !center.x.isFinite() || !center.y.isFinite()) return null
        val halfWidth = ceil(.72f * predicted).toInt() + 3
        val halfHeight = ceil(.28f * predicted).toInt() + 2
        if (center.x < halfWidth || center.y < halfHeight ||
            center.x >= image.width - halfWidth || center.y >= image.height - halfHeight) return null
        val x0 = center.x.toInt() - halfWidth
        val y0 = center.y.toInt() - halfHeight
        val w = 2 * halfWidth + 1
        val h = 2 * halfHeight + 1
        val pixels = image.grayRegion(x0, y0, w, h)
        if (pixels.size != w * h) return null
        val x = center.x - x0
        val y = center.y - y0
        val radius = .47f * predicted
        val span = max(1f, predicted * .035f)
        val range = ceil(.16f * predicted).toInt()
        val scores = FloatArray(2 * range + 1)
        val rows = IntArray(ROWS)
        val shift = FloatArray(ROWS)
        var best = 0f
        var bounds: Bounds? = null

        // 先沿圆弧汇总亮度变化，再定位峰值。单行的高光不应代替整段边界。
        fun pixel(row: Int, xx: Float): Float {
            val col = xx.toInt()
            val v = pixels[row + col]
            return v + (pixels[row + col + 1] - v) * (xx - col)
        }
        fun peak(sign: Int): Int {
            var strongest = 0f
            var index = -1
            for (i in scores.indices) {
                val offset = radius + i - range
                var support = 0
                var total = 0f
                for (j in 0 until ROWS) {
                    val xx = x + sign * (offset - shift[j])
                    val delta = pixel(rows[j], xx + sign * span) - pixel(rows[j], xx - sign * span)
                    if (delta >= 6f) support++
                    total += delta.coerceIn(-20f, 140f)
                }
                scores[i] = total / ROWS
                if (support >= 6 && scores[i] > strongest) {
                    index = i
                    strongest = scores[i]
                }
            }
            return if (index <= 0 || index >= scores.lastIndex || strongest < MIN_CONTRAST) -1 else index
        }
        fun position(index: Int): Float {
            // 高分辨率图像上的陡峭边缘会形成等高平台，取平台中心，避免总选内侧。
            var last = index
            while (last < scores.lastIndex && scores[last + 1] == scores[index]) last++
            if (last > index) return radius + (index + last) * .5f - range
            val a = scores[index - 1]
            val b = scores[index]
            val c = scores[index + 1]
            val curvature = 2 * b - a - c
            val subpixel = if (curvature > 0f) ((c - a) / (2f * curvature)).coerceIn(-.5f, .5f) else 0f
            return radius + index - range + subpixel
        }

        for (dy in -2..2) {
            val cy = y + dy * predicted * .05f
            for (j in 0 until ROWS) {
                val yy = (cy + (j - ROWS / 2) * predicted * .04f).roundToInt()
                rows[j] = yy * w
                // 圆弧近似，补偿非中心行的弦比直径短。
                shift[j] = (yy - cy) * (yy - cy) / (2f * radius)
            }
            val left = peak(-1)
            if (left < 0) continue
            val l = position(left)
            val strength = scores[left]
            val right = peak(1)
            if (right < 0) continue
            val r = position(right)
            val d = l + r
            if (d / predicted !in .82f..1.10f || abs(l - r) > .24f * predicted) continue
            val score = strength + scores[right] - .4f * abs(strength - scores[right])
            if (score > best) {
                best = score
                bounds = Bounds(d, center.x + (r - l) * .5f)
            }
        }
        return bounds
    }
}
