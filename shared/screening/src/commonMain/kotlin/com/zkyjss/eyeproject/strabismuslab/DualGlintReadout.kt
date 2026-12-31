package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

private const val SIDE = 27
private const val PIXELS = SIDE*SIDE
private fun radius2(i: Int): Int {
    val x = i%SIDE-13
    val y = i/SIDE-13
    return x*x+y*y
}

private val outer = (0 until PIXELS).filter { radius2(it) in 34..132 }.filterIndexed { i,_ -> i%2==0 }.toIntArray()
private val core = (0 until PIXELS).filter { radius2(it) <= 14 }.toIntArray()
private val kernel = DoubleArray(core.size) { exp(-.5*radius2(core[it])/(1.55*1.55)) }
internal val glintPrior = kernel.sum().let { sum ->
    DoubleArray(2*core.size) { .62*(if (it<core.size) .4 else .6)*kernel[it%core.size]/sum } +
        doubleArrayOf(.10,.14,.06,.08)
}

internal val Anchors.midpoint get() = (upper+lower)*.5

private fun lampKernel(p: XY): DoubleArray {
    val w = DoubleArray(PIXELS) {
        val x = it%SIDE-13-p.x
        val y = it/SIDE-13-p.y
        exp(-(x*x+y*y)/(2*1.25*1.25))
    }
    val sum = w.sum()
    for (i in w.indices) w[i] /= sum
    return w
}

/** 只从原眼区读取 27×27。外环提供背景参考，中心和相对灯位分别提供亮度与极性。 */
internal class GlintReadout(val frames: List<AlignedEye>) {
    private val filter = GlintFilter(frames)
    private val small = GlintBlur(SIDE,.73,3)
    private val large = GlintBlur(SIDE,2.8,11)
    private val pixels = FloatArray(PIXELS)
    private val values = DoubleArray(core.size)

    fun channel(points: Anchors, shifts: List<GlintShift>): GlintChannel {
        val p = points.midpoint
        val c = XY(round(p.x),round(p.y))
        val up = lampKernel(points.upper-c)
        val lo = lampKernel(points.lower-c)
        val diff = DoubleArray(PIXELS) { up[it]-lo[it] }
        val z = Array(frames.size) { DoubleArray(glintPrior.size+1) }
        val w = Array(frames.size) { DoubleArray(outer.size*2) }
        for (i in frames.indices) {
            shifts[i].read(c.x.toInt()-13,c.y.toInt()-13,SIDE,SIDE,pixels)
            val sm = small.patch(pixels)
            val hp = large.patch(pixels)
            var sign = 0.0
            for (j in pixels.indices) {
                sign += diff[j]*pixels[j]
                hp[j] = sm[j]-hp[j]
            }
            z[i][glintPrior.size] = sign
            for (band in 0..1) {
                val a = if (band==0) sm else hp
                for (j in outer.indices) w[i][j+band*outer.size] = a[outer[j]].toDouble()
                for (j in core.indices) {
                    values[j] = a[core[j]].toDouble()
                    z[i][j+band*core.size] = values[j]
                }
                z[i][2*core.size+band] = values.inner(kernel)
                values.sort()
                var sum = 0.0
                for (j in values.size-5 until values.size) sum += values[j]
                z[i][2*core.size+2+band] = sum/5
            }
        }
        return GlintChannel(filter.operator(w),z)
    }
}

/** 一次曝光八点积分。只在最终选定时延后构造完整对照码表。 */
internal class GlintExposure(time: DualCodeTiming, frames: List<AlignedEye>, val lag: Int, held: Boolean) {
    val upper = DoubleArray(frames.size)
    val lower = DoubleArray(frames.size)
    val polarity = DoubleArray(frames.size)
    val levels = Array(if (held) 64 else 1) { DoubleArray(frames.size) }
    val onSlots = if (held) Array(heldChips.size) { DoubleArray(frames.size) } else emptyArray()

    init {
        val bits = SymmetricDualCodeProtocol.M_SEQUENCE_BITS
        for (i in frames.indices) {
            val f = frames[i].frame
            val span = (1000*f.exposureSec).coerceIn(4.0,33.0)
            for (j in 0..7) {
                val t = f.timeMs-lag+span*(j*(.9/7)-.45)
                val chip = time.chipAtExposure(t)
                if (chip < 0) continue
                when (SymmetricDualCodeProtocol.PER_ON_CHIP_SLOTS[chip]) {
                    1 -> upper[i] += .125
                    2 -> lower[i] += .125
                }
                for (k in levels.indices) levels[k][i] += bits[(chip+k) and 63]*.125
                if (held && column[chip] >= 0) onSlots[column[chip]][i] += .125
            }
            polarity[i] = upper[i]-lower[i]
        }
    }

    companion object {
        private val heldChips = (32..63).filter { SymmetricDualCodeProtocol.PER_ON_CHIP_SLOTS[it]!=0 }
        private val column = IntArray(64) { heldChips.indexOf(it) }
        val truth = DoubleArray(heldChips.size) {
            if (SymmetricDualCodeProtocol.PER_ON_CHIP_SLOTS[heldChips[it]]==1) 1.0 else -1.0
        }
    }
}
