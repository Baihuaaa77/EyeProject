package com.zkyjss.strabismusclinical

/**
 * Camera2 只有 REALTIME 明确与 elapsedRealtime 共用时基。
 * 对未声明的机型，先保留本来就能与宿主时钟配对的值；只在原值无法配对且
 * 计入设备休眠时长后落回同一曝光窗口时使用换算值。永不拿到帧时间冒充曝光时间。
 */
internal data class CaptureClock(val rawMs: Long, val sourceMs: Long?, val basis: String) {
    companion object {
        fun resolve(raw: Long, host: Long, realtime: Boolean, sleepMs: Long): CaptureClock {
            val valid = raw > 0 && host >= raw && host - raw <= 250
            if (valid) return CaptureClock(raw, raw, if (realtime) "REALTIME" else "UNKNOWN_RAW")
            if (!realtime && raw > 0 && sleepMs in 1..host && host - sleepMs - raw in 0L..250L) {
                return CaptureClock(raw, raw + sleepMs, "UNKNOWN_UPTIME_ESTIMATE")
            }
            return CaptureClock(raw, null, if (realtime) "REALTIME_UNALIGNED" else "UNKNOWN_UNALIGNED")
        }
    }
}
