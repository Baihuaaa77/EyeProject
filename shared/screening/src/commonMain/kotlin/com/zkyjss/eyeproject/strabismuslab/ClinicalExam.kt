package com.zkyjss.eyeproject.strabismuslab

import kotlinx.serialization.json.*

/** 每个编号一份医生记录。只写入归档，光学引擎无法读取。 */
class SpctInput internal constructor(
    val horizontal: String, val hAmount: String, val vertical: String, val vAmount: String,
) {
    val empty get() = horizontal.isEmpty() && vertical.isEmpty() && hAmount.isEmpty() && vAmount.isEmpty()
    val ready get() = empty || (valid(false, horizontal, hAmount) && valid(true, vertical, vAmount))
    val skipped get() = empty || (horizontal == "未测" && vertical == "未测")

    private fun valid(isVertical: Boolean, direction: String, amount: String): Boolean = when (direction) {
        "未测" -> amount.isEmpty()
        "0" -> amount == "0"
        "内", "外" -> !isVertical && positive(amount)
        "右高", "左高" -> isVertical && positive(amount)
        else -> false
    }

    private fun positive(value: String) =
        value.matches(Regex("""[0-9]{1,3}(\.[0-9]{1,2})?""")) && value.toDouble() > 0

    fun choose(isVertical: Boolean, direction: String): SpctInput {
        val current = if (isVertical) vAmount else hAmount
        val text = when (direction) {
            "未测" -> ""
            "0" -> "0"
            else -> current.takeUnless { it == "0" }.orEmpty()
        }
        return updated(isVertical, direction, text)
    }

    fun enter(isVertical: Boolean, text: String): SpctInput {
        val value = text.trim().replace(',', '.').replace('。', '.')
        return updated(isVertical, if (isVertical) vertical else horizontal, value)
    }

    private fun updated(isVertical: Boolean, direction: String, text: String) =
        if (isVertical) SpctInput(horizontal, hAmount, direction, text)
        else SpctInput(direction, text, vertical, vAmount)

    internal fun json() = buildJsonObject {
        check(ready)
        put("status", if (skipped) "SKIPPED" else "RECORDED")
        put("horizontal", horizontal.ifEmpty { "未测" })
        put("horizontalPrism", hAmount.toDoubleOrNull())
        put("vertical", vertical.ifEmpty { "未测" })
        put("verticalPrism", vAmount.toDoubleOrNull())
    }
}

object ClinicalSpct {
    fun blank() = SpctInput("", "", "", "")

    // 仅从同一编号、同一戴镜状态的第一次归档恢复。旧版没有登记，不能推断成 0。
    fun restore(metadata: String, subject: String, glasses: Boolean): SpctInput? = runCatching {
        val meta = Json.parseToJsonElement(metadata).jsonObject
        check(meta.getValue("subjectId").jsonPrimitive.content == subject)
        check(meta.getValue("glasses").jsonPrimitive.content == if (glasses) "glasses" else "bare")
        val obj = meta.getValue("spct").jsonObject
        fun value(key: String) = obj.getValue(key).jsonPrimitive.contentOrNull.orEmpty()
        val entry = SpctInput(value("horizontal"), value("horizontalPrism").removeSuffix(".0"),
            value("vertical"), value("verticalPrism").removeSuffix(".0"))
        check(entry.ready && entry.json() == obj)
        entry
    }.getOrNull()
}
