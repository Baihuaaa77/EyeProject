package com.zkyjss.eyeproject.core.camera

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 前置摄像头分析控制器：**全项目唯一的 CameraX 绑定点**。
 *
 * 调用方只提供生命周期、预览容器（无预览时传 `null`）与业务回调，不再各自拼
 * `ProcessCameraProvider` / `Executor` / `Preview` / `ImageAnalysis` / `bindToLifecycle`。
 * 逐帧的人脸关键点经 [start] 的 `onFrame` 交给调用方，由调用方决定业务语义
 * （检测页画框、干眼页做门禁与测距），
 * 所以只收仪式、不收业务。
 *
 * **线程约束**：`onFrame` 在**分析线程**上调用，回调里只能写 `@Volatile` 字段或转投协程；
 * 不要在回调里直接更新 UI 状态（见项目「相机管线线程模式」约定）。
 * `onError` 与 `start`/`stop` 都在主线程。
 */
@Singleton
class CameraController @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    @Volatile
    private var exposureLocked: Boolean = false
    /** 仅供光学采集逐帧配对。原始时间戳用于配对，传给分析器的时间键可独立递增。 */
    data class OpticalMetadata(
        val exposureSec: Double? = null,
        val locked: Boolean = false,
        val focalMm: Float? = null,
        val crop: android.graphics.Rect? = null,
    )
    private val exposures = linkedMapOf<Long, OpticalMetadata>()
    @Volatile var opticalCameraId: String? = null
        private set

    @OptIn(ExperimentalCamera2Interop::class)
    private fun cameraId(camera: Camera) = runCatching {
        Camera2CameraInfo.from(camera.cameraInfo).cameraId
    }.getOrNull()
    @Volatile
    var latestExposureSec: Double? = null
        private set
    val isExposureLocked: Boolean
        get() = exposureLocked
    private var analyzer: FaceLandmarkerAnalyzer? = null
    private var analysisExecutor: ExecutorService? = null
    private val frameObservers = CopyOnWriteArrayList<(FaceLandmarkFrame) -> Unit>()
    private val imageObservers = CopyOnWriteArrayList<(android.graphics.Bitmap, Long) -> Unit>()
    fun addImageObserver(observer: (android.graphics.Bitmap, Long) -> Unit) { imageObservers.addIfAbsent(observer) }
    fun removeImageObserver(observer: (android.graphics.Bitmap, Long) -> Unit) { imageObservers.remove(observer) }
    private val errorObservers = CopyOnWriteArrayList<(Throwable) -> Unit>()

    /**
     * 递增代号：`ProcessCameraProvider.getInstance` 是异步的，回调回来时如果期间又
     * [start] / [stop] 过（界面快速进出就是这样），这一代就作废，直接放弃绑定，
     * 免得把相机绑到一个已经销毁的生命周期上、并漏掉一个 Executor。
     */
    @Volatile
    private var generation = 0

    @Volatile
    var isRunning: Boolean = false
        private set

    /** 异步绑定期间也为 true，避免另一个页面重复抢占相机。 */
    @Volatile
    var isRequested: Boolean = false
        private set

    fun addFrameObserver(observer: (FaceLandmarkFrame) -> Unit) { frameObservers.addIfAbsent(observer) }
    fun removeFrameObserver(observer: (FaceLandmarkFrame) -> Unit) { frameObservers.remove(observer) }
    fun addErrorObserver(observer: (Throwable) -> Unit) { errorObservers.addIfAbsent(observer) }
    fun removeErrorObserver(observer: (Throwable) -> Unit) { errorObservers.remove(observer) }

    /**
     * 启动相机，重复调用（在上一代尚未就绪时也算）只有最后一次生效。
     *
     * @param previewView 传 `null` 表示只分析帧、不展示预览；否则把画面接到该容器
     * @param onFrame 每帧人脸关键点，**在分析线程回调**
     * @param onError 启动或分析失败，在主线程回调
     * @param measureOptics 普通分辨率下是否额外计算瞳孔和角膜反光
     */
    fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView? = null,
        onFrame: (FaceLandmarkFrame) -> Unit,
        onError: (Throwable) -> Unit,
        opticalPrecision: Boolean = false,
        measureOptics: Boolean = true,
        screenGlintSearchRadius: Float = 0.60f,
        onOpticalFrame: ((FaceLandmarkFrame, android.graphics.Bitmap, Long, OpticalMetadata, Int) -> Unit)? = null,
    ): Int {
        val myGeneration = ++generation
        releaseCamera()
        isRequested = true

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener(
            {
                if (myGeneration != generation) return@addListener
                var openingExecutor: ExecutorService? = null
                var openingAnalyzer: FaceLandmarkerAnalyzer? = null
                try {
                    val provider = providerFuture.get()
                    val executor = Executors.newSingleThreadExecutor().also { openingExecutor = it }
                    val eyeAnalyzer = FaceLandmarkerAnalyzer(
                        context = context,
                        opticalPrecision = opticalPrecision,
                        measureOptics = measureOptics,
                        screenGlintSearchRadius = screenGlintSearchRadius,
                        onOpticalFrame = onOpticalFrame?.let { receive ->
                            { frame, bitmap, sensorMs, skipped ->
                                if (myGeneration == generation) {
                                    val exposure = synchronized(exposures) { exposures.remove(sensorMs) }
                                    receive(frame, bitmap, sensorMs, exposure ?: OpticalMetadata(), skipped)
                                }
                            }
                        },
                        onSourceImage = { bitmap, time -> imageObservers.forEach { observer -> runCatching { observer(bitmap,time) } } },
                        onResult = { frame ->
                            runCatching { onFrame(frame) }
                            frameObservers.forEach { observer -> runCatching { observer(frame) } }
                        },
                        onError = { throwable ->
                            onError(throwable)
                            errorObservers.forEach { observer -> runCatching { observer(throwable) } }
                        }
                    ).also { openingAnalyzer = it }
                    val emulator = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"
                    val analysisResolution = if (emulator) Size(640, 480) else if (opticalPrecision) Size(3840, 2160) else Size(1280, 720)
                    val analysisBuilder = ImageAnalysis.Builder()
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST) // 只保留最新帧，旧的没处理完直接丢弃
                        .setResolutionSelector(ResolutionSelector.Builder()
                            .setAspectRatioStrategy(if (opticalPrecision) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY else ASPECT_RATIO)
                            .setResolutionStrategy(ResolutionStrategy(analysisResolution,
                                if (opticalPrecision) ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER else ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                            .build())
                    attachExposureObserver(analysisBuilder, onOpticalFrame != null)
                    val analysis = analysisBuilder
                        .build()
                        .also { it.setAnalyzer(executor, eyeAnalyzer) }

                    provider.unbindAll()
                    val camera = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_FRONT_CAMERA,
                        *buildUseCases(previewView, analysis)
                    )

                    boundCamera = camera
                    if (onOpticalFrame != null) opticalCameraId = cameraId(camera)
                    analyzer = eyeAnalyzer
                    analysisExecutor = executor
                    cameraProvider = provider
                    isRunning = true
                    if (exposureLocked) applyExposureLock(camera, true)
                } catch (throwable: Throwable) {
                    openingAnalyzer?.close()
                    openingExecutor?.shutdown()
                    isRunning = false
                    isRequested = false
                    ContextCompat.getMainExecutor(context).execute {
                        onError(throwable)
                        errorObservers.forEach { observer -> runCatching { observer(throwable) } }
                    }
                }
            },
            ContextCompat.getMainExecutor(context)
        )
        return myGeneration
    }

    /**
     * 主动光码采集阶段锁定/恢复自动曝光（AE）与自动白平衡（AWB），防止屏幕白点亮灭触发自动测光反相调制环境光。
     */
    fun setExposureLocked(locked: Boolean) {
        exposureLocked = locked
        boundCamera?.let { applyExposureLock(it, locked) }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun attachExposureObserver(builder: ImageAnalysis.Builder, matched: Boolean) {
        runCatching {
            Camera2Interop.Extender(builder).setSessionCaptureCallback(
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult,
                    ) {
                        val ns = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                        if (ns != null && ns > 0L) {
                            latestExposureSec = ns / 1_000_000_000.0
                        }
                        // 只在临床录制时按传感器时间匹配，不用当前锁定请求冒充硬件返回值。
                        if (matched) result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { stamp ->
                            synchronized(exposures) {
                                exposures[stamp / 1_000_000L] = OpticalMetadata(
                                    ns?.takeIf { it > 0 }?.div(1_000_000_000.0),
                                    result.get(CaptureResult.CONTROL_AE_LOCK) == true,
                                    result.get(CaptureResult.LENS_FOCAL_LENGTH),
                                    result.get(CaptureResult.SCALER_CROP_REGION),
                                )
                                if (exposures.size > 32) exposures.remove(exposures.keys.first())
                            }
                        }
                    }
                },
            )
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyExposureLock(camera: Camera, locked: Boolean) {
        runCatching {
            val ctrl = Camera2CameraControl.from(camera.cameraControl)
            if (locked) {
                val opts = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                    .build()
                ctrl.addCaptureRequestOptions(opts)
            } else {
                val opts = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, false)
                    .build()
                ctrl.setCaptureRequestOptions(opts)
            }
        }
    }

    /** 仅启动该相机绑定的调用方可以停止它；后续调用方接管后旧句柄无效。 */
    fun stopIfGeneration(expectedGeneration: Int) {
        if (generation == expectedGeneration) stop()
    }

    fun stop() {
        generation++
        releaseCamera()
    }

    /**
     * 预览可缺省：只有在需要把画面显示出来时才绑定 `Preview`。预览与分析用同一宽高比 [ASPECT_RATIO]，
     * 两路画面的视野一致，关键点叠加在预览上才不会错位。
     * （曾把预览设为 16:9，而分析没指定比例、按 CameraX 默认是 4:3：预览比分析画面窄一截，关键点整体偏开。）
     */
    private fun buildUseCases(previewView: PreviewView?, analysis: ImageAnalysis): Array<UseCase> =
        buildList {
            previewView?.let { view ->
                add(
                    Preview.Builder()
                        .setResolutionSelector(ResolutionSelector.Builder()
                            .setAspectRatioStrategy(ASPECT_RATIO)
                            .build())
                        .build()
                        .also { it.setSurfaceProvider(view.surfaceProvider) }
                )
            }
            add(analysis)
        }.toTypedArray()

    private fun releaseCamera() {
        boundCamera?.let { if (exposureLocked) applyExposureLock(it, false) }
        boundCamera = null
        opticalCameraId = null
        exposureLocked = false
        latestExposureSec = null
        synchronized(exposures) { exposures.clear() }
        cameraProvider?.unbindAll()
        cameraProvider = null
        analyzer?.close()
        analyzer = null
        analysisExecutor?.shutdown()
        analysisExecutor = null
        isRunning = false
        isRequested = false
    }

    private companion object {
        /**
         * 预览与分析共用的宽高比：4:3 即传感器全幅，竖屏时左右视野最宽（近距离做老视测试时脸也放得下）；
         * 分析 1280×720 上限按此比例取最接近的尺寸（通常 1280×960）。
         */
        val ASPECT_RATIO: AspectRatioStrategy = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
    }
}
