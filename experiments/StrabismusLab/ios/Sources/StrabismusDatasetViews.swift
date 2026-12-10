import EyeScreening
import SwiftUI
import UIKit

/// 快捷数据集采集控制台与样本管理页：
/// 严格仅保留「受试者 ID」「距离（25 cm / 33 cm）」「戴镜（裸眼 / 戴镜）」三项最小标签，
/// 采集数据直接落盘至 `Documents/StrabismusDataset/`，支持 USB 文件共享直拷与一键整包 ZIP 导出。
struct LabDatasetSetupView: View {
    @EnvironmentObject var store: StrabismusLabStore
    @State private var shareURL: URL?

    var body: some View {
        ZStack(alignment: .bottom) {
            LabPalette.canvas.ignoresSafeArea()
            VStack(spacing: 0) {
                // 顶栏
                HStack {
                    Button(action: store.backToConsole) {
                        Image(systemName: "chevron.left")
                            .foregroundColor(LabPalette.inkPrimary)
                            .frame(width: 44, height: 44)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text("快捷数据集采集").font(LabFont.title).foregroundColor(LabPalette.inkPrimary)
                        Text("8s · 64 码元 · ±2 cm · Ø\(Int(store.datasetStimulusDiameterMm))mm").font(LabFont.microMono).foregroundColor(LabPalette.accent)
                    }
                    Spacer()
                    Text("\(store.datasetSamples.count) 条")
                        .font(LabFont.metricMono)
                        .foregroundColor(LabPalette.verified)
                        .padding(.horizontal, 10).padding(.vertical, 5)
                        .background(LabPalette.verified.opacity(0.14))
                        .clipShape(Capsule())
                }
                .padding(.horizontal, 12).padding(.vertical, 6)

                Divider().background(LabPalette.hairline)

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        // 实时预览与对距预览窗
                        previewCard

                        // 最小必要采集标签（无环境标签、无偏角真值标签）
                        configCard

                        // 已采集数据集管理与迁移导出
                        datasetInventoryCard
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 12)
                    .padding(.bottom, 100)
                }
            }

            // 底部主 CTA
            VStack(spacing: 0) {
                Divider().background(LabPalette.hairline)
                Button(action: store.startDatasetArming) {
                    HStack(spacing: 8) {
                        Image(systemName: store.datasetRulerModeEnabled ? "ruler.fill" : "record.circle.fill")
                        if store.datasetRulerModeEnabled {
                            let stepHint = store.datasetRulerTapeConfirmed
                                ? "开始标尺采集（\(store.datasetRulerTarget.shortLabel) · \(store.datasetGlasses.label)）"
                                : "贴纸条对齐并开始 9 档采集（\(store.datasetGlasses.label)）"
                            Text(stepHint)
                                .font(LabFont.section)
                                .lineLimit(1)
                                .minimumScaleFactor(0.82)
                        } else {
                            let prismSuffix = store.datasetPrismSummaryTag.map { " · \($0)" } ?? ""
                            let dpSuffix = store.datasetDualPositionMode.shortTag.map { " · \($0)" } ?? ""
                            Text("开始 8 秒快捷采集（\(store.datasetTargetDistance.label) · \(store.datasetGlasses.label)\(prismSuffix)\(dpSuffix)）")
                                .font(LabFont.section)
                                .lineLimit(1)
                                .minimumScaleFactor(0.82)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 50)
                    .background(store.cameraAuthorized ? LabPalette.accent : LabPalette.surfaceElevated)
                    .foregroundColor(store.cameraAuthorized ? LabPalette.onAccent : LabPalette.inkTertiary)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                }
                .disabled(!store.cameraAuthorized)
                .padding(.horizontal, 16).padding(.vertical, 12)
            }
            .background(LabPalette.canvas.opacity(0.95))
        }
        .sheet(isPresented: Binding(get: { shareURL != nil }, set: { if !$0 { shareURL = nil } })) {
            if let url = shareURL {
                LabShareSheet(items: [url])
            }
        }
    }

    private var previewCard: some View {
        let dist = store.datasetLiveDistanceCm
        let isTD = store.datasetDistanceSource == "TRUEDEPTH"
        let inRange = dist.map { abs($0 - store.datasetTargetDistance.cm) <= StrabismusLabStore.datasetDistanceToleranceCm } ?? false
        let distColor = dist == nil ? LabPalette.inkSecondary : (inRange ? LabPalette.verified : LabPalette.caution)
        let yaw = store.datasetLiveYawDeg
        let yawOk = yaw.map { abs($0) <= 3.5 } ?? true

        return ZStack {
            if store.cameraAuthorized {
                LabCameraPreviewView(previewLayer: store.camera.sharedPreviewLayer)
                LabViewfinderOverlay(live: store.live)
                VStack {
                    HStack {
                        let prefix = isTD ? "TrueDepth " : "虹膜估距 "
                        dsPill(
                            dist.map { String(format: "%@%.1f cm / %d±2", prefix, $0, store.datasetTargetDistance.rawValue) } ?? "未检测到双眼",
                            distColor
                        )
                        Spacer()
                        dsPill(String(format: "%.0f fps", store.live.fps), LabPalette.accent)
                    }
                    Spacer()
                    if let yaw = yaw {
                        HStack {
                            dsPill(
                                String(format: "头偏 Yaw %+.1f°%@", yaw, yawOk ? "" : " · 勿转头"),
                                yawOk ? LabPalette.verified : LabPalette.caution
                            )
                            Spacer()
                        }
                    }
                }
                .padding(8)
            } else {
                VStack(spacing: 10) {
                    Text("需要前置相机权限").font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                    Button("授权相机", action: store.checkPermission)
                        .padding(.horizontal, 16).padding(.vertical, 10)
                        .background(LabPalette.accent)
                        .foregroundColor(LabPalette.onAccent)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                }
            }
        }
        .aspectRatio(4.0 / 3.0, contentMode: .fit)
        .background(Color.black)
        .clipShape(RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(inRange ? LabPalette.verified : LabPalette.hairline, lineWidth: inRange ? 1.5 : 1))
    }

    private var configCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            // 受试者编号
            HStack(spacing: 8) {
                Text("受试者").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary).frame(width: 52, alignment: .leading)
                TextField("SUBJ-001", text: $store.datasetSubjectId)
                    .font(LabFont.metricMono)
                    .foregroundColor(LabPalette.inkPrimary)
                    .textFieldStyle(.plain)
                    .padding(.horizontal, 10).padding(.vertical, 9)
                    .background(LabPalette.surfaceElevated)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                    .overlay(RoundedRectangle(cornerRadius: 10).stroke(LabPalette.hairline, lineWidth: 1))
                Button(action: store.incrementDatasetSubjectId) {
                    Text("+1")
                        .font(LabFont.metricMono)
                        .foregroundColor(LabPalette.accent)
                        .frame(minWidth: 44, minHeight: 38)
                        .background(LabPalette.accentSoft)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(LabPalette.accent, lineWidth: 1))
                }
            }

            // 采集模式切换（常规 / 横置标尺纸条 9 档偏心注视）
            HStack(spacing: 8) {
                Text("模式").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary).frame(width: 52, alignment: .leading)
                dsChoiceButton("常规 / 棱镜", active: !store.datasetRulerModeEnabled) {
                    store.setDatasetRulerMode(false)
                }
                dsChoiceButton("横置标尺 9 档", active: store.datasetRulerModeEnabled) {
                    store.setDatasetRulerMode(true)
                }
            }

            // 目标距离（标尺模式下锁定 33 cm · Ø32 mm；常规模式可选 25 / 33 cm）
            if !store.datasetRulerModeEnabled {
                HStack(spacing: 8) {
                    Text("距离").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary).frame(width: 52, alignment: .leading)
                    ForEach(DatasetTargetDistance.allCases) { opt in
                        let diam = Int(StrabismusLabStore.recommendedStimulusDiameterMm(forDistanceCm: opt.cm))
                        dsChoiceButton("\(opt.label) · Ø\(diam)", active: store.datasetTargetDistance == opt) {
                            store.feedback.toggle()
                            store.datasetTargetDistance = opt
                        }
                    }
                }
            }

            // 戴镜状态（仅 裸眼 / 戴镜）
            HStack(spacing: 8) {
                Text("戴镜").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary).frame(width: 52, alignment: .leading)
                ForEach(DatasetGlassesOption.allCases) { opt in
                    dsChoiceButton(opt.label, active: store.datasetGlasses == opt) {
                        store.feedback.toggle()
                        store.datasetGlasses = opt
                    }
                }
            }

            if store.datasetRulerModeEnabled {
                // 横置标尺纸条 9 档偏心注视配置区（1 cm 纸条贴屏幕正面虚线带，33 cm 对称上下 40 mm）
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text("标尺刻度（33 cm · 对称上下 40 mm）")
                            .font(LabFont.caption)
                            .foregroundColor(LabPalette.accent)
                        Spacer()
                        Text("\(store.datasetRulerCompletedTargets.count) / \(DatasetRulerTarget.allCases.count)")
                            .font(LabFont.microMono)
                            .foregroundColor(LabPalette.verified)
                        if !store.datasetRulerCompletedTargets.isEmpty {
                            Button("重置", action: store.resetDatasetRulerProgress)
                                .font(LabFont.microMono)
                                .foregroundColor(LabPalette.inkSecondary)
                                .padding(.leading, 6)
                        }
                    }

                    // 9 档刻度选择网格（0Δ + 左 10~40Δ + 右 10~40Δ）
                    VStack(spacing: 6) {
                        rulerTargetRow([.left40, .left30, .left20, .left10, .center0])
                        rulerTargetRow([.right10, .right20, .right30, .right40])
                    }

                    Button(action: store.openRulerTapeGuide) {
                        HStack(spacing: 8) {
                            Image(systemName: store.datasetRulerTapeConfirmed ? "checkmark.seal.fill" : "lines.measurement.horizontal")
                            Text(store.datasetRulerTapeConfirmed ? "重新核对 1 cm 贴纸条双虚线" : "打开 1 cm 贴纸条双虚线对齐引导")
                                .font(LabFont.caption)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .foregroundColor(store.datasetRulerTapeConfirmed ? LabPalette.verified : LabPalette.accent)
                        .background(store.datasetRulerTapeConfirmed ? LabPalette.verified.opacity(0.14) : LabPalette.accentSoft)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                        .overlay(
                            RoundedRectangle(cornerRadius: 10)
                                .stroke(store.datasetRulerTapeConfirmed ? LabPalette.verified : LabPalette.accent, lineWidth: 1)
                        )
                    }
                }
                .padding(10)
                .background(LabPalette.surfaceElevated.opacity(0.65))
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(LabPalette.accent.opacity(0.4), lineWidth: 1))
            } else {
                // 可选三棱镜诱导真值标签（默认无；开启后选基底与度数）
                HStack(spacing: 8) {
                    Text("棱镜").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary).frame(width: 52, alignment: .leading)
                    ForEach(DatasetPrismEye.allCases) { opt in
                        dsChoiceButton(opt.label, active: store.datasetPrismEye == opt) {
                            store.feedback.toggle()
                            store.datasetPrismEye = opt
                        }
                    }
                }

                if store.datasetPrismEye != .none {
                    HStack(spacing: 8) {
                        Text("基底").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary).frame(width: 52, alignment: .leading)
                        ForEach(DatasetPrismBase.allCases) { base in
                            dsChoiceButton(base.shortLabel, active: store.datasetPrismBase == base) {
                                store.feedback.toggle()
                                store.datasetPrismBase = base
                            }
                        }
                    }

                    HStack(spacing: 8) {
                        Text("度数").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary).frame(width: 52, alignment: .leading)
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(datasetPrismPowerPresetsPd, id: \.self) { pd in
                                    let active = store.datasetPrismPowerPd == pd
                                    Button {
                                        store.feedback.toggle()
                                        store.datasetPrismPowerPd = pd
                                    } label: {
                                        Text("\(pd)Δ")
                                            .font(LabFont.metricMono)
                                            .frame(minWidth: 46, minHeight: 44)
                                            .foregroundColor(active ? LabPalette.onAccent : LabPalette.inkSecondary)
                                            .background(active ? LabPalette.caution : LabPalette.surfaceElevated)
                                            .clipShape(RoundedRectangle(cornerRadius: 10))
                                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(active ? LabPalette.caution : LabPalette.hairline, lineWidth: 1))
                                    }
                                }
                            }
                        }
                    }
                }

                // 可选双位置对称高频交替照明（围绕恒定中央固视点逐 ON 码元对称交替，单侧停留 ≤125 ms 抑制追视）
                HStack(spacing: 8) {
                    Text("双位置").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary).frame(width: 52, alignment: .leading)
                    ForEach(DatasetDualPositionMode.allCases) { mode in
                        dsChoiceButton(mode.label, active: store.datasetDualPositionMode == mode) {
                            store.feedback.toggle()
                            store.datasetDualPositionMode = mode
                        }
                    }
                }
            }

            Divider().background(LabPalette.hairline)
            LabFeedbackControlBar(feedback: store.feedback)
        }
        .dsCard()
    }

    private var datasetInventoryCard: some View {
        let count25 = store.datasetSamples.filter { $0.meta.targetDistanceCm == 25 }.count
        let count33 = store.datasetSamples.filter { $0.meta.targetDistanceCm == 33 }.count
        let countGlasses = store.datasetSamples.filter { $0.meta.glasses == DatasetGlassesOption.glasses.rawValue }.count
        let totalMB = Double(store.datasetSamples.reduce(0) { $0 + $1.totalBytes }) / (1024.0 * 1024.0)

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("本机数据集").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                Spacer()
                Text(String(format: "%.1f MB", totalMB))
                    .font(LabFont.microMono).foregroundColor(LabPalette.inkSecondary)
            }

            HStack(spacing: 8) {
                dsStatBox("25 cm", "\(count25)")
                dsStatBox("33 cm", "\(count33)")
                dsStatBox("戴镜", "\(countGlasses)")
                dsStatBox("裸眼", "\(store.datasetSamples.count - countGlasses)")
            }

            Button {
                store.exportAllDatasetZip { url in
                    if let url = url { shareURL = url }
                }
            } label: {
                HStack(spacing: 8) {
                    if store.datasetExportingZip {
                        ProgressView().tint(LabPalette.onAccent)
                        Text("正在打包 ZIP…").font(LabFont.section)
                    } else {
                        Image(systemName: "shippingbox.fill")
                        Text("打包导出全部数据集 (.zip)").font(LabFont.section)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 46)
                .background(!store.datasetSamples.isEmpty && !store.datasetExportingZip ? LabPalette.verified : LabPalette.surfaceElevated)
                .foregroundColor(!store.datasetSamples.isEmpty && !store.datasetExportingZip ? LabPalette.onAccent : LabPalette.inkTertiary)
                .clipShape(RoundedRectangle(cornerRadius: 10))
            }
            .disabled(store.datasetSamples.isEmpty || store.datasetExportingZip)

            if let err = store.datasetExportError {
                Text(err).font(LabFont.caption).foregroundColor(LabPalette.danger)
            }

            Text("USB 迁移路径：文件 App / Apple 设备 → StrabismusLab → StrabismusDataset")
                .font(LabFont.microMono)
                .foregroundColor(LabPalette.inkTertiary)

            if !store.datasetSamples.isEmpty {
                Divider().background(LabPalette.hairline)
                VStack(spacing: 8) {
                    ForEach(store.datasetSamples) { sample in
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 3) {
                                HStack(spacing: 6) {
                                    Text(sample.meta.subjectId).font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                                    dsTag("\(sample.meta.targetDistanceCm)cm", LabPalette.accent)
                                    dsTag(sample.meta.glassesLabel, sample.meta.glasses == "glasses" ? LabPalette.rightEye : LabPalette.verified)
                                    if let pTag = sample.meta.prismShortTag {
                                        let state = sample.meta.prismInduction?.diplopiaConfirmed
                                        let suffix = state == true ? "·复视" : (state == false ? "·融像" : "·待确认")
                                        let color = state == true ? LabPalette.verified : (state == false ? LabPalette.danger : LabPalette.caution)
                                        dsTag("\(pTag)\(suffix)", color)
                                    }
                                    if let rTag = sample.meta.rulerShortTag {
                                        dsTag(rTag, LabPalette.caution)
                                    }
                                    if let dpTag = sample.meta.dualPositionShortTag {
                                        dsTag(dpTag, LabPalette.accent)
                                    }
                                    if sample.meta.distanceSource == "TRUEDEPTH" {
                                        dsTag("TD", LabPalette.verified)
                                    }
                                }
                                Text(String(
                                    format: "%d 帧 · %.1f–%.1f cm (最大偏差 %.1f) · %.1f MB",
                                    sample.meta.videoFrameCount,
                                    sample.meta.distanceStats.minCm,
                                    sample.meta.distanceStats.maxCm,
                                    sample.meta.distanceStats.maxAbsErrorCm,
                                    Double(sample.totalBytes) / (1024.0 * 1024.0)
                                ))
                                .font(LabFont.microMono)
                                .foregroundColor(LabPalette.inkSecondary)
                            }
                            Spacer()
                            Button {
                                store.exportSingleDatasetZip(sample) { url in
                                    if let url = url { shareURL = url }
                                }
                            } label: {
                                Image(systemName: "square.and.arrow.up")
                                    .foregroundColor(LabPalette.accent)
                                    .frame(width: 36, height: 36)
                            }
                            Button {
                                store.deleteDatasetSample(sample.id)
                            } label: {
                                Image(systemName: "trash")
                                    .foregroundColor(LabPalette.danger.opacity(0.85))
                                    .frame(width: 36, height: 36)
                            }
                        }
                        .padding(10)
                        .background(LabPalette.surfaceElevated)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(LabPalette.hairline, lineWidth: 1))
                    }
                }
            }
        }
        .dsCard()
    }

    private func rulerTargetRow(_ targets: [DatasetRulerTarget]) -> some View {
        HStack(spacing: 6) {
            ForEach(targets) { target in
                let selected = store.datasetRulerTarget == target
                let done = store.datasetRulerCompletedTargets.contains(target)
                Button {
                    store.feedback.toggle()
                    store.datasetRulerTarget = target
                } label: {
                    VStack(spacing: 2) {
                        HStack(spacing: 2) {
                            if done {
                                Image(systemName: "checkmark")
                                    .font(.system(size: 10, weight: .bold))
                            }
                            Text(target.shortLabel)
                                .font(LabFont.microMono)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 42)
                    .foregroundColor(selected ? LabPalette.onAccent : (done ? LabPalette.verified : LabPalette.inkSecondary))
                    .background(selected ? LabPalette.accent : (done ? LabPalette.verified.opacity(0.14) : LabPalette.surface))
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                    .overlay(
                        RoundedRectangle(cornerRadius: 8)
                            .stroke(selected ? LabPalette.accent : (done ? LabPalette.verified : LabPalette.hairline), lineWidth: selected ? 1.5 : 1)
                    )
                }
            }
        }
    }
}

/// 纯黑 #000000 8 秒严格距离监督采集舞台：
/// - `.arming`：未到位绝不开录，距离进入 `target ± 2 cm` 并连续稳定 0.6s 自动启动 8 秒录制；
/// - `.recording`：顶部 60Hz 纯白 m-序列编码白点闪烁；任何时候距离偏差 > 2 cm 自动中止丢弃脏数据并回到 `.arming` 重来；
/// - `.completed`：展示本条采集校验结果，一键继续下一条或返回导出。
struct LabDatasetCaptureView: View {
    @EnvironmentObject var store: StrabismusLabStore

    var body: some View {
        TimelineView(.animation) { context in
            ZStack {
                Color.black.ignoresSafeArea()
                    .onAppear { store.onDisplayTick() }
                    .onChange(of: context.date) { _ in store.onDisplayTick() }

                // 顶部编码白点层：
                // - 关闭：单位置顶部白点（25 cm → Ø22 mm / 33 cm → Ø32 mm）；
                // - 对称上下：围绕恒定中央蓝点（下移 20 mm）以 40 mm 基线逐 ON 码元高频对称交替；
                // - 对称左右：围绕顶部中央蓝点以 39 mm 基线（Ø24/22 mm）逐 ON 码元高频对称交替。
                if store.datasetPhase == .recording {
                    GeometryReader { geo in
                        let lum = Double(min(1, max(0, store.renderedIntensity)))
                        let ptPerMm = CGFloat(StrabismusLabStore.datasetPtPerMm)
                        let dotPt = CGFloat(min(220, max(28, store.datasetStimulusDiameterMm * StrabismusLabStore.datasetPtPerMm)))
                        let fixPt = CGFloat(min(26, max(0, store.config.fixationDotDiameterMm * StrabismusLabStore.datasetPtPerMm)))
                        let mode = store.datasetDualPositionMode
                        let slot = store.datasetActiveLightSlot
                        let lum1: Double = (mode == .off) ? lum : (slot == 1 ? lum : 0.0)
                        let lum2: Double = (mode == .off) ? 0.0 : (slot == 2 ? lum : 0.0)
                        let vShiftPt = CGFloat(StrabismusLabStore.datasetDualPositionDeltaYMm) * ptPerMm
                        let hHalfPt = CGFloat(store.datasetHorizontalHalfShiftMm(screenWidthPt: geo.size.width)) * ptPerMm

                        VStack {
                            ZStack {
                                switch mode {
                                case .off:
                                    // 单位置顶部白点 + 中央微固视点
                                    ZStack {
                                        Circle()
                                            .stroke(LabPalette.accent.opacity(0.45), lineWidth: 1.5)
                                            .frame(width: dotPt + 10, height: dotPt + 10)
                                        Circle()
                                            .fill(Color(white: lum1))
                                            .frame(width: dotPt, height: dotPt)
                                            .transaction { $0.animation = nil }
                                    }
                                    ZStack {
                                        if fixPt >= 4 {
                                            Circle().fill(Color.black).frame(width: fixPt, height: fixPt)
                                        }
                                        Circle().fill(LabPalette.accent.opacity(0.65)).frame(width: 2.5, height: 2.5)
                                    }

                                case .symVertical:
                                    // L1（顶部，offset 0）与 L2（下移 40 mm）互斥闪烁；恒定固视蓝点位于正中（下移 20 mm）
                                    ZStack {
                                        Circle()
                                            .stroke(LabPalette.accent.opacity(lum1 > 0.5 ? 0.45 : 0.14), lineWidth: 1.2)
                                            .frame(width: dotPt + 10, height: dotPt + 10)
                                        Circle()
                                            .fill(Color(white: lum1))
                                            .frame(width: dotPt, height: dotPt)
                                            .transaction { $0.animation = nil }
                                    }
                                    ZStack {
                                        Circle()
                                            .stroke(LabPalette.accent.opacity(lum2 > 0.5 ? 0.45 : 0.14), lineWidth: 1.2)
                                            .frame(width: dotPt + 10, height: dotPt + 10)
                                        Circle()
                                            .fill(Color(white: lum2))
                                            .frame(width: dotPt, height: dotPt)
                                            .transaction { $0.animation = nil }
                                    }
                                    .offset(y: vShiftPt)

                                    // 高抓力向心缩圈 + 红绿等灰动态方向靶（标尺模式下纸条覆盖正中 1cm，关闭红绿准星以免漏光干扰）
                                    if !store.datasetRulerModeEnabled {
                                        activeFovealReticle(
                                            cueIndex: store.datasetFixationCueIndex,
                                            progress: Double(store.live.stageProgress)
                                        )
                                        .offset(y: vShiftPt * 0.5)
                                    }

                                case .symHorizontal:
                                    // L1（屏左 -half）与 L2（屏右 +half）互斥闪烁；恒定固视靶位于正中（offset 0）
                                    ZStack {
                                        Circle()
                                            .stroke(LabPalette.accent.opacity(lum1 > 0.5 ? 0.45 : 0.14), lineWidth: 1.2)
                                            .frame(width: dotPt + 6, height: dotPt + 6)
                                        Circle()
                                            .fill(Color(white: lum1))
                                            .frame(width: dotPt, height: dotPt)
                                            .transaction { $0.animation = nil }
                                    }
                                    .offset(x: -hHalfPt)
                                    ZStack {
                                        Circle()
                                            .stroke(LabPalette.accent.opacity(lum2 > 0.5 ? 0.45 : 0.14), lineWidth: 1.2)
                                            .frame(width: dotPt + 6, height: dotPt + 6)
                                        Circle()
                                            .fill(Color(white: lum2))
                                            .frame(width: dotPt, height: dotPt)
                                            .transaction { $0.animation = nil }
                                    }
                                    .offset(x: hHalfPt)

                                    // 高抓力向心缩圈 + 红绿等灰动态方向靶
                                    activeFovealReticle(
                                        cueIndex: store.datasetFixationCueIndex,
                                        progress: Double(store.live.stageProgress)
                                    )
                                }
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.top, 4)
                            .animation(nil, value: lum)
                            .animation(nil, value: slot)
                            Spacer()
                        }
                    }
                }

                // 中央状态主卡
                Group {
                    switch store.datasetPhase {
                    case .tapeGuide:
                        tapeGuideOverlay
                    case .arming:
                        if store.datasetRulerModeEnabled {
                            // 纸条贴在 L1/L2 正中（顶部下方约 197–257 pt），对距卡片下移避开纸条遮挡
                            VStack {
                                Spacer().frame(height: 266)
                                armingCenterCard
                                    .padding(.horizontal, 16)
                                Spacer(minLength: 108)
                            }
                        } else {
                            armingCenterCard
                                .padding(.horizontal, 20)
                        }
                    case .recording:
                        EmptyView()
                    case .saving:
                        VStack(spacing: 12) {
                            ProgressView().tint(LabPalette.accent)
                            Text("正在写入高码率视频与时间线…")
                                .font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                        }
                    case .completed:
                        if store.datasetRulerModeEnabled {
                            VStack {
                                Spacer().frame(height: 266)
                                ScrollView {
                                    completedCenterCard
                                        .padding(.horizontal, 16)
                                        .padding(.bottom, 20)
                                }
                            }
                        } else {
                            completedCenterCard
                                .padding(.horizontal, 20)
                        }
                    }
                }

                // 底部紧凑距离监督遥测条
                if store.datasetPhase == .arming || store.datasetPhase == .recording {
                    VStack {
                        Spacer()
                        bottomTelemetryBar
                    }
                }
            }
        }
    }

    /// 1.0 cm 横置标尺纸条贴合双虚线引导层：
    /// 坐标公式与 `.recording` 对称上下灯完全共享（ptPerMm = 6.05，L1/L2 间距 40 mm，中心位于 L1/L2 正中），
    /// 保证用户按两条青色虚线贴好 1.0 cm 纸条后，L1 上灯与 L2 下灯无遮挡且 0 刻度严格居中。
    private var tapeGuideOverlay: some View {
        GeometryReader { geo in
            let ptPerMm = CGFloat(StrabismusLabStore.datasetPtPerMm)
            let dotPt = CGFloat(min(220, max(28, store.datasetStimulusDiameterMm * StrabismusLabStore.datasetPtPerMm)))
            let vShiftPt = CGFloat(StrabismusLabStore.datasetDualPositionDeltaYMm) * ptPerMm
            let stripHeightPt = CGFloat(StrabismusLabStore.datasetRulerStripWidthMm) * ptPerMm
            let l1CenterY: CGFloat = 4 + (dotPt + 10) * 0.5
            let l2CenterY: CGFloat = l1CenterY + vShiftPt
            let midY: CGFloat = l1CenterY + vShiftPt * 0.5
            let topLineY: CGFloat = midY - stripHeightPt * 0.5
            let bottomLineY: CGFloat = midY + stripHeightPt * 0.5
            let cx: CGFloat = geo.size.width * 0.5

            ZStack {
                Canvas { ctx, size in
                    let dashedCircle = StrokeStyle(lineWidth: 1.2, dash: [5, 5])
                    let l1Rect = CGRect(x: cx - dotPt * 0.5, y: l1CenterY - dotPt * 0.5, width: dotPt, height: dotPt)
                    let l2Rect = CGRect(x: cx - dotPt * 0.5, y: l2CenterY - dotPt * 0.5, width: dotPt, height: dotPt)
                    ctx.stroke(Path(ellipseIn: l1Rect), with: .color(LabPalette.inkTertiary.opacity(0.42)), style: dashedCircle)
                    ctx.stroke(Path(ellipseIn: l2Rect), with: .color(LabPalette.inkTertiary.opacity(0.42)), style: dashedCircle)

                    // 1.0 cm 纸条贴合区高亮带
                    let bandRect = CGRect(x: 0, y: topLineY, width: size.width, height: stripHeightPt)
                    ctx.fill(Path(bandRect), with: .color(LabPalette.accent.opacity(0.14)))

                    // 上下两条全宽青色虚线（严格相距 10.0 mm）
                    let guideStroke = StrokeStyle(lineWidth: 2.2, dash: [10, 6])
                    var topPath = Path()
                    topPath.move(to: CGPoint(x: 0, y: topLineY))
                    topPath.addLine(to: CGPoint(x: size.width, y: topLineY))
                    ctx.stroke(topPath, with: .color(LabPalette.accent), style: guideStroke)

                    var bottomPath = Path()
                    bottomPath.move(to: CGPoint(x: 0, y: bottomLineY))
                    bottomPath.addLine(to: CGPoint(x: size.width, y: bottomLineY))
                    ctx.stroke(bottomPath, with: .color(LabPalette.accent), style: guideStroke)

                    // 中央金色竖虚线（对齐纸条 0 刻度）
                    let centerStroke = StrokeStyle(lineWidth: 1.8, dash: [5, 4])
                    var centerPath = Path()
                    centerPath.move(to: CGPoint(x: cx, y: topLineY - 14))
                    centerPath.addLine(to: CGPoint(x: cx, y: bottomLineY + 14))
                    ctx.stroke(centerPath, with: .color(LabPalette.rightEye), style: centerStroke)

                    // 正中十字准点
                    let dotRect = CGRect(x: cx - 3.5, y: midY - 3.5, width: 7, height: 7)
                    ctx.fill(Path(ellipseIn: dotRect), with: .color(LabPalette.rightEye))
                }

                // 物理区域标注
                Text("L1 上灯 · Ø\(Int(store.datasetStimulusDiameterMm))mm")
                    .font(LabFont.microMono)
                    .foregroundColor(LabPalette.inkTertiary)
                    .position(x: cx, y: l1CenterY - 10)

                Text("1.0 cm 纸条贴合带 · 对齐「0」刻度")
                    .font(LabFont.caption)
                    .foregroundColor(LabPalette.accent)
                    .padding(.horizontal, 10).padding(.vertical, 3)
                    .background(Color.black.opacity(0.75))
                    .clipShape(Capsule())
                    .position(x: cx, y: midY)

                Text("L2 下灯 · Ø\(Int(store.datasetStimulusDiameterMm))mm")
                    .font(LabFont.microMono)
                    .foregroundColor(LabPalette.inkTertiary)
                    .position(x: cx, y: l2CenterY + 10)

                // 底部贴合指引卡
                VStack {
                    Spacer()
                    VStack(alignment: .leading, spacing: 12) {
                        HStack {
                            Image(systemName: "ruler.fill")
                                .foregroundColor(LabPalette.accent)
                            Text("贴纸条对齐引导")
                                .font(LabFont.section)
                                .foregroundColor(LabPalette.inkPrimary)
                            Spacer()
                            dsTag("线距 1.0 cm", LabPalette.accent)
                            dsTag(store.datasetDistanceSource == "TRUEDEPTH" ? "TrueDepth" : "虹膜估距",
                                  store.datasetDistanceSource == "TRUEDEPTH" ? LabPalette.verified : LabPalette.caution)
                        }

                        VStack(alignment: .leading, spacing: 6) {
                            tapeGuideStep("1", "将 1.0 cm 宽硬卡纸条平贴在两条青色虚线之间")
                            tapeGuideStep("2", "纸条中央「0」刻度线对准金色竖虚线，左右水平")
                            tapeGuideStep("3", "两端用小胶带固定在屏幕边沿，上下灯自动避开")
                        }

                        HStack(spacing: 10) {
                            Button(action: store.cancelDatasetCapture) {
                                Text("返回设置")
                                    .font(LabFont.section)
                                    .frame(maxWidth: .infinity, minHeight: 48)
                                    .background(LabPalette.surfaceElevated)
                                    .foregroundColor(LabPalette.inkPrimary)
                                    .clipShape(RoundedRectangle(cornerRadius: 12))
                                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(LabPalette.hairlineStrong, lineWidth: 1))
                            }
                            Button(action: store.confirmRulerTapeAndArm) {
                                Text("已贴稳 · 开始 \(store.datasetRulerTarget.shortLabel)")
                                    .font(LabFont.section)
                                    .frame(maxWidth: .infinity, minHeight: 48)
                                    .background(LabPalette.accent)
                                    .foregroundColor(LabPalette.onAccent)
                                    .clipShape(RoundedRectangle(cornerRadius: 12))
                            }
                        }
                    }
                    .padding(16)
                    .background(LabPalette.surface)
                    .clipShape(RoundedRectangle(cornerRadius: 18))
                    .overlay(RoundedRectangle(cornerRadius: 18).stroke(LabPalette.accent.opacity(0.65), lineWidth: 1.5))
                    .padding(.horizontal, 16)
                    .padding(.bottom, 16)
                }
            }
        }
    }

    private func tapeGuideStep(_ index: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Text(index)
                .font(LabFont.microMono)
                .foregroundColor(LabPalette.onAccent)
                .frame(width: 18, height: 18)
                .background(LabPalette.accent)
                .clipShape(Circle())
            Text(text)
                .font(LabFont.caption)
                .foregroundColor(LabPalette.inkPrimary)
        }
    }

    private var armingCenterCard: some View {
        let target = store.datasetTargetDistance.cm
        let dist = store.datasetLiveDistanceCm
        let inRange = store.datasetDistanceInRange
        let accentColor = dist == nil ? LabPalette.inkSecondary : (inRange ? LabPalette.verified : LabPalette.caution)
        let isTrueDepth = store.datasetDistanceSource == "TRUEDEPTH"
        let yaw = store.datasetLiveYawDeg
        let yawOk = yaw.map { abs($0) <= 3.5 } ?? true

        return VStack(spacing: 12) {
            HStack(spacing: 6) {
                dsTag("\(store.datasetSubjectId)", LabPalette.accent)
                dsTag(isTrueDepth ? "TrueDepth" : "虹膜估距", isTrueDepth ? LabPalette.verified : LabPalette.caution)
                dsTag(store.datasetGlasses.label, LabPalette.rightEye)
                if store.datasetRulerModeEnabled {
                    dsTag(store.datasetRulerTarget.shortLabel, LabPalette.verified)
                } else if let pTag = store.datasetPrismSummaryTag {
                    dsTag(pTag, LabPalette.caution)
                }
                Spacer()
                if store.datasetRestartCount > 0 {
                    dsTag("重来 \(store.datasetRestartCount)", LabPalette.danger)
                }
            }

            if store.datasetRulerModeEnabled {
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("当前刻度 · \(store.datasetRulerTarget.detailLabel)")
                            .font(LabFont.section)
                            .foregroundColor(LabPalette.accent)
                        Text(store.datasetRulerTarget == .center0
                            ? "正对屏幕盯住中央 0 刻度，忽略上下闪光"
                            : "头部正对不动，仅转动眼球盯住该刻度")
                            .font(LabFont.caption)
                            .foregroundColor(LabPalette.inkSecondary)
                    }
                    Spacer()
                    VStack(alignment: .trailing, spacing: 4) {
                        dsTag(
                            yaw.map { String(format: "Yaw %+.1f°", $0) } ?? "Yaw --°",
                            yawOk ? LabPalette.verified : LabPalette.caution
                        )
                        Button(action: store.openRulerTapeGuide) {
                            Text("重看虚线")
                                .font(LabFont.microMono)
                                .foregroundColor(LabPalette.accent)
                        }
                    }
                }
                .padding(10)
                .background(LabPalette.surfaceElevated)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(yawOk ? LabPalette.hairline : LabPalette.caution, lineWidth: 1))
            }

            if let abortReason = store.datasetLastAbortReason {
                HStack(spacing: 6) {
                    Image(systemName: "arrow.counterclockwise.circle.fill").foregroundColor(LabPalette.danger)
                    Text(abortReason).font(LabFont.caption).foregroundColor(LabPalette.danger)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(10)
                .background(LabPalette.danger.opacity(0.14))
                .clipShape(RoundedRectangle(cornerRadius: 10))
            }

            VStack(spacing: 4) {
                Text(dist.map { String(format: "%.1f cm", $0) } ?? "--.- cm")
                    .font(.system(size: store.datasetRulerModeEnabled ? 40 : 46, weight: .bold, design: .monospaced))
                    .foregroundColor(accentColor)
                Text(store.datasetHint)
                    .font(LabFont.section)
                    .foregroundColor(inRange ? LabPalette.verified : LabPalette.inkPrimary)
                    .multilineTextAlignment(.center)
                if store.datasetRulerModeEnabled && !yawOk {
                    Text("检测到转头偏角 > 3.5°，请摆正头部仅转眼球")
                        .font(LabFont.caption)
                        .foregroundColor(LabPalette.caution)
                } else if !store.datasetRulerModeEnabled && store.datasetDualPositionMode == .symVertical {
                    Text("盯死中间红绿缩圈准星，默念箭头方向，忽略上下闪光")
                        .font(LabFont.caption)
                        .foregroundColor(LabPalette.accent)
                        .multilineTextAlignment(.center)
                } else if !store.datasetRulerModeEnabled && store.datasetDualPositionMode == .symHorizontal {
                    Text("盯死顶部红绿缩圈准星，默念箭头方向，忽略左右闪光")
                        .font(LabFont.caption)
                        .foregroundColor(LabPalette.accent)
                        .multilineTextAlignment(.center)
                }
            }

            // 可视化 ±2 cm 距离游标尺（范围：target - 8 ... target + 8 cm）
            distanceGauge(currentCm: dist, targetCm: target, toleranceCm: StrabismusLabStore.datasetDistanceToleranceCm)

            // 到位稳定 0.6s 自动触发进度条
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(inRange ? "保持稳定，即将自动开始 8 秒录制" : "进入绿区并保持稳定即自动开始")
                        .font(LabFont.microMono)
                        .foregroundColor(inRange ? LabPalette.verified : LabPalette.inkSecondary)
                    Spacer()
                    Text("\(Int(store.datasetHoldProgress * 100))%")
                        .font(LabFont.microMono)
                        .foregroundColor(inRange ? LabPalette.verified : LabPalette.inkTertiary)
                }
                GeometryReader { g in
                    ZStack(alignment: .leading) {
                        Capsule().fill(LabPalette.surfaceElevated)
                        Capsule()
                            .fill(LabPalette.verified)
                            .frame(width: g.size.width * CGFloat(min(1, max(0, store.datasetHoldProgress))))
                    }
                }
                .frame(height: 6)
            }
        }
        .padding(16)
        .background(LabPalette.surface)
        .clipShape(RoundedRectangle(cornerRadius: 18))
        .overlay(RoundedRectangle(cornerRadius: 18).stroke(inRange ? LabPalette.verified : LabPalette.hairlineStrong, lineWidth: inRange ? 2 : 1))
    }

    private var completedCenterCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 24))
                    .foregroundColor(LabPalette.verified)
                Text("样本采集完成")
                    .font(LabFont.title)
                    .foregroundColor(LabPalette.inkPrimary)
                Spacer()
                if store.datasetRulerModeEnabled {
                    dsTag("\(store.datasetRulerCompletedTargets.count)/\(DatasetRulerTarget.allCases.count)", LabPalette.verified)
                }
            }

            if let sample = store.datasetCompletedSample {
                VStack(alignment: .leading, spacing: 6) {
                    dsInfoRow("样本 ID", sample.id)
                    dsInfoRow("目标距离 / 戴镜", "\(sample.meta.targetDistanceCm) cm · \(sample.meta.glassesLabel)")
                    dsInfoRow("测距传感器", sample.meta.distanceSource == "TRUEDEPTH" ? "TrueDepth 红外" : "虹膜估距")
                    dsInfoRow(
                        "全程实测距离",
                        String(format: "%.1f – %.1f cm (最大偏差 %.1f cm)", sample.meta.distanceStats.minCm, sample.meta.distanceStats.maxCm, sample.meta.distanceStats.maxAbsErrorCm)
                    )
                    if let ruler = sample.meta.eccentricRuler, ruler.enabled {
                        dsInfoRow("标尺刻度", "\(ruler.targetId) (\(ruler.nominalPd)Δ · \(String(format: "%+.1f", ruler.offsetXCm)) cm)")
                        if let meanYaw = ruler.meanYawDeg, let maxYaw = ruler.maxAbsYawDeg {
                            dsInfoRow("头偏 Yaw", String(format: "均值 %+.1f° · 最大 %.1f°", meanYaw, maxYaw))
                        }
                    }
                    dsInfoRow("视频帧 / 光码事件", "\(sample.meta.videoFrameCount) 帧 · \(sample.meta.displayEventCount) 事件")
                    dsInfoRow("分辨率 / 重来次数", "\(sample.meta.videoWidth)×\(sample.meta.videoHeight) · \(sample.meta.restartCount) 次")
                    if let pTag = sample.meta.prismShortTag {
                        dsInfoRow("诱导三棱镜", pTag)
                    }
                }
                .padding(12)
                .background(LabPalette.surfaceElevated)
                .clipShape(RoundedRectangle(cornerRadius: 12))

                if let prism = sample.meta.prismInduction, prism.enabled {
                    let isConfirmed = prism.diplopiaConfirmed == true
                    let isFused = prism.diplopiaConfirmed == false
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text("复视状态（必选）").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                            Spacer()
                            dsTag(
                                isConfirmed ? "已确认复视" : (isFused ? "已标记融像" : "待确认"),
                                isConfirmed ? LabPalette.verified : (isFused ? LabPalette.danger : LabPalette.caution)
                            )
                        }
                        HStack(spacing: 8) {
                            Button {
                                store.updateCompletedSampleDiplopia(true)
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: "checkmark.circle.fill")
                                    Text("全程复视（有效）").font(LabFont.caption)
                                }
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .foregroundColor(isConfirmed ? LabPalette.onAccent : LabPalette.inkSecondary)
                                .background(isConfirmed ? LabPalette.verified : LabPalette.surfaceElevated)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                                .overlay(RoundedRectangle(cornerRadius: 10).stroke(isConfirmed ? LabPalette.verified : LabPalette.hairline, lineWidth: 1))
                            }
                            Button {
                                store.updateCompletedSampleDiplopia(false)
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: "exclamationmark.triangle.fill")
                                    Text("发生融像（作废）").font(LabFont.caption)
                                }
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .foregroundColor(isFused ? LabPalette.onAccent : LabPalette.inkSecondary)
                                .background(isFused ? LabPalette.danger : LabPalette.surfaceElevated)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                                .overlay(RoundedRectangle(cornerRadius: 10).stroke(isFused ? LabPalette.danger : LabPalette.hairline, lineWidth: 1))
                            }
                        }
                        if let saveErr = store.datasetDiplopiaSaveError {
                            Text(saveErr).font(LabFont.caption).foregroundColor(LabPalette.danger)
                        }
                    }
                }
            }

            let pendingDiplopia = (store.datasetCompletedSample?.meta.prismInduction?.enabled == true)
                && (store.datasetCompletedSample?.meta.prismInduction?.diplopiaConfirmed == nil)
            let nextRulerTarget = store.datasetRulerModeEnabled
                ? store.nextPendingRulerTarget(after: store.datasetRulerTarget)
                : nil

            HStack(spacing: 10) {
                Button(action: store.finishDatasetAndReturnToSetup) {
                    Text("返回数据集")
                        .font(LabFont.section)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(LabPalette.surfaceElevated)
                        .foregroundColor(LabPalette.inkPrimary)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(LabPalette.hairlineStrong, lineWidth: 1))
                }
                if store.datasetRulerModeEnabled {
                    if let next = nextRulerTarget {
                        Button(action: store.advanceToNextRulerTargetAndArm) {
                            Text("下一档（\(next.shortLabel)）")
                                .font(LabFont.section)
                                .frame(maxWidth: .infinity, minHeight: 48)
                                .background(LabPalette.accent)
                                .foregroundColor(LabPalette.onAccent)
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                        }
                    } else {
                        Button(action: store.finishDatasetAndReturnToSetup) {
                            Text("9 档已完成 · 返回")
                                .font(LabFont.section)
                                .frame(maxWidth: .infinity, minHeight: 48)
                                .background(LabPalette.verified)
                                .foregroundColor(LabPalette.onAccent)
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                        }
                    }
                } else {
                    Button(action: store.startDatasetArming) {
                        Text(pendingDiplopia ? "请先确认复视" : "继续采下一条")
                            .font(LabFont.section)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background(pendingDiplopia ? LabPalette.surfaceElevated : LabPalette.accent)
                            .foregroundColor(pendingDiplopia ? LabPalette.inkTertiary : LabPalette.onAccent)
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                    }
                    .disabled(pendingDiplopia)
                }
            }
        }
        .padding(18)
        .background(LabPalette.surface)
        .clipShape(RoundedRectangle(cornerRadius: 18))
        .overlay(RoundedRectangle(cornerRadius: 18).stroke(LabPalette.verified.opacity(0.6), lineWidth: 1.5))
    }

    private var bottomTelemetryBar: some View {
        let dist = store.datasetLiveDistanceCm
        let target = store.datasetTargetDistance.cm
        let inRange = store.datasetDistanceInRange
        let srcTag = store.datasetDistanceSource == "TRUEDEPTH" ? "TD" : "虹膜"
        let yawSuffix: String = {
            guard store.datasetRulerModeEnabled, let yaw = store.datasetLiveYawDeg else { return "" }
            return String(format: " · Yaw %+.1f°", yaw)
        }()

        return VStack(spacing: 8) {
            HStack {
                HStack(spacing: 6) {
                    Circle()
                        .fill(store.datasetPhase == .recording ? LabPalette.danger : LabPalette.caution)
                        .frame(width: 8, height: 8)
                    Text(store.datasetPhase == .recording
                        ? (store.datasetRulerModeEnabled
                            ? "采集中 · 盯住 \(store.datasetRulerTarget.shortLabel)"
                            : (store.datasetDualPositionEnabled ? "采集中 · 紧盯红绿缩圈" : "采集中 · 注视顶部白点"))
                        : "对距就绪")
                        .font(LabFont.section)
                        .foregroundColor(LabPalette.inkPrimary)
                }
                Spacer()
                if store.datasetPhase == .recording {
                    Text("\(max(1, store.live.remainingSec))s")
                        .font(LabFont.metricHero)
                        .foregroundColor(LabPalette.accent)
                }
            }

            if store.datasetPhase == .recording {
                GeometryReader { g in
                    ZStack(alignment: .leading) {
                        Capsule().fill(LabPalette.surfaceElevated)
                        Capsule()
                            .fill(LabPalette.accent)
                            .frame(width: g.size.width * CGFloat(min(1, max(0, store.live.stageProgress))))
                    }
                }
                .frame(height: 4)
            }

            HStack {
                Text(
                    dist.map { String(format: "%@ %.1f cm (目标 %d±2) · %.0f fps%@", srcTag, $0, Int(target), store.live.fps, yawSuffix) }
                    ?? String(format: "%@ --.- cm (目标 %d±2) · %.0f fps%@", srcTag, Int(target), store.live.fps, yawSuffix)
                )
                .font(LabFont.microMono)
                .foregroundColor(inRange ? LabPalette.verified : LabPalette.danger)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
                Spacer()
                Button(action: store.cancelDatasetCapture) {
                    HStack(spacing: 4) {
                        Image(systemName: "xmark")
                        Text("退出").font(LabFont.caption)
                    }
                    .foregroundColor(LabPalette.inkSecondary)
                    .padding(.horizontal, 10).padding(.vertical, 6)
                    .overlay(Capsule().stroke(LabPalette.hairlineStrong, lineWidth: 1))
                }
            }
        }
        .padding(14)
        .background(LabPalette.surface.opacity(0.92))
        .overlay(Rectangle().stroke(LabPalette.hairline, lineWidth: 1))
    }

    private func distanceGauge(currentCm: Float?, targetCm: Float, toleranceCm: Float) -> some View {
        let span: Float = 8.0
        let lo = targetCm - span
        let hi = targetCm + span
        return VStack(spacing: 4) {
            GeometryReader { g in
                let w = g.size.width
                let greenStart = CGFloat((targetCm - toleranceCm - lo) / (hi - lo)) * w
                let greenWidth = CGFloat((toleranceCm * 2) / (hi - lo)) * w
                ZStack(alignment: .leading) {
                    Capsule().fill(LabPalette.surfaceElevated).frame(height: 10)
                    RoundedRectangle(cornerRadius: 4)
                        .fill(LabPalette.verified.opacity(0.32))
                        .overlay(RoundedRectangle(cornerRadius: 4).stroke(LabPalette.verified, lineWidth: 1))
                        .frame(width: greenWidth, height: 14)
                        .offset(x: greenStart)
                    // 中心目标刻线
                    Rectangle()
                        .fill(LabPalette.inkPrimary.opacity(0.7))
                        .frame(width: 2, height: 18)
                        .offset(x: w * 0.5 - 1)
                    if let d = currentCm {
                        let clamped = min(hi, max(lo, d))
                        let x = CGFloat((clamped - lo) / (hi - lo)) * w
                        let ok = abs(d - targetCm) <= toleranceCm
                        Circle()
                            .fill(ok ? LabPalette.verified : LabPalette.danger)
                            .frame(width: 14, height: 14)
                            .overlay(Circle().stroke(Color.white, lineWidth: 1.5))
                            .offset(x: min(w - 14, max(0, x - 7)))
                    }
                }
            }
            .frame(height: 18)
            HStack {
                Text("\(Int(lo)) cm").font(LabFont.microMono).foregroundColor(LabPalette.inkTertiary)
                Spacer()
                Text("\(Int(targetCm - toleranceCm))–\(Int(targetCm + toleranceCm)) cm").font(LabFont.microMono).foregroundColor(LabPalette.verified)
                Spacer()
                Text("\(Int(hi)) cm").font(LabFont.microMono).foregroundColor(LabPalette.inkTertiary)
            }
        }
    }
}

// MARK: - 独立样式辅助

/// 高抓力防映光动态固视靶：
/// - 视觉抓力：向心连续缩圈（随 8s 进度平滑收拢）+ 红/绿等灰高饱和准星（近视离焦与低龄儿童均清晰可辨）+ 500ms 快节奏方向箭头；
/// - 光学防干扰：总面积 < 主白点 0.6%，红/绿等灰度且与 125ms m-序列异步，ON−OFF 与 L1−L2 差分中零映光残留。
private func activeFovealReticle(cueIndex: Int, progress: Double) -> some View {
    let clamped = min(1.0, max(0.0, progress))
    // 随 8s 采集平滑向心收缩的外环（34 pt -> 16 pt），制造持续的向心视觉汇聚拉住中央凹注视
    let ringDiam = CGFloat(34.0 - 18.0 * clamped)
    // 临床验光仪经典红/绿等灰度高对比色（鲜红 #FF3B30 与翠绿 #16A34A，灰度 Y 接近且辨识度极强）
    let isRed = (cueIndex % 2 == 0)
    let coreColor = isRed
        ? Color(red: 1.0, green: 0.23, blue: 0.19)
        : Color(red: 0.09, green: 0.64, blue: 0.29)
    let angleDeg = Double(cueIndex % 4) * 90.0

    return ZStack {
        Circle()
            .fill(Color.black)
            .frame(width: 36, height: 36)
        // 细微外向心缩圈（持续动效，0ms 静态空窗）
        Circle()
            .stroke(coreColor.opacity(0.65), lineWidth: 1.4)
            .frame(width: ringDiam, height: ringDiam)
        // 中心精确定位十字细线（指向绝对几何中心）
        Rectangle()
            .fill(coreColor.opacity(0.35))
            .frame(width: 24, height: 0.9)
        Rectangle()
            .fill(coreColor.opacity(0.35))
            .frame(width: 0.9, height: 24)
        // 500ms 快节奏高对比方向指示符（不识字/轻度近视均可轻松辨识）
        Image(systemName: "arrow.up")
            .font(.system(size: 11, weight: .bold))
            .foregroundColor(coreColor.opacity(0.92))
            .rotationEffect(.degrees(angleDeg))
            .transaction { $0.animation = nil }
    }
    .animation(nil, value: cueIndex)
}

private extension View {
    func dsCard() -> some View {
        self
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(LabPalette.surface)
            .clipShape(RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(LabPalette.hairline, lineWidth: 1))
    }
}

private func dsPill(_ text: String, _ color: Color) -> some View {
    Text(text)
        .font(LabFont.microMono)
        .foregroundColor(color)
        .padding(.horizontal, 10).padding(.vertical, 4)
        .background(LabPalette.canvas.opacity(0.84))
        .clipShape(Capsule())
        .overlay(Capsule().stroke(color.opacity(0.55), lineWidth: 1))
}

private func dsTag(_ text: String, _ color: Color) -> some View {
    Text(text)
        .font(LabFont.microMono)
        .foregroundColor(color)
        .padding(.horizontal, 7).padding(.vertical, 2)
        .background(color.opacity(0.15))
        .clipShape(Capsule())
}

private func dsChoiceButton(_ title: String, active: Bool, action: @escaping () -> Void) -> some View {
    Button(action: action) {
        Text(title)
            .font(LabFont.section)
            .lineLimit(1)
            .minimumScaleFactor(0.85)
            .frame(maxWidth: .infinity, minHeight: 44)
            .foregroundColor(active ? LabPalette.onAccent : LabPalette.inkSecondary)
            .background(active ? LabPalette.accent : LabPalette.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 10))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(active ? LabPalette.accent : LabPalette.hairline, lineWidth: 1))
    }
}

private func dsStatBox(_ label: String, _ value: String) -> some View {
    VStack(spacing: 2) {
        Text(value).font(LabFont.metricMono).foregroundColor(LabPalette.inkPrimary)
        Text(label).font(LabFont.microMono).foregroundColor(LabPalette.inkTertiary)
    }
    .frame(maxWidth: .infinity)
    .padding(.vertical, 8)
    .background(LabPalette.surfaceElevated)
    .clipShape(RoundedRectangle(cornerRadius: 10))
}

private func dsInfoRow(_ label: String, _ value: String) -> some View {
    HStack {
        Text(label).font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
        Spacer()
        Text(value).font(LabFont.microMono).foregroundColor(LabPalette.inkPrimary).lineLimit(1)
    }
}
