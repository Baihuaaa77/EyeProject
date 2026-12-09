package com.zkyjss.eyeproject.feature.services

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.camera.CameraController
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.theme.testReady
import com.zkyjss.eyeproject.core.ui.component.EyeText
import kotlin.math.abs

/**
 * 前置摄像头实时镜像对准视窗：
 * - 画面采用水平镜像（与自拍相机一致），方便受试者直觉调整头位与双眼位置；
 * - 视窗中央叠加较大范围的虚线圆圈与清晰文案「把双眼放到虚线圆圈内」（单眼阶段提示对应睁开眼）；
 * - 直接复用 [CameraController] 的分析帧拷贝（~15 fps 节流缩放），零相机重绑、不中断测距或 4K 光学管线。
 */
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

    var previewFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    DisposableEffect(cameraController) {
        if (cameraController == null) {
            onDispose { }
        } else {
            val mainHandler = Handler(Looper.getMainLooper())
            var lastPostedMs = 0L
            val observer: (Bitmap, Long) -> Unit = { bmp, timeMs ->
                if (timeMs - lastPostedMs >= 66L && bmp.width > 0 && bmp.height > 0 && !bmp.isRecycled) {
                    lastPostedMs = timeMs
                    val targetW = 360
                    val scale = targetW.toFloat() / bmp.width.toFloat()
                    val targetH = (bmp.height * scale).toInt().coerceAtLeast(1)
                    val copy = runCatching { Bitmap.createScaledBitmap(bmp, targetW, targetH, true) }.getOrNull()
                    if (copy != null) {
                        val img = copy.asImageBitmap()
                        mainHandler.post { previewFrame = img }
                    }
                }
            }
            cameraController.addImageObserver(observer)
            onDispose {
                cameraController.removeImageObserver(observer)
                previewFrame = null
            }
        }
    }

    val centered = faceDetected && faceCenterX != null && faceCenterY != null &&
        abs(faceCenterX - 0.5f) <= 0.24f && abs(faceCenterY - 0.5f) <= 0.24f
    val poseOk = abs(yawDeg ?: 0f) <= yawLimit && abs(pitchDeg ?: 0f) <= pitchLimit && abs(rollDeg ?: 0f) <= 18f
    val aligned = centered && poseOk && coverReady

    val promptText = when {
        monocularEye == VisionEye.RIGHT && !coverReady -> "遮住左眼，把右眼放到虚线圆圈内"
        monocularEye == VisionEye.LEFT && !coverReady -> "遮住右眼，把左眼放到虚线圆圈内"
        monocularEye == VisionEye.RIGHT -> "右眼已对准，保持住"
        monocularEye == VisionEye.LEFT -> "左眼已对准，保持住"
        aligned -> "双眼已进入圆圈内，保持住"
        else -> "把双眼放到虚线圆圈内"
    }

    val circleColor by animateColorAsState(
        targetValue = if (aligned) colors.testReady else colors.white,
        animationSpec = tween(EyeMotion.SHORT),
        label = "对准圆圈色",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(EyeShapes.large)
            .background(colors.surfaceVariant.copy(alpha = 0.72f))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(188.dp)
                .clip(EyeShapes.medium)
                .background(colors.cameraSurface),
            contentAlignment = Alignment.Center,
        ) {
            val frame = previewFrame
            if (frame != null) {
                Image(
                    bitmap = frame,
                    contentDescription = "前置摄像头实时对准画面",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { scaleX = -1f }, // 水平镜像，与手机自拍预览一致
                )
            } else {
                EyeText(
                    "正在开启前置摄像头画面…",
                    style = typography.caption,
                    color = colors.white.copy(alpha = 0.72f),
                )
            }

            // 较大范围的虚线圆圈引导（占视窗短边 ~82%，宽裕易对准）
            Canvas(Modifier.fillMaxSize()) {
                val radius = minOf(size.width, size.height) * 0.41f
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(
                    color = circleColor.copy(alpha = 0.92f),
                    radius = radius,
                    center = center,
                    style = Stroke(
                        width = 2.6.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f),
                    ),
                )
            }

            // 底部半透明提示胶囊
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp, start = 12.dp, end = 12.dp)
                    .clip(EyeShapes.chip)
                    .background(colors.ink.copy(alpha = 0.72f))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (aligned) colors.testReady else colors.warning),
                )
                EyeText(promptText, style = typography.caption, color = colors.white)
            }
        }
    }
}
