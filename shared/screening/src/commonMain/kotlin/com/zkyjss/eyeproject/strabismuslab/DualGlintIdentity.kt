package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

internal data class LampOrder(val score: Double, val rank: Int) {
    // 16 个亮槽中 8 个给上灯。并列也计入更优者，不能把 644 向下取整成通过。
    val passed get() = score > 0 && rank in 1..643
}

/** 保留每个亮槽的曝光覆盖率。先投影到 16 维，枚举时不再处理图像和逐帧信号。 */
internal class LampForm(channel: GlintChannel, exposure: GlintExposure, private val weight: Double) {
    private val z = exposure.onSlots.map { channel.op.project(it) }
    private val num = DoubleArray(z.size) { z[it].inner(channel.polarity) }
    private val cross = Array(z.size) { i -> DoubleArray(i) { j -> 2*z[i].inner(z[j]) } }
    private val diagonal = z.sumOf { it.inner(it) }

    fun score(signs: DoubleArray): Double {
        var variance = diagonal
        for (i in cross.indices) variance += signs[i]*cross[i].inner(signs)
        return weight*num.inner(signs)/sqrt(max(1e-12,variance))
    }
}

internal fun lampOrder(forms: List<LampForm>): LampOrder {
    val truth = GlintExposure.truth
    val score = forms.sumOf { it.score(truth) }
    val signs = DoubleArray(truth.size)
    var rank = 0
    fun enumerate(i: Int, remaining: Int) {
        if (i==signs.size) {
            // 灯序与全体交换灯号后的灯序得分恰好相反，只需求一次二次型。
            var value = 0.0
            for (k in forms.indices) value += forms[k].score(signs)
            if (value >= score-1e-9) rank++
            if (-value >= score-1e-9) rank++
            return
        }
        if (remaining > 0) {
            signs[i] = 1.0
            enumerate(i+1,remaining-1)
        }
        if (remaining < signs.size-i) {
            signs[i] = -1.0
            enumerate(i+1,remaining)
        }
    }
    signs[0] = 1.0
    enumerate(1,7)
    return LampOrder(score,rank)
}

private const val SIDE = 47

/** 两盏灯在同一个圆里独立找峰。不可用预设的上、下搜索窗自证方向。 */
internal class FreeGlintMaps(private val point: XY, private val exposure: GlintExposure) {
    private val cx = round(point.x).toInt()
    private val cy = round(point.y).toInt()
    private val maps = Array(2) { FloatArray(N) }
    private val small = GlintBlur(SIDE,.9,4)
    private val large = GlintBlur(SIDE,3.4,14)

    fun add(channel: GlintChannel, shifts: List<GlintShift>, weight: Double): Boolean {
        val op = channel.op
        val a = op.project(exposure.upper)
        val b = op.project(exposure.lower)
        val aa = a.inner(a)
        val ab = a.inner(b)
        val bb = b.inner(b)
        val det = aa*bb-ab*ab
        if (!(det > 1e-12)) return false
        // 两列满秩的最小二乘。只积累能影响 5.8 像素搜索圆和亚像素精修的邻域。
        val sums = Array(2) { DoubleArray(SIDE*SIDE) }
        val values = FloatArray(SIDE*SIDE)
        for (i in shifts.indices) {
            var u = 0.0
            var v = 0.0
            for (j in op.indices) {
                u += a[j]*op[j][i]
                v += b[j]*op[j][i]
            }
            val up = (bb*u-ab*v)/det
            val lo = (aa*v-ab*u)/det
            shifts[i].read(cx-SIDE/2,cy-SIDE/2,SIDE,SIDE,values)
            for (j in values.indices) {
                sums[0][j] += up*values[j]
                sums[1][j] += lo*values[j]
            }
        }
        for (k in maps.indices) {
            for (j in values.indices) {
                val x = reflectPixel(j%SIDE+cx-SIDE/2,20,139)-cx+SIDE/2
                val y = reflectPixel(j/SIDE+cy-SIDE/2,4,91)-cy+SIDE/2
                values[j] = sums[k][y*SIDE+x].toFloat()
            }
            val sm = small.patch(values)
            val bg = large.patch(values)
            for (j in values.indices) {
                val x = cx+j%SIDE-SIDE/2
                val y = cy+j/SIDE-SIDE/2
                if (x in 20..139 && y in 4..91) maps[k][y*W+x] += (weight*(sm[j]-bg[j])).toFloat()
            }
        }
        return true
    }

    fun vote(): Int {
        fun peak(img: FloatArray): XY {
            var best = -1
            for (y in cy-6..cy+6) for (x in cx-6..cx+6) {
                if (abs(x-CX)>=55 || abs(y-CY)>=39 || hypot(x-point.x,y-point.y)>5.8) continue
                if (best<0 || img[y*W+x]>img[best]) best = y*W+x
            }
            return refine(img,XY((best%W).toDouble(),(best/W).toDouble()))
        }
        val d = peak(maps[1])-peak(maps[0])
        return if (d.length()>=1e-9 && abs(d.x)<(sqrt(2.0)-1)*d.y) 1 else 0
    }
}
