package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 真机灰度日志和显示事件可以脱离视频编码器独立复算。不从旧读数、校准或录像长度推测输入。 */
object LabFixedReplay {
    @Serializable
    private data class Patch(val size: Int, val halfRadius: Float, val gray8: String) {
        fun decode(): NormalizedEyePatch {
            require(size in 48..192 && halfRadius in 1.2f..2f)
            val data = Base64.decode(gray8)
            require(data.size == size * size)
            return NormalizedEyePatch(size, halfRadius, data)
        }
    }

    @Serializable
    private data class Row(
        val engineFrameIndex: Int, val hostTimeMs: Long, val stage: LabStage,
        val left: Patch?, val right: Patch?,
    )

    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun analyzeJson(summary: String, eyeJournal: String): String {
        val report = LabSessionReport.fromJson(summary)
        val plan = requireNotNull(report.fixedPlan)
        val begin = report.attempts.single { it.stage == LabStage.NEAR_FIXATION }
        require(begin.endMs - begin.startMs >= 8000 && begin.firstFrame != null)
        val rows = report.frames.filter { it.stage == LabStage.NEAR_FIXATION }
        val byIndex = rows.associateBy { it.index }
        require(byIndex.size == rows.size)
        val seen = mutableSetOf<Int>()
        val left = mutableListOf<GlintObservationFrame>()
        val right = mutableListOf<GlintObservationFrame>()
        for (line in eyeJournal.lineSequence()) {
            if (line.isBlank()) continue
            val raw = codec.decodeFromString<Row>(line)
            if (raw.stage != LabStage.NEAR_FIXATION) continue
            val f = byIndex.getValue(raw.engineFrameIndex)
            require(seen.add(f.index) && f.timestampMs == raw.hostTimeMs)
            if (!f.valid || f.timestampMs < begin.startMs) continue
            fun row(x: Float?, y: Float?, d: Float?, ear: Float?, contrast: Float?, p: Patch?): GlintObservationFrame? {
                if (x == null || y == null || d == null || p == null) return null
                val open = ear == null || ear >= .14f
                return GlintObservationFrame(
                    f.index, f.timestampMs / 1000.0, x.toDouble(), y.toDouble(), d * .5, f.distanceCm.toDouble(),
                    requireNotNull(f.exposureSec), open && (contrast ?: 0f) >= 8f && d >= 12f,
                    emptyList(), p.decode(), open,
                )
            }
            row(f.leftIrisX, f.leftIrisY, f.leftIrisDiameterPx, f.leftEar, f.leftVisibilityContrast, raw.left)?.let { left += it }
            row(f.rightIrisX, f.rightIrisY, f.rightIrisDiameterPx, f.rightEar, f.rightVisibilityContrast, raw.right)?.let { right += it }
        }
        require(seen == byIndex.keys)
        val events = report.displayEvents.filter { it.stage == LabStage.NEAR_FIXATION }.map { it.toDisplayEvent() }
        val review = LabFixedAnalysis.analyze(plan, report.cameraIntrinsics ?: LabCameraIntrinsics(),
            left.sortedBy { it.frameIndex }, right.sortedBy { it.frameIndex }, events,
            rows.mapNotNull { f -> f.sourceTimestampMs?.let { f.index to it } }.toMap(), begin.startMs)
        return codec.encodeToString(review)
    }
}
