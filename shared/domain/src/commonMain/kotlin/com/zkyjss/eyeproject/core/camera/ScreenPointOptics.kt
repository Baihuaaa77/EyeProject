package com.zkyjss.eyeproject.core.camera

import com.zkyjss.eyeproject.core.model.FaceMetrics

/** 黑屏白点的双端光学入口，提供原像素中的局部亮点与科研归一化眼区采样供斜视流程跨帧匹配。 */
object ScreenPointOptics {
    const val RESEARCH_SEARCH_RADIUS = ScreenGlintDetection.RESEARCH_SEARCH_RADIUS

    /** 保持 3 参数签名向后兼容主 App（Kotlin/Native iOS 调用不支持默认参数，主 App 不采集归一化眼区零开销）。 */
    fun face(
        points: FloatArray,
        matrix: FloatArray,
        image: GrayImage,
    ): FaceMetrics? = face(points, matrix, image, ScreenGlintDetection.DEFAULT_SEARCH_RADIUS, captureNormalizedPatch = false)

    /** 保持 4 参数签名向后兼容 StrabismusLab 双端（Android/iOS），默认同步采集 64×64 归一化眼区供 PTMF 与虹膜缘精修。 */
    fun face(
        points: FloatArray,
        matrix: FloatArray,
        image: GrayImage,
        searchRadiusFraction: Float,
    ): FaceMetrics? = face(points, matrix, image, searchRadiusFraction, captureNormalizedPatch = true)

    fun face(
        points: FloatArray,
        matrix: FloatArray,
        image: GrayImage,
        searchRadiusFraction: Float,
        captureNormalizedPatch: Boolean,
    ): FaceMetrics? {
        val face = LandmarkGeometry.extract(points, matrix, image, optics = false, recoverCalibration = true) ?: return null
        return face.copy(
            leftOptical = EyeOpticalAlgorithm.measureScreenPoint(
                bitmap = image,
                eye = face.leftEye,
                searchRadiusFraction = searchRadiusFraction,
                captureNormalizedPatch = captureNormalizedPatch,
            ),
            rightOptical = EyeOpticalAlgorithm.measureScreenPoint(
                bitmap = image,
                eye = face.rightEye,
                searchRadiusFraction = searchRadiusFraction,
                captureNormalizedPatch = captureNormalizedPatch,
            ),
        )
    }

    /** StrabismusLab 科研入口：默认放宽至 0.80f 虹膜半径，避免大角度斜视映光被裁剪。 */
    fun faceResearch(
        points: FloatArray,
        matrix: FloatArray,
        image: GrayImage,
        searchRadiusFraction: Float = RESEARCH_SEARCH_RADIUS,
    ): FaceMetrics? = face(points, matrix, image, searchRadiusFraction, captureNormalizedPatch = true)
}
