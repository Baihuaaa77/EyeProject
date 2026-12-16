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

/** 只调制上灯亮度，避免切换光源引入位置跳变，也避免灭灯吞掉复位初期的样本。 */
internal class CodedCover {
    companion object {
        const val CHIP_MS = 125L
        const val DIM = .62f
        // 四位最大长度序列。码元编号保持递增，跨周期也需上报显示时间。
        private const val BITS = "111100010011010"
        fun high(chip: Int) = chip >= 0 && BITS[chip % BITS.length] == '1'
        fun intensity(chip: Int) = if (high(chip)) 1f else DIM
    }

    private data class Tick(val time: Long, val chip: Int)
    private data class Sample(val time: Long, val capture: Long, val signal: Double, val angle: Double?)
    private val ticks = mutableListOf<Tick>()
    private val left = mutableListOf<Sample>()
    private val right = mutableListOf<Sample>()

    fun clear() { ticks.clear(); left.clear(); right.clear() }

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
        val angle = if (center != null && rollDeg != null && abs(rollDeg) <= 15f) {
            CornealOptics3D.monocularZero(center.toDouble(), iris.y.toDouble(),
                eye.calibrationIrisDiameterPx.toDouble(), glint.x.toDouble(), glint.y.toDouble(),
                camera, if (isLeft) nasalSign else -nasalSign, rollDeg * PI / 180)
        } else null
        add(time,capture,isLeft,optical.reflexContrast.toDouble(),angle)
    }

    internal fun add(time: Long, capture: Long, isLeft: Boolean, signal: Double, angle: Double?) {
        val list = if (isLeft) left else right
        if (signal.isFinite() && signal > 0 && list.size < 6000 && capture > (list.lastOrNull()?.capture ?: -1L))
            list += Sample(time,capture,signal,angle)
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
                val x = row.signal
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
        val stable = rows.filter { it.time in hold.from+350..hold.until-100 &&
            it.angle?.isFinite() == true && chip(it.capture-code.lag) != null }
        if (stable.size < 8 || stable.last().time-stable.first().time < 400) return null
        fun List<Double>.median(): Double {
            val a = sorted()
            return (a[(size-1)/2]+a[size/2])/2
        }
        // 避免整段验码通过，但单眼基准实际来自静止反光或只看见亮码。
        val (bright, dim) = stable.partition { high(chip(it.capture - code.lag)!!) }
        if (min(bright.size, dim.size) < 2 ||
            bright.map { it.signal }.median() <= dim.map { it.signal }.median()) return null
        val angles = stable.mapNotNull { it.angle }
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
