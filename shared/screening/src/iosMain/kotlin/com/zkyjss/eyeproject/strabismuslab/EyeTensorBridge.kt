@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.zkyjss.eyeproject.strabismuslab

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.memcpy

/** 一次复制整块输入，避免 Swift 按像素访问 KotlinFloatArray。 */
object EyeTensorBridge {
    fun write(input: FloatArray, destination: CPointer<FloatVar>) {
        if (input.isEmpty()) return
        input.usePinned { memcpy(destination, it.addressOf(0), input.size.toULong() * 4uL) }
    }
}
