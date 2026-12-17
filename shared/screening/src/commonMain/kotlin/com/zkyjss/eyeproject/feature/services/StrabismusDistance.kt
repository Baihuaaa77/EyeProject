package com.zkyjss.eyeproject.feature.services

/** 看远时只改变注视方向，手机仍停在相同位置。 */
val ScreeningState.alignmentDistanceRequired: Boolean
    get() = kind == ScreeningKind.STRABISMUS && when (step) {
        ScreeningStep.ENVIRONMENT -> true
        ScreeningStep.FIXATION, ScreeningStep.COVER, ScreeningStep.PURSUIT -> guidePending
        ScreeningStep.FAR_FIXATION -> farWaiting && !guidePending
        else -> false
    }

fun ScreeningState.alignmentDistanceCue(): String {
    val target = StrabismusProtocol.DISTANCE_CM.toInt()
    return when {
        !faceDetected || !distanceCm.isFinite() || distanceCm <= 0f -> "请正对手机"
        distanceCm > target + StrabismusProtocol.DISTANCE_TOLERANCE_CM -> "手机拿近至${target}cm"
        distanceCm < target - StrabismusProtocol.DISTANCE_TOLERANCE_CM -> "手机拿远至${target}cm"
        !alignmentDistanceReady -> "请保持不动"
        else -> "距离合适"
    }
}

/** 按三帧中位数判断是否连续就位。失去测距或相机中断后重新累计。 */
internal class StrabismusDistance {
    private val recent = ArrayDeque<Float>(3)
    private var since: Long? = null
    private var last: Long? = null
    val blinkGate = IrisBlinkGate()
    var blinkPaused = false
        private set

    var resumedAfterMs = 0L
        private set

    fun clear() {
        blinkGate.clear()
        resetReadings()
    }

    private fun resetReadings() {
        blinkPaused = false
        resumedAfterMs = 0L
        recent.clear()
        since = null
        last = null
    }

    fun observe(time: Long, distanceCm: Float, bothEyes: Boolean, blinking: Boolean = false): Float {
        // 短眨眼保持界面和已积累的就位时间。本帧没有实测距离，不能用于光学采样。
        val previous = last
        resumedAfterMs = 0L
        if (blinking && previous != null && time - previous in 0L..IrisBlinkGate.MAX_HOLD_MS) {
            blinkPaused = true
            return 0f
        }
        if (blinking || distanceCm !in 10f..100f) {
            resetReadings()
            return 0f
        }
        if (!fresh(time)) resetReadings()
        if (blinkPaused && previous != null) {
            resumedAfterMs = time - previous
            since = since?.plus(resumedAfterMs)
            blinkPaused = false
        }
        if (recent.size == 3) recent.removeFirst()
        recent.addLast(distanceCm)
        val d = when (recent.size) {
            1 -> recent.first()
            2 -> (recent.first() + recent.last()) / 2f
            else -> recent.sorted()[1]
        }
        last = time
        if (!bothEyes || !StrabismusProtocol.cameraDistanceOk(d)) since = null
        else if (since == null) since = time
        return d
    }

    private fun fresh(time: Long) = last?.let { time - it in 0L..CoverDetector.MAX_FRAME_GAP_MS } == true

    fun ready(time: Long): Boolean {
        val start = since ?: return false
        val measured = last ?: return false
        if (!fresh(time) || (blinkPaused && time - measured > IrisBlinkGate.MAX_HOLD_MS)) return false
        val end = if (blinkPaused) measured else time
        return end - start >= StrabismusProtocol.DISTANCE_HOLD_MS
    }
}
