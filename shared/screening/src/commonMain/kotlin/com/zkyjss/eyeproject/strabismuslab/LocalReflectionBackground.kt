package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

/**
 * 虹膜已对齐，环境反光仍能相对虹膜移动。仅用两处测量区以外的纹理估计背景位移。
 * 暗帧库只来自前半段，后半段逐帧匹配局部背景，不读当前灯位，不移动待测光点。
 */
internal class LocalReflectionBackground private constructor(
    private val references: List<AlignedEye>,
    private val offsets: IntArray,
    private val shifts: List<Shift>,
    private val upper: Probe,
    private val lower: Probe,
) {
    private data class Shift(val dx: Int, val dy: Int) {
        val offset = dy * W + dx
        val penalty = 5.0 * (dx * dx + dy * dy)
    }

    /** 优先取相邻的熄灯帧，逐帧独立搜索 ±3 像素。任何一帧都不能减去自身。 */
    fun response(row: AlignedEye): Double {
        val current = row.image
        val ms = row.frame.timeMs
        val nearest = references.filter { it.frame.timeMs != ms }
            .sortedBy { abs(it.frame.timeMs - ms) }.take(12)
        val errors = DoubleArray(4) { Double.POSITIVE_INFINITY }
        val indices = IntArray(4)
        val motions = IntArray(4)
        for ((index, ref) in nearest.withIndex()) {
            var best = errors.last()
            var move = 0
            for (shift in shifts) {
                var cost = shift.penalty * offsets.size
                val limit = best * offsets.size
                for (i in offsets) {
                    val d = current[i].gray() - ref.image[i + shift.offset].gray()
                    cost += d * d
                    if (cost >= limit) break
                }
                if (cost < limit) {
                    best = cost / offsets.size
                    move = shift.offset
                }
            }
            if (best >= errors.last()) continue
            var j = errors.lastIndex
            while (j > 0 && best < errors[j - 1]) {
                errors[j] = errors[j - 1]
                motions[j] = motions[j - 1]
                indices[j] = indices[j - 1]
                j--
            }
            errors[j] = best
            motions[j] = move
            indices[j] = index
        }
        // 先配准再加权。带通滤波是线性的，只需计算两处的响应，无需搬动整张图。
        var darkUpper = 0.0
        var darkLower = 0.0
        var total = 0.0
        for (j in errors.indices) {
            val weight = 1.0 / (30.0 + errors[j])
            val image = nearest[indices[j]].image
            darkUpper += weight * upper.sample(image, motions[j])
            darkLower += weight * lower.sample(image, motions[j])
            total += weight
        }
        return max(upper.sample(current, 0) - darkUpper / total, lower.sample(current, 0) - darkLower / total)
    }

    companion object {
        fun create(train: List<AlignedEye>, time: DualCodeTiming, lag: Double, a: XY, b: XY): LocalReflectionBackground? {
            val refs = train.filter { it.frame.timeMs < time.split && time.slot(it.frame, lag) == 0 }
            if (refs.size < 6) return null
            val u = Probe(a)
            val v = Probe(b)
            val margin = Probe.r + 3
            if (listOf(u,v).any { it.x !in margin until W-margin || it.y !in margin until H-margin }) return null
            val x = (u.x + v.x) / 2
            val y = (u.y + v.y) / 2
            fun masked(dx: Int, dy: Int, p: Probe) =
                (dx-p.x)*(dx-p.x) + (dy-p.y)*(dy-p.y) <= 9
            val offsets = buildList {
                for (j in -9..9) for (i in -9..9) {
                    if (i*i+j*j > 81 || (i+j)%2 != 0) continue
                    if (!masked(x+i,y+j,u) && !masked(x+i,y+j,v)) add((y+j)*W+x+i)
                }
            }.toIntArray()
            val shifts = buildList {
                for (j in -3..3) for (i in -3..3) if (i*i+j*j <= 9) add(Shift(i,j))
            }.sortedBy { it.penalty }
            return LocalReflectionBackground(refs, offsets, shifts, u, v)
        }
    }
}
