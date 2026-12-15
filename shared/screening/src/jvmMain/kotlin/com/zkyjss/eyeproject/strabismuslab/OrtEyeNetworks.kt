package com.zkyjss.eyeproject.strabismuslab

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer

/** Android 与 JVM 回放使用同一实现。按进程复用模型，逐帧释放输入输出张量。 */
class OrtEyeNetworks(glintModel: ByteArray, irisModel: ByteArray) : EyeNetworks, Closeable {
    private val runtime = OrtEyeRuntime(glintModel, irisModel)
    private val model = ModelEyeNetworks(runtime)
    override fun glint(on: ByteArray, off: ByteArray) = model.glint(on, off)
    override fun iris(gray: ByteArray) = model.iris(gray)
    override fun close() = runtime.close()
}

private class OrtEyeRuntime(glint: ByteArray, iris: ByteArray) : EyeTensorRuntime, Closeable {
    private val environment = OrtEnvironment.getEnvironment()
    private val glintSession: OrtSession
    private val irisSession: OrtSession

    init {
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            glintSession = environment.createSession(glint, options)
            try {
                irisSession = environment.createSession(iris, options)
            } catch (error: Exception) {
                glintSession.close()
                throw error
            }
        }
    }

    override fun predict(iris: Boolean, input: FloatArray): FloatArray? = try {
        val session = if (iris) irisSession else glintSession
        val shape = longArrayOf(1, if (iris) 1L else 2L, 96, 160)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), shape).use { pixels ->
            session.run(mapOf("pixels" to pixels)).use { result ->
                (result[0] as OnnxTensor).value as FloatArray
            }
        }
    } catch (_: OrtException) {
        null
    }

    override fun close() {
        try {
            irisSession.close()
        } finally {
            glintSession.close()
        }
    }
}
