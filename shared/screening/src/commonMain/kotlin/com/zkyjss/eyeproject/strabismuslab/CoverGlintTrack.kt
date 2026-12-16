package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.Point2f
import com.zkyjss.eyeproject.core.model.ReflexCandidate
import kotlin.math.hypot

/**
 * 用看近双灯锚点将不同灯的观测换算到上灯参考系。锚点按虹膜半径计，轨迹按直径计。
 * 历史和锚点只参与选点，输出始终是当前相机帧中的真实候选，不插值、不贴回锚点。
 */
internal class CoverGlintTrack {
    /** 两灯相对于同一虹膜的差以半径计。只调整测量参考系，保留原始图像坐标。 */
    fun reference(center: Point2f, diameter: Float, eye: SymmetricEyeSolution, slot: Int): Point2f =
        if (slot == 1) center else Point2f(
            center.x + ((eye.glint2RelX - eye.glint1RelX) * diameter * .5).toFloat(),
            center.y + ((eye.glint2RelY - eye.glint1RelY) * diameter * .5).toFloat(),
        )

    private var lastTime: Long? = null
    private var lastX = 0.0
    private var lastY = 0.0

    fun clear() { lastTime = null }

    fun select(
        timeMs: Long, center: Point2f, diameter: Float, anchorX: Double, anchorY: Double,
        candidates: List<ReflexCandidate>,
    ): ReflexCandidate? {
        if (diameter !in 12f..400f || !anchorX.isFinite() || !anchorY.isFinite() ||
            !center.x.isFinite() || !center.y.isFinite()) return null
        val previous = lastTime
        if (previous != null && timeMs <= previous) return null
        val recent = previous != null && timeMs - previous <= 180L
        var best: ReflexCandidate? = null
        var bestScore = Double.NEGATIVE_INFINITY
        var secondScore = Double.NEGATIVE_INFINITY
        for (spot in candidates) {
            val x = (spot.point.x - center.x).toDouble() / diameter
            val y = (spot.point.y - center.y).toDouble() / diameter
            val offset = hypot(x - anchorX / 2, y - anchorY / 2)
            val movement = if (recent) hypot(x - lastX, y - lastY) else 0.0
            if (!offset.isFinite() || offset > .16 || movement > .095 ||
                !spot.quality.isFinite() || spot.contrast < 14f || !spot.contrast.isFinite()) continue
            // 暗码或遮挡过渡时，较弱的点还须紧邻参考位置或上一帧，且有形态和信噪比支持。
            if (spot.quality < .32f && !(spot.quality >= .17f && spot.shapeScore >= .4f &&
                    spot.snr >= 6f && offset <= .09 && (!recent || movement <= .07))) continue
            val score = spot.quality.coerceAtMost(.6f) - 3.0 * offset - 3.5 * movement
            if (score > bestScore) {
                secondScore = bestScore
                bestScore = score
                best = spot
            } else if (score > secondScore) secondScore = score
        }
        val selected = best ?: return null
        if (bestScore - secondScore < .045) return null
        lastTime = timeMs
        lastX = (selected.point.x - center.x).toDouble() / diameter
        lastY = (selected.point.y - center.y).toDouble() / diameter
        return selected
    }
}
