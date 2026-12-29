package com.zkyjss.eyeproject.feature.services

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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

/** 准备时以小芽状态回应测距，数值和远近提示只由页面距离条显示。 */
@Composable
internal fun SproutSetupCard(
    title: String,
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
        LandscapeCanvas(GameLandscape.BANK,
            Modifier.matchParentSize(),
        ) {
            val w = size.width
            val h = size.height
            val sc = (min(w, h) / 260f).coerceIn(0.5f * density, 1.32f * density)
            drawPottedSprout(
                center = Offset(w * 0.44f, maxOf(h * 0.69f, 60.dp.toPx() + 88f * sc)),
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
            EyeText(
                title, style = typography.title, color = EyeGamePalette.Sprout.cloudWhite,
                textAlign = TextAlign.Center,
                modifier = Modifier.clip(EyeShapes.chip)
                    .background(EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.72f))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
            Spacer(Modifier.height(160.dp))
        }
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
            4 -> "小雏菊开花啦！"
            3 -> "小芽长出花苞啦！"
            else -> "小芽长高啦！"
        }
        et < 0.98f -> "看清 E 的开口再选"
        lastAnswerCorrect == true -> "已浇水 $correctCount 滴"
        lastAnswerCorrect == false -> "看清 E 的开口再选"
        else -> "答对就能浇水"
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
                .clip(EyeShapes.hero)
                .border(if (!distanceInRange || wt < 0.95f) 1.6.dp else 1.dp, stageBorderColor, EyeShapes.hero),
        ) {
            // 底层高保真风景 + 浇水喷泉 + 水花星环 + 蒸发白雾 + 成长小芽画布
            LandscapeCanvas(if (isClean) GameLandscape.CLEAN else GameLandscape.LAKE,
                Modifier
                    .matchParentSize()
                    .semantics { contentDescription = "小芽浇水视标挑战舞台，已浇水 $correctCount 滴" },
            ) {
                val cw = this.size.width
                val ch = this.size.height
                if (isClean) drawCleanLake(wave)

                val sproutCenter = Offset(cw * (if (isClean) 0.50f else 0.32f) + wiltShake, ch * 0.86f)
                val sproutScale = (min(cw, ch) / 302f).coerceIn(0.82f * density, 1.32f * density)
                val mascotCenter = Offset(cw * 0.78f, ch * 0.787f + sin(wave * 2f * PI.toFloat()) * 3f)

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
                    val targetSoil = Offset(sproutCenter.x, sproutCenter.y - 24f * sproutScale)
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
                        .align(if (isClean) Alignment.BottomEnd else Alignment.BottomCenter)
                        .offset(
                            x = if (isClean) (-6).dp else 32.dp,
                            y = if (isClean) (-58 - lift * 12).dp else (-86 - lift * 10).dp,
                        )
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
                        .align(if (isClean) Alignment.BottomEnd else Alignment.BottomCenter)
                        .offset(
                            x = if (isClean) (-6).dp else 32.dp,
                            y = if (isClean) (-58 - lift * 12).dp else (-86 - lift * 10).dp,
                        )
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
                    .heightIn(min = maxOf(296.dp, ringDiameter(size) + 190.dp) + extra * 0.4f)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    Modifier.fillMaxWidth(),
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

                    // 中央视标区：按专家建议采用与标准版一致的纯白高对比留白圆环 + 黑字 E（零手指遮挡、对比度稳定）
                    Box(
                        Modifier.padding(top = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        FramedOptotype(direction = direction, size = size, visible = visible)
                    }

                    // 清爽模式视标下方精密临床标尺刻度（还原图 6：`||||||||| 40cm`）
                    if (isClean) {
                        CleanRulerTicks(distanceCm = targetDistanceCm)
                    }

                    Spacer(Modifier.height(if (isClean) 79.dp else 87.dp))
                }

                // 舞台随屏幕增高时，额外留白给角色，底部提示始终贴边。
                Box(
                    Modifier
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
        }

        if (belowStimulus != null) {
            Box(Modifier.fillMaxWidth()) { belowStimulus() }
        }

        // 按专家建议：下方提供与标准版一致的顺手十字四方位方向键（跳过居中，手势/点击全兼容）
        StandardCrossAnswerKeys(visible = visible, gesture = gesture, onAnswer = onAnswer)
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
 * 第二关「慢慢靠近」移近法互动舞台（高度还原设计图 4 并强化趣味互动）：
 * - 顶部深蓝玻璃态距离航迹条（`起始 67cm ──💧── 当前 54cm`）+ 发光水滴游标；
 * - 实时距离驱动：随着手机从实测起点靠近，水滴精灵「小露」捧着发光水滴一步步走向青苔小芽送水，并飘出柔和水露粒子；速度偏快时泛起琥珀提示涟漪；
 * - 点击「持续模糊，点这里」：由 [onBlur] 返回已记录的近点后，才触发**小芽缺水轻垂萎蔫 + 蒸气浮起 + 模糊点打卡气泡**（严格呼应「持续模糊 = 小芽缺水萎蔫」）。
 */
@Composable
internal fun SproutPushUpStage(
    size: Dp,
    visible: Boolean,
    startCm: Float,
    currentCm: Float?,
    speedCmPerSec: Float?,
    roundLabel: String,
    onBlur: () -> Float?,
    onStillClear: () -> Unit,
    alignmentHint: String? = null,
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
    val distanceReady = currentCm != null && currentCm > 0f
    val rawProgress = if (currentCm != null && currentCm > 0f) {
        ((startVal - currentCm) / (startVal - 10f).coerceAtLeast(10f)).coerceIn(0.05f, 1f)
    } else 0.08f
    val animatedProgress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = if (reducedMotion) tween(0) else tween(220, easing = FastOutSlowInEasing),
        label = "移近进度",
    )
    val progress = if (distanceReady) animatedProgress else 0f
    val fastSpeed = distanceReady && (speedCmPerSec ?: 0f) > 3.2f
    val steadySpeed = distanceReady && (speedCmPerSec ?: 0f) in 0.25f..3.2f
    val speedText = when {
        speedCmPerSec == null || speedCmPerSec <= 0.15f -> "缓慢匀速移动"
        fastSpeed -> "速度偏快：约 ${"%.1f".format(speedCmPerSec)} cm/s，请慢一点"
        else -> "速度正常：约 ${"%.1f".format(speedCmPerSec)} cm/s"
    }
    val wiltPhase = previewWiltPhase ?: wiltAnim.value
    val isWilting = distanceReady && wiltPhase > 0.02f
    val wiltStrength = if (isWilting) sin(wiltPhase.coerceIn(0f, 1f) * PI.toFloat()).coerceAtLeast(if (previewWiltPhase != null) 0.78f else 0f) else 0f
    val isClean = style == SproutBackdropStyle.CLEAN
    val textColor = EyeGamePalette.Sprout.arrowDark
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
            LandscapeCanvas(if (isClean) GameLandscape.CLEAN else GameLandscape.APPROACH,
                Modifier
                    .matchParentSize()
                    .semantics { contentDescription = "慢慢靠近移近法小芽湖景舞台" },
            ) {
                val cw = this.size.width
                val ch = this.size.height
                if (isClean) drawCleanLake(wave)

                val sproutC = Offset(cw * 0.46f, ch * 0.70f)
                val sproutScale = (min(cw, ch) / 302f).coerceIn(0.80f * density, 1.02f * density)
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
                } else if (distanceReady) {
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
                        .align(Alignment.BottomStart)
                        .offset(x = 8.dp, y = (-132 - lift * 16).dp)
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
                            if (currentCm != null && currentCm > 0f) "当前 ${currentCm.toInt()}cm" else "当前 —",
                            style = typography.chip,
                            color = if (distanceReady) EyeGamePalette.Sprout.leafHighlight else EyeGamePalette.Sprout.cloudWhite,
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
                        if (!distanceReady) return@Canvas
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

                EyeText(roundLabel, style = typography.subtitle, color = textColor, textAlign = TextAlign.Center)

                // 额外高度按山脊与湖岸的比例分配，长屏上也让视标落在浅色天空、按钮留在角色下方。
                Box(
                    Modifier
                        .padding(top = extra * 0.4f)
                        .testTag("optotype-surround")
                        .size(maxOf(114.dp, size + 36.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val cw = this.size.width
                        val ch = this.size.height
                        // 视标周围不叠阴影或呼吸光，速度反馈留在场景边框和下方提示。
                        val c = textColor.copy(alpha = 0.5f)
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
                            color = EyeGamePalette.Sprout.optotypeInk,
                            modifier = Modifier.testTag("answer-optotype"),
                        )
                    }
                }

                // 暂时失距只隐藏提示，保留行高以固定视标位置。
                Box(
                    Modifier
                        .graphicsLayer { alpha = if (distanceReady) 1f else 0f }
                        .clip(EyeShapes.chip)
                        .background(
                            if (isClean) Color.Transparent
                            else EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.76f),
                        )
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    EyeText(
                        if (distanceReady) alignmentHint ?: "看着 E 慢慢移近，模糊时停一下" else " ",
                        style = typography.caption,
                        color = textColor.copy(alpha = 0.96f),
                        textAlign = TextAlign.Center,
                    )
                }

                // 留出完整的湖岸空间，避免小芽或水滴挡住视标和提示。
                Spacer(Modifier.height(96.dp + extra * 0.6f))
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
                            enabled = distanceReady,
                            role = Role.Button,
                            interactionSource = blurInteraction,
                            indication = null,
                        ) {
                            // 点下时引擎还会复核本帧测距，仅为已记录的近点播放反馈。
                            lastBlurCm = onBlur()?.toInt() ?: return@clickable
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
                    EyeText(
                        if (distanceReady) "持续模糊，点这里" else alignmentHint ?: ScreeningInstructions.pushDistanceLost,
                        style = typography.subtitle, color = EyeGamePalette.Sprout.cardSoilBase, textAlign = TextAlign.Center,
                    )
                }
                Row(
                    Modifier
                        .graphicsLayer { alpha = if (distanceReady) 1f else 0f }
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
                        if (distanceReady) speedText else " ",
                        style = typography.caption,
                        color = if (fastSpeed) EyeGamePalette.Sprout.daisyCenter else EyeGamePalette.Sprout.leafBright,
                    )
                }
            }
        }
        if (currentCm != null && currentCm in 1f..PresbyopiaProtocol.PUSH_MIN_CM) {
            EyeButton("仍看得清", EyeButtonRole.SECONDARY, onStillClear, Modifier.fillMaxWidth())
        }
    }
}

/** 移近前显示遮眼提示，只有实测过近时才补充纠正动作。 */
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
        LandscapeCanvas(GameLandscape.LAKE, Modifier.matchParentSize()) {
            drawPottedSprout(
                // 锚定提示卡底部的留白，文案换行时不放大枝叶。
                center = Offset(size.width * 0.24f, size.height - 13.dp.toPx()),
                scale = 0.66f * density,
                growthStage = 2,
                wilted = false,
                wave = wave,
                bounce = if (ready) 1f + 0.05f * sin(wave * 4f * PI.toFloat()) else 1f,
            )
            drawDropletMascot(
                center = Offset(size.width * 0.80f, size.height - 35.dp.toPx() + sin(wave * 2f * PI.toFloat()) * 3.dp.toPx()),
                radius = 23.dp.toPx(),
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
                EyeText(cueText, style = typography.subtitle, color = EyeGamePalette.Sprout.cloudWhite, textAlign = TextAlign.Center)
                if (distanceCm > 0f && !distanceOk) {
                    EyeText(
                        "请把手机移远一点", style = typography.bodySecondary,
                        color = EyeGamePalette.Sprout.daisyCenter, textAlign = TextAlign.Center,
                    )
                }
            }
            Spacer(Modifier.height(64.dp))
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
        LandscapeCanvas(GameLandscape.LAKE, Modifier.matchParentSize()) {
            drawPottedSprout(
                center = Offset(size.width * 0.28f, size.height * 0.88f),
                scale = (min(size.width, size.height) / 200f).coerceIn(0.65f * density, 0.95f * density),
                growthStage = 1,
                wilted = false,
                wave = wave,
            )
            drawDropletMascot(
                center = Offset(size.width * 0.74f, size.height * 0.78f + sin(wave * 2f * PI.toFloat()) * 3.dp.toPx()),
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
 * - 高风险：小芽缺水微垂 + 淡淡蒸气，配暖心护眼提示；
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
    // 数据不足时只显示重测原因，不用萎蔫图代替结论。
    if (!report.valid) return
    val wilted = report.level == ScreeningRiskLevel.HIGH
    val bloomed = report.level == ScreeningRiskLevel.LOW || report.level == ScreeningRiskLevel.UNCERTAIN
    val growthStage = when {
        bloomed -> 4
        wilted -> 1
        else -> 3
    }
    // 小芽卡只描述参与情况，评估和建议由上方报告统一呈现。
    val growthMessage = when (report.level) {
        ScreeningRiskLevel.UNCERTAIN -> "已完成本轮，建议再测一次"
        ScreeningRiskLevel.LOW -> "小芽喝饱水，开出了小雏菊！"
        else -> "谢谢你陪小芽完成这次自测"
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
        LandscapeCanvas(GameLandscape.BLOOM,
            Modifier
                .matchParentSize()
                .semantics { contentDescription = "$testTitle，$growthMessage" },
        )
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
                    scale = 1.14f * density,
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
                        .padding(10.dp)
                        .clip(EyeShapes.medium)
                        .background(EyeGamePalette.Sprout.cardCream)
                        .border(0.8.dp, EyeGamePalette.Sprout.potHighlight.copy(alpha = 0.32f), EyeShapes.medium)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EyeText(
                        growthMessage,
                        style = typography.bodySecondary,
                        color = EyeGamePalette.Sprout.soilDark,
                        textAlign = TextAlign.Center,
                    )
                }
                if (report.level == ScreeningRiskLevel.LOW) EyeText(
                    "我完成了${testTitle.removeSuffix("完成")}，你也来试试？",
                    style = typography.caption,
                    color = EyeGamePalette.Sprout.cloudWhite.copy(alpha = 0.94f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                )
            }
        }
    }
}

// ============================================================================
// 高保真治愈系自然风景 + 立体花盆小芽 + 水滴精灵「小露」矢量绘制引擎
// ============================================================================

private fun DrawScope.drawCleanLake(wave: Float) {
    val w = size.width
    val h = size.height
    // 清爽模式保留大面积低细节天空。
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
    val p = EyeGamePalette.Sprout
    for (i in 0..1) {
        val rx = (29f + i * 8f + sin(wave * 2f * PI.toFloat()) * 1.75f) * s
        val ry = (7f + i * 2.8f) * s
        drawOval(
            p.lakeRipple.copy(alpha = 0.62f - i * 0.26f),
            topLeft = Offset(center.x - rx, center.y + 3f * s - ry),
            size = Size(2f * rx, 2f * ry),
            style = Stroke((1.5f - i * 0.5f) * s),
        )
    }
    drawSproutBank(center, s, moistness, wiltAmount, island = true)
    drawSproutPlant(Offset(center.x, center.y - 2f * s), s * bounce, growthStage, wilted, wave, wiltAmount, bloomProgress)
}

/** 以盆底或土丘与地面的接触点为原点，近处暗影压实底边，远处影子向右侧散开。 */
private fun DrawScope.drawSproutShadow(center: Offset, radius: Float, alpha: Float) {
    val shadow = EyeGamePalette.Sprout.soilMoist
    val fade = Brush.horizontalGradient(
        0f to shadow.copy(alpha = 0f),
        0.42f to shadow.copy(alpha = alpha),
        1f to shadow.copy(alpha = 0f),
        startX = center.x - radius, endX = center.x + radius,
    )
    drawOval(fade, center - Offset(radius, radius * 0.21f), Size(radius * 2f, radius * 0.42f))
    drawOval(fade, center - Offset(radius * 0.72f, radius * 0.13f), Size(radius * 1.32f, radius * 0.25f))
}

private fun DrawScope.drawGardenSoil(center: Offset, rx: Float, ry: Float, moistness: Float) {
    val p = EyeGamePalette.Sprout
    val wet = moistness.coerceIn(0f, 1f)
    val clay = lerp(p.potBody, p.soilDark, wet)
    val earth = lerp(p.soilDark, p.soilMoist, wet)
    drawOval(
        Brush.radialGradient(listOf(clay, earth, p.soilMoist), center - Offset(rx * 0.34f, ry * 0.5f), rx * 1.20f),
        center - Offset(rx, ry), Size(2f * rx, 2f * ry),
    )
    // 颗粒位置固定，浇水时只改变泥土和湿润高光的颜色。
    for (i in 0..8) {
        val x = center.x + (i - 4) * rx * 0.20f
        val y = center.y + ((i * 5 % 7) - 3) * ry * 0.16f
        val r = (0.041f + (i % 3) * 0.013f) * rx
        drawOval(p.soilMoist.copy(alpha = 0.7f), Offset(x - r, y - r * 0.3f), Size(2f * r, 1.1f * r))
        drawOval(
            lerp(p.potHighlight, p.lakeRipple, wet).copy(alpha = 0.62f),
            Offset(x - r, y - r * 0.64f), Size(r * 1.45f, r * 0.82f),
        )
    }
}

private fun DrawScope.drawSproutBank(center: Offset, s: Float, moistness: Float, wilt: Float, island: Boolean) {
    val p = EyeGamePalette.Sprout
    val rx = (if (island) 24f else 32f) * s
    val moss = lerp(p.grassDeep, p.leafWiltDeep, wilt)
    val light = lerp(p.mossHighlight, p.leafWilt, wilt)
    drawSproutShadow(center + Offset(rx * 0.13f, 3f * s), rx * 1.32f, 0.42f)
    drawOval(
        Brush.verticalGradient(listOf(moss, p.soilDark, p.soilMoist), center.y - 5f * s, center.y + 7f * s),
        center - Offset(rx, 6f * s), Size(2f * rx, 13.2f * s),
    )
    drawGardenSoil(center - Offset(0f, 2f * s), rx * 0.87f, 6.5f * s, moistness)
    // 两边的苔团延伸到地面，中央留出湿土和发芽点。
    for (i in 0..9) {
        val t = (i - 4.5f) / 4.5f
        val r = rx * (0.14f + (i * 3 % 4) * 0.025f)
        val c = center + Offset(rx * t, (5.1f - 4f * t * t) * s)
        drawOval(
            Brush.verticalGradient(listOf(light, moss, p.soilDark), c.y - r * 0.78f, c.y + r),
            c - Offset(r, r * 0.57f), Size(r * 2f, r),
        )
        if (i == 1 || i == 7 || i == 9) {
            val tuft = Path().apply {
                moveTo(c.x, c.y)
                quadraticTo(c.x - 1.1f * r, c.y - 0.6f * r, c.x - r, c.y - 1.55f * r)
                quadraticTo(c.x - 0.3f * r, c.y - 1.3f * r, c.x, c.y - 0.45f * r)
                quadraticTo(c.x, c.y - r, c.x + 0.83f * r, c.y - 1.2f * r)
                quadraticTo(c.x + 0.64f * r, c.y - 0.3f * r, c.x, c.y)
            }
            drawPath(tuft, Brush.verticalGradient(listOf(light, moss), c.y - r * 1.4f, c.y))
        }
    }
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
    val p = EyeGamePalette.Sprout
    if (!showPot) {
        drawSproutBank(center, s, moistness, wiltAmount, island = false)
    } else {
        val x = center.x
        val y = center.y - 38f * s
        drawSproutShadow(center + Offset(5f * s, 1.4f * s), 34f * s, 0.40f)
        // 左上暖光，右缘收一点湖面反光。盆腹和盆口用同一条釉色渐变。
        val clay = Brush.horizontalGradient(
            0f to p.potBody, 0.19f to p.potHighlight, 0.34f to p.butterflyAccent,
            0.56f to p.potRim, 0.80f to p.potBody, 0.94f to p.soilDark, 1f to p.potRim,
            startX = x - 26f * s, endX = x + 26f * s,
        )
        val body = Path().apply {
            moveTo(x - 22f * s, y + 6f * s)
            lineTo(x + 22f * s, y + 6f * s)
            lineTo(x + 17f * s, y + 34f * s)
            cubicTo(x + 16f * s, y + 41f * s, x - 16f * s, y + 41f * s, x - 17f * s, y + 34f * s)
            close()
        }
        drawPath(body, clay)
        fun arc(half: Float, h: Float, dip: Float) = Path().apply {
            moveTo(x - half * s, y + h * s)
            quadraticTo(x, y + (h + 2f * dip) * s, x + half * s, y + h * s)
        }
        drawPath(arc(21f, 9.6f, 6f), p.soilDark.copy(alpha = 0.38f), style = Stroke(4.3f * s))
        drawPath(arc(17.3f, 32f, 4.1f), p.soilDark.copy(alpha = 0.34f), style = Stroke(1.5f * s))
        drawLine(p.skySunWarm.copy(alpha = 0.52f), Offset(x - 15f * s, y + 17f * s),
            Offset(x - 13f * s, y + 29f * s), strokeWidth = 2.4f * s, cap = StrokeCap.Round)
        // 陶盆腹部的小雏菊印花与开花阶段呼应。
        val badge = Offset(x - 1.5f * s, y + 25.5f * s)
        for (i in 0..4) {
            val a = (i * 0.4f - 0.5f) * PI.toFloat()
            drawCircle(p.cardCream.copy(alpha = 0.84f), 1.95f * s, badge + Offset(cos(a), sin(a)) * (2.85f * s))
        }
        drawCircle(p.daisyCenter, 1.8f * s, badge)
        val rim = Path().apply {
            moveTo(x - 26f * s, y)
            lineTo(x + 26f * s, y)
            lineTo(x + 25.5f * s, y + 7f * s)
            cubicTo(x + 25f * s, y + 17f * s, x - 25f * s, y + 17f * s, x - 25.5f * s, y + 7f * s)
            close()
        }
        drawPath(rim, clay)
        drawOval(
            Brush.horizontalGradient(listOf(p.potHighlight, p.butterflyWing, p.potRim), x - 26f * s, x + 26f * s),
            Offset(x - 26f * s, y - 6.7f * s), Size(52f * s, 13.4f * s),
        )
        drawGardenSoil(Offset(x, y), 22.8f * s, 4.8f * s, moistness)
        drawPath(arc(23f, 3.4f, 5.4f), p.skySunWarm.copy(alpha = 0.40f), style = Stroke(1.1f * s))
    }
    val base = center - Offset(0f, (if (showPot) 38f else 4f) * s)
    drawSproutPlant(base, s * bounce, growthStage, wilted, wave, wiltAmount, bloomProgress)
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

    val p = EyeGamePalette.Sprout
    val leafLight = lerp(p.leafHighlight, p.leafWilt, wAmt)
    val leafPrimary = lerp(p.leafBright, p.leafWilt, wAmt)
    val leafSecondary = lerp(p.grassDeep, p.leafWiltDeep, wAmt)
    val stem = Path().apply {
        moveTo(base.x, base.y)
        quadraticTo(base.x + bend * 0.32f, base.y - stemH * 0.52f, top.x, top.y)
    }
    drawPath(stem, leafSecondary, style = Stroke(width = 4.9f * s, cap = StrokeCap.Round))
    drawPath(stem, Brush.verticalGradient(listOf(leafLight, leafPrimary, leafSecondary), top.y, base.y),
        style = Stroke(width = 3.2f * s, cap = StrokeCap.Round))
    drawOval(p.soilMoist.copy(alpha = 0.55f), base - Offset(4f * s, 0f), Size(9f * s, 2.6f * s))

    val leafLen = (17.5f + growthStage * 2.4f) * s
    val droop = (-9.0f + 19.5f * wAmt) * s
    val joint = Offset(top.x, top.y + 4f * s)
    drawGlossyLeaf(joint, -leafLen, droop, 10.2f * s, leafLight, leafPrimary, leafSecondary, showDew = wAmt < 0.25f)
    drawGlossyLeaf(joint, leafLen, droop * 1.20f, 10.2f * s, leafLight, leafPrimary, leafSecondary)
    if (growthStage >= 2) {
        val mid = Offset(base.x + bend * 0.45f, base.y - stemH * 0.46f)
        drawGlossyLeaf(mid, -leafLen * 0.86f, droop * 0.78f, 8.2f * s, leafLight, leafPrimary, leafSecondary)
        drawGlossyLeaf(mid, leafLen * 0.86f, droop * 0.50f, 8.2f * s, leafLight, leafPrimary, leafSecondary, showDew = wAmt < 0.25f)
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
            val layerIndex = (i % 6) * 2 + i / 6
            val deg = layerIndex * (360f / petalCount) + (1f - bp) * 24f
            rotate(degrees = deg, pivot = flowerC) {
                drawOval(
                    EyeGamePalette.Sprout.skyHorizonMist.copy(alpha = 0.68f),
                    topLeft = Offset(flowerC.x - petalW * 0.52f, flowerC.y - petalDist - petalH * 0.46f + 1.2f * s),
                    size = Size(petalW * 1.04f, petalH),
                )
                drawOval(
                    brush = Brush.verticalGradient(
                        listOf(p.daisyPetal, p.cardCream, p.butterflyWing),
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
        for (i in 0..8) {
            val a = i * (2f * PI.toFloat() / 9f)
            val grain = flowerC + Offset(cos(a), sin(a)) * (5.8f * s * bp)
            drawCircle(if (i < 5) p.blurAmber else p.skySunWarm, 0.86f * s * bp, grain)
        }
        drawCircle(p.cloudWhite.copy(alpha = 0.74f), 1.7f * s * bp, flowerC - Offset(2f * s * bp, 2f * s * bp))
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
    val p = EyeGamePalette.Sprout
    // 以叶柄到叶尖的连线为基准，萎蔫时保留叶片厚度和叶脉。
    fun point(t: Float, h: Float) = Offset(anchor.x + dx * t, anchor.y + dy * t + width * h)
    val tip = point(1f, -0.09f)
    val ridge = point(0.48f, -0.33f)
    val leaf = Path().apply {
        moveTo(anchor.x, anchor.y)
        val a = point(0.20f, -1.03f)
        val b = point(0.67f, -1.08f)
        cubicTo(a.x, a.y, b.x, b.y, tip.x, tip.y)
        val c = point(0.76f, 0.75f)
        val d = point(0.29f, 0.84f)
        cubicTo(c.x, c.y, d.x, d.y, anchor.x, anchor.y)
        close()
    }
    drawPath(leaf, Brush.linearGradient(listOf(vein, midColor, topColor), anchor, tip))
    val fold = Path().apply {
        moveTo(anchor.x, anchor.y)
        quadraticTo(ridge.x, ridge.y, tip.x, tip.y)
        val c = point(0.76f, 0.75f)
        val d = point(0.29f, 0.84f)
        cubicTo(c.x, c.y, d.x, d.y, anchor.x, anchor.y)
    }
    drawPath(fold, Brush.linearGradient(listOf(vein, vein.copy(alpha = 0.34f)), anchor, tip))
    drawPath(leaf, vein.copy(alpha = 0.62f), style = Stroke(width * 0.085f))
    val ribs = Path().apply {
        moveTo(anchor.x, anchor.y)
        quadraticTo(ridge.x, ridge.y, tip.x, tip.y)
        for (i in 0..1) {
            val t = 0.28f + i * 0.25f
            val root = point(t, -0.16f)
            val upper = point(t + 0.13f, -0.63f)
            val lower = point(t + 0.20f, 0.28f)
            moveTo(upper.x, upper.y)
            lineTo(root.x, root.y)
            lineTo(lower.x, lower.y)
        }
    }
    drawPath(ribs, p.skySunWarm.copy(alpha = 0.60f), style = Stroke(width * 0.085f, cap = StrokeCap.Round))
    if (showDew) {
        val dew = point(0.64f, -0.42f)
        val r = width * 0.23f
        drawCircle(vein.copy(alpha = 0.55f), r, dew + Offset(0.22f * r, 0.38f * r))
        drawCircle(Brush.radialGradient(listOf(p.cloudWhite, p.dropLight, p.lakeTop), dew - Offset(r * 0.3f, r * 0.3f), r * 1.6f), r, dew)
        drawCircle(p.cloudWhite, r * 0.42f, dew - Offset(r * 0.30f, r * 0.38f))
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
    val p = EyeGamePalette.Sprout
    val r = radius
    drawSproutShadow(center + Offset(0.12f * r, 1.03f * r), r * 0.85f, 0.28f * (1f - cheer * 0.38f))
    rotate(degrees = -cheer * 16f + surprised * 6f, pivot = center) {
        val waveHand = sin(wave * 4f * PI.toFloat()) * radius * 0.08f
        val leftHand = Offset(center.x - radius * 0.86f, center.y + radius * 0.32f - cheer * radius * 0.40f + waveHand)
        val rightHand = Offset(center.x + radius * 0.86f, center.y + radius * 0.32f - cheer * radius * 0.20f - waveHand)
        fun point(x: Float, y: Float) = center + Offset(r * x, r * y)
        val blue = Brush.verticalGradient(listOf(p.dropLight, p.dropBlue, p.dropDeep), center.y - 0.15f * r, center.y + 0.52f * r)
        drawCircle(blue, r * 0.205f, leftHand)
        drawCircle(blue, r * 0.205f, rightHand)
        drawOval(p.dropDeep, point(-0.53f, 0.77f), Size(r * 0.42f, r * 0.28f))
        drawOval(p.dropDeep, point(0.11f, 0.77f), Size(r * 0.42f, r * 0.28f))
        // 水滴顶端向光源微微卷起，圆润的外缘折射天空和湖面的颜色。
        val shell = Path().apply {
            fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) {
                cubicTo(center.x + r * x1, center.y + r * y1, center.x + r * x2, center.y + r * y2,
                    center.x + r * x, center.y + r * y)
            }
            moveTo(center.x - r * 0.12f, center.y - r * 1.17f)
            curve(0.06f, -1.16f, 0.91f, -0.36f, 0.91f, 0.19f)
            curve(0.91f, 1.17f, -0.91f, 1.17f, -0.91f, 0.19f)
            curve(-0.91f, -0.36f, -0.21f, -0.74f, -0.19f, -1.10f)
            curve(-0.19f, -1.15f, -0.17f, -1.18f, -0.12f, -1.17f)
        }
        drawPath(shell, Brush.radialGradient(
            0f to p.cloudWhite, 0.27f to p.dropLight, 0.62f to p.dropBlue, 0.89f to p.dropDeep, 1f to p.lakeTop,
            center = point(-0.33f, -0.48f), radius = r * 1.52f,
        ))
        drawPath(shell, p.lakeRipple.copy(alpha = 0.8f), style = Stroke(r * 0.048f))
        val shine = Path().apply {
            moveTo(center.x - r * 0.57f, center.y - r * 0.17f)
            quadraticTo(center.x - r * 0.53f, center.y - r * 0.36f, center.x - r * 0.36f, center.y - r * 0.50f)
        }
        drawPath(shine, p.cloudWhite.copy(alpha = 0.90f), style = Stroke(r * 0.105f, cap = StrokeCap.Round))
        drawCircle(p.cloudWhite, r * 0.052f, point(-0.63f, -0.02f))
        drawCircle(p.dropLight.copy(alpha = 0.8f), r * 0.065f, point(0.64f, 0.03f))
        drawOval(
            Brush.verticalGradient(listOf(p.cloudWhite, p.cardCream, p.skyHorizonMist), center.y, center.y + r * 0.76f),
            point(-0.60f, -0.08f), Size(r * 1.20f, r * 0.84f),
        )
        val blush = EyeGamePalette.Theater.dryCoral
        for (side in -1..1 step 2) {
            val cheek = point(0.38f * side, 0.39f)
            drawCircle(Brush.radialGradient(listOf(blush.copy(alpha = 0.68f), blush.copy(alpha = 0f)), cheek, r * 0.17f), r * 0.17f, cheek)
        }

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
