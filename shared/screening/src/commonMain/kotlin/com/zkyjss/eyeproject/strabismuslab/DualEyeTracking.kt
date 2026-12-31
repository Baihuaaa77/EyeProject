package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.EyeRegion
import kotlin.math.*

internal const val W = 160
internal const val H = 96
internal const val N = W * H
internal const val CX = W / 2
internal const val CY = H / 2
internal data class XY(val x: Double, val y: Double) {
    operator fun minus(p: XY) = XY(x - p.x, y - p.y)
    operator fun plus(p: XY) = XY(x + p.x, y + p.y)
    operator fun times(k: Double) = XY(x * k, y * k)
    fun length() = hypot(x, y)
}
internal val center = XY(CX.toDouble(), CY.toDouble())
internal fun List<Double>.mid(): Double {
    val a = sorted()
    return (a[(size - 1) / 2] + a[size / 2]) / 2
}
internal fun List<XY>.middle() = XY(map { it.x }.mid(), map { it.y }.mid())
internal fun Byte.gray() = toInt() and 255
internal fun FloatArray.image() = ByteArray(N) { this[it].toInt().coerceIn(0,255).toByte() }

internal data class AlignedEye(
    val frame: SymmetricObsFrame,
    val pos: XY,
    val original: XY,
    val image: ByteArray,
    val area: Double,
    val velocity: Double,
)
internal data class EyeTrack(
    val frames: List<AlignedEye>, val radius: Double, val neural: Boolean, val scale: Double,
)

/** 1080p 坐标。只对原始眼区做一次亚像素平移，避免把虹膜大小归一化后再送进网络。 */
private fun EyeRegion.crop(at: XY): ByteArray? {
    val x = at.x - originX - CX
    val y = at.y - originY - CY
    if (x < 0 || y < 0 || x + W >= EyeRegion.WIDTH || y + H >= EyeRegion.HEIGHT) return null
    val ix = x.toInt()
    val iy = y.toInt()
    val fx = ((x - ix) * 32).roundToInt()
    val fy = ((y - iy) * 32).roundToInt()
    val out = ByteArray(N)
    for (j in 0 until H) {
        val start = (iy+j) * EyeRegion.WIDTH + ix
        if (fx == 0 && fy == 0) {
            pixels.copyInto(out, j*W, start, start+W)
            continue
        }
        for (i in 0 until W) {
            val a = start+i
            val b = a+EyeRegion.WIDTH
            val u = pixels[a].gray()*(32-fx) + pixels[a+1].gray()*fx
            val v = pixels[b].gray()*(32-fx) + pixels[b+1].gray()*fx
            out[j*W+i] = ((u*(32-fy) + v*fy + 512) shr 10).toByte()
        }
    }
    return out
}

private data class Observation(
    val frame: SymmetricObsFrame, val region: EyeRegion, val pos: XY, val diameter: Double,
    val fit: XY?, val major: Double?,
)
private fun List<Double>.deviation(): Double {
    val avg = average()
    return sqrt(sumOf { (it-avg)*(it-avg) } / size)
}

internal fun trackEye(
    frames: List<SymmetricObsFrame>, left: Boolean, split: Long, net: EyeNetworks,
): EyeTrack? {
    val obs = frames.mapIndexedNotNull { index,f ->
        val patch = (if (left) f.leftPatch else f.rightPatch) ?: return@mapIndexedNotNull null
        if (!(if (left) f.leftOpen else f.rightOpen)) return@mapIndexedNotNull null
        val x = (if (left) f.leftIrisX else f.rightIrisX) ?: return@mapIndexedNotNull null
        val y = (if (left) f.leftIrisY else f.rightIrisY) ?: return@mapIndexedNotNull null
        val d = (if (left) f.leftIrisDiameterPx else f.rightIrisDiameterPx) ?: return@mapIndexedNotNull null
        if (!x.isFinite() || !y.isFinite() || d !in 10f..400f || patch.scale !in 0.1f..1f ||
            patch.pixels.size != EyeRegion.WIDTH*EyeRegion.HEIGHT) return@mapIndexedNotNull null
        val p = XY((x*patch.scale).toDouble(),(y*patch.scale).toDouble())
        // EXP-027 的粗眼框以半段内五帧均值定位，窗口不会借用另一半的轨迹。
        var smoothed = XY(0.0,0.0)
        for (k in -2..2) {
            val other = frames[(index+k).coerceIn(frames.indices)]
            val row = if ((other.timeMs < split) == (f.timeMs < split)) other else f
            val sx = (if (left) row.leftIrisX else row.rightIrisX) ?: x
            val sy = (if (left) row.leftIrisY else row.rightIrisY) ?: y
            smoothed += XY(sx.toDouble(),sy.toDouble()) * (patch.scale/5.0)
        }
        val origin = XY(round(smoothed.x),round(smoothed.y))
        if (!smoothed.x.isFinite() || !smoothed.y.isFinite()) return@mapIndexedNotNull null
        val input = patch.crop(origin) ?: return@mapIndexedNotNull null
        val mask = net.iris(input) ?: return null
        val fit = visibleEllipse(mask.labels)
        Observation(f,patch,p,(d*patch.scale).toDouble(),fit?.first?.plus(origin),fit?.second)
    }
    val train = obs.filter { it.frame.timeMs < split }
    val held = obs.drop(train.size)
    if (train.size < 12 || held.size < 12 || obs.any { it.region.scale != obs.first().region.scale }) return null
    val d = train.map { it.diameter }.mid()
    val diam = train.mapNotNull { it.major }
    val offsets = train.mapNotNull { o -> o.fit?.minus(o.pos) }
    val neural = diam.size >= 0.70*train.size && diam.mid() in 0.82*d..1.18*d &&
        abs(offsets.map { it.x }.mid()) <= 0.11*d && diam.deviation() <= 1.6 &&
        max(offsets.map { it.x }.deviation(),offsets.map { it.y }.deviation()) <= 2.0
    val aligned = mutableListOf<AlignedEye>()
    // 前半段决定跟踪器。插值、速度和平滑均不跨过留出边界。
    for (part in listOf(train,held)) {
        val points = if (neural) {
            val valid = part.indices.filter { part[it].fit != null }
            if (valid.size < 2) return null
            part.indices.map { i ->
                val a = valid.lastOrNull { it <= i } ?: valid.first()
                val b = valid.firstOrNull { it >= i } ?: valid.last()
                val t = if (b == a) 0.0 else (i-a).toDouble()/(b-a)
                part[a].fit!!*(1-t)+part[b].fit!!*t
            }
        } else {
            val mid = part.indices.map { i -> (-2..2).map { part[(i+it).coerceIn(part.indices)].pos }.middle() }
            mid.indices.map { i -> mid[max(0,i-1)]*0.25+mid[i]*0.5+mid[min(mid.lastIndex,i+1)]*0.25 }
        }
        for ((i,o) in part.withIndex()) {
            val p = points[i]
            val image = o.region.crop(p) ?: continue
            val area = if (o.frame.timeMs < split) net.iris(image)?.iris?.sum()?.toDouble() ?: return null else 0.0
            aligned += AlignedEye(o.frame,p,o.pos,image,area,(p-points[max(i-1,0)]).length())
        }
    }
    return EyeTrack(aligned,if (neural) diam.mid()*0.5 else d*0.45,neural,obs.first().region.scale.toDouble())
}

internal fun List<AlignedEye>.motion(): List<Double> {
    val xy = map { it.pos }.middle()
    return map { (it.pos-xy).length()+1.5*it.velocity }
}

internal fun EyeTrack.weights(train: List<AlignedEye>): DoubleArray {
    val area = max(50.0, train.map { it.area }.mid())
    val motion = train.motion()
    val med = motion.mid()
    val mad = motion.map { abs(it-med) }.mid()*1.4826+0.5
    val core = IntArray(N)
    var count = 0
    val limit = 1.15*radius
    for (i in 0 until N) {
        val x = i%W-CX
        val y = i/W-CY
        if (x*x+y*y <= limit*limit) core[count++] = i
    }
    return DoubleArray(train.size) { i ->
        val f = train[i]
        val ratio = f.area / area
        val vis = if (ratio < 0.55) ratio*0.2 else min(1.0,ratio)
        var saturated = 0
        for (j in 0 until count) if (f.image[core[j]].gray() >= 235) saturated++
        val sat = saturated.toDouble()/count
        val z = max(0.0,(motion[i]-med)/mad)
        (vis*exp(-3.5*sat-0.35*z*z)).coerceIn(0.02,1.0)
    }
}
