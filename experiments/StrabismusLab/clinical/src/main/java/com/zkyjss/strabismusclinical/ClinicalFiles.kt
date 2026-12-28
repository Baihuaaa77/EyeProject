package com.zkyjss.strabismusclinical

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import com.zkyjss.eyeproject.strabismuslab.ClinicalIndex
import java.io.OutputStream
import com.zkyjss.eyeproject.core.camera.OpticalVideoWriter
import com.zkyjss.eyeproject.core.camera.CameraController.OpticalMetadata
import com.zkyjss.eyeproject.core.camera.CameraIntrinsicsProvider.Geometry
import com.zkyjss.eyeproject.strabismuslab.ClinicalRun
import com.zkyjss.eyeproject.strabismuslab.ClinicalS1
import com.zkyjss.eyeproject.strabismuslab.ClinicalSpct
import com.zkyjss.eyeproject.strabismuslab.SpctInput
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class Visit(
    val subject: String,
    val glasses: Boolean? = null,
    val completed: Int = 0,
    val attempted: Boolean = false,
    val archived: Int = 0,
    val spct: SpctInput? = ClinicalSpct.blank(),
)

/** 每次尝试一个新目录。以落盘的完成标记恢复进度，拒判和成功不分组。 */
internal class ClinicalFiles(private val context: Context) {
    private val root = File(context.filesDir, "ClinicalS1").apply { check(isDirectory || mkdirs()) }
    private val prefs = context.getSharedPreferences("s1", Context.MODE_PRIVATE)
    private val site = prefs.getString("site", null) ?: UUID.randomUUID().toString().take(4).uppercase().also {
        check(prefs.edit().putString("site", it).commit())
    }

    fun visit(): Visit {
        val subject = ClinicalS1.subject(site, prefs.getInt("number", 1))
        val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        val current = dirs.filter { it.name.startsWith(subject + "_") }.sortedBy { it.name }
        val saved = current.mapNotNull { dir ->
            runCatching {
                val status = JSONObject(File(dir, "capture_status.json").readText())
                if (status.getBoolean("complete") && File(dir, "SHA256SUMS").isFile &&
                    status.getString("sampleId") == dir.name) status.getInt("take") else null
            }.getOrNull()
        }.toSet()
        val completed = if (1 !in saved) 0 else if (2 !in saved) 1 else 2
        val glasses = current.firstOrNull()?.name?.contains("_glasses_")
        val spct = if (glasses == null) ClinicalSpct.blank() else current.firstNotNullOfOrNull { dir ->
            runCatching {
                ClinicalSpct.restore(File(dir, "dataset_meta.json").readText(), subject, glasses)
            }.getOrNull()
        }
        return Visit(subject, glasses, completed, current.isNotEmpty(), dirs.size, spct)
    }

    fun advance(): Visit {
        val next = prefs.getInt("number", 1) + 1
        check(next <= 9999 && prefs.edit().putInt("number", next).commit())
        return visit()
    }

    fun enoughSpace() = root.usableSpace > 256L * 1024 * 1024

    fun start(run: ClinicalRun): ClinicalArchive {
        val dir = File(root, run.sampleId)
        check(run.sampleId.isNotEmpty() && dir.mkdir())
        dir.write("dataset_meta.json", run.metadata())
        return ClinicalArchive(dir)
    }

    fun records() = ClinicalIndex().apply {
        requireNotNull(root.listFiles()).filter { it.isDirectory }.forEach { dir ->
            fun read(file: String) = File(dir, file).let { if (it.isFile) it.readText() else "" }
            add(dir.name, read("dataset_meta.json"), read("capture_status.json"), File(dir, "SHA256SUMS").isFile)
        }
    }.rows()

    // 仅对分享副本授予临时读取权，禁止暴露原始目录。
    fun share(names: Set<String>): Uri {
        val cache = File(context.cacheDir, "clinical-share")
        check(cache.isDirectory || cache.mkdirs())
        val now = System.currentTimeMillis()
        cache.listFiles()?.filter { it.isFile && now - it.lastModified() > 86400000L }?.forEach { it.delete() }
        val dirs = requireNotNull(root.listFiles()).filter { it.isDirectory && it.name in names }
        check(dirs.size == names.size)
        val file = File(cache, "ClinicalS1-$now.zip")
        try {
            writeZip(file.outputStream(), dirs)
            return FileProvider.getUriForFile(context, context.packageName + ".share", file)
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }

    /** Android 系统保存面板由医生指定本地目录，不索取共享存储读写权限。 */
    fun export(uri: Uri) {
        val dirs = requireNotNull(root.listFiles()).filter { it.isDirectory }.sortedBy { it.name }
        writeZip(requireNotNull(context.contentResolver.openOutputStream(uri, "wt")), dirs)
    }

    private fun writeZip(output: OutputStream, dirs: List<File>) {
        ZipOutputStream(output.buffered()).use { zip ->
            check(dirs.isNotEmpty())
            zip.setLevel(1)
            dirs.forEach { dir ->
                requireNotNull(dir.listFiles()).filter { it.isFile }.sortedBy { it.name }.forEach { file ->
                    zip.putNextEntry(ZipEntry("ClinicalS1/${dir.name}/${file.name}"))
                    file.inputStream().use { it.copyTo(zip, 128 * 1024) }
                    zip.closeEntry()
                }
            }
        }
    }
}

private fun File.write(name: String, text: String) {
    val output = File(this, name)
    FileOutputStream(output).use {
        it.write(text.toByteArray())
        it.fd.sync()
    }
}

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(128 * 1024)
    inputStream().use {
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal class ClinicalArchive(private val dir: File) {
    private val video = OpticalVideoWriter(File(dir, "original.mp4"))
    private val eyes = File(dir, "eye_patches.jsonl").bufferedWriter()
    private val captureAudit = mutableMapOf<Int, JSONObject>()
    private var count = 0
    private var issue = ""
    fun prepare(w: Int, h: Int) = video.prepare(w, h)

    fun append(
        image: Bitmap, index: Int, ms: Long, patch: String, timing: CaptureClock,
        geometry: Geometry?, capture: OpticalMetadata,
    ) {
        captureAudit[index] = JSONObject().apply {
            put("sensorTimestampMs", timing.rawMs)
            put("sensorTimebase", timing.basis)
            put("timebaseOffsetMs", timing.sourceMs?.minus(timing.rawMs) ?: JSONObject.NULL)
            put("cameraId", geometry?.cameraId)
            put("focalLengthMm", geometry?.focalLengthMm?.toDouble())
            put("focalLengthPx", geometry?.focalLengthPx?.toDouble())
            put("focalLengthReported", capture.focalMm?.let { it.isFinite() && it > 0 } == true)
            put("cropRegion", capture.crop?.flattenToString())
        }
        runCatching {
            eyes.appendLine(patch)
            eyes.flush()
            count++
        }.onFailure { issue = "PATCH_WRITE" }
        runCatching { video.append(image, index, ms) }.onFailure { issue = "VIDEO_WRITE" }
    }

    fun finish(run: ClinicalRun): Boolean {
        runCatching { eyes.close() }.onFailure { issue = "PATCH_CLOSE" }
        val videoInfo = runCatching { video.finish() }.getOrElse {
            OpticalVideoWriter.Summary(emptyList(), 0, 0, "VIDEO_CLOSE")
        }
        if (videoInfo.issue.isNotEmpty()) issue = videoInfo.issue
        val report = requireNotNull(run.report)
        dir.write("session_summary.json", report.toJson(false))
        dir.write("frames.jsonl", report.toFramesJsonl())
        dir.write("frames.csv", report.toFramesCsv())
        dir.write("display_events.jsonl", report.toDisplayEventsJsonl())
        var paired = 0
        val ledger = buildString {
            for ((i, src) in videoInfo.frames.withIndex()) {
                val json = run.videoRow(i, src.frameIndex, src.hostMs, src.ptsUs)
                if (json == null) { issue = "VIDEO_PAIRING"; break }
                appendLine(JSONObject(json).put("camera2", captureAudit[src.frameIndex]).toString())
                paired++
            }
        }
        dir.write("video_frames.jsonl", ledger)
        val status = run.status(paired, count, videoInfo.width, videoInfo.height, issue)
        dir.write("capture_status.json", status)
        val sums = requireNotNull(dir.listFiles()).filter { it.isFile }.sortedBy { it.name }
            .joinToString("") { it.sha256() + "  " + it.name + "\n" }
        dir.write("SHA256SUMS", sums)
        return JSONObject(status).getBoolean("complete")
    }
}
