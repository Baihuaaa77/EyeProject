package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.max

/** 保存决定是否通过的证据，便于按眼核对真机录像。两个方向票分别来自前段和留出段。 */
data class DualGlintEvidence(
    val earlyPolarity: Double,
    val latePolarity: Double,
    val orderScore: Double,
    val orderRank: Int,
    val axisVotes: Int,
    val candidates: Int,
)

private class SegmentReading(
    val brightness: DoubleArray,
    val polarity: Double,
    val coefficients: List<DoubleArray>,
    val vote: Int,
    val order: LampOrder?,
)

/** 三条路径共用时延和位置。前段拟合一次，留出段只能读取已经锁定的权重。 */
private fun readSegment(
    time: DualCodeTiming, rows: List<AlignedEye>, motion: List<XY>, locked: LockedGlint,
    trained: List<DoubleArray>? = null,
): SegmentReading? {
    val held = trained != null
    val exposure = GlintExposure(time,rows,locked.lag,held)
    val reader = GlintReadout(rows)
    val coeffs = mutableListOf<DoubleArray>()
    val forms = mutableListOf<LampForm>()
    val maps = FreeGlintMaps(locked.candidate.p,exposure)
    val bright = DoubleArray(exposure.levels.size)
    var polarity = 0.0
    for (j in trackingScales.indices) {
        val shifts = rows.mapIndexed { i,f -> GlintShift(f.image,motion[i],trackingScales[j]) }
        val channel = reader.channel(locked.candidate.anchors,shifts)
        val weight = trackingWeights[j]
        val m = channel.op.project(exposure.levels[0]).normalized()
        val coef = trained?.get(j) ?: channel.fit(m,glintPrior)
        coeffs += coef
        val response = channel.response(coef).normalized()
        bright[0] += weight*response.inner(m)
        for (k in 1 until bright.size) {
            bright[k] += weight*response.inner(channel.op.project(exposure.levels[k]).normalized())
        }
        polarity += weight*channel.polarity.inner(channel.op.project(exposure.polarity).normalized())
        if (!maps.add(channel,shifts,weight)) return null
        if (held) forms += LampForm(channel,exposure,weight)
    }
    return SegmentReading(bright,polarity,coeffs,maps.vote(),if (held) lampOrder(forms) else null)
}

private data class DecodedPair(
    val chosen: GlintCandidate, val verify: Verification, val evidence: DualGlintEvidence, val accepted: Boolean,
)

private fun PreparedReflection.decode(time: DualCodeTiming, predicted: Double): DecodedPair? {
    val frames = means.track.frames
    val split = frames.indexOfFirst { it.frame.timeMs >= time.split }
    val start = frames.indexOfFirst { it.frame.timeMs > time.ticks.first().timeMs+76 }
    if (start<0 || split-start<12 || frames.size-split<12 || circle.confidence<1.5 ||
        !predicted.isFinite() || predicted<=0 || predicted>H) return null
    val train = frames.subList(0,split)
    val early = frames.subList(start,split)
    val flow = glintFlow(train,split,circle.p,false)
    val proposals = glintCandidates(time,predicted,train,flow)
    val locked = chooseGlint(time,circle,early,flow.subList(start,split),proposals) ?: return null
    val motion = glintFlow(frames,split,locked.candidate.p,true)
    val fit = readSegment(time,early,motion.subList(start,split),locked) ?: return null
    val valid = readSegment(time,frames.drop(split),motion.drop(split),locked,fit.coefficients) ?: return null
    val order = valid.order ?: return null
    var wrong = -1.0
    for (k in 1 until valid.brightness.size) wrong = max(wrong,valid.brightness[k])
    val verify = Verification(locked.lag.toDouble(),fit.brightness[0],valid.brightness[0],wrong)
    val evidence = DualGlintEvidence(fit.polarity,valid.polarity,order.score,order.rank,fit.vote+valid.vote,proposals.size)
    return DecodedPair(locked.candidate,verify,evidence,
        verify.passed && fit.polarity>0 && valid.polarity>0 && order.passed)
}

/** 无合格候选时可留初始坐标供排查，但该眼两项验证均失败，不得用于报告和标定。 */
internal fun PreparedReflection.solve(time: DualCodeTiming, predicted: Double): SymmetricEyeSolution {
    val result = decode(time,predicted)
    val pair = result?.chosen?.anchors ?: points
    val counts = result?.chosen?.counts ?: means.counts
    val verify = result?.verify
    val track = means.track
    val train = track.frames.takeWhile { it.frame.timeMs < time.split }
    val offset = train.map { it.pos }.middle() - train.map { it.original }.middle()
    val radius = circle.radius
    val a = (pair.upper-center+offset)*(1/radius)
    val b = (pair.lower-center+offset)*(1/radius)
    val refined = (circle.p-center+offset)*(1/radius)
    return SymmetricEyeSolution(
        a.x,a.y,b.x,b.y,refined.x,refined.y,pair.score,pair.residual,
        verify?.train ?: 0.0,verify?.held ?: 0.0,verify?.wrong ?: 0.0,result?.accepted == true,result != null,
        counts[1],counts[2],counts[0],verify?.lag ?: 0.0,track.neural,pair.neural,circle.confidence,
        fit.background != null,result?.evidence,
    )
}
