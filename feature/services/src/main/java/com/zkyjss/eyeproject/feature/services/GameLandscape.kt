package com.zkyjss.eyeproject.feature.services

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.zkyjss.eyeproject.core.designsystem.theme.EyeGamePalette
import kotlin.math.roundToInt

/** 湖岸在画面中的高度随角色脚下位置变化。清爽模式不加载插画。 */
internal enum class GameLandscape { LAKE, BANK, APPROACH, BLOOM, FOREST, CLEAN }

@Composable
internal fun LandscapeCanvas(
    scene: GameLandscape,
    modifier: Modifier,
    foreground: DrawScope.() -> Unit = {},
) {
    // 在组合时解析共享插画，动画帧只绘制位图与前景。
    val image = when (scene) {
        GameLandscape.CLEAN -> null
        GameLandscape.FOREST -> ImageBitmap.imageResource(R.drawable.game_moon_forest)
        else -> ImageBitmap.imageResource(R.drawable.game_sprout_lake)
    }
    Canvas(modifier) {
        if (image != null && size.minDimension > 0f) drawLandscape(image, scene)
        foreground()
    }
}

private fun DrawScope.drawLandscape(image: ImageBitmap, scene: GameLandscape) {
    val w = size.width.roundToInt().coerceAtLeast(1)
    val h = size.height.roundToInt().coerceAtLeast(1)
    val forest = scene == GameLandscape.FOREST
    // 窄屏优先保留两侧树冠和花丛。竖屏从左右等量裁切，避免把山峰横向压扁。
    val minFraction = if (forest) 0.86f else 0.72f
    val fraction = (size.width * image.height / (size.height * image.width)).coerceIn(minFraction, 1f)
    val srcWidth = (image.width * fraction).roundToInt()
    val x = (image.width - srcWidth) / 2
    val grass = when (scene) {
        GameLandscape.BANK -> 0.62f
        GameLandscape.BLOOM -> 0.47f
        else -> 0.72f
    }
    // 原画约 72% 处为湖岸。结算卡下半部留给报告，草地延伸到卡片底部。
    val split = (h * grass).roundToInt()
    val bank = (image.height * 0.72f).roundToInt()
    if (grass == 0.72f || split !in 1 until h) {
        drawImage(image, IntOffset(x, 0), IntSize(srcWidth, image.height),
            dstSize = IntSize(w, h), filterQuality = FilterQuality.Medium)
    } else {
        drawImage(image, IntOffset(x, 0), IntSize(srcWidth, bank),
            dstSize = IntSize(w, split), filterQuality = FilterQuality.Medium)
        drawImage(image, IntOffset(x, bank), IntSize(srcWidth, image.height - bank),
            IntOffset(0, split), IntSize(w, h - split), filterQuality = FilterQuality.Medium)
    }
    if (scene == GameLandscape.APPROACH) {
        // 雾气沿山脊横向铺开，给深色视标留出浅而均匀的背景。
        val mist = EyeGamePalette.Sprout.skyHorizonMist
        drawRect(Brush.verticalGradient(
            0f to mist.copy(alpha = 0f),
            0.24f to mist.copy(alpha = 0.2f),
            0.36f to mist.copy(alpha = 0.5f),
            0.48f to mist.copy(alpha = 0.46f),
            0.62f to mist.copy(alpha = 0f),
        ))
    } else if (!forest) {
        // 轻压上下边缘的亮度，保留中部视标周围的留白。
        drawRect(Brush.verticalGradient(
            0f to EyeGamePalette.Sprout.glassSurface.copy(alpha = 0.27f),
            0.26f to Color.Transparent,
            0.64f to Color.Transparent,
            1f to EyeGamePalette.Sprout.grassDeep.copy(alpha = 0.36f),
        ))
    }
}
