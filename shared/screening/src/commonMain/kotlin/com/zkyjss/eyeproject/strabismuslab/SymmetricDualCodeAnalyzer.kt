package com.zkyjss.eyeproject.strabismuslab

import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import com.zkyjss.eyeproject.core.model.Point2f
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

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

    /** 当前时刻激活的槽位：0=OFF, 1=上灯 L1, 2=下灯 L2；超出 8s 后返回 1（常亮兜底）。 */
    fun slotAt(elapsedMs: Long): Int {
        if (elapsedMs < 0L) return 0
        val chip = (elapsedMs / CHIP_MS).toInt()
        return if (chip in 0 until TOTAL_CHIPS) PER_ON_CHIP_SLOTS[chip] else 1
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

/** 单帧对称双灯采集观测（含 96×96 归一化眼区与 MediaPipe 虹膜坐标）。 */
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
    val leftPatch: NormalizedEyePatch?,
    val leftOpen: Boolean,
    val rightIrisX: Float?,
    val rightIrisY: Float?,
    val rightIrisDiameterPx: Float?,
    val rightPatch: NormalizedEyePatch?,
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
) {
    val bothCodeVerified: Boolean get() = left.codeVerified && right.codeVerified
    val bothSpatialVerified: Boolean get() = left.spatialVerified && right.spatialVerified
    val fullyVerified: Boolean get() = bothCodeVerified && bothSpatialVerified
}

/**
 * 纯 Kotlin KMP 上下对称双灯时空联合消歧 + 避上睑三弧 OFF 虹膜精修 + 双光源 3D 球面光学反演引擎。
 * 严格对齐 StrabismusLab `eval_symmetric_dual_pos.py` 与 `CornealOptics3D.kt`：
 * 1. 前半程（0–4 s）拟合硬件显示-采集延迟 lag（0–60 ms）；
 * 2. 曝光窗口三态严格分类（L1 / L2 / OFF）+ 眼跳离群帧剔除 + 多帧虹膜对齐相干叠加；
 * 3. 三弧避上睑（右水平弧、左水平弧、下弧）OFF 均值径向梯度精修虹膜圆心，避开上眼睑遮挡；
 * 4. 尺度不变方向性盈余匹配 S_dir = sqrt(P_true * max(0, P_true - P_swap))，解析消除静态窗斑与原地同码雾/大跳移镜片鬼影；
 * 5. 后半程 63 错位码留出验真 + 分别代入 L1(27 mm) / L2(67 mm) 物理坐标做 CornealOptics3D 3D 反演融合。
 */
object SymmetricDualCodeAnalyzer {

    fun analyzeStage(
        frames: List<SymmetricObsFrame>,
        ticks: List<SymmetricDisplayTick>,
        stageStartMs: Long,
        intrinsics: LabCameraIntrinsics,
        farFixation: Boolean,
        settleMs: Long = 0L,
        lagPriorMs: Double? = null,
    ): SymmetricStageAnalysis? {
        if (!intrinsics.isValid || frames.size < 18 || ticks.size < 8) return null
        val sortedFrames = frames
            .filter { it.timeMs >= stageStartMs + settleMs && it.distanceCm in 12f..85f }
            .sortedBy { it.timeMs }
        if (sortedFrames.size < 16) return null
        val sortedTicks = ticks.sortedBy { it.timeMs }

        val samplePatch = sortedFrames.firstNotNullOfOrNull { it.leftPatch }
            ?: sortedFrames.firstNotNullOfOrNull { it.rightPatch }
            ?: return null
        val n = samplePatch.size
        val halfRadius = samplePatch.halfRadius.toDouble()
        val rPx = (n * 0.5) / halfRadius
        val sigmaInner = max(0.85, 0.032 * rPx)
        val sigmaOuter = max(2.4, 0.115 * rPx)

        // 1. 仅用前半程 0..4s 在 [0, 60ms] 网格拟合双目共享硬件显示延迟（零留出泄漏）
        val lagCandidates = if (lagPriorMs != null && lagPriorMs.isFinite()) {
            listOf(-8.0, -4.0, 0.0, 4.0, 8.0).map { (lagPriorMs + it).coerceIn(0.0, 60.0) }.distinct()
        } else {
            (0..15).map { it * 4.0 }
        }
        val bestLagMs = findBestLagMs(sortedFrames, sortedTicks, stageStartMs, lagCandidates, n, sigmaInner, sigmaOuter)
            ?: lagPriorMs ?: 28.0

        // 2. 用拟合延迟对全段做曝光窗口三态分类（优先 10ms 保护边，若稳定帧不足回退 4ms）
        var slots = classifySlots(sortedFrames, sortedTicks, bestLagMs, marginMs = 10.0)
        if (slots.count { it == 1 } < 4 || slots.count { it == 2 } < 4 || slots.count { it == 0 } < 6) {
            slots = classifySlots(sortedFrames, sortedTicks, bestLagMs, marginMs = 4.0)
        }
        val l1Total = slots.count { it == 1 }
        val l2Total = slots.count { it == 2 }
        val offTotal = slots.count { it == 0 }
        if (l1Total < 3 || l2Total < 3 || offTotal < 5) return null

        val medDistMm = (median(sortedFrames.map { it.distanceCm.toDouble() }) ?: 33.0) * 10.0
        val leftDiamMed = median(sortedFrames.mapNotNull { it.leftIrisDiameterPx?.takeIf { d -> d >= 10f }?.toDouble() }) ?: return null
        val rightDiamMed = median(sortedFrames.mapNotNull { it.rightIrisDiameterPx?.takeIf { d -> d >= 10f }?.toDouble() }) ?: return null
        val leftIrisXMed = median(sortedFrames.mapNotNull { it.leftIrisX?.toDouble() }) ?: return null
        val leftIrisYMed = median(sortedFrames.mapNotNull { it.leftIrisY?.toDouble() }) ?: return null
        val rightIrisXMed = median(sortedFrames.mapNotNull { it.rightIrisX?.toDouble() }) ?: return null
        val rightIrisYMed = median(sortedFrames.mapNotNull { it.rightIrisY?.toDouble() }) ?: return null
        val nasalSign = if (rightIrisXMed >= leftIrisXMed) 1.0 else -1.0

        // 3. 分别对左右眼执行：眼跳剔除 -> 相干叠加 -> 三弧避上睑 OFF 虹膜精修 -> 方向性盈余匹配 -> 63 错码验真
        val leftSol = solveEye(
            frames = sortedFrames,
            slots = slots,
            ticks = sortedTicks,
            stageStartMs = stageStartMs,
            lagMs = bestLagMs,
            isLeft = true,
            n = n,
            rPx = rPx,
            sigmaInner = sigmaInner,
            sigmaOuter = sigmaOuter,
            medDistMm = medDistMm,
            medIrisRadiusOrigPx = leftDiamMed * 0.5,
            fy = intrinsics.fy,
        ) ?: return null

        val rightSol = solveEye(
            frames = sortedFrames,
            slots = slots,
            ticks = sortedTicks,
            stageStartMs = stageStartMs,
            lagMs = bestLagMs,
            isLeft = false,
            n = n,
            rPx = rPx,
            sigmaInner = sigmaInner,
            sigmaOuter = sigmaOuter,
            medDistMm = medDistMm,
            medIrisRadiusOrigPx = rightDiamMed * 0.5,
            fy = intrinsics.fy,
        ) ?: return null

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
        )
    }

    private fun findBestLagMs(
        frames: List<SymmetricObsFrame>,
        ticks: List<SymmetricDisplayTick>,
        stageStartMs: Long,
        candidates: List<Double>,
        n: Int,
        sigmaInner: Double,
        sigmaOuter: Double,
    ): Double? {
        val trainEndMs = stageStartMs + SymmetricDualCodeProtocol.DURATION_MS / 2L
        val trainFrames = frames.filter { it.timeMs <= trainEndMs && (it.leftPatch != null || it.rightPatch != null) }
        if (trainFrames.size < 12) return null
        var bestLag: Double? = null
        var bestEnergy = Double.NEGATIVE_INFINITY
        for (lag in candidates) {
            val sl = classifySlots(trainFrames, ticks, lag, marginMs = 6.0)
            var energy = 0.0
            for (isLeft in listOf(true, false)) {
                val onSum = FloatArray(n * n)
                val offSum = FloatArray(n * n)
                var onCnt = 0
                var offCnt = 0
                for (i in trainFrames.indices) {
                    val f = trainFrames[i]
                    val open = if (isLeft) f.leftOpen else f.rightOpen
                    val patch = if (isLeft) f.leftPatch else f.rightPatch
                    if (!open || patch == null || patch.size != n) continue
                    when (sl[i]) {
                        1, 2 -> {
                            for (k in onSum.indices) onSum[k] += (patch.pixels[k].toInt() and 0xFF).toFloat()
                            onCnt++
                        }
                        0 -> {
                            for (k in offSum.indices) offSum[k] += (patch.pixels[k].toInt() and 0xFF).toFloat()
                            offCnt++
                        }
                    }
                }
                if (onCnt >= 3 && offCnt >= 3) {
                    val diff = FloatArray(n * n) { k -> onSum[k] / onCnt - offSum[k] / offCnt }
                    val dog = dogBandpass(diff, n, sigmaInner, sigmaOuter)
                    var peak = 0f
                    val half = n * 0.5
                    val rLim = n * 0.30
                    for (y in 2 until n - 2) {
                        val dy = y - half
                        for (x in 2 until n - 2) {
                            val dx = x - half
                            if (dx * dx + dy * dy <= rLim * rLim) {
                                val v = dog[y * n + x]
                                if (v > peak) peak = v
                            }
                        }
                    }
                    energy += peak.toDouble()
                }
            }
            if (energy > bestEnergy) {
                bestEnergy = energy
                bestLag = lag
            }
        }
        return bestLag
    }

    private fun classifySlots(
        frames: List<SymmetricObsFrame>,
        ticks: List<SymmetricDisplayTick>,
        lagMs: Double,
        marginMs: Double,
    ): IntArray {
        val out = IntArray(frames.size) { -1 }
        if (ticks.isEmpty()) return out
        val t0 = ticks.first().timeMs
        val tEnd = ticks.last().timeMs + SymmetricDualCodeProtocol.CHIP_MS

        fun slotAt(tMs: Double): Int {
            if (tMs < t0 - 5.0 || tMs > tEnd) return -1
            var lo = 0
            var hi = ticks.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (ticks[mid].timeMs <= tMs) lo = mid + 1 else hi = mid
            }
            val idx = (lo - 1).coerceAtLeast(0)
            return ticks[idx].slot
        }

        for (i in frames.indices) {
            val f = frames[i]
            val expMs = (f.exposureSec * 1000.0).coerceIn(4.0, 33.0)
            val dispCenter = f.timeMs - lagMs
            val start = dispCenter - 0.5 * expMs - marginMs
            val end = dispCenter + 0.5 * expMs + marginMs
            val s0 = slotAt(start)
            if (s0 !in 0..2) continue
            var consistent = true
            for (k in 1..6) {
                val ts = start + (end - start) * (k / 6.0)
                if (slotAt(ts) != s0) {
                    consistent = false
                    break
                }
            }
            if (consistent) out[i] = s0
        }
        return out
    }

    private fun solveEye(
        frames: List<SymmetricObsFrame>,
        slots: IntArray,
        ticks: List<SymmetricDisplayTick>,
        stageStartMs: Long,
        lagMs: Double,
        isLeft: Boolean,
        n: Int,
        rPx: Double,
        sigmaInner: Double,
        sigmaOuter: Double,
        medDistMm: Double,
        medIrisRadiusOrigPx: Double,
        fy: Double,
    ): SymmetricEyeSolution? {
        fun patchOf(f: SymmetricObsFrame): NormalizedEyePatch? =
            (if (isLeft) f.leftPatch else f.rightPatch)?.takeIf { it.size == n && (if (isLeft) f.leftOpen else f.rightOpen) }

        fun irisXyOf(f: SymmetricObsFrame): Pair<Double, Double>? {
            val x = if (isLeft) f.leftIrisX else f.rightIrisX
            val y = if (isLeft) f.leftIrisY else f.rightIrisY
            return if (x != null && y != null) x.toDouble() to y.toDouble() else null
        }

        val l1Raw = frames.indices.filter { slots[it] == 1 && patchOf(frames[it]) != null }
        val l2Raw = frames.indices.filter { slots[it] == 2 && patchOf(frames[it]) != null }
        val offRaw = frames.indices.filter { slots[it] == 0 && patchOf(frames[it]) != null }
        if (l1Raw.size < 3 || l2Raw.size < 3 || offRaw.size < 5) return null

        val l1Idx = filterSaccadeOutliers(l1Raw, frames, ::irisXyOf)
        val l2Idx = filterSaccadeOutliers(l2Raw, frames, ::irisXyOf)
        val offIdx = filterSaccadeOutliers(offRaw, frames, ::irisXyOf)

        fun meanPatch(indices: List<Int>): FloatArray {
            val sum = FloatArray(n * n)
            var cnt = 0
            for (i in indices) {
                val p = patchOf(frames[i]) ?: continue
                for (k in sum.indices) sum[k] += (p.pixels[k].toInt() and 0xFF).toFloat()
                cnt++
            }
            if (cnt > 0) {
                val inv = 1.0f / cnt
                for (k in sum.indices) sum[k] *= inv
            }
            return sum
        }

        val mL1 = meanPatch(l1Idx)
        val mL2 = meanPatch(l2Idx)
        val mOff = meanPatch(offIdx)
        val diff1 = FloatArray(n * n) { k -> mL1[k] - mOff[k] }
        val diff2 = FloatArray(n * n) { k -> mL2[k] - mOff[k] }
        val dog1 = dogBandpass(diff1, n, sigmaInner, sigmaOuter)
        val dog2 = dogBandpass(diff2, n, sigmaInner, sigmaOuter)

        // 三弧避上睑 OFF 均值虹膜缘精修（右水平弧、左水平弧、下弧）
        val (refCx, refCy) = refineIrisTriArc(mOff, n, rPx)
        val halfN = n * 0.5
        val irisShiftRelX = (refCx - halfN) / rPx
        val irisShiftRelY = (refCy - halfN) / rPx

        // 凸面镜解析预测位移 Δv_pred（原图像素 -> 归一化眼区像素）
        val fc = CornealOptics3D.CORNEA_RADIUS_MM * 0.5
        val dvOrigPx = fy * (fc / (medDistMm + fc)) * (SymmetricDualCodeProtocol.DELTA_Y_MM / medDistMm)
        val scaleToPatch = rPx / max(6.0, medIrisRadiusOrigPx)
        val dvPatchPx = dvOrigPx * scaleToPatch

        // 尺度不变方向性盈余匹配 S_dir(p) = sqrt(P_true * max(0, P_true - P_swap))
        val searchR = 0.80 * rPx
        var bestScore = -1.0
        var bestPx = n / 2
        var bestPy = n / 2
        for (y in 2 until n - 2) {
            val dy = y - refCy
            for (x in 2 until n - 2) {
                val dx = x - refCx
                if (dx * dx + dy * dy > searchR * searchR) continue
                val d1p = max(0.0, dog1[y * n + x].toDouble())
                val d2p = max(0.0, dog2[y * n + x].toDouble())
                val d1p2 = max(0.0, bilinear(dog1, n, x.toDouble(), y.toDouble() + dvPatchPx))
                val d2p2 = max(0.0, bilinear(dog2, n, x.toDouble(), y.toDouble() + dvPatchPx))
                val pTrue = sqrt(d1p * d2p2)
                val pSwap = sqrt(d1p2 * d2p)
                val sDir = sqrt(pTrue * max(0.0, pTrue - pSwap))
                if (sDir > bestScore) {
                    bestScore = sDir
                    bestPx = x
                    bestPy = y
                }
            }
        }
        if (bestScore <= 0.0) return null

        // 在纯 dog1 / dog2 紧邻域 ±1.6 px 内做无偏抛物线亚像素精修
        val (x1, y1, peak1) = refinePeakSubpixel(dog1, n, bestPx.toDouble(), bestPy.toDouble(), radius = 1.6 * scaleToPatch.coerceIn(0.8, 1.8))
        val (x2, y2, peak2) = refinePeakSubpixel(dog2, n, bestPx.toDouble(), bestPy.toDouble() + dvPatchPx, radius = 1.6 * scaleToPatch.coerceIn(0.8, 1.8))
        val obsDxOrig = (x2 - x1) / scaleToPatch
        val obsDyOrig = (y2 - y1) / scaleToPatch
        val shiftResidOrigPx = hypot(obsDxOrig, obsDyOrig - dvOrigPx)
        val spatialOk = shiftResidOrigPx <= 2.2 && bestScore >= 0.8 && peak1 >= 1.2 && peak2 >= 1.2

        // 时间维 63 错位码留出验真（盲双点波形 max(v1, v2) 对抗 63 个循环移位零分布）
        val (trainR, heldOutR, maxWrongR) = verify63ShiftedCodes(
            frames = frames,
            ticks = ticks,
            stageStartMs = stageStartMs,
            lagMs = lagMs,
            isLeft = isLeft,
            n = n,
            x1 = x1,
            y1 = y1,
            x2 = x2,
            y2 = y2,
            offMean = mOff,
        )
        val codeOk = trainR >= 0.35 && heldOutR >= 0.30 && (heldOutR - maxWrongR) > 0.15

        return SymmetricEyeSolution(
            glint1RelX = (x1 - halfN) / rPx,
            glint1RelY = (y1 - halfN) / rPx,
            glint2RelX = (x2 - halfN) / rPx,
            glint2RelY = (y2 - halfN) / rPx,
            irisRefineShiftRelX = irisShiftRelX,
            irisRefineShiftRelY = irisShiftRelY,
            jointScore = bestScore,
            shiftResidualPx = shiftResidOrigPx,
            trainR = trainR,
            heldOutR = heldOutR,
            maxWrongR = maxWrongR,
            codeVerified = codeOk,
            spatialVerified = spatialOk,
            l1Frames = l1Idx.size,
            l2Frames = l2Idx.size,
            offFrames = offIdx.size,
        )
    }

    private fun filterSaccadeOutliers(
        indices: List<Int>,
        frames: List<SymmetricObsFrame>,
        xyOf: (SymmetricObsFrame) -> Pair<Double, Double>?,
    ): List<Int> {
        if (indices.size < 8) return indices
        val pts = indices.mapNotNull { idx -> xyOf(frames[idx])?.let { idx to it } }
        if (pts.size < 8) return indices
        val medX = median(pts.map { it.second.first }) ?: return indices
        val medY = median(pts.map { it.second.second }) ?: return indices
        val scores = pts.map { (idx, p) ->
            val d = hypot(p.first - medX, p.second - medY)
            val prev = if (idx > 0) xyOf(frames[idx - 1]) else null
            val v = if (prev != null) hypot(p.first - prev.first, p.second - prev.second) else 0.0
            idx to (d + 1.5 * v)
        }
        val medS = median(scores.map { it.second }) ?: return indices
        val madS = (median(scores.map { abs(it.second - medS) }) ?: 0.0) * 1.4826 + 1e-6
        val thresh = medS + 2.8 * madS
        val kept = scores.filter { it.second <= thresh }.map { it.first }
        val minKeep = max(5, ceil(indices.size * 0.75).toInt())
        return if (kept.size >= minKeep) kept else scores.sortedBy { it.second }.take(minKeep).map { it.first }.sorted()
    }

    /** 三弧避上睑 OFF 均值虹膜缘径向梯度精修（右水平弧、左水平弧、下弧）。 */
    private fun refineIrisTriArc(offMean: FloatArray, n: Int, rPx: Double): Pair<Double, Double> {
        val blur = gaussianBlur(offMean, n, 1.0)
        val gx = FloatArray(n * n)
        val gy = FloatArray(n * n)
        for (y in 1 until n - 1) {
            val row = y * n
            for (x in 1 until n - 1) {
                val idx = row + x
                gx[idx] = (blur[idx + 1] - blur[idx - 1]) * 0.5f
                gy[idx] = (blur[idx + n] - blur[idx - n]) * 0.5f
            }
        }
        val anglesDeg = buildList {
            for (i in 0 until 11) add(-26.0 + i * 5.2) // 右水平弧
            for (i in 0 until 11) add(154.0 + i * 5.2) // 左水平弧
            for (i in 0 until 11) add(42.0 + i * 9.6) // 下弧（严格避开上眼睑）
        }
        val cosA = DoubleArray(anglesDeg.size) { cos(anglesDeg[it] * PI / 180.0) }
        val sinA = DoubleArray(anglesDeg.size) { sin(anglesDeg[it] * PI / 180.0) }

        val cx0 = n * 0.5
        val cy0 = n * 0.5
        var bestScore = Double.NEGATIVE_INFINITY
        var bestX = cx0
        var bestY = cy0
        val radii = listOf(rPx * 0.94, rPx * 1.0, rPx * 1.06)
        val maxShift = (0.16 * rPx).coerceIn(3.0, 7.0)
        val step = max(1.0, maxShift / 5.0)

        for (r in radii) {
            var dy = -maxShift * 0.75
            while (dy <= maxShift * 0.75 + 1e-6) {
                val cy = cy0 + dy
                var dx = -maxShift
                while (dx <= maxShift + 1e-6) {
                    val cx = cx0 + dx
                    val rightVals = DoubleArray(11)
                    val leftVals = DoubleArray(11)
                    val botVals = DoubleArray(11)
                    var valid = true
                    for (k in cosA.indices) {
                        val sx = (cx + r * cosA[k]).roundToInt()
                        val sy = (cy + r * sinA[k]).roundToInt()
                        if (sx !in 1 until n - 1 || sy !in 1 until n - 1) {
                            valid = false
                            break
                        }
                        val rg = gx[sy * n + sx] * cosA[k] + gy[sy * n + sx] * sinA[k]
                        when {
                            k < 11 -> rightVals[k] = rg
                            k < 22 -> leftVals[k - 11] = rg
                            else -> botVals[k - 22] = rg
                        }
                    }
                    if (valid) {
                        val rs = median(rightVals.toList()) ?: 0.0
                        val ls = median(leftVals.toList()) ?: 0.0
                        val bs = median(botVals.toList()) ?: 0.0
                        if (rs > 0.5 && ls > 0.5) {
                            val tri = if (bs > 0.5) (rs * ls * bs).let { if (it > 0) kotlin.math.cbrt(it) else 0.0 }
                            else 0.72 * sqrt(rs * ls)
                            val score = tri - 0.14 * hypot(dx, dy)
                            if (score > bestScore) {
                                bestScore = score
                                bestX = cx
                                bestY = cy
                            }
                        }
                    }
                    dx += step
                }
                dy += step
            }
        }
        return bestX to bestY
    }

    private fun verify63ShiftedCodes(
        frames: List<SymmetricObsFrame>,
        ticks: List<SymmetricDisplayTick>,
        stageStartMs: Long,
        lagMs: Double,
        isLeft: Boolean,
        n: Int,
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        offMean: FloatArray,
    ): Triple<Double, Double, Double> {
        val midMs = stageStartMs + SymmetricDualCodeProtocol.DURATION_MS / 2L
        val trainSig = mutableListOf<Double>()
        val trainCode = mutableListOf<Double>()
        val heldSig = mutableListOf<Double>()
        val heldElapsed = mutableListOf<Long>()
        val ix1 = x1.roundToInt().coerceIn(1, n - 2)
        val iy1 = y1.roundToInt().coerceIn(1, n - 2)
        val ix2 = x2.roundToInt().coerceIn(1, n - 2)
        val iy2 = y2.roundToInt().coerceIn(1, n - 2)

        fun probe(patch: NormalizedEyePatch, cx: Int, cy: Int): Double {
            var best = Double.NEGATIVE_INFINITY
            for (dy in -1..1) {
                val row = (cy + dy) * n
                for (dx in -1..1) {
                    val idx = row + (cx + dx)
                    val v = (patch.pixels[idx].toInt() and 0xFF).toDouble() - offMean[idx].toDouble()
                    if (v > best) best = v
                }
            }
            return best
        }

        val t0 = ticks.firstOrNull()?.timeMs ?: stageStartMs
        for (f in frames) {
            val open = if (isLeft) f.leftOpen else f.rightOpen
            val patch = if (isLeft) f.leftPatch else f.rightPatch
            if (!open || patch == null || patch.size != n) continue
            val sig = max(probe(patch, ix1, iy1), probe(patch, ix2, iy2))
            val dispElapsed = ((f.timeMs - lagMs) - t0).toLong()
            if (dispElapsed < 0L || dispElapsed >= SymmetricDualCodeProtocol.DURATION_MS) continue
            val chip = (dispElapsed / SymmetricDualCodeProtocol.CHIP_MS).toInt().coerceIn(0, SymmetricDualCodeProtocol.TOTAL_CHIPS - 1)
            val bit = SymmetricDualCodeProtocol.M_SEQUENCE_BITS[chip]
            if (f.timeMs <= midMs) {
                trainSig += sig
                trainCode += bit
            } else {
                heldSig += sig
                heldElapsed += dispElapsed
            }
        }
        if (trainSig.size < 10 || heldSig.size < 10) return Triple(0.0, 0.0, 0.0)
        val trainR = pearson(trainSig, trainCode) ?: 0.0
        val heldTrueCode = heldElapsed.map { el ->
            val c = (el / SymmetricDualCodeProtocol.CHIP_MS).toInt().coerceIn(0, SymmetricDualCodeProtocol.TOTAL_CHIPS - 1)
            SymmetricDualCodeProtocol.M_SEQUENCE_BITS[c]
        }
        val heldOutR = pearson(heldSig, heldTrueCode) ?: 0.0
        var maxWrong = -1.0
        for (shift in 1 until SymmetricDualCodeProtocol.TOTAL_CHIPS) {
            val wrongCode = heldElapsed.map { el ->
                val c = ((el / SymmetricDualCodeProtocol.CHIP_MS).toInt() + shift) % SymmetricDualCodeProtocol.TOTAL_CHIPS
                SymmetricDualCodeProtocol.M_SEQUENCE_BITS[c]
            }
            val r = pearson(heldSig, wrongCode) ?: -1.0
            if (r > maxWrong) maxWrong = r
        }
        return Triple(trainR, heldOutR, maxWrong)
    }

    private fun refinePeakSubpixel(img: FloatArray, n: Int, cx0: Double, cy0: Double, radius: Double): Triple<Double, Double, Double> {
        var bestVal = Float.NEGATIVE_INFINITY
        var bx = cx0.roundToInt().coerceIn(1, n - 2)
        var by = cy0.roundToInt().coerceIn(1, n - 2)
        val rInt = ceil(radius).toInt().coerceAtLeast(1)
        val xMin = max(1, bx - rInt)
        val xMax = min(n - 2, bx + rInt)
        val yMin = max(1, by - rInt)
        val yMax = min(n - 2, by + rInt)
        for (y in yMin..yMax) {
            for (x in xMin..xMax) {
                if (hypot(x - cx0, y - cy0) <= radius + 0.35) {
                    val v = img[y * n + x]
                    if (v > bestVal) {
                        bestVal = v
                        bx = x
                        by = y
                    }
                }
            }
        }
        val c = img[by * n + bx].toDouble()
        val dxD = img[by * n + bx - 1].toDouble() - 2.0 * c + img[by * n + bx + 1].toDouble()
        val dyD = img[(by - 1) * n + bx].toDouble() - 2.0 * c + img[(by + 1) * n + bx].toDouble()
        val dx = if (abs(dxD) > 1e-6) (0.5 * (img[by * n + bx - 1] - img[by * n + bx + 1]) / dxD).coerceIn(-0.5, 0.5) else 0.0
        val dy = if (abs(dyD) > 1e-6) (0.5 * (img[(by - 1) * n + bx] - img[(by + 1) * n + bx]) / dyD).coerceIn(-0.5, 0.5) else 0.0
        return Triple(bx + dx, by + dy, c)
    }

    private fun bilinear(img: FloatArray, n: Int, x: Double, y: Double): Double {
        if (x < 0.0 || y < 0.0 || x >= n - 1 || y >= n - 1) return 0.0
        val x0 = x.toInt()
        val y0 = y.toInt()
        val fx = x - x0
        val fy = y - y0
        val r0 = y0 * n
        val r1 = (y0 + 1) * n
        val v00 = img[r0 + x0].toDouble()
        val v10 = img[r0 + x0 + 1].toDouble()
        val v01 = img[r1 + x0].toDouble()
        val v11 = img[r1 + x0 + 1].toDouble()
        return (v00 * (1.0 - fx) + v10 * fx) * (1.0 - fy) + (v01 * (1.0 - fx) + v11 * fx) * fy
    }

    internal fun dogBandpass(img: FloatArray, n: Int, sigmaInner: Double, sigmaOuter: Double): FloatArray {
        val g1 = gaussianBlur(img, n, sigmaInner)
        val g2 = gaussianBlur(img, n, sigmaOuter)
        return FloatArray(n * n) { k -> g1[k] - g2[k] }
    }

    private fun gaussianBlur(img: FloatArray, n: Int, sigma: Double): FloatArray {
        val r = max(1, ceil(sigma * 2.5).toInt())
        val kernel = FloatArray(2 * r + 1)
        var sum = 0.0
        for (i in -r..r) {
            val v = exp(-0.5 * (i * i) / (sigma * sigma))
            kernel[i + r] = v.toFloat()
            sum += v
        }
        val inv = (1.0 / sum).toFloat()
        for (i in kernel.indices) kernel[i] *= inv

        val tmp = FloatArray(n * n)
        for (y in 0 until n) {
            val row = y * n
            for (x in 0 until n) {
                var acc = 0f
                for (k in -r..r) {
                    val sx = (x + k).coerceIn(0, n - 1)
                    acc += img[row + sx] * kernel[k + r]
                }
                tmp[row + x] = acc
            }
        }
        val out = FloatArray(n * n)
        for (y in 0 until n) {
            val row = y * n
            for (x in 0 until n) {
                var acc = 0f
                for (k in -r..r) {
                    val sy = (y + k).coerceIn(0, n - 1)
                    acc += tmp[sy * n + x] * kernel[k + r]
                }
                out[row + x] = acc
            }
        }
        return out
    }

    private fun pearson(xs: List<Double>, ys: List<Double>): Double? {
        if (xs.size != ys.size || xs.size < 4) return null
        val mx = xs.average()
        val my = ys.average()
        var num = 0.0
        var dx2 = 0.0
        var dy2 = 0.0
        for (i in xs.indices) {
            val a = xs[i] - mx
            val b = ys[i] - my
            num += a * b
            dx2 += a * a
            dy2 += b * b
        }
        val den = sqrt(dx2 * dy2)
        return if (den > 1e-9) (num / den).coerceIn(-1.0, 1.0) else null
    }

    private fun median(values: List<Double>): Double? {
        val sorted = values.filter { it.isFinite() }.sorted()
        if (sorted.isEmpty()) return null
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) 0.5 * (sorted[mid - 1] + sorted[mid]) else sorted[mid]
    }
}
