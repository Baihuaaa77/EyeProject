package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.EyeRegion
import com.zkyjss.eyeproject.feature.services.reportable
import java.io.DataInputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** 仅在显式指定本地目录时回放。输入由 tools/prepare_near_replay.py 生成，严禁提交原始影像。 */
class NearVideoReplayTest {
    private fun model(name: String) =
        checkNotNull(javaClass.getResourceAsStream("/$name.onnx")).use { it.readBytes() }

    private data class Eye(val x: Float, val y: Float, val d: Float, val crop: EyeRegion, val open: Boolean)

    private fun DataInputStream.eye(): Eye {
        val x = readFloat()
        val y = readFloat()
        val d = readFloat()
        val u = readInt()
        val v = readInt()
        val open = readBoolean()
        val pixels = ByteArray(EyeRegion.WIDTH * EyeRegion.HEIGHT)
        readFully(pixels)
        return Eye(x, y, d, EyeRegion(u, v, 0.5f, pixels), open)
    }

    @Test fun replayLocalVideos() {
        val folder = System.getenv("EYE_NEAR_REPLAY")?.let(::File) ?: return
        val files = folder.listFiles().orEmpty().filter { it.extension == "near" }.sortedBy { it.name }
        assertTrue(files.isNotEmpty())
        OrtEyeNetworks(model("glint"), model("iris")).use { net ->
            for (file in files) DataInputStream(file.inputStream().buffered()).use { input ->
                val start = input.readLong()
                val focal = input.readDouble()
                val ticks = List(input.readInt().also { require(it in 1..64) }) {
                    SymmetricDisplayTick(input.readLong(), input.readInt(), input.readInt())
                }
                val frames = List(input.readInt().also { require(it in 24..1000) }) {
                    val ms = input.readLong()
                    val cm = input.readFloat()
                    val exposure = input.readDouble()
                    val l = input.eye()
                    val r = input.eye()
                    SymmetricObsFrame(ms, cm, exposure, -1f, 2160, 3840, l.x, l.y, l.d, l.crop, l.open,
                        r.x, r.y, r.d, r.crop, r.open)
                }
                check(input.read() == -1)
                val stage = SymmetricDualCodeAnalyzer.analyzeStage(frames, ticks, start,
                    LabCameraIntrinsics(focal, focal, 1080.0, 1920.0), false, net)
                println("REPLAY ${file.name} frames=${frames.size} effective=${stage?.effectiveFrames} grouping=${stage?.lagMs}")
                // 可选的同次遮盖零位只用于校准已解算的眼位，绝不参与选点、配准或验码。
                val calibration = File(folder, file.nameWithoutExtension + ".zero")
                if (calibration.exists() && stage != null) {
                    val z = calibration.readText().trim().split(" ").map { it.toDouble() }
                    val calibrated = stage.calibrate(HorizontalZero(z[0], z[1], z[2]))
                    println("REPLAY reportable=${calibrated.reportable()} consistent=${calibrated.horizontalConsistent}")
                }
                fun report(s: SymmetricEyeSolution) {
                    println("REPLAY code=${s.codeVerified} spatial=${s.spatialVerified} lag=${s.verificationLagMs} " +
                        "r=${s.trainR} held=${s.heldOutR} wrong=${s.maxWrongR} local=${s.localBackground}")
                }
                stage?.let { report(it.left); report(it.right) }
            }
        }
    }
}
