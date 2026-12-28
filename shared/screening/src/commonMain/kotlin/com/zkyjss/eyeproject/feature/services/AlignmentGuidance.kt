package com.zkyjss.eyeproject.feature.services

internal object AlignmentGuidance {
    const val CAMERA = "请正对手机，露出双眼"

    fun distance(cm: Float): String = when {
        cm <= 0f || !cm.isFinite() -> "请正对手机"
        StrabismusProtocol.cameraDistanceOk(cm) -> "请保持稳定，即将自动重测"
        cm < StrabismusProtocol.DISTANCE_CM -> "距离过近，请拿远一点"
        else -> "距离过远，请拿近一点"
    }

}
