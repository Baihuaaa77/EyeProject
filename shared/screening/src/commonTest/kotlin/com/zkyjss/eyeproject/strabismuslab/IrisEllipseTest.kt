package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.abs
import kotlin.test.*

class IrisEllipseTest {
    @Test fun glintHolesAndIsolatedMasksDoNotMoveTheIrisCenter() {
        // 偏心且被眼睑截断的虹膜，含反光孔洞、局部缺口与远处孤立噪点。
        val labels = ByteArray(N) { i ->
            val x = i % W - CX - 5
            val y = i / W - CY + 3
            when {
                x in -53..-48 && y in -5..4 -> 2
                abs(y) > 13 -> 0
                x*x + y*y < 25 || (x in -19..-16 && y in 4..6) -> 1
                x*x/400.0 + y*y/324.0 <= 1.0 -> 2
                else -> 1
            }
        }
        val result = assertNotNull(visibleEllipse(labels))
        assertEquals(5.0, result.first.x, 0.8)
        assertEquals(-3.0, result.first.y, 0.8)
        assertEquals(40.0, result.second, 1.6)
        assertEquals(result, visibleEllipse(labels))
    }

    @Test fun missingScleraOrOnlyASliverIsNotAnIris() {
        assertNull(visibleEllipse(ByteArray(N)))
        assertNull(visibleEllipse(ByteArray(N) { 2 }))
        assertNull(visibleEllipse(ByteArray(N) {
            if (abs(it % W - CX) < 20 && abs(it / W - CY) < 3) 2 else 1
        }))
    }
}
