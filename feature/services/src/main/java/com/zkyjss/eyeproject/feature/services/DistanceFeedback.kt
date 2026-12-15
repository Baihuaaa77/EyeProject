package com.zkyjss.eyeproject.feature.services

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.testTooFarText
import com.zkyjss.eyeproject.core.designsystem.theme.testTooClose
import com.zkyjss.eyeproject.core.designsystem.theme.testReady
import com.zkyjss.eyeproject.core.designsystem.theme.testReadySoft
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.theme.rememberReducedMotion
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
        if (targetCm >= 60f) moveToPrompt(targetCm) + "，如果手臂够不到，可以点击下方跳过，直接测五十和三十三厘米。"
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
    if ((guidePending && !alignmentDistanceRequired) || resolutionAdvancePending || pausedForBackground) return null
    val (target, tolerance) = screeningDistanceTarget(this) ?: return null
    val monocular = visionEye.takeIf { (step == ScreeningStep.NEAR_VISION && it != VisionEye.BOTH) || step == ScreeningStep.PUSH_UP }
    // 单眼测试允许用未遮眼测距，眼位教程仍需露出双眼。
    val visible = faceDetected || (!alignmentDistanceRequired && distanceCm > 0f &&
        (monocular != null || step == ScreeningStep.COVER))
    return distanceStatus(
        distanceCm, visible, target, tolerance, moving = distanceMoveToCm != null, monocularEye = monocular,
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
): DistanceStatus {
    val zone = when {
        moving -> DistanceZone.MOVE_TO
        !faceVisible || !distanceCm.isFinite() || distanceCm <= 0f -> DistanceZone.UNKNOWN
        distanceCm < targetCm - toleranceCm -> DistanceZone.TOO_CLOSE
        distanceCm > targetCm + toleranceCm -> DistanceZone.TOO_FAR
        settling -> DistanceZone.SETTLING
        else -> DistanceZone.OK
    }
    return DistanceStatus(zone, distanceCm, targetCm, toleranceCm, monocularEye, alignment)
}

/**
 * 距离状态横幅：柔和语义底色配高对比文字与方向符号，大字结论 + 具体移动量 +
 * 右侧示意标尺（中间加粗带为目标区间，圆点为当前位置）。进入异常区间时轻震一次。
 * 各状态同一结构、同一高度：横幅高度一变，下方注视画布就会移动，受试者看的位置与记录的位置对不上。
 */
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
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // 大字号窄屏优先展示完整移动提示，隐藏装饰标尺，避免把作答区挤出屏幕。
        val showRuler = !singleLine && maxWidth / LocalDensity.current.fontScale >= 240.dp
        Row(
            Modifier
                .fillMaxWidth()
                .clip(EyeShapes.large)
                .background(bg)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 16.dp, vertical = if (singleLine) 6.dp else if (compact) 10.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DirectionGlyph(status.zone, fg, Modifier.size(if (compact) 28.dp else 36.dp))
            Column(Modifier.weight(1f)) {
                if (singleLine) EyeText(status.detail, style = typography.body, color = colors.textPrimary, maxLines = 1)
                else {
                    // 标题保留距离状态色，说明使用中性文字；避免通用文字原语把主蓝映射回墨色。
                    EyeText(status.title, style = (if (compact) typography.subtitle else typography.title)
                        .copy(color = if (status.zone == DistanceZone.TOO_FAR) colors.testTooFarText else fg))
                    EyeText(status.detail, style = typography.bodySecondary, color = colors.textSecondary)
                }
            }
            if (showRuler && status.zone != DistanceZone.UNKNOWN) DistanceRuler(status, fg, Modifier.size(width = 72.dp, height = 28.dp))
        }
    }
}

/** 方向符号：太近 = 向外的双箭头（往远处移），太远 = 向内的双箭头（靠近），合适 = 对勾。 */
@Composable
private fun DirectionGlyph(zone: DistanceZone, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(w * 0.1f, cap = StrokeCap.Round)
        fun chevron(x: Float, pointRight: Boolean) {
            val d = if (pointRight) 1f else -1f
            drawPath(Path().apply {
                moveTo(x - d * w * 0.12f, h * 0.28f); lineTo(x + d * w * 0.06f, h * 0.5f); lineTo(x - d * w * 0.12f, h * 0.72f)
            }, color, style = stroke)
        }
        when (zone) {
            DistanceZone.TOO_CLOSE -> { chevron(w * 0.18f, false); chevron(w * 0.82f, true) }
            DistanceZone.TOO_FAR -> { chevron(w * 0.3f, true); chevron(w * 0.7f, false) }
            // 移动到新距离：单个指向前方的箭头
            DistanceZone.MOVE_TO -> chevron(w * 0.55f, true)
            DistanceZone.OK -> drawPath(Path().apply {
                moveTo(w * 0.2f, h * 0.52f); lineTo(w * 0.42f, h * 0.72f); lineTo(w * 0.8f, h * 0.3f)
            }, color, style = stroke)
            DistanceZone.SETTLING -> drawCircle(color, w * 0.30f, center, style = Stroke(w * 0.08f))
            DistanceZone.UNKNOWN -> {
                drawCircle(color, w * 0.36f, center, style = Stroke(w * 0.08f))
                drawCircle(color, w * 0.06f, Offset(w * 0.38f, h * 0.45f))
                drawCircle(color, w * 0.06f, Offset(w * 0.62f, h * 0.45f))
            }
        }
    }
}

/** 示意标尺：左端近、右端远；中间为目标区间。 */
@Composable
private fun DistanceRuler(status: DistanceStatus, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val range = status.toleranceCm * 4f
        val min = status.targetCm - range
        val max = status.targetCm + range
        fun x(cm: Float) = ((cm - min) / (max - min)).coerceIn(0f, 1f) * size.width
        val cy = size.height / 2f
        drawRoundRect(color.copy(alpha = 0.35f), Offset(0f, cy - 3.dp.toPx()), Size(size.width, 6.dp.toPx()), CornerRadius(3.dp.toPx()))
        val bandL = x(status.targetCm - status.toleranceCm)
        val bandR = x(status.targetCm + status.toleranceCm)
        drawRoundRect(color.copy(alpha = 0.85f), Offset(bandL, cy - 5.dp.toPx()), Size(bandR - bandL, 10.dp.toPx()), CornerRadius(5.dp.toPx()))
        drawCircle(color, 7.dp.toPx(), Offset(x(status.distanceCm), cy))
        drawCircle(color.copy(alpha = 0.3f), 11.dp.toPx(), Offset(x(status.distanceCm), cy))
    }
}

/**
 * 全屏边缘光晕：距离异常时屏幕四周亮起状态色并缓慢呼吸，眼睛余光就能察觉，
 * 不必去读文字；不拦截触摸。系统移除动画时保持常亮。
 */
@Composable
internal fun DistanceEdgeGlow(zone: DistanceZone, modifier: Modifier = Modifier) {
    if (zone != DistanceZone.TOO_CLOSE && zone != DistanceZone.TOO_FAR) return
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
        abs(distanceCm - targetCm) > toleranceCm + (if (alignment) 0f else 1f)
