package com.zkyjss.strabismusclinical

import android.graphics.Bitmap
import com.zkyjss.eyeproject.core.model.FaceLandmarkFrame

/** 正式包仅允许真实前摄输入。 */
internal object ClinicalInput {
    fun configure(intent: android.content.Intent) = Unit
    const val test = false
    fun attach(receive: (FaceLandmarkFrame, Bitmap, Long, Double?, Boolean, Int) -> Unit) = false
    fun detach() = Unit
}
