package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

internal class LightMeans(val track: EyeTrack, val images: List<FloatArray>, val counts: List<Int>) {
    val litFrames get() = counts[1] + counts[2]
    val off get() = images[0]
    val upper get() = images[1]
    val lower get() = images[2]
}

internal fun EyeTrack.means(time: DualCodeTiming, lag: Double): LightMeans? {
    val train = frames.takeWhile { it.frame.timeMs < time.split }
    if (train.size < 12) return null
    val weights = weights(train)
    val slots = train.map { time.slot(it.frame,lag) }
    val counts = mutableListOf<Int>()
    val means = (0..2).map { slot ->
        var ids = train.indices.filter { slots[it] == slot }
        if (ids.size >= 8) {
            val motion = ids.map { train[it] }.motion()
            val med = motion.mid()
            val cutoff = med+2.8*(1.4826*motion.map { abs(it-med) }.mid()+1e-6)
            val keep = max(ceil(ids.size*0.75).toInt(),motion.count { it <= cutoff })
            ids = motion.indices.sortedBy { motion[it] }.take(keep).map { ids[it] }
        }
        if (ids.size < 4) return null
        counts += ids.size
        val image = FloatArray(N)
        val total = ids.sumOf { weights[it] }
        for (i in ids) {
            val factor = (weights[i]/total).toFloat()
            val input = train[i].image
            for (j in input.indices) image[j] += input[j].gray()*factor
        }
        image
    }
    return LightMeans(this,means,counts)
}

internal data class Anchors(val upper: XY, val lower: XY, val score: Double, val residual: Double, val neural: Boolean)

private fun peakOffset(l: Double, c: Double, r: Double): Double {
    val d = l+r-2*c
    return if (d < -1e-8) (0.5*(l-r)/d).coerceIn(-0.5,0.5) else 0.0
}

private fun refine(img: FloatArray, p: XY): XY {
    var best = -1
    for (y in floor(p.y-1.6).toInt()..ceil(p.y+1.6).toInt()) {
        for (x in floor(p.x-1.6).toInt()..ceil(p.x+1.6).toInt()) {
            if (x !in 1 until W-1 || y !in 1 until H-1 || hypot(x-p.x,y-p.y) > 1.6) continue
            val i = y*W+x
            if (best == -1 || img[i] > img[best]) best = i
        }
    }
    if (best < 0) return p
    fun offset(d: Int) = peakOffset(img[best-d].toDouble(),img[best].toDouble(),img[best+d].toDouble())
    return XY(best%W+offset(1),best/W+offset(W))
}

/** 竖向双灯只补偿竖直分量。在眼区外围做小范围高通相关，屏蔽虹膜与眼部明灭。 */
private fun LightMeans.pursuit(radius: Double, predicted: Double): Double {
    val a = dog(upper)
    val b = dog(lower)
    val scores = DoubleArray(11)
    for (dy in -5..5) {
        var aa = 0.0
        var ab = 0.0
        var bb = 0.0
        for (y in 7 until H-7) for (x in 5 until W-5) {
            if ((x-CX)*(x-CX)+(y-CY)*(y-CY) <= 1.69*radius*radius) continue
            val va = a[y*W+x].toDouble()
            val vb = b[(y+dy)*W+x].toDouble()
            aa += va*va; ab += va*vb; bb += vb*vb
        }
        scores[dy+5] = ab/sqrt(max(1e-10,aa*bb))
    }
    val i = scores.indices.maxBy { scores[it] }
    if (i !in 1..9 || scores[i] < 0.45) return predicted
    val drift = 5-i-peakOffset(scores[i-1],scores[i],scores[i+1])
    return predicted-drift.coerceIn(0.0,0.35*predicted)
}

private fun LightMeans.anchors(iris: IrisCircle, predicted: Double, net: EyeNetworks, time: DualCodeTiming): Anchors? {
    val delta = pursuit(iris.radius,predicted)
    fun error(a: XY,b: XY): Double {
        val d = b-a
        return min(hypot(d.x,d.y-predicted),hypot(d.x,d.y-delta))
    }
    val dark = off.image()
    val u = net.glint(upper.image(),dark) ?: return null
    val v = net.glint(lower.image(),dark) ?: return null
    if (u.size != 3 || v.size != 3 || u.any { !it.isFinite() } || v.any { !it.isFinite() }) return null
    val p = XY(u[0].toDouble(),u[1].toDouble())
    val q = XY(v[0].toDouble(),v[1].toDouble())
    val conf = min(u[2],v[2]).toDouble()
    val e = error(p,q)
    val neural = if (conf >= 0.5 && max((p-iris.p).length(),(q-iris.p).length()) <= 0.8*iris.radius && e <= 1.5)
        Anchors(p,q,conf,e,true) else null
    // 窗户或顶灯的亮斑也可能有高置信度。先检查是否真的随屏幕亮灭，再与差分光斑比较。
    val neuralFit = neural?.let { time.fitAnchors(track,off,p,q)?.second } ?: -1.0
    if (neural != null && neuralFit >= .65) return neural

    // 实验方向性回退。原地不动的强亮斑在正向与交换配对中得分相同。
    val a = dog(FloatArray(N) { upper[it]-off[it] })
    val b = dog(FloatArray(N) { lower[it]-off[it] })
    val positiveA = FloatArray(N) { max(0f,a[it]) }
    val positiveB = FloatArray(N) { max(0f,b[it]) }
    var score = 0.0
    var best = iris.p
    for (i in 0 until N) {
        val x = (i%W).toDouble()
        val y = (i/W).toDouble()
        if (hypot(x-iris.p.x,y-iris.p.y) > max(10.0,0.8*iris.radius)) continue
        val good = sqrt(positiveA[i]*positiveB.at(x,y+delta))
        val swap = sqrt(positiveB[i]*positiveA.at(x,y+delta))
        val s = sqrt(good*max(0.0,good-swap))
        if (s > score) { score = s; best = XY(x,y) }
    }
    val first = refine(a,best)
    val second = refine(b,best+XY(0.0,delta))
    if (a[first.y.roundToInt()*W+first.x.roundToInt()] < 1.5 ||
        b[second.y.roundToInt()*W+second.x.roundToInt()] < 1.5) score = 0.0
    val differential = Anchors(first,second,score,error(first,second),false)
    if (neural == null) return differential
    if (score < 1.8 || differential.residual > 1.5 ||
        max((first-iris.p).length(),(second-iris.p).length()) > .8*iris.radius) return neural
    val fit = time.fitAnchors(track,off,first,second)?.second ?: return neural
    return if (fit >= .35 && fit > neuralFit + .05) differential else neural
}

internal data class PreparedReflection(
    val means: LightMeans, val circle: IrisCircle, val points: Anchors, val fit: ReflectionFit,
)

internal fun LightMeans.prepare(
    time: DualCodeTiming, circle: IrisCircle, predicted: Double, net: EyeNetworks, lag: Double,
): PreparedReflection? {
    val points = anchors(circle,predicted,net,time) ?: return null
    val fit = time.prepare(track,off,points.upper,points.lower,lag) ?: return null
    return PreparedReflection(this,circle,points,fit)
}

internal fun PreparedReflection.solve(time: DualCodeTiming): SymmetricEyeSolution? {
    val track = means.track
    val counts = means.counts
    val verify = time.verify(track,means.off,points.upper,points.lower,fit) ?: return null
    val train = track.frames.takeWhile { it.frame.timeMs < time.split }
    val offset = train.map { it.pos }.middle() - train.map { it.original }.middle()
    val radius = circle.radius
    val a = (points.upper-center+offset)*(1/radius)
    val b = (points.lower-center+offset)*(1/radius)
    val refined = (circle.p-center+offset)*(1/radius)
    return SymmetricEyeSolution(
        a.x,a.y,b.x,b.y,refined.x,refined.y,points.score,points.residual,
        verify.train,verify.held,verify.wrong,verify.passed,
        circle.confidence >= 1.5 && points.residual <= 1.5 && (points.neural || points.score >= 1.8),
        counts[1],counts[2],counts[0],verify.lag,track.neural,points.neural,circle.confidence,fit.background != null,
    )
}
