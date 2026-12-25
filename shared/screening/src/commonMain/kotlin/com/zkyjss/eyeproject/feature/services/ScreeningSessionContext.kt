package com.zkyjss.eyeproject.feature.services

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * 一次自测的上下文边界。
 *
 * 运行中的引擎状态仍然由各自状态机持有，这个对象只负责给状态机提供稳定的
 * 会话编号、生命周期事件和轻量检查点。检查点不包含原始视频，只保存恢复和
 * 研究审计所需的阶段、质量摘要与事件尾部。
 */
internal class ScreeningSessionContext(
    private val platform: ScreeningPlatform,
    private val scope: CoroutineScope,
    private val kind: String,
    val sessionId: String = newScreeningSessionId(kind, platform.epochMs()),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val events = ArrayDeque<SessionContextEvent>()
    private var sequence = 0L
    private var writeJob: Job? = null

    fun record(
        type: String,
        phase: String,
        status: String,
        reason: String? = null,
        fields: Map<String, Any?> = emptyMap(),
    ) {
        val event = SessionContextEvent(
            sequence = ++sequence,
            type = type,
            phase = phase,
            status = status,
            reason = reason,
            atMs = platform.epochMs(),
        )
        events.addLast(event)
        while (events.size > MAX_EVENTS) events.removeFirst()
        val payload = RecordObject().apply {
            put("schemaVersion", CHECKPOINT_SCHEMA_VERSION)
            put("sessionId", sessionId)
            put("kind", kind)
            put("phase", phase)
            put("status", status)
            put("reason", reason ?: RecordObject.NULL)
            put("updatedAtMs", event.atMs)
            put("events", RecordArray(events.map { it.toRecordObject() }))
            put("context", RecordObject(fields))
        }.toString()
        // 事件写入不阻塞相机和 UI。平台端使用原子替换，崩溃时最多丢最后一次检查点。
        enqueue { platform.saveCheckpoint(sessionId, payload) }
    }

    fun clear() {
        enqueue { platform.clearCheckpoint(sessionId) }
    }

    private fun enqueue(action: suspend () -> Unit) {
        val previous = writeJob
        writeJob = scope.launch(dispatcher) {
            previous?.join()
            action()
        }
    }

    private data class SessionContextEvent(
        val sequence: Long,
        val type: String,
        val phase: String,
        val status: String,
        val reason: String?,
        val atMs: Long,
    ) {
        fun toRecordObject() = RecordObject().apply {
            put("sequence", sequence)
            put("type", type)
            put("phase", phase)
            put("status", status)
            put("reason", reason ?: RecordObject.NULL)
            put("atMs", atMs)
        }
    }

    private companion object {
        const val CHECKPOINT_SCHEMA_VERSION = 1
        const val MAX_EVENTS = 64
    }
}

internal fun newScreeningSessionId(kind: String, epochMs: Long): String =
    "$kind-$epochMs-${Random.nextLong().toString().replace('-', '0')}"
