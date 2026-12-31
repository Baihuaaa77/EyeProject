package com.zkyjss.eyeproject.strabismuslab

/** 3B 的原始五类标签及加权所需概率。背景、巩膜、虹膜、上睑、下睑依次为 0..4。 */
class EyeMask(val labels: ByteArray, val iris: FloatArray, val upperLid: FloatArray)

/** 灰度图均为 160×96，按行排列。两眼可并行推理，每次调用独立持有张量。推理不可用或输出异常时返回 null。 */
interface EyeNetworks {
    fun iris(gray: ByteArray): EyeMask?
    fun glint(on: ByteArray, off: ByteArray): FloatArray?
}

/** 平台只运行本地模型，不重复实现归一化、分割和映光解码。 */
interface EyeTensorRuntime {
    fun predict(iris: Boolean, input: FloatArray): FloatArray?
}

class ModelEyeNetworks(private val runtime: EyeTensorRuntime) : EyeNetworks {
    private companion object {
        const val PIXELS = 160 * 96
    }

    override fun iris(gray: ByteArray): EyeMask? {
        if (gray.size != PIXELS) return null
        // 与实验 iris_input 的线性分位数插值一致，直方图避免逐帧排序。
        val counts = IntArray(256)
        for (b in gray) counts[b.toInt() and 255]++
        fun valueAt(index: Int): Int {
            var remaining = index
            for (i in counts.indices) {
                remaining -= counts[i]
                if (remaining < 0) return i
            }
            return 255
        }
        fun percentile(p: Int): Float {
            val rank = (PIXELS - 1) * p
            val a = valueAt(rank / 100)
            val b = valueAt(rank / 100 + 1)
            return a + (b - a) * (rank % 100) / 100f
        }
        val low = percentile(5)
        val range = maxOf(25f, percentile(95) - low)
        val scaled = FloatArray(PIXELS) { (((gray[it].toInt() and 255) - low) / range).coerceIn(0f, 1f) }
        val output = runtime.predict(true, scaled) ?: return null
        if (output.size != 3 * PIXELS) return null
        val labels = ByteArray(PIXELS)
        for (i in labels.indices) {
            if (output[i] !in 0f..4f || output[i + PIXELS] !in 0f..1f || output[i + 2 * PIXELS] !in 0f..1f) return null
            labels[i] = output[i].toInt().toByte()
        }
        return EyeMask(labels, output.copyOfRange(PIXELS, 2 * PIXELS), output.copyOfRange(2 * PIXELS, 3 * PIXELS))
    }

    override fun glint(on: ByteArray, off: ByteArray): FloatArray? {
        if (on.size != PIXELS || off.size != PIXELS) return null
        val pixels = FloatArray(2 * PIXELS)
        for (i in on.indices) {
            pixels[i] = (on[i].toInt() and 255) / 255f
            pixels[PIXELS + i] = (off[i].toInt() and 255) / 255f
        }
        return runtime.predict(false, pixels)?.takeIf {
            it.size == 3 && it[0] in 0f..159.001f && it[1] in 0f..95.001f && it[2] in 0f..1f
        }
    }
}
