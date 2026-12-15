package com.zkyjss.eyeproject.core.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.os.Build
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.zkyjss.eyeproject.core.model.BoundingBox
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import com.zkyjss.eyeproject.core.model.FaceMetrics
import com.zkyjss.eyeproject.core.model.Point2f
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 基于 MediaPipe FaceLandmarker（478 点）的逐帧分析器，输出眼部检测所需指标：
 * 人脸框、双眼 EAR 6 点、虹膜 5 点与虹膜直径。
 */
class FaceLandmarkerAnalyzer(
    context: Context,
    private val onResult: (FaceLandmarkFrame) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val opticalPrecision: Boolean = false,
    private val onSourceImage: ((Bitmap, Long) -> Unit)? = null,
    private val measureOptics: Boolean = true,
    private val screenGlintSearchRadius: Float = 0.60f,
) : ImageAnalysis.Analyzer {

    private val faceLandmarker: FaceLandmarker
    private val resultHandler: (FaceLandmarkerResult) -> Unit = { result ->
        runCatching { handleResult(result) }.onFailure(onError)
    }

    private var frameIndex = 0
    private var previousFrameNanos = 0L
    private var smoothedFps = 0f

    private val isEmulator = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"
    // Debug 模拟器：可改用电脑摄像头画面（见 DebugCameraFeed）
    private val hostFeed = DebugCameraFeed.supported(context)
    private var lastHostSequence = 0L
    private var lastInferenceNanos = 0L

    private val pendingFrames = LinkedHashMap<Long, PendingFrame>()
    internal val frameClock = CameraFrameClock()

    private data class PendingFrame(
        val startNanos: Long,
        val analysisElapsedRealtimeMs: Long,
        val sensorTimestampNs: Long,
        val exposureStartNs: Long?,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val fps: Float,
        val imageBrightness: Float,
        val bitmap: Bitmap,
        val inferenceBitmap: Bitmap,
    )

    init {
        DebugCameraFeed.ensureStarted(context)
        faceLandmarker = SharedFaceLandmarker.get(context)
        handlers.add(resultHandler)
    }

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        // 帧率限制，相机不断传来图片，每DETECTION_FRAME_INTERVAL张分析一次
        // 否则关闭imageProxy，然后返回
        frameIndex += 1
        if (!opticalPrecision && frameIndex % DETECTION_FRAME_INTERVAL != 0) {
            imageProxy.close()
            return
        }
        // 同一时刻只保留一次异步推理，确保光学像素与关键点属于同一帧。
        val busy = synchronized(pendingFrames) {
            val latest = pendingFrames.values.firstOrNull()
            if (latest != null && System.nanoTime() - latest.startNanos < 1_000_000_000L) true
            else { pendingFrames.clear(); false }
        }
        if (busy) {
            imageProxy.close()
            return
        }

        // 开始分析前记录时刻
        val startNanos = System.nanoTime()
        val elapsedNs = SystemClock.elapsedRealtimeNanos()

        // 模拟器在 CPU 上推理：限制最高推理频率，避免把电脑 CPU 跑满
        if (isEmulator && startNanos - lastInferenceNanos < EMULATOR_MIN_INTERVAL_NANOS) {
            imageProxy.close()
            return
        }
        // 电脑摄像头画面正在送入但还没有新帧：跳过，不对同一张画面重复推理
        val hostFrame = if (hostFeed) DebugCameraFeed.takeIfNewer(lastHostSequence) else null
        if (hostFeed && hostFrame == null && DebugCameraFeed.active()) {
            imageProxy.close()
            return
        }
        lastInferenceNanos = startNanos

        val fps = updateFps(startNanos)

        // 获取图片旋转角度。
        val rotationDegrees = imageProxy.imageInfo.rotationDegrees

        // 分析图片得到数据
        try {
            // Windows 上模拟器 webcam0 会错误地只取原视频的半幅；Debug 时改用电脑端送来的完整帧。
            val upright = hostFrame?.let { (seq, jpeg) ->
                lastHostSequence = seq
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            } ?: rotateBitmap(toArgbBitmap(imageProxy), rotationDegrees)
            val sourceWidth = upright.width
            val sourceHeight = upright.height
            // 只缩小关键点推理图；光学提取始终保留本帧原始分辨率。
            val factor = minOf(1f,1280f/maxOf(sourceWidth,sourceHeight))
            val inference = if (factor<1f) Bitmap.createScaledBitmap(upright,(sourceWidth*factor).toInt(),(sourceHeight*factor).toInt(),true) else upright
            val mpImage = BitmapImageBuilder(inference).build()

            val sensorNs = imageProxy.imageInfo.timestamp
            val timestampMs = sensorNs / 1_000_000
            synchronized(pendingFrames) {
                pendingFrames[timestampMs] = PendingFrame(
                startNanos = startNanos,
                analysisElapsedRealtimeMs = SystemClock.elapsedRealtime(),
                sensorTimestampNs = sensorNs,
                exposureStartNs = if (opticalPrecision && hostFrame == null)
                    frameClock.exposureStartNanos(sensorNs, elapsedNs, startNanos) else null,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                fps = fps,
                imageBrightness = estimateBrightness(upright),
                bitmap = upright,
                inferenceBitmap = inference,
                )
            }
            // CameraX 时间戳为纳秒，MediaPipe detectAsync 期望毫秒
            faceLandmarker.detectAsync(mpImage, timestampMs)
        } catch (throwable: Throwable) {
            synchronized(pendingFrames) { pendingFrames.clear() }
            onError(throwable)
        } finally {
            imageProxy.close()
        }
    }

    private fun handleResult(result: FaceLandmarkerResult) {
        val frame = synchronized(pendingFrames) { pendingFrames.remove(result.timestampMs()) } ?: return
        try {
            val latencyMillis = (System.nanoTime() - frame.startNanos) / 1_000_000L
            val timestampMillis = System.currentTimeMillis()
            // 只借用同一幅未镜像原图；诊断录制方必须在返回前完成有界拷贝。
            onSourceImage?.invoke(frame.bitmap, frame.analysisElapsedRealtimeMs)
            val landmarks = result.faceLandmarks().firstOrNull()
            val face = landmarks?.let { lms ->
                val matrix = result.facialTransformationMatrixes().orElse(emptyList()).firstOrNull()
                toFaceMetrics(lms, frame.sourceWidth, frame.sourceHeight, frame.bitmap, matrix)
            }
            // Camera2 时间戳为曝光开始时刻，双灯解码按曝光中心对齐。
            val exposureNs = frameClock.takeExposure(frame.sensorTimestampNs)
            onResult(
                FaceLandmarkFrame(
                    faces = listOfNotNull(face),
                    sourceWidth = frame.sourceWidth,
                    sourceHeight = frame.sourceHeight,
                    timestampMillis = timestampMillis,
                    detectionLatencyMillis = latencyMillis,
                    fps = frame.fps,
                    imageBrightness = frame.imageBrightness,
                    analysisElapsedRealtimeMs = frame.analysisElapsedRealtimeMs,
                    sourceTimestampMs = frame.exposureStartNs?.let { (it + (exposureNs ?: 0L) / 2) / 1_000_000L },
                    exposureSec = exposureNs?.div(1_000_000_000.0),
                )
            )
        } finally {
            if (frame.inferenceBitmap !== frame.bitmap) frame.inferenceBitmap.recycle()
            frame.bitmap.recycle()
        }
    }

    private fun toFaceMetrics(
        lms: List<NormalizedLandmark>,
        sourceWidth: Int,
        sourceHeight: Int,
        bitmap: Bitmap,
        matrix: FloatArray?,
    ): FaceMetrics {
        val points = FloatArray(lms.size * 3)
        lms.forEachIndexed { index, landmark ->
            points[index * 3] = landmark.x()
            points[index * 3 + 1] = landmark.y()
            points[index * 3 + 2] = landmark.z()
        }
        // 同一 478 点索引、头姿矩阵和光学算法也用于 iOS，拒判条件一起维护。
        return (if (opticalPrecision) ScreenPointOptics.face(points, matrix ?: FloatArray(0), BitmapGrayImage(bitmap), screenGlintSearchRadius)
            else LandmarkGeometry.face(points, matrix ?: FloatArray(0), BitmapGrayImage(bitmap), optics = measureOptics))
            ?: FaceMetrics(lms.boundingBox(sourceWidth, sourceHeight), null, null)
    }

    private fun List<NormalizedLandmark>.boundingBox(
        sourceWidth: Int,
        sourceHeight: Int
    ): BoundingBox {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = Float.MIN_VALUE
        var maxY = Float.MIN_VALUE
        forEach { landmark ->
            val x = landmark.x() * sourceWidth
            val y = landmark.y() * sourceHeight
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        return BoundingBox(
            left = minX.coerceAtLeast(0f),
            top = minY.coerceAtLeast(0f),
            right = maxX.coerceAtMost(sourceWidth - 1f),
            bottom = maxY.coerceAtMost(sourceHeight - 1f)
        )
    }

    private fun NormalizedLandmark.toPoint(sourceWidth: Int, sourceHeight: Int): Point2f {
        return Point2f(
            x = x().coerceIn(0f, 1f) * sourceWidth,
            y = y().coerceIn(0f, 1f) * sourceHeight
        )
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) {
            return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    private fun toArgbBitmap(imageProxy: ImageProxy): Bitmap {
        val plane = imageProxy.planes[0]
        val buffer = plane.buffer
        buffer.rewind()
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * imageProxy.width
        val bitmapWidth = imageProxy.width + rowPadding / pixelStride
        val bitmap = Bitmap.createBitmap(bitmapWidth, imageProxy.height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(buffer)
        return if (rowPadding == 0) {
            bitmap
        } else {
            Bitmap.createBitmap(bitmap, 0, 0, imageProxy.width, imageProxy.height).also {
                if (it !== bitmap) bitmap.recycle()
            }
        }
    }

    /** 稀疏采样全帧亮度；不可冒充照度 lux。 */
    private fun estimateBrightness(bitmap: Bitmap): Float {
        var total = 0f
        var count = 0
        for (row in 0 until 12) {
            val y = ((row + 0.5f) * bitmap.height / 12f).toInt().coerceIn(0, bitmap.height - 1)
            for (column in 0 until 12) {
                val x = ((column + 0.5f) * bitmap.width / 12f).toInt().coerceIn(0, bitmap.width - 1)
                val color = bitmap.getPixel(x, y)
                total += 0.2126f * Color.red(color) + 0.7152f * Color.green(color) + 0.0722f * Color.blue(color)
                count++
            }
        }
        return total / count
    }

    private fun updateFps(nowNanos: Long): Float {
        if (previousFrameNanos == 0L) {
            previousFrameNanos = nowNanos
            return smoothedFps
        }
        val frameFps = 1_000_000_000f / (nowNanos - previousFrameNanos).coerceAtLeast(1L)
        previousFrameNanos = nowNanos
        smoothedFps = if (smoothedFps == 0f) {
            frameFps
        } else {
            0.5f * smoothedFps + 0.5f * frameFps
        }
        return smoothedFps
    }

    fun close() {
        handlers.remove(resultHandler)
        synchronized(pendingFrames) { pendingFrames.clear() }
    }

    companion object {
        private const val MODEL_ASSET = "face_landmarker.task"
        private const val DETECTION_FRAME_INTERVAL = 2
        /** 模拟器推理间隔下限：约 15 帧/秒，与真机实际分析帧率（30 帧隔帧取 1）一致，保证眨眼检测不漏帧。 */
        private const val EMULATOR_MIN_INTERVAL_NANOS = 66_000_000L

        private val handlers = CopyOnWriteArrayList<(FaceLandmarkerResult) -> Unit>()

        // object为kotlin单例
        private object SharedFaceLandmarker {
            @Volatile
            private var instance: FaceLandmarker? = null

            fun get(context: Context): FaceLandmarker {
                instance?.let { return it }
                return synchronized(this) {
                    // 模拟器的 OpenGL 推理图可能在首帧报 GL_INVALID_ENUM；
                    // CPU 路径仍运行同一份模型，真机继续使用 GPU。
                    val baseOptions = BaseOptions.builder().setModelAssetPath(MODEL_ASSET)
                    if (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") {
                        baseOptions.setDelegate(Delegate.CPU)
                    } else {
                        baseOptions.setDelegate(Delegate.GPU)
                            .setDelegateOptions(BaseOptions.DelegateOptions.GpuOptions.builder().build())
                    }
                    instance ?: FaceLandmarker.createFromOptions(
                        context,
                        FaceLandmarker.FaceLandmarkerOptions.builder()
                            .setBaseOptions(baseOptions.build())
                            .setRunningMode(RunningMode.LIVE_STREAM)
                            .setNumFaces(1)
                            .setOutputFaceBlendshapes(false)
                            .setOutputFacialTransformationMatrixes(true)
                            .setResultListener { result, _ ->
                                handlers.forEach { it(result) }
                            }
                            .build()
                    ).also { instance = it }
                }
            }
        }

    }
}
