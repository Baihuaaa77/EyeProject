package com.zkyjss.eyeproject.core.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaExtractor
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 无标注原片。只有相机线程提交画面，最多借两幅缓存，所有 EGL 操作都在同一个线程。 */
class OpticalVideoWriter(private val file: File) {
    data class Entry(val frameIndex: Int, val hostMs: Long, val ptsUs: Long)
    data class Summary(val frames: List<Entry>, val width: Int, val height: Int, val issue: String)

    private val queue = Executors.newSingleThreadExecutor()
    private val available = ArrayBlockingQueue<Bitmap>(2)
    private val sent = linkedMapOf<Long, Entry>()
    private var allocated = 0
    private var origin = -1L
    private var egl: DiagnosticEgl? = null
    private var encoder: DiagnosticVideoEncoder? = null
    private var prepared = false
    @Volatile private var failure = ""

    /** 只初始化编码器，不将引导、倒计时画面或补造的首帧写入原片。 */
    fun prepare(width: Int, height: Int) {
        if (prepared) return
        prepared = true
        queue.execute {
            runCatching {
                val gl = DiagnosticEgl().also { egl = it }
                for (limit in listOf(maxOf(width, height), 1920, 1280).distinct()) {
                    if (limit > maxOf(width, height)) continue
                    val scale = limit.toDouble() / maxOf(width, height)
                    val w = (width * scale).toInt() / 2 * 2
                    val h = (height * scale).toInt() / 2 * 2
                    val bitrate = (w * h * 5).coerceIn(8_000_000, 40_000_000)
                    encoder = runCatching { DiagnosticVideoEncoder(file, w, h, bitrate, gl, 30) }.getOrNull()
                    if (encoder != null) break
                }
                check(encoder != null)
            }.onFailure { failure = "ENCODER_INIT" }
        }
    }

    fun append(bitmap: Bitmap, frameIndex: Int, hostMs: Long) {
        if (failure.isNotEmpty()) return
        prepare(bitmap.width, bitmap.height)
        if (origin < 0) origin = hostMs
        val pts = hostMs - origin
        val copy = available.poll() ?: if (allocated < 2) {
            allocated++
            Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        } else available.poll(500, TimeUnit.MILLISECONDS)
        if (copy == null || copy.width != bitmap.width || copy.height != bitmap.height) {
            failure = "ENCODER_BACKPRESSURE_OR_SIZE"
            return
        }
        Canvas(copy).drawBitmap(bitmap, null, android.graphics.Rect(0, 0, copy.width, copy.height), null)
        queue.execute {
            try {
                requireNotNull(encoder).append(copy, pts)
                sent[pts * 1000L] = Entry(frameIndex, hostMs, pts * 1000L)
            } catch (_: Exception) {
                failure = "ENCODER_APPEND"
            } finally {
                available.offer(copy)
            }
        }
    }

    /** 逐个核实封装后的 PTS。任何未写入或无法匹配的帧都必须在归档中留痕。 */
    fun finish(): Summary {
        val closed = queue.submit<Summary> {
            runCatching { encoder?.close() }.onFailure { failure = "ENCODER_CLOSE" }
            runCatching { egl?.close() }
            available.forEach { it.recycle() }
            available.clear()
            val entries = mutableListOf<Entry>()
            if (sent.isNotEmpty()) {
                val reader = MediaExtractor()
                try {
                    reader.setDataSource(file.absolutePath)
                    reader.selectTrack(0)
                    while (reader.sampleTime >= 0) {
                        val pts = reader.sampleTime
                        val entry = sent.remove(pts)
                        if (entry == null) { failure = "UNKNOWN_PTS"; break }
                        entries.add(entry)
                        if (!reader.advance()) break
                    }
                    if (sent.isNotEmpty()) failure = "MISSING_FRAME"
                } catch (_: Exception) {
                    failure = "MP4_INDEX"
                } finally {
                    reader.release()
                }
            }
            Summary(entries, encoder?.width ?: 0, encoder?.height ?: 0, failure)
        }
        queue.shutdown()
        return closed.get(12, TimeUnit.SECONDS)
    }
}
