package com.zkyjss.eyeproject.feature.services

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.zkyjss.eyeproject.core.designsystem.theme.EyeProjectTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 小屏下可读到注视提示，遮盖演示可往返，看远不会继续提示注视屏幕。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlignmentGuideTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun previewChangesWithStageAndCoverInstructionsAreReachable() {
        val stage = mutableStateOf(ScreeningStep.FIXATION)
        // 禁用测试时钟自动推进，否则测试框架会取消无限循环动画。
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EyeProjectTheme(darkTheme = false) {
                val state = ScreeningState(kind = ScreeningKind.STRABISMUS, step = stage.value, guidePending = true)
                TestSessionLayout("眼位自测", {}, {}, centered = false, preparing = true,
                    progress = screeningProgress(state),
                    actions = { TestActions("我明白了，现在开始", {}) }) {
                    AlignmentGuide(state)
                }
            }
        }
        compose.onNodeWithText("全程盯住这里看").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(96)
        capture("near")
        compose.mainClock.advanceTimeBy(512)
        capture("near-next")
        compose.runOnIdle { stage.value = ScreeningStep.FAR_FIXATION }
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithText("越过手机上沿，看 6 米外").assertIsDisplayed()
        compose.onNodeWithText("全程盯住这里看").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(2576)
        capture("far")
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { stage.value = ScreeningStep.COVER }
        compose.onNodeWithText("全程盯住这里看").assertIsDisplayed()
        compose.onNodeWithText("查看遮盖动作").performScrollTo().performClick()
        compose.onNodeWithText("返回双灯示范").performScrollTo().performClick()
        compose.onNodeWithText("全程盯住这里看").assertIsDisplayed()
        capture("cover")
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val frame = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                view.draw(canvas)
                view.draw(canvas)
            }
        }
        val folder = File("build/reports/alignment-guide").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
        frame.recycle()
    }
}
