package com.zkyjss.eyeproject.core.camera

import com.zkyjss.eyeproject.core.domain.DepthFromIris
import com.zkyjss.eyeproject.core.model.EyeLandmarks
import com.zkyjss.eyeproject.core.model.Point2f
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.*

class IrisBoundaryTest {
    private val center = Point2f(101.4f, 82.6f)

    /** 亚像素软边和局部高光；读取范围必须始终在原图内。 */
    private fun frame(diameter: Float, flat: Boolean = false) = object : GrayImage {
        override val width = 220
        override val height = 190
        override fun grayRegion(left: Int, top: Int, width: Int, height: Int): IntArray {
            assertTrue(left >= 0 && top >= 0 && left + width <= this.width && top + height <= this.height)
            return IntArray(width * height) { i ->
                val x = left + i % width - center.x
                val y = top + i / width - center.y
                if (flat) 110 else if (hypot(x - diameter / 5f, y + 2f) < 1.7f) 255
                else (95f + 40f * (hypot(x, y) - diameter / 2f)).coerceIn(35f, 155f).roundToInt()
            }
        }
    }

    @Test fun resolvesBoundariesAcrossImageScales() {
        for (d in listOf(18f, 26.3f, 46.7f, 92.5f, 120f)) {
            val estimate = IrisBoundary.diameter(frame(d), center.copy(x = center.x + 1f), d * 1.07f)
            assertEquals(d, estimate, .9f, "不能把模型的偏宽直接带入测距")
        }
    }

    @Test fun calibrationCanRecoverAnOffsetCenterWithoutChangingDistance() {
        val image = frame(90f)
        for (dx in listOf(-17f, 17f)) {
            val predicted = center.copy(x = center.x + dx)
            assertEquals(0f, IrisBoundary.diameter(image, predicted, 99f))
            val recovered = assertNotNull(IrisBoundary.recoverForCalibration(image, predicted, 99f))
            assertEquals(center.x, recovered.centerX, .8f)
            assertEquals(90f, recovered.width, .9f)
            val eye = EyeLandmarks("LEFT", emptyList(), listOf(predicted), 99f, 0f, recovered.centerX, recovered.width)
            assertEquals(99f, eye.distanceIrisDiameterPx)
            assertNull(IrisBoundary.recoverForCalibration(frame(90f, true), predicted, 99f))
        }
    }

    @Test fun screenPointPathRecoversCalibrationEvenWhenGenericOpticsAreDisabled() {
        val image = frame(90f)
        val points = FloatArray(478 * 3)
        for ((index, dx) in listOf(0f, -49.5f, 0f, 49.5f, 0f).withIndex()) {
            points[(468 + index) * 3] = (center.x + 17f + dx) / image.width
            points[(468 + index) * 3 + 1] = center.y / image.height
        }
        val eye = assertNotNull(ScreenPointOptics.face(points, floatArrayOf(), image)?.rightEye)
        assertEquals(center.x, assertNotNull(eye.refinedIrisCenterX), .8f)
        assertEquals(90f, eye.calibrationIrisDiameterPx, .9f)
        assertEquals(0f, eye.refinedIrisDiameterPx)
        assertEquals(99f, eye.distanceIrisDiameterPx, .01f)
        assertNull(LandmarkGeometry.face(points, floatArrayOf(), image, optics = false)?.rightEye?.refinedIrisCenterX)
    }

    @Test fun invalidOrWeakImageIsNotAnEdge() {
        val image = frame(36f, flat = true)
        assertEquals(0f, IrisBoundary.diameter(image, center, 36f))
        assertEquals(0f, IrisBoundary.diameter(image, Point2f(6f, 10f), 36f))
        assertEquals(0f, IrisBoundary.diameter(image, Point2f(Float.NaN, 10f), 36f))
        assertEquals(0f, IrisBoundary.diameter(image, center, Float.NaN))
        assertEquals(0f, IrisBoundary.diameter(frame(16f), center, 36f))
        assertEquals(0f, DepthFromIris.distanceCm(40f, Float.NaN))
    }

    @Test fun opticalDiameterSurvivesGeometryAndSingleEyeFallback() {
        val points = FloatArray(478 * 3)
        val image = frame(40f)
        fun p(index: Int, dx: Float, dy: Float) {
            points[3*index] = (center.x + dx) / image.width
            points[3*index+1] = (center.y + dy) / image.height
        }
        p(468, 0f, 0f)
        p(469, -22f, 0f)
        p(470, 0f, -22f)
        p(471, 22f, 0f)
        p(472, 0f, 22f)
        val face = assertNotNull(LandmarkGeometry.face(points, floatArrayOf(), image, optics = false))
        val eye = assertNotNull(face.rightEye)
        assertEquals(44f, eye.irisDiameterPx, .001f)
        assertEquals(40f, eye.distanceIrisDiameterPx, .5f)
        assertEquals(listOf(eye.refinedIrisDiameterPx), DepthFromIris.diametersPx(null, eye))
        val weak = assertNotNull(LandmarkGeometry.face(points, floatArrayOf(), frame(40f, true), false)?.rightEye)
        assertEquals(0f, weak.refinedIrisDiameterPx)
        assertEquals(weak.irisDiameterPx, weak.distanceIrisDiameterPx)
        assertTrue(DepthFromIris.diametersPx(null, null).isEmpty())
    }

    @Test fun conflictUsesCurrentRawPointsOnlyWhenBothMeasured() {
        val l = EyeLandmarks("LEFT", emptyList(), listOf(center), 44f, 40f)
        val r = l.copy(label = "RIGHT", irisDiameterPx = 42f, refinedIrisDiameterPx = 35f)
        assertEquals(listOf(44f, 42f), DepthFromIris.diametersPx(l, r))
        assertEquals(listOf(40f, 38f), DepthFromIris.diametersPx(l, r.copy(refinedIrisDiameterPx = 38f)))
        assertEquals(listOf(40f, 42f), DepthFromIris.diametersPx(l, r.copy(refinedIrisDiameterPx = 0f)))
        assertEquals(listOf(35f), DepthFromIris.diametersPx(null, r))
    }

    @Test fun projectionRequiresBothEyesLookingInSameDirection() {
        fun eye(x: Float): EyeLandmarks {
            val corners = List(6) { Point2f(if (it == 3) 100f else 0f, 40f) }
            return EyeLandmarks("eye", corners, listOf(Point2f(x, 40f)), 43f, 40f)
        }
        assertEquals(listOf(40f, 40f), DepthFromIris.diametersPx(eye(47f), eye(45f)))
        assertEquals(listOf(40f, 40f), DepthFromIris.diametersPx(eye(38f), eye(62f)))
        assertEquals(listOf(40f), DepthFromIris.diametersPx(eye(65f), null))
        val extreme = DepthFromIris.diametersPx(eye(70f), eye(68f))
        assertTrue(extreme.size == 2 && extreme.all { it in 41f..43f })
    }
}
