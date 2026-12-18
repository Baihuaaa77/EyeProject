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
import androidx.compose.ui.graphics.drawscope.Stroke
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

/**
 * 游戏版 StrabismusLab 上下对称双灯高频编码采集舞台：
 * - 严格保持纯黑光学底与上下对称 Ø32 mm 纯白双灯（L1/L2，Δy = 40 mm，64 码元平衡 m-序列互斥闪烁），保证角膜 3D 反演零干扰；
 * - 看近：萤火虫腹灯保持在两灯中点，仅改变双翼角度和外围短弧。
 * - 看远（8 s）：仅上下对称双灯提供角膜照明，隐藏中央近距萤火虫，引导越过手机看 6 米外目标；
 * - 动态遮盖（4 步）：上下灯分时发光，注视目标始终位于中间。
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
    var lightSlot by remember { mutableIntStateOf(0) }
    var reticleProgress by remember { mutableFloatStateOf(0f) }
    var wingPhase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(s.step, s.guidePending, s.farWaiting, s.stabilityInterrupted, s.alignmentChecking) {
        if (s.stabilityInterrupted || s.alignmentChecking) {
            lightChip = -1
            lightSlot = 0
            return@LaunchedEffect
        }
        while (isActive) {
            withInfiniteAnimationFrameNanos { nanos ->
                val chip = vm.engine.symmetricChip()
                val slot = vm.engine.symmetricSlot(chip)
                lightChip = chip
                lightSlot = slot
                reticleProgress = vm.engine.symmetricProgress()
                wingPhase = ((nanos / 1_000_000L) % 520L) / 520f
            }
        }
    }

    Box(Modifier.fillMaxSize().background(colors.black).navigationBarsPadding()) {
        if (!s.stabilityInterrupted && !s.alignmentChecking) Canvas(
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
            val isDualStage = s.step == ScreeningStep.FIXATION || s.step == ScreeningStep.FAR_FIXATION || s.step == ScreeningStep.COVER
            val haloTint = EyeGamePalette.Firefly.glowOuter
            val l1On = lightSlot == 1
            val l2On = isDualStage && lightSlot == 2

            // 上灯和下灯按共享引擎的真实槽位互斥绘制。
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
                if (s.step != ScreeningStep.FAR_FIXATION) {
                    drawCircle(
                        color = haloTint.copy(alpha = if (l2On) 0.42f else 0.14f),
                        radius = radius + 5.dp.toPx(),
                        center = l2Center,
                        style = Stroke(1.2.dp.toPx()),
                    )
                }
            }

            // 中央注视靶：看近与遮盖环节在 L1/L2 正中绘制 36 dp 纯黑隔离圆内的趣味「星光魔法小萤火虫」
            val fixationTarget = when (s.step) {
                ScreeningStep.FIXATION, ScreeningStep.COVER -> {
                    val mid = Offset(center.x, (l1Center.y + l2Center.y) * 0.5f)
                    drawAlignmentTarget(mid, colors, reticleProgress, wingPhase)
                    mid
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
                if (s.stabilityInterrupted || s.alignmentChecking) s.instruction else when (s.step) {
                    ScreeningStep.COVER -> if (s.coverHolding) "保持：${s.coverMarks.lastOrNull()?.label.orEmpty()}，看中央萤火虫"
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
                s.alignmentRetryLabel?.let { label ->
                    EyeButton(label, EyeButtonRole.PRIMARY, vm::restartStableStage,
                        Modifier.fillMaxWidth(), enabled = s.stabilityReady)
                }
            } else if (s.farWaiting) {
                EyeButton(
                    "已在看远处，开始（8 秒）", EyeButtonRole.PRIMARY, vm::startFarCountdown,
                    Modifier.fillMaxWidth(), enabled = s.alignmentDistanceReady,
                )
            } else if (s.coverRetryAvailable) {
                EyeButton("重新识别本段", EyeButtonRole.SECONDARY, vm::retryCoverDetection, Modifier.fillMaxWidth())
            }
            if (s.step == ScreeningStep.COVER && !s.coverHolding && !s.warning.isNullOrBlank()) {
                BaseEyeText(s.warning.orEmpty(), style = typography.bodySecondary, color = colors.white)
            }
            if (!s.stabilityInterrupted || s.alignmentRetryLabel != null) distance()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                EyeButton("退出", EyeButtonRole.SECONDARY, { asking = true })
                EyeButton("说明", EyeButtonRole.SECONDARY, onHelp)
                EyeButton("设置", EyeButtonRole.SECONDARY, onSettings)
            }
        }
        if (asking) TestExitDialog(diagnosticSaved = true, onStay = { asking = false }, onExit = { asking = false; onBack() })
    }
}
