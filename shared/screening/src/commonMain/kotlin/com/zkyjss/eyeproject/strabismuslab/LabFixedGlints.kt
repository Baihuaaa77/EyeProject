package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.abs

/** 同灯时间检验与异灯方向检验。跨灯配准只给实测峰排序，不把预测坐标写成观测。 */
internal object FixedGlints {
    private data class Lamp(
        val evidence: LabLampEvidence, val delta: FloatArray, val peaks: List<FixedSpot>,
    ) {
        val verified = evidence.candidates.indices.filter { evidence.candidates[it].verified }
        val solo = verified.firstOrNull()?.takeIf { evidence.chips >= 4 && !evidence.rival }
    }
    private data class Match(val a: Int, val b: Int, val error: Double, val score: Double)

    private fun auc(on: List<FixedChip>, off: List<FixedChip>, p: FixedPoint): Double {
        if (on.isEmpty() || off.isEmpty()) return 0.0
        val dark = off.map { FixedPeaks.strength(it.image, p) }
        var count = 0.0
        for (chip in on) {
            val value = FixedPeaks.strength(chip.image, p)
            for (base in dark) count += if (value > base) 1.0 else if (value == base) .5 else 0.0
        }
        return count / (on.size * off.size)
    }

    private fun lamp(stack: FixedStack, slot: Int): Lamp {
        val on = stack.chips.filter { it.slot == slot }
        val dark = stack.off
        fun subtract(a: List<FixedChip>, b: List<FixedChip>): FloatArray {
            val u = a.averageImage()
            val v = b.averageImage()
            for (i in u.indices) u[i] -= v[i]
            return u
        }
        if (on.size < 2 || dark.size < 4) return Lamp(
            LabLampEvidence(slot, on.size, emptyList(), null, "FEW_CHIPS"), FloatArray(0), emptyList())
        val delta = subtract(on, dark)
        val all = FixedPeaks.find(delta)
        if (all.isEmpty()) return Lamp(
            LabLampEvidence(slot, on.size, emptyList(), null, "NO_COMPACT_PEAK"), delta, all)
        val lightFolds = List(2) { i -> on.filterIndexed { index, _ -> index % 2 == i } }
        val darkFolds = List(2) { i -> dark.filterIndexed { index, _ -> index % 2 == i } }
        val folds = List(2) { FixedPeaks.find(subtract(lightFolds[it], darkFolds[it])) }
        val candidates = all.map { spot ->
            val near = folds.map { list ->
                list.minByOrNull { (it.p - spot.p).norm }?.takeIf { (it.p - spot.p).norm <= 3.0 }
            }
            val a = near[0]
            val b = near[1]
            val gap = if (a != null && b != null) (a.p - b.p).norm else null
            val held = if (a != null && b != null) minOf(
                auc(lightFolds[1], darkFolds[1], a.p), auc(lightFolds[0], darkFolds[0], b.p),
            ) else null
            val scale = stack.radius / FR
            LabPeak((spot.p.x - FM) * scale, (spot.p.y - FM) * scale, spot.amplitude,
                spot.width / FR, held, gap?.div(FR), spot.score, gap != null && gap <= 3 && held != null && held >= .85)
        }
        val viable = candidates.filter { it.verified }
        val rival = viable.size > 1 && viable[1].score >= .8 * viable[0].score
        val reason = when {
            viable.isEmpty() -> "FOLD_UNVERIFIED"
            rival -> "RIVAL_PEAK"
            on.size < 4 -> "NEEDS_CROSS"
            else -> "INDEPENDENT"
        }
        return Lamp(LabLampEvidence(slot, on.size, candidates, null, reason, rival), delta, all)
    }

    fun evaluate(stack: FixedStack, iris: LabIrisReview, plan: LabFixedPlan, intr: LabCameraIntrinsics): LabEyeWitness {
        val a = lamp(stack, 1)
        val b = if (plan.dual) lamp(stack, 2) else null
        val lamps = listOfNotNull(a, b)
        val visible = stack.chips.sumOf { it.frames.size }
        val scale = stack.radius / FR
        val nominal = iris.darkRadiusPx?.takeIf { abs(it / stack.radius - 1) <= .2 } ?: stack.radius
        val z = intr.fx * CornealOptics3D.CORNEA_DIAMETER_MM * .5 / nominal
        val r = CornealOptics3D.CORNEA_RADIUS_MM
        val travel = if (b != null && intr.isValid && z in 120.0..1200.0)
            intr.fy * r * plan.separationMm / (2 * z * (z + r)) / scale else null
        val move = FixedPoint(0.0, travel ?: 0.0)
        fun evidence(state: String, selected: Map<Int, Int> = emptyMap(), compare: Pair<Int, Int>? = null): LabEyeWitness {
            val pair = compare ?: if (b != null && a.verified.isNotEmpty() && b.verified.isNotEmpty())
                a.verified.first() to b.verified.first() else null
            val d = if (b != null && pair != null) b.peaks[pair.second].p - a.peaks[pair.first].p else null
            return LabEyeWitness(visible, stack.off.size, iris, lamps.map { l ->
                val key = l.evidence.slot
                l.evidence.copy(selected = selected[key],
                    reason = if (key in selected) state else l.evidence.reason)
            }, state, travel?.times(scale), d?.y?.times(scale),
                d?.let { (it - move).norm * scale }, d?.norm?.times(scale), d?.let { (it + move).norm * scale })
        }

        // 两盏都能独立供证时，不能通过择优取一盏绕过方向冲突。
        if (b != null && a.verified.isNotEmpty() && b.verified.isNotEmpty()) {
            if (travel == null || travel < .8) return evidence("UNRESOLVED_MOTION")
            val matches = mutableListOf<Match>()
            fun follows(img: FloatArray, start: FixedPoint, delta: FixedPoint): Boolean {
                val positive = FixedPeaks.strength(img, start + delta)
                return positive > maxOf(FixedPeaks.strength(img, start), FixedPeaks.strength(img, start - delta))
            }
            for (i in a.verified) for (j in b.verified) {
                val top = a.peaks[i]
                val bottom = b.peaks[j]
                val err = (bottom.p - top.p - move).norm
                if (err > minOf(2.0, travel * .5)) continue
                if (!follows(b.delta, top.p, move) || !follows(a.delta, bottom.p, move * -1.0)) continue
                val score = (top.amplitude / (top.amplitude + 6.0) + bottom.amplitude / (bottom.amplitude + 6.0)) /
                    (1 + err * err)
                matches += Match(i, j, err, score)
            }
            val best = matches.maxByOrNull { it.score } ?: return evidence("MOTION_CONFLICT")
            if (matches.any { it != best && it.score >= .8 * best.score }) return evidence("RIVAL_PATHS")
            return evidence("CROSS", mapOf(1 to best.a, 2 to best.b), best.a to best.b)
        }
        val single = lamps.singleOrNull { it.solo != null }
        if (single != null) return evidence("SINGLE", mapOf(single.evidence.slot to requireNotNull(single.solo)))
        return evidence(when {
            lamps.any { it.evidence.rival } -> "RIVAL_PEAK"
            lamps.all { it.evidence.chips < 4 } || stack.off.size < 4 -> "FEW_CHIPS"
            else -> "NO_VERIFIED_PEAK"
        })
    }
}
