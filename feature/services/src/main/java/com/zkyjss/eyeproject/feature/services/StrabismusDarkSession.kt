package com.zkyjss.eyeproject.feature.services

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.*
import com.zkyjss.eyeproject.core.ui.component.*
import com.zkyjss.eyeproject.core.ui.component.EyeText as BaseEyeText
import com.zkyjss.eyeproject.strabismuslab.SymmetricDualCodeProtocol
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 游戏版 StrabismusLab 上下对称双灯高频编码采集舞台：
 * - 严格保持纯黑光学底与上下对称 Ø32 mm 纯白双灯（L1/L2，Δy = 40 mm，64 码元平衡 m-序列互斥闪烁），保证角膜 3D 反演零干扰；
 * - 看近（8 s）：在 L1/L2 几何正中绘制 36 dp 纯黑底圆内嵌趣味「星光魔法小萤火虫」固视靶（向心收拢星环 + 500 ms 扇动小翅膀 + 四向轻探头，发光面积 < 主白点 0.6%，零映光残留）；
 * - 看远（8 s）：仅上下对称双灯提供角膜照明，隐藏中央近距萤火虫，引导越过手机看 6 米外目标；
 * - 动态遮盖（4 步）：顶部 L1 强制常亮 + 中心迷你微光小萤火虫核，避免暗码元吞掉再注视扫视。
 */
@Composable
internal fun StrabismusDarkSession(
    s: ScreeningState,
    vm: ScreeningTestViewModel,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onHelp: () -> Unit,
    distance: @Composable () -> Unit,
) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    var asking by rememberSaveable { mutableStateOf(false) }
    BackHandler { asking = true }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    var footerHeight by remember { mutableStateOf(230.dp) }
    val ppm = LocalContext.current.resources.displayMetrics.xdpi / 25.4f
    var lightChip by remember { mutableIntStateOf(-1) }
    var lightSlot by remember { mutableIntStateOf(1) }
    var reticleDir by remember { mutableIntStateOf(0) }
    var reticleWarm by remember { mutableStateOf(true) }
    var reticleProgress by remember { mutableFloatStateOf(0f) }
    var wingPhase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(s.step, s.guidePending, s.farWaiting) {
        while (isActive) {
            withInfiniteAnimationFrameNanos { nanos ->
                val chip = vm.engine.symmetricChip()
                val slot = vm.engine.symmetricSlot(chip)
                lightChip = chip
                lightSlot = slot
                val cue = vm.engine.symmetricReticleCue()
                reticleDir = cue.first
                reticleWarm = cue.second
                reticleProgress = vm.engine.symmetricProgress()
                wingPhase = ((nanos / 1_000_000L) % 520L) / 520f
            }
        }
    }

    Box(Modifier.fillMaxSize().background(colors.black).navigationBarsPadding()) {
        Canvas(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = footerHeight)
                .onGloballyPositioned { origin = it.positionInWindow() },
        ) {
            val diameter = StrabismusProtocol.targetDiameterMm(s.fields["年龄"]?.toIntOrNull()) * ppm
            val radius = (diameter / 2f).coerceAtMost(minOf(size.width, size.height) / 4.2f)
            val l1Center = Offset(center.x, radius + 4.dp.toPx())
            val vShiftPx = (SymmetricDualCodeProtocol.DELTA_Y_MM.toFloat() * ppm)
                .coerceAtMost((size.height - l1Center.y - radius - 8.dp.toPx()).coerceAtLeast(radius * 2.1f))
            val l2Center = Offset(center.x, l1Center.y + vShiftPx)
            val isDualStage = s.step == ScreeningStep.FIXATION || s.step == ScreeningStep.FAR_FIXATION
            val haloTint = EyeGamePalette.Firefly.glowOuter
            val l1On = lightSlot == 1
            val l2On = isDualStage && lightSlot == 2

            // 上灯 L1（纯白高对比角膜光源，弱星环轮廓标示位置）
            if (l1On) drawCircle(colors.white, radius, l1Center)
            if (s.step != ScreeningStep.FAR_FIXATION) {
                drawCircle(
                    color = haloTint.copy(alpha = if (l1On) 0.42f else 0.14f),
                    radius = radius + 5.dp.toPx(),
                    center = l1Center,
                    style = Stroke(1.2.dp.toPx()),
                )
            }
            // 下灯 L2（下移 40 mm，对称双灯互斥编码）
            if (isDualStage) {
                if (l2On) drawCircle(colors.white, radius, l2Center)
                if (s.step == ScreeningStep.FIXATION) {
                    drawCircle(
                        color = haloTint.copy(alpha = if (l2On) 0.42f else 0.14f),
                        radius = radius + 5.dp.toPx(),
                        center = l2Center,
                        style = Stroke(1.2.dp.toPx()),
                    )
                }
            }

            // 中央注视靶：看近绘制 36 dp 纯黑隔离圆内的趣味「星光魔法小萤火虫」（发光面积 < 主白点 0.6%，零角膜干扰）
            val fixationTarget = when (s.step) {
                ScreeningStep.FIXATION -> {
                    val mid = Offset(center.x, (l1Center.y + l2Center.y) * 0.5f)
                    drawMicroStarlightFireflyTarget(
                        center = mid,
                        progress = reticleProgress,
                        wingPhase = wingPhase,
                        lookDir = reticleDir,
                        warmTone = reticleWarm,
                        blackBg = colors.black,
                    )
                    mid
                }
                ScreeningStep.COVER -> {
                    // 动态遮盖常亮白点中央嵌纯黑微圆 + 暖金小萤火虫微核，吸引注视不干扰主白点映光
                    drawCircle(colors.black, (1.5f * ppm).coerceIn(5.dp.toPx(), 8.dp.toPx()), l1Center)
                    drawCircle(EyeGamePalette.Firefly.glowCore, 2.2.dp.toPx(), l1Center)
                    l1Center
                }
                else -> l1Center
            }

            if (isDualStage) vm.engine.reportSymmetricLight(lightChip, lightSlot)
            vm.reportGazeTarget(origin.x + fixationTarget.x, origin.y + fixationTarget.y)
        }

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { footerHeight = with(density) { it.height.toDp() } }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BaseEyeText(
                if (s.stabilityInterrupted) "本段已中断" else when (s.step) {
                    ScreeningStep.COVER -> if (s.coverHolding) "保持：${s.coverMarks.lastOrNull()?.label.orEmpty()}，看着上方小星光"
                    else "动态遮盖 (${s.coverMarks.size}/${StrabismusProtocol.COVER_SEQUENCE.size}) · 下一步：${StrabismusProtocol.COVER_SEQUENCE.getOrNull(s.coverMarks.size)?.label.orEmpty()}"
                    ScreeningStep.FAR_FIXATION -> if (s.farWaiting) "越过手机看 6 米外目标，准备好后开始" else "越过手机看 6 米外 · ${s.secondsLeft} 秒"
                    else -> "盯住中央星光小萤火虫 · ${s.secondsLeft} 秒"
                },
                style = typography.subtitle,
                color = colors.white,
            )
            val action = StrabismusProtocol.COVER_SEQUENCE.getOrNull(s.coverMarks.size - 1)
            if (s.step == ScreeningStep.COVER && s.coverHolding && action != null && action.holdMs > 0) {
                HoldTimer(s.coverMarks.size, action.holdMs, "保持当前动作", vm.engine.coverRemainingMs(), dark = true)
            }
            if (s.stabilityInterrupted) {
                BaseEyeText(s.stabilityReason.orEmpty(), style = typography.body, color = colors.tooClose)
                EyeButton(
                    if (s.stabilityReady) "已稳定，重新开始本段" else "请回到原位并保持稳定",
                    EyeButtonRole.PRIMARY,
                    vm::restartStableStage,
                    Modifier.fillMaxWidth(),
                    enabled = s.stabilityReady,
                )
                EyeButton("重新开始整个测试", EyeButtonRole.SECONDARY, vm::restart, Modifier.fillMaxWidth())
            } else if (s.farWaiting) {
                EyeButton("已在看远处，开始（8 秒）", EyeButtonRole.PRIMARY, vm::startFarCountdown, Modifier.fillMaxWidth())
            } else if (s.coverRetryAvailable) {
                EyeButton("已做好动作，继续", EyeButtonRole.PRIMARY, vm::markCover, Modifier.fillMaxWidth())
                EyeButton("重新识别本段", EyeButtonRole.SECONDARY, vm::retryCoverDetection, Modifier.fillMaxWidth())
            }
            if (s.step == ScreeningStep.COVER && !s.coverHolding && !s.warning.isNullOrBlank()) {
                BaseEyeText(s.warning.orEmpty(), style = typography.bodySecondary, color = colors.white)
            }
            distance()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                EyeButton("退出", EyeButtonRole.SECONDARY, { asking = true })
                EyeButton("说明", EyeButtonRole.SECONDARY, onHelp)
                EyeButton("设置", EyeButtonRole.SECONDARY, onSettings)
            }
        }
        if (asking) TestExitDialog(diagnosticSaved = true, onStay = { asking = false }, onExit = { asking = false; onBack() })
    }
}

/**
 * 游戏版迷你「星光魔法小萤火虫」中央固视靶：
 * 严格限定在 36 dp 纯黑隔离圆内，向心星光环随 8 秒进度收拢，小萤火虫随节拍轻扇翅膀并朝四方向微探头，
 * 发光总面积控制在主光源 < 0.6%，兼顾高抓眼趣味性与 StrabismusLab 零映光污染要求。
 */
private fun DrawScope.drawMicroStarlightFireflyTarget(
    center: Offset,
    progress: Float,
    wingPhase: Float,
    lookDir: Int,
    warmTone: Boolean,
    blackBg: Color,
) {
    val accent = if (warmTone) EyeGamePalette.Firefly.glowCore else EyeGamePalette.Sprout.leafHighlight
    val outerBg = 18.dp.toPx()
    drawCircle(blackBg, outerBg, center)

    // 1. 向心收拢星光环（17 dp → 8.5 dp）与 4 颗微小星尘点
    val shrinkR = (17f - 8.5f * progress.coerceIn(0f, 1f)).dp.toPx()
    drawCircle(accent.copy(alpha = 0.72f), shrinkR, center, style = Stroke(1.3.dp.toPx()))
    for (i in 0 until 4) {
        val ang = (i * 0.5f * PI + progress * PI).toFloat()
        val sx = center.x + cos(ang) * shrinkR
        val sy = center.y + sin(ang) * shrinkR
        drawCircle(accent.copy(alpha = 0.85f), 1.3.dp.toPx(), Offset(sx, sy))
    }

    // 2. 迷你小萤火虫（随 500 ms 节拍朝四向微偏 1.5 dp + 轻扇小翅膀）
    val nudge = 1.6.dp.toPx()
    val bugCenter = when (lookDir % 4) {
        0 -> Offset(center.x, center.y - nudge)
        1 -> Offset(center.x + nudge, center.y)
        2 -> Offset(center.x, center.y + nudge)
        else -> Offset(center.x - nudge, center.y)
    }
    val flapDeg = sin(wingPhase * 2f * PI.toFloat()) * 22f
    val wingW = 6.2.dp.toPx()
    val wingH = 3.2.dp.toPx()
    rotate(degrees = -26f - flapDeg, pivot = bugCenter) {
        drawOval(
            color = EyeGamePalette.Firefly.wing.copy(alpha = 0.58f),
            topLeft = Offset(bugCenter.x - wingW - 1.dp.toPx(), bugCenter.y - wingH * 0.9f),
            size = Size(wingW, wingH),
        )
    }
    rotate(degrees = 26f + flapDeg, pivot = bugCenter) {
        drawOval(
            color = EyeGamePalette.Firefly.wing.copy(alpha = 0.58f),
            topLeft = Offset(bugCenter.x + 1.dp.toPx(), bugCenter.y - wingH * 0.9f),
            size = Size(wingW, wingH),
        )
    }
    // 萤火虫微光腹灯核心（小尺寸高抓力）
    drawCircle(accent.copy(alpha = 0.30f), 6.dp.toPx(), bugCenter)
    drawCircle(accent, 3.2.dp.toPx(), bugCenter)
    // 小头部与两根迷你触角
    val headCenter = Offset(bugCenter.x, bugCenter.y - 3.8.dp.toPx())
    drawCircle(EyeGamePalette.Firefly.bodyDark, 2.2.dp.toPx(), headCenter)
    drawLine(
        accent.copy(alpha = 0.78f),
        headCenter,
        Offset(headCenter.x - 2.4.dp.toPx(), headCenter.y - 3.2.dp.toPx()),
        strokeWidth = 0.9.dp.toPx(),
        cap = StrokeCap.Round,
    )
    drawLine(
        accent.copy(alpha = 0.78f),
        headCenter,
        Offset(headCenter.x + 2.4.dp.toPx(), headCenter.y - 3.2.dp.toPx()),
        strokeWidth = 0.9.dp.toPx(),
        cap = StrokeCap.Round,
    )
}
