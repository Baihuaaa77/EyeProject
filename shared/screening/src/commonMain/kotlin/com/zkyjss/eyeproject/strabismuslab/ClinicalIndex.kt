package com.zkyjss.eyeproject.strabismuslab

import kotlinx.serialization.json.*

/** 两端均只从相机归档和医生登记创建列表，不读取预测文件。时间按手机本地时区显示。 */
class ClinicalIndex {
    private class Attempt(val name: String, val taken: Long, val take: Int, val saved: Boolean, val reference: String)
    private val groups = mutableMapOf<String, MutableList<Attempt>>()

    fun add(folder: String, metadata: String, status: String, hasSeal: Boolean) {
        val match = pattern.matchEntire(folder) ?: return
        val id = match.groupValues[1]
        val glasses = match.groupValues[2] == "glasses"
        val meta = parse(metadata)
        val state = parse(status)
        val take = (meta?.get("take") as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..2 } ?: 0
        val saved = hasSeal && take > 0 && state != null && state["sampleId"] == JsonPrimitive(folder) &&
            state["take"] == JsonPrimitive(take) && state["complete"] == JsonPrimitive(true)
        val spct = ClinicalSpct.restore(metadata, id, glasses)
        val description = when {
            meta == null || meta["sampleId"] != JsonPrimitive(folder) -> "记录待核对"
            "spct" !in meta -> "SPCT 未登记"
            spct == null -> "SPCT 待核对"
            spct.skipped -> "SPCT 已跳过"
            else -> "水平 " + show(spct.horizontal, spct.hAmount) + "     垂直 " + show(spct.vertical, spct.vAmount)
        }
        groups.getOrPut(id) { mutableListOf() }.add(
            Attempt(folder, match.groupValues[3].toLong(), take, saved, description)
        )
    }

    private fun parse(text: String) = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()

    private fun show(direction: String, value: String) = when (direction) {
        "0" -> "0Δ"
        "未测" -> direction
        else -> "$direction ${value}Δ"
    }

    fun rows(): List<ClinicalRecord> = groups.map { (id, attempts) ->
        val items = attempts.sortedBy { it.taken }
        val count = items.filter { it.saved }.map { it.take }.distinct().size
        val reference = items.map { it.reference }.distinct().singleOrNull() ?: "SPCT 待核对"
        val wear = items.map { if ("_glasses_" in it.name) "戴镜" else "裸眼" }.distinct().singleOrNull() ?: "佩镜待核对"
        ClinicalRecord(id, wear, count, reference, items.map { it.name }, items.map {
            ClinicalAttempt(it.taken, if (it.saved) "第 ${it.take} 条" else "未完成")
        })
    }.sortedByDescending { it.attempts.last().timeMs }

    private val pattern = Regex("""(S1-[A-F0-9]{4}-[0-9]{4})_33cm_(bare|glasses)_([0-9]{13})""")
}

class ClinicalAttempt(val timeMs: Long, val label: String)
class ClinicalRecord(
    val subject: String, val wear: String, val count: Int, val reference: String,
    val folders: List<String>, val attempts: List<ClinicalAttempt>,
)
