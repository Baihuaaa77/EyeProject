package com.zkyjss.eyeproject.feature.services

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeGamePalette
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.theme.rememberReducedMotion
import com.zkyjss.eyeproject.core.designsystem.theme.testReady
import com.zkyjss.eyeproject.core.designsystem.theme.testReadySoft
import com.zkyjss.eyeproject.core.designsystem.theme.testTooClose
import com.zkyjss.eyeproject.core.ui.component.EyeText
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 眼—屏距离所处区间。颜色约定：太近 = 红、太远 = 黄、合适 = 品牌主蓝、未知 = 灰；
 * MOVE_TO = 刚换了目标距离、还在移过去的路上（主色），提示「请移动到 xx 厘米处」而不是太近 / 太远。
 */
internal enum class DistanceZone { UNKNOWN, TOO_CLOSE, OK, TOO_FAR, MOVE_TO, SETTLING }

internal data class DistanceStatus(
    val zone: DistanceZone,
    val distanceCm: Float,
    val targetCm: Float,
    val toleranceCm: Float,
    val monocularEye: VisionEye? = null,
    val alignment: Boolean = false,
    val minimumOnly: Boolean = false,
) {
    /** 眼位要回到工作距离中心，其他测试沿用容差边缘。 */
    val moveCm: Int get() = when (zone) {
        DistanceZone.TOO_CLOSE, DistanceZone.TOO_FAR ->
            (abs(distanceCm - targetCm) - (if (alignment) 0f else toleranceCm)).roundToInt().coerceAtLeast(1)
        else -> 0
    }

    val title: String get() = when (zone) {
        DistanceZone.TOO_CLOSE -> "太近了"
        DistanceZone.TOO_FAR -> "太远了"
        DistanceZone.MOVE_TO -> moveToPrompt(targetCm)
        DistanceZone.SETTLING -> "请保持不动"
        DistanceZone.OK -> "距离合适"
        DistanceZone.UNKNOWN -> when (monocularEye) {
            VisionEye.RIGHT -> "让右眼对准屏幕"
            VisionEye.LEFT -> "让左眼对准屏幕"
            else -> "请正对屏幕"
        }
    }

    val detail: String get() = when (zone) {
        DistanceZone.TOO_CLOSE -> "把手机往远处移约 $moveCm cm"
        DistanceZone.TOO_FAR -> "把手机往近处移约 $moveCm cm"
        DistanceZone.SETTLING -> "约 ${distanceCm.roundToInt()} cm，请保持不动"
        DistanceZone.OK -> "约 ${distanceCm.roundToInt()} cm，保持住"
        DistanceZone.MOVE_TO -> if (distanceCm.isFinite() && distanceCm > 0f) "当前约 ${distanceCm.roundToInt()} cm，到位后视标自动出现"
            else unknownFaceDetail()
        DistanceZone.UNKNOWN -> unknownFaceDetail()
    }

    private fun unknownFaceDetail(): String = when (monocularEye) {
        VisionEye.RIGHT -> "保持遮住左眼，让右眼正对前置镜头"
        VisionEye.LEFT -> "保持遮住右眼，让左眼正对前置镜头"
        else -> "露出双眼，让摄像头看到你"
    }

    /** 语音提示（合适时不说话，避免打扰）；[repeat] 次重复时换一种说法。 */
    fun spoken(repeat: Int = 0): String? = if (zone == DistanceZone.MOVE_TO) {
        if (targetCm >= 60f) moveToPrompt(targetCm) + "，如果手臂够不到，可以点击“跳过六十七厘米检查”，直接测五十和三十三厘米。"
        else moveToPrompt(targetCm) + "。"
    } else SpokenPrompts.distance(when (zone) {
        DistanceZone.TOO_CLOSE -> -1
        DistanceZone.TOO_FAR -> 1
        DistanceZone.UNKNOWN -> when (monocularEye) {
            VisionEye.RIGHT -> 3
            VisionEye.LEFT -> 4
            else -> 2
        }
        DistanceZone.OK, DistanceZone.MOVE_TO, DistanceZone.SETTLING -> 0
    }, repeat)

    val spoken: String? get() = spoken(0)
}

internal fun ScreeningState.screeningDistanceStatus(): DistanceStatus? {
    if (pausedForBackground) return null
    val (target, tolerance) = distanceGuideTarget(this) ?: return null
    val monocular = visionEye.takeIf { (step == ScreeningStep.NEAR_VISION && it != VisionEye.BOTH) || step == ScreeningStep.PUSH_UP }
    // 单眼测试允许用未遮眼测距，眼位教程仍需露出双眼。
    val visible = faceDetected || (!alignmentDistanceRequired && distanceCm > 0f &&
        (monocular != null || step == ScreeningStep.COVER))
    return distanceStatus(
        distanceCm, visible, target, tolerance, moving = distanceMoveToCm != null, monocularEye = monocular.takeUnless { guidePending },
        minimumOnly = step == ScreeningStep.PUSH_UP,
        alignment = kind == ScreeningKind.STRABISMUS, settling = alignmentDistanceRequired && !alignmentDistanceReady,
    )
}

internal fun distanceStatus(
    distanceCm: Float,
    faceVisible: Boolean,
    targetCm: Float,
    toleranceCm: Float,
    moving: Boolean = false,
    monocularEye: VisionEye? = null,
    alignment: Boolean = false,
    settling: Boolean = false,
    minimumOnly: Boolean = false,
): DistanceStatus {
    val zone = when {
        moving -> DistanceZone.MOVE_TO
        !faceVisible || !distanceCm.isFinite() || distanceCm <= 0f -> DistanceZone.UNKNOWN
        minimumOnly && distanceCm < targetCm -> DistanceZone.TOO_CLOSE
        minimumOnly -> DistanceZone.OK
        distanceCm < targetCm - toleranceCm -> DistanceZone.TOO_CLOSE
        distanceCm > targetCm + toleranceCm -> DistanceZone.TOO_FAR
        settling -> DistanceZone.SETTLING
        else -> DistanceZone.OK
    }
    return DistanceStatus(zone, distanceCm, targetCm, toleranceCm, monocularEye, alignment, minimumOnly)
}

/** 实时距离与目标区等宽显示，提示变化不挪动下方视标。 */
@Composable
internal fun DistanceBanner(status: DistanceStatus, modifier: Modifier = Modifier, compact: Boolean = false, singleLine: Boolean = false) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    val bg by animateColorAsState(
        when (status.zone) {
            DistanceZone.TOO_CLOSE -> colors.dangerSoft
            DistanceZone.TOO_FAR -> colors.warningSoft
            DistanceZone.OK -> colors.testReadySoft
            DistanceZone.MOVE_TO -> colors.primarySoft
            DistanceZone.UNKNOWN, DistanceZone.SETTLING -> colors.neutralSoft
        },
        tween(EyeMotion.MEDIUM), label = "距离状态色"
    )
    val fg by animateColorAsState(when (status.zone) {
        DistanceZone.TOO_CLOSE -> colors.testTooClose
        DistanceZone.TOO_FAR -> colors.tooFar
        DistanceZone.MOVE_TO -> colors.primaryDark
        DistanceZone.OK -> colors.testReady
        DistanceZone.UNKNOWN, DistanceZone.SETTLING -> colors.textSecondary
    }, tween(EyeMotion.MEDIUM), label = "距离文字色")
    val target = status.targetCm.toInt()
    val known = status.zone != DistanceZone.UNKNOWN && status.distanceCm > 0f
    val label = if (known) DistanceGuide.label(status.distanceCm) else "测距中"
    val cue = when (status.zone) {
        DistanceZone.TOO_CLOSE -> "拿远一点"
        DistanceZone.TOO_FAR -> "拿近一点"
        DistanceZone.SETTLING -> "请保持"
        DistanceZone.UNKNOWN -> "请正对"
        DistanceZone.MOVE_TO -> if (status.distanceCm < status.targetCm) "拿远一点" else "拿近一点"
        DistanceZone.OK -> "已就位"
    }
    val position = DistanceGuide.position(status.distanceCm, status.targetCm, status.toleranceCm, status.minimumOnly)
    val reduced = rememberReducedMotion()
    val marker by animateFloatAsState(if (known) position else 0.5f,
        tween(if (reduced) 0 else 125, easing = LinearEasing), label = "实时距离")
    Column(modifier.fillMaxWidth().clip(EyeShapes.large).background(bg)
        .padding(horizontal = 12.dp, vertical = if (singleLine) 4.dp else if (compact) 7.dp else 10.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val narrow = maxWidth / LocalDensity.current.fontScale < 235.dp
            val style = if (narrow) typography.caption else typography.bodySecondary
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val goal = if (status.minimumOnly) "起点 ≥ $target" else "目标 $target"
                EyeText(if (narrow) goal else "$goal cm", style = style, color = colors.textPrimary)
                EyeText(label, style = style, color = colors.textPrimary)
                EyeText(cue, style = style, color = fg)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val r = 7.dp.toPx()
            val start = r
            val span = size.width - r * 2
            val y = center.y
            fun point(fraction: Float) = Offset(start + span * fraction, y)
            drawLine(colors.textSecondary.copy(alpha = 0.24f), point(0f), point(1f), r, StrokeCap.Round)
            drawLine(EyeGamePalette.Sprout.badgeStable, point(0.375f), point(if (status.minimumOnly) 1f else 0.625f), r * 1.35f, StrokeCap.Round)
            val targetX = if (status.minimumOnly) 0.375f else 0.5f
            drawLine(colors.white, point(targetX) - Offset(0f, r * .65f), point(targetX) + Offset(0f, r * .65f), 2.dp.toPx())
            if (known) {
                drawCircle(colors.white, r, point(marker))
                drawCircle(fg, r, point(marker), style = Stroke(2.dp.toPx()))
            }
        }
    }
}

/**
 * 全屏边缘光晕：距离异常时屏幕四周亮起状态色并缓慢呼吸，眼睛余光就能察觉，
 * 不必去读文字；不拦截触摸。系统移除动画时保持常亮。
 */
@Composable
internal fun DistanceEdgeGlow(zone: DistanceZone, modifier: Modifier = Modifier) {
    if (zone != DistanceZone.TOO_CLOSE && zone != DistanceZone.TOO_FAR) return
    val confirmed by androidx.compose.runtime.produceState(false, zone) {
        value = false
        kotlinx.coroutines.delay(DistanceGuide.GRACE_MS)
        value = true
    }
    if (!confirmed) return
    val colors = LocalEyeColors.current
    val color = if (zone == DistanceZone.TOO_CLOSE) colors.tooClose else colors.tooFar
    val reduced = rememberReducedMotion()
    val pulse = if (reduced) null else rememberInfiniteTransition(label = "边缘光晕").animateFloat(
        0.55f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "光晕强度"
    )
    val alpha = pulse?.value ?: 0.9f
    Box(modifier.fillMaxSize().border(10.dp, color.copy(alpha = alpha), RoundedCornerShape(28.dp)))
}

/** 距离偏差的「是否值得提醒」判定：避免在容差边缘来回抖动时反复播报。 */
internal fun DistanceStatus.clearlyOff(): Boolean =
    zone == DistanceZone.UNKNOWN || zone == DistanceZone.MOVE_TO ||
        abs(distanceCm - targetCm) > toleranceCm + DistanceGuide.REMINDER_MARGIN_CM
