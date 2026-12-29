package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.OpticalEyeMeasurement
import kotlin.math.*

/** 左右眼均以鼻侧为正。共同转动的符号相反，先在角度域相加，再扣除独立单眼零位。 */
internal data class HorizontalZero(val left: Double, val right: Double, val noise: Double) {
    fun correct(vergence: Double): Double? {
        val angle = atan(vergence / 100) - atan(left / 100) - atan(right / 100)
        return if (vergence.isFinite() && abs(angle) < PI / 2) 100 * tan(angle) else null
    }
}

internal data class MonoHold(val leftVisible: Boolean, val from: Long, val until: Long)
internal data class EyeCode(val lag: Int, val train: Double, val held: Double, val wrong: Double) {
    val verified get() = train >= .35 && held >= .30 && held - wrong > .15
}
internal data class CoverResult(val left: EyeCode?, val right: EyeCode?, val zero: HorizontalZero?) {
    val verified get() = left?.verified == true && right?.verified == true
}

/** 上下两灯分时发光，遮盖阶段不插入全灭码元。验码使用相机实测的垂直位移。 */
internal class CodedCover {
    companion object {
        const val CHIP_MS = 125L
        const val SCHEME = "vertical-m15-125ms"
        // 四位最大长度序列。码元编号保持递增，跨周期也需上报显示时间。
        private const val BITS = "111100010011010"
        fun high(chip: Int) = chip >= 0 && BITS[chip % BITS.length] == '1'
        fun slot(chip: Int) = when { chip < 0 -> 0; high(chip) -> 1; else -> 2 }
    }

    private data class Tick(val time: Long, val chip: Int)
    private data class Sample(val time: Long, val capture: Long, val signal: Double, val upper: Double?, val lower: Double?)
    /** 只使用已绘制且整个曝光窗属于同一光源的帧。在线跟踪使用看近实测延迟。 */
    fun position(capture: Long, lagMs: Double, exposureSec: Double): Int? =
        chipAt(capture, lagMs, exposureSec)?.let { slot(it) }

    fun chipAt(capture: Long, lagMs: Double?, exposureSec: Double): Int? {
        if (lagMs == null) return null
        if (lagMs !in 0.0..96.0 || !exposureSec.isFinite() || exposureSec <= 0.0) return null
        val t = capture - lagMs.roundToLong()
        val edge = ceil(exposureSec * 500).toLong() + 5L
        val index = ticks.binarySearchBy(t) { it.time }.let { if (it >= 0) it else -it-2 }
        val tick = ticks.getOrNull(index) ?: return null
        val current = slot(tick.chip)
        val previous = ticks.getOrNull(index-1)
        val next = ticks.getOrNull(index+1)
        if (edge >= CHIP_MS / 2 || t - tick.time >= CHIP_MS) return null
        if (t - tick.time < edge && (previous?.chip != tick.chip-1 || slot(previous.chip) != current)) return null
        if (t + edge >= (next?.time ?: tick.time + CHIP_MS) &&
            (next?.chip != tick.chip+1 || slot(next.chip) != current)) return null
        return tick.chip
    }

    private val ticks = mutableListOf<Tick>()
    private val left = mutableListOf<Sample>()
    private val right = mutableListOf<Sample>()

    // 独立于按灯位追踪的眼动轨迹。验码前只知道看近双灯的中点，不知道当前亮哪盏灯。
    private val leftBlind = CoverGlintTrack()
    private val rightBlind = CoverGlintTrack()
    fun clear() { ticks.clear(); left.clear(); right.clear(); leftBlind.clear(); rightBlind.clear() }

    fun independentSpot(time: Long, isLeft: Boolean, eye: EyeLandmarks?, raw: OpticalEyeMeasurement?,
                        reference: SymmetricEyeSolution?): OpticalEyeMeasurement? {
        if (raw == null || reference == null) return raw
        if (raw.reflexCandidates.isEmpty()) return null
        val center = eye?.irisPoints?.firstOrNull() ?: return null
        val tracker = if (isLeft) leftBlind else rightBlind
        val spot = tracker.select(time,center,raw.irisDiameterPx,
            (reference.glint1RelX + reference.glint2RelX) / 2,
            (reference.glint1RelY + reference.glint2RelY) / 2, raw.reflexCandidates) ?: return null
        return raw.copy(cornealReflex = spot.point, reflexConfidence = spot.quality, reflexContrast = spot.contrast,
            reflexCodeMatched = false, rejectionReason = null)
    }

    fun display(time: Long, chip: Int) {
        val last = ticks.lastOrNull()
        if (chip >= 0 && ticks.size < 1500 && (last == null || (last.chip < chip && last.time < time))) {
            ticks += Tick(time, chip)
        }
    }

    fun observe(
        time: Long, capture: Long, isLeft: Boolean, eye: EyeLandmarks?, optical: OpticalEyeMeasurement?,
        camera: LabCameraIntrinsics, nasalSign: Double, rollDeg: Float?,
    ) {
        val iris = eye?.irisPoints?.firstOrNull() ?: return
        val glint = optical?.cornealReflex ?: return
        if (optical.rejectionReason != null || (optical.irisVisibilityContrast ?: 0f) < 8f) return
        val center = eye.refinedIrisCenterX
        val diameter = optical.irisDiameterPx.toDouble()
        if (diameter !in 12.0..400.0) return
        val signal = (iris.y - glint.y) / diameter
        fun angle(offset: Double): Double? {
            if (center == null || rollDeg == null || abs(rollDeg) > 15f) return null
            return CornealOptics3D.monocularZero(center.toDouble(), iris.y.toDouble(),
                eye.calibrationIrisDiameterPx.toDouble(), glint.x.toDouble(), glint.y.toDouble(),
                camera.copy(lightOffsetYMm = offset), if (isLeft) nasalSign else -nasalSign, rollDeg * PI / 180)
        }
        // 零位在实测时延拟合后选灯。不能先按预期灯位筛选再拿同一批点证明光码成立。
        add(time, capture, isLeft, signal, angle(SymmetricDualCodeProtocol.POS1_OFFSET_Y_MM),
            angle(SymmetricDualCodeProtocol.POS2_OFFSET_Y_MM))
    }

    internal fun add(time: Long, capture: Long, isLeft: Boolean, signal: Double, upper: Double?, lower: Double?) {
        val list = if (isLeft) left else right
        if (signal.isFinite() && list.size < 6000 && capture > (list.lastOrNull()?.capture ?: -1L))
            list += Sample(time, capture, signal, upper, lower)
    }

    private fun chip(ms: Long): Int? {
        val index = ticks.binarySearchBy(ms) { it.time }.let { if (it >= 0) it else -it-2 }
        val tick = ticks.getOrNull(index) ?: return null
        val next = ticks.getOrNull(index+1)
        if (ms-tick.time !in 12L..(CHIP_MS-10) || (next != null && next.time-ms < 12L)) return null
        return tick.chip
    }

    /** 每眼独立，先用前半可见帧找时延，再用后半帧与所有循环错码比较。 */
    private fun verify(rows: List<Sample>): EyeCode? {
        if (rows.size < 40 || ticks.size < 16) return null
        val split = rows.size / 2
        // 连续四个同灯码可达 500 ms。短窗中位数会把真信号抹去，改用约一周期的限幅均值。
        // 窗口不跨验码分界，也不使用亮灯序列来修正观测。
        val signal = DoubleArray(rows.size) { i ->
            val range = if (i < split) 0 until split else split until rows.size
            val nearby = (max(range.first,i-30)..min(range.last,i+30))
                .filter { abs(rows[it].capture-rows[i].capture) <= CHIP_MS * BITS.length / 2 }
                .map { rows[it].signal }.sorted()
            val center = nearby[nearby.size/2]
            val drift = nearby.sumOf { it.coerceIn(center-.065,center+.065) } / nearby.size
            (rows[i].signal - drift).coerceIn(-.065,.065)
        }
        fun correlation(range: IntRange, lag: Int, shift: Int): Double? {
            var n = 0
            var count = 0
            var sum = 0.0
            var sum2 = 0.0
            var on = 0.0
            val chips = mutableSetOf<Int>()
            for (i in range) {
                val row = rows[i]
                val k = chip(row.capture-lag) ?: continue
                chips += k
                val x = signal[i]
                n++; sum += x; sum2 += x*x
                if (high(k+shift)) { count++; on += x }
            }
            if (chips.size < 10 || min(count,n-count) < 5) return null
            val norm = sqrt(count.toDouble()*(n-count)*(n*sum2-sum*sum))
            return if (norm > 1e-8) (n*on-count*sum)/norm else null
        }
        val (lag,fit) = (0..96 step 4).mapNotNull { ms ->
            correlation(0 until split,ms,0)?.let { ms to it }
        }.maxByOrNull { it.second } ?: return null
        val held = split until rows.size
        val actual = correlation(held,lag,0) ?: return null
        val wrong = (1 until BITS.length).map { correlation(held,lag,it) ?: return null }.max()
        return EyeCode(lag,fit,actual,wrong)
    }

    private fun baseline(rows: List<Sample>, code: EyeCode, hold: MonoHold): Pair<Double,Double>? {
        // 完成动作后留出稳定时间。只用相机确认的对侧单眼注视，不拿双眼待测值反推零位。
        fun Sample.angle(): Double? {
            val k = chip(capture-code.lag) ?: return null
            return if (high(k)) upper else lower
        }
        val stable = rows.filter { it.time in hold.from+350..hold.until-100 &&
            it.angle()?.isFinite() == true }
        if (stable.size < 8 || stable.last().time-stable.first().time < 400) return null
        fun List<Double>.median(): Double {
            val a = sorted()
            return (a[(size-1)/2]+a[size/2])/2
        }
        // 避免整段验码通过，但单眼基准实际来自静止反光或只看见同一盏灯。
        val (top, bottom) = stable.partition { high(chip(it.capture - code.lag)!!) }
        if (min(top.size, bottom.size) < 2 ||
            top.map { it.signal }.median() - bottom.map { it.signal }.median() < .008) return null
        val angles = stable.mapNotNull { it.angle() }
        val mid = angles.median()
        val sigma = 1.4826 * angles.map { abs(it-mid) }.median()
        if (abs(mid) > 20 || sigma > 5 ||
            abs(angles.take(angles.size/2).median()-angles.takeLast(angles.size/2).median()) > 5) return null
        return mid to sigma / sqrt(max(1.0,(stable.last().time-stable.first().time)/200.0))
    }

    fun finish(holds: List<MonoHold>): CoverResult {
        val l = verify(left)
        val r = verify(right)
        val failed = CoverResult(l,r,null)
        if (l == null || r == null || !failed.verified) return failed
        val a = baseline(left,l,holds.singleOrNull { it.leftVisible } ?: return failed) ?: return failed
        val b = baseline(right,r,holds.singleOrNull { !it.leftVisible } ?: return failed) ?: return failed
        return CoverResult(l,r,HorizontalZero(a.first,b.first,hypot(a.second,b.second)))
    }
}
