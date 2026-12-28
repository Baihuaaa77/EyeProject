package com.zkyjss.eyeproject.feature.services

import android.graphics.Bitmap
import android.graphics.Region
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asAndroidPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 验证前摄预览的取景范围和帧的独立生命周期。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlignmentPreviewTest {
    @Test fun guideLeavesRoomForHeadAndShouldersAtFortyCm() {
        // 40 cm 真机取景中头宽约为画面的 47%，预览横向铺满，上下居中裁切。
        for (width in listOf(280, 353, 420)) {
            val height = width / ALIGNMENT_PREVIEW_ASPECT
            val guide = Region().apply {
                setPath(headAndShoulders(Size(width.toFloat(), height)).asAndroidPath(),
                    Region(0, 0, width, height.toInt()))
            }
            fun inside(x: Float, y: Float) = guide.contains((x * width).toInt(), (y * height).toInt())
            assertTrue(height >= width * 0.82f)
            assertTrue(inside(0.5f, 0.06f))
            for (side in listOf(-1f, 1f)) {
                assertTrue(inside(0.5f + side * 0.235f, 0.42f))
                assertFalse(inside(0.5f + side * 0.30f, 0.42f))
                assertTrue(inside(0.5f + side * 0.36f, 0.94f))
            }
        }
    }

    @Test fun closerEyePositionPreviewFitsTheHeadAndExtendsShouldersBeyondFrame() {
        for (width in listOf(280, 353, 420)) {
            val height = width / EYE_POSITION_PREVIEW_ASPECT
            val guide = Region().apply {
                setPath(headAndShoulders(Size(width.toFloat(), height), eyePosition = true).asAndroidPath(),
                    Region(0, 0, width, height.toInt()))
            }
            fun inside(x: Float, y: Float) = guide.contains((x * width).toInt(), (y * height).toInt())
            assertTrue(height > width)
            assertTrue(inside(0.5f, 0.06f))
            for (side in listOf(-1f, 1f)) {
                assertTrue(inside(0.5f + side * 0.29f, 0.42f))
                assertFalse(inside(0.5f + side * 0.34f, 0.42f))
                assertTrue(inside(0.5f + side * 0.39f, 0.94f))
                assertTrue(inside(0.5f + side * 0.49f, 0.94f))
            }
        }
    }

    @Test fun farGuideMatchesCameraProjectionAt67Cm() {
        for (width in listOf(280, 350, 420)) for (reference in listOf(0.36f, 0.5f, 0.66f)) {
            val expected = width * reference * 40f / 67f
            val height = width * DistanceGuide.outlineScale(67f, reference) / ALIGNMENT_PREVIEW_ASPECT
            val guide = Region().apply {
                setPath(headAndShoulders(Size(width.toFloat(), height), targetCm = 67f, referenceWidth = reference)
                    .asAndroidPath(), Region(0, 0, width, height.toInt()))
            }
            // 眼高处的虚线略宽于投影头宽，容纳轮廓边缘与像素取整。
            val actual = (0 until width).count { guide.contains(it, (0.42f * height).toInt()) }
            assertEquals(expected, actual.toFloat(), expected * 0.05f + 1f)
            val shoulders = (0 until width).count { guide.contains(it, (0.96f * height).toInt()) }
            assertEquals(expected * 2f, shoulders.toFloat(), expected * 0.08f + 2f)
        }
    }

    @Test fun previewOwnsItsPixelsEvenWhenNoResizingIsNeeded() {
        val source = Bitmap.createBitmap(360, 480, Bitmap.Config.ARGB_8888)
        val preview = checkNotNull(source.copyForAlignment())
        assertNotSame(source, preview)
        assertFalse(source.isRecycled)
        source.recycle()
        assertFalse(preview.isRecycled)
        assertNull(source.copyForAlignment())
        preview.recycle()
    }

    @Test fun previewPreservesAspectRatioAndNeverEnlargesTheSource() {
        for ((width, height, expectedWidth) in listOf(Triple(960, 1280, 360), Triple(1280, 960, 360), Triple(240, 320, 240))) {
            val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val preview = checkNotNull(source.copyForAlignment())
            assertEquals(expectedWidth, preview.width)
            assertEquals(width * preview.height, height * preview.width)
            assertNotSame(source, preview)
            source.recycle()
            preview.recycle()
        }
    }
}
