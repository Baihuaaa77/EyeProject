package com.zkyjss.eyeproject.feature.services

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeGamePalette
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.theme.rememberReducedMotion
import com.zkyjss.eyeproject.core.ui.component.EyeButton
import com.zkyjss.eyeproject.core.ui.component.EyeButtonRole
import com.zkyjss.eyeproject.core.ui.component.EyeText
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 小芽浇水挑战背景模式：
 * - [SCENIC]（默认，高度还原设计图主视觉）：暖阳丁达尔光束 + 立体云朵与向阳山峦 + 倒影碧湖 + 鲜花草坪 + 陶土盆小芽与水滴精灵「小露」。
 * - [CLEAN]（一键切换，还原设计图下排备选图）：纯净淡蓝高对比晴空 + 蓝金稳定条 + 临床标尺刻度 + 纯黑 E 字视标 + 静谧湖心悬垂水滴萌芽。
 */
internal enum class SproutBackdropStyle { SCENIC, CLEAN }

/**
 * 准备与 40 cm 校准距离卡（极简通透版）：
 * - 单层完整阳光湖景草坪，无画中画套娃边框；
 * - 顶部精简标题 + 合并后的实时距离状态胶囊；
 * - 中央留出充足呼吸空间呈现立体花盆小芽与眨眼小露；
 * - 底部仅留一条轻盈磨砂校准条（40cm 甜区游标 + 图文一句「可手持，也可放立桌上」）。
 */
@Composable
internal fun SproutSetupCard(
    title: String,
    subtitle: String,
    distanceCm: Float,
    targetCm: Float = 40f,
    toleranceCm: Float = 5f,
    faceDetected: Boolean,
    modifier: Modifier = Modifier,
) {
    val typography = LocalEyeTypography.current
    val reducedMotion = rememberReducedMotion()
    val infinite = rememberInfiniteTransition(label = "准备小芽")
    val bob by if (reducedMotion) remember { mutableStateOf(0.35f) } else {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(3400, easing = LinearEasing), RepeatMode.Restart),
            label = "准备漂浮",
        )
    }
    val inRange = faceDetected && distanceCm > 0f && abs(distanceCm - targetCm) <= toleranceCm
    val statusChipText = when {
        !faceDetected || distanceCm <= 0f -> "请保持约 ${targetCm.toInt()} cm · 检测中…"
        inRange -> "${distanceCm.toInt()} cm · 距离正好"
        distanceCm < targetCm - toleranceCm -> "${distanceCm.toInt()} cm · 请拿远一点至 ${targetCm.toInt()} cm"
        else -> "${distanceCm.toInt()} cm · 请拿近一点至 ${targetCm.toInt()} cm"
    }
    val targetRatio = if (faceDetected && distanceCm > 0f) {
        ((distanceCm - 20f) / 40f).coerceIn(0.06f, 0.94f)
    } else 0.5f
    val smoothRatio by animateFloatAsState(
        targetValue = targetRatio,
        animationSpec = if (reducedMotion) tween(0) else spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "校准游标",
    )
    val sweetCenter = ((targetCm - 20f) / 40f).coerceIn(0.2f, 0.8f)
    val sweetHalf = (toleranceCm / 40f).coerceIn(0.06f, 0.22f)

    Box(
        modifier
            .fillMaxWidth()
            .clip(EyeShapes.hero)
            .border(
                width = if (inRange) 1.5.dp else 1.dp,
                color = if (inRange) EyeGamePalette.Sprout.badgeStable.copy(alpha = 0.78f) else EyeGamePalette.Sprout.dropLight.copy(alpha = 0.45f),
                shape = EyeShapes.hero,
            ),
    ) {
        // 单层开阔完整湖景 + 立体花盆小芽 + 水滴精灵「小露」
        Canvas(
            Modifier
                .matchParentSize()
                .semantics { contentDescription = "$title，${subtitle.ifEmpty { statusChipText }}" },
        ) {
            drawSproutBackdrop(style = SproutBackdropStyle.SCENIC, wave = bob)
            val w = size.width
            val h = size.height
            val sc = (min(w, h) / 260f).coerceIn(0.95f, 1.32f)
            drawPottedSprout(
                center = Offset(w * 0.44f, h * 0.69f),
                scale = sc,
                growthStage = if (inRange) 2 else 1,
                wilted = false,
                wave = bob,
                bounce = 1f + if (inRange) 0.04f * sin(bob * 4f * PI.toFloat()) else 0f,
                moistness = if (inRange) 0.55f else 0.15f,
            )
            drawDropletMascot(
                center = Offset(w * 0.76f, h * 0.635f + sin(bob * 2f * PI.toFloat()) * 4f),
                radius = min(w, h) * 0.102f,
                cheer = if (inRange) 0.42f else 0.08f,
                wave = bob,
            )
            drawGlowingWaterDrop(Offset(w * 0.64f, h * 0.37f + sin(bob * 2f * PI.toFloat()) * 5f), 7.5.dp.toPx())
            drawGlowingWaterDrop(Offset(w * 0.74f, h * 0.48f - sin(bob * 2f * PI.toFloat()) * 4f), 5.8.dp.toPx())
            if (inRange) {
                drawFourPointStar(
                    Offset(w * 0.30f, h * 0.40f),
                    radius = (5.5f + 2f * sin(bob * 4f * PI.toFloat())).dp.toPx(),
                    color = EyeGamePalette.Sprout.skySunWarm.copy(alpha = 0.92f),
                )
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 顶部极简标题 + 合并后的实时距离胶囊
            Box(
                Modifier
                    .clip(EyeShapes.chip)
                    .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.36f))
                    .padding(horizontal = 14.dp, vertical = 4.dp),
            ) {
                EyeText(title, style = typography.title, color = EyeGamePalette.Sprout.cloudWhite, textAlign = TextAlign.Center)
            }
            Row(
                Modifier
                    .clip(EyeShapes.chip)
                    .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.72f))
                    .border(
                        1.dp,
                        if (inRange) EyeGamePalette.Sprout.badgeStable.copy(alpha = 0.65f) else EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.25f),
                        EyeShapes.chip,
                    )
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (inRange) EyeGamePalette.Sprout.badgeStable else EyeGamePalette.Sprout.dropLight),
                )
                EyeText(
                    statusChipText,
                    style = typography.caption,
                    color = if (inRange) EyeGamePalette.Sprout.leafHighlight else EyeGamePalette.Sprout.cloudWhite,
                )
            }

            // 中央留白展示清爽湖景与花盆小芽
            Spacer(Modifier.height(148.dp))

            // 底部单层轻量磨砂校准条（干净无冗余文字）
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(EyeShapes.large)
                    .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.76f))
                    .border(0.8.dp, EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.22f), EyeShapes.large)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                    val trackY = size.height * 0.5f
                    val trackH = 7.dp.toPx()
                    drawRoundRect(
                        color = EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.22f),
                        topLeft = Offset(0f, trackY - trackH / 2f),
                        size = Size(size.width, trackH),
                        cornerRadius = CornerRadius(trackH / 2f),
                    )
                    val sweetLeft = (sweetCenter - sweetHalf).coerceIn(0f, 1f) * size.width
                    val sweetRight = (sweetCenter + sweetHalf).coerceIn(0f, 1f) * size.width
                    drawRoundRect(
                        color = EyeGamePalette.Sprout.badgeStable.copy(alpha = if (inRange) 0.62f else 0.36f),
                        topLeft = Offset(sweetLeft, trackY - trackH / 2f),
                        size = Size((sweetRight - sweetLeft).coerceAtLeast(8f), trackH),
                        cornerRadius = CornerRadius(trackH / 2f),
                    )
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            listOf(
                                EyeGamePalette.Sprout.dropBlue,
                                if (inRange) EyeGamePalette.Sprout.badgeStable else EyeGamePalette.Sprout.dropLight,
                            ),
                        ),
                        topLeft = Offset(0f, trackY - trackH / 2f),
                        size = Size((size.width * smoothRatio).coerceAtLeast(trackH), trackH),
                        cornerRadius = CornerRadius(trackH / 2f),
                    )
                    val knobX = size.width * smoothRatio
                    if (inRange) {
                        val pulse = (bob * 2f) % 1f
                        drawCircle(
                            color = EyeGamePalette.Sprout.badgeStable.copy(alpha = (1f - pulse) * 0.55f),
                            radius = (7.5f + pulse * 8f).dp.toPx(),
                            center = Offset(knobX, trackY),
                            style = Stroke(1.6.dp.toPx()),
                        )
                    }
                    drawCircle(EyeGamePalette.Sprout.cloudWhite, 6.5.dp.toPx(), Offset(knobX, trackY))
                    drawCircle(
                        if (inRange) EyeGamePalette.Sprout.badgeStable else EyeGamePalette.Sprout.dropBlue,
                        4.dp.toPx(),
                        Offset(knobX, trackY),
                    )
                }

                // 一行紧凑图文：左右小图标 + 一句「可手持，也可放立桌上」
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PostureMiniIcon(isStand = false, wave = bob)
                    EyeText("可手持，也可放立桌上", style = typography.caption, color = EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.90f))
                    PostureMiniIcon(isStand = true, wave = bob)
                }
            }
        }
    }
}

@Composable
private fun PostureMiniIcon(isStand: Boolean, wave: Float) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val phoneW = w * 0.44f
        val phoneH = h * 0.66f
        val phoneL = (w - phoneW) * 0.5f
        val phoneT = h * 0.18f
        if (isStand) {
            drawLine(
                EyeGamePalette.Sprout.dropLight.copy(alpha = 0.65f),
                Offset(w * 0.14f, h * 0.88f),
                Offset(w * 0.86f, h * 0.88f),
                strokeWidth = 1.6.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawLine(
                EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.78f),
                Offset(phoneL + phoneW, phoneT + phoneH * 0.48f),
                Offset(w * 0.82f, h * 0.86f),
                strokeWidth = 1.6.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawSproutPlant(Offset(w * 0.5f, phoneT + 1f), s = 0.16f, growthStage = 1, wilted = false, wave = wave)
        } else {
            drawRoundRect(
                EyeGamePalette.Sprout.potHighlight.copy(alpha = 0.90f),
                topLeft = Offset(phoneL - 3.5.dp.toPx(), phoneT + phoneH * 0.36f),
                size = Size(4.dp.toPx(), phoneH * 0.44f),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
            drawRoundRect(
                EyeGamePalette.Sprout.potHighlight.copy(alpha = 0.90f),
                topLeft = Offset(phoneL + phoneW - 0.5.dp.toPx(), phoneT + phoneH * 0.36f),
                size = Size(4.dp.toPx(), phoneH * 0.44f),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
        }
        drawRoundRect(
            EyeGamePalette.Sprout.arrowDark,
            topLeft = Offset(phoneL, phoneT),
            size = Size(phoneW, phoneH),
            cornerRadius = CornerRadius(2.5.dp.toPx()),
        )
        drawRoundRect(
            EyeGamePalette.Sprout.skyCleanTop,
            topLeft = Offset(phoneL + 1.5.dp.toPx(), phoneT + 2.dp.toPx()),
            size = Size(phoneW - 3.dp.toPx(), phoneH - 4.dp.toPx()),
            cornerRadius = CornerRadius(1.5.dp.toPx()),
        )
    }
}

/**
 * 干眼 & 老视共用的「小芽浇水挑战」看 E 作答主舞台（融合设计图 3 & 图 6 精修升级）：
 * - 默认呈现阳光湖景草坪 + 陶土盆小芽 + 灵动水滴精灵「小露」+ 四周无圆框实心纯白大箭头 + 「方向?」气泡；
 * - 一键切换「切清爽背景」（高保真还原图 6：纯淡蓝晴空 + 顶部蓝金稳定条 + 临床刻度标尺 + 纯黑 E + 湖心悬垂水滴萌芽）；
 * - 趣味动画升级：
 *   - 顶部 5 阶成长里程碑进度轨（破土 → 双叶 → 繁茂 → 含苞 → 开花）与连续答对 `连浇 ×N` 暖金徽章；
 *   - 答对（1.2s）：小露弯月笑眼跃起泼出 6 颗带晶莹丝带尾迹的抛物线水柱 → 土壤润泽变深 + 双层涟漪 + 10 颗水花 + 5 颗金白星光 + 小芽弹簧拔高（升级阶数时额外触发花瓣星环礼花！）+ 浮现「浇水 +1」；
 *   - 答错/跳过（1.05s）：小露惊讶圆眼 → 半空水滴碎裂蒸发为 5 缕白雾与 8 颗散逸汽泡 + 小芽微颤 + 浮现「水滴蒸发啦」。
 * - 严格按设计标注不保留底部上下左右按钮行。
 */
@Composable
internal fun SproutWateringAnswerPad(
    direction: Int,
    size: Dp,
    visible: Boolean,
    stageBadge: String,
    stageHeadline: String = "",
    correctCount: Int = 0,
    wrongCount: Int = 0,
    lastAnswerCorrect: Boolean? = null,
    gesture: GestureFeedback = GestureFeedback(),
    belowStimulus: (@Composable () -> Unit)? = null,
    initialStyle: SproutBackdropStyle = SproutBackdropStyle.SCENIC,
    targetDistanceCm: Float = 40f,
    streakCount: Int? = null,
    distanceInRange: Boolean = true,
    previewWaterPhase: Float? = null,
    previewEvapPhase: Float? = null,
    modifier: Modifier = Modifier,
    onAnswer: (Int) -> Unit,
) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    val reducedMotion = rememberReducedMotion()
    var style by rememberSaveable { mutableStateOf(initialStyle) }

    // 有界 1.20 秒电影级浇水动画 & 1.05 秒蒸发动画 + 升级庆祝动画（互斥触发）
    val waterAnim = remember { Animatable(1f) }
    val evapAnim = remember { Animatable(1f) }
    val levelUpAnim = remember { Animatable(1f) }
    var prevCorrect by remember { mutableIntStateOf(correctCount) }
    var prevWrong by remember { mutableIntStateOf(wrongCount) }
    var localStreak by remember { mutableIntStateOf(if (lastAnswerCorrect == true) correctCount.coerceAtMost(3) else 0) }
    var prevStage by remember { mutableIntStateOf(sproutStageFor(correctCount)) }

    val growthStage = sproutStageFor(correctCount)
    val effectiveStreak = streakCount ?: localStreak

    LaunchedEffect(correctCount) {
        if (correctCount > prevCorrect) {
            localStreak = localStreak + (correctCount - prevCorrect)
            if (!reducedMotion) {
                evapAnim.snapTo(1f)
                waterAnim.snapTo(0f)
                waterAnim.animateTo(1f, tween(1200, easing = LinearEasing))
            }
        } else if (correctCount == 0) {
            localStreak = 0
        }
        prevCorrect = correctCount
    }
    LaunchedEffect(wrongCount) {
        if (wrongCount > prevWrong) {
            localStreak = 0
            if (!reducedMotion) {
                waterAnim.snapTo(1f)
                evapAnim.snapTo(0f)
                evapAnim.animateTo(1f, tween(1050, easing = LinearEasing))
            }
        }
        prevWrong = wrongCount
    }
    LaunchedEffect(growthStage) {
        if (growthStage > prevStage && !reducedMotion) {
            levelUpAnim.snapTo(0f)
            levelUpAnim.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
        }
        prevStage = growthStage
    }
    val wt = previewWaterPhase ?: waterAnim.value
    val et = previewEvapPhase ?: evapAnim.value
    val lt = if (previewWaterPhase != null && growthStage >= 2) ((previewWaterPhase - 0.35f) / 0.65f).coerceIn(0f, 1f) else levelUpAnim.value

    val infinite = rememberInfiniteTransition(label = "湖景微动")
    val wave by if (reducedMotion) remember { mutableStateOf(0.25f) } else {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Restart),
            label = "风吹水波",
        )
    }

    val wilted = lastAnswerCorrect == false && wrongCount > correctCount
    val dynamicWilt = when {
        et < 0.95f -> sin(et * PI.toFloat()) * 0.55f + (if (wilted) 0.45f else 0f)
        wilted -> 0.85f
        else -> 0f
    }.coerceIn(0f, 1f)
    val moistness = when {
        wt in 0.38f..0.98f -> sin(((wt - 0.38f) / 0.60f) * PI.toFloat())
        lastAnswerCorrect == true -> 0.35f
        else -> 0f
    }

    val isClean = style == SproutBackdropStyle.CLEAN
    val optotypeColor = if (isClean) EyeGamePalette.Sprout.optotypeInk else EyeGamePalette.Sprout.cloudWhite
    val headlineColor = EyeGamePalette.Sprout.arrowDark
    val statusText = when {
        wt < 0.98f -> when (growthStage) {
            4 -> "浇水成功 +1！健康小雏菊盛开啦"
            3 -> "浇水成功 +1！小芽已经含苞待放"
            else -> "浇水成功 +1！小芽喝饱水正在长高"
        }
        et < 0.98f -> "水滴蒸发啦，看清 E 开口方向再浇水"
        lastAnswerCorrect == true -> "已成功浇水 $correctCount 滴 · 全部通关小芽会开花"
        lastAnswerCorrect == false -> "水滴蒸发了，稳住视线看清方向再答"
        else -> "答对浇水让小芽长大 · 可手持或放立桌上"
    }
    val extra = rememberStageExtra()

    // 小芽喝水后的弹簧 Q 弹欢呼放大系数（0.40..0.96 之间带微过冲弹跳）
    val plantBounce = if (wt in 0.40f..0.96f) {
        val u = (wt - 0.40f) / 0.56f
        1f + 0.18f * sin(u * PI.toFloat()) + 0.05f * sin(u * 3f * PI.toFloat()) * (1f - u)
    } else 1f
    val wiltShake = if (et < 0.85f) sin(et * 6f * PI.toFloat()) * (1f - et) * 7f else 0f
    val stageBorderColor = when {
        !distanceInRange -> EyeGamePalette.Sprout.blurAmber.copy(alpha = 0.72f)
        wt < 0.95f -> EyeGamePalette.Sprout.dropLight.copy(alpha = 0.78f)
        else -> colors.cardBorder.copy(alpha = 0.45f)
    }

    Column(
        modifier
            .fillMaxWidth()
            .testTag("answer-pad"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .testTag("optotype-surround")
                .fillMaxWidth()
                .heightIn(min = maxOf(368.dp, size + 276.dp) + extra)
                .clip(EyeShapes.hero)
                .border(if (!distanceInRange || wt < 0.95f) 1.6.dp else 1.dp, stageBorderColor, EyeShapes.hero),
        ) {
            // 底层高保真风景 + 浇水喷泉 + 水花星环 + 蒸发白雾 + 成长小芽画布
            Canvas(
                Modifier
                    .matchParentSize()
                    .semantics { contentDescription = "小芽浇水视标挑战舞台，已浇水 $correctCount 滴" },
            ) {
                val cw = this.size.width
                val ch = this.size.height
                drawSproutBackdrop(style = style, wave = wave)

                val sproutCenter = Offset(cw * (if (isClean) 0.50f else 0.42f) + wiltShake, ch * 0.875f)
                val sproutScale = (min(cw, ch) / 302f).coerceIn(0.82f, 1.32f)
                val mascotCenter = Offset(cw * 0.78f, ch * 0.835f + sin(wave * 2f * PI.toFloat()) * 3f)

                if (isClean) {
                    drawLakeIslandSprout(
                        center = sproutCenter,
                        scale = sproutScale,
                        growthStage = growthStage,
                        wilted = wilted,
                        wave = wave,
                        bounce = plantBounce,
                        wiltAmount = dynamicWilt,
                        moistness = moistness,
                    )
                } else {
                    drawPottedSprout(
                        center = sproutCenter,
                        scale = sproutScale,
                        growthStage = growthStage,
                        wilted = wilted,
                        wave = wave,
                        bounce = plantBounce,
                        wiltAmount = dynamicWilt,
                        moistness = moistness,
                    )
                    val cheerJump = if (wt < 0.68f) sin((wt / 0.68f) * PI.toFloat()) else 0f
                    val surpriseAmt = if (et < 0.85f) sin((et / 0.85f) * PI.toFloat()) else 0f
                    drawDropletMascot(
                        center = Offset(mascotCenter.x - cheerJump * 11.dp.toPx(), mascotCenter.y - cheerJump * 18.dp.toPx()),
                        radius = min(cw, ch) * 0.094f,
                        cheer = cheerJump,
                        wave = wave,
                        surprised = surpriseAmt,
                    )
                }

                // ===== 1. 电影级浇水动画（答对时播放 1.20 秒） =====
                if (wt < 0.99f) {
                    val targetSoil = Offset(sproutCenter.x, sproutCenter.y - 24.dp.toPx() * sproutScale)
                    if (isClean) {
                        val fallT = (wt / 0.52f).coerceIn(0f, 1f)
                        if (wt < 0.55f) {
                            val dy = sproutCenter.y - 72.dp.toPx() + fallT * fallT * 50.dp.toPx()
                            // 坠落水滴垂直柔光拖尾
                            drawLine(
                                brush = Brush.verticalGradient(
                                    listOf(Color.Transparent, EyeGamePalette.Sprout.dropLight.copy(alpha = 0.7f)),
                                    startY = dy - 22.dp.toPx(),
                                    endY = dy,
                                ),
                                start = Offset(sproutCenter.x, dy - 22.dp.toPx()),
                                end = Offset(sproutCenter.x, dy),
                                strokeWidth = 4.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                            drawGlowingWaterDrop(Offset(sproutCenter.x, dy), 10.dp.toPx() * (1f - fallT * 0.22f))
                        }
                    } else {
                        val startPt = Offset(mascotCenter.x - 16.dp.toPx(), mascotCenter.y - 24.dp.toPx())
                        val ctrlPt = Offset((startPt.x + targetSoil.x) * 0.5f, min(startPt.y, targetSoil.y) - 62.dp.toPx())
                        // 柔和的弧形水帘丝带
                        if (wt in 0.04f..0.58f) {
                            val ribbonAlpha = sin(((wt - 0.04f) / 0.54f) * PI.toFloat()) * 0.45f
                            val arc = Path().apply {
                                moveTo(startPt.x, startPt.y)
                                quadraticTo(ctrlPt.x, ctrlPt.y, targetSoil.x, targetSoil.y)
                            }
                            drawPath(
                                arc,
                                brush = Brush.horizontalGradient(
                                    listOf(
                                        EyeGamePalette.Sprout.dropLight.copy(alpha = ribbonAlpha),
                                        EyeGamePalette.Sprout.dropBlue.copy(alpha = ribbonAlpha * 0.85f),
                                    ),
                                ),
                                style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                        // 6 颗错落晶莹水珠流
                        for (i in 0 until 6) {
                            val localT = ((wt - i * 0.055f) / 0.46f).coerceIn(0f, 1f)
                            if (localT > 0.01f && localT < 0.99f) {
                                val inv = 1f - localT
                                val px = inv * inv * startPt.x + 2f * inv * localT * ctrlPt.x + localT * localT * targetSoil.x
                                val py = inv * inv * startPt.y + 2f * inv * localT * ctrlPt.y + localT * localT * targetSoil.y
                                val prevT = (localT - 0.08f).coerceAtLeast(0f)
                                val pinv = 1f - prevT
                                val ppx = pinv * pinv * startPt.x + 2f * pinv * prevT * ctrlPt.x + prevT * prevT * targetSoil.x
                                val ppy = pinv * pinv * startPt.y + 2f * pinv * prevT * ctrlPt.y + prevT * prevT * targetSoil.y
                                drawLine(
                                    EyeGamePalette.Sprout.dropLight.copy(alpha = 0.78f),
                                    Offset(ppx, ppy),
                                    Offset(px, py),
                                    strokeWidth = 4.6.dp.toPx(),
                                    cap = StrokeCap.Round,
                                )
                                drawGlowingWaterDrop(Offset(px, py), (7.6f - i * 0.48f).dp.toPx())
                            }
                        }
                    }

                    // 水珠命中后：双层涟漪 + 10 颗放射水花 + 5 颗金白成长星光
                    if (wt in 0.38f..0.98f) {
                        val sp = ((wt - 0.38f) / 0.60f).coerceIn(0f, 1f)
                        val alpha = (1f - sp).coerceIn(0f, 1f)
                        for (ring in 0..1) {
                            val rr = (10f + sp * (40f + ring * 20f)).dp.toPx()
                            drawOval(
                                EyeGamePalette.Sprout.dropLight.copy(alpha = alpha * (0.88f - ring * 0.30f)),
                                topLeft = Offset(targetSoil.x - rr, targetSoil.y + 12.dp.toPx() - rr * 0.34f),
                                size = Size(rr * 2f, rr * 0.68f),
                                style = Stroke(2.4.dp.toPx()),
                            )
                        }
                        for (k in 0 until 10) {
                            val angle = -PI.toFloat() * (0.08f + k * 0.092f)
                            val dist = (10f + sp * 46f).dp.toPx()
                            val sx = targetSoil.x + cos(angle) * dist
                            val sy = targetSoil.y + sin(angle) * dist + sp * sp * 20.dp.toPx()
                            val dropletColor = if (effectiveStreak >= 3 && k % 3 == 0) EyeGamePalette.Sprout.comboGold else EyeGamePalette.Sprout.dropLight
                            drawCircle(
                                dropletColor.copy(alpha = alpha * 0.95f),
                                radius = (3.4f * (1f - sp * 0.45f)).dp.toPx(),
                                center = Offset(sx, sy),
                            )
                        }
                        val starAlpha = sin(sp * PI.toFloat())
                        val starOffsets = listOf(
                            Offset(-38f, -34f) to EyeGamePalette.Sprout.daisyCenter,
                            Offset(38f, -44f) to EyeGamePalette.Sprout.cloudWhite,
                            Offset(-22f, -68f) to EyeGamePalette.Sprout.dropLight,
                            Offset(26f, -18f) to EyeGamePalette.Sprout.daisyCenter,
                            Offset(0f, -78f) to EyeGamePalette.Sprout.comboGold,
                        )
                        starOffsets.forEach { (d, col) ->
                            drawFourPointStar(
                                Offset(targetSoil.x + d.x.dp.toPx(), targetSoil.y + d.y.dp.toPx() - sp * 14.dp.toPx()),
                                radius = (7.8f * starAlpha).dp.toPx(),
                                color = col.copy(alpha = starAlpha),
                            )
                        }
                    }
                } else if (isClean) {
                    // 清爽模式静默时：上方晶莹悬垂水滴轻柔呼吸（还原图 6）
                    val dropCenter = Offset(sproutCenter.x, sproutCenter.y - 56.dp.toPx() + sin(wave * 2f * PI.toFloat()) * 3.5f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(EyeGamePalette.Sprout.dropLight.copy(alpha = 0.42f), Color.Transparent),
                            center = dropCenter,
                            radius = 18.dp.toPx(),
                        ),
                        radius = 18.dp.toPx(),
                        center = dropCenter,
                    )
                    drawGlowingWaterDrop(dropCenter, 9.2.dp.toPx())
                }

                // ===== 1b. 成长升阶专属光环与花瓣礼花 =====
                if (lt in 0.01f..0.98f) {
                    val la = sin(lt * PI.toFloat())
                    val ringR = (18f + lt * 58f).dp.toPx()
                    drawCircle(
                        color = EyeGamePalette.Sprout.comboGold.copy(alpha = la * 0.55f),
                        radius = ringR,
                        center = Offset(sproutCenter.x, sproutCenter.y - 34.dp.toPx()),
                        style = Stroke(2.2.dp.toPx()),
                    )
                    for (p in 0 until 6) {
                        val ang = p * (PI.toFloat() / 3f) + lt * 1.1f
                        val px = sproutCenter.x + cos(ang) * ringR * 0.85f
                        val py = sproutCenter.y - 34.dp.toPx() + sin(ang) * ringR * 0.65f - lt * 18.dp.toPx()
                        drawCircle(
                            color = (if (p % 2 == 0) EyeGamePalette.Sprout.daisyPetal else EyeGamePalette.Sprout.leafHighlight).copy(alpha = la * 0.9f),
                            radius = 3.2.dp.toPx(),
                            center = Offset(px, py),
                        )
                    }
                }

                // ===== 2. 答错/跳过：水滴碎裂蒸发升腾白雾动画（1.05 秒） =====
                if (et < 0.99f) {
                    drawEvaporationVapor(
                        origin = Offset(sproutCenter.x, sproutCenter.y - 44.dp.toPx()),
                        phase = et,
                    )
                }
            }

            // 浇水 / 蒸发飘字反馈气泡（从小芽右上方优雅浮起，不遮挡叶片与刻度尺）
            if (wt in 0.22f..0.96f) {
                val lift = ((wt - 0.22f) / 0.74f).coerceIn(0f, 1f)
                val fade = sin(lift * PI.toFloat()).coerceIn(0f, 1f)
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .offset(x = if (isClean) 64.dp else 48.dp, y = (-98 - lift * 24).dp)
                        .graphicsLayer { alpha = fade }
                        .clip(EyeShapes.chip)
                        .background(
                            Brush.horizontalGradient(
                                listOf(EyeGamePalette.Sprout.dropBlue, EyeGamePalette.Sprout.badgeStable),
                            ),
                        )
                        .border(1.dp, EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.75f), EyeShapes.chip)
                        .padding(horizontal = 11.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EyeText("浇水 +1", style = typography.chip, color = EyeGamePalette.Sprout.cloudWhite)
                    if (effectiveStreak >= 2) {
                        EyeText("· 连浇×$effectiveStreak", style = typography.caption, color = EyeGamePalette.Sprout.skySunWarm)
                    }
                }
            } else if (et in 0.08f..0.92f) {
                val lift = ((et - 0.08f) / 0.84f).coerceIn(0f, 1f)
                val fade = sin(lift * PI.toFloat()).coerceIn(0f, 1f)
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .offset(x = if (isClean) 64.dp else 44.dp, y = (-96 - lift * 20).dp)
                        .graphicsLayer { alpha = fade }
                        .clip(EyeShapes.chip)
                        .background(EyeGamePalette.Sprout.cardSoilBase.copy(alpha = 0.88f))
                        .border(1.dp, EyeGamePalette.Sprout.blurAmber.copy(alpha = 0.6f), EyeShapes.chip)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    EyeText("水滴蒸发啦", style = typography.chip, color = EyeGamePalette.Sprout.daisyCenter)
                }
            }

            // 前景内容：顶部状态栏 + 5 阶成长里程碑 + 中央 E 与实心方向大箭头
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier
                                .clip(EyeShapes.chip)
                                .background(if (distanceInRange) EyeGamePalette.Sprout.badgeStable else EyeGamePalette.Sprout.blurAmber)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(EyeGamePalette.Sprout.cloudWhite))
                            EyeText(stageBadge, style = typography.chip, color = EyeGamePalette.Sprout.cloudWhite)
                        }
                        Box(
                            Modifier
                                .clip(EyeShapes.chip)
                                .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.74f))
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        ) {
                            EyeText("已浇 $correctCount 滴", style = typography.caption, color = EyeGamePalette.Sprout.dropLight)
                        }
                    }
                    Box(
                        Modifier
                            .clip(EyeShapes.chip)
                            .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.74f))
                            .border(1.dp, EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.35f), EyeShapes.chip)
                            .clickable(role = Role.Button) {
                                style = if (isClean) SproutBackdropStyle.SCENIC else SproutBackdropStyle.CLEAN
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        EyeText(
                            if (isClean) "切湖景背景" else "切清爽背景",
                            style = typography.caption,
                            color = EyeGamePalette.Sprout.cloudWhite,
                        )
                    }
                }

                // 清爽模式顶部蓝金渐变稳定光条（还原图 6 顶部）；湖景模式展示 5 阶小芽成长里程碑轨
                if (isClean) {
                    CleanDistanceBar(targetDistanceCm = targetDistanceCm, stable = distanceInRange)
                } else {
                    SproutGrowthMilestoneStrip(
                        growthStage = growthStage,
                        streak = effectiveStreak,
                    )
                }

                if (stageHeadline.isNotEmpty()) {
                    EyeText(
                        stageHeadline,
                        style = typography.subtitle,
                        color = headlineColor,
                        textAlign = TextAlign.Center,
                    )
                }

                // 中央视标 + 紧贴四周的实心大箭头 + 右上「方向?」气泡
                val centerBox = maxOf(78.dp, size + 20.dp)
                Box(contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        SolidDirectionArrowButton(3, "向上", visible, isClean, gesture) { onAnswer(3) }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SolidDirectionArrowButton(2, "向左", visible, isClean, gesture) { onAnswer(2) }
                            Box(
                                Modifier
                                    .size(centerBox),
                                contentAlignment = Alignment.Center,
                            ) {
                                // 湖景模式用柔和径向薄雾托底（无生硬方框），确保白字 E 在任何云天前高对比可读
                                if (!isClean) {
                                    Canvas(Modifier.fillMaxSize()) {
                                        drawCircle(
                                            brush = Brush.radialGradient(
                                                0f to EyeGamePalette.Sprout.glassSurface.copy(alpha = if (visible) 0.34f else 0.16f),
                                                0.72f to EyeGamePalette.Sprout.glassSurface.copy(alpha = if (visible) 0.14f else 0.05f),
                                                1f to Color.Transparent,
                                            ),
                                        )
                                    }
                                }
                                if (visible) {
                                    TumblingE(
                                        direction = direction,
                                        size = size,
                                        color = optotypeColor,
                                        modifier = Modifier.testTag("answer-optotype"),
                                    )
                                } else {
                                    EyeText("准备", style = typography.caption, color = headlineColor.copy(alpha = 0.72f))
                                }
                            }
                            SolidDirectionArrowButton(0, "向右", visible, isClean, gesture) { onAnswer(0) }
                        }
                        SolidDirectionArrowButton(1, "向下", visible, isClean, gesture) { onAnswer(1) }
                    }
                    // 右上角「方向?」提示气泡（还原图 3）
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 12.dp, y = 14.dp)
                            .clip(EyeShapes.chip)
                            .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.62f))
                            .border(0.8.dp, EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.28f), EyeShapes.chip)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        EyeText("方向?", style = typography.caption, color = EyeGamePalette.Sprout.cloudWhite)
                    }
                }

                // 清爽模式视标下方精密临床标尺刻度（还原图 6：`||||||||| 40cm`）
                if (isClean) {
                    CleanRulerTicks(distanceCm = targetDistanceCm)
                }

                if (belowStimulus != null) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) { belowStimulus() }
                }

                Spacer(Modifier.height(if (isClean) 108.dp else 124.dp))
            }

            // 底部轻量状态条（稳稳贴在舞台底端）
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp, start = 12.dp, end = 12.dp)
                    .clip(EyeShapes.chip)
                    .background(EyeGamePalette.Sprout.cardSoilBase.copy(alpha = 0.84f))
                    .border(0.8.dp, EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.18f), EyeShapes.chip)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                EyeText(
                    statusText,
                    style = typography.caption,
                    color = if (lastAnswerCorrect == false) EyeGamePalette.Sprout.daisyCenter else EyeGamePalette.Sprout.cloudWhite,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // 不保留底部的上下左右按钮行，仅保留次要「看不清 · 跳过」胶囊
        Box(
            Modifier
                .heightIn(min = 48.dp)
                .clip(EyeShapes.chip)
                .background(colors.surfaceVariant.copy(alpha = if (visible) 1f else 0.45f))
                .border(1.dp, colors.borderSubtle, EyeShapes.chip)
                .clickable(enabled = visible, role = Role.Button) { onAnswer(-1) }
                .padding(horizontal = 24.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            EyeText(
                "看不清 · 跳过",
                style = typography.bodySecondary,
                color = if (visible) colors.textSecondary else colors.textTertiary,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private fun sproutStageFor(correctCount: Int): Int = when {
    correctCount >= 10 -> 4
    correctCount >= 6 -> 3
    correctCount >= 3 -> 2
    correctCount >= 1 -> 1
    else -> 0
}

/** 5 阶小芽成长里程碑小轨（萌芽 → 双叶 → 繁茂 → 含苞 → 开花）+ 连浇暖金徽章。 */
@Composable
private fun SproutGrowthMilestoneStrip(growthStage: Int, streak: Int) {
    val typography = LocalEyeTypography.current
    val stageName = when (growthStage) {
        0 -> "破土萌芽"
        1 -> "舒展双叶"
        2 -> "繁茂四叶"
        3 -> "含苞待放"
        else -> "雏菊盛放"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(EyeShapes.chip)
            .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.34f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (s in 0..4) {
                val reached = s <= growthStage
                val current = s == growthStage
                val dotColor = when {
                    s == 4 && reached -> EyeGamePalette.Sprout.daisyCenter
                    reached -> EyeGamePalette.Sprout.leafHighlight
                    else -> EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.28f)
                }
                Box(
                    Modifier
                        .size(if (current) 9.dp else 7.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                        .border(
                            width = if (current) 1.2.dp else 0.dp,
                            color = if (current) EyeGamePalette.Sprout.cloudWhite else Color.Transparent,
                            shape = CircleShape,
                        ),
                )
            }
            EyeText(stageName, style = typography.caption, color = EyeGamePalette.Sprout.cloudWhite)
        }
        if (streak >= 2) {
            Box(
                Modifier
                    .clip(EyeShapes.chip)
                    .background(EyeGamePalette.Sprout.comboGold.copy(alpha = 0.92f))
                    .padding(horizontal = 8.dp, vertical = 1.dp),
            ) {
                EyeText("连浇 ×$streak", style = typography.caption, color = EyeGamePalette.Sprout.cardSoilBase)
            }
        }
    }
}

/** 图 6 清爽模式顶部蓝金渐变稳定光条（`40cm ━━━━━━ 稳定`）。 */
@Composable
private fun CleanDistanceBar(targetDistanceCm: Float, stable: Boolean) {
    val typography = LocalEyeTypography.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EyeText("${targetDistanceCm.toInt()}cm", style = typography.caption, color = EyeGamePalette.Sprout.arrowDark)
        Box(
            Modifier
                .weight(1f)
                .height(6.dp)
                .clip(CircleShape)
                .background(
                    Brush.horizontalGradient(
                        if (stable) {
                            listOf(EyeGamePalette.Sprout.dropBlue, EyeGamePalette.Sprout.dropLight, EyeGamePalette.Sprout.rulerGold)
                        } else {
                            listOf(EyeGamePalette.Sprout.blurAmber, EyeGamePalette.Sprout.rulerGold)
                        },
                    ),
                ),
        )
        EyeText(if (stable) "稳定" else "微调", style = typography.caption, color = EyeGamePalette.Sprout.arrowDark)
    }
}

/** 图 6 清爽模式视标下方的精密刻度标尺（`|||||||||| 40cm`）。 */
@Composable
private fun CleanRulerTicks(distanceCm: Float) {
    val typography = LocalEyeTypography.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.weight(1f).height(14.dp)) {
            val count = 24
            val baseY = size.height
            for (i in 0..count) {
                val x = size.width * (i / count.toFloat())
                val tall = i % 4 == 0
                val h = if (tall) size.height * 0.92f else size.height * 0.50f
                drawLine(
                    color = EyeGamePalette.Sprout.arrowDark.copy(alpha = if (tall) 0.48f else 0.25f),
                    start = Offset(x, baseY),
                    end = Offset(x, baseY - h),
                    strokeWidth = if (tall) 1.5.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
        EyeText("${distanceCm.toInt()}cm", style = typography.caption, color = EyeGamePalette.Sprout.arrowDark.copy(alpha = 0.78f))
    }
}

/**
 * 高度还原图 3 的饱满实心指向大箭头（无圆框，点击与手势作答热区均 ≥ 54dp）：
 * 基准朝右（0=右 1=下 2=左 3=上），带立体柔影、顶缘高光、按下缩放与手势锁定高亮。
 */
@Composable
private fun SolidDirectionArrowButton(
    direction: Int,
    label: String,
    enabled: Boolean,
    cleanBackdrop: Boolean,
    gesture: GestureFeedback,
    onClick: () -> Unit,
) {
    val colors = LocalEyeColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val matched = enabled && gesture.direction == direction
    val holding = matched && !gesture.needsRelease
    val scale by animateFloatAsState(if (pressed && enabled) 0.86f else if (holding) 1.08f else 1f, EyeMotion.pressSpring(), label = "实心箭头缩放")
    val alpha by animateFloatAsState(if (enabled) 1f else 0.36f, tween(EyeMotion.SHORT), label = "实心箭头可用")
    val fillColor by animateColorAsState(
        when {
            holding -> colors.primary
            pressed && enabled -> EyeGamePalette.Sprout.dropBlue
            else -> EyeGamePalette.Sprout.cloudWhite
        },
        tween(EyeMotion.SHORT),
        label = "实心箭头填充",
    )
    val strokeColor = when {
        holding -> EyeGamePalette.Sprout.cloudWhite
        cleanBackdrop -> EyeGamePalette.Sprout.arrowDark.copy(alpha = 0.42f)
        else -> EyeGamePalette.Sprout.arrowDark.copy(alpha = 0.24f)
    }

    Box(
        Modifier
            .size(54.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
            .clickable(enabled = enabled, role = Role.Button, interactionSource = interaction, indication = null, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(44.dp).rotate(direction * 90f)) {
            val w = this.size.width
            val h = this.size.height
            val arrow = Path().apply {
                moveTo(w * 0.12f, h * 0.34f)
                lineTo(w * 0.50f, h * 0.34f)
                lineTo(w * 0.50f, h * 0.14f)
                lineTo(w * 0.90f, h * 0.50f)
                lineTo(w * 0.50f, h * 0.86f)
                lineTo(w * 0.50f, h * 0.66f)
                lineTo(w * 0.12f, h * 0.66f)
                close()
            }
            val shadow = Path().apply { addPath(arrow, Offset(0f, 2.4.dp.toPx())) }
            drawPath(shadow, EyeGamePalette.Sprout.arrowDark.copy(alpha = 0.24f))
            drawPath(arrow, fillColor)
            drawPath(arrow, strokeColor, style = Stroke(width = 1.8.dp.toPx(), join = StrokeJoin.Round))
            // 柔和内高光线增加立体感
            drawLine(
                EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.68f),
                Offset(w * 0.18f, h * 0.41f),
                Offset(w * 0.54f, h * 0.41f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * 第二关「67cm 慢慢靠近」移近法互动舞台（高度还原设计图 4 并强化趣味互动）：
 * - 顶部深蓝玻璃态距离航迹条（`起始 67cm ──💧── 当前 54cm`）+ 发光水滴游标；
 * - 实时距离驱动：随着手机从 67cm 靠近，水滴精灵「小露」捧着发光水滴一步步走向青苔小芽送水，并飘出柔和水露粒子；速度偏快时泛起琥珀提示涟漪；
 * - 点击「持续模糊，点这里」：立刻回调 [onBlur] 记录近点，同时触发**小芽缺水轻垂萎蔫 + 蒸气浮起 + 模糊点打卡气泡**（严格呼应「持续模糊 = 小芽缺水萎蔫」）。
 */
@Composable
internal fun SproutPushUpStage(
    size: Dp,
    visible: Boolean,
    startCm: Float,
    currentCm: Float,
    speedCmPerSec: Float?,
    roundLabel: String,
    canStillClear: Boolean,
    onBlur: () -> Unit,
    onStillClear: () -> Unit,
    previewWiltPhase: Float? = null,
    modifier: Modifier = Modifier,
) {
    val typography = LocalEyeTypography.current
    val reducedMotion = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    var style by rememberSaveable { mutableStateOf(SproutBackdropStyle.SCENIC) }

    val wiltAnim = remember { Animatable(0f) }
    var lastBlurCm by remember { mutableStateOf<Int?>(null) }
    val blurInteraction = remember { MutableInteractionSource() }
    val blurPressed by blurInteraction.collectIsPressedAsState()
    val blurScale by animateFloatAsState(if (blurPressed) 0.96f else 1f, EyeMotion.pressSpring(), label = "模糊按钮缩放")

    val infinite = rememberInfiniteTransition(label = "移近湖面")
    val wave by if (reducedMotion) remember { mutableStateOf(0.25f) } else {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(3600, easing = LinearEasing), RepeatMode.Restart),
            label = "移近波光",
        )
    }
    val startVal = startCm.takeIf { it > 25f } ?: 67f
    val rawProgress = if (currentCm > 0f) {
        ((startVal - currentCm) / (startVal - 10f).coerceAtLeast(10f)).coerceIn(0.05f, 1f)
    } else 0.08f
    val progress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = if (reducedMotion) tween(0) else tween(220, easing = FastOutSlowInEasing),
        label = "移近进度",
    )
    val fastSpeed = (speedCmPerSec ?: 0f) > 3.2f
    val steadySpeed = (speedCmPerSec ?: 0f) in 0.25f..3.2f
    val speedText = when {
        speedCmPerSec == null || speedCmPerSec <= 0.15f -> "速度提示：缓慢平稳靠近（建议约 1–2 cm/s）"
        fastSpeed -> "速度偏快：约 ${"%.1f".format(speedCmPerSec)} cm/s，请慢一点"
        else -> "速度正常：约 ${"%.1f".format(speedCmPerSec)} cm/s"
    }
    val wiltPhase = previewWiltPhase ?: wiltAnim.value
    val isWilting = wiltPhase > 0.02f
    val wiltStrength = if (isWilting) sin(wiltPhase.coerceIn(0f, 1f) * PI.toFloat()).coerceAtLeast(if (previewWiltPhase != null) 0.78f else 0f) else 0f
    val isClean = style == SproutBackdropStyle.CLEAN
    val textColor = if (isClean) EyeGamePalette.Sprout.arrowDark else EyeGamePalette.Sprout.cloudWhite
    val extra = rememberStageExtra()

    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = maxOf(356.dp, size + 244.dp) + extra)
                .clip(EyeShapes.hero)
                .border(
                    width = if (fastSpeed || isWilting) 1.6.dp else 1.dp,
                    color = when {
                        isWilting -> EyeGamePalette.Sprout.blurAmber.copy(alpha = 0.80f)
                        fastSpeed -> EyeGamePalette.Sprout.daisyCenter.copy(alpha = 0.75f)
                        else -> LocalEyeColors.current.cardBorder.copy(alpha = 0.45f)
                    },
                    shape = EyeShapes.hero,
                ),
        ) {
            Canvas(
                Modifier
                    .matchParentSize()
                    .semantics { contentDescription = "慢慢靠近移近法小芽湖景舞台" },
            ) {
                val cw = this.size.width
                val ch = this.size.height
                drawSproutBackdrop(style = style, wave = wave, zoom = progress * 0.06f)

                val sproutC = Offset(cw * 0.46f, ch * 0.69f)
                val sproutScale = (min(cw, ch) / 302f).coerceIn(0.80f, 1.22f)
                val plantStage = if (progress > 0.65f && !isWilting) 3 else 2

                drawLakeIslandSprout(
                    center = sproutC,
                    scale = sproutScale,
                    growthStage = plantStage,
                    wilted = wiltStrength > 0.45f,
                    wave = wave,
                    bounce = if (steadySpeed && !isWilting) 1f + 0.04f * sin(wave * 4f * PI.toFloat()) else 1f,
                    wiltAmount = wiltStrength,
                    moistness = if (isWilting) 0f else (0.25f + progress * 0.5f),
                )

                // 水滴精灵「小露」随移近进度一步步捧水走向小芽（视觉化“慢慢靠近 = 给小芽送水”）
                val mascotX = cw * (0.86f - progress * 0.16f)
                val mascotY = ch * 0.685f + sin(wave * 4f * PI.toFloat()) * 3f
                drawDropletMascot(
                    center = Offset(mascotX, mascotY),
                    radius = min(cw, ch) * 0.074f,
                    cheer = if (steadySpeed && !isWilting) 0.30f else 0.06f,
                    wave = wave,
                    surprised = if (isWilting || fastSpeed) 0.72f else 0f,
                    holdingDrop = !isWilting,
                )

                if (isWilting) {
                    // 持续模糊 → 小芽缺水萎蔫蒸气与干热微粒
                    drawEvaporationVapor(
                        origin = Offset(sproutC.x, sproutC.y - 34.dp.toPx()),
                        phase = wiltPhase.coerceIn(0.05f, 0.92f),
                    )
                } else {
                    // 随靠近缓缓飘向小芽的晶莹送水微珠流（速度平稳时额外闪耀星光）
                    for (i in 0..3) {
                        val t = (wave + i * 0.25f) % 1f
                        val startX = mascotX - 12.dp.toPx()
                        val startY = mascotY - 14.dp.toPx()
                        val ctrlX = (startX + sproutC.x) * 0.5f
                        val ctrlY = min(startY, sproutC.y) - 34.dp.toPx()
                        val inv = 1f - t
                        val dx = inv * inv * startX + 2f * inv * t * ctrlX + t * t * sproutC.x
                        val dy = inv * inv * startY + 2f * inv * t * ctrlY + t * t * (sproutC.y - 18.dp.toPx())
                        drawGlowingWaterDrop(Offset(dx, dy), (5.2f * (1f - t * 0.25f)).dp.toPx(), alpha = sin(t * PI.toFloat()))
                    }
                    if (fastSpeed) {
                        // 移近过快时的琥珀警示涟漪
                        val rr = (26f + ((wave * 2f) % 1f) * 26f).dp.toPx()
                        drawOval(
                            EyeGamePalette.Sprout.daisyCenter.copy(alpha = 0.55f * (1f - ((wave * 2f) % 1f))),
                            topLeft = Offset(sproutC.x - rr, sproutC.y - rr * 0.24f),
                            size = Size(rr * 2f, rr * 0.48f),
                            style = Stroke(2.dp.toPx()),
                        )
                    }
                }
            }

            // 模糊萎蔫打卡浮标
            if (isWilting) {
                val lift = sin(wiltPhase.coerceIn(0f, 1f) * PI.toFloat()).coerceAtLeast(if (previewWiltPhase != null) 0.9f else 0f)
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = (-132 - lift * 16).dp)
                        .graphicsLayer { alpha = lift }
                        .clip(EyeShapes.chip)
                        .background(EyeGamePalette.Sprout.cardSoilBase.copy(alpha = 0.88f))
                        .border(1.dp, EyeGamePalette.Sprout.blurAmber.copy(alpha = 0.72f), EyeShapes.chip)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    val mark = lastBlurCm?.let { " · ${it}cm" }.orEmpty()
                    EyeText("小芽缺水萎蔫$mark", style = typography.chip, color = EyeGamePalette.Sprout.daisyCenter)
                }
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 顶部深蓝玻璃态距离航迹条（还原图 4）
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(EyeShapes.medium)
                        .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.62f))
                        .border(0.8.dp, EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.22f), EyeShapes.medium)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EyeText("起始 ${startVal.toInt()}cm", style = typography.caption, color = EyeGamePalette.Sprout.cloudWhite)
                        EyeText(
                            if (currentCm > 0f) "当前 ${currentCm.toInt()}cm" else "测距中…",
                            style = typography.chip,
                            color = EyeGamePalette.Sprout.leafHighlight,
                        )
                        Box(
                            Modifier
                                .clip(EyeShapes.chip)
                                .background(EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.18f))
                                .clickable(role = Role.Button) {
                                    style = if (isClean) SproutBackdropStyle.SCENIC else SproutBackdropStyle.CLEAN
                                }
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            EyeText(if (isClean) "切湖景" else "切清爽", style = typography.caption, color = EyeGamePalette.Sprout.cloudWhite)
                        }
                    }
                    // 发光水滴游标轨道
                    Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                        val tw = this.size.width
                        val cy = this.size.height * 0.5f
                        val h = 6.dp.toPx()
                        drawRoundRect(
                            EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.24f),
                            topLeft = Offset(0f, cy - h / 2f),
                            size = Size(tw, h),
                            cornerRadius = CornerRadius(h / 2f),
                        )
                        val fillW = (tw * progress).coerceAtLeast(h)
                        drawRoundRect(
                            Brush.horizontalGradient(listOf(EyeGamePalette.Sprout.dropBlue, EyeGamePalette.Sprout.leafHighlight)),
                            topLeft = Offset(0f, cy - h / 2f),
                            size = Size(fillW, h),
                            cornerRadius = CornerRadius(h / 2f),
                        )
                        drawCircle(EyeGamePalette.Sprout.cloudWhite, 5.5.dp.toPx(), Offset(fillW.coerceAtMost(tw - 5.dp.toPx()), cy))
                        drawCircle(
                            if (fastSpeed) EyeGamePalette.Sprout.daisyCenter else EyeGamePalette.Sprout.badgeStable,
                            3.2.dp.toPx(),
                            Offset(fillW.coerceAtMost(tw - 5.dp.toPx()), cy),
                        )
                    }
                }

                Box(
                    Modifier
                        .clip(EyeShapes.chip)
                        .background(
                            if (isClean) Color.Transparent
                            else EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.44f),
                        )
                        .padding(horizontal = 12.dp, vertical = 3.dp),
                ) {
                    EyeText("第二关 | ${startVal.toInt()}cm 慢慢靠近 · $roundLabel", style = typography.subtitle, color = textColor, textAlign = TextAlign.Center)
                }

                // 中央对焦角框 + 精确物理尺寸 E 字视标
                Box(
                    Modifier
                        .testTag("optotype-surround")
                        .size(maxOf(114.dp, size + 36.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val cw = this.size.width
                        val ch = this.size.height
                        if (!isClean) {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    0f to EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.26f),
                                    0.8f to Color.Transparent,
                                ),
                            )
                        }
                        val pulse = 0.72f + 0.24f * sin(wave * 2f * PI.toFloat())
                        val c = when {
                            isClean -> EyeGamePalette.Sprout.arrowDark.copy(alpha = 0.50f)
                            fastSpeed -> EyeGamePalette.Sprout.daisyCenter.copy(alpha = pulse)
                            else -> EyeGamePalette.Sprout.cloudWhite.copy(alpha = pulse)
                        }
                        val len = 18.dp.toPx()
                        val st = 2.6.dp.toPx()
                        drawLine(c, Offset(0f, 0f), Offset(len, 0f), st, StrokeCap.Round)
                        drawLine(c, Offset(0f, 0f), Offset(0f, len), st, StrokeCap.Round)
                        drawLine(c, Offset(cw, 0f), Offset(cw - len, 0f), st, StrokeCap.Round)
                        drawLine(c, Offset(cw, 0f), Offset(cw, len), st, StrokeCap.Round)
                        drawLine(c, Offset(0f, ch), Offset(len, ch), st, StrokeCap.Round)
                        drawLine(c, Offset(0f, ch), Offset(0f, ch - len), st, StrokeCap.Round)
                        drawLine(c, Offset(cw, ch), Offset(cw - len, ch), st, StrokeCap.Round)
                        drawLine(c, Offset(cw, ch), Offset(cw, ch - len), st, StrokeCap.Round)
                    }
                    if (visible) {
                        TumblingE(
                            direction = 0,
                            size = size,
                            color = if (isClean) EyeGamePalette.Sprout.optotypeInk else EyeGamePalette.Sprout.cloudWhite,
                            modifier = Modifier.testTag("answer-optotype"),
                        )
                    }
                }

                Box(
                    Modifier
                        .clip(EyeShapes.chip)
                        .background(
                            if (isClean) Color.Transparent
                            else EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.42f),
                        )
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    EyeText(
                        "像给小芽送水一样，慢慢把手机靠近脸",
                        style = typography.caption,
                        color = textColor.copy(alpha = 0.96f),
                        textAlign = TextAlign.Center,
                    )
                }

                Spacer(Modifier.height(66.dp))

                EyeText("努力后仍看不清，就停下", style = typography.caption, color = EyeGamePalette.Sprout.cloudWhite)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .graphicsLayer { scaleX = blurScale; scaleY = blurScale }
                        .clip(EyeShapes.chip)
                        .background(
                            Brush.verticalGradient(
                                listOf(EyeGamePalette.Sprout.cloudWhite, EyeGamePalette.Sprout.cardCream),
                            ),
                        )
                        .border(1.5.dp, EyeGamePalette.Sprout.skySunWarm, EyeShapes.chip)
                        .clickable(
                            role = Role.Button,
                            interactionSource = blurInteraction,
                            indication = null,
                        ) {
                            lastBlurCm = currentCm.takeIf { it > 0f }?.toInt()
                            onBlur()
                            if (!reducedMotion) {
                                scope.launch {
                                    wiltAnim.snapTo(0.05f)
                                    wiltAnim.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
                                    wiltAnim.snapTo(0f)
                                }
                            }
                        }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    EyeText("持续模糊，点这里", style = typography.subtitle, color = EyeGamePalette.Sprout.cardSoilBase)
                }
                Row(
                    Modifier
                        .clip(EyeShapes.chip)
                        .background(EyeGamePalette.Sprout.cardSoilBase.copy(alpha = 0.84f))
                        .border(0.8.dp, EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.16f), EyeShapes.chip)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (fastSpeed) EyeGamePalette.Sprout.daisyCenter else EyeGamePalette.Sprout.leafBright),
                    )
                    EyeText(
                        speedText,
                        style = typography.caption,
                        color = if (fastSpeed) EyeGamePalette.Sprout.daisyCenter else EyeGamePalette.Sprout.leafBright,
                    )
                }
            }
        }
        if (canStillClear) {
            EyeButton("仍看得清", EyeButtonRole.SECONDARY, onStillClear, Modifier.fillMaxWidth())
        }
    }
}

/**
 * 老视移近法起跑准备趣味卡（替代纯文本准备区）：
 * 展示湖景起跑标尺（≥45cm 解锁起跑）、遮眼引导与小露热身跃动。
 */
@Composable
internal fun SproutPushUpReadyCard(
    roundText: String,
    cueText: String,
    distanceCm: Float,
    minStartCm: Float,
    coverReady: Boolean,
    modifier: Modifier = Modifier,
) {
    val typography = LocalEyeTypography.current
    val reducedMotion = rememberReducedMotion()
    val infinite = rememberInfiniteTransition(label = "移近准备")
    val wave by if (reducedMotion) remember { mutableStateOf(0.3f) } else {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing), RepeatMode.Restart),
            label = "移近准备波动",
        )
    }
    val distanceOk = distanceCm >= minStartCm
    val ready = coverReady && distanceOk

    Box(
        modifier
            .fillMaxWidth()
            .clip(EyeShapes.hero)
            .border(
                width = if (ready) 1.5.dp else 1.dp,
                color = if (ready) EyeGamePalette.Sprout.badgeStable.copy(alpha = 0.72f) else EyeGamePalette.Sprout.dropLight.copy(alpha = 0.42f),
                shape = EyeShapes.hero,
            ),
    ) {
        Canvas(Modifier.matchParentSize()) {
            drawSproutBackdrop(style = SproutBackdropStyle.SCENIC, wave = wave)
            drawPottedSprout(
                center = Offset(size.width * 0.24f, size.height * 0.90f),
                scale = (min(size.width, size.height) / 215f).coerceIn(0.68f, 1.05f),
                growthStage = 2,
                wilted = false,
                wave = wave,
                bounce = if (ready) 1f + 0.05f * sin(wave * 4f * PI.toFloat()) else 1f,
            )
            drawDropletMascot(
                center = Offset(size.width * 0.80f, size.height * 0.84f + sin(wave * 2f * PI.toFloat()) * 4f),
                radius = min(size.width, size.height) * 0.13f,
                cheer = if (ready) 0.40f else 0.08f,
                wave = wave,
                holdingDrop = true,
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier
                    .clip(EyeShapes.chip)
                    .background(if (ready) EyeGamePalette.Sprout.badgeStable else EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.76f))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EyeText(roundText, style = typography.chip, color = EyeGamePalette.Sprout.cloudWhite)
                if (distanceCm > 0f) {
                    EyeText("· 当前 ${distanceCm.toInt()}cm", style = typography.caption, color = EyeGamePalette.Sprout.skySunWarm)
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(EyeShapes.medium)
                    .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.78f))
                    .border(0.8.dp, EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.22f), EyeShapes.medium)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                EyeText(cueText, style = typography.body, color = EyeGamePalette.Sprout.cloudWhite, textAlign = TextAlign.Center)
                EyeText(
                    if (distanceOk) "起跑距离已达标（≥ ${minStartCm.toInt()}cm），可以开始送水啦"
                    else "先把手机拉远到 ${minStartCm.toInt()}cm 以外解锁起跑",
                    style = typography.caption,
                    color = if (distanceOk) EyeGamePalette.Sprout.leafHighlight else EyeGamePalette.Sprout.daisyCenter,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(56.dp))
        }
    }
}

/** 老视近视力单眼遮盖等待时的湖景趣味提示卡。 */
@Composable
internal fun SproutCoverWaitCard(
    hint: String,
    modifier: Modifier = Modifier,
) {
    val typography = LocalEyeTypography.current
    val reducedMotion = rememberReducedMotion()
    val infinite = rememberInfiniteTransition(label = "遮眼等待")
    val wave by if (reducedMotion) remember { mutableStateOf(0.3f) } else {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(3000, easing = LinearEasing), RepeatMode.Restart),
            label = "遮眼波动",
        )
    }
    Box(
        modifier
            .fillMaxWidth()
            .clip(EyeShapes.large)
            .border(1.dp, EyeGamePalette.Sprout.dropLight.copy(alpha = 0.42f), EyeShapes.large),
    ) {
        Canvas(Modifier.matchParentSize()) {
            drawSproutBackdrop(style = SproutBackdropStyle.SCENIC, wave = wave)
            drawPottedSprout(
                center = Offset(size.width * 0.28f, size.height * 0.88f),
                scale = (min(size.width, size.height) / 200f).coerceIn(0.65f, 0.95f),
                growthStage = 1,
                wilted = false,
                wave = wave,
            )
            drawDropletMascot(
                center = Offset(size.width * 0.74f, size.height * 0.82f + sin(wave * 2f * PI.toFloat()) * 3f),
                radius = min(size.width, size.height) * 0.14f,
                cheer = 0.16f,
                wave = wave,
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(EyeShapes.medium)
                    .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.78f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                EyeText(hint, style = typography.subtitle, color = EyeGamePalette.Sprout.cloudWhite, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(64.dp))
        }
    }
}

/**
 * 干眼/老视自测完成 · 小芽开花 / 缺水动态结果卡（高度还原设计图 5 并升级绽放动画）：
 * - 入场播放 1.1s 花瓣舒展绽放与阳光光晕；
 * - 健康/通关：12 瓣白雏菊微风摇曳 + 暖金小蝴蝶绕花翩飞 + 小露欢呼鼓掌；
 * - 高风险/无效：小芽缺水微垂 + 淡淡蒸气，配暖心护眼提示；
 * - 下方采用立体陶土/深棕底座 + 奶油信纸叠层结果卡片与分享标语。
 */
@Composable
internal fun SproutBloomResultCard(
    testTitle: String,
    report: ResultReport,
    previewBloomPhase: Float? = null,
    modifier: Modifier = Modifier,
) {
    val typography = LocalEyeTypography.current
    val reducedMotion = rememberReducedMotion()
    val wilted = !report.valid || report.level == ScreeningRiskLevel.HIGH
    val bloomed = report.valid && (report.level == ScreeningRiskLevel.LOW || report.level == ScreeningRiskLevel.UNCERTAIN)
    val growthStage = when {
        bloomed -> 4
        wilted -> 1
        else -> 3
    }
    val isPresbyopia = testTitle.contains("老视")
    val growthMessage = when {
        bloomed -> "小芽喝饱水，开出了健康小雏菊！"
        wilted -> if (isPresbyopia) "小芽有点缺水，注意适度用眼并及时验光" else "小芽有点缺水萎蔫，记得多眨眼与及时护眼休息"
        else -> if (isPresbyopia) "小芽正在积蓄水分，平时注意定时远眺放松调节" else "小芽正在积蓄水分，平时注意定时远眺与润眼"
    }

    val bloomAnim = remember(testTitle, report.level) { Animatable(if (reducedMotion) 1f else 0.2f) }
    LaunchedEffect(testTitle, report.level, reducedMotion) {
        if (!reducedMotion) {
            bloomAnim.snapTo(0.2f)
            bloomAnim.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
        } else {
            bloomAnim.snapTo(1f)
        }
    }
    val bloomProgress = previewBloomPhase ?: bloomAnim.value

    val infinite = rememberInfiniteTransition(label = "结果花朵微动")
    val wave by if (reducedMotion) remember { mutableStateOf(0.25f) } else {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(4400, easing = LinearEasing), RepeatMode.Restart),
            label = "结果微风",
        )
    }

    Box(
        modifier
            .fillMaxWidth()
            .clip(EyeShapes.hero)
            .border(1.2.dp, EyeGamePalette.Sprout.skySunWarm.copy(alpha = 0.55f), EyeShapes.hero),
    ) {
        Canvas(
            Modifier
                .matchParentSize()
                .semantics { contentDescription = "$testTitle，$growthMessage" },
        ) {
            drawSproutBackdrop(style = SproutBackdropStyle.SCENIC, wave = wave)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier
                    .clip(EyeShapes.chip)
                    .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.34f))
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                EyeText(testTitle, style = typography.title, color = EyeGamePalette.Sprout.cloudWhite, textAlign = TextAlign.Center)
            }
            Canvas(Modifier.size(width = 216.dp, height = 114.dp)) {
                val centerX = size.width * 0.5f
                val baseY = size.height * 0.94f
                if (bloomed) {
                    // 绽放金色光晕
                    val haloR = 54.dp.toPx() * bloomProgress
                    drawCircle(
                        brush = Brush.radialGradient(
                            0f to EyeGamePalette.Sprout.skySunWarm.copy(alpha = 0.65f * bloomProgress),
                            0.65f to EyeGamePalette.Sprout.daisyCenter.copy(alpha = 0.22f * bloomProgress),
                            1f to Color.Transparent,
                            center = Offset(centerX, baseY - 56.dp.toPx()),
                            radius = haloR.coerceAtLeast(1f),
                        ),
                        radius = haloR.coerceAtLeast(1f),
                        center = Offset(centerX, baseY - 56.dp.toPx()),
                    )
                }
                drawPottedSprout(
                    center = Offset(centerX, baseY),
                    scale = 1.14f,
                    growthStage = growthStage,
                    wilted = wilted,
                    wave = wave,
                    showPot = false,
                    bounce = 0.92f + 0.08f * bloomProgress,
                    wiltAmount = if (wilted) 0.95f else 0f,
                    bloomProgress = bloomProgress,
                )
                // 小露在一旁庆祝或贴心陪伴
                drawDropletMascot(
                    center = Offset(size.width * 0.82f, size.height * 0.74f + sin(wave * 2f * PI.toFloat()) * 3f),
                    radius = 18.dp.toPx(),
                    cheer = if (bloomed) 0.48f else 0.10f,
                    wave = wave,
                    surprised = if (wilted) 0.45f else 0f,
                )
                if (bloomed && bloomProgress > 0.65f) {
                    // 绕花翩飞的暖金小蝴蝶（∞ 轨迹）
                    val t = wave * 2f * PI.toFloat()
                    val bx = centerX - 38.dp.toPx() + sin(t) * 26.dp.toPx()
                    val by = baseY - 76.dp.toPx() + sin(t * 2f) * 10.dp.toPx()
                    drawMiniButterfly(Offset(bx, by), radius = 8.dp.toPx(), flap = sin(wave * 16f * PI.toFloat()))
                    drawFourPointStar(
                        Offset(centerX + 34.dp.toPx(), baseY - 82.dp.toPx()),
                        radius = (5.5f + 2f * sin(wave * 4f * PI.toFloat())).dp.toPx(),
                        color = EyeGamePalette.Sprout.skySunWarm,
                    )
                } else if (wilted) {
                    drawEvaporationVapor(
                        origin = Offset(centerX, baseY - 46.dp.toPx()),
                        phase = (wave * 0.7f + 0.15f) % 0.9f,
                    )
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(EyeShapes.large)
                    .background(
                        Brush.verticalGradient(
                            listOf(EyeGamePalette.Sprout.soilDark, EyeGamePalette.Sprout.cardSoilBase),
                        ),
                    )
                    .border(1.dp, EyeGamePalette.Sprout.potHighlight.copy(alpha = 0.35f), EyeShapes.large),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, top = 10.dp)
                        .clip(EyeShapes.medium)
                        .background(EyeGamePalette.Sprout.cardCream)
                        .border(0.8.dp, EyeGamePalette.Sprout.potHighlight.copy(alpha = 0.32f), EyeShapes.medium)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EyeText(
                        "${report.badge} · ${report.title}",
                        style = typography.subtitle,
                        color = EyeGamePalette.Sprout.cardSoilBase,
                        textAlign = TextAlign.Center,
                    )
                    EyeText(
                        growthMessage,
                        style = typography.bodySecondary,
                        color = EyeGamePalette.Sprout.soilDark,
                        textAlign = TextAlign.Center,
                    )
                }
                EyeText(
                    "我完成了${testTitle.removeSuffix("完成")}，你也来试试？",
                    style = typography.caption,
                    color = EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.94f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                )
            }
        }
    }
}

// ============================================================================
// 高保真治愈系自然风景 + 立体花盆小芽 + 水滴精灵「小露」矢量绘制引擎
// ============================================================================

internal fun DrawScope.drawSproutBackdrop(
    style: SproutBackdropStyle,
    wave: Float,
    zoom: Float = 0f,
) {
    val w = size.width
    val h = size.height
    if (style == SproutBackdropStyle.CLEAN) {
        // 图 6 清爽高对比晴空风：上方 67% 极净淡蓝晴空 + 柔和山雾 + 静谧碧湖与山影
        drawRect(
            brush = Brush.verticalGradient(
                0f to EyeGamePalette.Sprout.skyCleanTop,
                0.42f to EyeGamePalette.Sprout.skyCleanMid,
                0.66f to EyeGamePalette.Sprout.skyCleanGlow,
                1f to EyeGamePalette.Sprout.lakeTop,
            ),
        )
        val horizon = h * 0.72f
        val farHill = Path().apply {
            moveTo(0f, horizon)
            quadraticTo(w * 0.16f, horizon - h * 0.085f, w * 0.34f, horizon - h * 0.01f)
            quadraticTo(w * 0.56f, horizon - h * 0.035f, w * 0.78f, horizon - h * 0.095f)
            quadraticTo(w * 0.92f, horizon - h * 0.06f, w, horizon - h * 0.02f)
            lineTo(w, horizon)
            close()
        }
        drawPath(
            farHill,
            brush = Brush.verticalGradient(
                0f to EyeGamePalette.Sprout.mountainFar.copy(alpha = 0.42f),
                1f to EyeGamePalette.Sprout.mountainMist.copy(alpha = 0.26f),
                startY = horizon - h * 0.10f,
                endY = horizon,
            ),
        )
        drawRect(
            brush = Brush.verticalGradient(
                0f to EyeGamePalette.Sprout.mountainMist.copy(alpha = 0.62f),
                0.18f to EyeGamePalette.Sprout.lakeTop.copy(alpha = 0.74f),
                1f to EyeGamePalette.Sprout.lakeDeep.copy(alpha = 0.90f),
                startY = horizon,
                endY = h,
            ),
            topLeft = Offset(0f, horizon),
            size = Size(w, h - horizon),
        )
        for (i in 0..3) {
            val ry = horizon + (h - horizon) * (0.20f + i * 0.21f)
            val rx = w * (0.5f + sin((wave + i * 0.27f) * 2f * PI.toFloat()) * 0.032f)
            drawLine(
                EyeGamePalette.Sprout.lakeRipple.copy(alpha = 0.52f - i * 0.10f),
                Offset(rx - w * (0.28f - i * 0.045f), ry),
                Offset(rx + w * (0.28f - i * 0.045f), ry),
                strokeWidth = 2f,
                cap = StrokeCap.Round,
            )
        }
        return
    }

    // 完整治愈系阳光湖景鲜花草地风（深度还原设计图 1–5 光影质感）
    drawRect(
        brush = Brush.verticalGradient(
            0f to EyeGamePalette.Sprout.skySceneTop,
            0.34f to EyeGamePalette.Sprout.skySceneMid,
            0.55f to EyeGamePalette.Sprout.skyHorizonMist,
            1f to EyeGamePalette.Sprout.lakeTop,
        ),
    )

    // 左上角暖阳光晕 + 3 道柔和丁达尔斜射光束
    val sunCenter = Offset(w * 0.14f, h * 0.07f)
    drawCircle(
        brush = Brush.radialGradient(
            0f to EyeGamePalette.Sprout.skySunWarm.copy(alpha = 0.68f),
            0.36f to EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.26f),
            1f to Color.Transparent,
            center = sunCenter,
            radius = min(w, h) * 0.62f,
        ),
        radius = min(w, h) * 0.62f,
        center = sunCenter,
    )
    val beamPulse = 0.08f + 0.04f * sin(wave * 2f * PI.toFloat())
    for (b in 0..2) {
        val bx = w * (0.12f + b * 0.14f)
        val ray = Path().apply {
            moveTo(sunCenter.x, sunCenter.y)
            lineTo(bx + w * 0.16f, h * 0.68f)
            lineTo(bx + w * 0.28f, h * 0.68f)
            close()
        }
        drawPath(
            ray,
            brush = Brush.verticalGradient(
                0f to EyeGamePalette.Sprout.skySunWarm.copy(alpha = beamPulse * 1.4f),
                1f to Color.Transparent,
                startY = 0f,
                endY = h * 0.68f,
            ),
        )
    }

    // 3 朵带立体云底投影的缓慢漂浮云朵（避开顶部标题区，柔和通透）
    val drift = sin(wave * 2f * PI.toFloat()) * w * 0.028f
    drawLayeredCloud(Offset(w * 0.14f + drift, h * 0.30f), min(w, h) * 0.076f)
    drawLayeredCloud(Offset(w * 0.86f - drift * 0.8f, h * 0.28f), min(w, h) * 0.070f)
    drawLayeredCloud(Offset(w * 0.64f + drift * 0.5f, h * 0.35f), min(w, h) * 0.044f)

    // 层峦远山 + 向阳受光翠岭 + 山谷薄雾
    val horizon = h * (0.55f + zoom * 0.20f)
    val farMountain = Path().apply {
        moveTo(0f, horizon)
        lineTo(0f, horizon - h * 0.12f)
        quadraticTo(w * 0.22f, horizon - h * 0.27f, w * 0.45f, horizon - h * 0.06f)
        quadraticTo(w * 0.72f, horizon - h * 0.28f, w, horizon - h * 0.10f)
        lineTo(w, horizon)
        close()
    }
    drawPath(
        farMountain,
        brush = Brush.verticalGradient(
            0f to EyeGamePalette.Sprout.mountainFar.copy(alpha = 0.88f),
            1f to EyeGamePalette.Sprout.mountainMist.copy(alpha = 0.76f),
            startY = horizon - h * 0.28f,
            endY = horizon,
        ),
    )

    // 左/右近景翠绿山峰（带向阳受光斜坡层次）
    val nearLeft = Path().apply {
        moveTo(0f, horizon)
        quadraticTo(w * 0.16f, horizon - h * 0.165f, w * 0.37f, horizon)
        close()
    }
    drawPath(
        nearLeft,
        brush = Brush.horizontalGradient(
            0f to EyeGamePalette.Sprout.mountainLit.copy(alpha = 0.92f),
            1f to EyeGamePalette.Sprout.mountainNear.copy(alpha = 0.92f),
            startX = 0f,
            endX = w * 0.37f,
        ),
    )
    val nearRight = Path().apply {
        moveTo(w * 0.61f, horizon)
        quadraticTo(w * 0.84f, horizon - h * 0.185f, w, horizon - h * 0.05f)
        lineTo(w, horizon)
        close()
    }
    drawPath(
        nearRight,
        brush = Brush.horizontalGradient(
            0f to EyeGamePalette.Sprout.mountainLit.copy(alpha = 0.86f),
            0.55f to EyeGamePalette.Sprout.mountainNear.copy(alpha = 0.94f),
            1f to EyeGamePalette.Sprout.mountainNear,
            startX = w * 0.61f,
            endX = w,
        ),
    )

    // 碧波湖面 + 山影倒映 + 暖白闪烁波光鳞片
    val grassTop = h * (0.705f + zoom * 0.15f)
    drawRect(
        brush = Brush.verticalGradient(
            0f to EyeGamePalette.Sprout.lakeTop,
            0.48f to EyeGamePalette.Sprout.lakeDeep.copy(alpha = 0.92f),
            1f to EyeGamePalette.Sprout.lakeDeep,
            startY = horizon,
            endY = grassTop,
        ),
        topLeft = Offset(0f, horizon),
        size = Size(w, (grassTop - horizon).coerceAtLeast(1f)),
    )
    // 左右柔和山影倒映
    drawOval(
        EyeGamePalette.Sprout.mountainNear.copy(alpha = 0.22f),
        topLeft = Offset(-w * 0.04f, horizon),
        size = Size(w * 0.42f, (grassTop - horizon) * 0.72f),
    )
    drawOval(
        EyeGamePalette.Sprout.mountainNear.copy(alpha = 0.22f),
        topLeft = Offset(w * 0.60f, horizon),
        size = Size(w * 0.44f, (grassTop - horizon) * 0.76f),
    )
    // 闪烁阳光波光
    for (r in 0..4) {
        val shimmer = sin((wave + r * 0.22f) * 2f * PI.toFloat()) * w * 0.028f
        val ry = horizon + (grassTop - horizon) * (0.18f + r * 0.18f)
        val half = w * (0.20f - r * 0.026f)
        val glintAlpha = 0.34f + 0.22f * abs(sin((wave * 2f + r * 0.35f) * PI.toFloat()))
        drawLine(
            (if (r % 2 == 0) EyeGamePalette.Sprout.lakeSunGlint else EyeGamePalette.Sprout.lakeRipple).copy(alpha = glintAlpha),
            Offset(w * 0.48f - half + shimmer, ry),
            Offset(w * 0.48f + half + shimmer, ry),
            strokeWidth = (2.4f - r * 0.22f),
            cap = StrokeCap.Round,
        )
    }

    // 立体阳光青苔草坪
    val meadow = Path().apply {
        moveTo(0f, h)
        lineTo(0f, grassTop)
        quadraticTo(w * 0.50f, grassTop - h * 0.075f, w, grassTop)
        lineTo(w, h)
        close()
    }
    drawPath(
        meadow,
        brush = Brush.verticalGradient(
            0f to EyeGamePalette.Sprout.mossHighlight,
            0.22f to EyeGamePalette.Sprout.grassLight,
            0.68f to EyeGamePalette.Sprout.grassDeep,
            1f to EyeGamePalette.Sprout.grassDeep,
            startY = grassTop - h * 0.06f,
            endY = h,
        ),
    )
    // 坡缘微亮受光草际弧线
    val rim = Path().apply {
        moveTo(0f, grassTop)
        quadraticTo(w * 0.50f, grassTop - h * 0.075f, w, grassTop)
    }
    drawPath(rim, EyeGamePalette.Sprout.leafHighlight.copy(alpha = 0.55f), style = Stroke(width = 2.4f, cap = StrokeCap.Round))

    // 左侧天然鹅卵石（带顶光面）
    val rockTopLeft = Offset(w * 0.07f, grassTop + h * 0.015f)
    val rockSize = Size(w * 0.13f, h * 0.050f)
    drawOval(EyeGamePalette.Sprout.soilDark.copy(alpha = 0.28f), topLeft = Offset(rockTopLeft.x + 2f, rockTopLeft.y + 4f), size = rockSize)
    drawOval(
        brush = Brush.verticalGradient(
            listOf(EyeGamePalette.Sprout.mountainMist, EyeGamePalette.Sprout.mountainFar),
            startY = rockTopLeft.y,
            endY = rockTopLeft.y + rockSize.height,
        ),
        topLeft = rockTopLeft,
        size = rockSize,
    )

    // 草坪五瓣小白野花点缀
    val flowerSpots = listOf(
        Offset(w * 0.13f, h * 0.85f) to 1.0f,
        Offset(w * 0.23f, h * 0.91f) to 0.85f,
        Offset(w * 0.65f, h * 0.90f) to 0.95f,
        Offset(w * 0.88f, h * 0.84f) to 1.05f,
        Offset(w * 0.78f, h * 0.93f) to 0.75f,
    )
    flowerSpots.forEach { (pt, sc) ->
        for (p in 0..4) {
            val a = p * (2f * PI.toFloat() / 5f)
            drawCircle(
                EyeGamePalette.Sprout.daisyPetal.copy(alpha = 0.92f),
                radius = 2.6f * sc,
                center = Offset(pt.x + cos(a) * 3.1f * sc, pt.y + sin(a) * 3.1f * sc),
            )
        }
        drawCircle(EyeGamePalette.Sprout.daisyCenter, 2.0f * sc, pt)
    }

    // 4 颗在阳光中轻缓漂浮的花粉微光粒子
    for (g in 0..3) {
        val phase = (wave + g * 0.25f) % 1f
        val gx = w * (0.18f + g * 0.21f) + sin(phase * 2f * PI.toFloat()) * 10f
        val gy = h * (0.64f - phase * 0.22f)
        val ga = sin(phase * PI.toFloat()) * 0.65f
        drawCircle(EyeGamePalette.Sprout.skySunWarm.copy(alpha = ga), radius = 2.4f, center = Offset(gx, gy))
    }
}

private fun DrawScope.drawLayeredCloud(center: Offset, r: Float) {
    // 云底淡青柔影
    val shadowC = EyeGamePalette.Sprout.cloudShadow.copy(alpha = 0.36f)
    drawCircle(shadowC, r * 0.74f, Offset(center.x - r * 0.64f, center.y + r * 0.20f))
    drawCircle(shadowC, r * 0.96f, Offset(center.x, center.y + r * 0.14f))
    drawCircle(shadowC, r * 0.70f, Offset(center.x + r * 0.68f, center.y + r * 0.22f))
    // 云顶洁白蓬松高光
    val whiteC = EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.58f)
    drawCircle(whiteC, r * 0.72f, Offset(center.x - r * 0.66f, center.y + r * 0.08f))
    drawCircle(whiteC, r, Offset(center.x - r * 0.05f, center.y - r * 0.04f))
    drawCircle(whiteC, r * 0.68f, Offset(center.x + r * 0.68f, center.y + r * 0.10f))
    drawCircle(EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.36f), r * 0.56f, Offset(center.x - r * 0.18f, center.y - r * 0.24f))
}

internal fun DrawScope.drawLakeIslandSprout(
    center: Offset,
    scale: Float,
    growthStage: Int,
    wilted: Boolean,
    wave: Float,
    bounce: Float = 1f,
    wiltAmount: Float = if (wilted) 1f else 0f,
    moistness: Float = 0f,
    bloomProgress: Float = 1f,
) {
    val s = scale
    // 双层柔和湖面涟漪
    for (i in 0..1) {
        val rw = (48f + i * 24f + sin(wave * 2f * PI.toFloat()) * 3.5f) * s
        val rh = (12.5f + i * 5.5f) * s
        drawOval(
            EyeGamePalette.Sprout.lakeRipple.copy(alpha = 0.60f - i * 0.22f),
            topLeft = Offset(center.x - rw * 0.5f, center.y - rh * 0.5f + 4f * s),
            size = Size(rw, rh),
            style = Stroke(2f),
        )
    }
    // 苔藓土丘底座（带湿润色泽变化）
    val soilColor = lerp(EyeGamePalette.Sprout.soilDark, EyeGamePalette.Sprout.soilMoist, moistness.coerceIn(0f, 1f))
    drawOval(
        soilColor,
        topLeft = Offset(center.x - 24f * s, center.y - 6.5f * s),
        size = Size(48f * s, 15f * s),
    )
    drawOval(
        EyeGamePalette.Sprout.mossHighlight.copy(alpha = 0.35f * (1f - wiltAmount * 0.6f)),
        topLeft = Offset(center.x - 16f * s, center.y - 5.5f * s),
        size = Size(32f * s, 7f * s),
    )
    drawSproutPlant(
        base = Offset(center.x, center.y - 2f * s),
        s = s * bounce,
        growthStage = growthStage,
        wilted = wilted,
        wave = wave,
        wiltAmount = wiltAmount,
        bloomProgress = bloomProgress,
    )
}

internal fun DrawScope.drawPottedSprout(
    center: Offset,
    scale: Float,
    growthStage: Int,
    wilted: Boolean,
    wave: Float,
    showPot: Boolean = true,
    bounce: Float = 1f,
    wiltAmount: Float = if (wilted) 1f else 0f,
    moistness: Float = 0f,
    bloomProgress: Float = 1f,
) {
    val s = scale
    val soilColor = lerp(EyeGamePalette.Sprout.soilDark, EyeGamePalette.Sprout.soilMoist, moistness.coerceIn(0f, 1f))
    if (showPot) {
        // 草地上的柔和接触投影
        drawOval(
            EyeGamePalette.Sprout.soilDark.copy(alpha = 0.32f),
            topLeft = Offset(center.x - 28f * s, center.y - 5f * s),
            size = Size(56f * s, 12f * s),
        )
        val potW = 50f * s
        val potH = 38f * s
        val potTop = center.y - potH
        val body = Path().apply {
            moveTo(center.x - potW * 0.44f, potTop + 6f * s)
            lineTo(center.x + potW * 0.44f, potTop + 6f * s)
            lineTo(center.x + potW * 0.33f, center.y)
            lineTo(center.x - potW * 0.33f, center.y)
            close()
        }
        drawPath(
            body,
            brush = Brush.horizontalGradient(
                0f to EyeGamePalette.Sprout.potHighlight,
                0.28f to EyeGamePalette.Sprout.potRim,
                0.65f to EyeGamePalette.Sprout.potBody,
                1f to EyeGamePalette.Sprout.soilDark,
                startX = center.x - potW * 0.44f,
                endX = center.x + potW * 0.44f,
            ),
        )
        // 盆沿下方细投影
        drawLine(
            EyeGamePalette.Sprout.soilDark.copy(alpha = 0.36f),
            Offset(center.x - potW * 0.43f, potTop + 11.5f * s),
            Offset(center.x + potW * 0.43f, potTop + 11.5f * s),
            strokeWidth = 2.6f * s,
        )
        // 立体陶土盆沿
        drawRoundRect(
            brush = Brush.horizontalGradient(
                0f to EyeGamePalette.Sprout.potHighlight,
                0.35f to EyeGamePalette.Sprout.potRim,
                0.70f to EyeGamePalette.Sprout.potBody,
                1f to EyeGamePalette.Sprout.soilDark,
                startX = center.x - potW * 0.53f,
                endX = center.x + potW * 0.53f,
            ),
            topLeft = Offset(center.x - potW * 0.53f, potTop),
            size = Size(potW * 1.06f, 11f * s),
            cornerRadius = CornerRadius(4.8f * s),
        )
        // 左侧暖反光细线
        drawLine(
            EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.36f),
            Offset(center.x - potW * 0.32f, potTop + 14f * s),
            Offset(center.x - potW * 0.26f, center.y - 5f * s),
            strokeWidth = 2.4f * s,
            cap = StrokeCap.Round,
        )
        // 盆土表面与细土颗粒
        drawOval(
            soilColor,
            topLeft = Offset(center.x - potW * 0.43f, potTop - 3.2f * s),
            size = Size(potW * 0.86f, 9f * s),
        )
        drawCircle(EyeGamePalette.Sprout.potRim.copy(alpha = 0.38f), 1.6f * s, Offset(center.x - 10f * s, potTop + 1.2f * s))
        drawCircle(EyeGamePalette.Sprout.potRim.copy(alpha = 0.32f), 1.3f * s, Offset(center.x + 8f * s, potTop + 1.8f * s))
        if (moistness > 0.25f) {
            drawOval(
                EyeGamePalette.Sprout.dropLight.copy(alpha = moistness * 0.32f),
                topLeft = Offset(center.x - potW * 0.30f, potTop - 1.5f * s),
                size = Size(potW * 0.60f, 5f * s),
            )
        }
        drawSproutPlant(
            base = Offset(center.x, potTop),
            s = s * bounce,
            growthStage = growthStage,
            wilted = wilted,
            wave = wave,
            wiltAmount = wiltAmount,
            bloomProgress = bloomProgress,
        )
    } else {
        drawOval(
            soilColor,
            topLeft = Offset(center.x - 28f * s, center.y - 8f * s),
            size = Size(56f * s, 15f * s),
        )
        drawSproutPlant(
            base = Offset(center.x, center.y - 4f * s),
            s = s * bounce,
            growthStage = growthStage,
            wilted = wilted,
            wave = wave,
            wiltAmount = wiltAmount,
            bloomProgress = bloomProgress,
        )
    }
}

private fun DrawScope.drawSproutPlant(
    base: Offset,
    s: Float,
    growthStage: Int,
    wilted: Boolean,
    wave: Float,
    wiltAmount: Float = if (wilted) 1f else 0f,
    bloomProgress: Float = 1f,
) {
    val wAmt = wiltAmount.coerceIn(0f, 1f)
    val sway = sin(wave * 2f * PI.toFloat()) * (2.6f * (1f - wAmt * 0.5f)) * s
    val stemH = (24f + growthStage * 7.8f) * s * (1f - 0.22f * wAmt)
    val bend = sway + 12.5f * wAmt * s
    val top = Offset(base.x + bend, base.y - stemH)

    val leafLight = lerp(EyeGamePalette.Sprout.leafHighlight, EyeGamePalette.Sprout.leafWilt, wAmt)
    val leafPrimary = lerp(EyeGamePalette.Sprout.leafBright, EyeGamePalette.Sprout.leafWilt, wAmt)
    val leafSecondary = lerp(EyeGamePalette.Sprout.leafMid, EyeGamePalette.Sprout.leafWiltDeep, wAmt)

    val stem = Path().apply {
        moveTo(base.x, base.y)
        quadraticTo(base.x + bend * 0.32f, base.y - stemH * 0.52f, top.x, top.y)
    }
    drawPath(stem, leafSecondary, style = Stroke(width = 4.6f * s, cap = StrokeCap.Round))
    // 茎干左侧高光丝线
    drawPath(stem, leafLight.copy(alpha = 0.50f), style = Stroke(width = 1.6f * s, cap = StrokeCap.Round))

    val leafLen = (17.5f + growthStage * 2.4f) * s
    val droop = (-9.0f + 19.5f * wAmt) * s
    drawGlossyLeaf(Offset(top.x, top.y + 4f * s), -leafLen, droop, 10.2f * s, leafLight, leafPrimary, leafSecondary, showDew = wAmt < 0.25f)
    drawGlossyLeaf(Offset(top.x, top.y + 4f * s), leafLen, droop, 10.2f * s, leafPrimary, leafSecondary, leafLight, showDew = false)

    if (growthStage >= 2) {
        val mid = Offset(base.x + bend * 0.45f, base.y - stemH * 0.46f)
        drawGlossyLeaf(mid, -leafLen * 0.86f, droop * 0.65f, 8.2f * s, leafPrimary, leafSecondary, leafLight, showDew = false)
        drawGlossyLeaf(mid, leafLen * 0.86f, droop * 0.65f, 8.2f * s, leafLight, leafPrimary, leafSecondary, showDew = wAmt < 0.25f)
    }

    if (growthStage == 3 && wAmt < 0.4f) {
        // 饱满花苞（绿萼 + 奶白尖瓣）
        val budC = Offset(top.x, top.y - 5.5f * s)
        drawCircle(EyeGamePalette.Sprout.leafMid, 6.2f * s, Offset(budC.x, budC.y + 2.5f * s))
        drawCircle(EyeGamePalette.Sprout.daisyCenter, 6.6f * s * bloomProgress, budC)
        drawCircle(EyeGamePalette.Sprout.daisyPetal, 4.2f * s * bloomProgress, Offset(budC.x, budC.y - 3.6f * s))
    } else if (growthStage >= 4 && wAmt < 0.4f) {
        val bp = bloomProgress.coerceIn(0.25f, 1f)
        val flowerC = Offset(top.x, top.y - 11f * s)
        val petalCount = 12
        val petalW = 6.2f * s * bp
        val petalH = 14.2f * s * bp
        val petalDist = 11.5f * s * bp
        // 12 片修长鹅卵形柔白雏菊花瓣（带底层淡青柔影）
        for (i in 0 until petalCount) {
            val deg = i * (360f / petalCount) + (1f - bp) * 24f
            rotate(degrees = deg, pivot = flowerC) {
                drawOval(
                    EyeGamePalette.Sprout.skyHorizonMist.copy(alpha = 0.68f),
                    topLeft = Offset(flowerC.x - petalW * 0.52f, flowerC.y - petalDist - petalH * 0.46f + 1.2f * s),
                    size = Size(petalW * 1.04f, petalH),
                )
                drawOval(
                    brush = Brush.verticalGradient(
                        listOf(EyeGamePalette.Sprout.daisyPetal, EyeGamePalette.Sprout.cardCream),
                        startY = flowerC.y - petalDist - petalH * 0.5f,
                        endY = flowerC.y,
                    ),
                    topLeft = Offset(flowerC.x - petalW * 0.5f, flowerC.y - petalDist - petalH * 0.5f),
                    size = Size(petalW, petalH),
                )
            }
        }
        drawCircle(
            brush = Brush.radialGradient(
                0f to EyeGamePalette.Sprout.skySunWarm,
                0.48f to EyeGamePalette.Sprout.daisyCenter,
                1f to EyeGamePalette.Sprout.comboGold,
                center = Offset(flowerC.x - 2f * s, flowerC.y - 2f * s),
                radius = 9.2f * s * bp,
            ),
            radius = 8.4f * s * bp,
            center = flowerC,
        )
        drawCircle(EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.70f), 2.6f * s * bp, Offset(flowerC.x - 2.4f * s, flowerC.y - 2.6f * s))
    }
}

private fun DrawScope.drawGlossyLeaf(
    anchor: Offset,
    dx: Float,
    dy: Float,
    width: Float,
    topColor: Color,
    midColor: Color,
    vein: Color,
    showDew: Boolean = false,
) {
    val tip = Offset(anchor.x + dx, anchor.y + dy)
    val leaf = Path().apply {
        moveTo(anchor.x, anchor.y)
        quadraticTo(anchor.x + dx * 0.5f, anchor.y + dy - width, tip.x, tip.y)
        quadraticTo(anchor.x + dx * 0.5f, anchor.y + width * 0.64f, anchor.x, anchor.y)
        close()
    }
    drawPath(
        leaf,
        brush = Brush.linearGradient(
            listOf(midColor, topColor),
            start = anchor,
            end = tip,
        ),
    )
    // 主叶脉
    drawLine(
        vein.copy(alpha = 0.46f),
        anchor,
        Offset(anchor.x + dx * 0.76f, anchor.y + dy * 0.76f),
        strokeWidth = 1.6f,
        cap = StrokeCap.Round,
    )
    // 叶片上缘透光高光点/小露珠
    if (showDew) {
        val dewPos = Offset(anchor.x + dx * 0.58f, anchor.y + dy * 0.52f - width * 0.16f)
        drawCircle(EyeGamePalette.Sprout.dropLight.copy(alpha = 0.92f), radius = (width * 0.20f).coerceIn(1.8f, 3.6f), center = dewPos)
        drawCircle(EyeGamePalette.Sprout.cloudWhite, radius = (width * 0.08f).coerceIn(0.8f, 1.6f), center = Offset(dewPos.x - 0.8f, dewPos.y - 0.8f))
    }
}

/** 立体晶莹水滴精灵「小露」（支持眨眼、开心弯月笑眼、惊讶圆嘴与托举水滴）。 */
internal fun DrawScope.drawDropletMascot(
    center: Offset,
    radius: Float,
    cheer: Float = 0f,
    wave: Float = 0f,
    surprised: Float = 0f,
    holdingDrop: Boolean = false,
) {
    // 地面柔影
    drawOval(
        EyeGamePalette.Sprout.soilDark.copy(alpha = 0.25f * (1f - cheer * 0.38f)),
        topLeft = Offset(center.x - radius * 0.74f, center.y + radius * 0.92f),
        size = Size(radius * 1.48f, radius * 0.34f),
    )
    rotate(degrees = -cheer * 16f + surprised * 6f, pivot = center) {
        val waveHand = sin(wave * 4f * PI.toFloat()) * radius * 0.08f
        // 小手与小脚
        val leftHand = Offset(center.x - radius * 0.86f, center.y + radius * 0.32f - cheer * radius * 0.40f + waveHand)
        val rightHand = Offset(center.x + radius * 0.86f, center.y + radius * 0.32f - cheer * radius * 0.20f - waveHand)
        drawCircle(EyeGamePalette.Sprout.dropDeep, radius * 0.20f, leftHand)
        drawCircle(EyeGamePalette.Sprout.dropDeep, radius * 0.20f, rightHand)
        drawOval(
            EyeGamePalette.Sprout.dropDeep,
            topLeft = Offset(center.x - radius * 0.46f, center.y + radius * 0.80f),
            size = Size(radius * 0.34f, radius * 0.24f),
        )
        drawOval(
            EyeGamePalette.Sprout.dropDeep,
            topLeft = Offset(center.x + radius * 0.12f, center.y + radius * 0.80f),
            size = Size(radius * 0.34f, radius * 0.24f),
        )
        drawGlowingWaterDrop(center, radius)

        // 洁白圆润小脸蛋 + 粉色腮红
        drawOval(
            EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.96f),
            topLeft = Offset(center.x - radius * 0.58f, center.y - radius * 0.06f),
            size = Size(radius * 1.16f, radius * 0.82f),
        )
        drawCircle(EyeGamePalette.Theater.dryCoral.copy(alpha = 0.42f), radius * 0.13f, Offset(center.x - radius * 0.36f, center.y + radius * 0.38f))
        drawCircle(EyeGamePalette.Theater.dryCoral.copy(alpha = 0.42f), radius * 0.13f, Offset(center.x + radius * 0.36f, center.y + radius * 0.38f))

        // 表情状态机：开心弯月笑眼 / 自然眨眼 / 惊讶圆眼
        val isBlinking = cheer <= 0.15f && surprised <= 0.15f && (wave in 0.84f..0.90f)
        if (cheer > 0.25f) {
            // 开心弯月笑眼 ^ ^
            for (sx in listOf(-0.22f, 0.22f)) {
                val eyeArc = Path().apply {
                    moveTo(center.x + radius * (sx - 0.11f), center.y + radius * 0.28f)
                    quadraticTo(center.x + radius * sx, center.y + radius * 0.13f, center.x + radius * (sx + 0.11f), center.y + radius * 0.28f)
                }
                drawPath(eyeArc, EyeGamePalette.Sprout.arrowDark, style = Stroke(radius * 0.085f, cap = StrokeCap.Round))
            }
        } else if (isBlinking) {
            for (sx in listOf(-0.22f, 0.22f)) {
                drawLine(
                    EyeGamePalette.Sprout.arrowDark,
                    Offset(center.x + radius * (sx - 0.10f), center.y + radius * 0.26f),
                    Offset(center.x + radius * (sx + 0.10f), center.y + radius * 0.26f),
                    strokeWidth = radius * 0.08f,
                    cap = StrokeCap.Round,
                )
            }
        } else {
            val eyeScale = if (surprised > 0.25f) 1.16f else 1f
            drawCircle(EyeGamePalette.Sprout.arrowDark, radius * 0.11f * eyeScale, Offset(center.x - radius * 0.22f, center.y + radius * 0.25f))
            drawCircle(EyeGamePalette.Sprout.arrowDark, radius * 0.11f * eyeScale, Offset(center.x + radius * 0.22f, center.y + radius * 0.25f))
            drawCircle(EyeGamePalette.Sprout.cloudWhite, radius * 0.042f, Offset(center.x - radius * 0.25f, center.y + radius * 0.21f))
            drawCircle(EyeGamePalette.Sprout.cloudWhite, radius * 0.042f, Offset(center.x + radius * 0.19f, center.y + radius * 0.21f))
        }

        if (surprised > 0.25f) {
            // 惊讶小圆嘴 o + 脸颊小水汽珠
            drawCircle(
                EyeGamePalette.Sprout.arrowDark,
                radius = radius * 0.095f,
                center = Offset(center.x, center.y + radius * 0.49f),
                style = Stroke(radius * 0.07f),
            )
            drawGlowingWaterDrop(Offset(center.x + radius * 0.62f, center.y - radius * 0.34f), radius * 0.22f)
        } else {
            val smile = Path().apply {
                moveTo(center.x - radius * 0.16f, center.y + radius * 0.42f)
                quadraticTo(center.x, center.y + radius * (0.58f + cheer * 0.12f), center.x + radius * 0.16f, center.y + radius * 0.42f)
            }
            drawPath(smile, EyeGamePalette.Sprout.arrowDark, style = Stroke(radius * 0.085f, cap = StrokeCap.Round))
        }

        // 送水模式：小露左手捧着一颗发光小水滴
        if (holdingDrop) {
            drawGlowingWaterDrop(Offset(leftHand.x - radius * 0.12f, leftHand.y - radius * 0.28f), radius * 0.36f)
        }
    }
}

internal fun DrawScope.drawGlowingWaterDrop(center: Offset, radius: Float, alpha: Float = 1f) {
    if (alpha <= 0.01f || radius <= 0.4f) return
    val drop = Path().apply {
        moveTo(center.x, center.y - radius * 1.25f)
        cubicTo(
            center.x + radius * 0.48f, center.y - radius * 0.42f,
            center.x + radius * 0.96f, center.y + radius * 0.18f,
            center.x + radius * 0.90f, center.y + radius * 0.56f,
        )
        cubicTo(
            center.x + radius * 0.85f, center.y + radius * 1.05f,
            center.x - radius * 0.85f, center.y + radius * 1.05f,
            center.x - radius * 0.90f, center.y + radius * 0.56f,
        )
        cubicTo(
            center.x - radius * 0.96f, center.y + radius * 0.18f,
            center.x - radius * 0.48f, center.y - radius * 0.42f,
            center.x, center.y - radius * 1.25f,
        )
        close()
    }
    drawPath(
        drop,
        brush = Brush.verticalGradient(
            0f to EyeGamePalette.Sprout.dropLight.copy(alpha = alpha),
            0.48f to EyeGamePalette.Sprout.dropBlue.copy(alpha = alpha),
            1f to EyeGamePalette.Sprout.dropDeep.copy(alpha = alpha),
            startY = center.y - radius * 1.2f,
            endY = center.y + radius,
        ),
    )
    // 顶部水滴透光月牙高光 + 底部柔折射光斑
    drawCircle(
        EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.86f * alpha),
        radius = radius * 0.19f,
        center = Offset(center.x - radius * 0.28f, center.y + radius * 0.18f),
    )
    drawOval(
        EyeGamePalette.Sprout.dropLight.copy(alpha = 0.42f * alpha),
        topLeft = Offset(center.x - radius * 0.34f, center.y + radius * 0.62f),
        size = Size(radius * 0.68f, radius * 0.20f),
    )
}

private fun DrawScope.drawEvaporationVapor(origin: Offset, phase: Float) {
    val alpha = (1f - phase).coerceIn(0f, 1f)
    if (phase < 0.45f) {
        val dropScale = 1f - phase / 0.45f
        drawCircle(
            EyeGamePalette.Sprout.dropLight.copy(alpha = dropScale * 0.68f),
            radius = (7.5f * dropScale).dp.toPx(),
            center = Offset(origin.x, origin.y - phase * 14.dp.toPx()),
        )
    }
    // 3 缕高低错落、自然蜿蜒的轻柔白雾
    val strands = listOf(
        Triple(-16f, 0.0f, 18f),
        Triple(0f, 0.14f, 24f),
        Triple(16f, 0.07f, 16f),
    )
    strands.forEachIndexed { idx, (dx, lag, len) ->
        val local = ((phase - lag) / (1f - lag)).coerceIn(0f, 1f)
        if (local > 0.02f) {
            val sa = sin(local * PI.toFloat()) * alpha * 0.72f
            val sx = origin.x + dx.dp.toPx()
            val baseY = origin.y + 8.dp.toPx() - local * 28.dp.toPx()
            val sway = sin((local * 3.2f + idx * 1.1f) * PI.toFloat()) * 7.dp.toPx()
            val vapor = Path().apply {
                moveTo(sx, baseY)
                cubicTo(
                    sx + sway, baseY - (len * 0.35f).dp.toPx(),
                    sx - sway, baseY - (len * 0.72f).dp.toPx(),
                    sx + sway * 0.4f, baseY - len.dp.toPx(),
                )
            }
            drawPath(
                vapor,
                color = EyeGamePalette.Sprout.cloudWhite.copy(alpha = sa),
                style = Stroke(width = (2.6f * (1f - local * 0.45f)).dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
    // 5 颗大小不一、轻盈散逸的透明汽泡
    val bubbles = listOf(
        Triple(-20f, 8f, 2.2f),
        Triple(-7f, 22f, 3.0f),
        Triple(9f, 14f, 2.4f),
        Triple(21f, 26f, 2.8f),
        Triple(2f, 32f, 2.0f),
    )
    bubbles.forEachIndexed { i, (dx, dy, r0) ->
        val bx = origin.x + dx.dp.toPx() + sin(phase * 6f + i * 1.4f) * 5.dp.toPx()
        val by = origin.y - (dy + phase * 26f).dp.toPx()
        drawCircle(
            EyeGamePalette.Sprout.cloudWhite.copy(alpha = alpha * 0.62f),
            radius = (r0 + phase * 1.8f).dp.toPx(),
            center = Offset(bx, by),
            style = Stroke(1.3.dp.toPx()),
        )
    }
}

private fun DrawScope.drawMiniButterfly(center: Offset, radius: Float, flap: Float) {
    val wingW = radius * (0.65f + 0.35f * abs(flap))
    // 左右暖金翅膀
    drawOval(
        EyeGamePalette.Sprout.butterflyWing,
        topLeft = Offset(center.x - wingW - radius * 0.1f, center.y - radius * 0.75f),
        size = Size(wingW, radius * 0.90f),
    )
    drawOval(
        EyeGamePalette.Sprout.butterflyWing,
        topLeft = Offset(center.x + radius * 0.1f, center.y - radius * 0.75f),
        size = Size(wingW, radius * 0.90f),
    )
    drawOval(
        EyeGamePalette.Sprout.butterflyAccent.copy(alpha = 0.85f),
        topLeft = Offset(center.x - wingW * 0.75f - radius * 0.08f, center.y + radius * 0.05f),
        size = Size(wingW * 0.75f, radius * 0.62f),
    )
    drawOval(
        EyeGamePalette.Sprout.butterflyAccent.copy(alpha = 0.85f),
        topLeft = Offset(center.x + radius * 0.08f, center.y + radius * 0.05f),
        size = Size(wingW * 0.75f, radius * 0.62f),
    )
    // 小身体
    drawLine(
        EyeGamePalette.Sprout.cardSoilBase,
        Offset(center.x, center.y - radius * 0.45f),
        Offset(center.x, center.y + radius * 0.45f),
        strokeWidth = 2.dp.toPx(),
        cap = StrokeCap.Round,
    )
}

internal fun DrawScope.drawFourPointStar(center: Offset, radius: Float, color: Color) {
    if (radius <= 0.5f) return
    val inner = radius * 0.28f
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        quadraticTo(center.x + inner * 0.3f, center.y - inner * 0.3f, center.x + radius, center.y)
        quadraticTo(center.x + inner * 0.3f, center.y + inner * 0.3f, center.x, center.y + radius)
        quadraticTo(center.x - inner * 0.3f, center.y + inner * 0.3f, center.x - radius, center.y)
        quadraticTo(center.x - inner * 0.3f, center.y - inner * 0.3f, center.x, center.y - radius)
        close()
    }
    drawPath(path, color)
}
