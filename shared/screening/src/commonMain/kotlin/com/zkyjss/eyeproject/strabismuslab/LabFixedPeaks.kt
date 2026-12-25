package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 小维数加权最小二乘，退化时明确无解。每次求解只使用当前图像的累积量。 */
internal class FixedFit(private val n: Int) {
    private val a = Array(n) { DoubleArray(n + 1) }
    fun add(h: DoubleArray, y: Double, w: Double) {
        for (i in 0 until n) {
            val s = h[i] * w
            for (j in 0..i) a[i][j] += s * h[j]
            a[i][n] += s * y
        }
    }
    fun solve(ridge: Double): DoubleArray? {
        for (i in 0 until n) {
            for (j in 0 until i) a[j][i] = a[i][j]
            a[i][i] += ridge
        }
        for (i in 0 until n) {
            if (a[i][i] < 1e-8 || !a[i][i].isFinite()) return null
            for (j in i + 1 until n) {
                val t = a[j][i] / a[i][i]
                for (k in i + 1..n) a[j][k] -= t * a[i][k]
            }
        }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var r = a[i][n]
            for (j in i + 1 until n) r -= a[i][j] * x[j]
            x[i] = r / a[i][i]
        }
        return x.takeIf { it.all(Double::isFinite) }
    }
}

internal data class FixedSpot(val p: FixedPoint, val amplitude: Double, val width: Double, val score: Double)

/** 对明暗差分图检索多峰，局部模型由倾斜背景和紧凑亮斑构成。 */
internal object FixedPeaks {
    private val dx = DoubleArray(121) { (it % 11 - 5).toDouble() }
    private val dy = DoubleArray(121) { (it / 11 - 5).toDouble() }
    private val weight = DoubleArray(121) { 1 / (1 + .06 * (dx[it] * dx[it] + dy[it] * dy[it])) }

    private fun fit(d: FloatArray, index: Int, score: Double): FixedSpot? {
        val sx = index % FN
        val sy = index / FN
        val data = DoubleArray(121) { d[index + dy[it].toInt() * FN + dx[it].toInt()].toDouble() }
        val h = DoubleArray(7)
        h[2] = 1.0
        val kernel = DoubleArray(121)
        var x = 0.0
        var y = 0.0
        var s = 1.15
        var amplitude = 0.0
        for (iter in 0 until 6) {
            val plane = FixedFit(4)
            val scale = 1.0 / (s * s)
            for (j in data.indices) {
                h[0] = dx[j]
                h[1] = dy[j]
                val u = dx[j] - x
                val v = dy[j] - y
                h[3] = exp(-.5 * (u * u + v * v) * scale)
                kernel[j] = h[3]
                plane.add(h, data[j], weight[j])
            }
            val m = plane.solve(1e-6) ?: return null
            amplitude = m[3]
            if (amplitude < .5) return null
            val step = FixedFit(7)
            for (j in data.indices) {
                h[0] = dx[j]
                h[1] = dy[j]
                h[3] = kernel[j]
                val u = dx[j] - x
                val v = dy[j] - y
                val z = amplitude * h[3] * scale
                h[4] = z * u
                h[5] = z * v
                h[6] = z * (u * u + v * v)
                val r = data[j] - m[0] * dx[j] - m[1] * dy[j] - m[2] - m[3] * h[3]
                val t = r / maxOf(3.0, .2 * amplitude)
                step.add(h, r, weight[j] / sqrt(1 + t * t))
            }
            val a = step.solve(1e-5) ?: return null
            x += a[4].coerceIn(-.55, .55)
            y += a[5].coerceIn(-.55, .55)
            s = (s * exp(a[6].coerceIn(-.2, .2))).coerceIn(.65, 2.35)
            if (abs(a[4]) + abs(a[5]) + abs(a[6]) < .001) break
        }
        if (amplitude < 6 || s !in .67..2.32 || hypot(x, y) > 2.5) return null
        return FixedSpot(FixedPoint(sx + x, sy + y), amplitude, s, score)
    }

    fun find(d: FloatArray): List<FixedSpot> {
        val g = CornealCodePtmfAnalyzer.gaussianBlur(d, FN, .76)
        val score = DoubleArray(d.size)
        val ring = DoubleArray(8)
        // 八向环上第三强响应剔除条状边缘。积分图用于惩罚大片过曝光。
        val integral = DoubleArray(d.size)
        for (i in d.indices) {
            val x = i % FN
            integral[i] = d[i].toDouble() + (if (x > 0) integral[i - 1] else 0.0) +
                (if (i >= FN) integral[i - FN] else 0.0) -
                (if (i >= FN && x > 0) integral[i - FN - 1] else 0.0)
        }
        for (y in 24..71) for (x in 24..71) {
            if (hypot(x - FM, y - FM) > .68 * FR) continue
            val i = y * FN + x
            val u = x.toDouble()
            val v = y.toDouble()
            ring[0] = g.gray(u - 3.6, v)
            ring[1] = g.gray(u + 3.6, v)
            ring[2] = g.gray(u, v - 3.6)
            ring[3] = g.gray(u, v + 3.6)
            val b = 2.5455844
            ring[4] = g.gray(u - b, v - b)
            ring[5] = g.gray(u + b, v - b)
            ring[6] = g.gray(u - b, v + b)
            ring[7] = g.gray(u + b, v + b)
            ring.sort()
            val broad = (integral[i + 5 * FN + 5] + integral[i - 6 * FN - 6] -
                integral[i - 6 * FN + 5] - integral[i + 5 * FN - 6]).coerceAtLeast(0.0) / (121 * 18)
            score[i] = (g[i] - ring[5]) / (1.0 + broad * broad * broad * broad)
        }
        val maxima = score.indices.filter { i ->
            score[i] > 2.5 && (-1..1).all { v -> (-1..1).all { u -> score[i + v * FN + u] <= score[i] } }
        }.sortedByDescending { score[it] }
        val found = mutableListOf<FixedSpot>()
        for (i in maxima.take(24)) {
            if (found.any { hypot(it.p.x - i % FN, it.p.y - i / FN) < 5.0 }) continue
            val candidate = fit(d, i, score[i]) ?: continue
            if (found.none { (it.p - candidate.p).norm < 5 }) found += candidate
            if (found.size == 4) break
        }
        return found
    }

    /** 在另一折的独立码元中读取固定位置对比度，不允许跟随局部最大值。 */
    fun strength(a: FloatArray, p: FixedPoint): Double {
        val x = p.x.roundToInt()
        val y = p.y.roundToInt()
        var inner = 0.0
        var outer = 0.0
        var s = 0.0
        var t = 0.0
        for (v in y - 6..y + 6) for (u in x - 6..x + 6) {
            if (v !in 0 until FN || u !in 0 until FN) continue
            val r = (u - p.x) * (u - p.x) + (v - p.y) * (v - p.y)
            if (r >= 36) continue
            val f = exp(-r / 2)
            val g = exp(-r / 15)
            inner += f * a[v * FN + u]
            outer += g * a[v * FN + u]
            s += f
            t += g
        }
        return if (s > 0 && t > 0) inner / s - outer / t else 0.0
    }
}
