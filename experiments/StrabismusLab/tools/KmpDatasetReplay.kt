import com.zkyjss.eyeproject.core.model.NormalizedEyePatch
import com.zkyjss.eyeproject.strabismuslab.CornealCodePtmfAnalyzer
import com.zkyjss.eyeproject.strabismuslab.CornealOptics3D
import com.zkyjss.eyeproject.strabismuslab.GlintObservationFrame
import com.zkyjss.eyeproject.strabismuslab.LabCameraIntrinsics
import com.zkyjss.eyeproject.strabismuslab.LabCodingScheme
import com.zkyjss.eyeproject.strabismuslab.LabDisplayEvent
import com.zkyjss.eyeproject.strabismuslab.LabSessionReport
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

@Serializable
private data class CachedFrameRow(
    val frameIndex: Int,
    val hostTimeSec: Double,
    val exposureSec: Double,
    val distanceCm: Double,
    val lx: Double? = null,
    val ly: Double? = null,
    val ld: Double? = null,
    val lOff: Int = -1,
    val lOpen: Boolean = true,
    val rx: Double? = null,
    val ry: Double? = null,
    val rd: Double? = null,
    val rOff: Int = -1,
    val rOpen: Boolean = true,
)

@Serializable
private data class DisplayEventRow(
    val hostTimeSec: Double,
    val callbackHostTimeSec: Double,
    val intensity: Double,
    val code: Double,
    val chip: Int,
    val elapsedSec: Double,
    val screenBrightness: Double = 1.0,
)

@Serializable
private data class IntrinsicsJson(
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double,
    val lightOffsetXMm: Double = 0.0,
    val lightOffsetYMm: Double = 22.0,
)

@Serializable
private data class DatasetMetaJson(
    val sampleId: String,
    val subjectId: String,
    val targetDistanceCm: Int,
    val glasses: String,
    val glassesLabel: String,
    val durationSec: Int,
    val chipDurationMs: Long,
    val stimulusDiameterMm: Double = 22.0,
    val searchRadiusFraction: Double = 0.80,
    val cameraIntrinsics: IntrinsicsJson,
)

private fun med(xs: List<Double>): Double? {
    if (xs.isEmpty()) return null
    val s = xs.sorted()
    val m = s.size / 2
    return if (s.size % 2 == 0) (s[m - 1] + s[m]) * 0.5 else s[m]
}

private fun sd(xs: List<Double>): Double? {
    if (xs.size < 2) return null
    val mean = xs.average()
    val v = xs.sumOf { (it - mean) * (it - mean) } / (xs.size - 1)
    return sqrt(v)
}

fun main(args: Array<String>) {
    val datasetRoot = File(args.getOrNull(0) ?: """E:\MyProjects\AierEye\StrabismusDataset""")
    val patchCacheRoot = File(args.getOrNull(1) ?: error("需要提供 64x64 patch 缓存目录"))
    val json = Json { ignoreUnknownKeys = true }

    val sampleDirs = datasetRoot.listFiles()
        ?.filter { it.isDirectory && File(it, "dataset_meta.json").isFile }
        ?.sortedBy { it.name }
        .orEmpty()

    data class SampleSummary(
        val id: String,
        val subj: String,
        val dist: Int,
        val gls: String,
        val a0L: Boolean,
        val a0R: Boolean,
        val a0Hde: Double?,
        val a0HoL: Double?,
        val a0HoR: Double?,
        val kmpL: Boolean,
        val kmpR: Boolean,
        val kmpHoL: Double?,
        val kmpHoR: Double?,
        val kmpLagMs: Double?,
        val kmpHde: Double?,
        val kmpHdeSd: Double?,
        val irisShiftL: Double,
        val irisShiftR: Double,
        val runtimeMs: Double,
    )

    val rows = mutableListOf<SampleSummary>()
    val patchSize = 96
    val patchBytes = patchSize * patchSize
    val halfR = 1.45f

    println("=== 真实编译 Kotlin KMP v1.0-ptmf-limb (96x96) 全部 ${sampleDirs.size} 条 iPhone 真机视频回归验证 ===")
    println(
        String.format(
            "%-36s %2s %3s | %5s %7s | %5s %11s %4s | %12s | %11s | %6s",
            "Sample", "D", "G", "A0_OK", "A0_HDE", "KMP", "KMP_ho(L/R)", "lag", "KMP_HDE±SD", "dIris(L/R)", "TimeMs",
        ),
    )
    println("-".repeat(122))

    for (dir in sampleDirs) {
        val meta = json.decodeFromString<DatasetMetaJson>(File(dir, "dataset_meta.json").readText(Charsets.UTF_8))
        val baseline = LabSessionReport.fromJson(File(dir, "session_summary.json").readText(Charsets.UTF_8))
        val events = File(dir, "display_events.jsonl").readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .map { line ->
                val e = json.decodeFromString<DisplayEventRow>(line)
                LabDisplayEvent(e.hostTimeSec, e.callbackHostTimeSec, e.intensity, e.code, e.chip, e.elapsedSec, e.screenBrightness)
            }
            .sortedBy { it.hostTimeSec }

        val cacheDir = File(patchCacheRoot, dir.name)
        val cachedFrames = json.decodeFromString<List<CachedFrameRow>>(File(cacheDir, "frames_index.json").readText(Charsets.UTF_8))
        val leftBin = File(cacheDir, "left_96.bin").readBytes()
        val rightBin = File(cacheDir, "right_96.bin").readBytes()

        val lObs = mutableListOf<GlintObservationFrame>()
        val rObs = mutableListOf<GlintObservationFrame>()
        for (f in cachedFrames) {
            if (f.lx != null && f.ly != null && f.ld != null && f.lOff >= 0 && f.lOff + patchBytes <= leftBin.size) {
                val p = NormalizedEyePatch(patchSize, halfR, leftBin.copyOfRange(f.lOff, f.lOff + patchBytes))
                lObs += GlintObservationFrame(
                    frameIndex = f.frameIndex,
                    hostTimeSec = f.hostTimeSec,
                    irisCenterX = f.lx,
                    irisCenterY = f.ly,
                    irisRadiusPx = f.ld * 0.5,
                    distanceCm = f.distanceCm,
                    exposureSec = f.exposureSec,
                    visible = f.lOpen,
                    candidates = emptyList(),
                    normalizedPatch = p,
                    eyeOpen = f.lOpen,
                )
            }
            if (f.rx != null && f.ry != null && f.rd != null && f.rOff >= 0 && f.rOff + patchBytes <= rightBin.size) {
                val p = NormalizedEyePatch(patchSize, halfR, rightBin.copyOfRange(f.rOff, f.rOff + patchBytes))
                rObs += GlintObservationFrame(
                    frameIndex = f.frameIndex,
                    hostTimeSec = f.hostTimeSec,
                    irisCenterX = f.rx,
                    irisCenterY = f.ry,
                    irisRadiusPx = f.rd * 0.5,
                    distanceCm = f.distanceCm,
                    exposureSec = f.exposureSec,
                    visible = f.rOpen,
                    candidates = emptyList(),
                    normalizedPatch = p,
                    eyeOpen = f.rOpen,
                )
            }
        }

        val startSec = events.first().hostTimeSec
        val t0 = System.nanoTime()
        val (lRes, rRes) = CornealCodePtmfAnalyzer.analyzePair(
            leftFrames = lObs,
            rightFrames = rObs,
            displayEvents = events,
            startHostTimeSec = startSec,
            durationSec = meta.durationSec.toDouble(),
            chipSec = meta.chipDurationMs / 1000.0,
            scheme = LabCodingScheme.M_SEQUENCE,
            stimulusDiameterMm = meta.stimulusDiameterMm,
            searchRadiusFraction = meta.searchRadiusFraction.toFloat(),
            fps = 30,
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

        val intr = LabCameraIntrinsics(
            fx = meta.cameraIntrinsics.fx,
            fy = meta.cameraIntrinsics.fy,
            cx = meta.cameraIntrinsics.cx,
            cy = meta.cameraIntrinsics.cy,
            lightOffsetXMm = meta.cameraIntrinsics.lightOffsetXMm,
            lightOffsetYMm = meta.cameraIntrinsics.lightOffsetYMm,
        )

        var kmpHde: Double? = null
        var kmpSd: Double? = null
        val lShiftX = lRes?.irisRefineRelX ?: 0.0
        val lShiftY = lRes?.irisRefineRelY ?: 0.0
        val rShiftX = rRes?.irisRefineRelX ?: 0.0
        val rShiftY = rRes?.irisRefineRelY ?: 0.0

        if (lRes?.codeVerified == true && rRes?.codeVerified == true &&
            lRes.referenceRelX != null && lRes.referenceRelY != null &&
            rRes.referenceRelX != null && rRes.referenceRelY != null
        ) {
            val medLx = med(cachedFrames.mapNotNull { it.lx })!!
            val medLy = med(cachedFrames.mapNotNull { it.ly })!!
            val medLd = med(cachedFrames.mapNotNull { it.ld })!!
            val medRx = med(cachedFrames.mapNotNull { it.rx })!!
            val medRy = med(cachedFrames.mapNotNull { it.ry })!!
            val medRd = med(cachedFrames.mapNotNull { it.rd })!!
            val nasalSign = if (medRx > medLx) 1.0 else -1.0
            val agg3d = CornealOptics3D.solveBinocular(
                leftIrisX = medLx + lShiftX * medLd * 0.5,
                leftIrisY = medLy + lShiftY * medLd * 0.5,
                leftGlintX = medLx + lRes.referenceRelX!! * medLd * 0.5,
                leftGlintY = medLy + lRes.referenceRelY!! * medLd * 0.5,
                leftIrisDiameterPx = medLd,
                rightIrisX = medRx + rShiftX * medRd * 0.5,
                rightIrisY = medRy + rShiftY * medRd * 0.5,
                rightGlintX = medRx + rRes.referenceRelX!! * medRd * 0.5,
                rightGlintY = medRy + rRes.referenceRelY!! * medRd * 0.5,
                rightIrisDiameterPx = medRd,
                intrinsics = intr,
                nasalSign = nasalSign,
                farFixation = false,
            )
            kmpHde = agg3d?.hdeAsymmetryPrism

            // 计算逐帧稳定 ON 帧 3D SD
            val lByIdx = lRes.frames.associateBy { it.frameIndex }
            val rByIdx = rRes.frames.associateBy { it.frameIndex }
            val perFrameH = cachedFrames.mapNotNull { cf ->
                val le = lByIdx[cf.frameIndex]
                val re = rByIdx[cf.frameIndex]
                if (le?.source?.measured == true && re?.source?.measured == true &&
                    le.measurementX != null && le.measurementY != null &&
                    re.measurementX != null && re.measurementY != null &&
                    cf.lx != null && cf.ly != null && cf.ld != null &&
                    cf.rx != null && cf.ry != null && cf.rd != null
                ) {
                    CornealOptics3D.solveBinocular(
                        leftIrisX = cf.lx + lShiftX * cf.ld * 0.5,
                        leftIrisY = cf.ly + lShiftY * cf.ld * 0.5,
                        leftGlintX = le.measurementX!!,
                        leftGlintY = le.measurementY!!,
                        leftIrisDiameterPx = cf.ld,
                        rightIrisX = cf.rx + rShiftX * cf.rd * 0.5,
                        rightIrisY = cf.ry + rShiftY * cf.rd * 0.5,
                        rightGlintX = re.measurementX!!,
                        rightGlintY = re.measurementY!!,
                        rightIrisDiameterPx = cf.rd,
                        intrinsics = intr,
                        nasalSign = nasalSign,
                        farFixation = false,
                    )?.hdeAsymmetryPrism
                } else null
            }
            kmpSd = sd(perFrameH)
        }

        val a0L = baseline.nearLeftCode?.codeVerified == true
        val a0R = baseline.nearRightCode?.codeVerified == true
        val a0H = baseline.nearMetrics?.hde3dPrism
        val kL = lRes?.codeVerified == true
        val kR = rRes?.codeVerified == true
        val s = SampleSummary(
            id = meta.sampleId,
            subj = meta.subjectId,
            dist = meta.targetDistanceCm,
            gls = meta.glasses,
            a0L = a0L, a0R = a0R, a0Hde = a0H,
            a0HoL = baseline.nearLeftCode?.heldOutCorrelation,
            a0HoR = baseline.nearRightCode?.heldOutCorrelation,
            kmpL = kL, kmpR = kR,
            kmpHoL = lRes?.heldOutCorrelation,
            kmpHoR = rRes?.heldOutCorrelation,
            kmpLagMs = lRes?.lagMs ?: rRes?.lagMs,
            kmpHde = kmpHde,
            kmpHdeSd = kmpSd,
            irisShiftL = lShiftX,
            irisShiftR = rShiftX,
            runtimeMs = elapsedMs,
        )
        rows += s

        fun fHo(v: Double?) = v?.let { String.format("%+.2f", it) } ?: "  -  "
        val a0Str = a0H?.let { String.format("%+6.1fΔ", it) } ?: "   REJ "
        val kmpStr = if (kmpHde != null) {
            String.format("%+6.1f±%4.1f", kmpHde, kmpSd ?: 0.0)
        } else "         REJ"
        println(
            String.format(
                "%-36s %2d %3s | %5s %7s | %5s %5s/%5s %4.0f | %12s | %+5.2f/%+5.2f | %6.1f",
                s.id, s.dist, s.gls.take(3),
                "${if (a0L) 'T' else 'F'}/${if (a0R) 'T' else 'F'}", a0Str,
                "${if (kL) 'T' else 'F'}/${if (kR) 'T' else 'F'}",
                fHo(s.kmpHoL), fHo(s.kmpHoR), s.kmpLagMs ?: 0.0,
                kmpStr, s.irisShiftL, s.irisShiftR, s.runtimeMs,
            ),
        )
    }

    println("\n=== 分桶对比汇总（A0 端侧 v0.9.5 基线 vs 真实编译 Kotlin KMP v1.0-ptmf-limb） ===")
    val bucketOrder = listOf("25cm_bare", "25cm_glasses", "33cm_bare", "33cm_glasses", "ALL")
    for (bk in bucketOrder) {
        val items = if (bk == "ALL") rows else rows.filter { "${it.dist}cm_${it.gls}" == bk }
        if (items.isEmpty()) continue
        val n = items.size
        val a0Eye = items.sumOf { (if (it.a0L) 1 else 0) + (if (it.a0R) 1 else 0) }
        val kEye = items.sumOf { (if (it.kmpL) 1 else 0) + (if (it.kmpR) 1 else 0) }
        val a0Both = items.count { it.a0L && it.a0R }
        val kBoth = items.count { it.kmpL && it.kmpR }
        val a0Hos = items.flatMap { listOfNotNull(it.a0HoL, it.a0HoR) }
        val kHos = items.flatMap { listOfNotNull(it.kmpHoL, it.kmpHoR) }
        val a0Abs = items.mapNotNull { it.a0Hde?.let(::abs) }
        val kAbs = items.mapNotNull { it.kmpHde?.let(::abs) }
        println(
            String.format(
                "  %-13s (n=%2d) | 单眼: %2d/%2d(%4.1f%%) -> %2d/%2d(%5.1f%%) | 双眼: %2d/%2d -> %2d/%2d | 中位hoR: %s -> %s | 中位|HDE|: %s -> %s | 最大|HDE|: %s -> %s",
                bk, n,
                a0Eye, 2 * n, 100.0 * a0Eye / (2 * n),
                kEye, 2 * n, 100.0 * kEye / (2 * n),
                a0Both, n, kBoth, n,
                med(a0Hos)?.let { String.format("%.2f", it) } ?: "-",
                med(kHos)?.let { String.format("%.2f", it) } ?: "-",
                med(a0Abs)?.let { String.format("%.2fΔ", it) } ?: "-",
                med(kAbs)?.let { String.format("%.2fΔ", it) } ?: "-",
                a0Abs.maxOrNull()?.let { String.format("%.1fΔ", it) } ?: "-",
                kAbs.maxOrNull()?.let { String.format("%.1fΔ", it) } ?: "-",
            ),
        )
    }

    println("\n=== 同人重测一致性、戴镜配对漂移与端侧耗时 ===")
    val bySc = rows.groupBy { Triple(it.subj, it.dist, it.gls) }
    for ((k, items) in bySc.entries.sortedBy { "${it.key.first}_${it.key.second}_${it.key.third}" }) {
        if (items.size >= 2) {
            val v0 = items.mapNotNull { it.a0Hde }
            val vk = items.mapNotNull { it.kmpHde }
            if (vk.size >= 2) {
                println("  重测 ${k.first} ${k.second}cm ${k.third}: A0 SD=${sd(v0)?.let { String.format("%.2f", it) }}Δ -> KMP SD=${sd(vk)?.let { String.format("%.2f", it) }}Δ (${vk.map { String.format("%+.1f", it) }})")
            }
        }
    }
    for (subj in rows.map { it.subj }.distinct().sorted()) {
        for (dist in listOf(25, 33)) {
            val b = bySc[Triple(subj, dist, "bare")]?.mapNotNull { it.kmpHde }.orEmpty()
            val g = bySc[Triple(subj, dist, "glasses")]?.mapNotNull { it.kmpHde }.orEmpty()
            if (b.isNotEmpty() && g.isNotEmpty()) {
                val mb = med(b)!!; val mg = med(g)!!
                println(String.format("  戴镜配对 %s %dcm KMP: 裸%+.1fΔ vs 镜%+.1fΔ (漂移=%+.1fΔ)", subj, dist, mb, mg, mg - mb))
            }
        }
    }
    val times = rows.map { it.runtimeMs }
    println(String.format("  Kotlin KMP 实际单次 8s 会话解调+虹膜精修耗时: 中位数 %.1f ms, 最大 %.1f ms (JVM)", med(times) ?: 0.0, times.maxOrNull() ?: 0.0))
}
