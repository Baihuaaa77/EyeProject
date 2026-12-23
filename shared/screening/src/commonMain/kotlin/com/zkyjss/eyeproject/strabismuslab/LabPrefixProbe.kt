package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** 只读开码后两秒。暗帧和同灯差分均异常才多算后六秒，绝不据此中断或直接出数。 */
internal object LabPrefixProbe {
    private const val DELAY_MS = 46

    private data class Sample(val row: GlintObservationFrame, val on: Boolean)
    private data class Eye(val count: Int, val visible: Int, val repeated: Boolean?)
    private data class Peak(val x: Double, val y: Double)

    fun evaluate(
        left: List<GlintObservationFrame>,
        right: List<GlintObservationFrame>,
        events: List<LabDisplayEvent>,
        sourceMs: Map<Int, Long>,
        start: Double,
        searchRadius: Float,
    ): LabPrefixQuality {
        val end = start + 2.0
        val ticks = events.filter { it.hostTimeSec >= start && it.hostTimeSec < end && it.intensity.isFinite() }
            .sortedBy { it.hostTimeSec }
        fun sample(row: GlintObservationFrame): Sample? {
            if (row.hostTimeSec < start + .150 || row.hostTimeSec >= end || !row.eyeOpen ||
                row.irisRadiusPx < 6 || row.normalizedPatch == null) return null
            val source = (sourceMs[row.frameIndex] ?: return null) / 1000.0
            if (row.hostTimeSec - source !in 0.0..0.25) return null
            val t = source - DELAY_MS / 1000.0
            val pad = row.exposureSec * .5 + .010
            if (t + pad >= end || t - pad < start) return null
            val prev = ticks.indexOfLast { it.hostTimeSec <= t - pad }
            if (prev < 0 || t - ticks[prev].hostTimeSec >= .180) return null
            val on = ticks[prev].intensity > .5
            for (i in prev + 1 until ticks.size) {
                if (ticks[i].hostTimeSec > t + pad) break
                if ((ticks[i].intensity > .5) != on) return null
            }
            return Sample(row, on)
        }
        fun inspect(rows: List<GlintObservationFrame>): Eye {
            val samples = rows.mapNotNull(::sample)
            val off = samples.filterNot { it.on }
            val halves = samples.partition { it.row.hostTimeSec < start + 1.0 }
            val repeat = if (listOf(halves.first, halves.second).any { part ->
                    part.count { it.on } < 2 || part.count { !it.on } < 2
                }) null else {
                val first = peak(halves.first, searchRadius)
                val second = peak(halves.second, searchRadius)
                first != null && second != null && hypot(first.x - second.x, first.y - second.y) <= .16
            }
            return Eye(off.size, off.count { it.row.visible }, repeat)
        }
        val l = inspect(left)
        val r = inspect(right)
        val darkFailure = (l.count >= 8 && l.visible == 0) || (r.count >= 8 && r.visible == 0)
        // 任一眼明确无法重复就没有双眼共同信号。单纯缺少曝光记录不能触发换段。
        val noPair = l.repeated == false || r.repeated == false
        return LabPrefixQuality(l.count, l.visible, r.count, r.visible, l.repeated, r.repeated,
            darkFailure && noPair, DELAY_MS)
    }

    /** 端侧轻量复核用两次独立亮灭差分的紧凑峰。最终判读仍要求时序留出与错码检验。 */
    private fun peak(samples: List<Sample>, searchRadius: Float): Peak? {
        val p = samples.firstOrNull()?.row?.normalizedPatch ?: return null
        val n = p.size
        if (n !in 48..192 || p.halfRadius !in 1.2f..2.0f) return null
        val diff = FloatArray(n * n)
        val on = samples.count { it.on }
        val off = samples.size - on
        for (s in samples) {
            val img = s.row.normalizedPatch ?: return null
            if (img.size != n || img.halfRadius != p.halfRadius || img.pixels.size != diff.size) return null
            val w = if (s.on) 1f / on else -1f / off
            for (i in diff.indices) diff[i] += w * (img.pixels[i].toInt() and 255)
        }
        val rad = n * .5 / p.halfRadius
        val mid = (n - 1) * .5
        val dog = CornealCodePtmfAnalyzer.dogBandpass(diff, n, max(.85, .032 * rad), max(2.4, .115 * rad))
        var best = -1
        var sumAbs = 0.0
        var count = 0
        for (i in dog.indices) {
            if (hypot(i % n - mid, i / n - mid) > searchRadius * rad) continue
            sumAbs += abs(dog[i])
            count++
            if (best < 0 || dog[i] > dog[best]) best = i
        }
        if (best < 0 || dog[best] < max(3.0, 5 * sumAbs / count)) return null
        val x = best % n
        val y = best / n
        // 大片同步增亮或邻近两个强峰都不能作为同一小点的证据。
        for (i in dog.indices) {
            if (dog[i] < .70 * dog[best] || hypot(i % n - mid, i / n - mid) > searchRadius * rad) continue
            if (hypot((i % n - x).toDouble(), (i / n - y).toDouble()) >= .16 * rad) return null
        }
        return Peak((x - mid) / rad, (y - mid) / rad)
    }
}
