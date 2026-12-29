package com.zkyjss.eyeproject.strabismuslab

import kotlinx.serialization.Serializable

/** 科研版全屏编码映光布局。默认 POINT 保持既有采集协议不变。 */
@Serializable
enum class LabStimulusLayout(val protocolId: String) {
    POINT("POINT-V1"),
    FULL_SCREEN_CODED("FULLSCREEN-CODED-3X2-V1"),
}

/**
 * 全屏编码采用竖屏 3 行 × 2 列大区（6 区块），中央固视点始终固定。
 * 竖屏手机高宽比约 2:1，33 cm 处角膜整屏倒影约 6 × 13 px；3×2 划分使单块倒影约 3 × 4.3 px，
 * 避免 2×3 在水平方向仅有 ~2 px 宽引起的严重混叠。
 * 每个 125 ms 槽严格保持 3 区亮 / 3 区暗，前后 32 槽均平衡，避免整屏共模闪烁干扰相机自动曝光。
 */
@Serializable
data class LabFullScreenPlan(
    val protocolId: String = LabStimulusLayout.FULL_SCREEN_CODED.protocolId,
    val rows: Int = 3,
    val columns: Int = 2,
    val chipMs: Int = 125,
    val chips: Int = 64,
    val tileMasks: List<Int> = defaultFullScreenTileMasks(),
) {
    val tileCount: Int get() = rows * columns

    fun mask(chip: Int): Int = tileMasks.getOrNull(chip) ?: 0
    fun isOn(chip: Int, tile: Int): Boolean = tile in 0 until tileCount && (mask(chip) and (1 shl tile)) != 0
    fun tileColumn(tile: Int): Int = tile % columns
    fun tileRow(tile: Int): Int = tile / columns

    /** 区块中心在整屏 [-1, 1] 归一化坐标系中的位置，用于离线 3×2 网格拓扑与屏幕中心反演。 */
    fun tileCenterNormX(tile: Int): Double = ((tileColumn(tile) + 0.5) / columns) * 2.0 - 1.0
    fun tileCenterNormY(tile: Int): Double = ((tileRow(tile) + 0.5) / rows) * 2.0 - 1.0
}

/**
 * 64 槽、每槽严格 3/6 亮区的平衡等角恒重码（由互补掩码对构造并经移位/倒序相关性优化）：
 * - 每块全段严格 32 亮 / 32 暗，前 32 槽与后 32 槽各自严格 16 亮 / 16 暗；
 * - 全部 15 对区块两两互相关落在 [-0.250, -0.125]，紧贴 6 通道零和等角下界 -0.200；
 * - 全部 36 对单槽移位相关 |r| <= 0.125，双槽移位与倒序最大正相关 <= 0.1875，单区最长连续同态 <= 4 槽。
 */
fun defaultFullScreenTileMasks(): List<Int> = listOf(
    38, 7, 13, 21, 50, 22, 35, 42, 28, 44, 7, 26, 14, 56, 50, 37,
    28, 56, 21, 11, 11, 19, 52, 42, 41, 52, 19, 13, 25, 35, 44, 49,
    14, 41, 22, 14, 19, 56, 26, 52, 37, 56, 28, 38, 50, 11, 35, 37,
    22, 7, 44, 42, 11, 49, 7, 26, 52, 25, 13, 38, 21, 25, 49, 41,
)

/** 单次尝试独立核算。回调反映软件更新，不代表屏幕的实际出光时刻。 */
data class LabScreenTiming(
    val attempt: Int,
    val totalChips: Int,
    val missing: List<Int>,
    val longestGapMs: Long,
    val callbacks: Int,
) {
    val covered: Int get() = totalChips - missing.size
    val summary: String get() = buildString {
        append("$covered/$totalChips 槽")
        if (missing.isNotEmpty()) {
            append(" · 缺 " + missing.take(5).joinToString("、"))
            if (missing.size > 5) append("…")
        }
        if (callbacks >= 2) append(" · 最长间隔 $longestGapMs ms")
    }
}

internal fun LabFullScreenPlan.timing(attempt: Int, events: List<LabDisplayEvent>): LabScreenTiming {
    val seen = BooleanArray(chips)
    var gap = 0.0
    var previous: Double? = null
    var count = 0
    for (event in events) {
        if (event.screenPatternProtocol != protocolId) continue
        previous?.let { gap = maxOf(gap, event.hostTimeSec - it) }
        previous = event.hostTimeSec
        count++
        val chip = event.chip
        if (chip in seen.indices && event.screenPatternMask == mask(chip)) seen[chip] = true
    }
    return LabScreenTiming(attempt, chips, seen.indices.filterNot { seen[it] }, (gap * 1000 + .5).toLong(), count)
}
