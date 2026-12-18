package com.zkyjss.strabismuslab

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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import com.zkyjss.eyeproject.strabismuslab.LabCodingScheme
import com.zkyjss.eyeproject.strabismuslab.LabStage

/** 仅用于人工确认页；不读写采集时钟。单灯、遮盖双灯和暗对照不能共用一种示范。 */
@Composable
internal fun LabStagePreview(stage: LabStage, scheme: LabCodingScheme) {
    val cover = stage == LabStage.COVER_TEST
    val far = stage == LabStage.FAR_FIXATION
    val follow = stage == LabStage.PURSUIT
    val dark = !cover && !follow && !far && scheme == LabCodingScheme.DARK
    val context = LocalContext.current
    val reduced = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val clock = if (reduced || dark) null else rememberInfiniteTransition(label = "指引").animateFloat(
        0f, 1f, infiniteRepeatable(tween(4000, easing = LinearEasing)), label = "示范")
    Box(Modifier.fillMaxWidth().height(if (cover) 210.dp else 174.dp)
        .clip(LabShapes.control).background(LabColors.stimulusBlack)) {
        Canvas(Modifier.fillMaxSize().padding(bottom = if (far) 22.dp else 0.dp)) {
            val t = clock?.value ?: 0.72f
            val pulse = sin(t * 4f * PI.toFloat())
            val upper = (t * 8).toInt() % 2 == 0
            val ink = LabColors.stimulusWhite
            val accent = LabColors.accent
            when {
                far -> farScene(t, ink, accent, LabColors.verified.copy(alpha = 0.55f))
                follow -> {
                    val point = center + Offset(size.width * 0.35f * sin(t * 2f * PI.toFloat()), 0f)
                    drawCircle(LabColors.rightEye, 8.dp.toPx(), point)
                    drawCircle(ink, 2.5.dp.toPx(), point)
                }
                !dark -> {
                    val gap = if (cover) 61.dp.toPx() else 0f
                    val r = if (cover) 35.dp.toPx() else 50.dp.toPx()
                    val point = center + Offset(0f, if (upper) -gap else gap)
                    if (cover || upper || reduced || scheme == LabCodingScheme.STEADY)
                        drawCircle(ink.copy(alpha = 0.72f), r, point)
                    if (cover && reduced) drawCircle(ink.copy(alpha = 0.72f), r, center - Offset(0f, gap))
                    if (!cover) drawCircle(LabColors.stimulusBlack, 13.dp.toPx(), center)
                    val highlight = (19f + 2 * pulse).dp.toPx()
                    drawCircle(LabColors.stimulusBlack, highlight, center, style = Stroke(4.dp.toPx()))
                    drawCircle(accent, highlight, center, style = Stroke(2.dp.toPx()))
                    if (cover) drawCoverFocus(center, 9.dp.toPx()) else drawNearFocus(9.dp.toPx())
                }
            }
        }
        if (dark || far || follow) {
            Text(when {
                dark -> "全黑对照，保持正视"
                far -> "越过手机上沿，看 6 米外"
                else -> "只用眼睛跟随橙点"
            }, Modifier.align(if (dark) Alignment.Center else Alignment.BottomCenter).padding(bottom = 4.dp),
                color = LabColors.inkPrimary, style = LabType.body)
        } else {
            Text("全程盯住这里看", Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.5f)
                .padding(start = if (cover) 25.dp else 54.dp, end = 2.dp),
                style = LabType.body.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading),
                color = LabColors.inkPrimary, textAlign = TextAlign.Center)
        }
    }
}

// 保持原始物理遮挡范围，中心不再随白灯消失。暗对照不调用此绘制。
internal fun DrawScope.drawNearFocus(radius: Float) {
    if (radius >= 2.dp.toPx()) drawCircle(LabColors.stimulusBlack, radius)
    val core = if (radius >= 4.dp.toPx()) 2.dp.toPx() else 1.25.dp.toPx()
    drawCircle(LabColors.accent.copy(alpha = 0.85f), core)
}

internal fun DrawScope.drawCoverFocus(mid: Offset, radius: Float) {
    if (radius <= 0f) return
    drawCircle(LabColors.accent.copy(alpha = 0.78f), radius, mid)
    drawCircle(LabColors.stimulusBlack, radius * 0.62f, mid)
    drawCircle(LabColors.accent, radius * 0.26f, mid)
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
