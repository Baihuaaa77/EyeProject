package com.zkyjss.eyeproject.strabismuslab

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OrtEyeNetworksTest {
    private fun model(name: String) =
        checkNotNull(javaClass.getResourceAsStream("/$name.onnx")).use { it.readBytes() }

    @Test
    fun exportedModelsMatchLabOnSyntheticEye() {
        // 与 scripts/export_eye_networks.py 的 fixture 相同，覆盖高位字节和 3B 两张概率图。
        val off = ByteArray(96 * 160)
        val on = ByteArray(off.size)
        for (i in off.indices) {
            val x = i % 160
            val y = i / 160
            val r2 = (x - 79) * (x - 79) + (y - 48) * (y - 48)
            val gray = if (r2 < 9 * 9) 25 else (if (r2 < 24 * 24) 56 else 155) + (x * 3 + y * 5) % 11
            off[i] = gray.toByte()
            on[i] = if ((x - 75) * (x - 75) + (y - 43) * (y - 43) <= 4) 249.toByte() else off[i]
        }
        OrtEyeNetworks(model("glint"), model("iris")).use { networks ->
            val p = assertNotNull(networks.glint(on, off))
            assertEquals(74.9985f, p[0], 0.001f)
            assertEquals(42.9918f, p[1], 0.001f)
            assertTrue(p[2] > 0.999f)
            val mask = assertNotNull(networks.iris(off))
            for ((label, n) in listOf(6473, 1329, 1817, 3096, 2645).withIndex()) {
                assertTrue(abs(mask.labels.count { it.toInt() == label } - n) <= 1)
            }
            assertEquals(1836.7856f, mask.iris.sum(), 0.1f)
            assertEquals(3410.3086f, mask.upperLid.sum(), 0.1f)
            assertEquals(0.99999f, mask.iris[48 * 160 + 79], 0.0001f)
            assertEquals(0.78969f, mask.upperLid[24 * 160 + 79], 0.0001f)
            assertNull(networks.iris(ByteArray(0)))
            assertNull(networks.glint(off, ByteArray(1)))
        }
    }
}
