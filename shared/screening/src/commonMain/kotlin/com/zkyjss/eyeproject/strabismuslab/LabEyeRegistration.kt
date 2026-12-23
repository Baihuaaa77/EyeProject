package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 在已经裁出的虹膜块上估计平移。所有帧直接对齐定位窗的参考帧，避免串接漂移。 */
internal object LabEyeRegistration {
    data class Shift(val x: Double, val y: Double)
    data class Track(val rows: List<GlintObservationFrame>, val shifts: Map<Int, Shift>)

    private fun supported(row: GlintObservationFrame): Boolean {
        val p = row.normalizedPatch ?: return false
        return row.eyeOpen && row.irisRadiusPx >= 6 && row.irisRadiusPx.isFinite() &&
            p.size in 48..192 && p.halfRadius in 1.2f..2.0f && p.pixels.size == p.size * p.size
    }

    /** 输入和输出的 shift 是原图像素。保留原始逐帧直径，只消除相对位置抖动。 */
    fun stabilize(rows: List<GlintObservationFrame>, trainEndSec: Double): Track? {
        val train = rows.filter { it.hostTimeSec < trainEndSec && it.visible && supported(it) }
        if (train.size < 12) return null
        val radius = median(train.map { it.irisRadiusPx }) ?: return null
        val reference = train.minBy { abs(it.irisRadiusPx - radius) }
        val template = Template(reference)
        val raw = mutableMapOf<Int, Shift>()
        for (row in rows) {
            if (!row.visible || !supported(row)) continue
            val d = template.solve(row) ?: continue
            raw[row.frameIndex] = d
        }
        // 中心的绝对基准由定位窗决定。后半段绝不参与参考帧选择或位移归零。
        val base = train.mapNotNull { raw[it.frameIndex] }
        if (base.size < 12 || base.size * 3 < train.size * 2) return null
        val mx = median(base.map { it.x }) ?: return null
        val my = median(base.map { it.y }) ?: return null
        val shifts = mutableMapOf<Int, Shift>()
        val aligned = rows.map { row ->
            val d = raw[row.frameIndex] ?: return@map row.copy(visible = false, normalizedPatch = null)
            val shift = Shift(d.x - mx, d.y - my)
            if (hypot(shift.x, shift.y) > .22 * row.irisRadiusPx) {
                return@map row.copy(visible = false, normalizedPatch = null)
            }
            shifts[row.frameIndex] = shift
            val p = requireNotNull(row.normalizedPatch)
            val scale = p.size / (2.0 * p.halfRadius * row.irisRadiusPx)
            row.copy(
                irisCenterX = row.irisCenterX + shift.x,
                irisCenterY = row.irisCenterY + shift.y,
                normalizedPatch = translate(p, shift.x * scale, shift.y * scale),
            )
        }
        return Track(aligned, shifts)
    }

    /** 双线性取样。调用方限制到块内，外边界延拓只用于重采样，不提供光流证据。 */
    private fun sample(a: ByteArray, n: Int, x: Double, y: Double): Double {
        val ix = x.toInt()
        val iy = y.toInt()
        val u = x - ix
        val v = y - iy
        val i = iy * n + ix
        val top = (a[i].toInt() and 255) * (1 - u) + (a[i + 1].toInt() and 255) * u
        val bottom = (a[i + n].toInt() and 255) * (1 - u) + (a[i + n + 1].toInt() and 255) * u
        return top * (1 - v) + bottom * v
    }

    private fun translate(p: NormalizedEyePatch, dx: Double, dy: Double): NormalizedEyePatch {
        val n = p.size
        val out = ByteArray(n * n)
        val end = n - 1.000001
        for (y in 0 until n) {
            val yy = (y + dy).coerceIn(0.0, end)
            for (x in 0 until n) {
                val v = sample(p.pixels, n, (x + dx).coerceIn(0.0, end), yy)
                out[y * n + x] = v.roundToInt().toByte()
            }
        }
        return NormalizedEyePatch(n, p.halfRadius, out)
    }

    /**
     * 逆组合 Lucas–Kanade。梯度取参考帧，主用左右虹膜缘和纹理。
     * 回归时扣除两帧整体亮度差，饱和反光和大的残差不主导位移。
     */
    private class Template(val ref: GlintObservationFrame) {
        val p = requireNotNull(ref.normalizedPatch)
        val n = p.size
        val mid = (n - 1) * .5
        val radius = n / (2.0 * p.halfRadius)
        val x = DoubleArray(n * n)
        val y = DoubleArray(n * n)
        val gx = DoubleArray(n * n)
        val gy = DoubleArray(n * n)
        val gray = DoubleArray(n * n)
        var count = 0

        init {
            fun grayAt(i: Int) = (p.pixels[i].toInt() and 255).toDouble()
            for (v in 2 until n - 2 step 2) for (u in 2 until n - 2 step 2) {
                val rx = u - mid
                val ry = v - mid
                if (abs(ry) > radius * .84 || hypot(rx, ry) / radius !in .26..1.22) continue
                val i = v * n + u
                val a = (grayAt(i + 2) - grayAt(i - 2)) * .25
                val b = (grayAt(i + 2 * n) - grayAt(i - 2 * n)) * .25
                if (grayAt(i) > 216 || a * a + b * b !in 2.0..1024.0) continue
                x[count] = rx
                y[count] = ry
                gx[count] = a
                gy[count] = b
                gray[count] = grayAt(i)
                count++
            }
        }

        fun solve(row: GlintObservationFrame): Shift? {
            val img = row.normalizedPatch ?: return null
            if (count < 32 || img.size != n || img.halfRadius != p.halfRadius) return null
            val scale = ref.irisRadiusPx / row.irisRadiusPx
            if (scale !in .81..1.23) return null
            var dx = 0.0
            var dy = 0.0
            var lastStep = 0.0
            for (iteration in 0 until 9) {
                var xx = 0.0
                var xy = 0.0
                var yy = 0.0
                var bx = 0.0
                var by = 0.0
                var sx = 0.0
                var sy = 0.0
                var sd = 0.0
                var sw = 0.0
                for (i in 0 until count) {
                    val u = mid + x[i] * scale + dx
                    val v = mid + y[i] * scale + dy
                    if (u < 0 || v < 0 || u >= n - 1 || v >= n - 1) continue
                    val g = sample(img.pixels, n, u, v)
                    if (g > 230) continue
                    val d = gray[i] - g
                    val w = 1.0 / (1.0 + d * d / 625.0)
                    val a = gx[i]
                    val b = gy[i]
                    xx += w * a * a
                    xy += w * a * b
                    yy += w * b * b
                    bx += w * a * d
                    by += w * b * d
                    sx += w * a
                    sy += w * b
                    sd += w * d
                    sw += w
                }
                if (sw < count * .45 || sw < 24) return null
                xx -= sx * sx / sw
                xy -= sx * sy / sw
                yy -= sy * sy / sw
                bx -= sx * sd / sw
                by -= sy * sd / sw
                val det = xx * yy - xy * xy
                if (det <= .005 * (xx + yy) * (xx + yy) || det < 1.0) return null
                val ux = scale * (yy * bx - xy * by) / det
                val uy = scale * (xx * by - xy * bx) / det
                lastStep = hypot(ux, uy)
                dx += ux
                dy += uy
                if (hypot(dx, dy) > .28 * radius) return null
                if (lastStep < .025) break
            }
            if (lastStep > .35) return null
            return Shift(dx * row.irisRadiusPx / radius, dy * row.irisRadiusPx / radius)
        }
    }
}
