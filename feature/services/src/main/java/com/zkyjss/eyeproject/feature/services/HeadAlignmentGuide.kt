package com.zkyjss.eyeproject.feature.services

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.zkyjss.eyeproject.core.designsystem.theme.EyeMotion
import com.zkyjss.eyeproject.core.designsystem.theme.EyeShapes
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeColors
import com.zkyjss.eyeproject.core.designsystem.theme.LocalEyeTypography
import com.zkyjss.eyeproject.core.designsystem.theme.testReady
import com.zkyjss.eyeproject.core.designsystem.theme.testReadySoft
import com.zkyjss.eyeproject.core.ui.component.EyeText
import kotlin.math.abs

/**
 * 实时头位与眼位引导对准框：帮助用户直观看到头部偏移、偏转方向以及单/双眼遮盖状态，
 * 避免「不知道往哪边调」或单眼被遮时误以为丢失追踪。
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
    monocularEye: VisionEye? = null,
    leftEyeVisible: Boolean = faceDetected,
    rightEyeVisible: Boolean = faceDetected,
    coverReady: Boolean = true,
    yawLimitDeg: Float = 18f,
    pitchLimitDeg: Float = 18f,
) {
    val colors = LocalEyeColors.current
    val typography = LocalEyeTypography.current
    val hasFace = faceCenterX != null && faceCenterY != null
    val offCenterX = faceCenterX?.let { it - 0.5f } ?: 0f
    val offCenterY = faceCenterY?.let { it - 0.5f } ?: 0f
    val centered = hasFace && abs(offCenterX) <= 0.18f && abs(offCenterY) <= 0.20f
    val poseHint = headPoseDirectionHint(yawDeg, pitchDeg, rollDeg, pitchLimitDeg = pitchLimitDeg, yawLimitDeg = yawLimitDeg)
    val guideHint = when {
        !hasFace && monocularEye == VisionEye.RIGHT -> "保持遮住左眼，让右眼进入中央框内"
        !hasFace && monocularEye == VisionEye.LEFT -> "保持遮住右眼，让左眼进入中央框内"
        !hasFace -> "把脸移到取景框中央，正对前置镜头"
        monocularEye != null && !coverReady -> if (monocularEye == VisionEye.RIGHT) "请轻遮左眼，露出右眼" else "请轻遮右眼，露出左眼"
        poseHint != null -> poseHint
        !centered -> when {
            offCenterX < -0.18f -> "人脸偏右，请稍微向左移动"
            offCenterX > 0.18f -> "人脸偏左，请稍微向右移动"
            offCenterY < -0.20f -> "人脸偏高，请把手机稍微抬高一点"
            else -> "人脸偏低，请把手机稍微放低一点"
        }
        else -> "头位与眼位正好，保持住"
    }
    val aligned = hasFace && centered && poseHint == null && (monocularEye == null || coverReady)
    val accent by animateColorAsState(if (aligned) colors.testReady else colors.warning, tween(EyeMotion.MEDIUM), label = "头位引导色")
    val badgeBg by animateColorAsState(if (aligned) colors.testReadySoft else colors.warningSoft, tween(EyeMotion.MEDIUM), label = "头位底色")

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(EyeShapes.large)
            .background(colors.surfaceVariant.copy(alpha = 0.72f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EyeText("头位与眼位引导", style = typography.caption, color = colors.textSecondary)
            Row(
                Modifier.clip(EyeShapes.chip).background(badgeBg).padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
                EyeText(guideHint, style = typography.caption, color = accent, maxLines = 1)
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(84.dp)
                .clip(EyeShapes.medium)
                .background(colors.appBackground),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val frameW = w * 0.42f
                val frameH = h * 0.74f
                val frameLeft = (w - frameW) / 2f
                val frameTop = (h - frameH) / 2f
                val corner = 12.dp.toPx()
                // 中央目标引导框（虚线）
                drawRoundRect(
                    color = accent.copy(alpha = 0.65f),
                    topLeft = Offset(frameLeft, frameTop),
                    size = Size(frameW, frameH),
                    cornerRadius = CornerRadius(corner, corner),
                    style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
                )
                // 中央十字准线
                drawLine(colors.borderSubtle, Offset(w / 2f - 8.dp.toPx(), h / 2f), Offset(w / 2f + 8.dp.toPx(), h / 2f), 1.dp.toPx(), StrokeCap.Round)
                drawLine(colors.borderSubtle, Offset(w / 2f, h / 2f - 8.dp.toPx()), Offset(w / 2f, h / 2f + 8.dp.toPx()), 1.dp.toPx(), StrokeCap.Round)

                if (hasFace) {
                    // 前置镜像直观方向：左右做镜像翻转，方便用户像照镜子一样微调
                    val fx = ((1f - faceCenterX!!).coerceIn(0.08f, 0.92f)) * w
                    val fy = (faceCenterY!!.coerceIn(0.12f, 0.88f)) * h
                    val faceRadius = h * 0.24f
                    drawCircle(accent.copy(alpha = 0.16f), faceRadius * 1.25f, Offset(fx, fy))
                    drawCircle(accent, faceRadius, Offset(fx, fy), style = Stroke(2.dp.toPx()))
                    val eyeGap = faceRadius * 0.56f
                    val eyeY = fy - faceRadius * 0.12f
                    // 镜像视角：画面左侧对应用户右眼，画面右侧对应用户左眼
                    val rightEyePos = Offset(fx - eyeGap, eyeY)
                    val leftEyePos = Offset(fx + eyeGap, eyeY)
                    val eyeR = 4.dp.toPx()
                    if (monocularEye == VisionEye.LEFT) {
                        // 右眼应被遮盖：画横杠
                        drawLine(colors.textTertiary, Offset(rightEyePos.x - eyeR, rightEyePos.y), Offset(rightEyePos.x + eyeR, rightEyePos.y), 2.dp.toPx(), StrokeCap.Round)
                    } else {
                        drawCircle(if (rightEyeVisible) accent else colors.textTertiary, eyeR, rightEyePos)
                    }
                    if (monocularEye == VisionEye.RIGHT) {
                        // 左眼应被遮盖：画横杠
                        drawLine(colors.textTertiary, Offset(leftEyePos.x - eyeR, leftEyePos.y), Offset(leftEyePos.x + eyeR, leftEyePos.y), 2.dp.toPx(), StrokeCap.Round)
                    } else {
                        drawCircle(if (leftEyeVisible) accent else colors.textTertiary, eyeR, leftEyePos)
                    }
                }
            }
        }
    }
}
