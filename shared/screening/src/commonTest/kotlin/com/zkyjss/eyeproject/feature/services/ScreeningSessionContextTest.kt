package com.zkyjss.eyeproject.feature.services

import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 会话检查点只保留有限的生命周期尾部，并按写入顺序交给平台。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreeningSessionContextTest {
    private class Platform : ScreeningPlatform {
        val checkpoints = mutableListOf<String>()
        val cleared = mutableListOf<String>()
        override val display = DisplayGeometry(400, 800, 160f, 160f)
        override fun nowMs() = 1_000L
        override fun epochMs() = 1_700_000_000_000L
        override fun cameraGeometry(width: Int, height: Int) = CameraGeometry(width, height, 400f)
        override fun startCamera(onFrame: (FaceLandmarkFrame) -> Unit, onError: (Throwable) -> Unit) = Unit
        override fun stopCamera() = Unit
        override fun startLight(onLux: (Float) -> Unit) = false
        override suspend fun saveRecord(name: String, json: String) = Unit
        override suspend fun compareHistory(state: ScreeningState, assessment: ScreeningAssessment) = emptyList<String>()
        override suspend fun saveCheckpoint(sessionId: String, json: String) { checkpoints += json }
        override suspend fun clearCheckpoint(sessionId: String) { cleared += sessionId }
    }

    @Test
    fun sessionIdContainsKindAndEpoch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val platform = Platform()
        val context = ScreeningSessionContext(platform, backgroundScope, "dry-eye", dispatcher = dispatcher)

        assertTrue(context.sessionId.startsWith("dry-eye-1700000000000-"))
        assertFalse(context.sessionId.endsWith("-"))
    }

    @Test
    fun checkpointKeepsOnlyLast64EventsAndClearIsOrdered() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val platform = Platform()
        val scope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + dispatcher)
        val context = ScreeningSessionContext(platform, scope, "screening", dispatcher = dispatcher)

        repeat(70) { index ->
            context.record("FRAME", "TEST", "OK", fields = mapOf("index" to index))
        }
        context.clear()
        runCurrent()

        assertEquals(70, platform.checkpoints.size)
        assertEquals(1, platform.cleared.size)
        assertTrue(platform.checkpoints.last().contains("\"sequence\":70"))
        assertTrue(platform.checkpoints.last().contains("\"sequence\":7"))
        assertFalse(platform.checkpoints.last().contains("\"sequence\":6,"))
        assertEquals(context.sessionId, platform.cleared.single())
        scope.cancel()
    }
}
