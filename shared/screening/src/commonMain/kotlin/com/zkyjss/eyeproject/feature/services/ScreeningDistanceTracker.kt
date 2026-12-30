package com.zkyjss.eyeproject.feature.services

import kotlin.math.abs

/** 用短窗口的稳健统计抑制虹膜关键点的逐帧跳动；不把平滑结果当作实物尺精度。 */
class ScreeningDistanceTracker {
    data class Estimate(
        val distanceCm: Float,
        val spreadCm: Float,
        val madCm: Float,
        val trendCm: Float,
        val samples: Int,
        val spanMs: Long,
    )

    private data class Sample(val timeMs: Long, val distanceCm: Float)
    private val samples = ArrayDeque<Sample>()

    private var beforeBlink: Sample? = null

    fun clear() {
        samples.clear()
        beforeBlink = null
    }

    fun add(timeMs: Long, distanceCm: Float) {
        if (distanceCm !in MEASURABLE_CM) return
        if (samples.isNotEmpty() && timeMs < samples.last().timeMs) samples.clear()
        samples.addLast(Sample(timeMs, distanceCm))
        while (samples.isNotEmpty() && timeMs - samples.first().timeMs > HISTORY_MS) samples.removeFirst()
    }

    /** 固定距离眨眼只冻结显示，不能写回窗口或刷新样本时间。 */
    internal fun heldDistance(nowMs: Long): Float? {
        val last = samples.lastOrNull() ?: return null
        if (nowMs - last.timeMs !in 0L..IrisBlinkGate.MAX_HOLD_MS) return null
        return estimate(last.timeMs)?.distanceCm
    }

    /** 移近途中不能跟固定距离的视力题一样容忍缺帧，重新入镜后单独积累新样本。 */
    internal fun heldPushDistance(nowMs: Long): Float? =
        beforeBlink?.takeIf { nowMs - it.timeMs in 0L..IrisBlinkGate.MAX_HOLD_MS }?.distanceCm

    internal fun addPushFrame(timeMs: Long, distanceCm: Float, blinking: Boolean = false) {
        if (blinking) {
            // 只保留最后实测的显示值。睁眼后必须重新积累三帧，不能跨眨眼确认终点。
            pushDistance(timeMs)?.let { beforeBlink = Sample(samples.last().timeMs, it) }
            samples.clear()
            return
        }
        val last = samples.lastOrNull()
        if (distanceCm !in MEASURABLE_CM || (last != null && timeMs - last.timeMs !in 1L..CoverDetector.MAX_FRAME_GAP_MS)) {
            clear()
        }
        add(timeMs, distanceCm)
        if (samples.size >= 3 || heldPushDistance(timeMs) == null) beforeBlink = null
    }

    /** 终点跟随最近三帧，当前帧不可靠时不接受先前的中位数。 */
    internal fun pushDistance(nowMs: Long): Float? {
        if (samples.size < 3 || nowMs - samples.last().timeMs !in 0L..CoverDetector.MAX_FRAME_GAP_MS) return null
        val current = samples.last().distanceCm
        val value = DistanceGuide.reading(samples.takeLast(3).map { it.distanceCm })
        return value.takeIf { abs(current - it) <= 3f }
    }

    /** 连续三帧均严格低于 12 cm 才自动结束，避免单帧跳变。 */
    internal fun belowPushMinimum(nowMs: Long) = pushDistance(nowMs) != null &&
        samples.takeLast(3).all { it.distanceCm < PresbyopiaProtocol.PUSH_MIN_CM }

    fun estimate(nowMs: Long): Estimate? {
        val window = samples.filter { it.timeMs in (nowMs - WINDOW_MS)..nowMs }
        if (window.isEmpty() || nowMs - window.last().timeMs > MAX_AGE_MS) return null
        val rawMedian = median(window.map { it.distanceCm })
        val rawMad = median(window.map { abs(it.distanceCm - rawMedian) })
        val inlierLimit = maxOf(3f, rawMad * 3f)
        val inliers = window.filter { abs(it.distanceCm - rawMedian) <= inlierLimit }
        val values = inliers.map { it.distanceCm }
        val middle = (inliers.first().timeMs + inliers.last().timeMs) / 2L
        val early = inliers.filter { it.timeMs <= middle }.map { it.distanceCm }
        val late = inliers.filter { it.timeMs > middle }.map { it.distanceCm }
        val sorted = values.sorted()
        val lo = sorted[((sorted.size - 1) * 0.1f).toInt()]
        val hi = sorted[((sorted.size - 1) * 0.9f).toInt()]
        val center = median(values)
        // 三帧中位数跟手显示，较长窗口只用于评估稳定性。
        val reading = DistanceGuide.reading(window.takeLast(3).map { it.distanceCm })
        return Estimate(reading, hi - lo, median(values.map { abs(it - center) }),
            if (early.isNotEmpty() && late.isNotEmpty()) median(late) - median(early) else 0f,
            inliers.size, inliers.last().timeMs - inliers.first().timeMs)
    }

    /**
     * 最近 [windowMs] 内距离变化速度（cm/秒，正值表示远离、负值表示靠近），
     * 用最小二乘斜率抑制逐帧跳动；样本不足时返回 null。
     */
    fun velocityCmPerSec(nowMs: Long, windowMs: Long = WINDOW_MS): Float? {
        val window = samples.filter { it.timeMs in (nowMs - windowMs)..nowMs }
        if (window.size < MIN_SAMPLES || window.last().timeMs - window.first().timeMs < MIN_SPAN_MS) return null
        val t0 = window.first().timeMs
        val xs = window.map { (it.timeMs - t0) / 1000.0 }
        val ys = window.map { it.distanceCm.toDouble() }
        val mx = xs.average()
        val my = ys.average()
        val sxx = xs.sumOf { (it - mx) * (it - mx) }
        if (sxx <= 1e-9) return null
        val sxy = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) }
        return (sxy / sxx).toFloat()
    }

    fun stable(targetCm: Float, toleranceCm: Float, nowMs: Long): Boolean {
        val value = estimate(nowMs) ?: return false
        return value.samples >= MIN_SAMPLES && value.spanMs >= MIN_SPAN_MS &&
            abs(value.distanceCm - targetCm) <= toleranceCm &&
            value.madCm <= MAX_MAD_CM &&
            abs(value.trendCm) <= maxOf(2.5f, toleranceCm * 0.75f)
    }

    /**
     * 作答时的距离核对：距离仍在目标附近，且与呈现时相差不超过 12%（视标角大小按呈现距离换算）。
     * 不再要求作答瞬间「稳定」：点按作答时手机轻晃很常见，呈现前已核对过稳定；
     * 抬手点按挡住人脸等短暂丢失测距时，1.5 秒内沿用最后的估计。
     */
    fun acceptableAnswer(targetCm: Float, presentedCm: Float, toleranceCm: Float, nowMs: Long): Boolean {
        val value = estimate(nowMs)
            ?: samples.lastOrNull()?.takeIf { nowMs - it.timeMs <= ANSWER_GRACE_MS }?.let { estimate(it.timeMs) }
            ?: return false
        return abs(value.distanceCm - targetCm) <= toleranceCm &&
            abs(value.distanceCm - presentedCm) <= maxOf(3f, presentedCm * 0.12f)
    }

    private fun median(values: List<Float>): Float {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2f else sorted[middle]
    }

    private companion object {
        val MEASURABLE_CM = 10f..100f
        const val HISTORY_MS = 2_000L
        const val WINDOW_MS = 1_000L
        const val MAX_AGE_MS = 700L
        const val MIN_SAMPLES = 4
        const val MIN_SPAN_MS = 400L
        const val MAX_MAD_CM = 3f
        const val ANSWER_GRACE_MS = 1_500L
    }
}
