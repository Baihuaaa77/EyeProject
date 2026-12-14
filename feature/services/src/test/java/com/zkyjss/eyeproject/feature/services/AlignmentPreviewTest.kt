package com.zkyjss.eyeproject.feature.services

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 观察者只借用原图，退出回调后相机可立即回收它。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlignmentPreviewTest {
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
