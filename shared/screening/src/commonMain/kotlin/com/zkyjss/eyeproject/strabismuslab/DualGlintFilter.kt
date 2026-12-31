package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

/** 双灯读出专用的小矩阵，按行连续存放。前段和留出段各自建立滤波器。 */
internal typealias GlintMatrix = Array<DoubleArray>

internal fun DoubleArray.inner(b: DoubleArray): Double {
    var s = 0.0
    for (i in indices) s += this[i]*b[i]
    return s
}

internal fun DoubleArray.normalized(): DoubleArray {
    val mean = average()
    for (i in indices) this[i] -= mean
    val norm = max(1e-6,sqrt(inner(this)))
    for (i in indices) this[i] /= norm
    return this
}

internal fun GlintMatrix.project(v: DoubleArray) = DoubleArray(size) { this[it].inner(v) }

private fun GlintMatrix.product(b: GlintMatrix) = Array(size) { i ->
    val row = DoubleArray(b[0].size)
    for (k in b.indices) {
        val v = this[i][k]
        val r = b[k]
        for (j in r.indices) row[j] += v*r[j]
    }
    row
}

private fun DoubleArray.middleValue(): Double {
    sort()
    return .5*(this[(size-1)/2]+this[size/2])
}

private fun GlintMatrix.clipOutliers(): GlintMatrix {
    val s = DoubleArray(size)
    for (j in first().indices) {
        for (i in indices) s[i] = this[i][j]
        val m = s.middleValue()
        for (i in indices) s[i] = abs(this[i][j]-m)
        val d = 1.4826*3.5*s.middleValue()+.01
        for (row in this) row[j] = row[j].coerceIn(m-d,m+d)
    }
    return this
}

private fun GlintMatrix.subtractMeans() {
    for (j in first().indices) {
        var sum = 0.0
        for (row in this) sum += row[j]
        val mean = sum/size
        for (row in this) row[j] -= mean
    }
}

/** 两处正规方程都带正则项。Cholesky 分解后原位解多个右端项，避免显式求逆。 */
private fun solvePositive(a: GlintMatrix, b: GlintMatrix) {
    for (i in a.indices) {
        val row = a[i]
        val rhs = b[i]
        for (j in 0 until i) {
            val prev = a[j]
            var v = row[j]
            for (k in 0 until j) v -= row[k]*prev[k]
            val gain = v/prev[j]
            row[j] = gain
            val r = b[j]
            for (k in rhs.indices) rhs[k] -= gain*r[k]
        }
        var d = row[i]
        for (k in 0 until i) d -= row[k]*row[k]
        row[i] = sqrt(d)
        for (k in rhs.indices) rhs[k] /= row[i]
    }
    for (i in a.indices.reversed()) {
        val rhs = b[i]
        for (j in i+1 until a.size) {
            val gain = a[j][i]
            val r = b[j]
            for (k in rhs.indices) rhs[k] -= gain*r[k]
        }
        for (k in rhs.indices) rhs[k] /= a[i][i]
    }
}

internal class GlintFilter(frames: List<AlignedEye>) {
    private val high = Array(frames.size) { i ->
        val h = DoubleArray(frames.size) { j ->
            val dt = (frames[i].frame.timeMs-frames[j].frame.timeMs)/185.0
            exp(-.5*dt*dt)
        }
        val gain = -.76/h.sum()
        for (j in h.indices) h[j] = gain*h[j]-.24/h.size
        h[i] += 1
        h
    }

    /** 外圈估计时域噪声，读出、正确码、全部错位码和灯序共用同一个算子。 */
    fun operator(outer: GlintMatrix): GlintMatrix {
        val x = high.product(outer.clipOutliers())
        val n = x.size
        val dim = x[0].size
        for (j in 0 until dim) {
            var mean = 0.0
            for (row in x) mean += row[j]
            mean /= n
            var variance = 0.0
            for (row in x) variance += (row[j]-mean)*(row[j]-mean)
            val scale = 1/(sqrt(variance/n)+3)
            for (row in x) row[j] *= scale
        }
        val a = Array(n) { i -> DoubleArray(n) { j ->
            if (j > i) 0.0 else 2.5*x[i].inner(x[j])/dim + if (j==i) 1.0 else 0.0
        } }
        val op = Array(n) { high[it].copyOf() }
        solvePositive(a,op)
        op.subtractMeans()
        return op
    }
}

/** 亮度特征、上下灯极性一起处理，极性不参与亮度权重拟合。 */
internal class GlintChannel(val op: GlintMatrix, samples: GlintMatrix) {
    private val columns = op.product(samples.clipOutliers()).let { y ->
        Array(y.first().size) { j -> DoubleArray(y.size) { y[it][j] }.normalized() }
    }
    val polarity = columns.last()
    fun response(coef: DoubleArray): DoubleArray {
        val out = DoubleArray(op.size)
        for (j in coef.indices) {
            val col = columns[j]
            for (i in out.indices) out[i] += col[i]*coef[j]
        }
        return out
    }

    fun fit(bright: DoubleArray, prior: DoubleArray): DoubleArray {
        val n = prior.size
        val rhs = Array(n) { doubleArrayOf(columns[it].inner(bright)) }
        val w = DoubleArray(n) {
            val r = max(0.0,rhs[it][0])
            prior[it]*(.05+r*r)
        }
        val a = Array(n) { i -> DoubleArray(n) { j ->
            if (j > i) 0.0 else columns[i].inner(columns[j]) + if (i==j) 1.6 else 0.0
        } }
        solvePositive(a,rhs)
        val total = w.sum()
        val norm = rhs.sumOf { abs(it[0]) }+1e-6
        return DoubleArray(n) { .5*w[it]/total+.5*rhs[it][0]/norm }
    }
}
