package com.zkyjss.eyeproject.feature.services

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.*
import com.zkyjss.eyeproject.core.ui.component.*
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 运行真实 Compose 组件，使用本地 Android 图形渲染；不启动相机或模型。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ServiceVisualTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun pushWithoutFreshDistanceHidesOldReadingAndOffersRetryOrSkip() {
        val context = compose.activity
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context),
            TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        // 故意保留上一帧的 12 cm 和速度，失距时不允许沿用。
        var state by mutableStateOf(ScreeningState(step = ScreeningStep.PUSH_UP, pushStage = PushStage.APPROACH,
            trialVisible = true, trialOptotypePx = 32f, pushStartCm = 42f, distanceCm = 12f, pushSpeedCmPerSec = 1.9f))
        var skipped = false
        compose.setContent {
            EyeProjectTheme {
                if (state.pushStage == PushStage.APPROACH) PushUpContent(state, vm)
                else PushReadyActions(state, onStart = {}, onSkip = { skipped = true })
            }
        }
        compose.onNodeWithText("测不到距离，请稍微拿远").assertIsNotEnabled()
        compose.onNodeWithText("持续模糊，点这里").assertDoesNotExist()
        compose.onNodeWithText("仍看得清").assertDoesNotExist()
        compose.onNodeWithText("当前 12cm").assertDoesNotExist()
        compose.onNodeWithText("速度正常", substring = true).assertDoesNotExist()
        compose.onNodeWithText("可说“模糊”或“看不清”", substring = true).assertDoesNotExist()
        compose.runOnIdle { state = state.copy(pushDistanceReady = true) }
        // 画面已就绪，但测试引擎尚未开测，拒收的点击不能触发打卡。
        compose.onNodeWithText("持续模糊，点这里").assertIsEnabled().performClick()
        compose.onNodeWithText("小芽缺水萎蔫", substring = true).assertDoesNotExist()
        compose.onNodeWithText("仍看得清").assertDoesNotExist()

        compose.runOnIdle { state = state.copy(pushStage = PushStage.READY, pushDistanceReady = false, pushDistanceRetry = true) }
        compose.onNodeWithText("测距中断，本次未记录").assertExists()
        compose.onNodeWithText("重测本次").assertIsNotEnabled()
        compose.onNodeWithText("跳过移近").assertIsEnabled().performClick()
        assertTrue(skipped)

        compose.runOnIdle { state = state.copy(presbyopiaCoverReady = true, distanceCm = 42f) }
        compose.onNodeWithText("重测本次").assertIsEnabled()
        compose.runOnIdle { state = state.copy(pushDistanceRetry = false) }
        compose.onNodeWithText("跳过移近").assertDoesNotExist()
        compose.onNodeWithText("开始第 1 次").assertIsEnabled()
        compose.runOnIdle { vm.engine.close() }
    }

    @Test fun feedbackEventsReachTheDeviceOnlyWhileTheTestIsActive() {
        val context = compose.activity
        val preferences = context.getSharedPreferences("screening_feedback_effect_test", android.content.Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val settings = TestSettings(preferences).apply { setSound(false) }
        val voice = ScreeningVoice(context)
        val events = ScreeningFeedbackSession()
        var menuOpen by androidx.compose.runtime.mutableStateOf(false)
        val vibration = org.robolectric.Shadows.shadowOf(context.getSystemService(android.os.Vibrator::class.java))
        vibration.setHasVibrator(true)
        try {
            compose.setContent {
                TestFeedbackEffect(settings, voice, menuOpen) { enabled ->
                    events.poll(ScreeningFeedbackFrame("NEAR_VISION", true), android.os.SystemClock.elapsedRealtime(), enabled)
                }
            }
            compose.runOnIdle { events.offer(ScreeningFeedbackCue.ANSWER) }
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
            assertEquals(android.os.VibrationEffect.EFFECT_CLICK, vibration.effectId)
            compose.runOnIdle { menuOpen = true }
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle { events.offer(ScreeningFeedbackCue.WARNING) }
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle { menuOpen = false }
            compose.mainClock.advanceTimeBy(200)
            compose.waitForIdle()
            assertEquals("菜单期间不应播放或补播双震动告警", android.os.VibrationEffect.EFFECT_CLICK, vibration.effectId)
        } finally { voice.close() }
    }

    @Test fun currentStepHelpCanBeOpenedAndDismissed() {
        var open by mutableStateOf(false)
        compose.setContent {
            EyeProjectTheme(darkTheme = true) {
                TestSessionLayout("眼位自测", {}, {}, true, onHelp = { open = true }) {
                    EyeText("正在交替遮盖", style = LocalEyeTypography.current.body)
                }
                if (open) TestHelpDialog(screeningHelp(ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.COVER))) { open = false }
            }
        }
        compose.onNodeWithContentDescription("当前环节演示与说明").assertIsDisplayed().performClick()
        compose.onNodeWithText("当前环节演示").assertIsDisplayed()
        compose.onNodeWithText("动态遮盖 · 4 步").assertIsDisplayed()
        compose.onNodeWithText("看懂了，继续").assertIsDisplayed()
        capture("test-help")
        compose.onNodeWithText("看懂了，继续").performClick()
        compose.onNodeWithText("当前环节演示").assertDoesNotExist()
        compose.onNodeWithText("正在交替遮盖").assertIsDisplayed()
    }

    @Test fun servicesNavigation() {
        var destination = ""
        compose.setContent { EyeProjectTheme {
            CompositionLocalProvider(LocalEyeThemeToggle provides EyeThemeToggle(false) { destination = "theme" }) {
                ServicesScreen({ destination = "dry" }, { destination = "near" }, { destination = "cover" },
                    onOpenSettings = { destination = "settings" }, onOpenAccount = { destination = "account" })
            }
        } }
        compose.onNodeWithContentDescription("切换到夜晚模式").assertDoesNotExist()
        compose.onNodeWithContentDescription("账户").performClick()
        assertEquals("account", destination)
        compose.onNodeWithContentDescription("系统设置").performClick()
        assertEquals("settings", destination)
        capture("services-light")
        compose.onNodeWithText("干眼自测").performClick()
        assertEquals("dry", destination)
        compose.onNodeWithText("老视自测").performScrollTo().performClick()
        assertEquals("near", destination)
        compose.onNodeWithText("眼位自测").performScrollTo().performClick()
        assertEquals("cover", destination)
    }

    /** 小屏、大字号下仍能滚动触达四项自测，点击事件保持原有路由。 */
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun smallScreenLargeTextKeepsAllTestsReachable() {
        checkAllServices(largeText = true, dark = true, name = "services-small-dark-large-text")
    }

    /** 横屏时卡片依然可滚动，不依赖固定的竖屏高度。 */
    @Test @Config(qualifiers = "zh-rCN-w844dp-h390dp-land-mdpi")
    fun landscapeKeepsAllTestsReachable() {
        checkAllServices(largeText = false, dark = false, name = "services-landscape")
    }

    private fun checkAllServices(largeText: Boolean, dark: Boolean, name: String) {
        var destination = ""
        compose.setContent {
            EyeProjectTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (largeText) 1.5f else 1f)) {
                    ServicesScreen(
                        { destination = "dry" }, { destination = "near" }, { destination = "cover" },
                        onColorVisionClick = { destination = "color" },
                    )
                }
            }
        }
        listOf("干眼自测" to "dry", "眼位自测" to "cover", "老视自测" to "near", "色觉自测" to "color").forEach { (label, route) ->
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
            assertEquals(route, destination)
        }
        capture(name)
    }

    @Test fun guideShowsTheActionWithoutAnExtraDisclosure() {
        var confirmed = 0
        compose.setContent {
            EyeProjectTheme {
                TestSessionLayout("老视自测", {}, {}, centered = false, preparing = true,
                    actions = { TestActions("准备好了", { confirmed++ }) }) {
                    TestGuide(GuideMotion.MOVE, "移近测试", guideCue(ScreeningStep.PUSH_UP))
                }
            }
        }
        compose.onNodeWithText("演示步骤").assertDoesNotExist()
        compose.onNodeWithText(guideCue(ScreeningStep.PUSH_UP)).assertIsDisplayed()
        capture("guide-light")
        compose.onNodeWithText("准备好了").performClick()
        assertEquals(1, confirmed)
    }

    @Test fun smallDarkLargeText() {
        compose.setContent {
            EyeProjectTheme(darkTheme = true) {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                    Box(Modifier.size(320.dp, 640.dp)) {
                        TestSessionLayout("眼位自测", {}, {}, centered = false, preparing = true,
                            actions = { TestActions("准备好了", {}) }) {
                            TestGuide(GuideMotion.COVER, "交替遮眼", guideCue(ScreeningStep.COVER))
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("准备好了").assertIsDisplayed()
        compose.onNodeWithText(guideCue(ScreeningStep.COVER)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("准备好了").assertIsDisplayed()
        capture("guide-dark-large-text")
    }

    /** 经相机现有观察者发送测试帧，不打开设备。画面随来帧出现，报错或离开准备页即释放。 */
    @Test fun cameraFramesReachAlignmentAndDetachOnExit() {
        val camera = com.zkyjss.eyeproject.core.camera.CameraController(compose.activity)
        @Suppress("UNCHECKED_CAST")
        fun <T> observers(name: String): List<T> =
            camera.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(camera) as List<T>
        val frames = observers<(Bitmap, Long) -> Unit>("imageObservers")
        val errors = observers<(Throwable) -> Unit>("errorObservers")
        var showing by mutableStateOf(true)
        var target by mutableStateOf(40f)
        compose.setContent {
            EyeProjectTheme {
                if (showing) HeadAlignmentGuide(
                    true, 0.5f, 0.5f, 0f, 0f, 0f, cameraController = camera,
                    distance = distanceStatus(target, true, target, 5f), compact = true,
                )
            }
        }
        val image = compose.onNodeWithContentDescription("前置相机实时预览")
        image.assertDoesNotExist()
        compose.runOnIdle {
            val source = Bitmap.createBitmap(360, 480, Bitmap.Config.ARGB_8888)
            source.eraseColor(android.graphics.Color.WHITE)
            frames.single()(source, 100L)
            source.recycle()
        }
        image.assertIsDisplayed()
        val bounds = image.fetchSemanticsNode().boundsInRoot
        assertEquals(ALIGNMENT_PREVIEW_ASPECT, bounds.width / bounds.height, 0.01f)
        for (cm in listOf(33f, 35f, 40f, 50f, 67f)) {
            target = cm
            compose.waitForIdle()
            val frame = image.fetchSemanticsNode().boundsInRoot
            val status = compose.onNodeWithText("已就位").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val cue = compose.onNodeWithText("已对准").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(status.bottom < frame.top)
            assertTrue(frame.bottom < cue.top)
            assertEquals(ALIGNMENT_PREVIEW_ASPECT * cm / 40f, frame.width / frame.height, 0.015f)
        }
        compose.runOnIdle { errors.single()(IllegalStateException("模拟相机中断")) }
        image.assertDoesNotExist()
        showing = false
        compose.runOnIdle {
            assertTrue(frames.isEmpty())
            assertTrue(errors.isEmpty())
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun tallerPreviewKeepsAlignmentCueAndStartVisible() {
        compose.setContent {
            EyeProjectTheme {
                TestSessionLayout("干眼自测", {}, {}, centered = false,
                    actions = { TestActions("开始测试", {}) }) {
                    SetupGate(DryEyeTestUiState(faceDetected = true, distanceCm = 35f, gateReady = true))
                }
            }
        }
        val cue = compose.onNodeWithText("请正对手机").assertIsDisplayed()
        compose.onNodeWithText("已就位").assertIsDisplayed()
        val start = compose.onNodeWithText("开始测试").assertIsDisplayed()
        assertTrue(cue.fetchSemanticsNode().boundsInRoot.bottom < start.fetchSemanticsNode().boundsInRoot.top)
        capture("dry-eye-setup-small")
    }

    @Test fun dryEyeGateAndDetails() {
        var started = false
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).padding(20.dp)) {
                    val state = DryEyeTestUiState(distanceCm = 29f, faceDetected = true, gateReady = false)
                    SetupGate(state)
                    TestActions("开始测试", { started = true }, state.gateReady)
                }
            }
        }
        compose.onNodeWithText("开始测试").assertIsNotEnabled()
        compose.onNodeWithText("拿远一点").assertIsDisplayed()
        compose.onNodeWithText("请正对手机").assertIsDisplayed()
        compose.onNodeWithText("戴眼镜").assertIsDisplayed()
        compose.onNodeWithText("演示步骤").assertDoesNotExist()
        capture("dry-eye-setup")
        assertEquals(false, started)
    }

    /** 测试开始页只选人：缺必需项的成员去「我的」补充，资料齐全的直接开始（老视再答戴镜问卷，按答案分检查路径）。 */
    @Test fun subjectPickerStartsCompleteMembersAndSendsOthersToProfile() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val members = listOf(
            SubjectProfile("me", "SELF", "妈妈", mapOf("出生年份" to "1975", "日常矫正方式" to "老花镜", "屈光情况" to "老花"), 0L),
            SubjectProfile("kid", "CHILD", "小明", mapOf("出生年份" to "2018"), 0L),
        )
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(members), TestExplanationRepository())
        vm.configure(ScreeningKind.PRESBYOPIA)
        var edited: String? = "none"
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).verticalScroll(rememberScrollState()).padding(20.dp)) {
                    val state by vm.state.collectAsState()
                    ProfileContent(ScreeningKind.PRESBYOPIA, state, vm) { edited = it }
                }
            }
        }
        compose.onNodeWithText("小明").performClick()
        assertEquals("none",edited)
        compose.onAllNodesWithText("编辑资料").onLast().performClick()
        assertEquals("kid", edited)
        compose.onNodeWithText("添加家庭成员").performScrollTo().performClick()
        assertEquals(null, edited)
        compose.onNodeWithText("妈妈").performScrollTo().performClick()
        capture("intake-members")
        compose.onNodeWithText("开始答题").performScrollTo().performClick()
        compose.onNodeWithText("下一题").assertIsNotEnabled()
        capture("intake-glasses")
        compose.onNodeWithText(PresbyopiaIntake.STATE_READING).performClick()
        compose.onNodeWithText("下一题").performClick()
        compose.onNodeWithText(PresbyopiaIntake.NEED_CLEAR_WITH).performClick()
        capture("profile")
        compose.onNodeWithText("下一题").performScrollTo().performClick()
        compose.onNodeWithText(PresbyopiaIntake.OFTEN).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("开始测试").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(ScreeningStep.ENVIRONMENT, vm.state.value.step) }
        assertEquals(PresbyopiaPath.B, vm.state.value.presbyopiaPath)
        // 年龄由出生年份换算
        assertEquals((java.time.Year.now().value - 1975).toString(), vm.state.value.fields["年龄"])
    }

    @Test fun unknownResultKeepsQualityWarning() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).verticalScroll(rememberScrollState()).padding(20.dp)) {
                    ScreeningResultContent(ScreeningState(step = ScreeningStep.RESULT, riskScope = "本次数据不足", result = listOf("有效数据不足")), vm)
                }
            }
        }
        compose.onNodeWithText("请按提示重新完成各步测试。").assertIsDisplayed()
        compose.onNodeWithText("有效数据不足").assertDoesNotExist()
        capture("result-insufficient-data")
        compose.onNodeWithText("查看本次数据").performClick()
        compose.onNodeWithText("本次结果").assertExists()
        compose.onNodeWithText("有效数据不足").assertDoesNotExist()
    }

    @Test fun nearVisionUsesVisibleStimulusAndDisabledAnswerGate() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        compose.setContent {
            EyeProjectTheme(darkTheme = true) {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).padding(20.dp)) {
                    VisionContent(ScreeningState(step = ScreeningStep.NEAR_VISION, presbyopiaCoverReady = true,
                        trialVisible = true, trialOptotypePx = 48f), vm)
                }
            }
        }
        compose.onNodeWithContentDescription("向右").assertIsEnabled()
        capture("near-vision-dark")
    }

    @Test fun liveTasksCenterStimuliWithoutExplanatoryRows() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        var task by androidx.compose.runtime.mutableIntStateOf(0)
        compose.setContent {
            EyeProjectTheme {
                TestSessionLayout(if (task == 0) "老视自测" else if (task == 1) "干眼自测" else "眼位自测", {}, {}, true,
                    modifier = Modifier.testTag("test-session"), statusAtBottom = task == 2,
                    progress = when (task) { 0 -> TestProgress(0.82f, 30); 1 -> TestProgress(0.4f, 57); else -> TestProgress(0.15f, 80) },
                    status = {
                        val (target, tolerance) = when (task) {
                            0 -> PresbyopiaProtocol.FLIPPER_FAR_CM to PresbyopiaProtocol.DISTANCE_TOLERANCE_CM
                            1 -> DryEyeProtocol.TARGET_DISTANCE_CM to DryEyeProtocol.DISTANCE_TOLERANCE_CM
                            else -> StrabismusProtocol.DISTANCE_CM to StrabismusProtocol.DISTANCE_TOLERANCE_CM
                        }
                        DistanceBanner(distanceStatus(target, true, target, tolerance), compact = true)
                    }) {
                    when (task) {
                        0 -> FlipperContent(ScreeningState(step = ScreeningStep.FLIPPER, secondsLeft = 38,
                            trialVisible = true, trialOptotypePx = 12f, faceDetected = true, distanceCm = 50f), vm)
                        1 -> TrialContent(DryEyeTestUiState(phase = DryEyePhase.Natural, trialVisible = true,
                            optotypePx = 24f, remainingSeconds = DryEyeProtocol.NATURAL_SECONDS, instruction = "请持续看 E 并选择方向")) {}
                        else -> PursuitContent(ScreeningState(kind = ScreeningKind.STRABISMUS,
                            step = ScreeningStep.PURSUIT, distanceCm = 33f, secondsLeft = 15), vm)
                    }
                }
            }
        }
        fun assertCentered() {
            // 舞台在顶栏、进度条与距离横幅之下的内容区居中。
            val viewport = compose.onNodeWithTag("test-content").fetchSemanticsNode().boundsInRoot
            val target = compose.onNodeWithTag("answer-pad").fetchSemanticsNode().boundsInRoot
            assertTrue("测试舞台应在内容区居中", kotlin.math.abs(target.center.y - viewport.center.y) < viewport.height * 0.1f)
        }
        assertCentered()
        compose.onNodeWithTag("test-progress").assertIsDisplayed()
        compose.onNodeWithText("剩余约 30 秒").assertIsDisplayed()
        compose.onNodeWithText("已就位").assertIsDisplayed()
        compose.onNodeWithText("点选 E 的开口方向").assertDoesNotExist()
        compose.onNodeWithText("调节灵敏度（远近切换）").assertDoesNotExist()
        compose.onNodeWithText("语音").assertDoesNotExist()
        capture("session-presbyopia")
        task = 1
        assertCentered()
        compose.onNodeWithText("请持续看 E 并选择方向").assertDoesNotExist()
        capture("session-dry-eye")
        task = 2
        compose.onNodeWithText("只用眼睛看着圆点，头和手机保持不动。").assertDoesNotExist()
        capture("session-pursuit")
    }

    @Test fun answerAndFeedbackSettingsAreInTheGearMenuAndPersistAcrossTests() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val preferences = context.getSharedPreferences("screening_settings_test", android.content.Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val settings = TestSettings(preferences)
        val voice = VoiceAnswerState().apply { permissionGranted = true; available = true; heard = "左" }
        var open by androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            EyeProjectTheme {
                TestSessionLayout("老视自测", {}, { open = true }, true) { OptotypeAnswerPad(0, 40.dp, true) {} }
                if (open) TestSettingsPage(settings, voice, { open = false }, showGestureAnswers = true)
            }
        }
        compose.onNodeWithText("语音播报").assertDoesNotExist()
        compose.onNodeWithText("语音作答").assertDoesNotExist()
        compose.onNodeWithContentDescription("系统设置").performClick()
        compose.onNodeWithText("语音辅助").assertExists()
        compose.onNodeWithText("声音与语速").performClick()
        compose.onNodeWithText("听到：左").assertExists()
        compose.onAllNodesWithText("完成").onLast().performClick()
        val vibration = org.robolectric.Shadows.shadowOf(context.getSystemService(android.os.Vibrator::class.java))
        vibration.setHasVibrator(true)
        compose.onNodeWithText("音效音量").performClick()
        compose.onNodeWithText("试听 / 试一下").performClick()
        assertEquals(android.os.VibrationEffect.EFFECT_CLICK,vibration.effectId)
        compose.onAllNodesWithText("完成").onLast().performClick()
        compose.onNodeWithText("手势作答").assertIsOn()
        listOf("音效反馈","震动反馈","语音辅助","手势作答").forEach { name ->
            compose.onNodeWithText(name).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
        }
        val restored = TestSettings(preferences)
        assertEquals(false,restored.soundEnabled); assertEquals(false,restored.hapticsEnabled)
        assertEquals(false,restored.speechEnabled); assertEquals(false,restored.answersEnabled)
        assertEquals(false, restored.gestureAnswersEnabled)
        capture("test-settings")
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithText("语音辅助").assertDoesNotExist()
    }

    @Test @org.robolectric.annotation.Config(qualifiers = "zh-rCN-w390dp-h1900dp-mdpi")
    fun systemSettingsIsAFullPageWithAbout() {
        compose.setContent { EyeProjectTheme { SystemSettingsScreen(onBack = {}) } }
        compose.onNodeWithText("关于").assertExists()
        compose.onNodeWithText("眼健康助手").assertExists()
        compose.onNodeWithText("版本").assertExists()
        val gestureSwitch = compose.onNodeWithText("手势作答").assertIsOn()
        capture("21-系统设置")
        gestureSwitch.performScrollTo().performClick().assertIsOff()
        val preferences = compose.activity.getSharedPreferences("screening_settings", android.content.Context.MODE_PRIVATE)
        assertEquals(false, TestSettings(preferences).gestureAnswersEnabled)
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h568dp-mdpi")
    fun compactIntakeWithLargeTextKeepsEveryChoiceReachable() {
        val flow = IntakeFlow().apply { page = 0 }
        compose.setContent {
            EyeProjectTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                    Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground)
                        .verticalScroll(rememberScrollState()).padding(16.dp)) {
                        PreTestQuestions("PRESBYOPIA", "me", emptyMap(), flow) {}
                    }
                }
            }
        }
        compose.onNodeWithText(PresbyopiaIntake.STATE_OTHER).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("下一题").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(PresbyopiaIntake.STATE_OTHER).assertDoesNotExist()
        compose.onNodeWithText(PresbyopiaIntake.NEED_CLEAR_WITH).assertDoesNotExist()
        compose.onNodeWithText(PresbyopiaIntake.OTHER_UNKNOWN).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("下一题").performScrollTo().performClick()
        compose.onNodeWithText(PresbyopiaIntake.NEED_CLEAR_WITH).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("下一题").performScrollTo().performClick()
        compose.onNodeWithText(PresbyopiaIntake.OFTEN).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("开始测试").performScrollTo().assertIsDisplayed()
    }

    /** 测前快问：选好人后只问这几天的情况（干眼两三题），答完才能开始；答案原样交给引擎。 */
    @Test @Config(qualifiers = "zh-rCN-w360dp-h1400dp-mdpi")
    fun preTestQuestionsAskOnlyWhatChanges() {
        val me = SubjectProfile("me", "SELF", "我", mapOf("出生年份" to "1990"), 0L)
        var confirmed: Map<String, String>? = null
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SubjectPicker("DRY_EYE", listOf(me), "me", {}, {}, {}, nowMs = 1_792_000_000_000L,
                        onConfirm = { confirmed = it })
                }
            }
        }
        compose.onNodeWithText("开始答题").performClick()
        compose.onNodeWithText("这几天眼睛有这些感觉吗？").assertExists()
        compose.onNodeWithText("这些感觉多久出现一次？").assertDoesNotExist()
        compose.onNodeWithText("下一题").assertIsNotEnabled()
        val first = compose.onNodeWithText("眼睛发干、发涩")
        val second = compose.onNodeWithText("像进了沙子")
        assertEquals(first.fetchSemanticsNode().boundsInRoot.top, second.fetchSemanticsNode().boundsInRoot.top)
        first.performClick()
        compose.onNodeWithText("下一题").performClick()
        compose.onNodeWithText("这些感觉多久出现一次？").assertExists()
        compose.onNodeWithText("上一题").performClick()
        compose.onNodeWithText("都没有").performClick()
        compose.onNodeWithText("怕光").performClick()
        capture("23-干眼-测前快问")
        for (answer in listOf("有时", "比平时多", "人工泪液")) {
            compose.onNodeWithText("下一题").performClick()
            compose.onNodeWithText(answer).performClick()
        }
        compose.onNodeWithText("开始测试").performClick()
        assertEquals(mapOf("干眼症状" to "怕光", "症状频率" to "有时", "近期用眼情况" to "比平时多", "近期眼部用药" to "人工泪液"), confirmed)
    }

    /** 色觉自测的图：示例图人人可读；红 / 绿色觉检测图只差一种视锥，色觉正常者能看出数字。 */
    @Test @Config(qualifiers = "zh-rCN-w390dp-h1300dp-mdpi")
    fun colorVisionPlates() {
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ColorVisionProtocol.plates.filter { it.id in setOf("demo", "p1", "d1", "p4") }.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEach { ColorPlateView(it, Modifier.weight(1f).aspectRatio(1f)) }
                        }
                    }
                }
            }
        }
        capture("24-色觉自测-检测图")
    }

    /** 干眼测试中异常暂停（方案二）：计时停止，恢复正常前「继续测试」不可点。 */
    @Test fun dryEyePauseDialog() {
        var resumed = false
        var ready by mutableStateOf(false)
        compose.setContent { EyeProjectTheme { PauseDialog("太近了，请拿远到35cm", ready, { resumed = true }) {} } }
        compose.onNodeWithText("测试已暂停").assertExists()
        compose.onNodeWithText("继续测试").assertIsNotEnabled()
        capture("25-干眼-异常暂停")
        ready = true
        compose.onNodeWithText("可以继续了").assertExists()
        compose.onNodeWithText("继续测试").performClick()
        assertTrue(resumed)
    }

    /** 服务页（2026-11 改版）：示范主卡轮流演示三项自测，下面是「全部自测」分组列表；深浅两套主题。 */
    @Test fun servicesShowsRealUsageAndInlineDemos() {
        var dark by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent { EyeProjectTheme(darkTheme = dark) { Box(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground)) {
                    ServicesScreen({}, {}, {}, modifier = Modifier.padding(bottom = 88.dp), onOpenAccount = {}, week = listOf(132, 181, 141, 242, null, null, null), todayIndex = 3)
                    EyeNavigationDock(listOf(
                        EyeNavigationItem("首页",com.zkyjss.eyeproject.core.designsystem.R.drawable.ic_nav_home,com.zkyjss.eyeproject.core.designsystem.R.drawable.ic_nav_home_filled),
                        EyeNavigationItem("服务",com.zkyjss.eyeproject.core.designsystem.R.drawable.ic_nav_services,com.zkyjss.eyeproject.core.designsystem.R.drawable.ic_nav_services_filled),
                        EyeNavigationItem("我的",com.zkyjss.eyeproject.core.designsystem.R.drawable.ic_nav_mine,com.zkyjss.eyeproject.core.designsystem.R.drawable.ic_nav_mine_filled)
                    ), 1, {}, Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(16.dp))
                } } }
        compose.mainClock.advanceTimeBy(1_500)
        compose.onNodeWithText("手机使用时长").assertExists()
        compose.onNodeWithText("已记录 4 天 · 日均 2 小时 54 分").assertExists()
        compose.onNodeWithText("自测方法").assertExists()
        compose.onNodeWithText("自测方法示范").assertDoesNotExist()
        compose.onNodeWithText("选择一项自测").assertExists()
        compose.onNodeWithText("推荐").assertDoesNotExist()
        capture("brown-services")
        dark = true
        compose.mainClock.advanceTimeBy(1_500)
        capture("22b-服务-深色")
    }

    @Test fun smallScreenKeepsWarningsAndArrowActionsVisible() {
        compose.setContent {
            EyeProjectTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                    Box(Modifier.size(320.dp, 640.dp)) {
                        TestSessionLayout("老视自测", {}, {}, true, progress = TestProgress(0.9f, 12),
                            status = { DistanceBanner(distanceStatus(25f, true, 40f, 5f), compact = true) }) {
                            SproutWateringAnswerPad(0, 24.dp, true, stageBadge = "40cm 保持稳定") {}
                        }
                    }
                }
            }
        }
        // 等进度栏与字号布局稳定后检查，不能只验证动画刚开始时的短暂可见状态。
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("当前 25.0 cm").assertIsDisplayed()
        compose.onNodeWithText("拿远一点").assertIsDisplayed()
        compose.onNodeWithText("看不清").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("向下").performScrollTo().assertIsDisplayed()
        capture("session-small-large-text")
    }

    @Test fun sproutWateringMapsSurroundingArrowsAndRendersFullFlow() {
        val answers = mutableListOf<Int>()
        var page by androidx.compose.runtime.mutableIntStateOf(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EyeProjectTheme(darkTheme = true) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(LocalEyeColors.current.appBackground)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (page) {
                        0 -> SproutSetupCard(
                            title = "戴眼镜",
                            distanceCm = 41f,
                            faceDetected = true,
                        )
                        1 -> SproutWateringAnswerPad(
                            direction = 0,
                            size = 56.dp,
                            visible = true,
                            stageBadge = "40cm 保持稳定",
                            stageHeadline = "第一关 | 40cm 看清 E 字",
                            correctCount = 5,
                            wrongCount = 1,
                            lastAnswerCorrect = true,
                            previewWaterPhase = 0.52f,
                            onAnswer = { answers.add(it) },
                        )
                        2 -> SproutWateringAnswerPad(
                            direction = 2,
                            size = 56.dp,
                            visible = true,
                            stageBadge = "40cm 保持稳定",
                            stageHeadline = "第一关 | 40cm 看清 E 字",
                            correctCount = 2,
                            wrongCount = 3,
                            lastAnswerCorrect = false,
                            previewEvapPhase = 0.38f,
                            onAnswer = {},
                        )
                        3 -> SproutPushUpStage(
                            size = 64.dp,
                            visible = true,
                            startCm = 67f,
                            currentCm = 54f,
                            speedCmPerSec = 1.9f,
                            roundLabel = "双眼 第 1/2 次",
                            onBlur = { 54f },
                        )
                        else -> {
                            val okReport = ResultReport(
                                kind = "DRY_EYE",
                                level = ScreeningRiskLevel.LOW,
                                badge = "低风险",
                                title = "眼表状态稳定",
                                advice = "继续保持规律眨眼与定时远眺。",
                                mood = ResultMood.HAPPY,
                                metrics = emptyList(),
                                evidence = emptyList(),
                                problems = emptyList(),
                                sections = emptyList(),
                                version = "test",
                            )
                            val dryReport = okReport.copy(
                                level = ScreeningRiskLevel.HIGH,
                                badge = "高风险",
                                title = "建议眼科检查",
                                mood = ResultMood.CONCERNED,
                            )
                            SproutBloomResultCard("干眼自测完成", okReport)
                            SproutBloomResultCard("老视自测完成", dryReport)
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("戴眼镜").assertIsDisplayed()
        capture("ppt-1-setup")

        page = 1
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithContentDescription("向上").performClick()
        compose.onNodeWithContentDescription("向下").performClick()
        compose.onNodeWithContentDescription("向左").performClick()
        compose.onNodeWithContentDescription("向右").performClick()
        compose.onNodeWithText("看不清").performClick()
        assertEquals(listOf(3, 1, 2, 0, -1), answers)
        compose.onNodeWithText("浇水 +1").assertExists()
        capture("ppt-2-scenic-watering-anim")

        // 切换为清爽背景并截图验收
        compose.onNodeWithText("切清爽背景").performClick()
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("切湖景背景").assertExists()
        capture("ppt-3-clean-watering-anim")

        // 蒸发动画状态截图
        page = 2
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("水滴蒸发啦").assertExists()
        capture("ppt-3b-evap-anim")

        page = 3
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("持续模糊，点这里").assertExists()
        compose.onNodeWithText("速度正常：约 1.9 cm/s").assertExists()
        compose.onNodeWithText("双眼 第 1/2 次").assertExists()
        val target = compose.onNodeWithTag("answer-optotype")
            .assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(64.dp)
            .fetchSemanticsNode().boundsInRoot
        capture("ppt-4-pushup")
        // 取 E 中间一横与上方开口的像素，验证湖景下仍为深色视标、浅色背景。
        val scene = checkNotNull(android.graphics.BitmapFactory.decodeFile("build/reports/ui/ppt-4-pushup.png"))
        val ink = scene.getPixel(target.center.x.toInt(), target.center.y.toInt())
        val sky = scene.getPixel(target.center.x.toInt(), (target.top + target.height * 0.3f).toInt())
        scene.recycle()
        assertTrue(androidx.core.graphics.ColorUtils.calculateLuminance(ink) < androidx.core.graphics.ColorUtils.calculateLuminance(sky))
        assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(ink, sky) >= 7.0)

        page = 4
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("干眼自测完成").assertExists()
        compose.onNodeWithText("我完成了干眼自测，你也来试试？").assertExists()
        capture("ppt-5-result-bloom")
    }

    @Test fun presbyopiaSproutStagesRenderWiltAndReadyCards() {
        var page by androidx.compose.runtime.mutableIntStateOf(0)
        var distance by mutableStateOf(52f)
        val cue = "请露出双眼，保持${PresbyopiaProtocol.PUSH_START_MIN_CM.toInt()}cm"
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EyeProjectTheme(darkTheme = true) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(LocalEyeColors.current.appBackground)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (page) {
                        0 -> {
                            SproutPushUpReadyCard(
                                roundText = "双眼第 1/2 次",
                                cueText = cue,
                                distanceCm = distance,
                                minStartCm = PresbyopiaProtocol.PUSH_START_MIN_CM,
                                coverReady = true,
                            )
                            SproutCoverWaitCard(hint = "请遮住右眼")
                        }
                        else -> {
                            SproutPushUpStage(
                                size = 64.dp,
                                visible = true,
                                startCm = 67f,
                                currentCm = 31f,
                                speedCmPerSec = 1.6f,
                                roundLabel = "双眼 第 1/2 次",
                                onBlur = { 31f },
                                previewWiltPhase = 0.55f,
                            )
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("双眼第 1/2 次").assertExists()
        compose.onNodeWithText(cue).assertExists()
        compose.onNodeWithText("请遮住右眼").assertExists()
        compose.onNodeWithText("请把手机移远一点").assertDoesNotExist()
        compose.onNodeWithText("可以开始送水啦", substring = true).assertDoesNotExist()
        capture("ppt-4b-pushup-ready-and-cover")
        distance = PresbyopiaProtocol.PUSH_START_MIN_CM - 5f
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("请把手机移远一点").assertIsDisplayed()

        page = 1
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("小芽缺水萎蔫").assertExists()
        capture("ppt-4c-pushup-blur-wilt")
    }

    @Test fun strabismusMoonlitFireflySessionRenders() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EyeProjectTheme(darkTheme = true) {
                StrabismusDarkSession(
                    ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.FIXATION, secondsLeft = StrabismusProtocol.FIXATION_SECONDS, distanceCm = 33f, faceDetected = true),
                    vm, onBack = {}, onSettings = {}, onHelp = {}, retryCamera = {},
                ) { DistanceBanner(distanceStatus(33f, true, StrabismusProtocol.DISTANCE_CM, StrabismusProtocol.DISTANCE_TOLERANCE_CM), compact = true, singleLine = true) }
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithText("盯住中央星光小萤火虫 · ${StrabismusProtocol.FIXATION_SECONDS} 秒").assertIsDisplayed()
        capture("game-strabismus-firefly")
    }

    @Test fun arrowsSurroundTheOptotypeAndKeepAnswerMapping() {
        val answers = mutableListOf<Int>()
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().padding(20.dp)) {
                    OptotypeAnswerPad(0, 120.dp, true) { answers.add(it) }
                }
            }
        }
        val target = compose.onNodeWithTag("answer-optotype").fetchSemanticsNode().boundsInRoot
        val up = compose.onNodeWithContentDescription("向上").fetchSemanticsNode().boundsInRoot
        val down = compose.onNodeWithContentDescription("向下").fetchSemanticsNode().boundsInRoot
        val left = compose.onNodeWithContentDescription("向左").fetchSemanticsNode().boundsInRoot
        val right = compose.onNodeWithContentDescription("向右").fetchSemanticsNode().boundsInRoot
        val skip = compose.onNodeWithText("看不清").fetchSemanticsNode().boundsInRoot
        // 所有作答键都在视标下方；四个方向键环绕中央的「看不清 / 跳过」。
        assertTrue(listOf(up, down, left, right, skip).all { it.top >= target.bottom })
        assertTrue(up.bottom <= skip.top && down.top >= skip.bottom)
        assertTrue(left.right <= skip.left && right.left >= skip.right)
        assertEquals(skip.center.x, up.center.x, 0.01f)
        assertEquals(skip.center.x, down.center.x, 0.01f)
        assertEquals(skip.center.y, left.center.y, 0.01f)
        assertEquals(skip.center.y, right.center.y, 0.01f)
        assertEquals(target.center.x, skip.center.x, 0.01f)
        assertEquals(120f, target.width, 0.01f)
        compose.onNodeWithContentDescription("向上").performClick()
        compose.onNodeWithContentDescription("向左").performClick()
        compose.onNodeWithContentDescription("向右").performClick()
        compose.onNodeWithContentDescription("向下").performClick()
        compose.onNodeWithText("看不清").performClick()
        assertEquals(listOf(3, 2, 0, 1, -1), answers)
        capture("direction-pad")
    }

    @Test fun darkOptotypeHasWhiteCircleAndDarkSurround() {
        compose.setContent {
            EyeProjectTheme(darkTheme = true) {
                Column(Modifier.fillMaxSize().background(com.zkyjss.eyeproject.core.designsystem.theme.DarkEyeColors.appBackground).padding(20.dp)) {
                    TestStageCard { OptotypeAnswerPad(0, 24.dp, true) {} }
                }
            }
        }
        capture("optotype-dark-circle")
        val field = compose.onNodeWithTag("optotype-field").fetchSemanticsNode().boundsInRoot
        val surround = compose.onNodeWithTag("optotype-surround").fetchSemanticsNode().boundsInRoot
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                .also { view.draw(android.graphics.Canvas(it)) }
        }
        assertEquals(android.graphics.Color.WHITE, bitmap.getPixel((field.center.x + field.width * 0.3f).toInt(), field.center.y.toInt()))
        val outer = bitmap.getPixel((surround.left + 8).toInt(), (surround.top + 8).toInt())
        val parent = bitmap.getPixel((surround.left - 4).toInt(), (surround.top + 8).toInt())
        assertEquals(parent, outer)
        assertTrue(outer != android.graphics.Color.WHITE)
        bitmap.recycle()
    }

    @Test fun invisibleOptotypeDisablesAllFiveAnswerOptions() {
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().padding(20.dp)) {
                    OptotypeAnswerPad(0, 60.dp, false) { error("视标未显示时不可作答") }
                }
            }
        }
        compose.onNodeWithTag("answer-optotype").assertDoesNotExist()
        for (arrow in listOf("向上", "向下", "向左", "向右")) {
            compose.onNodeWithContentDescription(arrow).assertIsNotEnabled()
        }
        compose.onNodeWithText("看不清").assertIsNotEnabled()
    }

    /** 逐组渲染全部演示场景，供人工检查卡通画面。 */
    @Test fun allGuideScenesRender() {
        val groups = GuideMotion.entries.chunked(4)
        var group by androidx.compose.runtime.mutableIntStateOf(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    groups[group].forEach { GuideIllustration(it, it.name, Modifier.height(196.dp)) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_900)
        capture("scenes-1")
        group = 1
        compose.mainClock.advanceTimeBy(2_300)
        capture("scenes-2")
        group = 2
        compose.mainClock.advanceTimeBy(2_700)
        capture("scenes-3")
    }

    @Test fun dryEyeTrialAndCoverCoach() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        var page by androidx.compose.runtime.mutableIntStateOf(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (page == 0) {
                        TrialContent(DryEyeTestUiState(phase = DryEyePhase.Open, trialVisible = false,
                            remainingSeconds = DryEyeProtocol.OPEN_SECONDS - 3, progressFraction = 3f / DryEyeProtocol.OPEN_SECONDS, instruction = "尽量保持睁眼，继续看 E 选方向",
                            phase2BlinkCount = 1)) {}
                    } else {
                        CoverContent(ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.COVER,
                            coverMarks = listOf(CoverMark("遮右眼", 0L, covered = VisionEye.RIGHT))), vm)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithText("持续睁眼").assertExists()
        compose.onNodeWithText("已眨眼 1 次").assertExists()
        compose.onNodeWithText("稳住睁眼 · 35cm 看清 E 字").assertExists()
        capture("dry-eye-open")
        page = 1
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithText("下一步：移开遮盖，双眼注视").assertExists()
        capture("cover-coach")
    }

    /** 渲染真实的干眼页面（非单独组件），确认任务中常驻距离横幅。 */
    @Test fun dryEyeScreenKeepsDistanceBannerDuringTrials() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = DryEyeTestViewModel(context, com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        @Suppress("UNCHECKED_CAST")
        val state = DryEyeEngine::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            .get(vm.engine) as kotlinx.coroutines.flow.MutableStateFlow<DryEyeTestUiState>
        state.value = DryEyeTestUiState(phase = DryEyePhase.Open, trialVisible = true, trialId = 1, direction = 2,
            optotypePx = 40f, remainingSeconds = DryEyeProtocol.OPEN_SECONDS - 3, progressFraction = 3f / DryEyeProtocol.OPEN_SECONDS, faceDetected = true, distanceCm = 40f, gateReady = true)
        compose.setContent { EyeProjectTheme { DryEyeScreen(onBack = {}, onEditSubject = {}, viewModel = vm) } }
        compose.onNodeWithText("已就位").assertIsDisplayed()
        compose.onNodeWithText("持续睁眼").assertIsDisplayed()
        capture("dry-eye-screen-open-ok")
        state.value = state.value.copy(distanceCm = 29f, gateReady = false)
        compose.onNodeWithText("拿远一点").assertIsDisplayed()
        capture("dry-eye-screen-open-close")
        state.value = state.value.copy(distanceCm = 52f)
        compose.onNodeWithText("拿近一点").assertIsDisplayed()
        capture("dry-eye-screen-open-far")
        state.value = state.value.copy(phase = DryEyePhase.Natural, distanceCm = 35f, gateReady = true)
        compose.onNodeWithText("已就位").assertIsDisplayed()
        capture("dry-eye-screen-natural")
    }

    @Test fun backDuringATestAsksFirstAndDistanceWaitsForTheHelper() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        var exits = 0
        var farWaiting by androidx.compose.runtime.mutableStateOf(true)
        var distanceReady by androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            EyeProjectTheme {
                TestSessionLayout("眼位自测", { exits++ }, {}, true, confirmExit = true, statusAtBottom = true,
                    status = { DistanceBanner(distanceStatus(33f, true, 33f, StrabismusProtocol.DISTANCE_TOLERANCE_CM,
                        alignment = true, settling = !distanceReady), compact = true) }) {
                    FarFixationContent(ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.FAR_FIXATION,
                        farWaiting = farWaiting, secondsLeft = 7, faceDetected = true, distanceCm = 33f,
                        alignmentDistanceReady = distanceReady), vm::startFarCountdown)
                }
            }
        }
        // 看远：等协助者确认已在看远处，才显示倒计时
        compose.onNodeWithText("已在看 6 米外的目标，开始").assertIsNotEnabled()
        distanceReady = true
        compose.onNodeWithText("已在看 6 米外的目标，开始").assertIsEnabled()
        capture("strabismus-far-waiting")
        farWaiting = false
        compose.onNodeWithText("已在看 6 米外的目标，开始").assertDoesNotExist()
        compose.onNodeWithText("7").assertExists()
        // 测试中点返回：先弹确认，「继续测试」不离开，「确认退出」才离开
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText(EXIT_TITLE).assertExists()
        compose.onNodeWithText("继续测试").performClick()
        assertEquals(0, exits)
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("确认退出").performClick()
        assertEquals(1, exits)
    }

    @Test fun countdownAndRestUseTimerRings() {
        var rest by androidx.compose.runtime.mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).padding(20.dp),
                    verticalArrangement = Arrangement.Center) {
                    DryEyeTimerForTest(if (rest) DryEyeTestUiState(phase = DryEyePhase.Rest, remainingSeconds = 42, progressFraction = 0.3f)
                        else DryEyeTestUiState(phase = DryEyePhase.Countdown, remainingSeconds = 2, instruction = ScreeningInstructions.countdownCue))
                }
            }
        }
        compose.mainClock.advanceTimeBy(50)
        compose.onNodeWithText("2").assertExists()
        capture("dry-eye-countdown")
        compose.mainClock.autoAdvance = true
        rest = true
        compose.waitForIdle()
        compose.onNodeWithText("42").assertExists()
        capture("dry-eye-rest")
    }

    @Test fun distanceBannersUseRedForNearYellowForFarAndBlueForReady() {
        var dark by mutableStateOf(false)
        compose.setContent {
            EyeProjectTheme(darkTheme = dark) {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DistanceBanner(distanceStatus(28f, true, 40f, 5f))
                    DistanceBanner(distanceStatus(53f, true, 40f, 5f))
                    DistanceBanner(distanceStatus(41f, true, 40f, 5f))
                    DistanceBanner(distanceStatus(0f, false, 40f, 5f), compact = true)
                    Box(Modifier.fillMaxWidth().height(100.dp)) { DistanceEdgeGlow(DistanceZone.TOO_CLOSE) }
                    Box(Modifier.fillMaxWidth().height(100.dp)) { DistanceEdgeGlow(DistanceZone.TOO_FAR) }
                }
            }
        }
        compose.onNodeWithText("当前 28.0 cm").assertExists()
        compose.onNodeWithText("当前 53.0 cm").assertExists()
        capture("distance-feedback")
        dark = true
        compose.waitForIdle()
        capture("distance-feedback-dark")
    }

    @Test fun reportsUseHeroMetricsAndFindings() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        var kind by androidx.compose.runtime.mutableStateOf(ScreeningKind.PRESBYOPIA)
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).verticalScroll(rememberScrollState()).padding(20.dp)) {
                    if (kind == ScreeningKind.PRESBYOPIA) {
                        ScreeningResultContent(ScreeningState(kind = ScreeningKind.PRESBYOPIA, step = ScreeningStep.RESULT,
                            riskLevel = ScreeningRiskLevel.MEDIUM, category = "调节功能较同龄人偏低", presbyopiaPath = PresbyopiaPath.A1,
                            subject = TestSubject("1", "小林", "SELF"),
                            features = mapOf("amplitude_d" to 2.4, "amplitude_age_years" to 53.67, "age_years" to 45.0,
                                "amplitude_both_d" to 2.4, "near_point_cm" to 42.0,
                                "near_both_decimal" to 0.6, "near_right_decimal" to 0.6, "near_left_decimal" to 0.6),
                            evidence = listOf(
                                Evidence("amplitude", "调节能力", EvidenceStatus.ABNORMAL, "原始判定线", components = mapOf(
                                    "both" to EvidenceStatus.ABNORMAL)),
                                Evidence("near", "近视力", EvidenceStatus.NORMAL, "", components = mapOf(
                                    "right" to EvidenceStatus.NORMAL, "left" to EvidenceStatus.NORMAL, "both" to EvidenceStatus.NORMAL)),
                            )), vm)
                    } else {
                        ScreeningResultContent(ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.RESULT,
                            riskLevel = ScreeningRiskLevel.HIGH,
                            features = mapOf("fixation_hde_prism" to -14.0, "fixation_vde_prism" to 1.2,
                                "fixation_hde_ci_half_prism" to 0.5, "fixation_vde_ci_half_prism" to 0.5,
                                "far_hde_prism" to 4.0, "far_vde_prism" to 2.0, "far_hde_ci_half_prism" to 0.8,
                                "far_vde_ci_half_prism" to 0.5, "cover_refix_median_prism" to 2.0, "cover_refix_events" to 2.0),
                            evidence = listOf(
                                Evidence("alignment", "看近 3D 眼位", EvidenceStatus.ABNORMAL, "逐帧标准差", components = mapOf(
                                    "horizontal" to EvidenceStatus.ABNORMAL, "vertical" to EvidenceStatus.NORMAL)),
                                Evidence("far", "看远 3D 眼位", EvidenceStatus.NORMAL, "", components = mapOf(
                                    "horizontal" to EvidenceStatus.NORMAL, "vertical" to EvidenceStatus.NORMAL)),
                                Evidence("cover", "遮盖", EvidenceStatus.NORMAL, ""),
                            )), vm)
                    }
                }
            }
        }
        compose.onNodeWithText("老视评估：中风险").assertExists()
        compose.onNodeWithText("调焦偏弱", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("原始判定线").assertDoesNotExist()
        compose.onNodeWithText("约 54 岁", useUnmergedTree = true).assertDoesNotExist()
        val data = compose.onNodeWithText("查看本次数据").fetchSemanticsNode()
        val restart = compose.onNodeWithText("重新测试").fetchSemanticsNode()
        val glasses = compose.onNodeWithText("换一种戴镜方式再测").fetchSemanticsNode()
        check(data.positionInRoot.y < glasses.positionInRoot.y && glasses.positionInRoot.y < restart.positionInRoot.y)
        capture("report-presbyopia")
        kind = ScreeningKind.STRABISMUS
        compose.onNodeWithText("斜视评估：高风险").assertExists()
        compose.onNodeWithText("14.0 Δ", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("偏高", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("逐帧标准差").assertDoesNotExist()
        capture("report-strabismus")
        compose.onNodeWithText("查看本次数据").performScrollTo().performClick()
        compose.onNodeWithText("本次测试数据").assertExists()
        compose.onNodeWithText("逐帧标准差", substring = true).assertDoesNotExist()
        compose.onNodeWithText("3D", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h960dp-mdpi")
    fun pushRoundsKeepTheUnitOnTheSameLineWithLargeText() {
        val state = ScreeningState(step = ScreeningStep.RESULT, presbyopiaPath = PresbyopiaPath.A1,
            riskLevel = ScreeningRiskLevel.UNKNOWN, findings = listOf("双眼移近：测距中断，已跳过移近"),
            nearPoints = listOf(29f, 30f).map { NearPoint(it, eye = VisionEye.BOTH) })
        val report = checkNotNull(ResultReports.screening(state))
        compose.setContent {
            EyeProjectTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                    Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground)
                        .verticalScroll(rememberScrollState()).padding(20.dp)) {
                        ResultReportView(report, onExport = null, actions = {})
                    }
                }
            }
        }
        compose.onNodeWithText("本次数据不足").assertIsDisplayed()
        capture("report-push-large-text")
        for (text in listOf("29.0", "30.0")) {
            val node = compose.onNodeWithText("$text\u00a0cm", useUnmergedTree = true)
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) {
                it(results)
            }
            assertEquals(1, results.single().lineCount)
            val layout = results.single()
            assertEquals(layout.layoutInput.text.length, layout.getLineEnd(0, visibleEnd = true))
            assertTrue(!layout.isLineEllipsized(0) && layout.getLineRight(0) <= layout.size.width)
        }
    }

    @Test fun colorReportWorksOnNarrowScreensWithLargeText() {
        // 色觉分组及错读判断由共享核心测试覆盖，这里验证两个屏幕尺寸下的读数布局。
        val report = ResultReport(
            kind = "COLOR_VISION", level = ScreeningRiskLevel.HIGH, badge = "高风险", title = "色觉评估：高风险",
            advice = "多张图没有读对，建议到眼科检查色觉。", mood = ResultMood.CONCERNED,
            metrics = emptyList(), evidence = emptyList(), problems = emptyList(), sections = emptyList(), version = "",
            readings = listOf(
                ResultReading("绿色觉图", "答对 0/4", EvidenceStatus.ABNORMAL, "错读较多"),
                ResultReading("红色觉图", "答对 4/4", EvidenceStatus.NORMAL, "正常"),
            ),
        )
        var compact by mutableStateOf(false)
        compose.setContent {
            EyeProjectTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (compact) 1.5f else 1f)) {
                    Column(Modifier.width(if (compact) 320.dp else 390.dp).fillMaxHeight()
                        .background(LocalEyeColors.current.appBackground).verticalScroll(rememberScrollState()).padding(20.dp)) {
                        ResultReportView(report, onExport = {}, actions = {
                            EyeButton("重新检测", EyeButtonRole.PRIMARY, {}, Modifier.fillMaxWidth())
                        })
                    }
                }
            }
        }
        compose.onNodeWithText("绿色觉图", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("答对 0/4", useUnmergedTree = true).assertIsDisplayed()
        capture("report-color")
        compact = true
        compose.onNodeWithText("错读较多", useUnmergedTree = true).assertIsDisplayed()
        capture("report-color-large-text")
        compose.onNodeWithText("重新检测").performScrollTo().assertIsDisplayed()
    }

    @Test fun dryEyeReportLayout() {
        val session = DryEyeSession(60, 0.5f,
            (0 until 26).map { DryEyeTrial(DryEyeStage.NATURAL, it * 2.3f, 0.5f, 0, 0, 900L, 40f, 30f) } +
                (0 until 8).map { DryEyeTrial(DryEyeStage.OPEN, 60f + it * 2.3f, if (it < 3) 0.5f else 0.25f, 0, if (it % 2 == 0) 0 else 1, 900L, 40f, 30f) },
            (1..22).map { it * 2.6f } + listOf(64f, 70f), 0.95, 0.9, 0.05, false, true)
        val report = DryEyeAssessment.evaluate(session, mapOf("干眼症状" to "眼睛发干、发涩", "症状频率" to "经常"))
        compose.setContent {
            EyeProjectTheme {
                Column(Modifier.fillMaxSize().background(LocalEyeColors.current.appBackground).verticalScroll(rememberScrollState()).padding(20.dp)) {
                    DryEyeResultForTest(DryEyeTestUiState(phase = DryEyePhase.Result, report = report, fields = mapOf("症状频率" to "经常")))
                }
            }
        }
        compose.onNodeWithText("判断依据").assertExists()
        capture("report-dry-eye")
    }

    /** 品牌标志与字标的大尺寸渲染（亮/暗），用于检查 Logo 细节。 */
    @Test fun brandMarkRender() {
        compose.setContent {
            Row(Modifier.fillMaxSize()) {
                for (dark in listOf(false, true)) {
                    EyeProjectTheme(darkTheme = dark) {
                        Column(Modifier.weight(1f).fillMaxHeight().background(LocalEyeColors.current.appBackground).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp)) {
                            EyeBrandMark(size = 160.dp)
                            EyeBrandMark(size = 48.dp)
                            EyeBrandLockup()
                        }
                    }
                }
            }
        }
        compose.onAllNodesWithText("眼健康助手").assertCountEquals(2)
        capture("brand")
    }

    @Test fun coverRecoveryRemainsReachableAndRestartsWithoutMarkingAnAction() {
        val context = compose.activity
        val vm = ScreeningTestViewModel(context,
            com.zkyjss.eyeproject.core.camera.CameraController(context),
            com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider(context), TestScreeningRecordRepository(context), TestSubjectRepository(), TestExplanationRepository())
        @Suppress("UNCHECKED_CAST")
        val state = ScreeningEngine::class.java.getDeclaredField("_state").apply { isAccessible = true }
            .get(vm.engine) as kotlinx.coroutines.flow.MutableStateFlow<ScreeningState>
        state.value = ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.COVER,
            coverRetryAvailable = true, warning = "暂未识别到指定动作，请保持头和手机不动。")
        compose.setContent { EyeProjectTheme {
            val s by vm.state.collectAsState()
            TestSessionLayout("眼位自测", {}, {}, true) { CoverContent(s, vm) }
        } }
        compose.onNodeWithText("重新识别本段").performScrollTo().assertIsDisplayed()
        capture("cover-recovery")
        compose.onNodeWithText("重新识别本段").performClick()
        compose.onNodeWithText("重新识别本段").assertDoesNotExist()
        assertTrue(vm.state.value.coverMarks.isEmpty())
        assertEquals(ScreeningStep.COVER, vm.state.value.step)
        compose.runOnIdle { vm.engine.close() }
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(700)
        val bitmap = compose.runOnIdle {
            val view = if (name == "test-settings" || name == "test-help") android.view.inspector.WindowInspector.getGlobalWindowViews().last()
                else compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
        }
        val dirs = listOf("build/reports/ui")
        for (dir in dirs) {
            val output = File("$dir/$name.png")
            output.parentFile?.mkdirs()
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
