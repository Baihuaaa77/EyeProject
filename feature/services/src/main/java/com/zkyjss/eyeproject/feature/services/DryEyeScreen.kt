package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.designsystem.theme.testReady
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.rememberReducedMotion
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberBottom
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberStart
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.core.cartesian.data.columnSeries
import com.patrykandpatrick.vico.core.cartesian.data.lineSeries
import com.zkyjss.eyeproject.core.common.formatDistanceCm
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.util.screenHorizontalPaddingLarge
import com.zkyjss.eyeproject.core.ui.component.AiCardState
import com.zkyjss.eyeproject.core.ui.component.EyeButton
import com.zkyjss.eyeproject.core.ui.component.EyeButtonRole
import com.zkyjss.eyeproject.core.ui.component.EyeDisclosure
import com.zkyjss.eyeproject.core.ui.component.EyeText

/**
 * 干眼自测页：问卷 → 35 cm 准备 → 视标练习 → 自然眨眼 → 手动确认 → 持续睁眼（全程辨认视标）→ 结果。
 * 结果页可延长测试或闭眼休息 1 分钟后复测。
 */
@Composable
fun DryEyeScreen(
    onBack: () -> Unit,
    onEditSubject: (String?) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DryEyeTestViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val voice = remember(context) { ScreeningVoice(context) }
    val settings = rememberTestSettings()
    LaunchedEffect(settings.speechVolume, settings.speechRate) { voice.configure(settings.speechVolume, settings.speechRate) }
    val voiceEnabled = settings.speechEnabled
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var exitConfirmationOpen by rememberSaveable { mutableStateOf(false) }
    var helpOpen by rememberSaveable { mutableStateOf(false) }
    // 点击时立即暂停，避免弹窗首次绘制前继续消耗题目时限。
    val openHelp = { viewModel.setHelpPresented(true); helpOpen = true }
    val closeHelp = { helpOpen = false; viewModel.setHelpPresented(false) }
    DisposableEffect(viewModel) { onDispose { viewModel.setHelpPresented(false) } }
    if (helpOpen) TestHelpDialog(dryEyeHelp(state), closeHelp)

    WateringMusicEffect(
        active = state.playWateringMusic && settings.soundEnabled && !settingsOpen && !helpOpen && !exitConfirmationOpen,
        volume = settings.soundVolume,
    )
    TestFeedbackEffect(settings, voice, settingsOpen || helpOpen, viewModel::feedbackCues)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) viewModel.startMonitoring(lifecycleOwner) else viewModel.permissionDenied()
    }
    val ensureCamera: () -> Unit = {
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                viewModel.startMonitoring(lifecycleOwner)
            else permission.launch(Manifest.permission.CAMERA)
        }
    }
    LaunchedEffect(state.phase) { if (state.phase != DryEyePhase.Profile) ensureCamera() }
    // 视标真正画出后再回报，作答计时从此刻开始（与老视/斜视同一做法：两次帧回调后取单调钟）
    LaunchedEffect(state.trialVisible, state.trialId) {
        if (state.trialVisible) {
            withFrameNanos { }
            withFrameNanos { }
            viewModel.markTrialPresented(state.trialId, android.os.SystemClock.elapsedRealtime())
        }
    }
    val distance = distanceStatus(state.distanceCm, state.faceDetected, DryEyeProtocol.TARGET_DISTANCE_CM, DryEyeProtocol.DISTANCE_TOLERANCE_CM)
    // 与共用反馈门控一致：倒计时期间同样要求固定距离，光边和语音不能缺席。
    val distanceMatters = state.phase in setOf(DryEyePhase.Setup, DryEyePhase.FormalGuide, DryEyePhase.Countdown,
        DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.Open)
    // 干眼 35cm 浇水挑战：练习、自然眨眼与持续睁眼全阶段兼容点击、语音与手势三种作答方式
    val gestureActive = settings.gestureAnswersEnabled && !settingsOpen && !helpOpen && !exitConfirmationOpen && !state.paused &&
        state.phase in setOf(DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.Open)
    DisposableEffect(viewModel, gestureActive) {
        if (gestureActive) viewModel.startGestureAnswers()
        onDispose { if (gestureActive) viewModel.stopGestureAnswers() }
    }
    val voiceAnswer = rememberVoiceAnswer(
        active = !settingsOpen && !helpOpen && !state.paused &&
            state.phase in setOf(DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.Open),
        voice = voice,
        enabled = settings.answersEnabled,
    ) { command ->
        when (command) {
            is VoiceCommand.Direction -> viewModel.answer(command.direction, byVoice = true)
            VoiceCommand.Unsure -> viewModel.answer(-1, byVoice = true)
            else -> Unit
        }
    }
    val basePrompt = when (state.phase) {
        // 选人页不播报：页面标题已写明
        DryEyePhase.Profile -> ""
        DryEyePhase.Setup -> "戴眼镜，正对手机。"
        DryEyePhase.PracticeGuide -> guideCueDryEyePractice
        DryEyePhase.FormalGuide -> ScreeningInstructions.formalCue(state.naturalSeconds)
        DryEyePhase.OpenCue -> ScreeningInstructions.openTransitionSpeech
        DryEyePhase.Rest -> if (state.remainingSeconds <= 1) "请睁开眼睛" else DryEyeProtocol.restTipFor(state.remainingSeconds) ?: "请闭上眼睛休息"
        DryEyePhase.Result -> "干眼自测完成，快看看你的小芽吧"
        else -> state.qualityWarning ?: state.instruction
    }
    SpeakTestPrompts(voice, voiceEnabled && !settingsOpen && !helpOpen, basePrompt, distance.takeIf { distanceMatters })
    DisposableEffect(viewModel, voice) { onDispose { viewModel.stopMonitoring(); voice.close() } }
    // 测试期间窗口亮度固定为最高并保持常亮防黑屏
    DisposableEffect(context) {
        val window = (context as? Activity)?.window
        val old = window?.attributes?.screenBrightness
        window?.let {
            it.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            it.attributes = it.attributes.apply { screenBrightness = 1f }
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (window != null && old != null) window.attributes = window.attributes.apply { screenBrightness = old }
        }
    }
    DisposableEffect(lifecycleOwner, voice) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                voice.stop()
                val phase = viewModel.uiState.value.phase
                if (phase in setOf(DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.OpenCue, DryEyePhase.Open)) {
                    viewModel.pauseForBackground()
                } else if (phase != DryEyePhase.Result && phase != DryEyePhase.Profile && phase != DryEyePhase.Setup) {
                    viewModel.backToSetup()
                }
                viewModel.stopMonitoring()
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                val phase = viewModel.uiState.value.phase
                if (phase != DryEyePhase.Profile && phase != DryEyePhase.Result) ensureCamera()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val pageScroll = rememberScrollState()
    LaunchedEffect(state.phase) { pageScroll.scrollTo(0) }
    val running = state.phase in setOf(DryEyePhase.Practice, DryEyePhase.Countdown, DryEyePhase.Natural, DryEyePhase.OpenCue, DryEyePhase.Open, DryEyePhase.Rest)
    Box(modifier.fillMaxSize()) {
        TestSessionLayout("干眼自测", onBack, { settingsOpen = true }, running, onHelp = openHelp.takeUnless { state.phase == DryEyePhase.Profile || state.phase == DryEyePhase.Result }, progress = dryEyeProgress(state),
            onExitPromptChanged = { exitConfirmationOpen = it },
            scroll = pageScroll,
            preparing = state.phase in setOf(DryEyePhase.PracticeGuide, DryEyePhase.FormalGuide, DryEyePhase.OpenCue),
            actions = {
                when (state.phase) {
                    DryEyePhase.Setup -> TestActions("开始测试", viewModel::startTest, state.gateReady) {
                        if (!state.faceDetected) EyeButton("重试相机", EyeButtonRole.SECONDARY,
                            { viewModel.stopMonitoring(); ensureCamera() }, Modifier.fillMaxWidth())
                    }
                    DryEyePhase.PracticeGuide -> TestActions("准备好了", viewModel::confirmPracticeGuide)
                    DryEyePhase.FormalGuide -> TestActions("开始浇水挑战", viewModel::confirmFormalGuide, state.gateReady)
                    DryEyePhase.OpenCue -> TestActions("我明白了", viewModel::confirmOpenCue)
                    else -> Unit
                }
            },
            confirmExit = state.phase !in setOf(DryEyePhase.Profile, DryEyePhase.Setup, DryEyePhase.Result),
            status = {
                if (state.phase !in setOf(DryEyePhase.Profile, DryEyePhase.Setup, DryEyePhase.Rest, DryEyePhase.Result))
                    DistanceBanner(distance, compact = true)
            }) {
            if (!state.paused && state.phase in setOf(DryEyePhase.PracticeGuide, DryEyePhase.FormalGuide, DryEyePhase.OpenCue, DryEyePhase.Countdown)) {
                DryEyePreview(state, viewModel.cameraController, compact = true)
            }
            when (state.phase) {
                DryEyePhase.Profile -> {
                    val subjects by viewModel.subjects.collectAsStateWithLifecycle()
                    SubjectPicker(
                        kind = "DRY_EYE",
                        subjects = subjects,
                        selectedId = state.subject?.id,
                        onPick = viewModel::useSubject,
                        onEdit = onEditSubject,
                        onSkip = viewModel::skipProfile,
                        questions = {
                            state.subject?.let { subject -> PreTestQuestions("DRY_EYE", subject.id) { viewModel.confirmCheck(it) } }
                        },
                        guestQuestions = {
                            PreTestQuestions("DRY_EYE", "guest") { viewModel.confirmGuestCheck(it) }
                        },
                    )
                }
                DryEyePhase.Setup -> SetupGate(state, viewModel.cameraController)
                DryEyePhase.PracticeGuide -> {
                    TestGuide(GuideMotion.ACUITY, "视标练习 · 约 ${DryEyeProtocol.PRACTICE_SECONDS} 秒", guideCueDryEyePractice)
                }
                DryEyePhase.FormalGuide -> {
                    FormalGuideContent(state)
                }
                DryEyePhase.Countdown -> CountdownContent(state.instruction, state.remainingSeconds)
                DryEyePhase.OpenCue -> OpenEyeCue(state.instruction)
                DryEyePhase.Practice, DryEyePhase.Natural, DryEyePhase.Open -> {
                    TrialContent(state, voiceEnabled = voiceEnabled) { viewModel.answer(it) }
                }
                DryEyePhase.Rest -> RestContent(state)
                DryEyePhase.Result -> ResultContent(state, viewModel::startExtended, viewModel::startRestRetest, viewModel::restartAll,
                    rememberRecordExport(state.savedFile) { viewModel.engine.lastRecordJson },
                    viewModel.explanation.collectAsStateWithLifecycle().value, viewModel::explain)
            }
        }
        if (distanceMatters) DistanceEdgeGlow(distance.zone)
        if (state.paused) PauseDialog(state.pauseReason, state.gateReady, viewModel::resumeFromPause, preview = {
            DistanceBanner(distance, compact = true)
            DryEyePreview(state, viewModel.cameraController, compact = true)
        }) {
            viewModel.backToSetup("已结束，本次结果不计入")
        }
    }
    if (settingsOpen) TestSettingsPage(settings, voiceAnswer, { settingsOpen = false },
        speechAvailable = voice.available,
        showGestureAnswers = true,
        onStop = if (running) { { viewModel.backToSetup("已停止，本次结果不计入") } } else null,
    ) {
        EyeDisclosure("测量详情") {
            EyeText("距离 ${formatDistanceCm(state.distanceCm)}", style = LocalEyeTypography.current.bodySecondary)
            EyeText("环境光 ${state.lux?.let { "%.0f lux".format(it) } ?: "无传感器读数"}", style = LocalEyeTypography.current.bodySecondary)
            EyeText("已答 ${state.trialCount} 题 · 自然眨眼 ${state.phase1BlinkCount} 次 · 睁眼阶段眨眼 ${state.phase2BlinkCount} 次", style = LocalEyeTypography.current.bodySecondary)
        }
    }
}

internal val guideCueDryEyePractice = ScreeningInstructions.practiceCue

/** 准备页：小芽浇水挑战视觉 + 前置镜像摄像头对准视窗 + 35 cm 实时距离校准 + 开始测试门禁。 */
@Composable
internal fun SetupGate(
    state: DryEyeTestUiState,
    cameraController: com.zkyjss.eyeproject.core.camera.CameraController? = null,
) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    SproutSetupCard(
        // 为测距条和上下间距留出位置。
        modifier = Modifier.heightIn(max = alignmentArtworkHeight(reserved = 80.dp, minimum = 136.dp,
            aspect = ALIGNMENT_PREVIEW_ASPECT / previewScale(DryEyeProtocol.TARGET_DISTANCE_CM))),
        title = "戴眼镜",
        distanceCm = state.distanceCm,
        targetCm = DryEyeProtocol.TARGET_DISTANCE_CM,
        toleranceCm = DryEyeProtocol.DISTANCE_TOLERANCE_CM,
        faceDetected = state.faceDetected,
    )
    DryEyePreview(state, cameraController)
    DistanceBanner(distanceStatus(state.distanceCm, state.faceDetected, DryEyeProtocol.TARGET_DISTANCE_CM, DryEyeProtocol.DISTANCE_TOLERANCE_CM), compact = true)
    state.error?.let { EyeText(it, style = typography.body, color = colors.danger) }
}

@Composable
private fun DryEyePreview(state: DryEyeTestUiState, camera: com.zkyjss.eyeproject.core.camera.CameraController?, compact: Boolean = false) {
    HeadAlignmentGuide(state.faceDetected, state.faceCenterX, state.faceCenterY, state.headYawDeg, state.headPitchDeg,
        state.headRollDeg, cameraController = camera, targetCm = DryEyeProtocol.TARGET_DISTANCE_CM,
        referenceWidth = state.guideReferenceWidth, distanceReady = state.gateReady, compact = compact)
}

@Composable
private fun NoticeCard(text: String) {
    val colors = LocalEyeColors.current
    EyeText(
        text, style = LocalEyeTypography.current.body, color = colors.textPrimary,
        modifier = Modifier.fillMaxWidth().clip(EyeShapes.medium).background(colors.accentSoft).padding(14.dp)
    )
}

/** 正式说明：两段 35 cm 浇水挑战由用户确认转段，先讲清楚再开始。 */
@Composable
private fun FormalGuideContent(state: DryEyeTestUiState) {
    val colors = LocalEyeColors.current
    if (state.afterRest) NoticeCard("休息结束，准备复测")
    TestGuide(
        GuideMotion.BLINK,
        "${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()}cm 浇水挑战 · ${state.naturalSeconds} 秒 + ${DryEyeProtocol.OPEN_SECONDS} 秒",
        ScreeningInstructions.formalCue(state.naturalSeconds),
    )
    state.error?.let { EyeText(it, style = LocalEyeTypography.current.body, color = colors.danger) }
}

@Composable
private fun CountdownContent(instruction: String, seconds: Int) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    // 每一秒环从满到空走一圈，数字缩放淡入；系统移除动画时保持静止。
    val reduced = rememberReducedMotion()
    val sweep = remember { Animatable(1f) }
    LaunchedEffect(seconds) {
        if (reduced) sweep.snapTo(1f) else {
            sweep.snapTo(1f)
            sweep.animateTo(0f, tween(1_000, easing = LinearEasing))
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        TimerRing(progress = { sweep.value }, Modifier.size(168.dp)) {
            AnimatedContent(
                targetState = seconds,
                transitionSpec = {
                    if (reduced) EnterTransition.None togetherWith ExitTransition.None
                    else (scaleIn(tween(EyeMotion.MEDIUM, easing = EyeMotion.Standard), initialScale = 0.6f) + fadeIn(tween(EyeMotion.SHORT))) togetherWith
                        (scaleOut(tween(EyeMotion.SHORT), targetScale = 1.3f) + fadeOut(tween(EyeMotion.SHORT)))
                },
                label = "倒计时数字",
            ) { value -> EyeText(text = "$value", style = typography.headline.copy(fontSize = 64.sp), color = colors.primary) }
        }
        EyeText(text = instruction, style = typography.subtitle, color = colors.textPrimary, textAlign = TextAlign.Center)
    }
}

/** 圆环计时：浅色底环 + 主色进度弧，中间放读数。 */
@Composable
private fun TimerRing(progress: () -> Float, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = LocalEyeColors.current
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 8.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(colors.neutralSoft, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            drawArc(colors.primary, -90f, 360f * progress().coerceIn(0f, 1f), false, Offset(inset, inset), arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round))
        }
        content()
    }
}

/** 干眼练习与正式两阶段：统一采用小芽浇水挑战舞台（E 字周围环绕四向箭头，答对浇水成长 / 答错水滴蒸发）。 */
@Composable
internal fun TrialContent(state: DryEyeTestUiState, voiceEnabled: Boolean = true, onAnswer: (Int) -> Unit) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    val phaseLabel = when (state.phase) {
        DryEyePhase.Practice -> "热身浇水"
        DryEyePhase.Open -> "持续睁眼"
        else -> "自然眨眼"
    }
    val headline = when (state.phase) {
        DryEyePhase.Practice -> "热身练习 · ${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()}cm 看清 E 字"
        DryEyePhase.Open -> "稳住睁眼 · ${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()}cm 看清 E 字"
        else -> "第一关 | ${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()}cm 看清 E 字"
    }
    val blinkCount = if (state.phase == DryEyePhase.Open) state.phase2BlinkCount else state.phase1BlinkCount
    val size = with(LocalDensity.current) { state.optotypePx.toDp() }
    TestStageCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                EyeText(
                    phaseLabel,
                    style = typography.subtitle,
                    color = if (state.phase == DryEyePhase.Open) colors.warning else colors.primary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.phase != DryEyePhase.Practice) {
                        EyeText("已眨眼 $blinkCount 次", style = typography.caption, color = colors.textSecondary)
                    }
                    EyeText("剩余 ${state.remainingSeconds} 秒", style = typography.subtitle, color = colors.textPrimary)
                }
            }
            SproutWateringAnswerPad(
                direction = state.direction,
                size = size,
                visible = state.trialVisible,
                stageBadge = if (state.gateReady) "${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()}cm 保持稳定" else "${DryEyeProtocol.TARGET_DISTANCE_CM.toInt()}cm 校准中",
                targetDistanceCm = DryEyeProtocol.TARGET_DISTANCE_CM,
                distanceInRange = state.gateReady,
                stageHeadline = headline,
                correctCount = state.correctCount,
                wrongCount = state.wrongCount,
                lastAnswerCorrect = state.lastAnswerCorrect,
                gesture = state.gestureFeedback,
                belowStimulus = { TrialTimer(state.trialId, state.trialVisible) },
                onAnswer = onAnswer,
            )
            TestNotice(state.qualityWarning)
        }
    }
}

/** 每题限时条：随题目重置。 */
@Composable
private fun TrialTimer(trialId: Int, visible: Boolean) {
    val colors = LocalEyeColors.current
    val remaining = remember { Animatable(1f) }
    LaunchedEffect(trialId, visible) {
        if (visible) {
            remaining.snapTo(1f)
            remaining.animateTo(0f, tween(DryEyeProtocol.TRIAL_TIMEOUT_MS.toInt(), easing = LinearEasing))
        } else remaining.snapTo(0f)
    }
    LinearProgressIndicator(
        progress = { remaining.value },
        modifier = Modifier.fillMaxWidth().height(4.dp).clip(EyeShapes.small),
        color = colors.accent,
        trackColor = colors.neutralSoft,
    )
}

@Composable
private fun RestContent(state: DryEyeTestUiState) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    val remaining by animateFloatAsState(1f - state.progressFraction, tween(250, easing = LinearEasing), label = "休息剩余")
    val tip = DryEyeProtocol.restTipFor(state.remainingSeconds) ?: "轻轻闭眼，倒计时结束再睁眼"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        EyeText("闭眼休息", style = typography.title, color = colors.textPrimary)
        TimerRing(progress = { remaining }, Modifier.size(184.dp)) {
            EyeText("${state.remainingSeconds}", style = typography.headline.copy(fontSize = 56.sp), color = colors.primary)
        }
        EyeText(tip, style = typography.body, color = colors.textSecondary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ResultContent(
    state: DryEyeTestUiState,
    onExtend: () -> Unit,
    onRest: () -> Unit,
    onRestart: () -> Unit,
    onExport: (() -> Unit)? = null,
    aiCard: AiCardState? = null,
    onExplain: (Boolean) -> Unit = {},
) {
    val colors = LocalEyeColors.current
    val report = ResultReports.dryEye(state) ?: return
    ResultReportView(
        report, onExport, aiCard = aiCard, onExplain = onExplain, saveError = state.saveError,
        topBanner = { SproutBloomResultCard("干眼自测完成", report) },
        actions = {
        if (state.canExtend) {
            EyeButton("延长测试（3 分钟）", EyeButtonRole.SECONDARY, onExtend, Modifier.fillMaxWidth())
        }
        if (state.canRestRetest) {
            EyeButton("闭眼休息 1 分钟后再测", EyeButtonRole.SECONDARY, onRest, Modifier.fillMaxWidth())
        }
        EyeButton("重新检测", EyeButtonRole.PRIMARY, onRestart, Modifier.fillMaxWidth())
    }) {
        DataPanel("眨眼分布") {
            EyeText("自然眨眼", style = LocalEyeTypography.current.bodySecondary, color = colors.textSecondary)
            BlinkDistributionChart(state.phase1Blinks, state.naturalSeconds, bucketSeconds = if (state.naturalSeconds > 60) 15 else 5)
            EyeText("坚持睁眼", style = LocalEyeTypography.current.bodySecondary, color = colors.textSecondary)
            BlinkDistributionChart(state.phase2Blinks, DryEyeProtocol.OPEN_SECONDS, bucketSeconds = 5)
        }
        if (state.distanceSamples.size >= 2) DataPanel("测试距离") { DistanceChart(samples = state.distanceSamples) }
    }
}

/** 眨眼时间分布：按桶计数柱状图。 */
@Composable
private fun BlinkDistributionChart(blinks: List<Float>, phaseSeconds: Int, bucketSeconds: Int) {
    val colors = LocalEyeColors.current
    val modelProducer = remember { CartesianChartModelProducer() }

    LaunchedEffect(blinks, phaseSeconds, bucketSeconds) {
        val bucketCount = (phaseSeconds + bucketSeconds - 1) / bucketSeconds
        val counts = IntArray(bucketCount)
        blinks.forEach { t ->
            val idx = (t / bucketSeconds).toInt().coerceIn(0, bucketCount - 1)
            counts[idx]++
        }
        modelProducer.runTransaction {
            columnSeries {
                series(
                    x = (0 until bucketCount).map { (it * bucketSeconds).toDouble() },
                    y = counts.map { it.toDouble() },
                )
            }
        }
    }

    ProvideVicoTheme(
        rememberM3VicoTheme(lineColor = colors.primary, textColor = colors.textSecondary)
    ) {
        CartesianChartHost(
            chart = rememberCartesianChart(
                rememberColumnCartesianLayer(),
                startAxis = VerticalAxis.rememberStart(
                    valueFormatter = CartesianValueFormatter { _, value, _ -> "${value.toInt()}次" }
                ),
                bottomAxis = HorizontalAxis.rememberBottom(
                    valueFormatter = CartesianValueFormatter { _, value, _ -> "${value.toInt()}s" }
                ),
                getXStep = { bucketSeconds.toDouble() },
            ),
            modelProducer = modelProducer,
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp),
        )
    }
}

/** 观测距离曲线（全程）。 */
@Composable
private fun DistanceChart(samples: List<DryEyeDistanceSample>) {
    if (samples.size < 2) return
    val colors = LocalEyeColors.current
    val modelProducer = remember { CartesianChartModelProducer() }

    LaunchedEffect(samples) {
        modelProducer.runTransaction {
            lineSeries {
                series(
                    x = samples.map { it.tSec.toDouble() },
                    y = samples.map { it.cm.toDouble() },
                )
            }
        }
    }

    ProvideVicoTheme(
        rememberM3VicoTheme(lineColor = colors.primary, textColor = colors.textSecondary)
    ) {
        CartesianChartHost(
            chart = rememberCartesianChart(
                rememberLineCartesianLayer(),
                startAxis = VerticalAxis.rememberStart(
                    valueFormatter = CartesianValueFormatter { _, value, _ -> "${value.toInt()}cm" }
                ),
                bottomAxis = HorizontalAxis.rememberBottom(
                    valueFormatter = CartesianValueFormatter { _, value, _ -> "${value.toInt()}s" }
                ),
            ),
            modelProducer = modelProducer,
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp),
        )
    }
}

/** 供本地界面检查渲染干眼报告（无按钮回调）。 */
@Composable
internal fun DryEyeResultForTest(state: DryEyeTestUiState) = ResultContent(state, onExtend = {}, onRest = {}, onRestart = {})

/** 供本地界面检查渲染倒计时与闭眼休息计时环。 */
@Composable
internal fun DryEyeTimerForTest(state: DryEyeTestUiState) =
    if (state.phase == DryEyePhase.Rest) RestContent(state) else CountdownContent(state.instruction, state.remainingSeconds)

/** 暂停时遮住答题区域，恢复前保留原进度。 */
@Composable
internal fun PauseDialog(reason: String?, ready: Boolean, onResume: () -> Unit,
                         preview: (@Composable () -> Unit)? = null, onStop: () -> Unit) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    Column(Modifier.fillMaxSize().background(colors.appBackground)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        .navigationBarsPadding().screenHorizontalPaddingLarge()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            EyeText("测试已暂停", style = typography.title, color = colors.textPrimary)
            if (preview != null) preview() else GuideIllustration(GuideMotion.POSTURE, "正对手机")
            EyeText(if (ready) "可以继续了" else reason ?: "请正对手机",
                style = typography.subtitle, color = if (ready) colors.testReady else colors.warning, textAlign = TextAlign.Center)
        }
        TestActions("继续测试", onResume, ready) {
            EyeButton("结束测试", EyeButtonRole.SECONDARY, onStop, Modifier.fillMaxWidth())
        }
    }
}
