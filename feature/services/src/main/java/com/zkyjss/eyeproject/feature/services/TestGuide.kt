package com.zkyjss.eyeproject.feature.services

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.*
import com.zkyjss.eyeproject.core.ui.component.*

/** 准备与转场页共用同一幅面。说明随正文滚动，主操作由页面底栏承载。 */
@Composable
internal fun TestGuide(motion: GuideMotion, title: String, cue: String, illustration: Modifier = Modifier) {
    val colors = LocalEyeColors.current
    val type = LocalEyeTypography.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GuideIllustration(motion, cue.ifBlank { title }, illustration)
        EyeText(title, style = type.title, color = colors.textPrimary, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp))
        if (cue.isNotBlank()) EyeText(cue, style = type.body, color = colors.textSecondary, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun TestActions(
    label: String,
    onConfirm: () -> Unit,
    enabled: Boolean = true,
    secondary: (@Composable () -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        secondary?.invoke()
        EyeButton(label, EyeButtonRole.PRIMARY, onConfirm, Modifier.fillMaxWidth(), enabled)
    }
}

/** 无需演示动作的准备与换轮提示。 */
@Composable
internal fun TestStepCue(symbol: EyeGlyph, title: String, cue: String) {
    val colors = LocalEyeColors.current
    val type = LocalEyeTypography.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.height(EyeControlSizes.guideStageHeight), contentAlignment = Alignment.Center) {
            EyeGlyphIcon(symbol, Modifier.size(112.dp), colors.primary)
        }
        EyeText(title, style = type.title, color = colors.textPrimary, textAlign = TextAlign.Center)
        EyeText(cue, style = type.body, color = colors.textSecondary, textAlign = TextAlign.Center)
    }
}

/** 静止的睁眼示意，避免用眨眼动画或视标干扰下一段。 */
@Composable
internal fun OpenEyeCue(text: String) {
    val colors = LocalEyeColors.current
    val type = LocalEyeTypography.current
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.fillMaxWidth().height(EyeControlSizes.guideStageHeight)) {
            val u = size.minDimension / 200f
            fun point(x: Float, y: Float) = center + Offset(x * u, y * u)
            val outline = Path().apply {
                moveTo(center.x - 77 * u, center.y)
                relativeCubicTo(41 * u, -59 * u, 113 * u, -59 * u, 154 * u, 0f)
                relativeCubicTo(-41 * u, 59 * u, -113 * u, 59 * u, -154 * u, 0f)
                close()
            }
            drawPath(outline, colors.panelBackground)
            drawPath(outline, colors.primary, style = Stroke(4 * u, join = StrokeJoin.Round))
            drawCircle(colors.primary, 31 * u)
            drawCircle(colors.appBackground, 18 * u)
            drawCircle(colors.textPrimary, 6 * u, point(9f, -9f))
            for (i in -1..1) {
                drawLine(colors.primary, point(i * 38f, -56f + i * i * 8), point(i * 46f, -71f + i * i * 10),
                    strokeWidth = 4 * u, cap = StrokeCap.Round)
            }
        }
        EyeText(text, style = type.title, color = colors.textPrimary, textAlign = TextAlign.Center)
    }
}

/** 常用选择直接显示，移近阶段只需要语音开关。 */
@Composable
internal fun AnswerOptions(voice: VoiceAnswerState, settings: TestSettings, moving: Boolean = false, showGesture: Boolean = !moving) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        EyeSwitchRow(
            "本次语音作答", voice.sessionEnabled, voice.onSessionChange,
            enabled = voice.enabled && voice.available != false,
            subtitle = when {
                !voice.enabled -> "请在设置中开启语音辅助"
                voice.available == false || voice.unavailableReason != null -> "语音不可用，可点按"
                moving -> "说「开始」或「模糊」"
                else -> "说方向或「看不清」"
            },
            divider = false,
        )
        if (showGesture) EyeSwitchRow(
            "手势作答", settings.gestureAnswersEnabled, settings::setGestureAnswers,
            subtitle = "食指或拇指指向开口", divider = false,
        )
    }
}

/** 入口与测试准备页使用同一组爱科分镜；正式刺激不经过此组件。 */
@Composable
internal fun GuideIllustration(motion: GuideMotion, description: String, modifier: Modifier = Modifier) {
    val scene = remember(motion) { guideScene(motion) }
    val reduced = rememberReducedMotion()
    val live = rememberInfiniteTransition(label = "爱科演示").animateFloat(
        0f, 1f, infiniteRepeatable(tween(scene.cycleMs, easing = LinearEasing)), label = "演示进度"
    )
    GuideStage(scene, { if (reduced) scene.keyframe else live.value }, description,
        modifier.fillMaxWidth().height(EyeControlSizes.guideStageHeight))
}

@Composable
internal fun GuideFrame(motion: GuideMotion, phase: () -> Float, description: String, modifier: Modifier = Modifier) {
    val scene = remember(motion) { guideScene(motion) }
    val reduced = rememberReducedMotion()
    GuideStage(scene, { if (reduced) scene.keyframe else phase() }, description, modifier)
}
