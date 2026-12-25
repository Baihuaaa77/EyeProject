package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import kotlin.math.roundToInt

/** 和相机双线性采样的像素中心定义一致。统一归一尺度，避免每帧半径波动带来的伪位移。 */
internal const val FN = 96
internal const val FM = (FN - 1) / 2.0
internal const val FR = FN / 2.9
internal data class FixedChip(val index: Int, val slot: Int, val image: FloatArray, val frames: Set<Int>)
internal data class FixedStack(
    val chips: List<FixedChip>, val origin: FixedPoint, val radius: Double, val registered: Int,
    val lowContrastFrames: Int,
) {
    val off = chips.filter { it.slot == 0 }
    val on = chips.filter { it.slot != 0 }
    val dark by lazy { off.medianImage() }
    val bright by lazy { on.medianImage() }
}

/** 每个实际显示码元一票，抵抗偶发眨眼、反光和相机丢帧。 */
internal fun List<FixedChip>.medianImage(): FloatArray {
    if (size < 3) return averageImage()
    val a = FloatArray(size)
    return FloatArray(FN * FN) { i ->
        for (j in indices) a[j] = get(j).image[i]
        a.sort()
        (a[size / 2] + a[(size - 1) / 2]) * .5f
    }
}

internal fun List<FixedChip>.averageImage(): FloatArray {
    val out = FloatArray(FN * FN)
    if (isEmpty()) return out
    for (chip in this) for (i in out.indices) out[i] += chip.image[i]
    for (i in out.indices) out[i] /= size.toFloat()
    return out
}

internal fun FloatArray.gray(x: Double, y: Double): Double {
    val u = x.coerceIn(0.0, FN - 1.000001)
    val v = y.coerceIn(0.0, FN - 1.000001)
    val i = u.toInt() + FN * v.toInt()
    val a = u - u.toInt()
    val b = v - v.toInt()
    return (this[i] * (1 - a) + this[i + 1] * a) * (1 - b) +
        (this[i + FN] * (1 - a) + this[i + FN + 1] * a) * b
}

/** 先裁截相机回调和显示日志，再按相机源时间对齐。未知时钟、跨格曝光或两眼缺失均不补造。 */
internal class FixedExposure(
    val row: GlintObservationFrame, val chip: Int, val slot: Int,
)

internal class FixedClock(
    events: List<LabDisplayEvent>, private val source: Map<Int, Long>, private val startMs: Long,
    private val plan: LabFixedPlan,
) {
    private val ticks = events.filter { it.chip in plan.slots.indices && it.hostTimeSec.isFinite() &&
        it.callbackHostTimeSec.isFinite() }.sortedBy { it.time }
    private val LabDisplayEvent.time get() = maxOf(hostTimeSec, callbackHostTimeSec) * 1000.0 - startMs

    fun align(rows: List<GlintObservationFrame>, from: Int, until: Int): List<FixedExposure> {
        val display = ticks.filter { it.time >= from - .001 && it.time < until - .001 }
        if (display.isEmpty()) return emptyList()
        return rows.mapNotNull { row ->
            val host = row.hostTimeSec * 1000 - startMs
            if (host < from - .001 || host >= until - .001 || !valid(row)) return@mapNotNull null
            val t = (source[row.frameIndex] ?: return@mapNotNull null) - startMs
            if (host - t !in -.001..250.0) return@mapNotNull null
            val mid = t - plan.delayMs
            val pad = row.exposureSec * 500 + 10
            if (mid - pad < from || mid + pad >= until) return@mapNotNull null
            val ix = display.indexOfLast { it.time <= mid - pad }
            if (ix < 0) return@mapNotNull null
            val ev = display[ix]
            val slot = ev.activeLightSlot ?: return@mapNotNull null
            if (!plan.matches(ev) ||
                ev.chip * plan.chipMs !in from until until || mid - ev.time > 80) return@mapNotNull null
            for (i in ix + 1 until display.size) {
                val next = display[i]
                if (next.time > mid + pad) break
                if (next.chip != ev.chip || !plan.matches(next)) return@mapNotNull null
            }
            FixedExposure(row, ev.chip, slot)
        }
    }

    private fun valid(row: GlintObservationFrame): Boolean {
        val p = row.normalizedPatch ?: return false
        // 镜片反射可使旧版单点对比度在整段暗相均为零。开眼、有灰度块时改由真实轮廓和验码决定。
        return row.eyeOpen && row.irisRadiusPx in 6.0..200.0 &&
            row.exposureSec in .000001..0.08 && row.irisCenterX.isFinite() && row.irisCenterY.isFinite() &&
            p.size in 48..192 && p.pixels.size == p.size * p.size && p.halfRadius in 1.2f..2f
    }
}

internal object FixedImages {
    private fun scale(input: GlintObservationFrame, r: Double): GlintObservationFrame {
        val p = requireNotNull(input.normalizedPatch)
        if (p.size == FN && p.halfRadius == 1.45f && input.irisRadiusPx == r) return input
        val k = p.size * r / (2.0 * p.halfRadius * input.irisRadiusPx * FR)
        val lo = (p.size - 1) * .5
        val xy = DoubleArray(FN) { (lo + (it - FM) * k).coerceIn(0.0, p.size - 1.000001) }
        val a = p.pixels
        val pixels = ByteArray(FN * FN)
        for (y in 0 until FN) {
            val v = xy[y]
            val b = v - v.toInt()
            for (x in 0 until FN) {
                val u = xy[x]
                val i = v.toInt() * p.size + u.toInt()
                val f = u - u.toInt()
                val top = (a[i].toInt() and 255) * (1 - f) + (a[i + 1].toInt() and 255) * f
                val bot = (a[i + p.size].toInt() and 255) * (1 - f) + (a[i + p.size + 1].toInt() and 255) * f
                pixels[y * FN + x] = ((1 - b) * top + b * bot).roundToInt().toByte()
            }
        }
        return input.copy(irisRadiusPx = r, normalizedPatch = NormalizedEyePatch(FN, 1.45f, pixels))
    }

    fun prepare(rows: List<FixedExposure>): FixedStack? {
        if (rows.size < 8) return null
        val r = median(rows.map { it.row.irisRadiusPx }) ?: return null
        val indices = rows.associateBy { it.row.frameIndex }
        val scaled = rows.filter { it.row.irisRadiusPx / r in .8..1.2 }.map {
            scale(it.row, r).copy(visible = true)
        }
        if (scaled.size < 8) return null
        // 各窗口重新建立参考，6 秒试算绝不继承最后 2 秒的模板或平移零点。
        val track = LabEyeRegistration.stabilize(scaled, Double.POSITIVE_INFINITY)
        val kept = (track?.rows ?: scaled).filter { it.visible && it.normalizedPatch != null }
        if (kept.isEmpty()) return null
        val origin = FixedPoint(median(kept.map { it.irisCenterX })!!, median(kept.map { it.irisCenterY })!!)
        val chips = kept.groupBy { indices.getValue(it.frameIndex).chip }.entries.sortedBy { it.key }.map { (j, group) ->
            val image = FloatArray(FN * FN)
            for (row in group) {
                val p = row.normalizedPatch!!.pixels
                for (i in image.indices) image[i] += (p[i].toInt() and 255).toFloat()
            }
            for (i in image.indices) image[i] /= group.size.toFloat()
            FixedChip(j, indices.getValue(group.first().frameIndex).slot, image, group.map { it.frameIndex }.toSet())
        }
        return FixedStack(chips, origin, r, track?.shifts?.size ?: 0,
            kept.count { !indices.getValue(it.frameIndex).row.visible })
    }
}
