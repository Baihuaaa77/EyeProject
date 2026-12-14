package com.zkyjss.eyeproject.feature.home

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import com.zkyjss.eyeproject.core.designsystem.theme.EyeBrown
import com.zkyjss.eyeproject.core.designsystem.theme.EyeColors
import com.zkyjss.eyeproject.core.domain.EyeExerciseCoach
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 护眼操互动小游戏「暖夜寻星」的原生场景绘制与情景文案。
 * 所有配色全部取自 [EyeColors] / [EyeBrown] 令牌，不使用 Emoji 或写死颜色。
 */
internal object StarOwlCopy {
    const val INTRO_TITLE = "暖夜寻星"
    const val INTRO_HEADLINE = "帮小猫头鹰寻回 8 颗星"
    const val INTRO_BODY = "头别动，眼睛跟着亮起的星星走。"
    const val START_BUTTON = "出发寻星"

    fun moveTitle(move: EyeExerciseCoach.Move, round: Int): String = when (move) {
        EyeExerciseCoach.Move.LEFT -> if (round == 0) "向左看 · 寻西边星" else "向左看 · 续亮西星"
        EyeExerciseCoach.Move.RIGHT -> if (round == 0) "向右看 · 寻东边星" else "向右看 · 续亮东星"
        EyeExerciseCoach.Move.UP -> if (round == 0) "向上看 · 寻北极星" else "向上看 · 续亮北星"
        EyeExerciseCoach.Move.DOWN -> if (round == 0) "向下看 · 寻山谷星" else "向下看 · 续亮南星"
    }

    fun caughtFeedback(move: EyeExerciseCoach.Move?, streak: Int): String {
        if (streak >= 3) return "连亮 $streak 颗星，目光真灵巧！"
        return when (move) {
            EyeExerciseCoach.Move.LEFT -> "收下西边的星光啦"
            EyeExerciseCoach.Move.RIGHT -> "收下东边的星光啦"
            EyeExerciseCoach.Move.UP -> "摘下高空的北极星啦"
            EyeExerciseCoach.Move.DOWN -> "捡起山谷里的星光啦"
            null -> "星光已收入星盘"
        }
    }

    fun rankTitle(total: Int, seen: Int, usedCamera: Boolean): String = when {
        !usedCamera -> "星夜漫步者"
        total > 0 && seen >= total -> "观星大师"
        seen >= (total * 3) / 4 -> "星夜向导"
        seen >= total / 2 -> "追星旅人"
        else -> "悠闲赏星人"
    }

    fun rankSummary(total: Int, seen: Int, bestStreak: Int, usedCamera: Boolean): String = when {
        !usedCamera -> "跟着星光活动了一整圈，眼睛轻松多了"
        total > 0 && seen >= total -> "8 颗星全部亲眼点亮，眼部活动非常充分"
        bestStreak >= 3 -> "最高连亮 $bestStreak 颗星，眼肌舒展得很顺畅"
        else -> "眼睛已经跟着星光热身放松啦"
    }
}

/** 固定排布的背景微星坐标 (归一化 x, y, 半径系数)，保持宁静不刺眼。 */
private val BG_STARS = listOf(
    Triple(0.11f, 0.10f, 1.4f), Triple(0.24f, 0.07f, 1.0f), Triple(0.38f, 0.13f, 1.2f),
    Triple(0.66f, 0.08f, 1.3f), Triple(0.84f, 0.12f, 1.5f), Triple(0.91f, 0.24f, 1.0f),
    Triple(0.08f, 0.30f, 1.1f), Triple(0.19f, 0.44f, 0.9f), Triple(0.87f, 0.42f, 1.2f),
    Triple(0.14f, 0.68f, 1.1f), Triple(0.81f, 0.65f, 1.0f), Triple(0.29f, 0.76f, 1.3f),
    Triple(0.72f, 0.74f, 1.2f), Triple(0.51f, 0.05f, 1.0f),
)

// 在底栏之前收住图像，给远山和林间小屋留出空间。
internal const val VALLEY_HEIGHT = 0.92f

/** 夜林只作为底图，顶部遮暗保证文字对比度，休息时整体压低亮度。 */
internal fun DrawScope.drawStarryNightBackdrop(
    colors: EyeColors,
    twinkle: Float,
    resting: Boolean,
) {
    val w = size.width
    val h = size.height
    val shade = colors.appBackground
    drawRect(
        brush = Brush.verticalGradient(
            0f to shade.copy(alpha = 0.64f),
            0.15f to shade.copy(alpha = 0.18f),
            0.52f to shade.copy(alpha = 0.23f),
            0.75f to shade.copy(alpha = 0.14f),
            0.82f to shade.copy(alpha = 0.33f),
            VALLEY_HEIGHT to shade,
            1f to shade,
        ),
    )
    drawRect(
        brush = Brush.radialGradient(
            0f to shade.copy(alpha = 0.72f),
            1f to shade.copy(alpha = 0f),
            center = Offset(w * 0.5f, h * 0.48f),
            radius = min(w, h) * 0.62f,
        ),
    )
    if (resting) drawRect(shade.copy(alpha = 0.42f))
    // 静态微星（仅极轻微呼吸，避免令人分心）
    BG_STARS.forEachIndexed { idx, (nx, ny, rScale) ->
        val phase = ((idx * 0.37f) + twinkle) * 2f * PI.toFloat()
        val a = (if (resting) 0.07f else 0.15f) + 0.07f * ((sin(phase) + 1f) * 0.5f)
        drawCircle(
            color = if (idx % 3 == 0) colors.moodGold.copy(alpha = a) else colors.cardBorder.copy(alpha = a),
            radius = rScale * (min(w, h) * 0.0042f).coerceIn(1.5f, 3.6f),
            center = Offset(w * nx, h * ny),
        )
    }
}

/** 每两颗进度星之间留三条短刻线，暖铜反光只落在外沿。 */
private fun DrawScope.drawBrassDial(colors: EyeColors, center: Offset, radius: Float, resting: Boolean) {
    val strength = if (resting) 0.48f else 1f
    val rim = Brush.linearGradient(
        0f to colors.moodWarm.copy(alpha = 0.74f * strength),
        0.38f to colors.glow.copy(alpha = 0.32f * strength),
        0.68f to colors.borderSubtle.copy(alpha = strength),
        1f to colors.moodWarm.copy(alpha = 0.68f * strength),
        start = center - Offset(radius, radius),
        end = center + Offset(radius, radius),
    )
    drawCircle(
        Brush.radialGradient(
            0f to colors.glow.copy(alpha = 0.26f * strength),
            0.63f to colors.panelBackground.copy(alpha = 0.62f),
            1f to colors.appBackground.copy(alpha = 0.82f),
            center = center, radius = radius,
        ),
        radius, center,
    )
    drawCircle(rim, radius, center, style = Stroke(radius * 0.017f))
    drawCircle(colors.glow.copy(alpha = 0.24f * strength), radius * 0.83f, center, style = Stroke(radius * 0.01f))
    val marks = Path()
    for (i in 0 until 32) {
        if (i % 4 == 0) continue
        val angle = PI * i / 16
        val unit = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        val inside = center + unit * (radius * if (i % 2 == 0) 0.86f else 0.91f)
        val outside = center + unit * (radius * 0.95f)
        marks.moveTo(inside.x, inside.y)
        marks.lineTo(outside.x, outside.y)
    }
    drawPath(marks, rim, style = Stroke(radius * 0.014f, cap = StrokeCap.Round))
}

/**
 * 绘制中央的八星星盘：显示已点亮的星座进度与当前校准/收集光环。
 */
internal fun DrawScope.drawConstellationRing(
    colors: EyeColors,
    center: Offset,
    radius: Float,
    totalSteps: Int,
    stepResults: List<Boolean>,
    usedCamera: Boolean,
    calibrateProgress: Float,
    showCalibrateRing: Boolean,
    resting: Boolean,
    restPulse: Float,
) {
    val count = totalSteps.coerceAtLeast(1)
    drawBrassDial(colors, center, radius, resting)
    // 校准阶段：暖橙充能弧线
    if (showCalibrateRing) {
        drawArc(
            color = colors.primary,
            startAngle = -90f,
            sweepAngle = 360f * calibrateProgress.coerceIn(0f, 1f),
            useCenter = false,
            topLeft = Offset(center.x - radius, center.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(width = (radius * 0.055f).coerceAtLeast(3.5f), cap = StrokeCap.Round),
        )
    }
    // 闭眼休息阶段：随倒计时轻柔扩散的呼吸波纹
    if (resting) {
        val rippleR = radius * (1.0f + restPulse * 0.42f)
        drawCircle(
            color = colors.moodGold.copy(alpha = (1f - restPulse).coerceIn(0f, 1f) * 0.38f),
            radius = rippleR,
            center = center,
            style = Stroke(width = (radius * 0.032f).coerceAtLeast(2f)),
        )
    }
    // 连结已点亮星位的星座细线
    val positions = List(count) { i ->
        val angle = -PI / 2.0 + (2.0 * PI * i / count)
        Offset(
            center.x + (radius * cos(angle)).toFloat(),
            center.y + (radius * sin(angle)).toFloat(),
        )
    }
    for (i in 0 until stepResults.size.coerceAtMost(count) - 1) {
        val litA = stepResults[i] || !usedCamera
        val litB = stepResults[i + 1] || !usedCamera
        if (litA && litB) {
            drawLine(
                color = colors.cardBorder.copy(alpha = if (resting) 0.28f else 0.45f),
                start = positions[i],
                end = positions[i + 1],
                strokeWidth = (radius * 0.02f).coerceAtLeast(1.5f),
                cap = StrokeCap.Round,
            )
        }
    }
    // 绘制每颗星位
    positions.forEachIndexed { idx, pt ->
        val done = idx < stepResults.size
        val caught = done && stepResults[idx]
        val guidedLit = done && !usedCamera
        // 暗色嵌座区分已点亮的星位和仍待捕获的位置。
        if (caught || guidedLit) {
            drawCircle(colors.panelBackground, radius * 0.135f, pt)
            drawCircle(
                colors.moodWarm.copy(alpha = if (resting) 0.24f else 0.5f),
                radius * 0.135f, pt, style = Stroke(radius * 0.013f),
            )
        }
        when {
            caught -> {
                drawCircle(colors.primary.copy(alpha = if (resting) 0.14f else 0.28f), radius * 0.13f, pt)
                drawFourPointStar(pt, radius * 0.105f, colors.moodGold.copy(alpha = if (resting) 0.6f else 1f))
            }
            guidedLit -> {
                drawCircle(colors.cardBorder.copy(alpha = if (resting) 0.12f else 0.22f), radius * 0.11f, pt)
                drawFourPointStar(pt, radius * 0.09f, colors.moodWarm.copy(alpha = if (resting) 0.55f else 0.92f))
            }
            done -> {
                // 相机模式下超时未捕获的星：保留淡轮廓
                drawCircle(
                    color = colors.borderSubtle.copy(alpha = 0.7f),
                    radius = radius * 0.055f,
                    center = pt,
                    style = Stroke(width = (radius * 0.02f).coerceAtLeast(1.5f)),
                )
            }
            else -> {
                drawCircle(colors.borderSubtle.copy(alpha = 0.5f), radius * 0.036f, pt)
            }
        }
    }
}

/** 以猫头鹰半径为单位绘制羽毛。翅尖随原有的庆祝状态张开。 */
private fun DrawScope.drawOwlPlumage(colors: EyeColors, spread: Float) {
    drawOval(colors.ink.copy(alpha = 0.72f), Offset(-0.65f, 0.64f), Size(1.3f, 0.19f))
    val wing = Path().apply {
        moveTo(0.51f, -0.2f)
        cubicTo(0.87f, -0.12f, 0.91f + spread, 0.2f - spread, 0.92f + spread, 0.44f - spread)
        quadraticTo(0.91f, 0.58f, 0.78f, 0.49f)
        quadraticTo(0.74f, 0.66f, 0.51f, 0.52f)
        close()
    }
    val ear = Path().apply {
        moveTo(0.19f, -0.55f)
        quadraticTo(0.45f, -0.64f, 0.66f, -0.86f)
        quadraticTo(0.72f, -0.64f, 0.62f, -0.22f)
        close()
    }
    val featherShade = Brush.linearGradient(
        listOf(colors.glow, colors.borderSubtle, colors.panelBackground),
        start = Offset(0.93f, -0.07f), end = Offset(0.68f, 0.58f),
    )
    for (side in listOf(-1f, 1f)) {
        withTransform({ scale(side, 1f, Offset.Zero) }) {
            drawPath(wing, featherShade)
            drawPath(wing, colors.cardBorder.copy(alpha = 0.55f), style = Stroke(0.022f, join = StrokeJoin.Round))
            drawPath(ear, colors.glow)
            drawLine(colors.surfaceVariant, Offset(0.56f, -0.64f), Offset(0.48f, -0.42f), 0.095f, StrokeCap.Round)
        }
    }
    // 逆光绒边和下颌投影，肚腹留出两排交错的羽纹。
    val body = Brush.radialGradient(
        listOf(colors.cardBorder, colors.glow, colors.borderSubtle, colors.panelBackground),
        center = Offset(-0.2f, -0.44f), radius = 1.19f,
    )
    drawOval(body, Offset(-0.75f, -0.68f), Size(1.5f, 1.43f))
    drawOval(colors.cardBorder.copy(alpha = 0.56f), Offset(-0.75f, -0.68f), Size(1.5f, 1.43f), style = Stroke(0.026f))
    val belly = Brush.verticalGradient(
        listOf(colors.borderSubtle, colors.cardBorder, colors.glow), startY = 0.12f, endY = 0.68f,
    )
    drawOval(belly, Offset(-0.49f, 0.04f), Size(0.98f, 0.67f))
    val feathers = Path()
    for (row in 0..1) {
        val y = 0.32f + row * 0.15f
        for (i in 0..(2 - row)) {
            val x = (i - 1 + row * 0.5f) * 0.25f
            feathers.moveTo(x - 0.07f, y)
            feathers.quadraticTo(x, y + 0.13f, x + 0.07f, y)
        }
    }
    drawPath(feathers, colors.borderSubtle.copy(alpha = 0.72f), style = Stroke(0.046f, cap = StrokeCap.Round))
    for (side in listOf(-1f, 1f)) {
        drawOval(colors.moodWarm, Offset(side * 0.27f - 0.125f, 0.64f), Size(0.25f, 0.12f))
    }
}

/** 眼眶和虹膜分层绘制。双眼反光来自同一方向，目光偏移量与原有追踪一致。 */
private fun DrawScope.drawOwlEyes(
    colors: EyeColors, gazeX: Float, gazeY: Float, sleeping: Boolean, happy: Boolean, excited: Boolean,
) {
    val face = Brush.verticalGradient(
        listOf(colors.tooFar, colors.cardBorder, colors.glow), startY = -0.45f, endY = 0.29f,
    )
    val eyeR = 0.27f
    val shift = Offset(gazeX.coerceIn(-1f, 1f), gazeY.coerceIn(-1f, 1f)) * (eyeR * 0.34f)
    for (side in listOf(-1f, 1f)) {
        val eye = Offset(side * 0.30f, -0.10f)
        drawCircle(face, 0.365f, eye)
        drawOval(colors.flowEnd, Offset(side * 0.46f - 0.09f, 0.105f), Size(0.18f, 0.085f))
        if (sleeping || happy) {
            val lid = Path().apply {
                moveTo(eye.x - 0.17f, eye.y + 0.045f)
                quadraticTo(eye.x, eye.y + (if (sleeping) 0.19f else -0.18f), eye.x + 0.17f, eye.y + 0.045f)
            }
            drawPath(lid, EyeBrown.pupil, style = Stroke(0.066f, cap = StrokeCap.Round))
        } else {
            drawCircle(colors.surfaceVariant, eyeR, eye)
            drawCircle(colors.white.copy(alpha = 0.78f), eyeR * 0.89f, eye)
            val iris = eye + shift
            val irisR = eyeR * if (excited) 0.72f else 0.66f
            val amber = Brush.verticalGradient(
                listOf(colors.ink, colors.borderSubtle, colors.primary),
                startY = iris.y - irisR, endY = iris.y + irisR,
            )
            // 极限斜向注视时只裁切虹膜边缘，避免高光和虹膜盖过眼睑。
            clipPath(Path().apply { addOval(Rect(eye, eyeR * 0.89f)) }) {
                drawCircle(amber, irisR, iris)
                drawCircle(EyeBrown.pupil, irisR * 0.79f, iris)
                drawCircle(colors.white.copy(alpha = 0.88f), irisR * 0.24f, iris + Offset(-0.31f, -0.32f) * irisR)
                drawCircle(colors.moodWarm, irisR * 0.115f, iris + Offset(0.37f, 0.26f) * irisR)
            }
        }
    }
}

/** 保留星盘的中心和交互半径，所有绘制都随当前画布等比缩放。 */
internal fun DrawScope.drawStarOwl(
    colors: EyeColors,
    center: Offset,
    size: Float,
    gazeX: Float = 0f,
    gazeY: Float = 0f,
    sleeping: Boolean = false,
    happy: Boolean = false,
    excited: Boolean = false,
) {
    val r = size * 0.5f
    withTransform({
        translate(center.x, center.y)
        scale(r, r, Offset.Zero)
    }) {
        drawOwlPlumage(colors, if (happy) 0.24f else if (excited) 0.12f else 0f)
        drawOwlEyes(colors, gazeX, gazeY, sleeping, happy, excited)
        drawFourPointStar(Offset(0f, -0.48f), 0.085f, colors.moodGold.copy(alpha = if (sleeping) 0.45f else 0.9f))
        val beak = Path().apply {
            moveTo(-0.102f, 0.064f)
            quadraticTo(0f, -0.04f, 0.102f, 0.064f)
            quadraticTo(0.065f, 0.19f, 0f, 0.23f)
            quadraticTo(-0.065f, 0.19f, -0.102f, 0.064f)
        }
        drawPath(beak, Brush.verticalGradient(listOf(colors.moodGold, colors.primary), startY = 0f, endY = 0.2f))
        drawPath(beak, colors.onPrimary.copy(alpha = 0.64f), style = Stroke(0.018f))
    }
    // 闭眼休息时在头顶右上绘制柔和弯月（留出耳羽呼吸空间）
    if (sleeping) {
        drawCrescentMoon(
            colors = colors,
            center = Offset(center.x + r * 0.94f, center.y - r * 0.96f),
            radius = r * 0.22f,
        )
    }
}

/**
 * 绘制当前方位的「迷路暖星」目标 + 眼动充能捕获环 + 中央星轨引导线。
 */
internal fun DrawScope.drawTargetStar(
    colors: EyeColors,
    origin: Offset,
    target: Offset,
    move: EyeExerciseCoach.Move,
    ringRadius: Float,
    starRadius: Float,
    holdProgress: Float,
    pulse: Float,
    guideAlpha: Float = 1f,
) {
    val active = holdProgress.coerceIn(0f, 1f)
    // 从星盘外缘到目标星的轻柔导向虚线，避免穿过星盘上已点亮的星星
    val dir = Offset(move.dx.toFloat(), move.dy.toFloat())
    val lineStart = Offset(origin.x + dir.x * (ringRadius + starRadius * 0.6f), origin.y + dir.y * (ringRadius + starRadius * 0.6f))
    val lineEnd = Offset(target.x - dir.x * starRadius * 1.65f, target.y - dir.y * starRadius * 1.65f)
    if ((lineEnd - lineStart).getDistance() > starRadius * 0.5f) {
        drawLine(
            color = (if (active > 0.25f) colors.primary else colors.cardBorder)
                .copy(alpha = (0.28f + active * 0.45f) * guideAlpha),
            start = lineStart,
            end = lineEnd,
            strokeWidth = (starRadius * 0.10f).coerceAtLeast(2f),
            cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(starRadius * 0.36f, starRadius * 0.30f)),
        )
        // 导向小箭头（在靠近星星一侧，提示视线方向）
        val tip = lineEnd
        val perp = Offset(-dir.y, dir.x)
        val wingBack = starRadius * 0.34f
        val wingSide = starRadius * 0.24f
        val arrow = Path().apply {
            moveTo(tip.x - dir.x * wingBack + perp.x * wingSide, tip.y - dir.y * wingBack + perp.y * wingSide)
            lineTo(tip.x, tip.y)
            lineTo(tip.x - dir.x * wingBack - perp.x * wingSide, tip.y - dir.y * wingBack - perp.y * wingSide)
        }
        drawPath(
            arrow,
            color = (if (active > 0.25f) colors.moodGold else colors.cardBorder)
                .copy(alpha = (0.55f + active * 0.4f) * guideAlpha),
            style = Stroke(width = (starRadius * 0.11f).coerceAtLeast(2.2f), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
    // 星星柔光晕
    val auraR = starRadius * (1.75f + pulse * 0.24f + active * 0.32f)
    drawCircle(
        brush = Brush.radialGradient(
            0f to colors.primary.copy(alpha = (0.36f + active * 0.28f) * guideAlpha),
            0.55f to colors.moodGold.copy(alpha = (0.14f + active * 0.14f) * guideAlpha),
            1f to Color.Transparent,
            center = target,
            radius = auraR,
        ),
        radius = auraR,
        center = target,
    )
    // 外圈捕获底环 + 实时充能进度弧
    val ringR = starRadius * 1.24f
    drawCircle(
        color = colors.cardBorder.copy(alpha = 0.28f * guideAlpha),
        radius = ringR,
        center = target,
        style = Stroke(width = (starRadius * 0.12f).coerceAtLeast(2.5f)),
    )
    if (active > 0.02f) {
        drawArc(
            color = colors.primary.copy(alpha = guideAlpha),
            startAngle = -90f,
            sweepAngle = 360f * active,
            useCenter = false,
            topLeft = Offset(target.x - ringR, target.y - ringR),
            size = Size(ringR * 2f, ringR * 2f),
            style = Stroke(width = (starRadius * 0.16f).coerceAtLeast(3.5f), cap = StrokeCap.Round),
        )
    }
    // 四芒主星（充能时略微放大并更明亮）
    val starScale = 1f + pulse * 0.07f + active * 0.14f
    drawFourPointStar(target, starRadius * starScale, colors.moodGold.copy(alpha = guideAlpha))
    drawCircle(colors.white.copy(alpha = 0.92f * guideAlpha), starRadius * 0.24f * starScale, target)
}

/** 绘制捕获后的「流星飞回星盘」与到达中央时的星尘绽放。 */
internal fun DrawScope.drawCapturedComet(
    colors: EyeColors,
    from: Offset,
    to: Offset,
    progress: Float,
    starRadius: Float,
) {
    val t = progress.coerceIn(0f, 1f)
    // 0..0.68：流星沿微弯弧线飞回中心；0.68..1：在中心绽放 8 颗柔光星尘
    if (t < 0.72f) {
        val u = (t / 0.72f).coerceIn(0f, 1f)
        val eased = 1f - (1f - u) * (1f - u)
        val mid = Offset((from.x + to.x) * 0.5f, (from.y + to.y) * 0.5f - starRadius * 1.4f)
        val inv = 1f - eased
        val pos = Offset(
            inv * inv * from.x + 2f * inv * eased * mid.x + eased * eased * to.x,
            inv * inv * from.y + 2f * inv * eased * mid.y + eased * eased * to.y,
        )
        // 流星尾迹
        for (i in 1..4) {
            val tu = (eased - i * 0.06f).coerceAtLeast(0f)
            val ti = 1f - tu
            val tail = Offset(
                ti * ti * from.x + 2f * ti * tu * mid.x + tu * tu * to.x,
                ti * ti * from.y + 2f * ti * tu * mid.y + tu * tu * to.y,
            )
            drawCircle(
                color = colors.primary.copy(alpha = (0.55f - i * 0.11f).coerceAtLeast(0.08f)),
                radius = starRadius * (0.42f - i * 0.07f),
                center = tail,
            )
        }
        drawFourPointStar(pos, starRadius * 0.95f, colors.moodGold)
        drawCircle(colors.white, starRadius * 0.22f, pos)
    } else {
        val burst = ((t - 0.72f) / 0.28f).coerceIn(0f, 1f)
        val alpha = (1f - burst).coerceIn(0f, 1f)
        val spread = starRadius * (1.2f + burst * 2.4f)
        for (i in 0 until 8) {
            val a = i * (PI.toFloat() / 4f) + burst * 0.35f
            val pt = Offset(to.x + cos(a) * spread, to.y + sin(a) * spread)
            drawFourPointStar(
                pt,
                starRadius * (0.36f * (1f - burst * 0.4f)),
                (if (i % 2 == 0) colors.moodGold else colors.primary).copy(alpha = alpha),
            )
        }
    }
}

/** 通用四芒星矢量绘制。 */
internal fun DrawScope.drawFourPointStar(center: Offset, radius: Float, color: Color) {
    val inner = radius * 0.32f
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        quadraticTo(center.x + inner * 0.25f, center.y - inner * 0.25f, center.x + radius, center.y)
        quadraticTo(center.x + inner * 0.25f, center.y + inner * 0.25f, center.x, center.y + radius)
        quadraticTo(center.x - inner * 0.25f, center.y + inner * 0.25f, center.x - radius, center.y)
        quadraticTo(center.x - inner * 0.25f, center.y - inner * 0.25f, center.x, center.y - radius)
        close()
    }
    drawPath(path, color)
}

/** 柔和弯月绘制（闭眼休息阶段）。 */
private fun DrawScope.drawCrescentMoon(colors: EyeColors, center: Offset, radius: Float) {
    val moon = Path().apply {
        moveTo(center.x + radius * 0.2f, center.y - radius)
        cubicTo(
            center.x - radius * 0.95f, center.y - radius * 0.75f,
            center.x - radius * 0.95f, center.y + radius * 0.75f,
            center.x + radius * 0.2f, center.y + radius,
        )
        cubicTo(
            center.x - radius * 0.32f, center.y + radius * 0.55f,
            center.x - radius * 0.32f, center.y - radius * 0.55f,
            center.x + radius * 0.2f, center.y - radius,
        )
        close()
    }
    drawPath(moon, colors.moodGold.copy(alpha = 0.88f))
}
