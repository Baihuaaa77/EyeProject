package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.roundToLong

internal typealias LabPair = Pair<CornealCodeV8Result?, CornealCodeV8Result?>

/**
 * 固定中心、8 秒、125 ms 的科研协议。先跑原验码，只有确有必要才增加光流或后段计算。
 * 选段只使用开头两秒的质量证据。全段一旦检出竞争光斑或过宽光斑，不允许换段绕开。
 */
internal object LabNearAnalysis {
    const val FULL = "FULL"
    const val FLOW = "FULL_LK"
    const val TAIL = "TAIL_LK"

    data class Window(
        val pair: LabPair,
        val quality: LabWindowQuality,
        val leftShift: Map<Int, LabEyeRegistration.Shift>,
        val rightShift: Map<Int, LabEyeRegistration.Shift>,
    ) {
        val ok get() = quality.reason == null
        val glare get() = quality.left.gate != null || quality.right.gate != null
    }

    data class Result(
        val prefix: LabPrefixQuality,
        val windows: List<LabWindowQuality>,
        val selected: Window,
    )

    fun analyze(
        left: List<GlintObservationFrame>,
        right: List<GlintObservationFrame>,
        events: List<LabDisplayEvent>,
        sourceMs: Map<Int, Long>,
        start: Double,
        duration: Double,
        lampMm: Double,
        searchRadius: Float,
        fps: Int,
        compareFlow: Boolean = false,
    ): Result {
        val prefix = LabPrefixProbe.evaluate(left, right, events, sourceMs, start, searchRadius)
        val logs = mutableListOf<LabWindowQuality>()
        fun run(mode: String): Window {
            val offset = if (mode == TAIL) 2.0 else 0.0
            val begin = start + offset
            val length = duration - offset
            val half = begin + length * .5
            val l0 = left.filter { it.hostTimeSec >= begin }
            val r0 = right.filter { it.hostTimeSec >= begin }
            val lt = if (mode != FULL) LabEyeRegistration.stabilize(l0, half) else null
            val rt = if (mode != FULL) LabEyeRegistration.stabilize(r0, half) else null
            // 配准不可信时不插值造点。后段仍可以使用未经配准的原始观测。
            val l = lt?.rows ?: l0
            val r = rt?.rows ?: r0
            val enough = CornealCodePtmfAnalyzer.canAnalyzePair(l, r, LabCodingScheme.M_SEQUENCE)
            val pair = if (enough) CornealCodePtmfAnalyzer.analyzeWindow(
                l, r, events, begin, length, .125, LabCodingScheme.M_SEQUENCE,
                lampMm, searchRadius, fps, leftRegistered = lt != null, rightRegistered = rt != null,
            ) else null to null
            val a = eyeQuality(l, pair.first, begin, half, lt?.shifts?.size ?: 0)
            val b = eyeQuality(r, pair.second, begin, half, rt?.shifts?.size ?: 0)
            val joint = simultaneous(pair)
            val reason = a.gate ?: b.gate ?: a.reason ?: b.reason ?: if (joint < 12) "FEW_JOINT_FRAMES" else null
            val quality = LabWindowQuality(mode, (offset * 1000).roundToLong(), (length * 1000).roundToLong(),
                a, b, joint, reason)
            logs += quality
            return Window(pair, quality, lt?.shifts.orEmpty(), rt?.shifts.orEmpty())
        }
        val baseline = run(FULL)
        val tail = if (prefix.tryTail && !baseline.glare && duration >= 8.0) run(TAIL) else null
        val needFlow = !baseline.ok && !baseline.glare && tail?.ok != true && tail?.glare != true
        val flow = if (needFlow || compareFlow) run(FLOW) else null
        val selected = when {
            baseline.glare -> baseline
            tail?.ok == true || tail?.glare == true -> requireNotNull(tail)
            baseline.ok -> baseline
            flow?.ok == true || flow?.glare == true -> requireNotNull(flow)
            else -> tail ?: baseline
        }
        return Result(prefix, logs, selected)
    }

    fun simultaneous(pair: LabPair): Int {
        val measured = pair.first?.frames?.filter { it.source.measured }?.mapTo(mutableSetOf()) { it.frameIndex }
            ?: return 0
        return pair.second?.frames?.count { it.source.measured && it.frameIndex in measured } ?: 0
    }

    private fun eyeQuality(rows: List<GlintObservationFrame>, code: CornealCodeV8Result?,
                           start: Double, half: Double, registered: Int): LabEyeQuality {
        val visible = rows.filter { it.visible && it.eyeOpen && it.normalizedPatch != null }
        val train = visible.count { it.hostTimeSec - start >= .15 && it.hostTimeSec < half }
        val test = visible.count { it.hostTimeSec >= half }
        val reason = when {
            code?.opticalGateRejection != null -> code.opticalGateRejection
            train < 16 -> "LOW_TRAIN_VISIBILITY"
            test < 12 -> "LOW_TEST_VISIBILITY"
            code == null || code.analysisMethod != "v1.0-ptmf-limb" -> "NO_PIXEL_ANCHOR"
            code.codeVerified -> null
            (code.trainCorrelation ?: 0.0) < .35 -> "LOW_TRAIN_CODE"
            (code.heldOutCorrelation ?: 0.0) < .30 -> "LOW_HELD_OUT_CODE"
            else -> "WEAK_CODE_MARGIN"
        }
        return LabEyeQuality(rows.size, visible.size, train, test, registered, code?.analysisMethod,
            code?.trainCorrelation, code?.heldOutCorrelation, code?.maxWrongCodeCorrelation,
            code?.codeMargin, code?.opticalGateRejection, code?.codeVerified == true, reason,
            code?.referenceRelX, code?.referenceRelY)
    }
}
