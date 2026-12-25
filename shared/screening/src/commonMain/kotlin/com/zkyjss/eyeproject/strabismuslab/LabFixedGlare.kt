package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.abs
import kotlin.math.roundToInt

/** 只在虹膜拟合支路抑制大面积同步高光。映光支路仍然使用完整的原始亮暗差。 */
internal object FixedGlare {
    data class Field(val pixels: FloatArray, val fraction: Double)

    private fun middle(values: FloatArray, n: Int = values.size): Float {
        values.sort(0, n)
        return (values[(n - 1) / 2] + values[n / 2]) * .5f
    }

    fun clean(on: FloatArray, off: FloatArray): Field {
        val delta = FloatArray(on.size) { on[it] - off[it] }
        val d = CornealCodePtmfAnalyzer.gaussianBlur(delta, FN, .065 * FR)
        val med = middle(d.copyOf())
        val threshold = maxOf(12f, med + 4f * 1.4826f * middle(FloatArray(d.size) { abs(d[it] - med) }))
        val visited = BooleanArray(d.size)
        val queue = IntArray(d.size)
        val mask = FloatArray(d.size)
        var covered = 0
        val radius = (.12 * FR).roundToInt()
        for (i in d.indices) {
            if (visited[i] || d[i] <= threshold) continue
            queue[0] = i
            visited[i] = true
            var head = 0
            var size = 1
            while (head < size) {
                val pixel = queue[head++]
                val x = pixel % FN
                val y = pixel / FN
                for (v in maxOf(0, y - 1)..minOf(FN - 1, y + 1)) {
                    for (u in maxOf(0, x - 1)..minOf(FN - 1, x + 1)) {
                        val index = v * FN + u
                        if (!visited[index] && d[index] > threshold) {
                            visited[index] = true
                            queue[size++] = index
                        }
                    }
                }
            }
            if (size <= .065 * FR * FR) continue
            covered += size
            for (j in 0 until size) {
                val x = queue[j] % FN
                val y = queue[j] / FN
                for (v in -radius..radius) for (u in -radius..radius) {
                    if (u * u + v * v <= radius * radius && x + u in 0 until FN && y + v in 0 until FN)
                        mask[(y + v) * FN + x + u] = 1f
                }
            }
        }
        if (covered == 0) return Field(on, 0.0)
        val alpha = CornealCodePtmfAnalyzer.gaussianBlur(mask, FN, .045 * FR)
        val samples = FloatArray(on.size)
        var n = 0
        for (i in samples.indices) if (alpha[i] < .05f) samples[n++] = delta[i]
        val shift = if (n > .1 * on.size) middle(samples, n) else 0f
        return Field(FloatArray(on.size) { on[it] + alpha[it] * (shift - delta[it]) }, covered.toDouble() / on.size)
    }
}
