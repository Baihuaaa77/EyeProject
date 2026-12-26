package com.zkyjss.strabismusclinical

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeClinical as Ink
import com.zkyjss.eyeproject.core.designsystem.theme.EyeSpacing as Gap
import com.zkyjss.eyeproject.strabismuslab.ClinicalGuide
import com.zkyjss.eyeproject.strabismuslab.ClinicalS1

/** 保持与 LabActivity 固定单灯分支相同的安全区、逻辑毫米、中心和内环。倒计时不移动光源。 */
@Composable
private fun Target(elapsed: Long) {
    Canvas(Modifier.fillMaxWidth().height(342.dp)) {
        val radius = (32.0 * 6.3 / 2).dp.toPx()
        val center = Offset(size.width / 2, radius + 6.dp.toPx() + (20 * 6.3).dp.toPx())
        val r = (2.8 * 6.3 / 2).dp.toPx()
        if (ClinicalS1.illuminated(elapsed)) drawCircle(Ink.white, radius, center)
        drawCircle(Ink.black, r, center)
        drawCircle(Ink.accent.copy(alpha = .78f), r, center)
        drawCircle(Ink.black, .62f * r, center)
        drawCircle(Ink.accent, .26f * r, center)
        if (ClinicalS1.countdown(elapsed) > 0) {
            val y = center.y + 20.dp.toPx()
            val x = center.x
            val head = 9.dp.toPx()
            val pointer = Path().apply {
                moveTo(x, center.y + 70.dp.toPx()); lineTo(x, y)
                moveTo(x - head, y + head); lineTo(x, y); lineTo(x + head, y + head)
            }
            drawPath(pointer, Ink.onAccent, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun Ruler(guide: ClinicalGuide, compact: Boolean) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!compact) {
            Text(guide.reading, style = Ink.digits, color = Ink.primary)
            Spacer(Modifier.height(Gap.sm))
        }
        Canvas(Modifier.fillMaxWidth().height(36.dp)) {
            val pad = 13.dp.toPx()
            val span = size.width - pad * 2
            fun at(position: Float) = Offset(pad + span * position, center.y)
            drawLine(Ink.line, at(0f), at(1f), 9.dp.toPx(), StrokeCap.Round)
            drawLine(Ink.ready, at(.375f), at(.625f), 9.dp.toPx(), StrokeCap.Round)
            drawLine(Ink.black, at(.5f) - Offset(0f, 4.dp.toPx()), at(.5f) + Offset(0f, 4.dp.toPx()), 2.dp.toPx())
            if (guide.position >= 0f) {
                val point = at(guide.position)
                drawCircle(Ink.black, 13.dp.toPx(), point)
                drawCircle(Ink.primary, 11.dp.toPx(), point)
                drawCircle(if (guide.ready) Ink.ready else Ink.warn, 6.dp.toPx(), point)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("太近", style = Ink.small, color = Ink.secondary)
            Text("33 cm", style = Ink.small.copy(fontFamily = Ink.digits.fontFamily), color = Ink.ready)
            Text("太远", style = Ink.small, color = Ink.secondary)
        }
        Spacer(Modifier.height(if (compact) Gap.xs else Gap.md))
        Text(guide.hint, style = if (compact && LocalDensity.current.fontScale > 1.3f) Ink.body else Ink.heading, textAlign = TextAlign.Center,
            color = if (guide.ready) Ink.ready else if (guide.position >= 0) Ink.warn else Ink.primary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
internal fun CaptureScreen(state: ClinicalUiState, elapsed: Long, start: () -> Unit, stop: () -> Unit) {
    val guide = state.screen == Screen.GUIDE
    val count = ClinicalS1.countdown(elapsed)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = LocalDensity.current.fontScale
        val compact = maxHeight < 655.dp || (scale > 1.2f && maxHeight < 748.dp) || scale > 1.5f
        Target(elapsed)
        if (guide) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Gap.md, vertical = Gap.xs),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = stop, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("返回", style = Ink.body, color = Ink.secondary)
                }
                Text("第 ${state.visit.completed + 1} / 2 条", style = Ink.body, color = Ink.secondary)
            }
            if (compact) {
                // 小屏把读数放到灯上方的空白区，保留灯位和下方提示、按钮的间距。
                Text(state.guide.reading, style = if (scale > 1.3f) Ink.heading else Ink.digits,
                    color = Ink.primary, modifier = Modifier.align(Alignment.TopCenter).padding(top = 62.dp))
            }
            Column(Modifier.fillMaxSize().padding(top = 342.dp, start = Gap.xl, end = Gap.xl,
                bottom = if (compact) Gap.sm else Gap.md)) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(if (compact) Gap.xs else Gap.md))
                    Ruler(state.guide, compact)
                    Spacer(Modifier.height(if (compact) Gap.xs else Gap.lg))
                }
                Primary("现在开始", state.guide.ready, start)
            }
        } else if (count > 0) {
            Column(Modifier.fillMaxSize().padding(horizontal = Gap.md).padding(top = 344.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(ClinicalS1.PROMPT, color = Ink.primary, style = if (scale > 1.35f) Ink.body else Ink.heading,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(if (compact) Gap.sm else Gap.lg))
                Text(count.toString(), style = if (compact && scale > 1.3f) Ink.digits else Ink.number,
                    color = Ink.accent)
            }
        } else if (elapsed >= 0) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = Gap.xl, vertical = Gap.md),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (elapsed >= ClinicalS1.END_MS) {
                    Text("正在保存", style = Ink.body, color = Ink.secondary)
                } else {
                    Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                        drawLine(Ink.elevated, Offset.Zero, Offset(size.width, 0f), size.height, StrokeCap.Round)
                        drawLine(Ink.accent.copy(alpha = .55f), Offset.Zero,
                            Offset(size.width * ClinicalS1.progress(elapsed), 0f), size.height, StrokeCap.Round)
                    }
                    Spacer(Modifier.height(Gap.xs))
                    TextButton(onClick = stop, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("停止", style = Ink.small, color = Ink.secondary)
                    }
                }
            }
        }
    }
}
