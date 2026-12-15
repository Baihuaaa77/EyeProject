package com.zkyjss.eyeproject.core.camera

/** 一次 CameraX 绑定独占，曝光回调和关键点推理可先后到达。 */
internal class CameraFrameClock {
    @Volatile var realtime: Boolean = false
    private val exposures = linkedMapOf<Long, Long>()

    /** Camera2 的 REALTIME 与 elapsedRealtime 同源，UNKNOWN 通常使用不计深睡的 uptime。 */
    fun exposureStartNanos(sensorNs: Long, elapsedNs: Long, uptimeNs: Long): Long? {
        if (sensorNs <= 0) return null
        fun aligned(time: Long) = time.takeIf { it > 0 && elapsedNs - it in 0L..1_000_000_000L }
        return if (realtime) aligned(sensorNs)
        else aligned(sensorNs + (elapsedNs - uptimeNs)) ?: aligned(sensorNs)
    }

    @Synchronized
    fun recordExposure(sensorNs: Long, durationNs: Long) {
        if (sensorNs <= 0 || durationNs <= 0) return
        exposures[sensorNs] = durationNs
        while (exposures.size > 32) exposures.remove(exposures.keys.first())
    }

    @Synchronized
    fun takeExposure(sensorNs: Long): Long? = exposures.remove(sensorNs)
}
