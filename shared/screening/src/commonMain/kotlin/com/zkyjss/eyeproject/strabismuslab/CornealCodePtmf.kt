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

/**
 * StrabismusLab v1.0 像素级时域带通匹配滤波（PTMF）+ OFF 均值水平虹膜缘圆心精修引擎（纯 Kotlin KMP，Android/iOS 共用）。
 *
 * 经 EXP-002 17 条真机视频（34 只眼）离线消融与全量视觉核验确立的三项核心改进：
 * 1. **像素级线性均值 DoG-PTMF + 双目共享硬件延迟**：替代单帧硬阈值稀疏候选池，训练期（前半段全帧 stride=1 + 眨眼过滤）
 *    在 50–133 ms 网格上求双目联合 `DoG(mean(ON) - mean(OFF))` 最大信噪比，压制大面积镜片编码反光；
 * 2. **无偶极子连续波形 63 错位码留出验证**：在训练锚点 ±0.11R 局部 DoG 窗内连续抽取无漏帧波形（不减刚性静态背景，杜绝位移偶极子），
 *    严格在完全留出的后半段按同一统计门槛（`trainR >= 0.35 && heldOutR >= 0.30 && heldOutR > maxWrongR + 0.15`）核验光源身份；
 * 3. **(ON − OFF) 差分亚像素定位 + OFF 均值左右水平虹膜缘梯度圆心精修**：
 *    - 映光坐标取自稳定 `ON` 均值减 `OFF` 均值的带通 DoG 3×3 亚像素峰，彻底抵消紧邻真映光的静态顶灯/窗面反光；
 *    - 仅在无屏幕映光干扰的 `OFF` 均值图上采样左右水平虹膜缘弧段（±28° 与 152°–208°，避开上下眼睑遮挡）精修圆心，
 *      消除 MediaPipe 1280p 缩放与戴镜雾化引起的虹膜偏心（EXP-002 戴镜配对漂移 +39.6Δ → +2.1Δ）。
 */
object CornealCodePtmfAnalyzer {
    data class IrisRefinement(
        val shiftRelX: Double,
        val shiftRelY: Double,
        val score: Double,
    )

    private data class PreparedFrame(
        val obs: GlintObservationFrame,
        val patch: FloatArray,
        val dog: FloatArray,
    )

    private data class CandAnchor(
        val cx: Int,
        val cy: Int,
        val snr: Double,
        val trainR: Double,
        val peakVal: Float,
        val rankScore: Double,
    )

    private class SampleRegions(
        val probeIdx: IntArray,
        val coreIdx: IntArray,
        val ringIdx: IntArray,
    )

    private class TrainAnchor(
        val anchorPx: Double,
        val anchorPy: Double,
        val snr: Double,
        val offMean: FloatArray,
        val diffDog: FloatArray,
        val peakVal: Float,
        val trainR: Double = 0.0,
        val candidates: List<CandAnchor> = emptyList(),
    )

    fun canAnalyzePair(
        leftFrames: List<GlintObservationFrame>,
        rightFrames: List<GlintObservationFrame>,
        scheme: LabCodingScheme,
    ): Boolean {
        if (!scheme.usesTemporalCode) return false
        val lCount = leftFrames.count { it.normalizedPatch != null && it.visible && it.eyeOpen }
        val rCount = rightFrames.count { it.normalizedPatch != null && it.visible && it.eyeOpen }
        return lCount >= 24 || rCount >= 24
    }

    fun analyzePair(
        leftFrames: List<GlintObservationFrame>,
        rightFrames: List<GlintObservationFrame>,
        displayEvents: List<LabDisplayEvent>,
        startHostTimeSec: Double,
        durationSec: Double,
        chipSec: Double,
        scheme: LabCodingScheme,
        stimulusDiameterMm: Double,
        searchRadiusFraction: Float = 0.80f,
        fps: Int = 30,
        cornealRadiusMm: Double = 7.8,
        lagPriorSec: Double? = null,
    ): Pair<CornealCodeV8Result?, CornealCodeV8Result?> = analyzeWindow(
        leftFrames, rightFrames, displayEvents, startHostTimeSec, durationSec, chipSec,
        scheme, stimulusDiameterMm, searchRadiusFraction, fps, cornealRadiusMm, lagPriorSec,
        leftRegistered = false, rightRegistered = false,
    )

    /** 只有成功配准的眼才固定空间探针，旧协议保留原搜索方式。 */
    internal fun analyzeWindow(
        leftFrames: List<GlintObservationFrame>,
        rightFrames: List<GlintObservationFrame>,
        displayEvents: List<LabDisplayEvent>,
        startHostTimeSec: Double,
        durationSec: Double,
        chipSec: Double,
        scheme: LabCodingScheme,
        stimulusDiameterMm: Double,
        searchRadiusFraction: Float = 0.80f,
        fps: Int = 30,
        cornealRadiusMm: Double = 7.8,
        lagPriorSec: Double? = null,
        leftRegistered: Boolean,
        rightRegistered: Boolean,
    ): Pair<CornealCodeV8Result?, CornealCodeV8Result?> {
        val sortedEvents = displayEvents
            .filter { it.hostTimeSec.isFinite() && it.code.isFinite() && it.chip >= 0 }
            .sortedBy { it.hostTimeSec }
        if (sortedEvents.isEmpty()) return null to null

        val lSorted = leftFrames.sortedBy { it.hostTimeSec }
        val rSorted = rightFrames.sortedBy { it.hostTimeSec }
        val samplePatch = lSorted.firstNotNullOfOrNull { it.normalizedPatch }
            ?: rSorted.firstNotNullOfOrNull { it.normalizedPatch }
            ?: return null to null

        val n = samplePatch.size
        val halfRadius = samplePatch.halfRadius.toDouble()
        val rPx = (n * 0.5) / halfRadius
        val sigmaInner = max(0.85, 0.032 * rPx)
        val sigmaOuter = max(2.4, 0.115 * rPx)

        fun prepare(list: List<GlintObservationFrame>): List<PreparedFrame> = list.mapNotNull { row ->
            val p = row.normalizedPatch ?: return@mapNotNull null
            if (p.size != n || p.pixels.size < n * n) return@mapNotNull null
            val gray = FloatArray(n * n) { idx -> (p.pixels[idx].toInt() and 0xFF).toFloat() }
            val dog = dogBandpass(gray, n, sigmaInner, sigmaOuter)
            PreparedFrame(row, gray, dog)
        }

        val lPrep = prepare(lSorted)
        val rPrep = prepare(rSorted)
        val frameDt = 1.0 / max(15, fps)

        /** 精确曝光-码元相位判定（直接按给定 lag 与实测曝光半宽判定，不叠加额外模糊 lagTol，防止 125ms 短码元被过宽窗吞掉）。 */
        fun exactPhaseAt(timeSec: Double, exposureSec: Double, lagSec: Double): LabEmissionPhase {
            val pulseSec = when (scheme) {
                LabCodingScheme.MANCHESTER -> chipSec * 0.5
                LabCodingScheme.SPARSE_PULSE -> chipSec * 0.35
                else -> chipSec
            }
            val margin = min(max(0.0, exposureSec) * 0.5 + frameDt * 0.18 + 0.003, pulseSec * 0.24)
            fun idxAtOrBefore(t: Double): Int {
                var lo = 0
                var hi = sortedEvents.size
                while (lo < hi) {
                    val mid = (lo + hi) ushr 1
                    if (sortedEvents[mid].hostTimeSec <= t) lo = mid + 1 else hi = mid
                }
                return lo - 1
            }
            val first = idxAtOrBefore(timeSec - lagSec - margin)
            val last = idxAtOrBefore(timeSec - lagSec + margin)
            if (first < 0 || last < first || (timeSec - lagSec + margin) > sortedEvents.last().hostTimeSec + chipSec + frameDt) {
                return LabEmissionPhase.UNKNOWN
            }
            fun classify(v: Double): LabEmissionPhase = when {
                v <= 0.001 -> LabEmissionPhase.OFF
                v <= 0.10 -> LabEmissionPhase.DIM
                else -> LabEmissionPhase.ON
            }
            val st = classify(sortedEvents[first].intensity)
            for (k in first..last) {
                if (classify(sortedEvents[k].intensity) != st) return LabEmissionPhase.TRANSITION
            }
            return st
        }

        // 构造 0.80R 搜索掩膜与温和上下眼睑边缘权重（水平方向 ±searchRadiusFraction 完全不衰减，保大角度水平斜视）
        val searchR = searchRadiusFraction.toDouble().coerceIn(0.35, 0.95)
        val mask = BooleanArray(n * n)
        val eyelidWeight = FloatArray(n * n)
        val halfN = n * 0.5
        for (y in 0 until n) {
            val relY = (y - halfN) / rPx
            val excessY = max(0.0, abs(relY + 0.10) - 0.42)
            val wy = exp(-0.5 * excessY * excessY / (0.18 * 0.18)).toFloat()
            val rowOff = y * n
            for (x in 0 until n) {
                val relX = (x - halfN) / rPx
                if (relX * relX + relY * relY <= searchR * searchR) {
                    mask[rowOff + x] = true
                }
                eyelidWeight[rowOff + x] = wy
            }
        }

        fun lookupCode(timeSec: Double, shift: Int): Double {
            var low = 0
            var high = sortedEvents.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (sortedEvents[mid].hostTimeSec <= timeSec) low = mid + 1 else high = mid
            }
            if (low <= 0) return 0.0
            val ev = sortedEvents[low - 1]
            if (timeSec - ev.hostTimeSec > chipSec + 0.15) return 0.0
            return if (shift == 0) ev.code else StimulusCodeV8.codeValue(ev.elapsedSec, chipSec, scheme, shift)
        }

        val halfDur = min(8.0, durationSec * 0.5).coerceAtLeast(2.0)
        val lagGrid: List<Double> = if (lagPriorSec != null && lagPriorSec.isFinite()) {
            (-2..2).map { step -> (lagPriorSec + step / 60.0).coerceIn(0.0, 0.20) }.distinct()
        } else {
            (3..8).map { it / 60.0 } // 50..133 ms，覆盖移动端屏幕-前摄物理管线延迟
        }

        fun findTrainAnchor(prep: List<PreparedFrame>, lagSec: Double, registered: Boolean): TrainAnchor? {
            val trainFrames = prep.filter {
                val elapsed = it.obs.hostTimeSec - startHostTimeSec
                it.obs.visible && it.obs.eyeOpen && elapsed >= .15 &&
                    (elapsed < halfDur || (!registered && elapsed == halfDur))
            }
            if (trainFrames.size < 16) return null
            val onSum = FloatArray(n * n)
            val offSum = FloatArray(n * n)
            var onCount = 0
            var offCount = 0
            for (pf in trainFrames) {
                val ph = exactPhaseAt(pf.obs.hostTimeSec, pf.obs.exposureSec, lagSec)
                if (ph == LabEmissionPhase.ON) {
                    for (k in onSum.indices) onSum[k] += pf.patch[k]
                    onCount++
                } else if (ph == LabEmissionPhase.OFF || ph == LabEmissionPhase.DIM) {
                    for (k in offSum.indices) offSum[k] += pf.patch[k]
                    offCount++
                }
            }
            if (onCount < 5 || offCount < 5) return null
            val invOn = 1.0f / onCount
            val invOff = 1.0f / offCount
            val offMean = FloatArray(n * n) { k -> offSum[k] * invOff }
            val diff = FloatArray(n * n) { k -> onSum[k] * invOn - offMean[k] }
            val dog = dogBandpass(diff, n, sigmaInner, sigmaOuter)

            val bgVals = ArrayList<Double>(n * n / 2)
            for (k in dog.indices) {
                val wv = dog[k] * eyelidWeight[k]
                dog[k] = wv
                if (mask[k]) bgVals.add(wv.toDouble())
            }
            if (bgVals.isEmpty()) return null
            val med = median(bgVals) ?: 0.0
            val mad = (median(bgVals.map { abs(it - med) }) ?: 0.0) * 1.4826 + 0.08

            // 仅在前半段（零留出泄漏）抽取 Top-5 空间分离局部极大值，并用前半段 m-序列时域相关甄别真映光 vs 镜框/眼睑漂移弧
            val work = dog.copyOf()
            val nmsR = max(4, (0.16 * rPx).roundToInt())
            // 光流已经抵消平移后，对固定位置的带通响应验码。继续取邻域最大值会追到镜片亮边。
            // DoG 本身已做空间积分，仍与独立的同心核差分共同评分。
            val candProbeR = if (registered) 0 else max(2, (0.11 * rPx).roundToInt())
            val trainOffDog = dogBandpass(offMean, n, sigmaInner, sigmaOuter)
            val yTrain = trainFrames.map { lookupCode(it.obs.hostTimeSec - lagSec, 0) }

            var top1Val = Float.NEGATIVE_INFINITY
            var bestScore = Double.NEGATIVE_INFINITY
            var bestX = n / 2
            var bestY = n / 2
            var bestPeakVal = Float.NEGATIVE_INFINITY
            var bestSnr = 0.0
            var bestCandTrainR = 0.0
            val candidates = ArrayList<CandAnchor>(5)

            for (candIdx in 0 until 5) {
                var cVal = Float.NEGATIVE_INFINITY
                var cx = n / 2
                var cy = n / 2
                for (k in work.indices) {
                    if (!mask[k]) continue
                    val v = work[k]
                    if (v > cVal) {
                        cVal = v
                        cx = k % n
                        cy = k / n
                    }
                }
                if (!cVal.isFinite()) break
                if (candIdx == 0) top1Val = cVal
                if (candIdx > 0 && cVal < max(0.8f, top1Val * 0.40f)) break

                // 空间非极大抑制，避免重复选中同一亮斑
                val ny0 = max(0, cy - nmsR)
                val ny1 = min(n - 1, cy + nmsR)
                val nx0 = max(0, cx - nmsR)
                val nx1 = min(n - 1, cx + nmsR)
                for (yy in ny0..ny1) {
                    val off = yy * n
                    for (xx in nx0..nx1) {
                        work[off + xx] = Float.NEGATIVE_INFINITY
                    }
                }

                val cSnr = max(0.0, (cVal.toDouble() - med) / mad)
                val cxSafe = cx.coerceIn(1, n - 2)
                val cySafe = cy.coerceIn(1, n - 2)
                val reg = buildSampleRegions(
                    anchorX = cxSafe.toDouble(),
                    anchorY = cySafe.toDouble(),
                    peakVal = cVal,
                    offMean = offMean,
                    offDog = trainOffDog,
                    diffDog = dog,
                    n = n,
                    rPx = rPx,
                    probeRadiusPx = candProbeR,
                )

                val sMax = DoubleArray(trainFrames.size)
                val sCore = DoubleArray(trainFrames.size)
                for (i in trainFrames.indices) {
                    val pf = trainFrames[i]
                    var m = Float.NEGATIVE_INFINITY
                    for (k in reg.probeIdx) {
                        val v = pf.dog[k]
                        if (v > m) m = v
                    }
                    sMax[i] = if (m.isFinite()) m.toDouble() else 0.0
                    if (reg.coreIdx.isNotEmpty() && reg.ringIdx.isNotEmpty()) {
                        var cs = 0.0
                        for (k in reg.coreIdx) cs += pf.patch[k]
                        var rs = 0.0
                        for (k in reg.ringIdx) rs += pf.patch[k]
                        sCore[i] = cs / reg.coreIdx.size - rs / reg.ringIdx.size
                    }
                }
                val rMax = CornealCodeV8Analyzer.pearson(winsorizeMad(sMax.toList()), yTrain) ?: -1.0
                val rCore = if (reg.coreIdx.isNotEmpty() && reg.ringIdx.isNotEmpty()) {
                    CornealCodeV8Analyzer.pearson(winsorizeMad(sCore.toList()), yTrain) ?: -1.0
                } else rMax
                // 真实角膜映光必须是"局部孤立锐利光斑(rMax)"与"固定同心核差(rCore)"双通道均呈现高编码相关；
                // 镜框/眼睑漫反射弧仅在某单一粗糙通道偶然虚高，双通道联合均分可稳健淘汰假峰
                val cTrainR = 0.5 * (max(0.0, rMax) + max(0.0, rCore)) + 0.2 * min(max(0.0, rMax), max(0.0, rCore))
                // 联合相对 DoG 锐度 (cVal/top1Val) 与饱和化双通道时域编码一致性 (min(cTrainR, 0.72)^1.5)：
                // - 编码已过关时（>=0.72），由真实 DoG 峰值决定胜者，不被低噪零抖动大光斑（如 broadLens）微弱相关差反超；
                // - 当高对比度亮弧在 rMax/rCore 通道表现不佳时（如镜框/上睑弧），高相关真映光稳定胜出。
                val ampRatio = (cVal / max(1e-3f, top1Val)).toDouble().coerceIn(0.0, 1.0)
                val satCorr = min(cTrainR, 0.72)
                val rankScore = if (rMax > 0.25 && rCore > 0.25) {
                    satCorr * satCorr * sqrt(ampRatio)
                } else {
                    ampRatio * 0.05 + max(0.0, cTrainR) * 0.05
                }
                candidates += CandAnchor(cx = cx, cy = cy, snr = cSnr, trainR = cTrainR, peakVal = cVal, rankScore = rankScore)
                if (rankScore > bestScore) {
                    bestScore = rankScore
                    bestX = cx
                    bestY = cy
                    bestPeakVal = cVal
                    bestSnr = cSnr
                    bestCandTrainR = cTrainR
                }
            }
            if (!bestPeakVal.isFinite()) return null
            val (spx, spy) = subpixelPeak2D(dog, n, bestX, bestY)
            return TrainAnchor(
                anchorPx = spx,
                anchorPy = spy,
                snr = bestSnr,
                offMean = offMean,
                diffDog = dog,
                peakVal = bestPeakVal,
                trainR = bestCandTrainR,
                candidates = candidates,
            )
        }

        // 1) 双目共享硬件延迟搜索：联合最大化训练期 PTMF 信噪比与时域编码相关（防镜框弧劫持延迟估计）
        var bestSharedLag = lagPriorSec?.coerceIn(0.03, 0.18) ?: (5.0 / 60.0)
        var bestJointScore = -1.0
        var bestLeftAnchor: TrainAnchor? = null
        var bestRightAnchor: TrainAnchor? = null
        for (lag in lagGrid) {
            val la = findTrainAnchor(lPrep, lag, leftRegistered)
            val ra = findTrainAnchor(rPrep, lag, rightRegistered)
            val lScore = if (la != null) min(la.snr, 35.0) * (0.35 + 0.65 * max(0.0, la.trainR)) else 0.0
            val rScore = if (ra != null) min(ra.snr, 35.0) * (0.35 + 0.65 * max(0.0, ra.trainR)) else 0.0
            val score = lScore + rScore
            if (score > bestJointScore) {
                bestJointScore = score
                bestSharedLag = lag
                bestLeftAnchor = la
                bestRightAnchor = ra
            }
        }

        fun buildEyeResult(
            eye: String,
            allSorted: List<GlintObservationFrame>,
            prep: List<PreparedFrame>,
            trainAnchor: TrainAnchor?,
        ): CornealCodeV8Result? {
            if (allSorted.isEmpty()) return null
            if (prep.size < 24 || trainAnchor == null) {
                return CornealCodeV8Analyzer.analyze(
                    eye = eye,
                    frames = allSorted,
                    displayEvents = sortedEvents,
                    startHostTimeSec = startHostTimeSec,
                    durationSec = durationSec,
                    chipSec = chipSec,
                    scheme = scheme,
                    stimulusDiameterMm = stimulusDiameterMm,
                    searchRadiusFraction = searchRadiusFraction,
                    fps = fps,
                    cornealRadiusMm = cornealRadiusMm,
                    lagPriorSec = bestSharedLag,
                )
            }

            val registered = if (eye == "LEFT") leftRegistered else rightRegistered
            val probeR = max(2, (0.11 * rPx).roundToInt())
            val ax = trainAnchor.anchorPx.roundToInt().coerceIn(1, n - 2)
            val ay = trainAnchor.anchorPy.roundToInt().coerceIn(1, n - 2)
            val x0 = max(1, ax - probeR)
            val x1 = min(n - 2, ax + probeR)
            val y0 = max(1, ay - probeR)
            val y1 = min(n - 2, ay + probeR)

            // 仅基于前半段 OFF 均值（零留出泄漏）识别静态亮干扰像素（上眼睑皮肤亮边/睫毛/静态镜片反光），
            // 防止局部 DoG max() 被上眼睑亮边抢峰，同时将亮肤色像素从同心核外环中剔除
            val trainOffDog = dogBandpass(trainAnchor.offMean, n, sigmaInner, sigmaOuter)
            val mainReg = buildSampleRegions(
                anchorX = trainAnchor.anchorPx,
                anchorY = trainAnchor.anchorPy,
                peakVal = trainAnchor.peakVal,
                offMean = trainAnchor.offMean,
                offDog = trainOffDog,
                diffDog = trainAnchor.diffDog,
                n = n,
                rPx = rPx,
                probeRadiusPx = if (registered) 0 else probeR,
            )

            val openPrep = prep.filter { it.obs.visible && it.obs.eyeOpen }
            if (openPrep.size < 24) return null

            fun extractWaveforms(reg: SampleRegions): Pair<DoubleArray, DoubleArray> {
                val sMax = DoubleArray(openPrep.size)
                val sCore = DoubleArray(openPrep.size)
                for (i in openPrep.indices) {
                    val pf = openPrep[i]
                    var m = Float.NEGATIVE_INFINITY
                    for (k in reg.probeIdx) {
                        val v = pf.dog[k]
                        if (v > m) m = v
                    }
                    sMax[i] = if (m.isFinite()) m.toDouble() else 0.0
                    if (reg.coreIdx.isNotEmpty() && reg.ringIdx.isNotEmpty()) {
                        var cs = 0.0
                        for (k in reg.coreIdx) cs += pf.patch[k]
                        var rs = 0.0
                        for (k in reg.ringIdx) rs += pf.patch[k]
                        sCore[i] = cs / reg.coreIdx.size - rs / reg.ringIdx.size
                    }
                }
                return sMax to sCore
            }
            val (sigLocalMax, sigFixedCore) = extractWaveforms(mainReg)

            val trIndices = ArrayList<Int>()
            val teIndices = ArrayList<Int>()
            for (i in openPrep.indices) {
                if (openPrep[i].obs.hostTimeSec - startHostTimeSec < halfDur) trIndices.add(i) else teIndices.add(i)
            }
            if (trIndices.size < 12 || teIndices.size < 12) return null

            // 严格仅在前半段（trIndices）挑选 (探针模式, eyeLag ∈ sharedLag ± 16.7ms)；
            // 对半程波形做对称 ±3.5 MAD Winsorize，抑制半闭眼眨眼过渡帧单点尖峰且不引入任何码元信息泄漏
            var bestTrainR = Double.NEGATIVE_INFINITY
            var eyeLag = bestSharedLag
            var chosenSig = sigLocalMax
            val eyeLagCandidates = listOf(-1, 0, 1).map { step -> (bestSharedLag + step / 60.0).coerceIn(0.0, 0.22) }.distinct()
            for (sigArr in listOf(sigLocalMax, sigFixedCore)) {
                val xTrain = winsorizeMad(trIndices.map { sigArr[it] })
                for (candLag in eyeLagCandidates) {
                    val yTrain = trIndices.map { lookupCode(openPrep[it].obs.hostTimeSec - candLag, 0) }
                    val r = CornealCodeV8Analyzer.pearson(xTrain, yTrain)
                    if (r != null && r > bestTrainR) {
                        bestTrainR = r
                        eyeLag = candLag
                        chosenSig = sigArr
                    }
                }
            }
            if (!bestTrainR.isFinite()) return null

            // 严格在完全留出的后半段（teIndices）计算 heldOutR 与全部 63 个错位码零分布
            val yTest = teIndices.map { lookupCode(openPrep[it].obs.hostTimeSec - eyeLag, 0) }
            val shiftNullTargets = (1 until 64).map { sh ->
                teIndices.map { lookupCode(openPrep[it].obs.hostTimeSec - eyeLag, sh) }
            }
            val xTest = winsorizeMad(teIndices.map { chosenSig[it] })
            val heldOutR = CornealCodeV8Analyzer.pearson(xTest, yTest)
            val shiftNulls = shiftNullTargets.mapNotNull { target ->
                CornealCodeV8Analyzer.pearson(xTest, target)
            }
            val maxWrongR = shiftNulls.maxOfOrNull { abs(it) } ?: 1.0
            val codeVerifiedRaw = bestTrainR >= 0.35 && (heldOutR ?: -1.0) >= 0.30 && (heldOutR ?: -1.0) > maxWrongR + 0.15

            // 2) 用精确 eyeLag 划分全期稳定 ON / OFF 帧，求 (ON - OFF) 差分 DoG 亚像素映光中心 + 实测斑径 + OFF 水平虹膜缘精修圆心
            val onSumAll = FloatArray(n * n)
            val offSumAll = FloatArray(n * n)
            var onCountAll = 0
            var offCountAll = 0
            val phaseByFrame = HashMap<Int, LabEmissionPhase>(allSorted.size * 2)
            for (row in allSorted) {
                phaseByFrame[row.frameIndex] = exactPhaseAt(row.hostTimeSec, row.exposureSec, eyeLag)
            }
            for (pf in openPrep) {
                val ph = phaseByFrame[pf.obs.frameIndex] ?: LabEmissionPhase.UNKNOWN
                if (ph == LabEmissionPhase.ON) {
                    for (k in onSumAll.indices) onSumAll[k] += pf.patch[k]
                    onCountAll++
                } else if (ph == LabEmissionPhase.OFF || ph == LabEmissionPhase.DIM) {
                    for (k in offSumAll.indices) offSumAll[k] += pf.patch[k]
                    offCountAll++
                }
            }

            val offMeanAll = if (offCountAll > 0) {
                FloatArray(n * n) { k -> offSumAll[k] / offCountAll }
            } else {
                openPrep.first().patch
            }

            var refPx = trainAnchor.anchorPx
            var refPy = trainAnchor.anchorPy
            var diffAllOpt: FloatArray? = null
            var mainSpotShape: SpotShapeMetric? = null
            if (onCountAll >= 6 && offCountAll >= 6) {
                val diffAll = FloatArray(n * n) { k -> onSumAll[k] / onCountAll - offMeanAll[k] }
                diffAllOpt = diffAll
                val dogAll = dogBandpass(diffAll, n, sigmaInner, sigmaOuter)
                var bestV = Float.NEGATIVE_INFINITY
                var bx = ax
                var by = ay
                for (y in y0..y1) {
                    val off = y * n
                    for (x in x0..x1) {
                        val v = dogAll[off + x]
                        if (v > bestV) {
                            bestV = v
                            bx = x
                            by = y
                        }
                    }
                }
                if (bestV.isFinite()) {
                    val (sxP, syP) = subpixelPeak2D(dogAll, n, bx, by)
                    refPx = sxP
                    refPy = syP
                }
                mainSpotShape = measureSpotShapePatch(diffAll, n, refPx, refPy, rPx)
            }
            val refinedRelX = (refPx - halfN) / rPx
            val refinedRelY = (refPy - halfN) / rPx

            val medIrisDiamPx = median(allSorted.filter { it.visible && it.irisRadiusPx > 0.0 }.map { it.irisRadiusPx * 2.0 })
            val patchToOrigScale = if (medIrisDiamPx != null) (medIrisDiamPx * 0.5) / rPx else 1.0
            val observedOrigDiameterPx = mainSpotShape?.diameterPatchPx?.let { it * patchToOrigScale }

            val opticalBudget = OpticalBudgetEstimate.build(
                distancesCm = allSorted.filter { it.visible && it.distanceCm > 0.0 }.map { it.distanceCm },
                irisDiametersPx = allSorted.filter { it.visible && it.irisRadiusPx > 0.0 }.map { it.irisRadiusPx * 2.0 },
                observedDiametersPx = listOfNotNull(observedOrigDiameterPx),
                sourceMm = stimulusDiameterMm,
                radiusMm = cornealRadiusMm,
            )

            fun isBroadSpotAgainstBudget(shape: SpotShapeMetric?): Boolean {
                val budget = opticalBudget ?: return false
                if (shape == null || budget.expectedDiameterPx <= 0.0) return false
                val obsOrigPx = shape.diameterPatchPx * patchToOrigScale
                val ratio = obsOrigPx / budget.expectedDiameterPx
                return ratio > 2.6 && obsOrigPx > max(12.5, budget.expectedMaxPx * 2.05) && shape.compactness < 0.58
            }

            // 问题一门控 A：同眼空间分离（≥0.16R）次强「紧凑」同码峰独立竞争检验；
            // 为每个紧凑次峰单独在后半段计算 63 个错位码零分布基线，只有当两个分离峰分别独立通过验码且相关性接近时才触发模糊拒判；
            // 若次强峰实测斑径已远超近轴预算（宽弥散镜片眩光），则直接判为已知大斑而非同尺度角膜模糊，不误伤真映光
            var maxCompetingTeR = 0.0
            var anyCompetingPassedShiftNull = false
            if (codeVerifiedRaw && trainAnchor.candidates.size > 1) {
                for (cand in trainAnchor.candidates) {
                    val distFromMain = hypot(cand.cx - refPx, cand.cy - refPy)
                    if (distFromMain < 0.16 * rPx) continue
                    if (cand.trainR < 0.30 || cand.snr < max(2.5, trainAnchor.snr * 0.35)) continue
                    val candShape = diffAllOpt?.let { dArr ->
                        measureSpotShapePatch(dArr, n, cand.cx.toDouble(), cand.cy.toDouble(), rPx)
                    }
                    if (isBroadSpotAgainstBudget(candShape)) continue
                    val cReg = buildSampleRegions(
                        anchorX = cand.cx.toDouble(),
                        anchorY = cand.cy.toDouble(),
                        peakVal = cand.peakVal,
                        offMean = trainAnchor.offMean,
                        offDog = trainOffDog,
                        diffDog = trainAnchor.diffDog,
                        n = n,
                        rPx = rPx,
                        probeRadiusPx = if (registered) 0 else probeR,
                    )
                    val (cMax, cCore) = extractWaveforms(cReg)
                    val xCandMax = winsorizeMad(teIndices.map { cMax[it] })
                    val rMaxTe = CornealCodeV8Analyzer.pearson(xCandMax, yTest) ?: 0.0
                    val xCandCore = if (cReg.coreIdx.isNotEmpty() && cReg.ringIdx.isNotEmpty()) {
                        winsorizeMad(teIndices.map { cCore[it] })
                    } else null
                    val rCoreTe = xCandCore?.let { CornealCodeV8Analyzer.pearson(it, yTest) } ?: 0.0
                    val (cTeR, xCandWinner) = if (rCoreTe > rMaxTe && xCandCore != null) {
                        rCoreTe to xCandCore
                    } else {
                        rMaxTe to xCandMax
                    }
                    maxCompetingTeR = max(maxCompetingTeR, cTeR)
                    if (cTeR >= 0.34) {
                        val candMaxWrongR = shiftNullTargets
                            .mapNotNull { target -> CornealCodeV8Analyzer.pearson(xCandWinner, target) }
                            .maxOfOrNull { abs(it) } ?: 1.0
                        if (cTeR > candMaxWrongR + 0.12) {
                            anyCompetingPassedShiftNull = true
                        }
                    }
                }
            }
            val competingAmbiguity = if (heldOutR != null && heldOutR > 0.05 && maxCompetingTeR > 0.0) {
                (maxCompetingTeR / heldOutR).coerceIn(0.0, 1.0)
            } else 0.0
            val competingCodedRejected = codeVerifiedRaw &&
                anyCompetingPassedShiftNull &&
                competingAmbiguity >= 0.75

            // 问题一门控 B：实测斑径 FWHM 对照近轴凸面镜光学预算，拦截高曲率镜片宽弥散同码假峰
            val broadSpotRejected = codeVerifiedRaw && isBroadSpotAgainstBudget(mainSpotShape)

            val gateRejection = when {
                competingCodedRejected -> "DUAL_CODED_AMBIGUITY"
                broadSpotRejected -> "BROAD_GLARE_SPOT"
                else -> null
            }
            val verified = codeVerifiedRaw && gateRejection == null

            // OFF 均值图左右水平虹膜缘梯度圆心精修（避开上下眼睑遮挡）
            val irisRef = refineIrisCenterHorizontalLimb(offMeanAll, n, rPx)

            // 3) 生成与 CornealCodeV8Result 100% 兼容的逐帧估计（用于散点图、叠加视频与 3D 反演）
            val sigByFrame = HashMap<Int, Double>(openPrep.size * 2)
            val prepByFrame = HashMap<Int, PreparedFrame>(openPrep.size * 2)
            for (i in openPrep.indices) {
                sigByFrame[openPrep[i].obs.frameIndex] = chosenSig[i]
                prepByFrame[openPrep[i].obs.frameIndex] = openPrep[i]
            }

            val rxInt = refPx.roundToInt()
            val ryInt = refPy.roundToInt()
            // 收紧单帧追踪窗（±0.065R）并施加锚点高斯先验，杜绝戴镜移动反光在窗边偷峰引发 ±12px 单帧跳变
            val trackR = max(2, (0.065 * rPx).roundToInt())
            val trackSigma2 = (0.055 * rPx) * (0.055 * rPx)
            val tx0 = max(1, rxInt - trackR)
            val tx1 = min(n - 2, rxInt + trackR)
            val ty0 = max(1, ryInt - trackR)
            val ty1 = min(n - 2, ryInt + trackR)

            val frameEstimates = allSorted.map { row ->
                val phase = phaseByFrame[row.frameIndex] ?: LabEmissionPhase.UNKNOWN
                val sig = sigByFrame[row.frameIndex]
                val expected = OpticalBudgetEstimate.expectedDiameterPx(
                    distanceCm = row.distanceCm,
                    irisPixels = row.irisRadiusPx * 2.0,
                    sourceMm = stimulusDiameterMm,
                    radiusMm = cornealRadiusMm,
                ) ?: 3.0
                val pf = prepByFrame[row.frameIndex]
                if (!row.visible || !row.eyeOpen || row.irisRadiusPx < 6.0 || pf == null) {
                    LabGlintFrameEstimate(
                        frameIndex = row.frameIndex,
                        hostTimeSec = row.hostTimeSec,
                        confidence = 0.0,
                        source = LabGlintSource.UNAVAILABLE,
                        expectedDiameterPx = expected,
                        emissionPhase = phase,
                        signal = sig,
                        independentSignal = sig,
                    )
                } else if (phase == LabEmissionPhase.ON && verified) {
                    // 稳定 ON 帧：在 (patch - offMeanAll) 的带通差分小窗内做 MAP 空间先验门控亚像素微调
                    val residual = FloatArray(n * n) { k -> pf.patch[k] - offMeanAll[k] }
                    val resDog = dogBandpass(residual, n, sigmaInner, sigmaOuter)
                    var bestWeighted = Double.NEGATIVE_INFINITY
                    var bestRaw = Float.NEGATIVE_INFINITY
                    var fx = rxInt
                    var fy = ryInt
                    for (y in ty0..ty1) {
                        val dy = y - refPy
                        val off = y * n
                        for (x in tx0..tx1) {
                            val dx = x - refPx
                            val rawV = resDog[off + x]
                            if (rawV <= 0f) continue
                            val w = exp(-0.5 * (dx * dx + dy * dy) / trackSigma2)
                            val wv = rawV.toDouble() * w
                            if (wv > bestWeighted) {
                                bestWeighted = wv
                                bestRaw = rawV
                                fx = x
                                fy = y
                            }
                        }
                    }
                    val (fpx, fpy) = if (bestRaw > 2.5f) subpixelPeak2D(resDog, n, fx, fy) else (refPx to refPy)
                    val fRelX = (fpx - halfN) / rPx
                    val fRelY = (fpy - halfN) / rPx
                    val gx = row.irisCenterX + fRelX * row.irisRadiusPx
                    val gy = row.irisCenterY + fRelY * row.irisRadiusPx
                    val conf = if (bestRaw > 2.5f) (0.65 + min(0.30, (heldOutR ?: 0.5) * 0.35)) else 0.45
                    val src = if (bestRaw > 2.5f) LabGlintSource.OBSERVED else LabGlintSource.WEAK
                    LabGlintFrameEstimate(
                        frameIndex = row.frameIndex,
                        hostTimeSec = row.hostTimeSec,
                        imageX = gx,
                        imageY = gy,
                        measurementX = gx,
                        measurementY = gy,
                        irisRelX = fRelX,
                        irisRelY = fRelY,
                        confidence = conf,
                        source = src,
                        uncertaintyPx = if (src == LabGlintSource.OBSERVED) 0.45 else 1.2,
                        signal = sig,
                        independentSignal = sig,
                        independentSource = src,
                        expectedDiameterPx = expected,
                        observedDiameterPx = observedOrigDiameterPx ?: expected,
                        ambiguity = competingAmbiguity,
                        emissionPhase = phase,
                    )
                } else {
                    val predX = row.irisCenterX + refinedRelX * row.irisRadiusPx
                    val predY = row.irisCenterY + refinedRelY * row.irisRadiusPx
                    val isOff = phase.inhibitsMeasurement
                    LabGlintFrameEstimate(
                        frameIndex = row.frameIndex,
                        hostTimeSec = row.hostTimeSec,
                        imageX = if (verified) predX else null,
                        imageY = if (verified) predY else null,
                        irisRelX = if (verified) refinedRelX else null,
                        irisRelY = if (verified) refinedRelY else null,
                        confidence = if (verified && !isOff) 0.2 else 0.0,
                        source = if (verified) LabGlintSource.PREDICTED else LabGlintSource.UNAVAILABLE,
                        uncertaintyPx = if (verified) 1.5 else 100.0,
                        signal = sig,
                        independentSignal = sig,
                        expectedDiameterPx = expected,
                        emissionPhase = phase,
                        timingSuppressed = isOff && verified,
                    )
                }
            }

            val confs = frameEstimates.map { it.confidence }.sorted()
            val medConf = if (confs.isEmpty()) 0.0 else confs[confs.size / 2]
            val audit = LabEmissionAudit(
                stableOnFrames = frameEstimates.count { it.emissionPhase == LabEmissionPhase.ON },
                stableDimFrames = frameEstimates.count { it.emissionPhase == LabEmissionPhase.DIM },
                stableOffFrames = frameEstimates.count { it.emissionPhase == LabEmissionPhase.OFF },
                transitionFrames = frameEstimates.count { it.emissionPhase == LabEmissionPhase.TRANSITION },
                unknownFrames = frameEstimates.count { it.emissionPhase == LabEmissionPhase.UNKNOWN },
                independentDimMeasurements = 0,
                independentOffMeasurements = 0,
                suppressedMeasurements = frameEstimates.count { it.timingSuppressed },
                finalDimMeasurements = 0,
                finalOffMeasurements = 0,
                lagUsedMs = eyeLag * 1000.0,
            )
            val strideWf = max(1, frameEstimates.size / 180)
            val waveform = frameEstimates.filterIndexed { idx, _ -> idx % strideWf == 0 }.map { e ->
                val code = lookupCode(e.hostTimeSec - eyeLag, 0)
                LabWaveformPoint(
                    tSec = (e.hostTimeSec - startHostTimeSec).coerceAtLeast(0.0),
                    signal = e.independentSignal ?: e.signal ?: 0.0,
                    alignedCode = code,
                    phase = e.emissionPhase,
                )
            }
            val margin = heldOutR?.let { it - maxWrongR }

            return CornealCodeV8Result(
                eye = eye,
                totalFrames = frameEstimates.size,
                observedFrames = frameEstimates.count { it.source == LabGlintSource.OBSERVED },
                weakFrames = frameEstimates.count { it.source == LabGlintSource.WEAK },
                predictedFrames = frameEstimates.count { it.source == LabGlintSource.PREDICTED },
                unavailableFrames = frameEstimates.count { it.source == LabGlintSource.UNAVAILABLE },
                medianConfidence = medConf,
                trainCorrelation = bestTrainR,
                heldOutCorrelation = heldOutR,
                maxWrongCodeCorrelation = maxWrongR,
                codeMargin = margin,
                lagMs = eyeLag * 1000.0,
                codeVerified = verified,
                referenceRelX = refinedRelX,
                referenceRelY = refinedRelY,
                searchRadiusFraction = searchRadiusFraction,
                shiftNullCorrelations = shiftNulls,
                waveform = waveform,
                emissionAudit = audit,
                opticalBudget = opticalBudget,
                frames = frameEstimates,
                irisRefineRelX = irisRef.shiftRelX,
                irisRefineRelY = irisRef.shiftRelY,
                irisRefineScore = irisRef.score,
                competingCodeAmbiguity = competingAmbiguity.takeIf { it > 0.0 },
                opticalGateRejection = gateRejection,
                analysisMethod = "v1.0-ptmf-limb",
            )
        }

        val lRes = buildEyeResult("LEFT", lSorted, lPrep, bestLeftAnchor)
        val rRes = buildEyeResult("RIGHT", rSorted, rPrep, bestRightAnchor)
        return lRes to rRes
    }

    /**
     * 在无屏幕映光干扰的 OFF 均值眼区图上，沿左右水平虹膜缘弧段（-28°..+28° 与 152°..208°，避开上下眼睑遮挡）
     * 最大化双侧对称外向径向梯度 + 巩膜/虹膜灰度对比度，精修 MediaPipe 虹膜圆心。
     */
    fun refineIrisCenterHorizontalLimb(offMeanPatch: FloatArray, n: Int, rPx: Double): IrisRefinement {
        if (offMeanPatch.size < n * n || n < 24 || rPx < 8.0) return IrisRefinement(0.0, 0.0, 0.0)
        val sm = gaussianBlur(offMeanPatch, n, max(0.8, 0.039 * rPx))

        // 3×3 Sobel 梯度（与 OpenCV Sobel ksize=3 等效）
        val gx = FloatArray(n * n)
        val gy = FloatArray(n * n)
        for (y in 1 until n - 1) {
            val r0 = (y - 1) * n
            val r1 = y * n
            val r2 = (y + 1) * n
            for (x in 1 until n - 1) {
                val p00 = sm[r0 + x - 1]; val p01 = sm[r0 + x]; val p02 = sm[r0 + x + 1]
                val p10 = sm[r1 + x - 1]; val p12 = sm[r1 + x + 1]
                val p20 = sm[r2 + x - 1]; val p21 = sm[r2 + x]; val p22 = sm[r2 + x + 1]
                gx[r1 + x] = -p00 + p02 - 2f * p10 + 2f * p12 - p20 + p22
                gy[r1 + x] = -p00 - 2f * p01 - p02 + p20 + 2f * p21 + p22
            }
        }

        val anglesDeg = ((-28..28 step 4) + (152..208 step 4)).toList()
        val m = anglesDeg.size
        val half = m / 2
        val cosA = DoubleArray(m) { cos(anglesDeg[it] * PI / 180.0) }
        val sinA = DoubleArray(m) { sin(anglesDeg[it] * PI / 180.0) }

        val cx0 = n * 0.5
        val cy0 = n * 0.5
        val dxGrid = DoubleArray(19) { i -> (-0.26 + 0.52 * i / 18.0) * rPx }
        // 水平弧段（±28°）对垂直位置几乎不可观，锁定 dy = 0 杜绝单眼垂直圆心随机跳格（±3–6Δ 假垂直偏斜）
        val rScales = doubleArrayOf(0.94, 1.00, 1.06)

        val rightGrad = DoubleArray(half)
        val leftGrad = DoubleArray(half)
        val rightCon = DoubleArray(half)
        val leftCon = DoubleArray(half)

        var bestScore = Double.NEGATIVE_INFINITY
        var bestDx = 0.0

        for (rs in rScales) {
            val rTry = rs * rPx
            for (dx in dxGrid) {
                val cx = cx0 + dx
                val cy = cy0
                for (k in 0 until m) {
                    val ca = cosA[k]
                    val sa = sinA[k]
                    val px = (cx + rTry * ca).roundToInt().coerceIn(1, n - 2)
                    val py = (cy + rTry * sa).roundToInt().coerceIn(1, n - 2)
                    val rg = gx[py * n + px] * ca + gy[py * n + px] * sa

                    val pxIn = (cx + 0.65 * rTry * ca).roundToInt().coerceIn(1, n - 2)
                    val pyIn = (cy + 0.65 * rTry * sa).roundToInt().coerceIn(1, n - 2)
                    val pxOut = (cx + 1.16 * rTry * ca).roundToInt().coerceIn(1, n - 2)
                    val pyOut = (cy + 1.16 * rTry * sa).roundToInt().coerceIn(1, n - 2)
                    val con = (sm[pyOut * n + pxOut] - sm[pyIn * n + pxIn]).toDouble()

                    if (k < half) {
                        rightGrad[k] = rg
                        rightCon[k] = con
                    } else {
                        leftGrad[k - half] = rg
                        leftCon[k - half] = con
                    }
                }
                val sRight = fastMedian(rightGrad) + 0.35 * fastMedian(rightCon)
                val sLeft = fastMedian(leftGrad) + 0.35 * fastMedian(leftCon)
                if (sRight <= 0.0 || sLeft <= 0.0) continue
                val prior = exp(-0.5 * ((dx / (0.28 * rPx)) * (dx / (0.28 * rPx))))
                val score = sqrt(sRight * sLeft) * prior
                if (score > bestScore) {
                    bestScore = score
                    bestDx = dx
                }
            }
        }
        if (!bestScore.isFinite() || bestScore < 6.0) {
            return IrisRefinement(0.0, 0.0, 0.0)
        }
        return IrisRefinement(bestDx / rPx, 0.0, bestScore)
    }

    internal fun dogBandpass(img: FloatArray, n: Int, sigmaInner: Double, sigmaOuter: Double): FloatArray {
        val g1 = gaussianBlur(img, n, sigmaInner)
        val g2 = gaussianBlur(img, n, sigmaOuter)
        return FloatArray(img.size) { k -> g1[k] - g2[k] }
    }

    internal fun gaussianBlur(img: FloatArray, n: Int, sigma: Double): FloatArray {
        if (sigma <= 0.15) return img.copyOf()
        val radius = max(1, ceil(sigma * 3.0).toInt())
        val kernel = FloatArray(radius * 2 + 1)
        var sum = 0.0
        val denom = 2.0 * sigma * sigma
        for (i in -radius..radius) {
            val v = exp(-(i * i) / denom)
            kernel[i + radius] = v.toFloat()
            sum += v
        }
        val invSum = (1.0 / sum).toFloat()
        for (i in kernel.indices) kernel[i] *= invSum

        val tmp = FloatArray(n * n)
        for (y in 0 until n) {
            val off = y * n
            for (x in 0 until n) {
                var acc = 0f
                for (k in -radius..radius) {
                    val xx = (x + k).coerceIn(0, n - 1)
                    acc += img[off + xx] * kernel[k + radius]
                }
                tmp[off + x] = acc
            }
        }
        val out = FloatArray(n * n)
        for (y in 0 until n) {
            val off = y * n
            for (x in 0 until n) {
                var acc = 0f
                for (k in -radius..radius) {
                    val yy = (y + k).coerceIn(0, n - 1)
                    acc += tmp[yy * n + x] * kernel[k + radius]
                }
                out[off + x] = acc
            }
        }
        return out
    }

    private fun subpixelPeak2D(img: FloatArray, n: Int, px: Int, py: Int): Pair<Double, Double> {
        if (px <= 1 || px >= n - 2 || py <= 1 || py >= n - 2) return px.toDouble() to py.toDouble()
        var minVal = Float.POSITIVE_INFINITY
        for (dy in -1..1) {
            val off = (py + dy) * n
            for (dx in -1..1) {
                val v = img[off + px + dx]
                if (v < minVal) minVal = v
            }
        }
        val floor = max(0f, minVal)
        var sumW = 0.0
        var sumDx = 0.0
        var sumDy = 0.0
        for (dy in -1..1) {
            val off = (py + dy) * n
            for (dx in -1..1) {
                val w = max(0f, img[off + px + dx] - floor).toDouble()
                sumW += w
                sumDx += dx * w
                sumDy += dy * w
            }
        }
        if (sumW <= 1e-6) return px.toDouble() to py.toDouble()
        return (px + sumDx / sumW) to (py + sumDy / sumW)
    }

    private fun winsorizeMad(values: List<Double>, k: Double = 3.5): List<Double> {
        if (values.size < 6) return values
        val med = median(values) ?: return values
        val mad = (median(values.map { abs(it - med) }) ?: 0.0) * 1.4826
        if (mad < 1e-6) return values
        val lo = med - k * mad
        val hi = med + k * mad
        return values.map { it.coerceIn(lo, hi) }
    }

    private fun buildSampleRegions(
        anchorX: Double,
        anchorY: Double,
        peakVal: Float,
        offMean: FloatArray,
        offDog: FloatArray,
        diffDog: FloatArray,
        n: Int,
        rPx: Double,
        probeRadiusPx: Int,
    ): SampleRegions {
        val ax = anchorX.roundToInt().coerceIn(1, n - 2)
        val ay = anchorY.roundToInt().coerceIn(1, n - 2)
        val anchorIdx = ay * n + ax
        val offGrayThresh = offMean[anchorIdx] + 18.0f
        val offDogThresh = max(offDog[anchorIdx] + 1.5f, 2.0f)
        val protectDiffThresh = peakVal * 0.30f

        val x0 = max(1, ax - probeRadiusPx)
        val x1 = min(n - 2, ax + probeRadiusPx)
        val y0 = max(1, ay - probeRadiusPx)
        val y1 = min(n - 2, ay + probeRadiusPx)
        val probeIdx = ArrayList<Int>((x1 - x0 + 1) * (y1 - y0 + 1))
        for (y in y0..y1) {
            val dy = y - anchorY
            val off = y * n
            for (x in x0..x1) {
                val dx = x - anchorX
                val k = off + x
                val isProtected = (dx * dx + dy * dy <= 2.25) || (diffDog[k] >= protectDiffThresh)
                val isStaticBright = (offMean[k] > offGrayThresh) || (offDog[k] > offDogThresh)
                if (isProtected || !isStaticBright) probeIdx.add(k)
            }
        }
        if (probeIdx.isEmpty()) probeIdx.add(anchorIdx)

        val coreR2 = (0.07 * rPx) * (0.07 * rPx)
        val ringIn2 = (0.13 * rPx) * (0.13 * rPx)
        val ringOut2 = (0.22 * rPx) * (0.22 * rPx)
        val pad = ceil(0.24 * rPx).toInt()
        val coreIdx = ArrayList<Int>()
        val ringIdxAll = ArrayList<Int>()
        val ringIdxClean = ArrayList<Int>()
        for (y in max(0, ay - pad)..min(n - 1, ay + pad)) {
            val dy = y - anchorY
            for (x in max(0, ax - pad)..min(n - 1, ax + pad)) {
                val dx = x - anchorX
                val d2 = dx * dx + dy * dy
                val k = y * n + x
                if (d2 <= coreR2) {
                    coreIdx.add(k)
                } else if (d2 in ringIn2..ringOut2) {
                    ringIdxAll.add(k)
                    if (offMean[k] <= offGrayThresh) ringIdxClean.add(k)
                }
            }
        }
        val ringIdx = if (ringIdxClean.size >= 4) ringIdxClean else ringIdxAll
        return SampleRegions(probeIdx.toIntArray(), coreIdx.toIntArray(), ringIdx.toIntArray())
    }

    private data class SpotShapeMetric(
        val diameterPatchPx: Double,
        val compactness: Double,
    )

    /**
     * 在全期 (ON - OFF) 线性差分眼区图上沿 8 方向射线实测半高全宽（FWHM）等效直径与局部紧凑度。
     * 射线在触及半高或相邻光晕波谷时即停止，防止紧邻镜片宽雾晕导致连通域溢漏；
     * 仅当斑径远超近轴预算且局部紧凑度较低时，才判定为宽弥散镜片假峰。
     */
    private fun measureSpotShapePatch(
        diffAll: FloatArray,
        n: Int,
        refPx: Double,
        refPy: Double,
        rPx: Double,
    ): SpotShapeMetric? {
        val cx = refPx.roundToInt().coerceIn(1, n - 2)
        val cy = refPy.roundToInt().coerceIn(1, n - 2)
        val innerIn2 = (0.11 * rPx) * (0.11 * rPx)
        val innerOut2 = (0.19 * rPx) * (0.19 * rPx)
        val bgIn2 = (0.30 * rPx) * (0.30 * rPx)
        val bgOut2 = (0.48 * rPx) * (0.48 * rPx)
        val bgPad = ceil(0.50 * rPx).toInt()
        val innerSamples = ArrayList<Double>()
        val bgSamples = ArrayList<Double>()
        for (y in max(0, cy - bgPad)..min(n - 1, cy + bgPad)) {
            val dy = y - refPy
            val off = y * n
            for (x in max(0, cx - bgPad)..min(n - 1, cx + bgPad)) {
                val dx = x - refPx
                val d2 = dx * dx + dy * dy
                val v = diffAll[off + x].toDouble()
                if (d2 in innerIn2..innerOut2) innerSamples.add(v)
                if (d2 in bgIn2..bgOut2) bgSamples.add(v)
            }
        }
        val bg = (median(bgSamples) ?: 0.0).toFloat()
        val innerCollar = (median(innerSamples) ?: bg.toDouble()).toFloat()

        var sx = cx
        var sy = cy
        var bestVal = Float.NEGATIVE_INFINITY
        for (y in max(0, cy - 2)..min(n - 1, cy + 2)) {
            val off = y * n
            for (x in max(0, cx - 2)..min(n - 1, cx + 2)) {
                val v = diffAll[off + x]
                if (v > bestVal) {
                    bestVal = v
                    sx = x
                    sy = y
                }
            }
        }
        val peakHeight = bestVal - bg
        if (!peakHeight.isFinite() || peakHeight < 4.5f) return null
        val halfThresh = bg + 0.50f * peakHeight
        val compactness = ((bestVal - innerCollar) / max(1e-3f, peakHeight)).toDouble().coerceIn(0.0, 1.5)

        val maxRay = max(4.0, 0.36 * rPx)
        val halfRadii = DoubleArray(8)
        for (dirIdx in 0 until 8) {
            val ang = dirIdx * (PI / 4.0)
            val ca = cos(ang)
            val sa = sin(ang)
            var prevV = bestVal
            var hitR = maxRay
            var step = 0.5
            while (step <= maxRay) {
                val px = (sx + step * ca).roundToInt().coerceIn(0, n - 1)
                val py = (sy + step * sa).roundToInt().coerceIn(0, n - 1)
                val v = diffAll[py * n + px]
                if (v <= halfThresh || (step >= 1.5 && v > prevV + 0.6f)) {
                    hitR = step
                    break
                }
                if (v < prevV) prevV = v
                step += 0.5
            }
            halfRadii[dirIdx] = hitR
        }
        halfRadii.sort()
        val medianHalfR = 0.5 * (halfRadii[3] + halfRadii[4])
        return SpotShapeMetric(
            diameterPatchPx = max(1.2, 2.0 * medianHalfR),
            compactness = compactness,
        )
    }

    private fun fastMedian(values: DoubleArray): Double {
        val copy = values.copyOf()
        copy.sort()
        val mid = copy.size / 2
        return if (copy.size % 2 == 0) (copy[mid - 1] + copy[mid]) * 0.5 else copy[mid]
    }
}
