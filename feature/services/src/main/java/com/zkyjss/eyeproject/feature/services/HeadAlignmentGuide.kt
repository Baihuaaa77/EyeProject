package com.zkyjss.eyeproject.feature.services

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.zkyjss.eyeproject.core.camera.CameraController
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.theme.testReady
import com.zkyjss.eyeproject.core.ui.component.EyeText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** 只镜像已经转正的相机预览，不改变分析帧、眼别或测距。未收到画面时留空，由页面处理权限和重试。 */
@Composable
internal fun HeadAlignmentGuide(
    faceDetected: Boolean,
    faceCenterX: Float?,
    faceCenterY: Float?,
    yawDeg: Float?,
    pitchDeg: Float?,
    rollDeg: Float?,
    modifier: Modifier = Modifier,
    cameraController: CameraController? = null,
    monocularEye: VisionEye? = null,
    coverReady: Boolean = true,
    yawLimit: Float = 20f,
    pitchLimit: Float = 20f,
) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current

    val centered = faceDetected && faceCenterX != null && faceCenterY != null &&
        abs(faceCenterX - 0.5f) <= 0.24f && abs(faceCenterY - 0.5f) <= 0.24f
    val poseOk = abs(yawDeg ?: 0f) <= yawLimit && abs(pitchDeg ?: 0f) <= pitchLimit && abs(rollDeg ?: 0f) <= 18f
    val frame by alignmentPreview(cameraController)
    val aligned = frame != null && centered && poseOk && coverReady
    val outlineColor by animateColorAsState(
        targetValue = if (aligned) colors.testReady else colors.white,
        animationSpec = tween(EyeMotion.SHORT),
        label = "对准轮廓色",
    )

    Box(
        modifier.fillMaxWidth().clip(EyeShapes.large)
            .background(colors.surfaceVariant.copy(alpha = 0.72f)).padding(10.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().height(188.dp).clip(EyeShapes.medium).background(colors.cameraSurface),
        ) {
            frame?.let { image ->
                Image(
                    bitmap = image,
                    contentDescription = if (monocularEye == null) "前置相机实时预览" else "${monocularEye.label}测试，前置相机实时预览",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = -1f },
                )
            }

            Box(Modifier.fillMaxSize().drawWithCache {
                val outline = headAndShoulders(size)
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

            // 放在肩线内侧，给额头、双眼和遮眼动作留出完整画面。
            EyeText(
                text = "请正对手机",
                style = typography.subtitle,
                color = colors.white,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    .clip(EyeShapes.chip).background(colors.cameraSurface.copy(alpha = 0.78f))
                    .padding(horizontal = 14.dp, vertical = 4.dp),
            )
        }
    }
}

/** 沿左肩、颈部、耳廓、头顶到右肩连续描边。窄屏只收小横向跨度，两端都伸出底边。 */
private fun headAndShoulders(size: Size): Path = Path().apply {
    val cx = size.width / 2f
    val h = size.height
    val w = minOf(h, size.width / 1.32f)
    fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) =
        cubicTo(cx + x1 * w, y1 * h, cx + x2 * w, y2 * h, cx + x3 * w, y3 * h)

    moveTo(cx - 0.64f * w, 1.04f * h)
    curve(-0.62f, 0.80f, -0.45f, 0.83f, -0.18f, 0.71f)
    curve(-0.12f, 0.68f, -0.12f, 0.65f, -0.12f, 0.59f)
    curve(-0.17f, 0.55f, -0.20f, 0.50f, -0.21f, 0.44f)
    curve(-0.26f, 0.43f, -0.28f, 0.31f, -0.23f, 0.32f)
    curve(-0.24f, 0.15f, -0.17f, 0.05f, 0f, 0.05f)
    curve(0.17f, 0.05f, 0.24f, 0.15f, 0.23f, 0.32f)
    curve(0.28f, 0.31f, 0.26f, 0.43f, 0.21f, 0.44f)
    curve(0.20f, 0.50f, 0.17f, 0.55f, 0.12f, 0.59f)
    curve(0.12f, 0.65f, 0.12f, 0.68f, 0.18f, 0.71f)
    curve(0.45f, 0.83f, 0.62f, 0.80f, 0.64f, 1.04f)
}

/** 订阅同一前置相机的分析帧。只保留最新一帧，离开前台、相机报错或停帧时清除预览。 */
@Composable
private fun alignmentPreview(cameraController: CameraController?): State<ImageBitmap?> {
    val owner = LocalLifecycleOwner.current
    return produceState<ImageBitmap?>(null, cameraController, owner) {
        val camera = cameraController ?: return@produceState
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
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
