package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.EyeRegion
import com.zkyjss.eyeproject.feature.services.StrabismusProtocol
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** 前置相机内参与光源相对镜头物理偏移（单位：mm，非镜像相机坐标系：+x 向右，+y 向下）。 */
data class LabCameraIntrinsics(
    val fx: Double = 0.0,
    val fy: Double = 0.0,
    val cx: Double = 0.0,
    val cy: Double = 0.0,
    val lightOffsetXMm: Double = 0.0,
    val lightOffsetYMm: Double = 27.0,
) {
    val isValid: Boolean get() = fx > 10.0 && fy > 10.0
}

/**
 * StrabismusLab 上下对称双位置高频分时编码协议（`dpSymV40` / `SYMMETRIC_VERTICAL`）：
 * - 64 码元平衡 6 位 m-序列 × 125 ms = 8.0 s；
 * - 32 个 ON 码元按序奇偶交替分给上灯 L1（16 个）和下灯 L2（16 个），32 个 OFF 码元双灯全灭；
 * - 单侧最长连续亮灯 ≤ 125 ms（短于反射性眼跳潜伏期 180–220 ms），中央准星靶位于 L1/L2 几何正中（47 mm）。
 */
object SymmetricDualCodeProtocol {
    const val MIN_LIT_FRAMES = 12
    const val CHIP_MS: Long = 125L
    const val TOTAL_CHIPS: Int = 64
    const val DURATION_MS: Long = CHIP_MS * TOTAL_CHIPS // 8,000 ms
    const val DURATION_SECONDS: Int = 8

    /** 33 cm 默认工作距离下的对称双灯物理规格（mm）。 */
    const val DOT_DIAMETER_MM: Float = 32f
    const val POS1_OFFSET_Y_MM: Double = 27.0
    const val DELTA_Y_MM: Double = 40.0
    const val POS2_OFFSET_Y_MM: Double = POS1_OFFSET_Y_MM + DELTA_Y_MM // 67.0 mm
    const val FIXATION_OFFSET_Y_MM: Double = POS1_OFFSET_Y_MM + DELTA_Y_MM * 0.5 // 47.0 mm

    /** 0 = 双灯全灭(32), 1 = 上灯 L1 亮(16), 2 = 下灯 L2 亮(16)。前后半程 L1/L2 各 8 码元严格平衡。 */
    val PER_ON_CHIP_SLOTS: IntArray = intArrayOf(
        1, 2, 1, 2, 1, 2, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0,
        2, 1, 0, 0, 0, 2, 0, 1, 0, 0, 2, 1, 2, 1, 0, 2,
        0, 0, 0, 1, 2, 1, 0, 0, 2, 0, 0, 1, 0, 2, 1, 0,
        2, 1, 2, 0, 1, 2, 0, 0, 1, 2, 0, 1, 0, 2, 0, 0,
    )

    /** 对应 64 位平衡 m-序列（+1 ON / -1 OFF），用于 63 错位码零分布留出验证。 */
    val M_SEQUENCE_BITS: DoubleArray = DoubleArray(TOTAL_CHIPS) { idx ->
        if (PER_ON_CHIP_SLOTS[idx] != 0) 1.0 else -1.0
    }

    /** 中央动态固视靶每 500 ms 切换的不重复四向序列（0=上, 1=右, 2=下, 3=左）。 */
    private val RETICLE_DIRS = intArrayOf(0, 2, 1, 3, 2, 0, 3, 1, 0, 1, 2, 3, 1, 3, 0, 2)

    fun chipAt(elapsedMs: Long): Int =
        if (elapsedMs < 0L) -1 else ((elapsedMs / CHIP_MS).toInt()).coerceIn(0, TOTAL_CHIPS - 1)

    /** 当前时刻激活的槽位：0=OFF, 1=上灯 L1, 2=下灯 L2；无效码元关闭双灯。 */
    fun slotAt(elapsedMs: Long): Int {
        if (elapsedMs < 0L) return 0
        val chip = (elapsedMs / CHIP_MS).toInt()
        return if (chip in 0 until TOTAL_CHIPS) PER_ON_CHIP_SLOTS[chip] else 0
    }

    /** 500 ms 异步固视靶方向（0..3）与配色交替（true=红 / false=绿），与 125 ms 码元正交无映光残留。 */
    fun reticleCue(elapsedMs: Long): Pair<Int, Boolean> {
        val idx = (elapsedMs.coerceAtLeast(0L) / 500L).toInt()
        return RETICLE_DIRS[idx % RETICLE_DIRS.size] to (idx % 2 == 0)
    }
}

/** 屏幕实际绘制事件（由 Android/iOS 渲染回调上报，用于精确硬件延迟对齐）。 */
data class SymmetricDisplayTick(
    val timeMs: Long,
    val chip: Int,
    val slot: Int,
)

/** 单帧对称双灯采集观测（含 同尺度眼区与 MediaPipe 虹膜坐标）。 */
data class SymmetricObsFrame(
    val timeMs: Long,
    val distanceCm: Float,
    val exposureSec: Double,
    val nasalSign: Float,
    val imageWidth: Int,
    val imageHeight: Int,
    val leftIrisX: Float?,
    val leftIrisY: Float?,
    val leftIrisDiameterPx: Float?,
    val leftPatch: EyeRegion?,
    val leftOpen: Boolean,
    val rightIrisX: Float?,
    val rightIrisY: Float?,
    val rightIrisDiameterPx: Float?,
    val rightPatch: EyeRegion?,
    val rightOpen: Boolean,
)

data class SymmetricEyeSolution(
    val glint1RelX: Double,
    val glint1RelY: Double,
    val glint2RelX: Double,
    val glint2RelY: Double,
    val irisRefineShiftRelX: Double,
    val irisRefineShiftRelY: Double,
    val jointScore: Double,
    val shiftResidualPx: Double,
    val trainR: Double,
    val heldOutR: Double,
    val maxWrongR: Double,
    val codeVerified: Boolean,
    val spatialVerified: Boolean,
    val l1Frames: Int,
    val l2Frames: Int,
    val offFrames: Int,
    val verificationLagMs: Double = 0.0,
    val neuralTracking: Boolean = false,
    val neuralGlint: Boolean = false,
    val irisConfidence: Double = 0.0,
    val localBackground: Boolean = false,
    val evidence: DualGlintEvidence? = null,
)

data class SymmetricStageAnalysis(
    val hde3dPrism: Double,
    val vde3dPrism: Double,
    val hdeL1Prism: Double,
    val hdeL2Prism: Double,
    val vdeL1Prism: Double,
    val vdeL2Prism: Double,
    val deltaL1L2Prism: Double,
    val sigmaGeomHdePrism: Double?,
    val sigmaGeomVdePrism: Double?,
    val lagMs: Double,
    val left: SymmetricEyeSolution,
    val right: SymmetricEyeSolution,
    val effectiveFrames: Int,
    val horizontalConsistent: Boolean = true,
    val vergenceL1: Double? = null,
    val vergenceL2: Double? = null,
    val originalAsymmetry: Double? = null,
    val calibrated: Boolean = false,
) {
    val bothCodeVerified: Boolean get() = left.codeVerified && right.codeVerified
    val bothSpatialVerified: Boolean get() = left.spatialVerified && right.spatialVerified &&
        (left.evidence?.axisVotes ?: 0)+(right.evidence?.axisVotes ?: 0) >= 3
    val fullyVerified: Boolean get() = bothCodeVerified && bothSpatialVerified && horizontalConsistent
}

/** EXP-232 竖向双灯。前段锁点，留出段独立验亮灭、灯序和方向，再做双眼光学反演。 */
object SymmetricDualCodeAnalyzer {
    // 看近和看远共用两个工作槽，避免阶段交叠时争抢相机和界面线程。
    private val workers = Dispatchers.Default.limitedParallelism(2)

    /** 兼容既有同步回放入口。应用本身通过挂起接口继承页面的取消信号。 */
    fun analyzeStage(
        frames: List<SymmetricObsFrame>, ticks: List<SymmetricDisplayTick>, stageStartMs: Long,
        intrinsics: LabCameraIntrinsics, farFixation: Boolean, networks: EyeNetworks, settleMs: Long = 0L,
    ): SymmetricStageAnalysis? = runBlocking {
        analyzeStageAsync(frames,ticks,stageStartMs,intrinsics,farFixation,networks,settleMs)
    }

    internal suspend fun analyzeStageAsync(
        frames: List<SymmetricObsFrame>, ticks: List<SymmetricDisplayTick>, stageStartMs: Long,
        intrinsics: LabCameraIntrinsics, farFixation: Boolean, networks: EyeNetworks, settleMs: Long = 0L,
    ): SymmetricStageAnalysis? = withContext(workers) {
        analyze(frames,ticks,stageStartMs,intrinsics,farFixation,networks,settleMs)
    }

    private suspend fun <T> bothEyes(block: (Boolean) -> T): Pair<T,T> = coroutineScope {
        val left = async { block(true) }
        val right = block(false)
        left.await() to right
    }

    private suspend fun analyze(
        frames: List<SymmetricObsFrame>,
        ticks: List<SymmetricDisplayTick>,
        stageStartMs: Long,
        intrinsics: LabCameraIntrinsics,
        farFixation: Boolean,
        networks: EyeNetworks,
        settleMs: Long = 0L,
    ): SymmetricStageAnalysis? {
        if (!intrinsics.isValid || ticks.size < 8 || frames.size < 24) return null
        val sortedTicks = ticks.sortedBy { it.timeMs }
        if (sortedTicks.any { it.chip !in 0..63 || it.slot != SymmetricDualCodeProtocol.PER_ON_CHIP_SLOTS[it.chip] } ||
            sortedTicks.zipWithNext().any { (a,b) -> b.timeMs <= a.timeMs || b.chip <= a.chip }) return null
        val split = stageStartMs + SymmetricDualCodeProtocol.DURATION_MS/2
        val time = DualCodeTiming(sortedTicks,split)
        val sorted = frames.filter {
            it.timeMs >= stageStartMs+settleMs && it.timeMs < stageStartMs+SymmetricDualCodeProtocol.DURATION_MS &&
                it.exposureSec.isFinite() && it.exposureSec > 0 && StrabismusProtocol.cameraDistanceOk(it.distanceCm)
        }.sortedBy { it.timeMs }.distinctBy { it.timeMs }
        val train = sorted.takeWhile { it.timeMs < split }
        if (train.size < 12 || sorted.size-train.size < 12) return null
        // 两眼只共享只读帧和模型，单眼工作区、纹理、时延和验码权重相互独立。
        val (lFit,rFit) = bothEyes { isLeft ->
            val track = trackEye(sorted,isLeft,split,networks) ?: return@bothEyes null
            val lag = time.fit(track) ?: return@bothEyes null
            track to lag
        }
        val (left,leftLag) = lFit ?: return null
        val (right,rightLag) = rFit ?: return null
        if (left.scale != right.scale) return null
        val initialLag = (leftLag+rightLag)/2
        val z = 10*train.map { it.distanceCm.toDouble() }.average()
        val predicted = intrinsics.fy*left.scale*3.9/(z+3.9)*SymmetricDualCodeProtocol.DELTA_Y_MM/z

        // 保留已有足够实测帧的分组。仅欠采样且双眼前段配准都改善时，允许按新时延重分一次。
        // 仍剔除跨灯曝光帧，留出段不能反过来影响时延和有效帧数。
        fun prepare(lag: Double): Pair<PreparedReflection, PreparedReflection>? {
            val l = left.means(time,lag) ?: return null
            val r = right.means(time,lag) ?: return null
            val (lc,rc) = sharedCircles(l.off,r.off,(left.radius+right.radius)/2,networks) ?: return null
            val a = l.prepare(time,lc,predicted,networks,lag) ?: return null
            val b = r.prepare(time,rc,predicted,networks,lag) ?: return null
            return a to b
        }
        val first = prepare(initialLag) ?: return null
        val a = first.first.fit
        val b = first.second.fit
        val refinedLag = (a.lag + b.lag) / 2
        fun Pair<PreparedReflection, PreparedReflection>.litFrames() =
            min(this.first.means.litFrames, second.means.litFrames)
        val refined = if (first.litFrames() < SymmetricDualCodeProtocol.MIN_LIT_FRAMES &&
            a.background != null && b.background != null && refinedLag != initialLag) {
            prepare(refinedLag)?.takeIf { it.litFrames() > first.litFrames() }
        } else null
        val bestLagMs = if (refined == null) initialLag else refinedLag
        val (l,r) = refined ?: first
        val lc = l.circle
        val rc = r.circle
        val (leftSol,rightSol) = bothEyes { (if (it) l else r).solve(time,predicted) }
        val leftDiamMed = 2*lc.radius/left.scale
        val rightDiamMed = 2*rc.radius/right.scale
        val lmp = left.frames.takeWhile { it.frame.timeMs < split }.map { it.original }.middle()
        val rmp = right.frames.takeWhile { it.frame.timeMs < split }.map { it.original }.middle()
        val leftIrisXMed = lmp.x/left.scale
        val leftIrisYMed = lmp.y/left.scale
        val rightIrisXMed = rmp.x/right.scale
        val rightIrisYMed = rmp.y/right.scale
        val nasalSign = if (rightIrisXMed >= leftIrisXMed) 1.0 else -1.0

        // 4. 将精修后虹膜中心与 L1/L2 双映光坐标映射回原图像素，分别代入 L1(27 mm) 与 L2(67 mm) 物理坐标做 3D 反演融合
        val leftR = leftDiamMed * 0.5
        val rightR = rightDiamMed * 0.5
        val refLeftIrisX = leftIrisXMed + leftSol.irisRefineShiftRelX * leftR
        val refLeftIrisY = leftIrisYMed + leftSol.irisRefineShiftRelY * leftR
        val refRightIrisX = rightIrisXMed + rightSol.irisRefineShiftRelX * rightR
        val refRightIrisY = rightIrisYMed + rightSol.irisRefineShiftRelY * rightR

        val intrL1 = intrinsics.copy(lightOffsetYMm = SymmetricDualCodeProtocol.POS1_OFFSET_Y_MM)
        val intrL2 = intrinsics.copy(lightOffsetYMm = SymmetricDualCodeProtocol.POS2_OFFSET_Y_MM)

        val solL1 = CornealOptics3D.solveBinocular(
            leftIrisX = refLeftIrisX,
            leftIrisY = refLeftIrisY,
            leftGlintX = leftIrisXMed + leftSol.glint1RelX * leftR,
            leftGlintY = leftIrisYMed + leftSol.glint1RelY * leftR,
            leftIrisDiameterPx = leftDiamMed,
            rightIrisX = refRightIrisX,
            rightIrisY = refRightIrisY,
            rightGlintX = rightIrisXMed + rightSol.glint1RelX * rightR,
            rightGlintY = rightIrisYMed + rightSol.glint1RelY * rightR,
            rightIrisDiameterPx = rightDiamMed,
            intrinsics = intrL1,
            nasalSign = nasalSign,
            farFixation = farFixation,
        ) ?: return null

        val solL2 = CornealOptics3D.solveBinocular(
            leftIrisX = refLeftIrisX,
            leftIrisY = refLeftIrisY,
            leftGlintX = leftIrisXMed + leftSol.glint2RelX * leftR,
            leftGlintY = leftIrisYMed + leftSol.glint2RelY * leftR,
            leftIrisDiameterPx = leftDiamMed,
            rightIrisX = refRightIrisX,
            rightIrisY = refRightIrisY,
            rightGlintX = rightIrisXMed + rightSol.glint2RelX * rightR,
            rightGlintY = rightIrisYMed + rightSol.glint2RelY * rightR,
            rightIrisDiameterPx = rightDiamMed,
            intrinsics = intrL2,
            nasalSign = nasalSign,
            farFixation = farFixation,
        ) ?: return null

        val hdeFused = 0.5 * (solL1.hdeAsymmetryPrism + solL2.hdeAsymmetryPrism)
        val vdeFused = 0.5 * (solL1.vdePrism + solL2.vdePrism)
        val deltaL1L2 = abs(solL1.hdeAsymmetryPrism - solL2.hdeAsymmetryPrism)
        val effectiveFrames = min(leftSol.l1Frames + leftSol.l2Frames, rightSol.l1Frames + rightSol.l2Frames).coerceAtLeast(1)

        val unc = CornealOptics3D.propagateUncertainty(
            leftIrisX = refLeftIrisX,
            leftIrisY = refLeftIrisY,
            leftGlintX = leftIrisXMed + 0.5 * (leftSol.glint1RelX + leftSol.glint2RelX) * leftR,
            leftGlintY = leftIrisYMed + 0.5 * (leftSol.glint1RelY + leftSol.glint2RelY) * leftR,
            leftIrisDiameterPx = leftDiamMed,
            rightIrisX = refRightIrisX,
            rightIrisY = refRightIrisY,
            rightGlintX = rightIrisXMed + 0.5 * (rightSol.glint1RelX + rightSol.glint2RelX) * rightR,
            rightGlintY = rightIrisYMed + 0.5 * (rightSol.glint1RelY + rightSol.glint2RelY) * rightR,
            rightIrisDiameterPx = rightDiamMed,
            intrinsics = intrinsics.copy(lightOffsetYMm = SymmetricDualCodeProtocol.FIXATION_OFFSET_Y_MM),
            nasalSign = nasalSign,
            farFixation = farFixation,
            effectiveFrames = effectiveFrames,
        )

        return SymmetricStageAnalysis(
            hde3dPrism = hdeFused,
            vde3dPrism = vdeFused,
            hdeL1Prism = solL1.hdeAsymmetryPrism,
            hdeL2Prism = solL2.hdeAsymmetryPrism,
            vdeL1Prism = solL1.vdePrism,
            vdeL2Prism = solL2.vdePrism,
            deltaL1L2Prism = deltaL1L2,
            sigmaGeomHdePrism = unc?.sigmaHdePrism,
            sigmaGeomVdePrism = unc?.sigmaVdePrism,
            lagMs = bestLagMs,
            left = leftSol,
            right = rightSol,
            effectiveFrames = effectiveFrames,
            // 此时尚无遮盖标定，原始不对称量只作诊断，不能直接出报告。
            horizontalConsistent = false,
            originalAsymmetry = hdeFused,
            vergenceL1 = solL1.hdeVergencePrism,
            vergenceL2 = solL2.hdeVergencePrism,
        )
    }

}

/** 两灯分别扣除单眼零位，在相同物理量上检查跨灯差异。 */
internal fun SymmetricStageAnalysis.calibrate(zero: HorizontalZero?): SymmetricStageAnalysis {
    if (calibrated || zero == null) return this
    val upper = zero.correct(vergenceL1 ?: return this) ?: return this
    val lower = zero.correct(vergenceL2 ?: return this) ?: return this
    val delta = abs(upper-lower)
    return copy(hde3dPrism = (upper+lower)/2, hdeL1Prism = upper, hdeL2Prism = lower,
        deltaL1L2Prism = delta, horizontalConsistent = delta <= 6.0, calibrated = true,
        sigmaGeomHdePrism = sigmaGeomHdePrism?.let { kotlin.math.hypot(it,zero.noise) })
}
