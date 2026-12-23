package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import com.zkyjss.eyeproject.feature.services.VisionEye

/** 质控逐帧执行，只有持续的同类偏差才提醒一次。恢复后不必重启整个序列。 */
internal class LabCaptureGuard {
    private var lastProblem: String? = null
    private var since = 0L
    private var last = 0L
    private var warned = false
    val activeWarning: String? get() = lastProblem.takeIf { warned }

    fun clear() {
        lastProblem = null
        warned = false
        last = 0L
    }

    fun warning(now: Long, problem: String?, cover: Boolean): String? {
        if (problem == null || problem != lastProblem || now - last !in 1..350) {
            lastProblem = problem
            since = now
            warned = false
        }
        last = now
        if (problem == null || warned || now - since < (if (cover) 1800L else 1200L)) return null
        warned = true
        return problem
    }
}

/**
 * 遮盖研究对照的附加证据。候选点数仅用于否决可疑的遮盖，不能单独确认移开。
 * 确认移开还要求此前确实缺点，双眼持续睁开，对侧清晰，且被遮眼重新出现两侧虹膜缘。
 */
internal class LabCoverEvidence {
    private class Eye {
        val history = ArrayDeque<Boolean>()
        var absentSince: Long? = null
        var wasBlank = false
        var openSince: Long? = null

        fun observe(now: Long, ear: Float?, count: Int, quality: Boolean) {
            if (history.size == 5) history.removeFirst()
            history.addLast(quality && (ear ?: 0f) >= .16f && count >= 3)
            if (!quality || count >= 3) {
                absentSince = null
            } else {
                val first = absentSince ?: now.also { absentSince = it }
                if (now - first >= 250L) wasBlank = true
            }
        }

        val present get() = history.size == 5 && history.count { it } >= 4
    }

    private var left = Eye()
    private var right = Eye()
    private var last: Long? = null
    var conflicts = 0
        private set

    private fun eye(side: VisionEye) = if (side == VisionEye.LEFT) left else right

    fun update(now: Long, quality: Boolean, leftEar: Float?, rightEar: Float?, leftCount: Int, rightCount: Int) {
        if (last?.let { now - it !in 1L..150L } == true) {
            left = Eye()
            right = Eye()
        }
        last = now
        left.observe(now, leftEar, leftCount, quality)
        right.observe(now, rightEar, rightCount, quality)
    }

    fun conflict(side: VisionEye): Boolean {
        val present = eye(side).present
        if (present) conflicts++
        return present
    }

    fun release(now: Long, side: VisionEye, ownEar: Float?, otherEar: Float?, otherVisibility: Float?,
                patch: NormalizedEyePatch?): Long? {
        val e = eye(side)
        if (!e.wasBlank || !e.present || (ownEar ?: 0f) < .22f || (otherEar ?: 0f) < .16f ||
            (otherVisibility ?: 0f) < 8f || !limbs(patch)) {
            e.openSince = null
            return null
        }
        val first = e.openSince ?: now.also { e.openSince = it }
        return first.takeIf { now - it >= 350L }
    }

    /** 避开中央高光，只统计水平两侧由暗到亮的像素差。白卡上的孤立亮斑不能代替虹膜。 */
    private fun limbs(p: NormalizedEyePatch?): Boolean {
        if (p == null || p.size !in 48..192 || p.pixels.size != p.size * p.size || p.halfRadius !in 1.3f..2f)
            return false
        val n = p.size
        val r = n / (2.0 * p.halfRadius)
        for (sign in listOf(-1, 1)) {
            var count = 0
            for (k in -4..4) {
                val row = (n * .5 + k * r * .065).toInt() * n
                fun gray(t: Double) = p.pixels[row + (n * .5 + sign * r * t).toInt()].toInt() and 255
                if (gray(1.16) - gray(.64) >= 12) count++
            }
            if (count < 5) return false
        }
        return true
    }
}

internal fun LabWindowQuality.feedback(): String {
    val which = when {
        left.reason != null && right.reason != null -> "双眼"
        left.reason != null -> "左眼"
        else -> "右眼"
    }
    return when (reason) {
        "BROAD_GLARE_SPOT", "DUAL_CODED_AMBIGUITY" -> "反光与映光难区分。把手机略微放低，继续盯住原来的小点。"
        "LOW_TRAIN_VISIBILITY", "LOW_TEST_VISIBILITY" -> "${which}虹膜不够清晰。请正对手机，避开镜片或眼前的强反光。"
        "FEW_JOINT_FRAMES" -> "双眼同时清晰的时间偏短。手机靠稳后，正常眨眼即可。"
        else -> "${which}的映光信号不稳定。请稳住手机，始终看小点。"
    }
}
