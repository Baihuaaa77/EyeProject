package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

/** 时间均在同一单调时钟。以真实显示回调为阶梯信号，边界帧按曝光窗积分。 */
internal class DualCodeTiming(val ticks: List<SymmetricDisplayTick>, val split: Long) {
    private fun index(t: Double): Int {
        var lo = 0
        var hi = ticks.size
        while (lo < hi) {
            val mid = (lo+hi)/2
            if (ticks[mid].timeMs <= t) lo = mid+1 else hi = mid
        }
        return lo-1
    }
    fun chipAtExposure(t: Double) = ticks.getOrNull(index(t))?.chip ?: -1
    private fun exposure(f: SymmetricObsFrame) = (1000*f.exposureSec).coerceIn(4.0,33.0)
    fun slot(f: SymmetricObsFrame, lag: Double): Int {
        val half = exposure(f)*0.5+10
        val first = index(f.timeMs-lag-half)
        val last = index(f.timeMs-lag+half)
        if (first < 0 || (first..last).any { ticks[it].slot != ticks[first].slot }) return -1
        return ticks[first].slot
    }
    fun level(f: SymmetricObsFrame, lag: Double, shift: Int): Double {
        val span = exposure(f)
        var sum = 0.0
        for (i in 0..7) {
            val idx = index(f.timeMs-lag+span*0.9*(i/7.0-0.5))
            if (idx < 0) return Double.NaN
            val tick = ticks[idx]
            sum += if (shift == 0) {
                if (tick.slot == 0) -1.0 else 1.0
            } else SymmetricDualCodeProtocol.M_SEQUENCE_BITS[(tick.chip+shift)%64]
        }
        return sum/8
    }
    /** 只用前半段的 ON−OFF 差分，先各眼估计时延后求共享分组时延。 */
    fun fit(track: EyeTrack): Double? {
        val train = track.frames.takeWhile { it.frame.timeMs < split }
        var best: Double? = null
        var energy = 0f
        for (ms in 0..60 step 4) {
            val lag = ms.toDouble()
            val on = FloatArray(N)
            val off = FloatArray(N)
            var a = 0
            var b = 0
            for (f in train) {
                val bit = level(f.frame,lag,0)
                val sum = when {
                    bit >= 0.7 -> { a++; on }
                    bit <= -0.7 -> { b++; off }
                    else -> continue
                }
                for (i in 0 until N) sum[i] += f.image[i].gray().toFloat()
            }
            if (min(a,b) < 6) continue
            val diff = dog(FloatArray(N) { on[it]/a-off[it]/b })
            val r = 0.75*track.radius
            val w = r.toInt()
            for (y in -w..w) for (x in -w..w) {
                if (x*x+y*y > r*r) continue
                val e = diff[(CY+y)*W+CX+x]
                if (e > energy) { energy = e; best = lag }
            }
        }
        return best
    }

    private fun response(rows: List<AlignedEye>, dark: FloatArray, a: XY, b: XY, local: LocalReflectionBackground? = null): DoubleArray {
        val x = Probe(a)
        val y = Probe(b)
        val raw = DoubleArray(rows.size) { i ->
            val img = rows[i].image
            local?.response(rows[i]) ?: max(x.value(img,dark),y.value(img,dark))
        }
        val median = raw.toList().mid()
        val range = 3.5*1.4826*(raw.map { abs(it-median) }.mid()+1e-6)
        return DoubleArray(rows.size) { raw[it].coerceIn(median-range,median+range) }
    }

    private fun corr(rows: List<AlignedEye>, values: DoubleArray, lag: Double, shift: Int): Double {
        var n = 0
        var sx = 0.0
        var sy = 0.0
        var xx = 0.0
        var yy = 0.0
        var xy = 0.0
        for (i in rows.indices) {
            val u = level(rows[i].frame,lag,shift)
            if (!u.isFinite()) continue
            val v = values[i]
            n++; sx += u; sy += v; xx += u*u; yy += v*v; xy += u*v
        }
        val denom = sqrt(max(0.0,n*xx-sx*sx)*max(0.0,n*yy-sy*sy))
        return if (n >= 12 && denom > 1e-8) (n*xy-sx*sy)/denom else Double.NaN
    }

    /** 选点和定时只读前半程，后半程禁止用于改选候选点。 */
    fun fitAnchors(track: EyeTrack, dark: FloatArray, a: XY, b: XY): Pair<Double, Double>? {
        val train = track.frames.takeWhile { it.frame.timeMs < split }
        if (train.size < 12) return null
        return fit(train,response(train,dark,a,b))
    }

    private fun fit(train: List<AlignedEye>, first: DoubleArray) =
        (0..60 step 4).map { it.toDouble() to corr(train,first,it.toDouble(),0) }
            .filter { it.second.isFinite() }.maxByOrNull { it.second }

    /** 前半段锁定背景方案和时延。强信号沿用旧算法，不按留出段的通过与否切换方案。 */
    fun prepare(track: EyeTrack, dark: FloatArray, a: XY, b: XY, groupingLag: Double): ReflectionFit? {
        val train = track.frames.takeWhile { it.frame.timeMs < split }
        val (lag, score) = fitAnchors(track,dark,a,b) ?: return null
        val original = ReflectionFit(lag,score,null)
        if (score >= .65) return original
        val local = LocalReflectionBackground.create(train,this,groupingLag,a,b) ?: return original
        val (adjusted, quality) = fit(train, response(train,dark,a,b,local)) ?: return original
        return if (quality >= .35 && quality > score + .05) ReflectionFit(adjusted,quality,local) else original
    }

    fun verify(track: EyeTrack, dark: FloatArray, a: XY, b: XY, prepared: ReflectionFit? = null): Verification? {
        val chosen = prepared ?: fitAnchors(track,dark,a,b)?.let { ReflectionFit(it.first,it.second,null) } ?: return null
        val (lag,fit,background) = chosen
        val held = track.frames.dropWhile { it.frame.timeMs < split }
        if (held.size < 12) return null
        val second = response(held,dark,a,b,background)
        val actual = corr(held,second,lag,0)
        val wrong = (1..63).map { corr(held,second,lag,it) }
        if (!actual.isFinite() || wrong.any { !it.isFinite() }) return null
        return Verification(lag,fit,actual,wrong.max())
    }
}

internal data class ReflectionFit(val lag: Double, val quality: Double, val background: LocalReflectionBackground?)

internal data class Verification(val lag: Double, val train: Double, val held: Double, val wrong: Double) {
    val passed get() = train >= 0.35 && held >= 0.30 && held-wrong > 0.15
}

/** 只在两处锚点算 3×3 DoG 均值，等价于全图带通后采样，避免每帧建立大数组。 */
internal class Probe(p: XY) {
    val x = p.x.roundToInt()
    val y = p.y.roundToInt()
    fun sample(img: ByteArray, shift: Int): Double {
        var sum = 0.0
        var i = 0
        for (dy in -r..r) {
            val base = (y+dy)*W+x+shift
            for (dx in -r..r) sum += kernel[i++] * img[base+dx].gray()
        }
        return sum
    }
    fun value(img: ByteArray, dark: FloatArray): Double {
        var s = 0.0
        for (d in -r..r) for (e in -r..r) {
            val index = (y+d).coerceIn(0,H-1)*W+(x+e).coerceIn(0,W-1)
            s += kernel[(d+r)*side+e+r]*(img[index].gray()-dark[index])
        }
        return s
    }
    companion object {
        const val r = 15
        const val side = 2*r+1
        private fun smooth(sigma: Double): DoubleArray {
            val g = gaussian(sigma)
            return DoubleArray(side) { i -> (-1..1).sumOf { g.getOrNull(i-r+it+g.size/2) ?: 0.0 }/3 }
        }
        val kernel = run {
            val a = smooth(0.9)
            val b = smooth(3.4)
            DoubleArray(side*side) { a[it/side]*a[it%side]-b[it/side]*b[it%side] }
        }
    }
}
