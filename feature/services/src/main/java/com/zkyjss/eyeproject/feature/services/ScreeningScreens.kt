package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.designsystem.theme.testReady
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import android.os.SystemClock
import kotlinx.coroutines.isActive
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import com.zkyjss.eyeproject.core.ui.component.EyeDisclosure
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeControlSizes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zkyjss.eyeproject.core.ui.component.EyeOptionRow
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.util.screenHorizontalPaddingLarge
import com.zkyjss.eyeproject.core.ui.component.EyeButton
import com.zkyjss.eyeproject.core.ui.component.EyeButtonRole
import com.zkyjss.eyeproject.core.ui.component.EyeGlyph
import com.zkyjss.eyeproject.core.ui.component.EyeText as BaseEyeText
import com.zkyjss.eyeproject.core.ui.component.drawFixationTarget
import com.zkyjss.eyeproject.core.designsystem.theme.LightEyeColors

@Composable
fun PresbyopiaScreen(onBack: () -> Unit, onEditSubject: (String?) -> Unit, modifier: Modifier = Modifier, viewModel: ScreeningTestViewModel = hiltViewModel()) {
    ScreeningScreen(ScreeningKind.PRESBYOPIA, onBack, onEditSubject, modifier, viewModel)
}

@Composable
fun StrabismusScreen(onBack: () -> Unit, onEditSubject: (String?) -> Unit, modifier: Modifier = Modifier, viewModel: ScreeningTestViewModel = hiltViewModel()) {
    ScreeningScreen(ScreeningKind.STRABISMUS, onBack, onEditSubject, modifier, viewModel)
}

@Composable
private fun ScreeningScreen(kind: ScreeningKind, onBack: () -> Unit, onEditSubject: (String?) -> Unit, modifier: Modifier, viewModel: ScreeningTestViewModel) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val pageScroll = rememberScrollState()
    LaunchedEffect(s.step, s.guidePending, s.glassesCheckPending, s.pushStage, s.visionEye, s.resolutionAdvancePending) { pageScroll.scrollTo(0) }
    val voice = remember(context) { ScreeningVoice(context) }
    val settings = rememberTestSettings()
    LaunchedEffect(settings.speechVolume, settings.speechRate) { voice.configure(settings.speechVolume, settings.speechRate) }
    val voiceEnabled = settings.speechEnabled
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var helpOpen by rememberSaveable { mutableStateOf(false) }
    // 点击时立即暂停，避免弹窗首次绘制前继续消耗题目时限。
    val openHelp = { viewModel.setHelpPresented(true); helpOpen = true }
    val closeHelp = { helpOpen = false; viewModel.setHelpPresented(false) }
    DisposableEffect(viewModel) { onDispose { viewModel.setHelpPresented(false) } }
    if (helpOpen) TestHelpDialog(screeningHelp(s), closeHelp)

    TestFeedbackEffect(settings, voice, settingsOpen || helpOpen, viewModel::feedbackCues)
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startCamera(owner) else viewModel.cameraPermissionDenied()
    }
    val ensureCamera: () -> Unit = {
        if (owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            viewModel.startCamera(owner)
        } else cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }
    val retryCamera: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            viewModel.retryCamera(owner)
        } else cameraPermission.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(kind) { viewModel.configure(kind) }
    LaunchedEffect(owner, s.step) {
        if (s.step == ScreeningStep.ENVIRONMENT) ensureCamera()
    }
    LaunchedEffect(s.trialVisible, s.trialId) {
        if (s.trialVisible) {
            withFrameNanos { }
            withFrameNanos { }
            viewModel.markTrialPresented(s.trialId, android.os.SystemClock.elapsedRealtime())
        }
    }
    val voicePrompt = when (s.step) {
        // 选人页不播报：页面标题已写明，开口就问「这次测谁」显得突兀
        ScreeningStep.PROFILE -> ""
        ScreeningStep.ENVIRONMENT -> if (kind == ScreeningKind.PRESBYOPIA) "请正对屏幕，保持约四十厘米。" else "请正对屏幕，保持约三十三厘米。"
        ScreeningStep.NEAR_VISION -> if (s.nearAwaitingEyeReady || !s.presbyopiaCoverReady) s.coverPreparationCue() else "看 E 选方向。"
        ScreeningStep.PUSH_UP -> if (s.pushStage == PushStage.READY) s.coverPreparationCue()
            else "看着E，慢慢移近。模糊后停一下，仍看不清就点按。"
        // 67 cm 语音明确提示可跳过；50 / 33 cm 提示双眼同时观看。
        ScreeningStep.DISTANCE_CURVE -> if ((PresbyopiaProtocol.CURVE_DISTANCES.getOrNull(s.curveIndex) ?: 0f) >= 60f)
            "当前测六十七厘米，双眼同时观看。如果手臂够不到，可以点击“跳过六十七厘米检查”，直接测五十和三十三厘米。"
            else "双眼同时观看，不需要遮眼。停稳后视标会自动出现，请选择开口方向。"
        ScreeningStep.FLIPPER -> if (s.flipperCheck) "先确认两个距离都能看清。停稳后视标会自动出现，请选择开口方向。" else "停稳后视标会自动出现，请选择开口方向。"
        ScreeningStep.FIXATION -> "请盯住中央的星光小萤火虫，保持三十三厘米不动。"
        ScreeningStep.FAR_FIXATION -> if (s.farWaiting) FAR_WAIT_PROMPT else "请越过手机看六米外的目标，头和手机不动。"
        ScreeningStep.COVER -> coverSpokenPrompt(s)
        ScreeningStep.PURSUIT -> "请只用眼睛跟随飞舞的萤火虫，头不要动。"
        ScreeningStep.RESULT -> "测试完成，请查看结果。"
    }
    val guidance = screeningGuidance(s)
    val distance = s.screeningDistanceStatus()
    val guidanceDistance = distance?.takeUnless { it.minimumOnly || (s.guidePending && !s.alignmentDistanceRequired) }
    var voiceAnswersForThisTest by rememberSaveable { mutableStateOf(false) }
    var exitConfirmationOpen by rememberSaveable { mutableStateOf(false) }
    val gestureActive = settings.gestureAnswersEnabled && !settingsOpen && !helpOpen && !exitConfirmationOpen && kind == ScreeningKind.PRESBYOPIA &&
        s.step.acceptsGestureDirection() && !s.guidePending && !s.nearAwaitingEyeReady && !s.stabilityInterrupted
    DisposableEffect(viewModel, gestureActive) {
        if (gestureActive) viewModel.startGestureAnswers()
        onDispose { if (gestureActive) viewModel.stopGestureAnswers() }
    }
    val lostPushDistance = s.step == ScreeningStep.PUSH_UP && s.pushStage == PushStage.APPROACH && !s.pushDistanceReady
    val retryPush = s.step == ScreeningStep.PUSH_UP && s.pushStage == PushStage.READY && s.pushDistanceRetry
    // 失距与恢复时立即打断上一条指令，避免一边提示拿远一边还在播“慢慢移近”。
    LaunchedEffect(lostPushDistance, retryPush) {
        if (s.step == ScreeningStep.PUSH_UP && !s.guidePending) voice.stop()
    }
    val voiceActive = voiceAnswersForThisTest && !s.guidePending && !lostPushDistance && s.step in setOf(
        ScreeningStep.NEAR_VISION, ScreeningStep.FLIPPER, ScreeningStep.DISTANCE_CURVE, ScreeningStep.PUSH_UP)
    val voiceAnswer = rememberVoiceAnswer(voiceActive && !settingsOpen && !helpOpen, voice, settings.answersEnabled) { command ->
        val st = viewModel.state.value
        when {
            st.step == ScreeningStep.PUSH_UP -> when (command) {
                VoiceCommand.Blur -> viewModel.markPushBlur()
                VoiceCommand.Ready -> viewModel.startPushTrial()
                else -> Unit
            }
            st.step == ScreeningStep.NEAR_VISION && st.nearAwaitingEyeReady ->
                if (command == VoiceCommand.Ready) viewModel.readyForNearEye()
            command is VoiceCommand.Direction -> viewModel.answer(command.direction, byVoice = true)
            command == VoiceCommand.Unsure -> viewModel.answer(-1, byVoice = true)
        }
    }
    // 引导与告警优先于距离提醒，距离提醒优先于其余提示。
    val urgent = when {
        s.stabilityInterrupted -> s.stabilityReason
        s.guidePending -> screeningGuideText(s)
        s.resolutionAdvancePending -> s.nearStopReason
        lostPushDistance -> ScreeningInstructions.pushDistanceLost
        retryPush -> ScreeningInstructions.pushRetry
        else -> s.gazeWarning ?: s.warning ?: s.presbyopiaCoverHint
    }
    val basePrompt = urgent ?: guidance?.takeUnless { it == "保持稳定" || it.startsWith("太近") || it.startsWith("太远") || it.startsWith("请移动到") || it == "请正对屏幕" }
        ?: voicePrompt
    SpeakTestPrompts(
        voice, voiceEnabled && !settingsOpen && !helpOpen, basePrompt,
        guidanceDistance, allowDistanceReminder = !s.stabilityInterrupted && (kind == ScreeningKind.STRABISMUS || urgent == null),
    )
    DisposableEffect(viewModel, voice) { onDispose { viewModel.stopCamera(); voice.close() } }
    DisposableEffect(kind, context) {
        val window = (context as? Activity)?.window
        val oldBrightness = window?.attributes?.screenBrightness
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.attributes = window.attributes.apply { screenBrightness = 1f }
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (window != null && oldBrightness != null) {
                window.attributes = window.attributes.apply { screenBrightness = oldBrightness }
            }
        }
    }
    DisposableEffect(owner, voice) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                voice.stop()
                viewModel.pauseForBackground()
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                if (viewModel.state.value.step == ScreeningStep.ENVIRONMENT) ensureCamera()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val activeTest = !s.guidePending && s.step !in setOf(ScreeningStep.PROFILE, ScreeningStep.ENVIRONMENT, ScreeningStep.RESULT)
    val gazeTask = activeTest && s.step in setOf(ScreeningStep.FIXATION, ScreeningStep.FAR_FIXATION,
        ScreeningStep.COVER, ScreeningStep.PURSUIT)
    val opticTask = activeTest && !gazeTask
    val coverWaitingUi = (s.step == ScreeningStep.NEAR_VISION && !s.resolutionAdvancePending &&
        (s.nearAwaitingEyeReady || !s.presbyopiaCoverReady || s.nearRetryRequired)) ||
        (s.step == ScreeningStep.PUSH_UP && s.pushStage == PushStage.READY)
    val notice = if (coverWaitingUi || lostPushDistance) null else s.gazeWarning ?: s.warning ?: guidance?.takeUnless {
        it == "保持稳定" || it == "慢慢移近" || it.startsWith("太近") || it.startsWith("太远") || it.startsWith("请移动到") ||
            it.startsWith("保持遮住") || (distance != null && it == "请正对屏幕")
    }
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    Box(modifier.fillMaxSize()) {
        if (gazeTask && s.step in setOf(ScreeningStep.FIXATION, ScreeningStep.FAR_FIXATION, ScreeningStep.COVER)) StrabismusDarkSession(s, viewModel, { viewModel.stopCamera(); onBack() }, { settingsOpen = true }, openHelp) {
            distance?.let { DistanceBanner(it, compact = true, singleLine = true) }
        } else TestSessionLayout(
            title = if (kind == ScreeningKind.PRESBYOPIA) "老视自测" else "眼位自测",
            onBack = { viewModel.stopCamera(); onBack() }, onSettings = { settingsOpen = true },
            preparing = s.guidePending || coverWaitingUi || s.resolutionAdvancePending,
            actions = { ScreeningActions(s, viewModel, retryCamera) },
            centered = activeTest, onHelp = openHelp.takeUnless { s.step == ScreeningStep.PROFILE || s.step == ScreeningStep.RESULT }, scroll = pageScroll, progress = screeningProgress(s),
            onExitPromptChanged = { exitConfirmationOpen = it },
            confirmExit = s.step !in setOf(ScreeningStep.PROFILE, ScreeningStep.ENVIRONMENT, ScreeningStep.RESULT),
            // 仅正式追视时固定在下方，引导页由前摄组件统一显示。
            statusAtBottom = kind == ScreeningKind.STRABISMUS,
            diagnosticSaved = kind == ScreeningKind.STRABISMUS,
            // 注视类任务里距离条固定为单行，文字变化不改变高度，避免挤动画布
            status = {
                if (activeTest && !coverWaitingUi && !s.resolutionAdvancePending) {
                    distance?.let { DistanceBanner(it, compact = true, singleLine = gazeTask) }
                }
            },
            // 视标类任务（近视力、移近法、多距离视力、翻转拍）：提示浮在上方淡入，不把视标卡片往下挤
            overlay = { if (opticTask && !s.resolutionAdvancePending) TestNoticeOverlay(notice) },
        ) {
            // 注视类任务的提示位放在舞台下方：舞台紧贴顶部，提示出现与否不挪动目标
            if (!gazeTask && !opticTask) TestNotice(notice.takeIf { !s.guidePending })
            if (s.guidePending || s.resolutionAdvancePending) {
                ScreeningPreview(s, viewModel, compact = true)
            }
            if (s.guidePending && s.glassesCheckPending) {
                GlassesCheckContent(PresbyopiaIntake.glassesCheck(s.fields))
            } else if (s.guidePending && s.step.hasAlignmentPreview) {
                AlignmentGuide(s)
            } else if (s.guidePending) {
                TestGuide(guideMotion(s.step, s.fields), stepTitle(s.step), screeningGuideText(s))
            } else if (s.resolutionAdvancePending) {
                TestStepCue(EyeGlyph.EYE, "本轮完成", "已测到手机能显示的最小视标")
            } else if (coverWaitingUi) {
                CoverPreparation(s, viewModel)
            } else when (s.step) {
                ScreeningStep.PROFILE -> {
                    if (kind == ScreeningKind.STRABISMUS) EyeText("视频只存本机，可在测试记录回看、导出。", style = LocalEyeTypography.current.bodySecondary, color = LocalEyeColors.current.textSecondary)
                    ProfileContent(kind, s, viewModel, onEditSubject)
                }
                ScreeningStep.ENVIRONMENT -> EnvironmentContent(kind, s, viewModel)
                ScreeningStep.NEAR_VISION -> VisionContent(s, viewModel)
                ScreeningStep.PUSH_UP -> PushUpContent(s, viewModel)
                ScreeningStep.DISTANCE_CURVE -> CurveContent(s, viewModel)
                ScreeningStep.FLIPPER -> FlipperContent(s, viewModel)
                ScreeningStep.FIXATION -> FixationContent(s, viewModel)
                ScreeningStep.FAR_FIXATION -> FarFixationContent(s, viewModel::startFarCountdown)
                ScreeningStep.COVER -> CoverContent(s, viewModel)
                ScreeningStep.PURSUIT -> PursuitContent(s, viewModel)
                ScreeningStep.RESULT -> ScreeningResultContent(s, viewModel)
            }
            if (gazeTask) TestNoticeSlot(notice)

        }
        distance?.let { DistanceEdgeGlow(it.zone) }
        if (s.pausedForBackground) {
            PauseDialog(
                reason = "刚才切到后台或息屏，当前测试进度已保留。",
                ready = true,
                onResume = {
                    ensureCamera()
                    viewModel.resumeFromBackground()
                },
                onStop = { viewModel.interruptTest() },
            )
        }
    }
    if (settingsOpen) TestSettingsPage(settings, voiceAnswer, { settingsOpen = false }, speechAvailable = voice.available,
        showGestureAnswers = kind == ScreeningKind.PRESBYOPIA) {
        if (kind == ScreeningKind.PRESBYOPIA) {
            com.zkyjss.eyeproject.core.ui.component.EyeSwitchRow("本次使用语音作答",
                voiceAnswersForThisTest && settings.answersEnabled, { voiceAnswersForThisTest = it },
                enabled = settings.answersEnabled)
        }
        EyeDisclosure("测量详情") {
            EyeText(s.trackingStatus, typography.bodySecondary, colors.textSecondary)
            EyeText("图像 ${s.cameraSourceWidth}×${s.cameraSourceHeight} · 分析 %.1f 帧/秒".format(s.analysisFps),typography.bodySecondary,colors.textSecondary)
            EyeText("距离 ${if (!lostPushDistance && s.distanceCm > 0f) "%.1f cm".format(s.distanceCm) else "—"} · 光照 ${lightingLabel(s)}", typography.bodySecondary, colors.textSecondary)
            s.headPose?.let { EyeText("头姿 偏航 %.0f° · 俯仰 %.0f° · 翻滚 %.0f°".format(it.yawDeg, it.pitchDeg, it.rollDeg), typography.bodySecondary, colors.textSecondary) }
            if (kind == ScreeningKind.STRABISMUS) EyeText(s.opticalStatus, typography.bodySecondary, colors.textSecondary)
            if (s.step == ScreeningStep.PUSH_UP) EyeText("已记录：${s.nearPoints.joinToString("、") { "%.1f cm".format(it.distanceCm) }.ifEmpty { "—" }}", typography.bodySecondary, colors.textSecondary)
        }
    }
}

private fun lightingLabel(s: ScreeningState): String = when {
    s.lux != null -> "%.0f lux".format(s.lux)
    s.lightSensorAvailable == false && s.cameraBrightness != null ->
        "画面相对亮度 %.0f/255（设备无 lux 传感器）".format(s.cameraBrightness)
    s.cameraBrightness != null -> "画面相对亮度 %.0f/255（lux 暂无读数）".format(s.cameraBrightness)
    s.lightSensorAvailable == false -> "无光线传感器，等待画面亮度"
    else -> "读取中"
}

/** 开始页：先选「这次测谁」（资料在「我的」维护），选好人后回答测前快问（老视为决定检查路径的戴镜问卷）。 */
@Composable
internal fun ProfileContent(kind: ScreeningKind, s: ScreeningState, vm: ScreeningTestViewModel, onEditSubject: (String?) -> Unit) {
    val subjects by vm.subjects.collectAsStateWithLifecycle()
    SubjectPicker(kind.name, subjects, s.subject?.id, vm::useSubject, onEditSubject, vm::skipProfile, questions = {
    if (PreTestCheck.needed(kind.name)) s.subject?.let { subject ->
        PreTestQuestions(kind.name, subject.id, PreTestCheck.clean(kind.name, s.fields)) { vm.confirmCheck(it) }
    }
    })
}

@Composable
private fun ScreeningActions(s: ScreeningState, vm: ScreeningTestViewModel, retryCamera: () -> Unit) {
    val waitingForDistance = s.alignmentDistanceRequired && !s.alignmentDistanceReady
    when {
        s.guidePending && s.glassesCheckPending ->
            TestActions(PresbyopiaIntake.glassesCheck(s.fields).button, vm::confirmGlasses)
        s.guidePending && (s.step.hasAlignmentPreview || s.step == ScreeningStep.PURSUIT) -> TestActions(
            "我明白了，现在开始", vm::confirmGuide, enabled = !waitingForDistance,
        ) {
            if (waitingForDistance) BaseEyeText(s.alignmentDistanceCue(), style = LocalEyeTypography.current.body,
                color = LocalEyeColors.current.textPrimary, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        s.guidePending -> TestActions(
            if (waitingForDistance) s.alignmentDistanceCue() else "准备好了",
            vm::confirmGuide, enabled = !waitingForDistance,
        ) {
            if (s.step == ScreeningStep.DISTANCE_CURVE && s.curveIndex == 0) SkipCurve67(vm)
            if (s.step == ScreeningStep.FLIPPER) {
                EyeButton("跳过，查看结果", EyeButtonRole.SECONDARY, vm::skipFlipper, Modifier.fillMaxWidth())
            }
        }
        s.step == ScreeningStep.DISTANCE_CURVE && s.curveIndex == 0 && !s.resolutionAdvancePending -> SkipCurve67(vm)
        s.resolutionAdvancePending -> TestActions("继续下一轮", vm::advanceAfterDisplayLimit)
        s.step == ScreeningStep.ENVIRONMENT ->
            TestActions("开始测试", vm::begin, !waitingForDistance && s.faceDetected && s.distanceCm > 0f) {
                if (s.cameraFrames == 0 || !s.faceDetected || s.distanceCm <= 0f) {
                    EyeButton("重试相机", EyeButtonRole.SECONDARY, retryCamera, Modifier.fillMaxWidth())
                }
            }
        s.step == ScreeningStep.PUSH_UP && s.pushStage == PushStage.READY ->
            PushReadyActions(s, vm::startPushTrial, vm::skipPushUp)
        s.step == ScreeningStep.NEAR_VISION && !s.resolutionAdvancePending && s.nearRetryRequired &&
            s.presbyopiaCoverReady && !s.nearAwaitingEyeReady -> TestActions("重做本题", vm::retryNearQuestion)
    }
}

@Composable
internal fun PushReadyActions(s: ScreeningState, onStart: () -> Unit, onSkip: () -> Unit) {
    TestActions(
        if (s.pushDistanceRetry) "重测本次" else "开始第 ${s.pushRound()} 次",
        onStart, enabled = s.presbyopiaCoverReady && s.distanceCm >= PresbyopiaProtocol.PUSH_START_MIN_CM,
    ) {
        if (s.pushDistanceRetry) {
            TestNotice(ScreeningInstructions.pushRetry)
            EyeButton("跳过移近", EyeButtonRole.SECONDARY, onSkip, Modifier.fillMaxWidth())
        }
    }
}

private fun ScreeningState.pushRound() =
    (nearPoints.count { it.eye == visionEye } + 1).coerceAtMost(PresbyopiaProtocol.PUSH_REPEATS)

/** 开始前或换眼时只呈现当前动作。未露出双眼时优先完成相机校准。 */
@Composable
private fun CoverPreparation(s: ScreeningState, vm: ScreeningTestViewModel) {
    val moving = s.step == ScreeningStep.PUSH_UP
    val cue = s.coverPreparationCue()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (moving) {
            SproutPushUpReadyCard(
                roundText = "${s.visionEye.label} · 第 ${s.pushRound()}/${PresbyopiaProtocol.PUSH_REPEATS} 次",
                cueText = cue,
                distanceCm = s.distanceCm,
                minStartCm = PresbyopiaProtocol.PUSH_START_MIN_CM,
                coverReady = s.presbyopiaCoverReady,
            )
        } else SproutCoverWaitCard(hint = cue)
        HeadAlignmentGuide(
            faceDetected = s.faceDetected || s.distanceCm > 0f,
            faceCenterX = s.faceCenterX,
            faceCenterY = s.faceCenterY,
            yawDeg = s.headPose?.yawDeg,
            pitchDeg = s.headPose?.pitchDeg,
            rollDeg = s.headPose?.rollDeg,
            cameraController = vm.cameraController,
            monocularEye = s.visionEye.takeUnless { it == VisionEye.BOTH },
            coverReady = s.presbyopiaCoverReady,
            referenceWidth = s.guideReferenceWidth,
            distance = s.screeningDistanceStatus(),
            yawLimit = if (moving) 25f else 20f,
            pitchLimit = if (moving) 25f else 20f,
        )
    }
}

@Composable
private fun EnvironmentContent(kind: ScreeningKind, s: ScreeningState, vm: ScreeningTestViewModel) {
    val aspect = ALIGNMENT_PREVIEW_ASPECT / DistanceGuide.outlineScale(
        if (kind == ScreeningKind.PRESBYOPIA) PresbyopiaProtocol.NEAR_DISTANCE_CM else StrabismusProtocol.DISTANCE_CM,
        s.guideReferenceWidth,
    )
    if (kind == ScreeningKind.PRESBYOPIA) {
        SproutSetupCard(
            modifier = Modifier.heightIn(max = alignmentArtworkHeight(reserved = 108.dp, minimum = 108.dp, aspect = aspect)),
            title = "近视力浇水挑战",
            distanceCm = s.distanceCm,
            targetCm = PresbyopiaProtocol.NEAR_DISTANCE_CM,
            toleranceCm = PresbyopiaProtocol.DISTANCE_TOLERANCE_CM,
            faceDetected = s.faceDetected,
        )
    } else {
        TestGuide(
            GuideMotion.FIXATE, "手机离眼 ${StrabismusProtocol.DISTANCE_CM.toInt()} cm", "",
            illustration = Modifier.heightIn(max = alignmentArtworkHeight(
                reserved = 154.dp, minimum = 76.dp, aspect = aspect,
            )),
        )
    }
    ScreeningPreview(s, vm)
}

@Composable
internal fun ScreeningPreview(s: ScreeningState, vm: ScreeningTestViewModel, compact: Boolean = false) {
    HeadAlignmentGuide(
        referenceWidth = s.guideReferenceWidth,
        distance = s.screeningDistanceStatus(),
        compact = compact,
        faceDetected = s.faceDetected,
        faceCenterX = s.faceCenterX,
        faceCenterY = s.faceCenterY,
        yawDeg = s.headPose?.yawDeg,
        pitchDeg = s.headPose?.pitchDeg,
        rollDeg = s.headPose?.rollDeg,
        cameraController = vm.cameraController,
        eyePositionReady = s.alignmentDistanceReady.takeIf { s.kind == ScreeningKind.STRABISMUS },
    )
}

private fun presbyopiaCorrectStreak(answers: List<VisionAnswer>): Int {
    var streak = 0
    for (i in answers.lastIndex downTo 0) {
        if (answers[i].correct) streak++ else break
    }
    return streak
}

@Composable
internal fun VisionContent(s: ScreeningState, vm: ScreeningTestViewModel) {
    val size = with(LocalDensity.current) { s.trialOptotypePx.toDp() }
    val correctCount = s.answers.count { it.correct }
    val wrongCount = s.answers.count { !it.correct }
    val streak = presbyopiaCorrectStreak(s.answers)
    val inRange = s.screeningDistanceStatus()?.zone == DistanceZone.OK
    TestStageCard(title = "第一关 | 40cm 看清 E 字 · ${s.visionEye.label} (${s.visionEye.ordinal + 1}/3)") {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            if (!s.trialVisible) EyeText("停稳至 40 cm 后 E 字会自动出现", LocalEyeTypography.current.bodySecondary, LocalEyeColors.current.textSecondary)
            SproutWateringAnswerPad(
                direction = s.direction,
                size = size,
                visible = s.trialVisible,
                stageBadge = "40cm · 第 ${(s.trialIndex + 1).coerceAtMost(4)}/4 题",
                stageHeadline = "看 E 的开口方向",
                correctCount = correctCount,
                wrongCount = wrongCount,
                lastAnswerCorrect = s.answers.lastOrNull()?.correct,
                gesture = s.gestureFeedback,
                targetDistanceCm = PresbyopiaProtocol.NEAR_DISTANCE_CM,
                streakCount = streak,
                distanceInRange = inRange,
                onAnswer = { vm.answer(it) },
            )
            s.nearStopReason?.let {
                EyeText(it, LocalEyeTypography.current.bodySecondary, LocalEyeColors.current.textSecondary)
            }
        }
    }
}

@Composable
internal fun PushUpContent(s: ScreeningState, vm: ScreeningTestViewModel) {
    val size = with(LocalDensity.current) { s.trialOptotypePx.toDp() }
    val stageName = if (s.pushDistanceReady) "慢慢靠近" else "暂停移近"
    TestStageCard(title = "第二关 | $stageName · ${s.visionEye.label} (${s.visionEye.ordinal + 1}/2)") {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            SproutPushUpStage(
                size = size,
                visible = s.trialVisible,
                startCm = s.pushStartCm ?: 67f,
                currentCm = s.distanceCm.takeIf { s.pushDistanceReady },
                speedCmPerSec = s.pushSpeedCmPerSec.takeIf { s.pushDistanceReady },
                roundLabel = "${s.visionEye.label} 第 ${s.pushRound()}/${PresbyopiaProtocol.PUSH_REPEATS} 次",
                onBlur = {
                    val before = vm.state.value.nearPoints.size
                    vm.markPushBlur()
                    vm.state.value.nearPoints.getOrNull(before)?.distanceCm
                },
                onStillClear = vm::markPushStillClear,
            )
        }
    }
}

/** 距离—视觉表现：在 67 / 50 / 33 cm 依次停稳，小芽浇水视标自动出现。 */
@Composable
private fun SkipCurve67(vm: ScreeningTestViewModel) {
    EyeButton("跳过 67 cm 检查，直接测 50 cm", EyeButtonRole.SECONDARY, vm::skipCurrentCurveDistance, Modifier.fillMaxWidth())
}

@Composable
private fun CurveContent(s: ScreeningState, vm: ScreeningTestViewModel) {
    val size = with(LocalDensity.current) { s.trialOptotypePx.toDp() }
    val target = PresbyopiaProtocol.CURVE_DISTANCES.getOrElse(s.curveIndex) { 40f }
    val correctCount = s.answers.count { it.correct }
    val wrongCount = s.answers.count { !it.correct }
    val streak = presbyopiaCorrectStreak(s.answers)
    val inRange = s.screeningDistanceStatus()?.zone == DistanceZone.OK
    TestStageCard(title = "多距离浇水 · 双眼 ${target.toInt()} cm (${s.curveIndex + 1}/${PresbyopiaProtocol.CURVE_DISTANCES.size})") {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            EyeText(
                if (target >= 60f) "看不清只计本题，够不到可跳过整组"
                else "移到 ${target.toInt()} cm，停稳后出题",
                LocalEyeTypography.current.bodySecondary,
                LocalEyeColors.current.textSecondary,
            )
            SproutWateringAnswerPad(
                direction = s.direction,
                size = size,
                visible = s.trialVisible,
                stageBadge = "双眼 ${target.toInt()}cm · 第 ${s.trialIndex + 1}/${PresbyopiaProtocol.CURVE_TRIALS_PER_LEVEL} 题",
                stageHeadline = "双眼观看 · ${target.toInt()}cm 看清 E 字",
                correctCount = correctCount,
                wrongCount = wrongCount,
                lastAnswerCorrect = s.answers.lastOrNull()?.correct,
                gesture = s.gestureFeedback,
                targetDistanceCm = target,
                streakCount = streak,
                distanceInRange = inRange,
                onAnswer = { vm.answer(it) },
            )
            s.nearStopReason?.let { EyeText(it, LocalEyeTypography.current.bodySecondary, LocalEyeColors.current.textSecondary) }
        }
    }
}

@Composable
internal fun FlipperContent(s: ScreeningState, vm: ScreeningTestViewModel) {
    val size = with(LocalDensity.current) { s.trialOptotypePx.toDp() }
    val target = if (s.trialIndex % 2 == 0) PresbyopiaProtocol.FLIPPER_FAR_CM else PresbyopiaProtocol.FLIPPER_NEAR_CM
    val correctCount = s.answers.count { it.correct }
    val wrongCount = s.answers.count { !it.correct }
    val streak = presbyopiaCorrectStreak(s.answers)
    val inRange = s.screeningDistanceStatus()?.zone == DistanceZone.OK
    TestStageCard(title = if (s.flipperCheck) "先确认看得清 · ${target.toInt()} cm" else "远近浇水 · ${target.toInt()} cm · ${s.secondsLeft} 秒") {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            if (!s.trialVisible) EyeText(if (s.flipperCheck) "移到 ${target.toInt()} cm 停稳" else "停稳后开始",
                LocalEyeTypography.current.subtitle, LocalEyeColors.current.textSecondary)
            SproutWateringAnswerPad(
                direction = s.direction,
                size = size,
                visible = s.trialVisible,
                stageBadge = "${target.toInt()}cm 切换",
                stageHeadline = if (s.flipperCheck) "先确认 ${target.toInt()}cm 能看清" else "剩余 ${s.secondsLeft} 秒",
                correctCount = correctCount,
                wrongCount = wrongCount,
                lastAnswerCorrect = s.answers.lastOrNull()?.correct,
                gesture = s.gestureFeedback,
                targetDistanceCm = target,
                streakCount = streak,
                distanceInRange = inRange,
                onAnswer = { vm.answer(it) },
            )
        }
    }
}

@Composable
private fun FixationContent(s: ScreeningState, vm: ScreeningTestViewModel) {
    val age = s.fields["年龄"]?.toIntOrNull()
    TestStageCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FixationTarget(StrabismusProtocol.targetDiameterMm(age), bright = s.targetX > 0f, vm = vm)
            StageCaption("剩余 ${s.secondsLeft} 秒")
        }
    }
}

/**
 * 看远：受试者越过手机看 6 米外的目标，屏幕是给协助者看的。舞台用深色，避免整块亮屏在角膜上映出一大片光，
 * 只留顶部的映光点；大号倒计时，最后 3 秒有节拍音、结束有提示音。与苹果端 FarFixationPanel 一致。
 */
@Composable
internal fun FarFixationContent(s: ScreeningState, onStart: () -> Unit) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    val center = androidx.compose.ui.text.style.TextAlign.Center
    TestStageCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.fillMaxWidth().height(240.dp + rememberStageExtra()).clip(EyeShapes.medium).background(colors.ink).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                FarStarFireflyBadge()
                if (s.farWaiting) {
                    BaseEyeText("看着 ${StrabismusProtocol.FAR_TARGET_M} 米外的目标", style = typography.title, color = colors.white, textAlign = center)
                    BaseEyeText("看好以后，点下面的按钮开始计时", style = typography.bodySecondary, color = colors.white.copy(alpha = 0.72f),
                        textAlign = center)
                } else {
                    BaseEyeText("${s.secondsLeft}", style = typography.headline, color = colors.white)
                    BaseEyeText("眼睛越过手机，看着远处的目标", style = typography.subtitle, color = colors.white, textAlign = center)
                    BaseEyeText("本人看远处，头和手机不动", style = typography.bodySecondary, color = colors.white.copy(alpha = 0.72f),
                        textAlign = center)
                }
            }
            StageCaption(if (s.farWaiting) "看远处 · 准备" else "剩余 ${s.secondsLeft} 秒")
        }
    }
    if (s.farWaiting) EyeButton(
        "已在看 ${StrabismusProtocol.FAR_TARGET_M} 米外的目标，开始", EyeButtonRole.PRIMARY, onStart,
        Modifier.fillMaxWidth(), enabled = s.alignmentDistanceReady,
    )
}

/** 注视类舞台下方的一行说明（计时、进度）：舞台本身紧贴顶部。 */
@Composable
private fun StageCaption(text: String) {
    BaseEyeText(text, style = LocalEyeTypography.current.subtitle, color = LocalEyeColors.current.textSecondary,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth())
}

/**
 * 月夜森林凝望萤火虫舞台（注视 / 遮盖卡片态使用），目标位置与坐标上报不变。
 */
@Composable
private fun FixationTarget(diameterMm: Float, bright: Boolean, vm: ScreeningTestViewModel) {
    val dpi = LocalContext.current.resources.displayMetrics.xdpi
    val sizePx = diameterMm / 25.4f * dpi
    var origin by remember { mutableStateOf(Offset.Zero) }
    var phase by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        while (isActive) {
            withInfiniteAnimationFrameNanos { nanos ->
                phase = ((nanos / 1_000_000L) % 2400L) / 2400f
            }
        }
    }
    Canvas(Modifier.fillMaxWidth().height(240.dp + rememberStageExtra()).clip(EyeShapes.medium)
        .onGloballyPositioned { origin = it.positionInWindow() }) {
        drawMoonlitForestBackdrop(phase)
        val r = (sizePx * 0.5f).coerceIn(14.dp.toPx(), minOf(size.width, size.height) * 0.16f)
        val target = Offset(center.x, r * 1.4f + 16.dp.toPx())
        drawMoonlitFirefly(center = target, radius = r, wingPhase = (phase * 3f) % 1f, glowIntensity = if (bright) 1f else 0.45f)
        vm.reportGazeTarget(origin.x + target.x, origin.y + target.y)
    }
}

@Composable
internal fun CoverContent(s: ScreeningState, vm: ScreeningTestViewModel) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    val sequence = StrabismusProtocol.COVER_SEQUENCE
    val done = s.coverMarks.size
    val next = sequence.getOrNull(done)
    val current = sequence.getOrNull(done - 1)
    TestStageCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FixationTarget(StrabismusProtocol.targetDiameterMm(s.fields["年龄"]?.toIntOrNull()), bright = true, vm = vm)
            StageCaption("交替遮盖 · ${done}/${sequence.size}")
            if (s.coverHolding && current != null && current.holdMs > 0) HoldTimer(done, current.holdMs, "保持：${current.label}", vm.engine.coverRemainingMs())
            if (!s.coverHolding) EyeText(next?.let { "下一步：${it.label}" } ?: "遮盖完成", typography.title, colors.textPrimary)
            CoverSequenceStrip(done)
        }
    }
    EyeText(if (s.coverHolding) "相机已识别，请保持当前动作" else next?.let { "等待相机识别：${it.label}" } ?: "遮盖完成", typography.body, colors.textSecondary)
    if (s.coverRetryAvailable) EyeButton("重新识别本段", EyeButtonRole.SECONDARY, vm::retryCoverDetection, Modifier.fillMaxWidth())
}

/** 当前动作需保持的时长（原文 2 秒 / 1 秒），到点后再进行下一动作。 */
@Composable
internal fun HoldTimer(key: Int, holdMs: Long, text: String, remainingMs: Long = holdMs, dark: Boolean = false) {
    val colors = LocalEyeColors.current
    val progress = remember(key) { androidx.compose.animation.core.Animatable((1f - remainingMs.toFloat() / holdMs).coerceIn(0f, 1f)) }
    LaunchedEffect(key) { progress.animateTo(1f, androidx.compose.animation.core.tween(remainingMs.coerceAtLeast(0L).toInt(), easing = androidx.compose.animation.core.LinearEasing)) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        EyeText(if (progress.value >= 1f) "可以进行下一步" else text, LocalEyeTypography.current.body,
            if (dark) colors.white else if (progress.value >= 1f) colors.testReady else colors.textSecondary)
        androidx.compose.material3.LinearProgressIndicator(
            progress = { progress.value },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(EyeShapes.small),
            color = colors.primary, trackColor = colors.neutralSoft,
        )
    }
}

/** 遮盖序列一览：已完成 / 当前 / 待做。 */
@Composable
private fun CoverSequenceStrip(done: Int) {
    val colors = LocalEyeColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        StrabismusProtocol.COVER_SEQUENCE.forEachIndexed { index, action ->
            val tint = when {
                index < done -> colors.primary
                index == done -> colors.accent
                else -> colors.neutralSoft
            }
            Box(Modifier.weight(if (action.holdMs >= 2_000L) 2f else 1f).height(8.dp).clip(EyeShapes.small).background(tint))
        }
    }
}

@Composable
internal fun PursuitContent(s: ScreeningState, vm: ScreeningTestViewModel) {
    val metrics = LocalContext.current.resources.displayMetrics
    val pxPerMm = metrics.xdpi / 25.4f
    val distanceCm = StrabismusProtocol.pursuitDisplayDistance(s.distanceCm)
    var origin by remember { mutableStateOf(Offset.Zero) }
    var renderTime by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val trail = remember { ArrayDeque<Offset>() }
    LaunchedEffect(vm) {
        while (isActive) withInfiniteAnimationFrameNanos { renderTime = SystemClock.elapsedRealtime() }
    }
    TestStageCard(expanded = true) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.fillMaxWidth().height(gazeCanvasBaseHeight(LocalConfiguration.current.screenHeightDp.dp) + rememberStageExtra()).clip(EyeShapes.medium)
                .onGloballyPositioned { origin = it.positionInWindow() }) {
                val bgPhase = (renderTime % 4800L) / 4800f
                val wingPhase = (renderTime % 650L) / 650f
                drawMoonlitForestBackdrop(bgPhase)
                val fireflyRadius = 15.dp.toPx()
                val margin = fireflyRadius * 1.8f
                val maxX = StrabismusProtocol.pursuitDisplayLimit((size.width / 2f - margin) / pxPerMm, distanceCm)
                val maxY = StrabismusProtocol.pursuitDisplayLimit((size.height / 2f - margin) / pxPerMm, distanceCm)
                vm.reportPursuitCapacity(maxX, maxY)
                val target = vm.engine.pursuitTargetAt(renderTime)
                val offset = StrabismusProtocol.pursuitDisplayOffset(target, maxX, maxY, distanceCm)
                val x = size.width / 2f + offset.x * pxPerMm
                val y = size.height / 2f - offset.y * pxPerMm
                val point = Offset(x, y)
                if (trail.isEmpty() || (trail.last() - point).getDistance() > 3f) {
                    trail.addLast(point)
                    if (trail.size > 14) trail.removeFirst()
                }
                val tilt = if (trail.size >= 2) {
                    ((point.x - trail.first().x) * 0.45f).coerceIn(-28f, 28f)
                } else -16f
                drawFireflyTrail(trail.toList(), fireflyRadius)
                drawMoonlitFirefly(center = point, radius = fireflyRadius, wingPhase = wingPhase, glowIntensity = 1f, tiltDeg = tilt)
                vm.reportGazeTarget(origin.x + x, origin.y + y)
            }
            StageCaption("月夜追萤火虫 · 剩余 ${s.secondsLeft} 秒")
        }
    }
}

@Composable
internal fun ScreeningResultContent(s: ScreeningState, vm: ScreeningTestViewModel) {
    val report = ResultReports.screening(s) ?: return
    val export = rememberRecordExport(s.savedFile) { vm.engine.lastRecordJson }
    val aiCard by vm.explanation.collectAsStateWithLifecycle()
    ResultReportView(
        report, export, aiCard = aiCard, onExplain = vm::explain, saveError = s.saveError,
        topBanner = if (s.kind == ScreeningKind.PRESBYOPIA) { { SproutBloomResultCard("老视自测完成", report) } } else null,
        actions = {
        // 老视：允许换一种戴镜状态重复检查，各次独立记录、分别解释
        if (s.kind == ScreeningKind.PRESBYOPIA && s.subject != null)
            EyeButton("换一种戴镜方式再测", EyeButtonRole.SECONDARY, vm::retestWithOtherGlasses, Modifier.fillMaxWidth())
        EyeButton("重新测试", EyeButtonRole.PRIMARY,
            vm::restart, Modifier.fillMaxWidth())
    }) {
        DataPanel("测试环境") {
            EyeText("光照 ${lightingLabel(s)}", LocalEyeTypography.current.body, LocalEyeColors.current.textSecondary)
        }
    }
}

/** 追踪画布高度。 */
internal fun gazeCanvasBaseHeight(screenHeight: Dp): Dp =
    minOf(EyeControlSizes.gazeCanvasHeight, screenHeight * if (screenHeight < EyeControlSizes.gazeCanvasHeight) 0.52f else 0.72f).coerceAtLeast(EyeControlSizes.gazeCanvasMinHeight)

@Composable
private fun EyeText(text: String, style: TextStyle, color: Color) {
    BaseEyeText(text = text, style = style, color = color)
}

/** 测试刺激固定黑白对比，独立于应用深浅主题。 */
@Composable
internal fun OptotypeSurface(direction: Int, size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.fillMaxWidth().height(ringDiameter(size) + 48.dp + rememberStageExtra()).clip(EyeShapes.large)
        .background(LocalEyeColors.current.optotypeSurround), contentAlignment = Alignment.Center) {
        FramedOptotype(direction, size)
    }
}

/** 本次戴镜方式，提示文字与语音共用。 */
@Composable
private fun GlassesCheckContent(check: PresbyopiaIntake.GlassesCheck) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        SproutGlassesMascotCard()
        BaseEyeText(check.prompt, style = LocalEyeTypography.current.title, color = LocalEyeColors.current.textPrimary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
