package com.zkyjss.eyeproject.feature.services

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.EyeControlSizes
import com.zkyjss.eyeproject.core.designsystem.theme.LightEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.ui.component.EyeText

/** 刺激区固定白底、与深浅主题无关，其上的视标环与校准点统一取亮色主色令牌保证对比。 */
internal val StageAccent get() = LightEyeColors.primary

private val KeyGap = 8.dp

/**
 * 视标单独位于上方白色刺激区；下方为十字作答键：「看不清」居中，上下左右四键环绕。
 * 保留实测物理尺寸和每题的作答门控；[belowStimulus] 紧贴刺激区下方（如单题限时条）。
 */
@Composable
internal fun OptotypeAnswerPad(direction: Int, size: Dp, visible: Boolean, belowStimulus: @Composable () -> Unit = {},
    gesture: GestureFeedback = GestureFeedback(), onAnswer: (Int) -> Unit) {
    val colors = LocalEyeColors.current
    Column(Modifier.fillMaxWidth().testTag("answer-pad"), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 白色刺激区吸收内容区剩余高度，视标居中；不加描边，靠白底与页面底色的明度差界定（2026-11 改版）。
        val extra = rememberStageExtra()
        Box(
            Modifier.testTag("optotype-surround").fillMaxWidth().height(maxOf(152.dp, ringDiameter(size) + 24.dp) + extra).clip(EyeShapes.hero)
                .background(colors.optotypeSurround),
            contentAlignment = Alignment.Center,
        ) { FramedOptotype(direction, size, visible) }
        belowStimulus()
        StandardCrossAnswerKeys(visible = visible, gesture = gesture, onAnswer = onAnswer)
    }
}

/** 标准版同款十字方向作答键：「看不清」居中，上下左右四枚大圆键环绕，支持点击与手势确认环。 */
@Composable
internal fun StandardCrossAnswerKeys(
    visible: Boolean,
    gesture: GestureFeedback = GestureFeedback(),
    onAnswer: (Int) -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(KeyGap)) {
        DirectionButton(3, "向上", visible, gesture) { onAnswer(3) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(KeyGap)) {
            DirectionButton(2, "向左", visible, gesture) { onAnswer(2) }
            SkipButton(visible) { onAnswer(-1) }
            DirectionButton(0, "向右", visible, gesture) { onAnswer(0) }
        }
        DirectionButton(1, "向下", visible, gesture) { onAnswer(1) }
    }
}

/** 圆形方向键：浅填充圆底 + 正文色箭头（绘制，不依赖字体字形），按下或手势命中时换浅主色底并显示确认环。 */
@Composable
private fun DirectionButton(direction: Int, label: String, enabled: Boolean, gesture: GestureFeedback, onClick: () -> Unit) {
    val colors = LocalEyeColors.current
    val keySize = if (LocalDensity.current.fontScale > 1.2f) EyeControlSizes.answerKeyCompact else EyeControlSizes.answerKey
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val gestureMatched = enabled && gesture.direction == direction
    val gestureHolding = gestureMatched && !gesture.needsRelease
    val gestureNeedsRelease = gestureMatched && gesture.needsRelease
    val scale by animateFloatAsState(if (pressed && enabled) 0.9f else 1f, EyeMotion.pressSpring(), label = "方向键缩放")
    val fill by animateColorAsState(if ((pressed || gestureHolding) && enabled) colors.primarySoft else colors.surfaceVariant,
        tween(EyeMotion.SHORT), label = "方向键底色")
    val arrowColor by animateColorAsState(if (gestureHolding) colors.primary else colors.textPrimary,
        tween(EyeMotion.SHORT), label = "方向键箭头色")
    val ringProgress by animateFloatAsState(if (gestureHolding) gesture.progress.coerceIn(0f, 1f) else 0f,
        tween(EyeMotion.SHORT), label = "手势确认进度")
    val alpha by animateFloatAsState(if (enabled) 1f else 0.35f, tween(EyeMotion.SHORT), label = "方向键可用")
    Box(
        Modifier.size(keySize)
            .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
            .clip(CircleShape).background(fill)
            .clickable(enabled = enabled, role = Role.Button, interactionSource = interaction, indication = null, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (gestureHolding || gestureNeedsRelease) {
            Canvas(Modifier.fillMaxSize()) {
                val strokeWidth = if (gestureHolding) 3.dp.toPx() else 2.dp.toPx()
                val inset = strokeWidth / 2f
                val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
                if (gestureHolding) {
                    drawArc(
                        color = colors.primary.copy(alpha = 0.18f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(strokeWidth),
                    )
                    val sweep = (ringProgress * 360f).coerceAtLeast(24f)
                    drawArc(
                        color = colors.primary,
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(strokeWidth, cap = StrokeCap.Round),
                    )
                } else {
                    drawArc(
                        color = colors.primary.copy(alpha = 0.35f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(strokeWidth),
                    )
                }
            }
        }
        // 基准箭头朝右，按视标方向编码旋转：0=右 1=下 2=左 3=上。
        Canvas(Modifier.size(24.dp).rotate(direction * 90f)) {
            val w = size.width
            val h = size.height
            val path = Path().apply {
                moveTo(w * 0.12f, h * 0.5f); lineTo(w * 0.86f, h * 0.5f)
                moveTo(w * 0.54f, h * 0.18f); lineTo(w * 0.86f, h * 0.5f); lineTo(w * 0.54f, h * 0.82f)
            }
            drawPath(path, arrowColor, style = Stroke(w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** 中央「看不清」：与方向键同尺寸、不加底色的文字键，区分为次要动作；提交当前题无法辨认（-1）。 */
@Composable
private fun SkipButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalEyeColors.current
    val keySize = if (LocalDensity.current.fontScale > 1.2f) EyeControlSizes.answerKeyCompact else EyeControlSizes.answerKey
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.9f else 1f, EyeMotion.pressSpring(), label = "跳过缩放")
    val alpha by animateFloatAsState(if (enabled) 1f else 0.4f, tween(EyeMotion.SHORT), label = "跳过可用")
    Box(
        Modifier.size(keySize)
            .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
            .clip(CircleShape)
            .background(if (pressed && enabled) colors.surfaceVariant else colors.surfaceVariant.copy(alpha = 0f))
            .clickable(enabled = enabled, role = Role.Button, interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        EyeText("看不清", style = if (LocalDensity.current.fontScale > 1.2f) LocalEyeTypography.current.caption else LocalEyeTypography.current.body, color = colors.textSecondary, textAlign = TextAlign.Center,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    }
}

/** 留白环按视标对角线取径，大视标的四角也完整落在环内。 */
internal fun ringDiameter(size: Dp): Dp = maxOf(96.dp, size * 1.42f + 16.dp)

/** 固定留白环，视标仍按原物理像素尺寸绘制；等待下一题时环变淡，出题时恢复。 */
@Composable
internal fun FramedOptotype(direction: Int, size: Dp, visible: Boolean = true) {
    val colors = LocalEyeColors.current
    val ring by animateColorAsState(StageAccent.copy(alpha = if (visible) 0.72f else 0.2f),
        tween(EyeMotion.SHORT), label = "视标环")
    Box(Modifier.testTag("optotype-field").size(ringDiameter(size)).background(colors.white, CircleShape).border(2.dp, ring, CircleShape),
        contentAlignment = Alignment.Center) {
        if (visible) TumblingE(direction, size, colors.black, Modifier.testTag("answer-optotype"))
    }
}
