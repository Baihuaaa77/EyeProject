package com.zkyjss.strabismuslab

import android.app.Application
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.strabismuslab.LabCameraIntrinsics
import com.zkyjss.eyeproject.strabismuslab.LabCodingScheme
import com.zkyjss.eyeproject.strabismuslab.LabFrameCaptureMeta
import com.zkyjss.eyeproject.strabismuslab.LabPilot
import com.zkyjss.eyeproject.strabismuslab.LabLiveState
import com.zkyjss.eyeproject.strabismuslab.LabProtocolConfig
import com.zkyjss.eyeproject.strabismuslab.LabSessionReport
import com.zkyjss.eyeproject.strabismuslab.LabStage
import com.zkyjss.eyeproject.strabismuslab.StrabismusLabEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

enum class LabWorkspace(val title: String, val detail: String) {
    NEAR("看近采集", "固定双灯 · 33 cm · 8 秒"),
    INTERNAL("内部采集", "近距 8 秒 · 编码、常亮与暗场"),
    BENCH("台架实验", "单灯时序与曝光核验"),
    CLINICAL("临床采集", "流程试运行 · 看近与看远，遮盖可选"),
    CUSTOM("自定义协议", "光学参数与阶段设置");

    fun preset(base: LabProtocolConfig): LabProtocolConfig {
        if (this == CUSTOM) return base
        return LabProtocolConfig(
            subjectId = if (this == BENCH) "BENCH-01" else base.subjectId,
            glassesState = if (this == BENCH) "台架" else base.glassesState,
            lightingCondition = if (this == BENCH) "台架" else base.lightingCondition,
            targetDistanceCm = 33f,
            distanceToleranceCm = if (this == INTERNAL || this == NEAR) 3f else 2f,
            autoStartWhenReady = this == INTERNAL || this == NEAR,
            lightOffsetYMm = if (this == NEAR) 47.0 else 27.0,
            includeNear = true,
            includeFar = this == CLINICAL,
            includeCover = false,
            includePursuit = false,
            reactionBufferMs = if (this == BENCH) 0L else 500L,
        )
    }
}

enum class LabDestination {
    HOME,
    CONSOLE,
    CAPTURE,
    DASHBOARD,
    HISTORY,
}

data class LabAppUiState(
    val destination: LabDestination = LabDestination.HOME,
    val workspace: LabWorkspace = LabWorkspace.INTERNAL,
    val config: LabProtocolConfig = LabProtocolConfig(targetDistanceCm = 33f, includeCover = false),
    val showPreviewOverlay: Boolean = true,
    val activeReport: LabSessionReport? = null,
    val history: List<LabSessionEntry> = emptyList(),
    val analyzing: Boolean = false,
    val cameraError: String? = null,
    val statusBanner: String? = null,
    val fixedDual: Boolean = true,
    val historyReady: Boolean = false,
) {
    val pilotMask: Int get() {
        val key = config.subjectId.trim().uppercase()
        return history.fold(0) { mask, record ->
            if (record.report.config.subjectId == key) mask or record.report.pilotBit else mask
        }
    }
    val pilot get() = if (workspace == LabWorkspace.NEAR) LabPilot.next(config.subjectId, pilotMask) else null
    val invalidPilot: Boolean get() = workspace == LabWorkspace.NEAR && LabPilot.invalidId(config.subjectId)
    val pilotReady: Boolean get() = !invalidPilot && (pilot?.let { historyReady && it.ready(config.glassesState) } ?: true)
}

private data class QueuedCameraFrame(
    val frame: FaceLandmarkFrame,
    val exposureSec: Double?,
    val exposureLocked: Boolean,
)

class LabViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = LabRepository(application)
    private val fixedPatches = mutableListOf<String>()
    private val intrinsics = CameraIntrinsicsProvider(application)
    private val engine = StrabismusLabEngine(
        platformName = "Android ${Build.VERSION.RELEASE}",
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
    ).apply {
        configureAuditContext(
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            gitCommit = BuildConfig.LAB_GIT_COMMIT,
            clockDomain = "android.os.SystemClock.elapsedRealtime",
            displayClockDomain = "android.os.SystemClock.elapsedRealtime",
        )
    }

    val live: StateFlow<LabLiveState> = engine.live

    private val _ui = MutableStateFlow(LabAppUiState())
    val ui: StateFlow<LabAppUiState> = _ui.asStateFlow()

    private val frameChannel = Channel<QueuedCameraFrame>(capacity = Channel.CONFLATED)
    private val enqueuedFrames = AtomicInteger(0)
    private val consumedFrames = AtomicInteger(0)
    private var cachedFocalW = 0
    private var cachedFocalH = 0
    private var cachedIntrinsics = LabCameraIntrinsics()
    private var cachedIntrinsicsSource = "UNKNOWN"

    init {
        refreshHistory()
        viewModelScope.launch(Dispatchers.Default) {
            for (item in frameChannel) {
                val frame = item.frame
                val totalArrived = enqueuedFrames.get()
                val totalConsumed = consumedFrames.incrementAndGet()
                val droppedSincePrev = (totalArrived - totalConsumed).coerceAtLeast(0).also { dropped ->
                    if (dropped > 0) consumedFrames.addAndGet(dropped)
                }
                val camIntrinsics = resolveIntrinsics(frame.sourceWidth, frame.sourceHeight)
                val nowMs = frame.analysisElapsedRealtimeMs?.takeIf { it > 0L } ?: SystemClock.elapsedRealtime()
                val captureMeta = LabFrameCaptureMeta(
                    exposureSec = item.exposureSec,
                    exposureSource = if (item.exposureSec != null) "CAMERA2_CAPTURE_RESULT" else "FPS_APPROX",
                    sourceTimestampMs = frame.sourceElapsedRealtimeMs,
                    intrinsicsSource = cachedIntrinsicsSource,
                    mirrored = false,
                    cropNote = "CameraX_RGBA_8888_${frame.sourceWidth}x${frame.sourceHeight}",
                    exposureLocked = item.exposureLocked,
                    droppedSincePrev = droppedSincePrev,
                )
                if (_ui.value.analyzing) continue
                val completed = synchronized(engine) {
                    if (_ui.value.analyzing) return@synchronized null
                    if (engine.analysisDue(nowMs)) _ui.update { it.copy(analyzing = true) }
                    val before = engine.lastLoggedFrameIndex
                    val report = engine.onFrameWithAudit(frame, camIntrinsics, nowMs, captureMeta)
                    if (_ui.value.workspace == LabWorkspace.NEAR && engine.lastLoggedFrameIndex > before) {
                        engine.eyePatchRecord(frame)?.let { fixedPatches += it }
                    }
                    if (report != null || _ui.value.analyzing) _ui.update { it.copy(analyzing = report != null) }
                    report
                }
                if (completed != null) {
                    handleCompleted(completed)
                }
            }
        }
    }

    fun onCameraFrame(frame: FaceLandmarkFrame, exposureSec: Double? = null, exposureLocked: Boolean = false) {
        enqueuedFrames.incrementAndGet()
        frameChannel.trySend(QueuedCameraFrame(frame, exposureSec, exposureLocked))
    }

    fun onCameraError(message: String) {
        _ui.update { it.copy(cameraError = message) }
    }

    fun clearCameraError() {
        _ui.update { it.copy(cameraError = null) }
    }

    fun updateConfig(transform: (LabProtocolConfig) -> LabProtocolConfig) {
        _ui.update { cur ->
            val updated = transform(cur.config)
            synchronized(engine) { engine.updatePreviewConfig(updated) }
            cur.copy(config = updated)
        }
    }

    fun setCodingScheme(scheme: LabCodingScheme) = updateConfig { it.copy(codingScheme = scheme) }
    fun setSearchRadius(radius: Float) = updateConfig { it.copy(searchRadiusFraction = radius.coerceIn(0.55f, 0.95f)) }
    fun setChipDurationMs(ms: Long) = updateConfig { it.copy(chipDurationMs = ms.coerceIn(125L, 500L)) }
    fun setPreviewOverlay(enabled: Boolean) { _ui.update { it.copy(showPreviewOverlay = enabled) } }
    fun setFixedDual(dual: Boolean) { _ui.update { it.copy(fixedDual = dual) } }

    private val configs = mutableMapOf<LabWorkspace, LabProtocolConfig>()

    fun openWorkspace(workspace: LabWorkspace) {
        val cfg = configs[workspace] ?: workspace.preset(LabProtocolConfig(targetDistanceCm = 33f, includeCover = false))
        synchronized(engine) { engine.updatePreviewConfig(cfg) }
        _ui.update {
            it.copy(destination = LabDestination.CONSOLE, config = cfg, workspace = workspace,
                cameraError = null, statusBanner = null)
        }
    }

    fun backHome() {
        val state = _ui.value
        if (state.destination == LabDestination.CONSOLE) configs[state.workspace] = state.config
        synchronized(engine) { engine.resetToIdle() }
        _ui.update { it.copy(destination = LabDestination.HOME, statusBanner = null) }
    }

    private var benchEndMs: Long? = null

    fun startCapture() {
        benchEndMs = null
        val ui = _ui.value
        if (!ui.pilotReady || ui.config.subjectId.isBlank()) return
        val cfg = if (ui.pilot != null) ui.config.copy(includeCover = false) else ui.config
        if (cfg.activeStages.isEmpty()) {
            _ui.update { it.copy(statusBanner = "请至少启用一个测试阶段") }
            return
        }
        configs[_ui.value.workspace] = cfg
        synchronized(engine) {
            fixedPatches.clear()
            if (ui.workspace == LabWorkspace.NEAR) {
                engine.startFixedNearSession(cfg, SystemClock.elapsedRealtime(), ui.fixedDual, ui.pilotMask)
            } else if (ui.workspace == LabWorkspace.BENCH) {
                engine.startSession(cfg, SystemClock.elapsedRealtime())
            } else {
                engine.startResearchSession(cfg, SystemClock.elapsedRealtime())
            }
        }
        _ui.update { it.copy(destination = LabDestination.CAPTURE, statusBanner = null, activeReport = null, config = cfg) }
    }

    fun onDisplayFrameTick(screenBrightness: Double): Triple<Float, Double, Boolean> {
        if (_ui.value.analyzing) return Triple(0f, -1.0, false)
        return synchronized(engine) {
            val now = SystemClock.elapsedRealtime()
            val state = live.value
            if (_ui.value.analyzing || state.stage == LabStage.COMPLETED || state.stage == LabStage.IDLE ||
                (benchEndMs?.let { now >= it } == true)) Triple(0f, -1.0, false) else {
                val (brightness, code) = engine.recordDisplayTick(now, screenBrightness)
                Triple(brightness, code, engine.activeFixedSlot == 2)
            }
        }
    }

    fun confirmStageReady() {
        val now = SystemClock.elapsedRealtime()
        val current = ui.value
        if (current.workspace == LabWorkspace.BENCH && live.value.stageWaitingConfirm) {
            benchEndMs = now + current.config.nearDurationSec * 1_000L + current.config.reactionBufferMs
        }
        synchronized(engine) { if (!_ui.value.analyzing) engine.confirmStageReady(now) }
    }

    fun confirmFarReady() = confirmStageReady()

    fun manualAdvanceCover() {
        synchronized(engine) { if (!_ui.value.analyzing) engine.manualAdvanceCover(SystemClock.elapsedRealtime()) }
        if (live.value.stage == LabStage.COMPLETED) {
            finishEarlyAndAnalyze()
        }
    }

    fun skipStage() {
        synchronized(engine) { if (!_ui.value.analyzing) engine.skipCurrentStage(SystemClock.elapsedRealtime()) }
        if (live.value.stage == LabStage.COMPLETED) {
            finishEarlyAndAnalyze()
        }
    }

    fun finishEarlyAndAnalyze() {
        synchronized(engine) {
            if (_ui.value.analyzing) return
            _ui.update { it.copy(analyzing = true) }
        }
        viewModelScope.launch(Dispatchers.Default) {
            val report = synchronized(engine) { engine.stopAndBuildReport(SystemClock.elapsedRealtime()) }
            handleCompleted(report)
        }
    }

    fun cancelCapture() {
        val nowMs = SystemClock.elapsedRealtime()
        val cancelled = synchronized(engine) {
            if (_ui.value.analyzing) return
            engine.cancelAndBuildReport(nowMs, "USER_CANCELLED")
        }
        val patches = synchronized(engine) { fixedPatches.toList().also { fixedPatches.clear() } }
        _ui.update { it.copy(destination = LabDestination.CONSOLE, analyzing = false, historyReady = cancelled == null) }
        if (cancelled != null) {
            viewModelScope.launch(Dispatchers.IO) {
                repository.save(cancelled, patches)
                val entries = repository.listAll()
                _ui.update { it.copy(history = entries, historyReady = true) }
            }
        }
    }

    fun openHistory() {
        refreshHistory()
        _ui.update { it.copy(destination = LabDestination.HISTORY) }
    }

    fun openReport(report: LabSessionReport) {
        _ui.update { it.copy(activeReport = report, destination = LabDestination.DASHBOARD) }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.delete(sessionId)
            refreshHistory()
        }
    }

    fun backToConsole() {
        synchronized(engine) { engine.resetToIdle() }
        _ui.update { it.copy(destination = LabDestination.CONSOLE) }
    }

    fun buildExportIntent(report: LabSessionReport, format: LabExportFormat) =
        repository.shareExport(report, format)

    private suspend fun handleCompleted(report: LabSessionReport) {
        val patches = synchronized(engine) { fixedPatches.toList().also { fixedPatches.clear() } }
        withContext(Dispatchers.IO) { repository.save(report, patches) }
        val entries = withContext(Dispatchers.IO) { repository.listAll() }
        _ui.update {
            it.copy(
                activeReport = report,
                history = entries,
                historyReady = true,
                destination = LabDestination.DASHBOARD,
                analyzing = false,
            )
        }
    }

    private fun refreshHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            val entries = repository.listAll()
            _ui.update { it.copy(history = entries, historyReady = true) }
        }
    }

    private fun resolveIntrinsics(width: Int, height: Int): LabCameraIntrinsics {
        if (width <= 0 || height <= 0) return cachedIntrinsics
        if (width != cachedFocalW || height != cachedFocalH || !cachedIntrinsics.isValid) {
            cachedFocalW = width
            cachedFocalH = height
            val g = intrinsics.geometry(width, height)
            cachedIntrinsics = if (g != null) {
                cachedIntrinsicsSource = if (g.cameraId == "host") "HOST_CAMERA_HFOV_APPROX" else "CAMERA2_LENS_APPROX"
                LabCameraIntrinsics(
                    fx = g.focalLengthPx.toDouble(),
                    fy = g.focalLengthPx.toDouble(),
                    cx = g.principalX.toDouble(),
                    cy = g.principalY.toDouble(),
                    lightOffsetXMm = _ui.value.config.lightOffsetXMm,
                    lightOffsetYMm = _ui.value.config.lightOffsetYMm,
                )
            } else {
                cachedIntrinsicsSource = "UNAVAILABLE"
                LabCameraIntrinsics()
            }
        }
        return cachedIntrinsics
    }
}
