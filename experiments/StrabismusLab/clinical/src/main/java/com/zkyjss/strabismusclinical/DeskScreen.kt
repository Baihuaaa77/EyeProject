package com.zkyjss.strabismusclinical

import androidx.compose.foundation.Canvas
import com.zkyjss.eyeproject.strabismuslab.SpctInput
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeClinical as Ink
import com.zkyjss.eyeproject.core.designsystem.theme.EyeSpacing as Gap

@Composable
internal fun Primary(label: String, enabled: Boolean = true, action: () -> Unit) {
    Button(onClick = action, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
        shape = RoundedCornerShape(20.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Ink.accent, contentColor = Ink.onAccent,
            disabledContainerColor = Ink.elevated, disabledContentColor = Ink.secondary)) {
        Text(label, style = Ink.heading, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Symbol(done: Int) {
    Canvas(Modifier.size(104.dp)) {
        val r = size.width / 2
        val ink = if (done == 0) Ink.accent else Ink.ready
        drawCircle(ink.copy(alpha = .075f), r)
        drawCircle(ink.copy(alpha = .32f), r * .84f, style = Stroke(1.dp.toPx()))
        if (done == 0) {
            val arc = Path().apply {
                moveTo(.39f * r, r)
                cubicTo(.71f * r, .44f * r, 1.29f * r, .44f * r, 1.61f * r, r)
                cubicTo(1.29f * r, 1.56f * r, .71f * r, 1.56f * r, .39f * r, r)
                close()
            }
            drawPath(arc, Ink.primary, style = Stroke(2.6.dp.toPx(), join = StrokeJoin.Round))
            drawCircle(ink, .25f * r, style = Stroke(4.dp.toPx()))
            drawCircle(ink, .09f * r)
        } else {
            val path = Path().apply {
                moveTo(.60f * r, r)
                lineTo(.90f * r, 1.29f * r)
                lineTo(1.43f * r, .73f * r)
            }
            drawPath(path, ink, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun GlassesPair(glasses: Boolean?, select: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Gap.sm)) {
        for (pair in listOf(false, true)) {
            val chosen = glasses == pair
            val tint = if (chosen) Ink.accent else Ink.primary
            val shape = RoundedCornerShape(18.dp)
            Row(
                Modifier.weight(1f).clip(shape)
                    .background(if (chosen) Ink.accent.copy(alpha = .12f) else Ink.surface)
                    .border(if (chosen) 2.dp else 1.dp, if (chosen) tint else Ink.line, shape)
                    .selectable(chosen, role = Role.RadioButton) { select(pair) }
                    .heightIn(min = 76.dp).padding(horizontal = Gap.xs, vertical = Gap.sm),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
            ) {
                Canvas(Modifier.size(25.dp)) {
                    val r = size.width / 2f
                    val stroke = Stroke(1.8.dp.toPx())
                    if (pair) {
                        drawCircle(tint, .38f * r, Offset(.46f * r, r), style = stroke)
                        drawCircle(tint, .38f * r, Offset(1.54f * r, r), style = stroke)
                        drawLine(tint, Offset(.84f * r, .91f * r), Offset(1.16f * r, .91f * r), stroke.width)
                        for (x in listOf(.08f, 1.92f)) drawLine(tint, Offset(x*r, r), Offset(x*r, .40f*r), stroke.width, StrokeCap.Round)
                    } else {
                        val outline = Path().apply {
                            moveTo(.07f*r, r)
                            quadraticTo(r, -.22f*r, 1.93f*r, r)
                            quadraticTo(r, 2.22f*r, .07f*r, r)
                            close()
                        }
                        drawPath(outline, tint, style = stroke)
                        drawCircle(tint, r * .24f)
                    }
                }
                Spacer(Modifier.width(Gap.xs))
                Text(if (pair) "戴镜" else "裸眼", color = tint, style = Ink.heading)
            }
        }
    }
}

@Composable
internal fun DeskScreen(
    state: ClinicalUiState, correction: (Boolean) -> Unit, register: (SpctInput) -> Unit, prepare: () -> Unit, next: () -> Unit, export: () -> Unit,
) {
    var records by remember { mutableStateOf(false) }
    if (records) {
        RecordsScreen({ records = false }, export)
        return
    }
    val visit = state.visit
    val done = visit.completed
    val full = done == 2
    val scale = LocalDensity.current.fontScale
    Column(Modifier.fillMaxSize().padding(horizontal = Gap.xl), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(top = Gap.xs), verticalAlignment = Alignment.CenterVertically) {
            Text("眼位采集", style = Ink.heading, color = Ink.primary, modifier = Modifier.weight(1f))
            TextButton(onClick = { records = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("测试记录", style = Ink.small, color = Ink.accent)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val h = maxHeight
            val w = maxWidth
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = h),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Spacer(Modifier.height(Gap.md))
                if (h > 440.dp && scale < 1.55f && (visit.attempted || visit.glasses == null)) {
                    Symbol(done)
                    Spacer(Modifier.height(Gap.xl))
                }
                Text(when (done) { 2 -> "两条已保存"; 1 -> "第一条已保存"; else -> "研究编号" },
                    style = if (done == 0) Ink.body else Ink.title, color = if (done == 0) Ink.secondary else Ink.primary,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(Gap.xs))
                Text(visit.subject.takeLast(4), color = if (done == 0) Ink.primary else Ink.secondary, maxLines = 1,
                    style = if (done == 0 && w.value > 286 * scale) Ink.digits else
                        Ink.heading.copy(fontFamily = Ink.digits.fontFamily, fontSize = if (w.value < 215 * scale) Ink.small.fontSize else Ink.heading.fontSize))
                Spacer(Modifier.height(Gap.xxl))
                if (visit.attempted) {
                    Text(listOf(if (visit.glasses == true) "戴镜" else "裸眼", "$done / 2 条").joinToString("     ·     "),
                        color = Ink.primary, style = Ink.body)
                    if (done == 1) {
                        Spacer(Modifier.height(Gap.sm))
                        Text("请重新坐好，保持原佩镜状态", color = Ink.secondary, style = Ink.body,
                            textAlign = TextAlign.Center)
                    }
                } else {
                    GlassesPair(visit.glasses, correction)
                    Spacer(Modifier.height(Gap.lg))
                    if (visit.glasses != null && visit.spct != null) SpctForm(visit.spct, register)
                    else Text("33 cm   ·   2 条   ·   每条 8 秒", style = Ink.small, color = Ink.secondary, textAlign = TextAlign.Center)
                }
                if (state.message.isNotEmpty()) {
                    Spacer(Modifier.height(Gap.md))
                    Text(state.message, color = if (state.message == "数据已导出") Ink.ready else Ink.warn,
                        style = Ink.body, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(Gap.lg))
            }
        }
        if (!full && visit.attempted) {
            TextButton(onClick = next, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("结束本例", style = Ink.small, color = Ink.secondary)
            }
        }
        Spacer(Modifier.height(Gap.xs))
        val skip = !visit.attempted && visit.glasses != null && visit.spct?.skipped == true
        Primary(when (done) { 2 -> "下一位"; 1 -> "准备第二条"; else -> if (skip) "跳过登记，准备第一条" else "准备第一条" },
            enabled = visit.glasses != null && visit.spct?.ready != false, action = if (full) next else prepare)
        Spacer(Modifier.height(Gap.lg))
    }
}
