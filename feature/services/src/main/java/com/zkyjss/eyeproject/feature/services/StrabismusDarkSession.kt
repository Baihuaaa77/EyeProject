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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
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
 * StrabismusLab 上下对称双灯高频编码采集舞台：
 * - 看近（8 s）：顶部 L1 + 下移 40 mm 的 L2 按 64 码元平衡 m-序列互斥闪烁（单侧 ≤ 125 ms），正中绘制红绿向心缩圈动态准星靶；
 * - 看远（8 s）：L1 / L2 对称编码提供角膜照明，隐藏中央近距准星，引导越过手机看 6 米外目标；
 * - 动态遮盖（4 步）：顶部 L1 强制常亮 + 微固视点，避免暗码元吞掉 150–400 ms 去遮盖再注视扫视。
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
    var reticleRed by remember { mutableStateOf(true) }
    var reticleProgress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(s.step, s.guidePending, s.farWaiting) {
        while (isActive) {
            withInfiniteAnimationFrameNanos {
                val chip = vm.engine.symmetricChip()
                val slot = vm.engine.symmetricSlot(chip)
                lightChip = chip
                lightSlot = slot
                val cue = vm.engine.symmetricReticleCue()
                reticleDir = cue.first
                reticleRed = cue.second
                reticleProgress = vm.engine.symmetricProgress()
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
            val ringColor = colors.primary
            val l1On = lightSlot == 1
            val l2On = isDualStage && lightSlot == 2

            // 上灯 L1（看近/看远编码，遮盖期常亮）
            if (l1On) drawCircle(colors.white, radius, l1Center)
            if (s.step != ScreeningStep.FAR_FIXATION) {
                drawCircle(
                    color = ringColor.copy(alpha = if (l1On) 0.45f else 0.14f),
                    radius = radius + 5.dp.toPx(),
                    center = l1Center,
                    style = Stroke(1.2.dp.toPx()),
                )
            }
            // 下灯 L2（相对 L1 下移 40 mm，对称编码）
            if (isDualStage) {
                if (l2On) drawCircle(colors.white, radius, l2Center)
                if (s.step == ScreeningStep.FIXATION) {
                    drawCircle(
                        color = ringColor.copy(alpha = if (l2On) 0.45f else 0.14f),
                        radius = radius + 5.dp.toPx(),
                        center = l2Center,
                        style = Stroke(1.2.dp.toPx()),
                    )
                }
            }

            // 中央注视靶：看近绘制红绿向心缩圈动态准星（位于 L1/L2 正中，发光面积 < 0.6%，零映光残留）；
            // 遮盖期在顶部常亮白点中央嵌微固视点；看远不绘近距注视靶以免吸引看近。
            val fixationTarget = when (s.step) {
                ScreeningStep.FIXATION -> {
                    val mid = Offset(center.x, (l1Center.y + l2Center.y) * 0.5f)
                    val reticleColor = if (reticleRed) colors.danger else colors.success
                    val outerBg = 18.dp.toPx()
                    drawCircle(colors.black, outerBg, mid)
                    val shrinkR = (17f - 9f * reticleProgress.coerceIn(0f, 1f)).dp.toPx()
                    drawCircle(reticleColor, shrinkR, mid, style = Stroke(1.4.dp.toPx()))
                    val cross = 11.dp.toPx()
                    drawLine(reticleColor.copy(alpha = 0.72f), Offset(mid.x - cross, mid.y), Offset(mid.x + cross, mid.y), 1.dp.toPx(), StrokeCap.Round)
                    drawLine(reticleColor.copy(alpha = 0.72f), Offset(mid.x, mid.y - cross), Offset(mid.x, mid.y + cross), 1.dp.toPx(), StrokeCap.Round)
                    // 500 ms 异步四向方向箭头
                    val aLen = 6.dp.toPx()
                    val aHalf = 3.5.dp.toPx()
                    val arrow = Path().apply {
                        when (reticleDir % 4) {
                            0 -> { moveTo(mid.x, mid.y - aLen); lineTo(mid.x - aHalf, mid.y + aHalf * 0.6f); lineTo(mid.x + aHalf, mid.y + aHalf * 0.6f) }
                            1 -> { moveTo(mid.x + aLen, mid.y); lineTo(mid.x - aHalf * 0.6f, mid.y - aHalf); lineTo(mid.x - aHalf * 0.6f, mid.y + aHalf) }
                            2 -> { moveTo(mid.x, mid.y + aLen); lineTo(mid.x - aHalf, mid.y - aHalf * 0.6f); lineTo(mid.x + aHalf, mid.y - aHalf * 0.6f) }
                            else -> { moveTo(mid.x - aLen, mid.y); lineTo(mid.x + aHalf * 0.6f, mid.y - aHalf); lineTo(mid.x + aHalf * 0.6f, mid.y + aHalf) }
                        }
                        close()
                    }
                    drawPath(arrow, reticleColor)
                    mid
                }
                ScreeningStep.COVER -> {
                    drawCircle(colors.black, (1.4f * ppm).coerceIn(4.dp.toPx(), 8.dp.toPx()), l1Center)
                    drawCircle(ringColor, 2.dp.toPx(), l1Center)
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
                    ScreeningStep.COVER -> if (s.coverHolding) "保持：${s.coverMarks.lastOrNull()?.label.orEmpty()}"
                    else "动态遮盖 (${s.coverMarks.size}/${StrabismusProtocol.COVER_SEQUENCE.size}) · 下一步：${StrabismusProtocol.COVER_SEQUENCE.getOrNull(s.coverMarks.size)?.label.orEmpty()}"
                    ScreeningStep.FAR_FIXATION -> if (s.farWaiting) "越过手机看 6 米外目标，准备好后开始" else "越过手机看 6 米外 · ${s.secondsLeft} 秒"
                    else -> "盯住中央红绿准星 · ${s.secondsLeft} 秒"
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
