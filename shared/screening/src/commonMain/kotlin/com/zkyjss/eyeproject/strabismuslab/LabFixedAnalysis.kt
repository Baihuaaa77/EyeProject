package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.abs

/** 固定双灯和等预算中心单灯共用读出。运行时机是第 8 秒之后，6 秒分支严格只读前缀。 */
internal object LabFixedAnalysis {
    private const val LIMIT = 2.0
    private data class Eye(val witness: LabEyeWitness, val stack: FixedStack?, val profile: FixedIris.Profile?)

    private fun eye(rows: List<FixedExposure>, plan: LabFixedPlan, intr: LabCameraIntrinsics): Eye {
        val stack = FixedImages.prepare(rows)
        if (stack == null || stack.off.size < 4 || stack.on.size < 2) {
            val counts = rows.distinctBy { it.chip }.groupingBy { it.slot }.eachCount()
            val lamps = (1..if (plan.dual) 2 else 1).map {
                LabLampEvidence(it, counts[it] ?: 0, emptyList(), null, "FEW_CHIPS")
            }
            return Eye(LabEyeWitness(rows.size, counts[0] ?: 0, null, lamps, "FEW_CHIPS"), null, null)
        }
        val review = FixedIris.review(stack, intr.fx)
        return Eye(FixedGlints.evaluate(stack, review.iris, plan, intr), stack, review.profile)
    }

    private fun read(
        slot: Int, plan: LabFixedPlan, intr: LabCameraIntrinsics, left: Eye, right: Eye,
        normal: FixedPoint?,
    ): LabSlotReading? {
        fun Eye.observed(): LabPeak? {
            val lamp = witness.lamps.firstOrNull { it.slot == slot } ?: return null
            return lamp.candidates.getOrNull(lamp.selected ?: return null)
        }
        val l = left.witness.iris ?: return null
        val r = right.witness.iris ?: return null
        if ("IRIS_UNRESOLVED" in l.warnings || "IRIS_UNRESOLVED" in r.warnings) return null
        val gl = left.observed() ?: return null
        val gr = right.observed() ?: return null
        // 只有双眼在同一个实际亮码里共同出现的帧才计入覆盖。预测帧不计数。
        val other = right.stack!!.on.associateBy { it.index }
        val joint = left.stack!!.on.filter { it.slot == slot }.mapNotNull { a ->
            val b = other[a.index]?.takeIf { it.slot == slot } ?: return@mapNotNull null
            a.frames.intersect(b.frames).size.takeIf { it > 0 }
        }
        if (joint.size < 2 || !intr.isValid) return null
        val lc = FixedPoint(l.refX + l.centerDxPx, l.refY + l.centerDyPx)
        val rc = FixedPoint(r.refX + r.centerDxPx, r.refY + r.centerDyPx)
        val source = intr.copy(lightOffsetXMm = plan.fixationXMm, lightOffsetYMm = plan.yMm(slot))
        val sign = if (r.refX > l.refX) 1.0 else -1.0
        fun solve(a: FixedPoint, b: FixedPoint): LabRawPrism? {
            val v = CornealOptics3D.solveAtFixation(
                a.x, a.y, l.refX + gl.dxPx, l.refY + gl.dyPx, 2 * l.radiusPx,
                b.x, b.y, r.refX + gr.dxPx, r.refY + gr.dyPx, 2 * r.radiusPx,
                source, sign, false, plan.fixationXMm, plan.fixationYMm,
            ) ?: return null
            return LabRawPrism(v.hdeAsymmetryPrism, v.hdeVergencePrism, v.vdePrism).takeIf {
                it.h.isFinite() && it.c.isFinite() && it.v.isFinite()
            }
        }
        val measured = solve(lc, rc) ?: return null
        val normalV = normal?.let { relative ->
            val baseline = lc - rc
            val n = FixedPoint(-baseline.y, baseline.x) * (1 / baseline.norm)
            val shift = n * ((relative.x * n.x + relative.y * n.y) * .25 * (l.radiusPx + r.radiusPx))
            solve(lc + shift, rc - shift)?.v
        }
        return LabSlotReading(slot, measured, joint.sum(), joint.size, normalV)
    }

    private fun window(
        start: Int, end: Int, plan: LabFixedPlan, intr: LabCameraIntrinsics, clock: FixedClock,
        leftRows: List<GlintObservationFrame>, rightRows: List<GlintObservationFrame>,
    ): LabFixedWindow {
        val l = eye(clock.align(leftRows, start, end), plan, intr)
        val r = eye(clock.align(rightRows, start, end), plan, intr)
        val normal = if (l.profile != null && r.profile != null) FixedIris.normalCheck(l.profile, r.profile) else null
        val readings = (1..if (plan.dual) 2 else 1).mapNotNull { read(it, plan, intr, l, r, normal) }
        val warnings = buildSet {
            for (e in listOf(l, r)) {
                addAll(e.witness.iris?.warnings ?: listOf("IRIS_MISSING"))
                if (e.witness.lamps.any { it.rival }) add("GLINT_RIVAL")
            }
            if (readings.any { it.normalReviewV != null && abs(it.normalReviewV - it.prism.v) > LIMIT })
                add("IRIS_NORMAL_CONFLICT")
            if (readings.size == 2 && readings[0].prism.gap(readings[1].prism) > LIMIT) add("LAMP_DISAGREEMENT")
            if (!intr.isValid) add("NO_INTRINSICS")
        }
        return LabFixedWindow(start, end, l.witness, r.witness, readings, warnings.toList())
    }

    private fun combine(full: LabFixedWindow, first: LabFixedWindow, last: LabFixedWindow): LabFixedEstimate {
        val all = listOf(full, first, last)
        val slots = all.map { w -> w.readings.map { it.slot }.toSet() }.reduce { a, b -> a.intersect(b) }.sorted()
        fun LabFixedWindow.prism(): LabRawPrism? {
            val q = readings.filter { it.slot in slots }.map { it.prism }
            return if (q.isEmpty()) null else LabRawPrism(q.map { it.h }.average(), q.map { it.c }.average(), q.map { it.v }.average())
        }
        val a = first.prism()
        val b = last.prism()
        val c = full.prism()
        val gap = if (a != null && b != null) a.gap(b) else null
        val drift = if (a != null && b != null && c != null)
            c.gap(LabRawPrism((a.h + b.h) / 2, (a.c + b.c) / 2, (a.v + b.v) / 2)) else null
        val warnings = all.flatMap { it.warnings }.toMutableSet()
        if (drift != null && drift > LIMIT) warnings += "FULL_HALF_CONFLICT"
        val reason = when {
            "NO_INTRINSICS" in warnings -> "NO_INTRINSICS"
            slots.isEmpty() -> {
                val states = all.flatMap { listOf(it.left.state, it.right.state) }
                listOf("MOTION_CONFLICT", "RIVAL_PATHS", "RIVAL_PEAK", "FEW_CHIPS", "NO_VERIFIED_PEAK")
                    .firstOrNull { it in states } ?: if ("IRIS_UNRESOLVED" in warnings) "IRIS_UNRESOLVED" else "NO_COMMON_LAMP"
            }
            gap == null || gap > LIMIT -> "HALF_DISAGREEMENT"
            else -> "STABLE"
        }
        return LabFixedEstimate(full.endMs - full.beginMs, slots, c, a, b, gap, drift,
            reason == "STABLE", warnings.toList(), reason, full.readings.filter { it.slot in slots }.sumOf { it.jointFrames })
    }

    fun analyze(
        plan: LabFixedPlan, intrinsics: LabCameraIntrinsics,
        left: List<GlintObservationFrame>, right: List<GlintObservationFrame>,
        events: List<LabDisplayEvent>, sourceMs: Map<Int, Long>, startMs: Long,
    ): LabFixedReview {
        val clock = FixedClock(events, sourceMs, startMs, plan)
        val windows = mutableListOf<LabFixedWindow>()
        fun calculate(a: Int, b: Int) = window(a, b, plan, intrinsics, clock, left, right).also { windows += it }
        fun estimate(a: Int, b: Int): LabFixedEstimate {
            val middle = (a + b) / 2
            return combine(calculate(a, b), calculate(a, middle), calculate(middle, b))
        }
        fun shown(limit: Int) = events.filter { ev ->
            val t = maxOf(ev.hostTimeSec, ev.callbackHostTimeSec) * 1000 - startMs
            ev.chip in 0 until (limit / plan.chipMs) && t >= -.001 && t < limit - .001 &&
                plan.matches(ev)
        }.distinctBy { it.chip }
        val prefix = calculate(0, 2000)
        val six = estimate(0, 6000)
        val count = shown(6000).size
        val stop = when {
            count < 48 -> "DISPLAY_INCOMPLETE"
            !six.stable -> six.reason
            six.warnings.isNotEmpty() -> six.warnings.first()
            else -> "STABLE"
        }
        // 到这里已产生影子决定。后两秒、后六秒和录像完整性都不反馈到前缀。
        val eight = estimate(0, 8000)
        val tail = if (prefix.readings.isEmpty() || !eight.stable) estimate(2000, 8000) else null
        val diff = if (six.full != null && eight.full != null) six.full.gap(eight.full) else null
        val emit = shown(8000)
        return LabFixedReview(plan, windows, six, eight, tail, stop == "STABLE", diff, emit.size,
            emit.count { it.activeLightSlot == 1 }, emit.count { it.activeLightSlot == 2 }, count, stop)
    }
}
