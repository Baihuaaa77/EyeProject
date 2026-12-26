package com.zkyjss.strabismusclinical

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.zkyjss.eyeproject.core.camera.CameraController
import com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.strabismuslab.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class Screen { DESK, GUIDE, RUN, SAVING, STORED }
internal data class ClinicalUiState(
    val visit: Visit,
    val screen: Screen = Screen.DESK,
    val guide: ClinicalGuide = ClinicalS1.guidance(LabLiveState()),
    val pressedMs: Long = -1L,
    val message: String = "",
    val exporting: Boolean = false,
) {
    val active get() = screen == Screen.GUIDE || screen == Screen.RUN
}

internal class ClinicalViewModel(app: Application) : AndroidViewModel(app) {
    private val files = ClinicalFiles(app)
    private val controller = CameraController(app)
    private val lens = CameraIntrinsicsProvider(app)
    private val serial = Executors.newSingleThreadExecutor()
    private val generation = AtomicLong()
    private val mutable = MutableStateFlow(files.visit().let {
        ClinicalUiState(it, if (it.completed > 0) Screen.STORED else Screen.DESK)
    })
    val ui = mutable.asStateFlow()
    private var active: ClinicalRun? = null
    private var archive: ClinicalArchive? = null
    @Volatile private var lastArrival = 0L
    private var cachedGeometry: CameraIntrinsicsProvider.Geometry? = null

    fun correction(value: Boolean) {
        mutable.update { if (it.screen == Screen.DESK && !it.visit.attempted)
            it.copy(visit = it.visit.copy(glasses = value), message = "") else it }
    }

    fun next() {
        val now = mutable.value
        if (now.active || now.exporting || now.screen == Screen.SAVING || !now.visit.attempted) return
        runCatching { files.advance() }.onSuccess { mutable.value = ClinicalUiState(it) }
            .onFailure { notify("无法更新编号，请先导出数据") }
    }

    fun notify(message: String) = mutable.update { it.copy(message = message) }

    fun prepare() {
        val state = mutable.value
        if (state.active || state.exporting || state.screen == Screen.SAVING) return
        val visit = state.visit
        val glasses = visit.glasses ?: return
        if (visit.completed >= 2) return
        if (!files.enoughSpace()) return notify("空间不足，请先导出并腾出空间")
        val token = generation.incrementAndGet()
        lastArrival = SystemClock.elapsedRealtime()
        serial.execute {
            if (token != generation.get()) return@execute
            active = ClinicalRun(visit.subject, glasses, visit.completed + 1, "Android",
                if (ClinicalInput.test) "SYNTHETIC" else "${Build.MANUFACTURER} ${Build.MODEL}",
                BuildConfig.VERSION_NAME, BuildConfig.REVISION, 0.0, SystemClock.elapsedRealtime())
        }
        mutable.value = ClinicalUiState(visit, Screen.GUIDE)
    }

    fun attach(owner: LifecycleOwner) {
        val id = generation.get()
        val receive: (FaceLandmarkFrame, Bitmap, Long, Double?, Boolean, Int) -> Unit =
            { frame, image, sensor, exposure, locked, skipped ->
                if (!serial.isShutdown && id == generation.get() && mutable.value.active) {
                    lastArrival = SystemClock.elapsedRealtime()
                    // 仅分析线程等待原图借用结束。屏幕绘制、语音与编码均不在这个线程上。
                    serial.submit {
                        if (id == generation.get()) runCatching {
                            consume(frame, image, sensor, exposure, locked, skipped)
                        }.onFailure { stopOnWorker("FRAME_ERROR") }
                    }.get()
                }
            }
        if (ClinicalInput.attach(receive)) return
        controller.start(owner, onFrame = {}, onError = {
            if (id == generation.get()) interrupt("CAMERA_ERROR")
        }, opticalPrecision = true, screenGlintSearchRadius = .8f, onOpticalFrame = receive)
    }

    fun detach() {
        ClinicalInput.detach()
        controller.stop()
    }

    fun lockExposure() = controller.setExposureLocked(true)

    private fun consume(frame: FaceLandmarkFrame, image: Bitmap, sensor: Long, exposure: Double?, locked: Boolean, skipped: Int) {
        val run = active ?: return
        val width = frame.sourceWidth
        val height = frame.sourceHeight
        val geometry = cachedGeometry?.takeIf { it.imageWidth == width && it.imageHeight == height }
            ?: lens.geometry(width, height).also { cachedGeometry = it }
        val f = if (ClinicalInput.test) 1000.0 else geometry?.focalLengthPx?.toDouble() ?: 0.0
        val matrix = LabCameraIntrinsics(f, f, width * .5, height * .5, 0.0, 47.0)
        val now = frame.analysisElapsedRealtimeMs ?: SystemClock.elapsedRealtime()
        val meta = LabFrameCaptureMeta(
            exposureSec = exposure, exposureSource = if (exposure != null) "CAMERA2_CAPTURE_RESULT" else "FPS_APPROX",
            sourceTimestampMs = sensor,
            intrinsicsSource = if (ClinicalInput.test) "TEST" else if (f > 0) "CAMERA2_LENS_APPROX" else "UNAVAILABLE",
            mirrored = false, cropNote = "CameraX_RGBA_8888_${width}x$height",
            exposureLocked = locked, droppedSincePrev = skipped,
        )
        archive?.prepare(width, height)
        val patch = run.frame(frame, matrix, now, meta)
        if (run.pressedMs < 0) mutable.update { it.copy(guide = run.guide) }
        if (patch != null) archive?.append(image, run.frameCount, now, patch)
        if (run.report != null) stopOnWorker("")
    }

    fun start() {
        if (mutable.value.screen != Screen.GUIDE || !mutable.value.guide.ready) return
        serial.execute {
            val run = active ?: return@execute
            if (!run.press(SystemClock.elapsedRealtime(), System.currentTimeMillis())) return@execute
            try {
                archive = files.start(run)
                mutable.update { it.copy(screen = Screen.RUN, pressedMs = run.pressedMs, message = "") }
            } catch (_: Exception) {
                stopOnWorker("STORAGE")
            }
        }
    }

    fun tick(ms: Long, brightness: Double) {
        val token = generation.get()
        val state = mutable.value
        if (!state.active || serial.isShutdown) return
        if (ms - lastArrival > 8000 || (state.screen == Screen.RUN && ms - state.pressedMs > ClinicalS1.END_MS + 2200)) {
            interrupt("CAMERA_TIMEOUT")
        } else if (state.screen == Screen.RUN && ms - state.pressedMs < ClinicalS1.END_MS) {
            serial.execute { if (token == generation.get()) active?.display(ms, brightness) }
        } else if (state.screen == Screen.GUIDE && ms - lastArrival > 650 && state.guide.position >= 0) {
            mutable.update { it.copy(guide = ClinicalS1.guidance(LabLiveState())) }
        }
    }

    fun interrupt(reason: String) {
        if (!mutable.value.active || serial.isShutdown) return
        val token = generation.get()
        serial.execute { if (generation.get() == token) stopOnWorker(reason) }
    }

    private fun stopOnWorker(reason: String) {
        val run = active ?: return
        generation.incrementAndGet()
        active = null
        val saved = archive
        archive = null
        val problem = when (reason) {
            "CAMERA_ERROR", "CAMERA_TIMEOUT", "FRAME_ERROR" -> "相机中断，请检查后重试"
            "STORAGE" -> "存储异常，请先检查剩余空间"
            else -> ""
        }
        if (run.pressedMs < 0) {
            val visit = mutable.value.visit
            mutable.value = ClinicalUiState(visit, if (visit.completed > 0) Screen.STORED else Screen.DESK, message = problem)
            return
        }
        mutable.update { it.copy(screen = Screen.SAVING) }
        val result = runCatching {
            if (run.report == null) run.interrupt(SystemClock.elapsedRealtime(), reason)
            saved?.finish(run) == true
        }
        val visit = files.visit()
        val message = when {
            result.getOrNull() == true -> ""
            problem.isNotEmpty() -> problem
            result.isFailure -> "保存异常，请保留本机数据"
            reason.isNotEmpty() -> "已中断，保留已有记录"
            else -> "原片不完整，已保留记录"
        }
        mutable.value = ClinicalUiState(visit, if (visit.completed > 0) Screen.STORED else Screen.DESK, message = message)
    }

    fun export(uri: Uri) {
        if (mutable.value.active || mutable.value.exporting) return
        mutable.update { it.copy(exporting = true, message = "") }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching { files.export(uri) }.isSuccess
            mutable.update { it.copy(exporting = false, message = if (ok) "数据已导出" else "导出失败，本机记录仍保留") }
        }
    }

    override fun onCleared() {
        interrupt("CLOSED")
        serial.shutdown()
        super.onCleared()
    }
}
