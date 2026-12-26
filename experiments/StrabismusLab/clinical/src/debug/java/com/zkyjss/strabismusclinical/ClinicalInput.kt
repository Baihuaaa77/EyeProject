package com.zkyjss.strabismusclinical

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import com.zkyjss.eyeproject.core.model.*
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** 仅用于独立 debug 包。两只合成眼完全没有映光，必须走拒判归档分支。 */
internal object ClinicalInput {
    fun configure(intent: android.content.Intent) {
        test = intent.getBooleanExtra("synthetic", false)
        distance = intent.getFloatExtra("distance", 33f)
    }
    var test = false
    var distance = 33f
    private var executor: ScheduledExecutorService? = null
    fun attach(receive: (FaceLandmarkFrame, Bitmap, Long, Double?, Boolean, Int) -> Unit): Boolean {
        if (!test) return false
        val bmp = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        val patch = NormalizedEyePatch(96, 1.45f, ByteArray(96 * 96) { 42 })
        val timer = Executors.newSingleThreadScheduledExecutor()
        executor = timer
        timer.scheduleAtFixedRate({
            val ms = SystemClock.elapsedRealtime()
            val diameter = 1170f / distance
            fun eye(label: String, x: Float) = EyeLandmarks(label, emptyList(), listOf(Point2f(x, 320f)), diameter, diameter)
            fun opt() = OpticalEyeMeasurement(null, null, diameter, 0f, 0f, null, irisVisibilityContrast = 25f, normalizedPatch = patch)
            val face = FaceMetrics(BoundingBox(10f, 10f, 470f, 610f), eye("LEFT", 335f), eye("RIGHT", 145f), opt(), opt())
            canvas.drawColor(android.graphics.Color.LTGRAY)
            canvas.drawCircle(145f, 320f, diameter * .5f, paint)
            canvas.drawCircle(335f, 320f, diameter * .5f, paint)
            canvas.drawRect((ms % 400).toFloat(), 8f, (ms % 400).toFloat() + 8, 20f, paint)
            receive(FaceLandmarkFrame(listOf(face), 480, 640, 0L, 1L, 25f, analysisElapsedRealtimeMs = ms),
                bmp, ms - 30, .02, true, 0)
        }, 0, 40, TimeUnit.MILLISECONDS)
        return true
    }
    fun detach() { executor?.shutdown(); executor = null }
}
