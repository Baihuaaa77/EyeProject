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

/** 沿用实验采集的三帧中位数和连续就位时间。失去测距或相机中断后重新累计。 */
internal class StrabismusDistance {
    private val recent = ArrayDeque<Float>(3)
    private var since: Long? = null
    private var last: Long? = null

    fun clear() {
        recent.clear()
        since = null
        last = null
    }

    fun observe(time: Long, distanceCm: Float, bothEyes: Boolean): Float {
        if (distanceCm !in 10f..100f) {
            clear()
            return 0f
        }
        if (!fresh(time)) clear()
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

    fun ready(time: Long) = fresh(time) &&
        since?.let { time - it >= StrabismusProtocol.DISTANCE_HOLD_MS } == true
}
