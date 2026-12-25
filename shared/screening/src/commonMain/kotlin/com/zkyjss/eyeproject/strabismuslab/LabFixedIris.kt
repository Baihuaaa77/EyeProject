package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** 两侧和下缘等角度取样，避开上睑。粗圆、亮暗敏感性和双眼法向复算都不回填主读数。 */
internal object FixedIris {
    private val rays = (-30..210 step 3).map { FixedPoint(cos(it * PI / 180), sin(it * PI / 180)) }
    private val center = FixedPoint(FM, FM)
    private data class Circle(val p: FixedPoint, val r: Double)
    private class Gradient(image: FloatArray) {
        val x = FloatArray(image.size)
        val y = FloatArray(image.size)
        val threshold: Double
        init {
            val a = CornealCodePtmfAnalyzer.gaussianBlur(image, FN, FR * .034)
            val samples = DoubleArray(a.size)
            var n = 0
            for (v in 1 until FN - 1) for (u in 1 until FN - 1) {
                val i = v * FN + u
                x[i] = (a[i - FN + 1] + 2 * a[i + 1] + a[i + FN + 1] -
                    a[i - FN - 1] - 2 * a[i - 1] - a[i + FN - 1]) * .125f
                y[i] = (a[i + FN - 1] + 2 * a[i + FN] + a[i + FN + 1] -
                    a[i - FN - 1] - 2 * a[i - FN] - a[i - FN + 1]) * .125f
                if (v > FM - .44 * FR && hypot(u - FM, v - FM) / FR in .58..1.37)
                    samples[n++] = hypot(x[i].toDouble(), y[i].toDouble())
            }
            samples.sort(0, n)
            threshold = maxOf(2.0, samples[n * 9 / 10])
        }
        fun evidence(q: Circle, dir: FixedPoint, offset: Double = 0.0): Double {
            val u = q.p.x + dir.x * (q.r + offset)
            val v = q.p.y + dir.y * (q.r + offset)
            if (u < 1 || u >= FN - 2 || v < 1 || v >= FN - 2) return 0.0
            val gx = x.gray(u, v)
            val gy = y.gray(u, v)
            val normal = gx * dir.x + gy * dir.y
            if (normal <= 0.0) return 0.0
            val mag = sqrt(gx * gx + gy * gy)
            return (normal / threshold).coerceAtMost(1.5) *
                ((normal - .70 * mag) / (.30 * mag + .03)).coerceIn(0.0, 1.0)
        }
    }

    /** 多尺度全局搜索，三扇区限幅投票。和局部优化独立启动，不能靠单个强边缘通过。 */
    private fun coarse(g: Gradient): Circle? {
        var seed = Circle(center, FR)
        var best = 0.0
        for (step in listOf(.065, .03, .01)) {
            val m = if (step == .065) 6 else if (step == .03) 4 else 3
            val my = if (m == 6) 7 else m
            val mr = if (m == 6) 4 else m - 1
            val base = seed
            best = 0.0
            for (i in -m..m) for (j in -my..my) for (k in -mr..mr) {
                val r = base.r + k * step * FR
                if (r !in .68 * FR..1.31 * FR) continue
                val q = Circle(base.p + FixedPoint(i * step * FR, j * step * FR), r)
                var left = 0.0
                var right = 0.0
                var lower = 0.0
                for (idx in rays.indices) {
                    val a = g.evidence(q, rays[idx]).coerceAtMost(1.0)
                    when {
                        idx < 27 -> right += a
                        idx >= 54 -> left += a
                        else -> lower += a
                    }
                }
                val score = (.8 * (left + right + lower) / 81 + .2 * minOf(left, right) / 27) * r / FR
                if (score > best) {
                    best = score
                    seed = q
                }
            }
        }
        return seed.takeIf { best >= .12 }
    }

    /** 径向残差的一阶谐波给圆心增量，独立常数项吸收半径变化。 */
    private fun local(g: Gradient, initial: Circle): Pair<Circle, Int> {
        var q = initial
        var support = 0
        val vector = doubleArrayOf(0.0, 0.0, 1.0)
        val gaussian = DoubleArray(31) { exp(-.5 * (it - 15) * (it - 15) / 67.24) }
        for (pass in 0 until 6) {
            val eq = FixedFit(3)
            val counts = IntArray(3)
            for ((i, ray) in rays.withIndex()) {
                var sum = 0.0
                var total = 0.0
                var peak = 0.0
                for (k in -15..15) {
                    val offset = .01 * FR * k
                    val response = g.evidence(q, ray, offset)
                    val w = response * response * gaussian[k + 15]
                    total += w
                    sum += w * offset
                    peak = maxOf(peak, w)
                }
                if (total < .02) continue
                val d = sum / total
                val t = d / (.058 * FR)
                val w = minOf(1.0, peak) / (1 + t * t)
                if (w > .12) counts[i / 27]++
                vector[0] = ray.x
                vector[1] = ray.y
                eq.add(vector, d, w)
            }
            support = counts.sum()
            if (counts[0] < 3 || counts[2] < 3 || support < 14) return q to 0
            val a = eq.solve(.08) ?: return q to 0
            // 下缘完全不可见时锁定纵向，保留弱证据标记。
            val step = .035 * FR
            val delta = FixedPoint(a[0].coerceIn(-step, step), if (counts[1] >= 3) a[1].coerceIn(-step, step) else 0.0)
            q = Circle(q.p + delta, q.r + a[2].coerceIn(-step, step))
            if (counts[1] < 3) support = -support
            if (delta.norm < .01 && abs(a[2]) < .01) break
        }
        return q to support
    }

    internal data class Profile(val rows: List<DoubleArray>)
    internal data class Review(val iris: LabIrisReview, val profile: Profile)

    fun review(stack: FixedStack, fx: Double): Review {
        val field = FixedGlare.clean(stack.bright, stack.dark)
        val cleaned = Gradient(field.pixels)
        val dark = Gradient(stack.dark)
        val independent = coarse(dark)?.let { local(dark, it).first }
        val base = Circle(center, FR)
        val seed = coarse(cleaned)
        val (main, n) = if (seed == null) base to 0 else local(cleaned, seed)
        val trusted = n != 0 && abs(main.r / FR - 1) <= .32 && (main.p - center).norm < FR * .62
        val q = main
        val contrast = if (stack.on.size >= 2) {
            val (bright, count) = local(Gradient(stack.bright), q)
            if (count != 0 && independent != null) (bright.p - independent.p).norm / FR else null
        } else null
        val scale = stack.radius / FR
        val warnings = buildList {
            if (!trusted) add("IRIS_UNRESOLVED")
            if (n < 20 || independent == null) add("IRIS_WEAK_ARC")
            if (stack.registered == 0) add("IRIS_REGISTRATION")
            if (independent != null) {
                if (abs(independent.r / FR - 1) > .2 || (q.p - independent.p).norm > .12 * FR)
                    add("IRIS_DARK_DISAGREEMENT")
                val nominal = fx * CornealOptics3D.CORNEA_DIAMETER_MM / 660.0
                if (nominal > 1 && abs(independent.r * scale / nominal - 1) > .2) add("IRIS_SCALE")
            }
            if (contrast == null || contrast > .045) add("IRIS_PHASE")
        }
        val iris = LabIrisReview(stack.origin.x, stack.origin.y, stack.radius,
            (q.p.x - FM) * scale, (q.p.y - FM) * scale,
            independent?.let { (it.p.x - FM) * scale }, independent?.let { (it.p.y - FM) * scale },
            independent?.let { it.r * scale }, abs(n), contrast, stack.registered, warnings,
            stack.lowContrastFrames, field.fraction)
        val profile = Profile(rays.map { dir ->
            DoubleArray(41) { k -> cleaned.evidence(q, dir, q.r * .008 * (k - 20)) }
        })
        return Review(iris, profile)
    }

    /** 仅在双眼共同可见的方向配对。两条剖面的相关位移按方向拟合，返回半径单位的相对圆心差。 */
    fun normalCheck(left: Profile, right: Profile): FixedPoint? {
        val fit = FixedFit(3)
        val counts = IntArray(3)
        fun correlation(a: DoubleArray, b: DoubleArray, shift: Int): Double {
            var x = 0.0
            var y = 0.0
            var xx = 0.0
            var yy = 0.0
            var xy = 0.0
            for (j in 10..30) {
                val p = a[j + shift]
                val q = b[j]
                x += p
                y += q
                xx += p * p
                yy += q * q
                xy += p * q
            }
            return (xy - x * y / 21) / sqrt((xx - x * x / 21 + .01) * (yy - y * y / 21 + .01))
        }
        for ((i, ray) in rays.withIndex()) {
            val a = left.rows[i]
            val b = right.rows[i]
            if (minOf(a.max(), b.max()) < .35) continue
            val s = DoubleArray(19) { (correlation(a, b, it - 9) + correlation(b, a, 9 - it)) * .5 }
            val j = s.indices.maxBy { s[it] }
            if (j == 0 || j == 18 || s[j] < .60) continue
            val dx = .5 * (s[j + 1] - s[j - 1]) / maxOf(1e-6, 2 * s[j] - s[j - 1] - s[j + 1])
            fit.add(doubleArrayOf(ray.x, ray.y, 1.0), (j - 9 + dx.coerceIn(-1.0, 1.0)) * .008, s[j] * s[j])
            counts[i / 27]++
        }
        if (counts.any { it < 3 } || counts.sum() < 15) return null
        val d = fit.solve(.08) ?: return null
        return FixedPoint(d[0], d[1])
    }
}
