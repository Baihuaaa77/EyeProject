package com.zkyjss.eyeproject.feature.services

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.zkyjss.eyeproject.core.camera.CameraController
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.theme.testReady
import com.zkyjss.eyeproject.core.ui.component.EyeButton
import com.zkyjss.eyeproject.core.ui.component.EyeButtonRole
import com.zkyjss.eyeproject.core.ui.component.EyeText
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

internal const val ALIGNMENT_PREVIEW_ASPECT = 7f / 6f
// 轮廓以 40 cm 的正面取景为基准。眼位准备时放大头部，并等比加高取景框。
private const val EYE_POSITION_SCALE = 40f / StrabismusProtocol.DISTANCE_CM
internal const val EYE_POSITION_PREVIEW_ASPECT = ALIGNMENT_PREVIEW_ASPECT / EYE_POSITION_SCALE
private val previewMaxWidth = 420.dp

/** 短屏先收紧上方插图，保留头肩画面与测距提示。 */
@Composable
internal fun alignmentArtworkHeight(reserved: Dp, minimum: Dp, aspect: Float = ALIGNMENT_PREVIEW_ASPECT): Dp {
    val area = LocalTestViewport.current ?: return Dp.Infinity
    val previewHeight = minOf(area.width, previewMaxWidth) / aspect
    return (area.height - previewHeight - reserved).coerceAtLeast(minimum)
}

/** 只镜像已经转正的相机预览，不改变分析帧、眼别或测距。未收到画面时留空，由页面处理权限和重试。 */
@Composable
internal fun HeadAlignmentGuide(
    faceDetected: Boolean,
    faceCenterX: Float?,
    faceCenterY: Float?,
    yawDeg: Float?,
    pitchDeg: Float?,
    rollDeg: Float?,
    distance: DistanceStatus?,
    modifier: Modifier = Modifier,
    cameraController: CameraController? = null,
    onRetryPreview: ((LifecycleOwner) -> Unit)? = null,
    monocularEye: VisionEye? = null,
    coverReady: Boolean = true,
    yawLimit: Float = 20f,
    pitchLimit: Float = 20f,
    eyePositionReady: Boolean? = null,
    referenceWidth: Float = 0.5f,
    distanceReady: Boolean = distance?.zone == DistanceZone.OK,
    compact: Boolean = false,
) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current

    val centered = faceDetected && faceCenterX != null && faceCenterY != null &&
        abs(faceCenterX - 0.5f) <= 0.24f && abs(faceCenterY - 0.5f) <= 0.24f
    val poseOk = abs(yawDeg ?: 0f) <= yawLimit && abs(pitchDeg ?: 0f) <= pitchLimit && abs(rollDeg ?: 0f) <= 18f
    val frame by alignmentPreview(cameraController)
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    var reconnecting by remember(cameraController) { mutableStateOf(false) }
    var needsRetry by remember(cameraController) { mutableStateOf(false) }
    if (onRetryPreview != null) {
        LaunchedEffect(owner, cameraController, frame == null) {
            reconnecting = false
            needsRetry = false
            if (frame != null) return@LaunchedEffect
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(2_500)
                if (context.checkSelfPermission(android.Manifest.permission.CAMERA) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    reconnecting = true
                    onRetryPreview(owner)
                    delay(3_000)
                    reconnecting = false
                    needsRetry = true
                }
            }
        }
    }
    val targetCm = distance?.targetCm ?: PresbyopiaProtocol.NEAR_DISTANCE_CM
    val eyePosition = eyePositionReady != null
    val scale = DistanceGuide.outlineScale(if (eyePosition) StrabismusProtocol.DISTANCE_CM else targetCm, referenceWidth)
    val aspect = ALIGNMENT_PREVIEW_ASPECT / scale
    val aligned = frame != null && centered && poseOk && coverReady && distanceReady && eyePositionReady != false
    val outlineColor by animateColorAsState(
        targetValue = if (aligned) colors.testReady else colors.white,
        animationSpec = tween(EyeMotion.SHORT),
        label = "对准轮廓色",
    )

    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        distance?.let { DistanceBanner(it, compact = true) }
        // 远距离优先用足可用宽度，画面与轮廓一起缩放，紧凑模式只限制取景高度。
        val maxWidth = if (compact) minOf(previewMaxWidth, 210.dp * aspect) else previewMaxWidth
        Column(
            Modifier.widthIn(max = maxWidth).fillMaxWidth().clip(EyeShapes.large).background(colors.cameraSurface),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(aspect).clipToBounds()) {
                frame?.let { image ->
                    Image(
                        bitmap = image,
                        contentDescription = if (monocularEye == null) "前置相机实时预览" else "${monocularEye.label}测试，前置相机实时预览",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = -1f },
                    )
                }

                Box(Modifier.fillMaxSize().drawWithCache {
                    val outline = headAndShoulders(size, eyePosition, targetCm, referenceWidth)
                    val outside = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, size))
                        addPath(outline)
                    }
                    val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                    val edge = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash)
                    val line = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash)
                    onDrawBehind {
                        // 只压暗轮廓外侧。双层圆头虚线在亮墙与深色衣物前都可辨认。
                        drawPath(outside, colors.cameraSurface.copy(alpha = 0.34f))
                        drawPath(outline, colors.cameraSurface.copy(alpha = 0.74f), style = edge)
                        drawPath(outline, outlineColor, style = line)
                    }
                })
            }
            // 提示独占一行，不参与取景裁切，放大字号也不会盖住肩线。
            EyeText(
                text = when {
                    aligned -> "已对准"
                    reconnecting -> "正在恢复前摄画面"
                    needsRetry -> "前摄画面中断"
                    else -> "请正对手机"
                },
                style = typography.body,
                color = colors.white,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        if (needsRetry && onRetryPreview != null) {
            EyeButton("重新连接前摄", EyeButtonRole.SECONDARY, { onRetryPreview(owner) })
        }
    }
}

/** 前摄按宽度铺满并居中裁切。以 40 cm 取景为参考，头部约占画面宽度的一半，眼睛略高于中线。 */
internal fun headAndShoulders(size: Size, eyePosition: Boolean = false, targetCm: Float = 40f, referenceWidth: Float = 0.5f): Path = Path().apply {
    val w = size.width
    val h = size.height
    val cx = w / 2f
    // 肩线随头宽收窄，近距离保持原有取景，远距离从画面底部自然截断。
    val scale = DistanceGuide.outlineScale(if (eyePosition) StrabismusProtocol.DISTANCE_CM else targetCm, referenceWidth)
    fun x(offset: Float) = cx + offset * scale * w
    fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) =
        cubicTo(x(x1), y1 * h, x(x2), y2 * h, x(x3), y3 * h)

    val shoulderScale = minOf(scale, 1f)
    val shoulder = 0.54f * shoulderScale * w
    val bend = 0.46f * shoulderScale * w
    val endY = if (scale < 1f) 1.04f * h else 0.90f * h
    moveTo(cx - shoulder, 1.04f * h)
    lineTo(cx - shoulder, endY)
    cubicTo(cx - bend, 0.82f * h, x(-0.26f), 0.81f * h, x(-0.175f), 0.735f * h)
    curve(-0.16f, 0.725f, -0.16f, 0.70f, -0.16f, 0.68f)
    curve(-0.205f, 0.64f, -0.22f, 0.58f, -0.225f, 0.535f)
    curve(-0.25f, 0.515f, -0.26f, 0.44f, -0.255f, 0.39f)
    curve(-0.28f, 0.14f, -0.235f, 0.035f, 0f, 0.035f)
    curve(0.235f, 0.035f, 0.28f, 0.14f, 0.255f, 0.39f)
    curve(0.26f, 0.44f, 0.25f, 0.515f, 0.225f, 0.535f)
    curve(0.22f, 0.58f, 0.205f, 0.64f, 0.16f, 0.68f)
    curve(0.16f, 0.70f, 0.16f, 0.725f, 0.175f, 0.735f)
    cubicTo(x(0.26f), 0.81f * h, cx + bend, 0.82f * h, cx + shoulder, endY)
    lineTo(cx + shoulder, 1.04f * h)
    close()
}

/** 订阅同一前置相机的分析帧。只保留最新一帧，离开前台、相机报错或停帧时清除预览。 */
@Composable
private fun alignmentPreview(cameraController: CameraController?): State<ImageBitmap?> {
    val owner = LocalLifecycleOwner.current
    return produceState<ImageBitmap?>(null, cameraController, owner) {
        val camera = cameraController ?: return@produceState
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val frames = Channel<ImageBitmap?>(Channel.CONFLATED)
            var nextFrameMs = 0L
            val observer: (Bitmap, Long) -> Unit = { source, timeMs ->
                if (timeMs >= nextFrameMs) {
                    nextFrameMs = timeMs + 66L
                    frames.trySend(source.copyForAlignment()?.asImageBitmap())
                }
            }
            val onError: (Throwable) -> Unit = { frames.trySend(null) }
            camera.addImageObserver(observer)
            camera.addErrorObserver(onError)
            try {
                while (isActive) {
                    value = if (value == null) frames.receive() else withTimeoutOrNull(1_500L) { frames.receive() }
                }
            } finally {
                camera.removeImageObserver(observer)
                camera.removeErrorObserver(onError)
                frames.cancel()
                value = null
            }
        }
    }
}

/** 相机在回调返回后立即回收原图。等宽时也必须复制，避免 createScaledBitmap 直接返回原图。 */
internal fun Bitmap.copyForAlignment(): Bitmap? {
    if (isRecycled) return null
    val previewWidth = 360
    if (width <= previewWidth) return copy(Bitmap.Config.ARGB_8888, false)
    val previewHeight = (height * previewWidth / width).coerceAtLeast(1)
    return Bitmap.createScaledBitmap(this, previewWidth, previewHeight, true)
}
