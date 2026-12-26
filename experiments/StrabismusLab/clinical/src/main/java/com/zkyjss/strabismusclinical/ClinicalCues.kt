package com.zkyjss.strabismusclinical

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.*

/** 仅播本地短句，不申请麦克风，不更改系统音量。引导提示去抖，闪灯中途不震动。 */
internal class ClinicalCues(context: Context) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val pool = SoundPool.Builder().setMaxStreams(3)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
    private val sounds = listOf(R.raw.s1_guide, R.raw.s1_near, R.raw.s1_far, R.raw.s1_ready,
        R.raw.s1_pose, R.raw.s1_blue, R.raw.s1_one, R.raw.s1_two, R.raw.s1_pause,
        R.raw.eye_count, R.raw.eye_start, R.raw.eye_complete, R.raw.eye_warning)
        .associateWith { pool.load(context, it, 1) }
    private var speech = 0
    private var busyUntil = 0L
    private var lastHint = 0
    private var lastAt = 0L
    private fun play(sound: Int, volume: Float = 1f) =
        pool.play(sounds.getValue(sound), volume, volume, 1, 0, 1f)

    private fun tap(duration: Long = 24) {
        runCatching { vibrator?.vibrate(VibrationEffect.createOneShot(duration, 85)) }
    }
    private fun say(resource: Int) {
        if (speech != 0) pool.stop(speech)
        speech = play(resource)
        busyUntil = SystemClock.elapsedRealtime() + 2500
    }

    fun hush() {
        handler.removeCallbacksAndMessages(null)
        if (speech != 0) pool.stop(speech)
        speech = 0
        lastHint = 0
        busyUntil = 0
    }

    fun guide() {
        hush()
        lastHint = R.raw.s1_guide
        lastAt = SystemClock.elapsedRealtime()
        say(lastHint)
    }

    fun hint(text: String, ready: Boolean) {
        val clip = when {
            ready -> R.raw.s1_ready
            text.contains("后退") -> R.raw.s1_near
            text.contains("靠近") -> R.raw.s1_far
            text.contains("头部") -> R.raw.s1_pose
            else -> R.raw.s1_guide
        }
        val now = SystemClock.elapsedRealtime()
        handler.removeCallbacksAndMessages(null)
        if (clip == lastHint && now - lastAt < 6000) return
        if (ready) tap()
        handler.postDelayed({
            lastHint = clip
            lastAt = SystemClock.elapsedRealtime()
            say(clip)
        }, (busyUntil - now).coerceAtLeast(0))
    }

    fun begin() {
        hush()
        tap(34)
        play(R.raw.eye_count, .26f)
        say(R.raw.s1_blue)
    }
    fun tick() { tap(15); play(R.raw.eye_count, .20f) }
    fun startLight() { play(R.raw.eye_start, .30f) }
    fun saved(takes: Int, complete: Boolean) {
        hush()
        tap(if (complete) 46 else 32)
        play(if (complete) R.raw.eye_complete else R.raw.eye_warning, .40f)
        handler.postDelayed({
            say(if (!complete) R.raw.s1_pause else if (takes == 2) R.raw.s1_two else R.raw.s1_one)
        }, 360)
    }
    override fun close() { hush(); pool.release() }
}
