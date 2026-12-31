package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.*

/** 原始、全补偿、半补偿。路径顺序也用于分数完全相同的稳定排序。 */
internal val trackingScales = doubleArrayOf(0.0,1.0,.5)
internal val trackingWeights = doubleArrayOf(.15,.50,.35)

internal data class GlintCandidate(val anchors: Anchors, val counts: List<Int>, val path: Int, val groupLag: Int) {
    val quality = min(2.0,ln1p(anchors.score))-.5*anchors.residual-.1*abs(groupLag-44)/4
    val p = anchors.midpoint
}

private fun peakPairs(
    means: LightMeans, iris: IrisCircle, predicted: Double, delta: Double,
    mode: Int, lag: Int, out: MutableList<GlintCandidate>,
) {
    if (means.litFrames < SymmetricDualCodeProtocol.MIN_LIT_FRAMES) return
    val a = dog(FloatArray(N) { means.upper[it]-means.off[it] })
    val b = dog(FloatArray(N) { means.lower[it]-means.off[it] })
    val score = FloatArray(N)
    val r = .8*iris.radius
    val dy = floor(delta).toInt()
    val f = delta-dy
    fun positive(m: FloatArray, i: Int) = max(0f,m[i]).toDouble()
    fun shifted(m: FloatArray, j: Int) = positive(m,j)*(1-f)+positive(m,j+W)*f
    for (y in CY-39..CY+39) for (x in CX-55..CX+55) {
        val i = y*W+x
        val j = i+dy*W
        if (j !in 0 until N-W) continue
        val good = sqrt(positive(a,i)*shifted(b,j))
        val swap = sqrt(positive(b,i)*shifted(a,j))
        score[i] = sqrt(good*max(0.0,good-swap)).toFloat()
    }
    val peaks = mutableListOf<Int>()
    for (y in CY-38..CY+38) {
        if (abs(y+delta-CY)>=39) continue
        next@ for (x in CX-54..CX+54) {
            val k = y*W+x
            if (score[k]<1.8 || hypot(x-iris.p.x,y-iris.p.y)>r) continue
            for (j in -1..1) for (i in -1..1) if (score[k+j*W+i]>score[k]) continue@next
            peaks.add(k)
        }
    }
    val seeds = mutableListOf<XY>()
    for (i in peaks.sortedByDescending { score[it] }) {
        val seed = XY((i%W).toDouble(),(i/W).toDouble())
        if (seeds.any { (seed-it).length()<=2.5 }) continue
        if (seeds.size==9) break
        seeds += seed
        val u = refine(a,seed)
        val v = refine(b,seed+XY(0.0,delta))
        val d = v-u
        val error = min(hypot(d.x,d.y-predicted),hypot(d.x,d.y-delta))
        val p = (u+v)*.5-center
        if (error>1.5 || d.y<=0 || max((u-iris.p).length(),(v-iris.p).length())>r ||
            abs(p.x)>46 || abs(p.y)>30 || a[u.y.roundToInt()*W+u.x.roundToInt()]<1.5 ||
            b[v.y.roundToInt()*W+v.x.roundToInt()]<1.5) continue
        val pair = Anchors(u,v,score[i].toDouble(),error,false)
        out += GlintCandidate(pair,means.counts,mode,lag)
    }
}

internal fun PreparedReflection.glintCandidates(
    time: DualCodeTiming, predicted: Double, train: List<AlignedEye>, flow: List<XY>,
): List<GlintCandidate> {
    val delta = means.pursuit(circle.radius,predicted)
    val all = mutableListOf<GlintCandidate>()
    val scratch = FloatArray(120*88)
    for (mode in trackingScales.indices) {
        val frames = if (mode==0) train else train.mapIndexed { i,row ->
            row.copy(image = GlintShift(row.image,flow[i],trackingScales[mode]).rounded(scratch))
        }
        val track = means.track.copy(frames=frames)
        for (lag in 40..48 step 4) {
            val group = track.means(time,lag.toDouble()) ?: continue
            peakPairs(group,circle,predicted,delta,mode,lag,all)
        }
    }
    val kept = mutableListOf<GlintCandidate>()
    for (candidate in all.sortedByDescending { it.quality }) {
        if (kept.none { (it.p-candidate.p).length()<2.4 }) kept += candidate
        if (kept.size==10) return kept
    }
    // 原版神经定位和差分定位只能提名候选，不能绕过新验码。
    if (points.residual<=1.5 && (points.neural || points.score>=1.8) &&
        kept.none { (it.p-points.midpoint).length()<1.7 }) {
        kept += GlintCandidate(points,means.counts,0,fit.lag.toInt())
    }
    return kept
}

internal data class LockedGlint(val candidate: GlintCandidate, val lag: Int, val merit: Double)

/** 只在前段确定点位及读取时延。接口不接收留出段数据。 */
internal fun chooseGlint(
    time: DualCodeTiming, iris: IrisCircle, train: List<AlignedEye>, flow: List<XY>, proposals: List<GlintCandidate>,
): LockedGlint? {
    if (proposals.isEmpty()) return null
    val reader = GlintReadout(train)
    val codes = (28..60 step 4).map { GlintExposure(time,train,it,false) }
    return proposals.map { c ->
        val shifts = train.mapIndexed { i,row -> GlintShift(row.image,flow[i],trackingScales[c.path]) }
        val channel = reader.channel(c.anchors,shifts)
        val priorResponse = channel.response(glintPrior)
        val code = codes.maxBy {
            priorResponse.inner(channel.op.project(it.levels[0]).normalized())-.00035*(it.lag-44)*(it.lag-44)
        }
        val m = channel.op.project(code.levels[0]).normalized()
        val b = channel.response(channel.fit(m,glintPrior)).normalized().inner(m)
        val s = channel.polarity.inner(channel.op.project(code.polarity).normalized())
        val dist = (c.p-iris.p).length()/iris.radius
        val merit = b+.55*s-.1*c.anchors.residual-.16*dist*dist+.025*min(3.0,ln1p(c.anchors.score))
        LockedGlint(c,code.lag,merit)
    }.maxByOrNull { it.merit }
}
