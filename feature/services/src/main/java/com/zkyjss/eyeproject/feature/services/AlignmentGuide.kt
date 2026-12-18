package com.zkyjss.eyeproject.feature.services

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import androidx.compose.runtime.saveable.rememberSaveable
import com.zkyjss.eyeproject.core.designsystem.theme.*
import com.zkyjss.eyeproject.core.ui.component.EyeButton
import com.zkyjss.eyeproject.core.ui.component.EyeButtonRole
import com.zkyjss.eyeproject.core.ui.component.EyeText

internal val ScreeningStep.hasAlignmentPreview: Boolean
    get() = this == ScreeningStep.FIXATION || this == ScreeningStep.FAR_FIXATION || this == ScreeningStep.COVER

/** 只在 guidePending 里演示。用独立的慢速时钟，绝不发送照明、注视或遮盖事件。 */
@Composable
internal fun AlignmentGuide(s: ScreeningState) {
    val colors = LocalEyeColors.current
    val type = LocalEyeTypography.current
    val far = s.step == ScreeningStep.FAR_FIXATION
    val cover = s.step == ScreeningStep.COVER
    var showCover by rememberSaveable(s.step) { mutableStateOf(false) }
    val reduced = rememberReducedMotion()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        EyeText(stepTitle(s.step), style = type.title, color = colors.textPrimary)
        if (cover && showCover) {
            GuideIllustration(GuideMotion.COVER_SELF, screeningGuideText(s))
        } else {
            val clock = if (reduced) null else rememberInfiniteTransition(label = "眼位预演").animateFloat(
                0f, 1f, infiniteRepeatable(tween(4000, easing = LinearEasing)), label = "演示")
            // 遮盖环节下方还有动作教学入口，给小屏留出一行。
            val height = when {
                far -> 210.dp
                cover -> 248.dp
                else -> 288.dp
            }
            Box(Modifier.fillMaxWidth().height(height).clip(EyeShapes.large)
                .background(colors.black)) {
                Canvas(Modifier.fillMaxSize().padding(bottom = if (far) 28.dp else 0.dp)) {
                    val t = clock?.value ?: 0.72f
                    if (far) {
                        farScene(t, colors.white, colors.primary, colors.success.copy(alpha = 0.58f))
                    } else {
                        val r = minOf((if (cover) 41.dp else 51.dp).toPx(), size.width * 0.21f)
                        val gap = (if (cover) 71.dp else 81.dp).toPx()
                        val upper = (t * 8).toInt() % 2 == 0
                        for (i in 0..1) {
                            val point = center + Offset(0f, if (i == 0) -gap else gap)
                            if (reduced || upper == (i == 0)) drawCircle(colors.white.copy(alpha = 0.72f), r, point)
                            drawCircle(colors.primary.copy(alpha = 0.45f), r + 3.dp.toPx(), point, style = Stroke(1.dp.toPx()))
                        }
                        val ring = (24f + 2f * sin(t * 4f * PI.toFloat())).dp.toPx()
                        drawCircle(colors.primary, ring, center, style = Stroke(2.dp.toPx()))
                        drawAlignmentTarget(center, colors, t, if (reduced) 0f else t * 8f)
                    }
                }
                if (far) {
                    EyeText("越过手机上沿，看 6 米外", Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                        style = type.body, color = colors.white)
                } else {
                    EyeText("全程盯住这里看", Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.5f)
                        .padding(start = 30.dp, end = 2.dp),
                        style = type.body.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading),
                        color = colors.white, textAlign = TextAlign.Center)
                }
            }
        }
        EyeText(screeningGuideText(s), style = type.body, color = colors.textSecondary, textAlign = TextAlign.Center)
        if (cover) {
            EyeButton(if (showCover) "返回双灯示范" else "查看遮盖动作", EyeButtonRole.SECONDARY, { showCover = !showCover })
        }
    }
}

// 腹灯锁在两灯中点。去掉光晕和绕行星点，把辨认线索放到翅膀轮廓。
internal fun DrawScope.drawAlignmentTarget(mid: Offset, colors: EyeColors, progress: Float, wingPhase: Float) {
    val gold = EyeGamePalette.Firefly.glowMid
    val wing = EyeGamePalette.Firefly.wing
    val u = 1.dp.toPx()
    fun at(x: Float, y: Float) = mid + Offset(x * u, y * u)
    drawCircle(colors.black, 18 * u, mid)
    val r = (17f - 2f * progress.coerceIn(0f, 1f)) * u
    repeat(4) { i ->
        drawArc(gold.copy(alpha = 0.62f), 31f + i * 90, 28f, false, mid - Offset(r, r),
            Size(2 * r, 2 * r), style = Stroke(1.3f * u, cap = StrokeCap.Round))
    }
    val flap = 14f * sin(wingPhase * 2f * PI.toFloat())
    repeat(2) { index ->
        val side = if (index == 0) -1f else 1f
        rotate(-side * (30f + flap), mid) {
            val start = at(if (side < 0) -13f else 3f, -2.8f)
            val bounds = Size(10f * u, 5.6f * u)
            drawOval(wing.copy(alpha = 0.16f), start, bounds)
            drawOval(wing.copy(alpha = 0.82f), start, bounds, style = Stroke(1.05f * u))
        }
        drawLine(gold.copy(alpha = 0.8f), at(side, -7f), at(side * 3.8f, -11.5f), u, StrokeCap.Round)
    }
    drawCircle(gold.copy(alpha = 0.85f), 2.6f * u, at(0f, -6.8f), style = Stroke(u))
    drawCircle(gold, 4.2f * u, mid)
    drawCircle(colors.black, 1.25f * u, mid)
}

// 侧视图：手机和眼睛都不平移，视线跨过机顶，最终落在树上。
private fun DrawScope.farScene(t: Float, ink: Color, accent: Color, leaf: Color) {
    val u = minOf(size.width / 300f, size.height / 154f)
    fun at(x: Float, y: Float) = center + Offset((x - 150f) * u, (y - 77f) * u)
    fun line(a: Offset, b: Offset, c: Color, w: Float) = drawLine(c, a, b, w * u, StrokeCap.Round)
    // 侧脸用连续曲线勾出额头、鼻尖和下颌，眼睛始终对准水平视线。
    fun profile(startX: Float, startY: Float, trace: Path.() -> Unit) = Path().apply {
        val start = at(startX, startY)
        moveTo(start.x, start.y)
        trace()
    }
    fun Path.curve(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) {
        val a = at(x1, y1)
        val b = at(x2, y2)
        val end = at(x, y)
        cubicTo(a.x, a.y, b.x, b.y, end.x, end.y)
    }
    fun Path.move(x: Float, y: Float) {
        val p = at(x, y)
        moveTo(p.x, p.y)
    }
    val face = profile(5f, 118f) {
        curve(7f, 107f, 24f, 105f, 25f, 96f)
        curve(26f, 91f, 26f, 83f, 24f, 78f)
        curve(21f, 71f, 10f, 63f, 10f, 46f)
        curve(10f, 28f, 22f, 17f, 39f, 17f)
        curve(55f, 17f, 66f, 27f, 66f, 43f)
        curve(66f, 46f, 64f, 48f, 65f, 51f)
        curve(66f, 55f, 72f, 59f, 72f, 61f)
        curve(72f, 64f, 68f, 64f, 67f, 65f)
        curve(66f, 67f, 69f, 69f, 67f, 71f)
        curve(69f, 74f, 66f, 75f, 66f, 78f)
        curve(67f, 88f, 59f, 87f, 53f, 86f)
        curve(50f, 90f, 51f, 97f, 53f, 100f)
        curve(57f, 106f, 69f, 107f, 72f, 118f)
    }
    val hair = profile(65f, 39f) {
        curve(59f, 41f, 52f, 38f, 47f, 34f)
        curve(46f, 41f, 42f, 48f, 37f, 51f)
        curve(34f, 45f, 26f, 48f, 28f, 55f)
        curve(29f, 59f, 32f, 63f, 36f, 61f)
        curve(33f, 67f, 30f, 73f, 24f, 78f)
        curve(21f, 71f, 10f, 63f, 10f, 46f)
        curve(10f, 28f, 22f, 17f, 39f, 17f)
        curve(54f, 17f, 64f, 26f, 65f, 39f)
    }
    val details = profile(32f, 54f) {
        curve(33f, 52f, 35f, 54f, 35f, 56f)
        move(51f, 44f)
        curve(54f, 42f, 58f, 42f, 60f, 44f)
        move(60f, 71f)
        curve(62f, 72f, 65f, 72f, 67f, 71f)
        move(44f, 83f)
        curve(47f, 85f, 50f, 86f, 53f, 86f)
        move(21f, 101f)
        curve(26f, 113f, 49f, 114f, 56f, 103f)
    }
    drawPath(face, ink.copy(alpha = 0.12f))
    drawPath(hair, ink.copy(alpha = 0.22f))
    drawPath(face, ink, style = Stroke(2.2f * u, cap = StrokeCap.Round))
    drawPath(details, ink.copy(alpha = 0.85f), style = Stroke(1.7f * u, cap = StrokeCap.Round))
    drawCircle(ink, 4.3f * u, at(56f, 51f))
    drawCircle(accent, 2.3f * u, at(57.5f, 51f))
    // 露出边框、前摄与底边，帮助辨认竖握的手机。
    drawRoundRect(ink, at(106f, 65f), Size(28 * u, 72 * u), CornerRadius(5 * u), style = Stroke(2 * u))
    line(at(117f, 70f), at(123f, 70f), accent, 3f)
    line(at(114f, 132f), at(126f, 132f), ink, 1.5f)
    line(at(228f, 111f), at(290f, 111f), ink.copy(alpha = 0.45f), 2f)
    line(at(261f, 67f), at(261f, 108f), ink, 6f)
    drawCircle(leaf, 22f * u, at(247f, 63f))
    drawCircle(leaf, 21f * u, at(272f, 63f))
    drawCircle(leaf, 23f * u, at(261f, 41f))
    val reach = (t * 1.8f).coerceAtMost(1f)
    val x = 77f + 184f * reach
    repeat(15) { i ->
        val a = 77f + 12f * i
        line(at(a, 51f), at(a + 6f, 51f), accent.copy(alpha = if (a <= x) 1f else 0.24f), 2.5f)
    }
    drawCircle(accent, 4f * u, at(x, 51f))
    if (reach >= 1f) drawCircle(accent, (9 + (t - 0.56f) * 14) * u, at(261f, 51f), style = Stroke(2 * u))
}
