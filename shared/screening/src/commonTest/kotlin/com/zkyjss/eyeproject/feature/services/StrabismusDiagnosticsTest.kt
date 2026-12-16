package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import kotlinx.serialization.json.*
import kotlin.test.*

/** 失败帧与原始时钟必须可追溯，退出和重测不能串会话。 */
class StrabismusDiagnosticsTest {
    @Test fun opticalTimeUsesSourceClockAndPreservesHelpPause() {
        val frame = FaceLandmarkFrame(emptyList(), 640, 480, 9000, 12, 15f,
            analysisElapsedRealtimeMs = 5000, sourceTimestampMs = 4952, exposureSec = 0.020)
        assertEquals(4952L, frame.opticalTimeMs(5000))
        val adjusted = frame.copy(analysisElapsedRealtimeMs = 4000)
        assertEquals(3952L, adjusted.opticalTimeMs(4000))
        assertNull(adjusted.copy(sourceTimestampMs = null).opticalTimeMs(4000))
        assertNull(adjusted.copy(sourceTimestampMs = 5001).opticalTimeMs(4000))
        assertNull(adjusted.copy(sourceTimestampMs = 1345).opticalTimeMs(4000))

        val platform = Platform()
        val audit = StrabismusDiagnostics(platform)
        audit.start()
        audit.reportLight(ScreeningStep.FIXATION, 3750, 1, true, 2)
        audit.reportLight(ScreeningStep.FIXATION, 3875, 2, true, 1)
        audit.reportLight(ScreeningStep.FIXATION, 3876, 2, true, 1)
        audit.reportLight(ScreeningStep.FIXATION, 3990, 3, false, 0)
        audit.frame(adjusted, ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.FIXATION),
            false, false, true, 4000, stageStartMs = 3500, focalLengthPx = 500f, dualBuffered = true,
            distanceScale = 1.08f, distanceIrisDiameterPx = 18.5f)
        val lights = platform.rows.filter { it["event"]!!.jsonPrimitive.content == "light" }
        assertEquals(listOf(3750L, 3875L, 3990L), lights.map { it["lightRenderTimeMs"]!!.jsonPrimitive.long })
        val row = platform.rows.last()
        assertEquals(5000L, row["captureTimeMs"]!!.jsonPrimitive.long)
        assertEquals(5000L, row["callbackTimeMs"]!!.jsonPrimitive.long)
        assertEquals(3500L, row["stageStartMs"]!!.jsonPrimitive.long)
        assertEquals(500f, row["focalLengthPx"]!!.jsonPrimitive.float)
        assertEquals(1.08f, row["distanceScale"]!!.jsonPrimitive.float)
        assertEquals(18.5f, row["distanceIrisDiameterPx"]!!.jsonPrimitive.float)
        assertTrue(row["dualBuffered"]!!.jsonPrimitive.boolean)
        assertEquals(4952L, row["sourceTimestampMs"]!!.jsonPrimitive.long)
        assertEquals(3952L, row["opticalTimeMs"]!!.jsonPrimitive.long)
        assertEquals(4000L, row["sessionTimeMs"]!!.jsonPrimitive.long)
        assertEquals(0.020, row["exposureSec"]!!.jsonPrimitive.double)
        assertEquals(0.020, row["effectiveExposureSec"]!!.jsonPrimitive.double)
        assertEquals(2, row["lightChip"]!!.jsonPrimitive.int)
        assertEquals(1, row["lightSlot"]!!.jsonPrimitive.int)
    }
    private class Platform : ScreeningPlatform {
        val rows = mutableListOf<JsonObject>()
        override val display = DisplayGeometry(1080, 2400, 400f, 400f)
        override fun nowMs() = 1000L
        override fun epochMs() = 2000L
        override fun cameraGeometry(width: Int, height: Int) = CameraGeometry(width, height, 500f)
        override fun startCamera(onFrame: (FaceLandmarkFrame) -> Unit, onError: (Throwable) -> Unit) = Unit
        override fun stopCamera() = Unit
        override fun startLight(onLux: (Float) -> Unit) = false
        override suspend fun saveRecord(name: String, json: String) = Unit
        override suspend fun compareHistory(state: ScreeningState, assessment: ScreeningAssessment) = emptyList<String>()
        override fun diagnosticEvent(json: String) { rows += Json.parseToJsonElement(json).jsonObject }
    }
    @Test fun rejectedFrameKeepsSourceClockAndNullIrisInput() {
        val platform = Platform(); val audit = StrabismusDiagnostics(platform)
        audit.start(); val id = audit.sessionId; audit.start()
        val source = FaceLandmarkFrame(emptyList(), 640, 480, 9000, 12, 15f, analysisElapsedRealtimeMs = 5000)
        val adjusted = source.copy(analysisElapsedRealtimeMs = 4000)
        audit.reportLight(ScreeningStep.FIXATION, 4000, 1, false)
        audit.reportLight(ScreeningStep.FIXATION, 4500, 2, true) // 后来的亮点不能倒灌到更早的相机帧
        audit.frame(adjusted, ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.FIXATION),
            false, false, true, 4000)
        audit.finish("中途退出"); audit.finish("重复结束")
        assertEquals(3, platform.rows.size)
        val frame = platform.rows[1]
        assertEquals(5000, frame["captureTimeMs"]!!.jsonPrimitive.long)
        assertEquals(4000, frame["sessionTimeMs"]!!.jsonPrimitive.long)
        assertEquals(JsonNull, frame["opticalTimeMs"])
        assertTrue(frame["reasons"]!!.jsonArray.any { it.jsonPrimitive.content.contains("源帧时间不可用") })
        assertEquals(JsonNull, frame["inputLeft"])
        assertEquals(1, frame["lightChip"]!!.jsonPrimitive.int)
        assertFalse(frame["targetVisible"]!!.jsonPrimitive.boolean)
        assertEquals("white", frame["targetColor"]!!.jsonPrimitive.content)
        assertTrue(frame["reasons"]!!.jsonArray.any { it.jsonPrimitive.content == "无可用的睁眼虹膜位置" })
        assertEquals(id, platform.rows.last()["sessionId"]!!.jsonPrimitive.content)
        audit.start(); assertNotEquals(id, audit.sessionId)
    }
    @Test fun renderedTargetIsAuditedEvenWhenFormalAcquisitionIsInterrupted() {
        val platform = Platform(); val audit = StrabismusDiagnostics(platform); audit.start()
        audit.reportTarget(ScreeningStep.PURSUIT, 108f, 240f, 1000)
        audit.reportTarget(ScreeningStep.PURSUIT, 972f, 2160f, 2000)
        val frame = FaceLandmarkFrame(emptyList(), 640, 480, 1500, 0, 10f, analysisElapsedRealtimeMs = 1500)
        audit.frame(frame, ScreeningState(kind = ScreeningKind.STRABISMUS, step = ScreeningStep.PURSUIT, stabilityInterrupted = true),
            false, false, false, 1500)
        val row = platform.rows.last()
        assertEquals(0.1f, row["target"]!!.jsonArray[0].jsonPrimitive.float)
        assertEquals(0.1f, row["target"]!!.jsonArray[1].jsonPrimitive.float)
        assertEquals(1000, row["targetRenderTimeMs"]!!.jsonPrimitive.long)
        assertFalse(row["valid"]!!.jsonPrimitive.boolean)
    }
    @Test fun recordDeepLinkSurvivesBothCatalogFormats() {
        val record = """{"kind":"STRABISMUS","diagnosticSessionId":"strabismus_2000_0","assessment":{"riskLevel":"UNKNOWN"}}"""
        val parsed = LocalRecordCatalog.entry("strabismus_2000.json", record)!!
        assertEquals("strabismus_2000_0", parsed.diagnosticSessionId)
        val bridge = Json.parseToJsonElement(LocalRecordCatalog.entryJson(parsed.fileName, record)!!).jsonObject
        assertEquals(parsed.diagnosticSessionId, bridge["diagnosticSessionId"]!!.jsonPrimitive.content)
        assertNull(LocalRecordCatalog.entry("strabismus_1.json", """{"kind":"STRABISMUS"}""")!!.diagnosticSessionId)
    }
}
