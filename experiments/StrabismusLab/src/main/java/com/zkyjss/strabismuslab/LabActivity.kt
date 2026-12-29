package com.zkyjss.strabismuslab

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zkyjss.eyeproject.core.camera.CameraController
import com.zkyjss.eyeproject.strabismuslab.LabCodingScheme
import com.zkyjss.eyeproject.strabismuslab.LabFullScreenPlan
import com.zkyjss.eyeproject.strabismuslab.LabLiveState
import com.zkyjss.eyeproject.strabismuslab.LabProtocolConfig
import com.zkyjss.eyeproject.strabismuslab.LabRiskGrade
import com.zkyjss.eyeproject.strabismuslab.LabSessionReport
import com.zkyjss.eyeproject.strabismuslab.LabStage
import com.zkyjss.eyeproject.strabismuslab.LabStimulusLayout
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LabActivity : ComponentActivity() {
    private val viewModel by viewModels<LabViewModel>()
    private lateinit var camera: CameraController
    private lateinit var feedback: LabAndroidFeedback
    private var cameraGeneration: Int? = null
    private var previewViewRef: PreviewView? = null
    private var lastSearchRadius: Float = 0.80f
    private var lastBoundWithPreview: Boolean = true
    private var hasPermission by mutableStateOf(false)
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        camera = CameraController(applicationContext)
        feedback = LabAndroidFeedback(applicationContext)

        setContent {
            StrabismusLabTheme {
                val ui by viewModel.ui.collectAsStateWithLifecycle()
                val live by viewModel.live.collectAsStateWithLifecycle()
                var requested by rememberSaveable { mutableStateOf(false) }
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { refreshCamera(ui.destination, ui.config.searchRadiusFraction) }

                // 全屏台架保留系统亮度，其余既有光源继续按原协议执行。
                val screenSetting = remember(ui.workspace, ui.destination) {
                    if (ui.workspace == LabWorkspace.FULL_SCREEN && ui.destination == LabDestination.CAPTURE) {
                        val value = android.provider.Settings.System.getInt(
                            contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, -1,
                        )
                        if (value in 0..255) value / 255.0 else -1.0
                    } else 1.0
                }
                DisposableEffect(ui.destination, ui.workspace) {
                    val lp = window.attributes
                    if (ui.destination == LabDestination.CAPTURE && ui.workspace != LabWorkspace.FULL_SCREEN) {
                        lp.screenBrightness = 1.0f
                        window.attributes = lp
                    } else {
                        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        window.attributes = lp
                    }
                    onDispose {
                        val restore = window.attributes
                        restore.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        window.attributes = restore
                    }
                }

                // 目的页或搜索半径变化时动态重绑前摄（控制台带预览，采集舞台无预览全速 4K 分析）
                LaunchedEffect(ui.destination, ui.config.searchRadiusFraction, hasPermission, resumed) {
                    refreshCamera(ui.destination, ui.config.searchRadiusFraction)
                }

                // 主动光学采集阶段锁定 AE/AWB，防止白点明灭引发自动测光压暗环境反光；切回准备页或退出时自动恢复
                LaunchedEffect(ui.destination, live.stage, live.stageWaitingConfirm) {
                    val lockAe = ui.destination == LabDestination.CAPTURE &&
                        live.stage.usesOpticalStimulus &&
                        !live.stageWaitingConfirm
                    // 全屏先让中灰画面完成测光，再由显示回调请求锁定。返回准备页时同样解锁。
                    if (!lockAe || ui.workspace != LabWorkspace.FULL_SCREEN) camera.setExposureLocked(lockAe)
                }

                var previous by remember { mutableStateOf(ui.destination) }
                LaunchedEffect(ui.destination) {
                    if (previous == LabDestination.CAPTURE && ui.destination == LabDestination.DASHBOARD) {
                        feedback.play(LabAndroidFeedback.Cue.COMPLETE)
                        feedback.speak("已保存采集记录")
                    } else if (ui.destination == LabDestination.CONSOLE || ui.destination == LabDestination.HOME) {
                        feedback.stopSpeech()
                    }
                    previous = ui.destination
                }

                when (ui.destination) {
                    LabDestination.HOME -> LabHomeScreen(
                        feedback = feedback,
                        historySize = ui.history.size,
                        onOpen = viewModel::openWorkspace,
                        onHistory = viewModel::openHistory,
                    )
                    LabDestination.CONSOLE -> ConsoleScreen(
                        onBack = viewModel::backHome,
                        ui = ui,
                        live = live,
                        hasPermission = hasPermission,
                        onRequestPermission = {
                            if (requested && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                                startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", packageName, null),
                                    ),
                                )
                            } else {
                                requested = true
                                permissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        },
                        onAttachPreview = { pv ->
                            previewViewRef = pv
                            refreshCamera(ui.destination, ui.config.searchRadiusFraction, force = true)
                        },
                        onUpdateConfig = viewModel::updateConfig,
                        onFixedDual = viewModel::setFixedDual,
                        onToggleOverlay = viewModel::setPreviewOverlay,
                        onStart = viewModel::startCapture,
                        onOpenHistory = viewModel::openHistory,
                    )

                    LabDestination.CAPTURE -> CaptureStageScreen(
                        bench = ui.workspace == LabWorkspace.BENCH,
                        fullScreen = ui.workspace == LabWorkspace.FULL_SCREEN,
                        fixedDual = if (ui.workspace == LabWorkspace.NEAR) ui.pilot?.dual ?: ui.fixedDual else null,
                        live = live,
                        config = ui.config,
                        analyzing = ui.analyzing,
                        feedback = feedback,
                        onDisplayTick = {
                            viewModel.onDisplayFrameTick(screenSetting).also { tick ->
                                if (tick.requestExposureLock) camera.setExposureLocked(true)
                            }
                        },
                        onConfirmStage = viewModel::confirmStageReady,
                        onManualCover = {
                            feedback.play(LabAndroidFeedback.Cue.CONFIRM)
                            viewModel.manualAdvanceCover()
                        },
                        onSkipStage = {
                            feedback.play(LabAndroidFeedback.Cue.TICK)
                            viewModel.skipStage()
                        },
                        onFinishEarly = {
                            if (ui.workspace != LabWorkspace.FULL_SCREEN) feedback.play(LabAndroidFeedback.Cue.TICK)
                            viewModel.finishEarlyAndAnalyze()
                        },
                        onCancel = {
                            feedback.stopSpeech()
                            viewModel.cancelCapture()
                        },
                    )

                    LabDestination.DASHBOARD -> {
                        val report = ui.activeReport
                        if (report != null) {
                            LabDashboardScreen(
                                report = report,
                                onBack = viewModel::backHome,
                                onExport = { fmt ->
                                    val intent = viewModel.buildExportIntent(report, fmt)
                                    startActivity(Intent.createChooser(intent, fmt.label))
                                },
                            )
                        } else {
                            viewModel.backToConsole()
                        }
                    }

                    LabDestination.HISTORY -> HistoryScreen(
                        entries = ui.history,
                        onBack = viewModel::backHome,
                        onOpen = { viewModel.openReport(it.report) },
                        onDelete = { viewModel.deleteSession(it.sessionId) },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        hasPermission = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        refreshCamera(viewModel.ui.value.destination, viewModel.ui.value.config.searchRadiusFraction)
    }

    override fun onPause() {
        feedback.stopSpeech()
        resumed = false
        stopCamera()
        super.onPause()
    }

    override fun onDestroy() {
        feedback.release()
        super.onDestroy()
    }

    private fun refreshCamera(destination: LabDestination, searchRadius: Float, force: Boolean = false) {
        hasPermission = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val needsCamera = destination == LabDestination.CONSOLE || destination == LabDestination.CAPTURE
        if (!resumed || !hasPermission || !needsCamera) {
            stopCamera()
            return
        }
        val wantPreview = destination == LabDestination.CONSOLE
        if (wantPreview && previewViewRef == null) return
        if (!force && cameraGeneration != null && lastBoundWithPreview == wantPreview && lastSearchRadius == searchRadius) {
            return
        }
        stopCamera()
        lastBoundWithPreview = wantPreview
        lastSearchRadius = searchRadius
        // 与临床版一致，逐帧取实际镜头和裁剪。传感器时基只影响时间配对。
        val paired = viewModel.ui.value.workspace == LabWorkspace.FULL_SCREEN
        cameraGeneration = camera.start(
            lifecycleOwner = this,
            previewView = if (wantPreview) previewViewRef else null,
            onFrame = { frame ->
                if (!paired) viewModel.onCameraFrame(
                    frame = frame,
                    exposureSec = camera.latestExposureSec,
                    exposureLocked = camera.isExposureLocked,
                )
            },
            onError = { err -> runOnUiThread { viewModel.onCameraError(err.message ?: "相机错误") } },
            opticalPrecision = true,
            measureOptics = true,
            screenGlintSearchRadius = searchRadius,
            onOpticalFrame = if (paired) {
                { frame, _, sensorMs, capture, skipped ->
                    viewModel.onFullScreenFrame(frame, sensorMs, camera.opticalCameraId, capture, skipped)
                }
            } else null,
        )
    }

    private fun stopCamera() {
        cameraGeneration?.let(camera::stopIfGeneration)
        cameraGeneration = null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConsoleScreen(
    onBack: () -> Unit,
    ui: LabAppUiState,
    live: LabLiveState,
    hasPermission: Boolean,
    onRequestPermission: () -> Unit,
    onAttachPreview: (PreviewView) -> Unit,
    onUpdateConfig: ((LabProtocolConfig) -> LabProtocolConfig) -> Unit,
    onFixedDual: (Boolean) -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onStart: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val cfg = ui.config
    val custom = ui.workspace == LabWorkspace.CUSTOM
    val clinical = ui.workspace == LabWorkspace.CLINICAL
    val bench = ui.workspace == LabWorkspace.BENCH
    val near = ui.workspace == LabWorkspace.NEAR
    val fullScreen = ui.workspace == LabWorkspace.FULL_SCREEN
    val pilot = ui.pilot
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LabColors.canvas)
            .safeDrawingPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 顶栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("返回", style = LabType.body)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(ui.workspace.title, style = LabType.title)
                }
                OutlinedButton(
                    onClick = onOpenHistory,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = LabShapes.pill,
                    border = androidx.compose.foundation.BorderStroke(1.dp, LabColors.hairlineStrong),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    LabVectorIcon(LabGlyph.LIST, tint = LabColors.inkPrimary, size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("记录 ${ui.history.size}", style = LabType.caption, color = LabColors.inkPrimary)
                }
            }

            if (!custom) {
                val hint = when {
                    clinical -> "手机保持 33 cm，先看近，再注视 6 m 外的目标。"
                    fullScreen -> "保持 33 cm，中央蓝点固定不动，背景区块只用于科研编码。"
                    near -> "保持 33 cm，稳定后自动开始。全程看蓝色小点。"
                    bench -> "手动开始 8 秒单灯测试。保存显示时序和曝光日志。"
                    else -> "看近 8 秒，稳定后自动开始。配对录像请用 iPhone。"
                }
                Text(hint, style = LabType.body, color = LabColors.inkSecondary)
                if (!bench && pilot == null && cfg.codingScheme.usesTemporalCode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("加做遮盖对照（可选）", style = LabType.body, modifier = Modifier.weight(1f))
                        androidx.compose.material3.Switch(checked = cfg.includeCover, onCheckedChange = { value ->
                            onUpdateConfig { it.copy(includeCover = value) }
                        })
                    }
                }
            }
            // 未授权时直接在底部请求相机，避免空黑框挤压采集条件。
            if (hasPermission) Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LabColors.surface, LabShapes.card)
                    .border(1.dp, LabColors.hairline, LabShapes.card)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    if (live.faceDetected) LabColors.verified else LabColors.caution,
                                    LabShapes.pill,
                                ),
                        )
                        Text("实时取景", style = LabType.section)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("叠加标注", style = LabType.microMono)
                        Switch(
                            checked = ui.showPreviewOverlay,
                            onCheckedChange = onToggleOverlay,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = LabColors.onAccent,
                                checkedTrackColor = LabColors.accent,
                                uncheckedThumbColor = LabColors.inkSecondary,
                                uncheckedTrackColor = LabColors.surfaceElevated,
                            ),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(4f / 3f)
                        .clip(LabShapes.control)
                        .background(LabColors.stimulusBlack)
                        .border(1.dp, LabColors.hairline, LabShapes.control),
                    contentAlignment = Alignment.Center,
                ) {
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                                onAttachPreview(this)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (ui.showPreviewOverlay) {
                        ViewfinderOpticsOverlay(live = live, modifier = Modifier.fillMaxSize())
                    }
                    // 顶部精简光学 HUD
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        HudBadge(
                            text = if (live.distanceCm > 0f) {
                                String.format("%.1f / %d cm", live.distanceCm, cfg.targetDistanceCm.toInt())
                            } else "-- / ${cfg.targetDistanceCm.toInt()} cm",
                            color = if (live.distanceOk) LabColors.verified else LabColors.caution,
                        )
                        HudBadge(
                            text = String.format("%.0f fps · L%d/R%d", live.fps, live.leftCandidates.size, live.rightCandidates.size),
                            color = LabColors.accent,
                        )
                    }
                }

                // 详细遥测只在自定义页显示。
                if (custom) Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MiniTelemetry("虹膜 L/R", "${live.leftIrisDiameterPx.toInt()}/${live.rightIrisDiameterPx.toInt()} px", Modifier.weight(1f))
                    MiniTelemetry("偏航 YAW", live.yawDeg?.let { String.format("%+.0f°", it) } ?: "—", Modifier.weight(1f))
                    MiniTelemetry("俯仰 PITCH", live.pitchDeg?.let { String.format("%+.0f°", it) } ?: "—", Modifier.weight(1f))
                    MiniTelemetry("可见对比", "${live.leftVisibilityContrast?.toInt() ?: 0}/${live.rightVisibilityContrast?.toInt() ?: 0}", Modifier.weight(1f))
                }
            }

            // 受试者与临床真值元数据
            LabCard(if (bench) "实验编号" else "采集条件") {
                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = LabColors.accent,
                    unfocusedBorderColor = LabColors.hairline,
                    focusedTextColor = LabColors.inkPrimary,
                    unfocusedTextColor = LabColors.inkPrimary,
                    focusedLabelColor = LabColors.accent,
                    unfocusedLabelColor = LabColors.inkSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = cfg.subjectId,
                        onValueChange = { v -> onUpdateConfig { it.copy(subjectId = v) } },
                        label = { Text("匿名编号", style = LabType.caption) },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.weight(1f),
                    )
                    if (clinical || custom) OutlinedTextField(
                        value = cfg.clinicalNote,
                        onValueChange = { v -> onUpdateConfig { it.copy(clinicalNote = v) } },
                        label = { Text("PACT 真值备注", style = LabType.caption) },
                        placeholder = { Text("如 XT 20Δ", style = LabType.caption, color = LabColors.inkTertiary) },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (!bench) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("裸眼", "框架眼镜", "隐形眼镜").forEach { g ->
                        SelectPill(g, cfg.glassesState == g) { onUpdateConfig { it.copy(glassesState = g) } }
                    }
                }
                if (!bench && !near) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("室内自然光", "背窗强反光", "诊室强光", "暗室").forEach { l ->
                        SelectPill(l, cfg.lightingCondition == l) { onUpdateConfig { it.copy(lightingCondition = l) } }
                    }
                }
            }

            // 光码与算法参数（v0.8 + 0.80R）
            if (ui.invalidPilot) {
                Text("本批编号为 P16-G01 至 G04 或 P16-N01 至 N04", style = LabType.body, color = LabColors.caution)
            } else if (near && pilot != null) {
                LabCard(if (ui.historyReady) pilot.title else "正在核对已录条目") {
                    Text(pilot.order, style = LabType.metricMono, color = LabColors.accent)
                    if (!pilot.finished && cfg.glassesState != pilot.correction) {
                        Text("请核对编号和矫正方式，本组为" + pilot.correction, style = LabType.body, color = LabColors.caution)
                    } else Text(pilot.instruction, style = LabType.body)
                }
            } else if (near) {
                LabCard("灯位") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectPill("固定双灯", ui.fixedDual) { onFixedDual(true) }
                        SelectPill("中心单灯", !ui.fixedDual) { onFixedDual(false) }
                    }
                }
            } else if (!clinical && !custom && !fullScreen) {
                LabCard("单灯对照") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(LabCodingScheme.M_SEQUENCE to "编码", LabCodingScheme.STEADY to "常亮",
                            LabCodingScheme.DARK to "暗场").forEach { (scheme, label) ->
                            SelectPill(label, cfg.codingScheme == scheme) {
                                onUpdateConfig { it.copy(codingScheme = scheme, includeCover = it.includeCover && scheme.usesTemporalCode) }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(33f, 25f).forEach { distance ->
                            SelectPill(distance.toInt().toString() + " cm", cfg.targetDistanceCm == distance) {
                                onUpdateConfig {
                                    it.copy(targetDistanceCm = distance,
                                        stimulusDiameterMm = if (distance == 33f) 32.0 else 22.0,
                                        lightOffsetYMm = if (distance == 33f) 27.0 else 22.0)
                                }
                            }
                        }
                    }
                }
            }
            if (fullScreen) LabCard("全屏编码映光") {
                Text("3×2 竖屏大区 · 每槽 3 区亮 / 3 区暗 · 64 槽 · 125 ms", style = LabType.body)
                Text("仅供台架。大面积黑白交替，请勿直视或让儿童观看。沿用系统亮度，编码时静默。",
                    style = LabType.caption, color = LabColors.inkSecondary)
            }
            if (custom) LabCard("光码协议与光学参数") {
                Text("编码方案（CornealCodeLab v0.8）", style = LabType.caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabCodingScheme.entries.forEach { scheme ->
                        SelectPill(scheme.label, cfg.codingScheme == scheme) {
                            val nextChip = if (scheme == LabCodingScheme.MANCHESTER && cfg.chipDurationMs < 500L) 500L else cfg.chipDurationMs
                            onUpdateConfig { it.copy(codingScheme = scheme, chipDurationMs = nextChip) }
                        }
                    }
                }

                HorizontalDivider(color = LabColors.hairline)

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("虹膜搜索半径", style = LabType.caption)
                    Text(String.format("%.2f R（覆盖 %.0f%% 面积）", cfg.searchRadiusFraction, cfg.searchRadiusFraction * cfg.searchRadiusFraction * 100), style = LabType.microMono, color = LabColors.accent)
                }
                Slider(
                    value = cfg.searchRadiusFraction,
                    onValueChange = { r -> onUpdateConfig { it.copy(searchRadiusFraction = (r * 20).toInt() / 20f) } },
                    valueRange = 0.60f..0.90f,
                    steps = 5,
                    colors = SliderDefaults.colors(thumbColor = LabColors.accent, activeTrackColor = LabColors.accent, inactiveTrackColor = LabColors.hairline),
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("码元时长", style = LabType.caption)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(125L, 250L, 500L).forEach { ms ->
                            SelectPill("${ms}ms", cfg.chipDurationMs == ms) { onUpdateConfig { it.copy(chipDurationMs = ms) } }
                        }
                    }
                }

                HorizontalDivider(color = LabColors.hairline)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("测试流程", style = LabType.caption)
                    Text("目标 ${cfg.targetDistanceCm.toInt()} cm · 约 ${cfg.estimatedDurationSec}s", style = LabType.microMono, color = LabColors.accent)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectPill("看近 ${cfg.nearDurationSec}s", cfg.includeNear) { onUpdateConfig { it.copy(includeNear = !it.includeNear) } }
                    SelectPill("看远 ${cfg.farDurationSec}s", cfg.includeFar) { onUpdateConfig { it.copy(includeFar = !it.includeFar) } }
                    SelectPill("遮盖对照 4 步", cfg.includeCover) { onUpdateConfig { it.copy(includeCover = !it.includeCover) } }
                    SelectPill("追踪 ${cfg.pursuitDurationSec}s", cfg.includePursuit) { onUpdateConfig { it.copy(includePursuit = !it.includePursuit) } }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("工作距离", style = LabType.caption)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(25f, 33f).forEach { dist ->
                            SelectPill("${dist.toInt()} cm", kotlin.math.abs(cfg.targetDistanceCm - dist) < 0.5f) {
                                onUpdateConfig { it.copy(targetDistanceCm = dist) }
                            }
                        }
                    }
                }
            }

            ui.cameraError?.let { err ->
                Text(err, style = LabType.caption, color = LabColors.danger)
            }
            ui.statusBanner?.let { msg ->
                Text(msg, style = LabType.caption, color = LabColors.caution)
            }
        }

        // 底部悬浮主 CTA
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(LabColors.canvas.copy(alpha = 0.94f))
                .border(1.dp, LabColors.hairline)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Button(
                onClick = if (hasPermission) onStart else onRequestPermission,
                enabled = !hasPermission || (cfg.activeStages.isNotEmpty() && cfg.subjectId.isNotBlank() && ui.pilotReady),
                shape = LabShapes.control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = LabColors.accent,
                    contentColor = LabColors.onAccent,
                    disabledContainerColor = LabColors.surfaceElevated,
                    disabledContentColor = LabColors.inkSecondary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                val label = when {
                    !hasPermission -> "允许使用前置相机"
                    cfg.subjectId.isBlank() -> "请填写匿名编号"
                    cfg.activeStages.isEmpty() -> "请选择测试阶段"
                    clinical -> if (cfg.includeCover) "看近、看远与遮盖对照" else "看近与看远"
                    fullScreen -> "准备全屏编码实验"
                    bench -> "准备单灯测试"
                    else -> "开始采集  ·  约 " + cfg.estimatedDurationSec + " 秒"
                }
                Text(label, style = LabType.section, color = androidx.compose.material3.LocalContentColor.current)
            }
        }
    }
}

/** 纯黑 #000000 光学采集舞台：贴近前摄 60Hz 光码白点发射 + 极简科研遥测底栏。 */
@Composable
private fun CaptureStageScreen(
    bench: Boolean,
    fullScreen: Boolean,
    fixedDual: Boolean?,
    live: LabLiveState,
    config: LabProtocolConfig,
    analyzing: Boolean,
    feedback: LabAndroidFeedback,
    onDisplayTick: () -> LabDisplayTick,
    onConfirmStage: () -> Unit,
    onManualCover: () -> Unit,
    onSkipStage: () -> Unit,
    onFinishEarly: () -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler { if (!analyzing) onCancel() }
    var renderedIntensity by remember { mutableFloatStateOf(1f) }
    var lowerLamp by remember(live.stage, live.stageWaitingConfirm) { mutableStateOf(false) }
    var renderedMask by remember(live.stage, live.stageWaitingConfirm) { mutableIntStateOf(0) }
    val density = LocalDensity.current

    // 进入全屏倒计时即停止提示。延迟引导不得在编码阶段重新触发。
    LaunchedEffect(fullScreen, live.countdownSec > 0) {
        if (fullScreen && live.countdownSec > 0) feedback.stopSpeech()
    }
    LaunchedEffect(live.stage, live.stageWaitingConfirm) {
        if (live.stageWaitingConfirm && live.stageBriefingBody.isNotBlank()) {
            feedback.play(LabAndroidFeedback.Cue.PHASE)
            feedback.speak(if (bench) "台架就绪，请确认后开始" else live.stageBriefingBody)
        } else if (!fullScreen && !live.stageWaitingConfirm && live.stage != LabStage.IDLE && live.stage != LabStage.COMPLETED) {
            feedback.play(LabAndroidFeedback.Cue.START)
            if (!bench) when (live.stage) {
                LabStage.NEAR_FIXATION -> feedback.speak(when {
                    config.codingScheme == LabCodingScheme.DARK -> "保持正视"
                    else -> "开始看近，盯住灯中央的小点"
                })
                LabStage.FAR_FIXATION -> feedback.speak("开始看远，盯住远处目标")
                LabStage.COVER_TEST -> feedback.speak(live.coverInstruction.ifBlank { "开始动态遮盖" })
                LabStage.PURSUIT -> feedback.speak("跟随橙点，头别动")
                else -> Unit
            }
        }
    }
    // 等待稳定时才播报位置提示，避免在有效采集中因眨眼打断。
    val distanceHint = if (!bench && live.stageWaitingConfirm && live.countdownSec == 0 && !live.readyForCapture) live.readinessMessage else null
    LaunchedEffect(distanceHint, live.stage) {
        if (distanceHint == null) return@LaunchedEffect
        kotlinx.coroutines.delay(3500)
        while (isActive) {
            feedback.speak(distanceHint)
            kotlinx.coroutines.delay(5000)
        }
    }
    // 倒计时 3-2-1 节拍音
    LaunchedEffect(live.stage, live.warning) {
        if (!fullScreen && !bench && !live.stageWaitingConfirm && config.codingScheme.usesTemporalCode) {
            live.warning?.let { feedback.speak(it, interrupt = false) }
        }
    }
    LaunchedEffect(live.remainingSec, live.stageWaitingConfirm) {
        if (!fullScreen && !live.stageWaitingConfirm && live.remainingSec in 1..3) {
            feedback.play(LabAndroidFeedback.Cue.COUNT)
        }
    }
    // 遮盖识别确认与下一步语音：执行动作后播报“保持”，保持结束进入下一步时播报下一动作
    var prevCoverHolding by remember { mutableStateOf(false) }
    var prevCoverStepIdx by remember { mutableStateOf(-1) }
    LaunchedEffect(live.stage, live.stageWaitingConfirm, live.coverStepIndex, live.coverHolding) {
        if (live.stage != LabStage.COVER_TEST || live.stageWaitingConfirm) {
            prevCoverHolding = false
            prevCoverStepIdx = -1
        } else if (live.coverHolding && !prevCoverHolding) {
            prevCoverHolding = true
            prevCoverStepIdx = live.coverStepIndex
            feedback.play(LabAndroidFeedback.Cue.CONFIRM)
            feedback.speak("保持")
        } else if (!live.coverHolding && live.coverStepIndex != prevCoverStepIdx && live.coverInstruction.isNotBlank()) {
            val isInitialStep = prevCoverStepIdx == -1 && live.coverStepIndex == 0
            prevCoverHolding = false
            prevCoverStepIdx = live.coverStepIndex
            if (!isInitialStep) {
                feedback.play(LabAndroidFeedback.Cue.TICK)
                feedback.speak(live.coverInstruction)
            }
        } else if (!live.coverHolding && prevCoverHolding) {
            prevCoverHolding = false
        }
    }

    // 掩码和显示事件取自同一次刷新回调。相机回调可能滞后，不能用它结束灰屏。
    LaunchedEffect(live.stage, live.stageWaitingConfirm, analyzing) {
        if (analyzing || (live.stageWaitingConfirm && !fullScreen)) return@LaunchedEffect
        while (isActive) {
            withFrameNanos {
                val tick = onDisplayTick()
                lowerLamp = tick.lowerLamp || (live.stage == LabStage.COVER_TEST && tick.code < 0.0)
                renderedIntensity = tick.intensity
                renderedMask = tick.screenMask
            }
        }
    }

    // P0-2：根据物理直径（mm）换算屏幕逻辑像素直径（支持静态放大至 32 mm ≈ 202 dp，采集中恒定不缩放）
    val dotDiameterDp = (config.stimulusDiameterMm * 6.3).coerceIn(28.0, 220.0).dp
    val fixDiameterDp = (config.fixationDotDiameterMm * 6.3).coerceIn(0.0, 26.0).dp

    val isDarkControl = config.codingScheme == LabCodingScheme.DARK && live.stage != LabStage.COVER_TEST
    val priming = live.stageWaitingConfirm || live.inReactionBuffer
    val showLight = !fullScreen && !isDarkControl && live.stage.usesOpticalStimulus && (!bench || !live.stageWaitingConfirm)
    val fixed = fixedDual != null && live.stage == LabStage.NEAR_FIXATION
    val fullScreenStage = fullScreen && live.stage == LabStage.NEAR_FIXATION && !analyzing
    val fullScreenActive = fullScreenStage && !live.stageWaitingConfirm

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LabColors.stimulusBlack)
            .then(if (fullScreenStage) Modifier else Modifier.safeDrawingPadding()),
    ) {
        // 顶部贴近前置摄像头的光学编码白点（纯黑画布，真实 0% 灭灯；ON/OFF/STEADY 全程保持中心低亮度微固视点与外定位细环；DARK 阴性对照保留绝对纯黑）
        if (fullScreenStage) {
            val plan = remember { LabFullScreenPlan() }
            Canvas(Modifier.fillMaxSize()) {
                val mask = renderedMask
                if (!fullScreenActive || mask == 0) {
                    // 中灰为屏幕输入码值，实际亮度与面板响应有关。
                    drawRect(color = LabColors.stimulusMidGray)
                } else {
                    val tileWidth = size.width / plan.columns
                    val tileHeight = size.height / plan.rows
                    for (tile in 0 until plan.tileCount) {
                        val x = plan.tileColumn(tile) * tileWidth
                        val y = plan.tileRow(tile) * tileHeight
                        val on = (mask and (1 shl tile)) != 0
                        drawRect(
                            color = if (on) LabColors.stimulusWhite else LabColors.stimulusBlack,
                            topLeft = Offset(x, y),
                            size = androidx.compose.ui.geometry.Size(tileWidth, tileHeight),
                        )
                    }
                }
                val dotRadius = 6.dp.toPx()
                val guardRadius = 15.dp.toPx()
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(LabColors.stimulusBlack, guardRadius, center)
                drawCircle(
                    color = LabColors.inkPrimary.copy(alpha = 0.72f),
                    radius = guardRadius,
                    center = center,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx()),
                )
                drawCircle(LabColors.accent, dotRadius, center)
            }
            if (fullScreenActive) TextButton(
                onClick = onFinishEarly,
                colors = ButtonDefaults.textButtonColors(containerColor = LabColors.surface),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .safeDrawingPadding()
                    .padding(8.dp)
                    .heightIn(min = 48.dp),
            ) {
                Text("结束并保存", style = LabType.caption, color = LabColors.inkPrimary)
            }
        } else if ((fixed || live.stage == LabStage.COVER_TEST) && showLight) {
            // 两灯相距 40 mm。注视点固定，不随灯位移动。
            Canvas(Modifier.fillMaxSize()) {
                val radius = dotDiameterDp.toPx() / 2
                val top = Offset(size.width / 2, radius + 6.dp.toPx())
                val gap = (40 * 6.3).dp.toPx()
                val middle = top + Offset(0f, gap / 2)
                val lamp = if (fixed && fixedDual == false) middle else if (!priming && lowerLamp) top + Offset(0f, gap) else top
                if (!fixed || !analyzing && (priming || renderedIntensity > .5f)) drawCircle(LabColors.stimulusWhite, radius, lamp)
                if (fixed) drawCircle(LabColors.stimulusBlack, fixDiameterDp.toPx() / 2, middle)
                drawCoverFocus(middle, fixDiameterDp.toPx() / 2)
            }
        } else if (showLight) {
            val lum = if (priming) 1f else renderedIntensity.coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 1.dp)
                    .size(dotDiameterDp + 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val dotRadiusPx = with(density) { (dotDiameterDp / 2f).toPx() }
                    if (live.stage != LabStage.FAR_FIXATION) {
                        drawCircle(
                            color = LabColors.accent.copy(alpha = 0.45f),
                            radius = with(density) { ((dotDiameterDp + 10.dp) / 2f).toPx() },
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = with(density) { 1.5.dp.toPx() }),
                        )
                    }
                    if (lum > 0.005f) {
                        drawCircle(color = Color(lum, lum, lum, 1f), radius = dotRadiusPx)
                    }
                    if (live.stage != LabStage.FAR_FIXATION) drawNearFocus(fixDiameterDp.toPx() / 2)
                }
            }
        }

        // 平滑追踪阶段：纯黑画布上的高精度橙金移动目标点（确认开始后显示）
        if (live.stage == LabStage.PURSUIT && !live.stageWaitingConfirm) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 56.dp, bottom = 156.dp),
            ) {
                val cx = size.width * live.pursuitTargetX.coerceIn(0.08f, 0.92f)
                val cy = size.height * live.pursuitTargetY.coerceIn(0.08f, 0.92f)
                drawCircle(color = LabColors.rightEye.copy(alpha = 0.25f), radius = with(density) { 18.dp.toPx() }, center = Offset(cx, cy))
                drawCircle(color = LabColors.rightEye, radius = with(density) { 8.dp.toPx() }, center = Offset(cx, cy))
                drawCircle(color = LabColors.inkPrimary, radius = with(density) { 2.5.dp.toPx() }, center = Offset(cx, cy))
            }
        }

        // 准备与测量共享上面的光源和固视点。小屏只滚动说明，不移动灯位和开始按钮。
        val reserved = when {
            !showLight -> 0.dp
            fixed || live.stage == LabStage.COVER_TEST -> dotDiameterDp + (40 * 6.3 + 12).dp
            else -> dotDiameterDp + 20.dp
        }
        if (!fullScreenActive) Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .then(
                    if (fullScreenStage) Modifier.fillMaxHeight(0.5f).safeDrawingPadding()
                        .padding(horizontal = 16.dp, vertical = 24.dp)
                        .wrapContentHeight(Alignment.Top)
                        .background(LabColors.surface, LabShapes.card)
                    else Modifier.padding(top = reserved, bottom = if (live.stageWaitingConfirm) 122.dp else 140.dp),
                )
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (analyzing) {
                CircularProgressIndicator(color = LabColors.accent)
                Text(if (fullScreen) "正在保存全屏编码记录" else "正在核对双眼映光",
                    style = LabType.body, color = LabColors.inkSecondary)
            } else if (live.recoveringDistance) {
                Text(live.stageBriefingBody, style = LabType.title, color = LabColors.inkPrimary)
            } else if (live.stageWaitingConfirm) {
                val instruction = when {
                    bench -> "单灯测试 · 8 秒"
                    fullScreen -> "台架对准中央蓝点"
                    live.stage == LabStage.COVER_TEST -> "看两灯之间的小蓝点"
                    live.stage == LabStage.FAR_FIXATION -> "越过手机，看 6 米外的目标"
                    live.stage == LabStage.PURSUIT -> "跟随橙点移动"
                    isDarkControl -> "保持正视"
                    fixed -> "一直看蓝色小点"
                    else -> "看白灯中央的小蓝点"
                }
                Text(instruction, style = LabType.title)
                val detail = when {
                    bench -> "确认手机已固定，再开始记录。"
                    live.retryAvailable -> "还能再试一次 · ${live.stageBriefingBody}"
                    fullScreen -> "倒计时 5 秒后，背景明暗交替 8 秒。请勿直视。"
                    live.stage == LabStage.COVER_TEST -> "先睁开双眼，听到口令再遮眼。"
                    fixed && fixedDual == true -> "白灯上下交替，视线留在中间。可以正常眨眼。"
                    live.stage == LabStage.NEAR_FIXATION && !isDarkControl -> "灯闪时继续看这个点，可以正常眨眼。"
                    else -> live.stageBriefingBody
                }
                Text(detail, style = LabType.body,
                    color = if (live.retryAvailable) LabColors.caution else LabColors.inkSecondary)
                if (!bench) {
                    val guide = live.alignmentGuide
                    val ready = if (fullScreen) guide?.ready == true else live.readyForCapture
                    Text(if (fullScreen) guide?.hint ?: "等待相机画面" else live.readinessMessage, style = LabType.section,
                        color = if (ready) LabColors.verified else LabColors.caution)
                    Text(if (fullScreen) guide?.reading ?: "— cm" else if (live.distanceCm > 0f) String.format("%.1f cm / 目标 %.0f cm", live.distanceCm, live.targetDistanceCm)
                        else "目标距离 ${live.targetDistanceCm.toInt()} cm", style = LabType.metricMono)
                    if (live.autoStartArmed) Box(Modifier.fillMaxWidth().height(6.dp).background(LabColors.surfaceElevated, LabShapes.pill)) {
                        Box(Modifier.fillMaxWidth(live.readyHoldProgress.coerceIn(0f, 1f)).height(6.dp)
                            .background(LabColors.verified, LabShapes.pill))
                    }
                }
            } else if (live.stage == LabStage.COVER_TEST) {
                Text(live.coverInstruction, style = LabType.title, color = if (live.coverHolding) LabColors.verified else LabColors.inkPrimary)
                Text("遮盖动作 ${minOf(live.coverStepTotal, live.coverStepIndex + 1)}/${live.coverStepTotal} · 上下灯", style = LabType.microMono)
                if (!config.codingScheme.usesTemporalCode) OutlinedButton(
                    onClick = onManualCover,
                    shape = LabShapes.pill,
                    border = androidx.compose.foundation.BorderStroke(1.dp, LabColors.hairlineStrong),
                ) { Text("手动确认本步遮盖", style = LabType.caption, color = LabColors.inkSecondary) }
            }
        }

        // 底部极简实验室遥测与控制条。全屏编码期间不覆盖刺激画布。
        if (!fullScreenActive) Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .then(if (fullScreenStage) Modifier.safeDrawingPadding() else Modifier)
                .fillMaxWidth()
                .background(LabColors.surface.copy(alpha = 0.88f))
                .border(1.dp, LabColors.hairline)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (live.stageWaitingConfirm && !analyzing) {
                Button(
                    onClick = onConfirmStage,
                    enabled = !fullScreen || (live.alignmentGuide?.ready == true && live.countdownSec == 0),
                    shape = LabShapes.control,
                    colors = ButtonDefaults.buttonColors(containerColor = LabColors.accent, contentColor = LabColors.onAccent),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(when {
                        live.countdownSec > 0 -> "倒计时 ${live.countdownSec} 秒"
                        bench -> "开始单灯测试"
                        live.autoStartArmed -> "立即开始"
                        live.retryAvailable -> "再试一次"
                        fullScreen -> "开始全屏编码 · 8 秒"
                        else -> "开始"
                    }, style = LabType.section)
                }
            } else if (!analyzing) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (bench) "台架单灯测试" else "${live.stageIndex}/${live.totalStages} ${live.stage.title}",
                        style = LabType.section,
                    )
                    Text(
                        text = if (bench) config.codingScheme.label else live.warning ?: live.prompt,
                        style = LabType.caption,
                        color = if (!bench && live.warning != null) LabColors.caution else LabColors.inkSecondary,
                    )
                }
                if (live.remainingSec > 0) {
                    Text("${live.remainingSec}s", style = LabType.metricHero, color = LabColors.accent)
                }
            }

            // 细进度轨道
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(LabColors.surfaceElevated, LabShapes.pill),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(live.stageProgress.coerceIn(0f, 1f))
                        .height(4.dp)
                        .background(LabColors.accent, LabShapes.pill),
                )
            }

            }
            if (!analyzing) Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (live.stageWaitingConfirm && live.countdownSec == 0) {
                    androidx.compose.material3.TextButton(onClick = {
                        feedback.speak(if (bench) "台架就绪，请确认后开始" else live.stageBriefingBody)
                    }) { Text("重播", style = LabType.caption, color = LabColors.inkSecondary) }
                } else if (bench) {
                    Text(String.format("%.0f fps · %d 帧", live.fps, live.capturedFrames), style = LabType.microMono)
                }
                Spacer(Modifier.weight(1f))
                if (live.stage == LabStage.COVER_TEST || live.stage == LabStage.FAR_FIXATION) {
                    androidx.compose.material3.TextButton(onClick = onSkipStage) {
                        Text(if (live.stage == LabStage.COVER_TEST) "跳过遮盖" else "跳过看远",
                            style = LabType.caption, color = LabColors.inkSecondary)
                    }
                }
                val idle = live.stageWaitingConfirm && live.capturedFrames == 0
                androidx.compose.material3.TextButton(onClick = if (idle) onCancel else onFinishEarly) {
                    Text(if (idle) "退出" else "结束并保存", style = LabType.caption, color = LabColors.inkSecondary)
                }
            }
        }
    }
}

@Composable
private fun HistoryScreen(
    entries: List<LabSessionEntry>,
    onBack: () -> Unit,
    onOpen: (LabSessionEntry) -> Unit,
    onDelete: (LabSessionEntry) -> Unit,
) {
    BackHandler(onBack = onBack)
    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    var pendingDelete by remember { mutableStateOf<LabSessionEntry?>(null) }
    pendingDelete?.let { entry ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除本机记录？") },
            text = { Text(entry.report.config.subjectId + " · " + dateFmt.format(Date(entry.savedAtMs))) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    pendingDelete = null
                    onDelete(entry)
                }) { Text("删除", color = LabColors.danger) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LabColors.canvas)
            .safeDrawingPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "返回首页" }) {
                LabVectorIcon(LabGlyph.BACK, tint = LabColors.inkPrimary, size = 20.dp)
            }
            Text("科研实验记录 (${entries.size})", style = LabType.title)
        }
        HorizontalDivider(color = LabColors.hairline)

        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无科研采集记录", style = LabType.body, color = LabColors.inkTertiary)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(entries, key = { it.sessionId }) { entry ->
                    val r = entry.report
                    val fullScreen = r.config.stimulusLayout == LabStimulusLayout.FULL_SCREEN_CODED
                    val bench = r.config.glassesState == "台架"
                    val completed = r.sessionStatus == com.zkyjss.eyeproject.strabismuslab.LabSessionStatus.COMPLETED
                    val gradeColor = when {
                        !completed -> LabColors.caution
                        bench -> LabColors.accent
                        r.guidedReport -> if (r.captureComplete) LabColors.verified else LabColors.caution
                        else -> riskColor(r.riskGrade)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(LabShapes.card)
                            .background(LabColors.surface)
                            .border(1.dp, LabColors.hairline, LabShapes.card)
                            .clickable { onOpen(entry) }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(r.config.subjectId, style = LabType.section)
                                Text(
                                    when {
                                        bench -> "台架 · " + r.sessionStatus.label
                                        !completed -> r.sessionStatus.label
                                        else -> r.captureLabel
                                    },
                                    style = LabType.microMono,
                                    color = gradeColor,
                                    modifier = Modifier
                                        .background(gradeColor.copy(alpha = 0.16f), LabShapes.pill)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = if (fullScreen) "${dateFmt.format(Date(entry.savedAtMs))} · 全屏编码 · ${r.config.glassesState}"
                                    else "${dateFmt.format(Date(entry.savedAtMs))} · ${r.config.codingScheme.label} · ${(r.config.searchRadiusFraction * 100).toInt()}%R",
                                style = LabType.caption,
                            )
                            Text(
                                text = if (fullScreen) "有效 ${r.validFrames}/${r.totalFrames} 帧 · 显示回调 ${r.displayEvents.size} 次"
                                    else if (r.fixedPlan != null) r.fixedReview?.detail ?: "保留未录满记录"
                                    else if (bench || !completed) "相机 " + r.frames.size + " 帧 · 显示 " + r.displayEvents.size + " 次"
                                    else "看近 HDE ${r.nearMetrics?.hde3dPrism?.let { String.format("%.1fΔ", it) } ?: "—"} · " +
                                    "光码 L:${if (r.nearLeftCode?.codeVerified == true) "✓" else "×"} R:${if (r.nearRightCode?.codeVerified == true) "✓" else "×"} · ${r.validFrames}/${r.totalFrames} 帧",
                                style = LabType.microMono,
                                color = LabColors.inkSecondary,
                            )
                        }
                        IconButton(
                            onClick = { pendingDelete = entry },
                            modifier = Modifier.semantics { contentDescription = "删除本机记录" },
                        ) {
                            LabVectorIcon(LabGlyph.DELETE, tint = LabColors.inkTertiary, size = 18.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LabCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LabColors.surface, LabShapes.card)
            .border(1.dp, LabColors.hairline, LabShapes.card)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = LabType.section)
        content()
    }
}

@Composable
private fun SelectPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) LabColors.accentSoft else LabColors.surfaceElevated
    val border = if (selected) LabColors.accent else LabColors.hairline
    val ink = if (selected) LabColors.accent else LabColors.inkSecondary
    Box(
        modifier = Modifier
            .clip(LabShapes.pill)
            .background(bg)
            .border(1.dp, border, LabShapes.pill)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = LabType.caption, color = ink)
    }
}

@Composable
private fun HudBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(LabColors.canvas.copy(alpha = 0.78f), LabShapes.pill)
            .border(1.dp, color.copy(alpha = 0.5f), LabShapes.pill)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, style = LabType.microMono, color = color)
    }
}

@Composable
private fun MiniTelemetry(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(LabColors.surfaceElevated, LabShapes.control)
            .border(1.dp, LabColors.hairline, LabShapes.control)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = LabType.microMono, color = LabColors.inkTertiary)
        Text(value, style = LabType.metricMono)
    }
}

internal fun riskColor(grade: LabRiskGrade): Color = when (grade) {
    LabRiskGrade.NORMAL -> LabColors.verified
    LabRiskGrade.SUSPECT -> LabColors.caution
    LabRiskGrade.HIGH_RISK -> LabColors.danger
    LabRiskGrade.INCONCLUSIVE -> LabColors.inkSecondary
}
