import AVKit
import EyeScreening
import SwiftUI
import UIKit

@main
struct StrabismusLabApp: App {
    @StateObject private var store = StrabismusLabStore()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            LabRootView()
                .environmentObject(store)
                .preferredColorScheme(.dark)
                .onChange(of: scenePhase) { phase in
                    if phase == .active && store.destination.needsCamera && !store.cameraAuthorized { store.checkPermission() }
                    if phase == .background && store.destination == .datasetCapture {
                        store.cancelDatasetCapture()
                    } else if phase == .background && store.destination == .capture {
                        store.interruptCapture()
                    }
                }
        }
    }
}

struct LabRootView: View {
    @EnvironmentObject var store: StrabismusLabStore

    var body: some View {
        switch store.destination {
        case .home:
            LabHome()
        case .inventory:
            LabDatasetSetupView()
        case .clinical:
            ClinicalSetup()
        case .console:
            LabConsoleView()
        case .capture:
            LabCaptureStageView()
        case .dashboard:
            if let report = store.activeReport {
                LabDashboardView(report: report)
            } else {
                LabConsoleView()
            }
        case .history:
            LabHistoryView()
        case .datasetSetup:
            LabDatasetSetupView()
        case .datasetCapture:
            LabDatasetCaptureView()
        }
    }
}

/// 控制台：实时 0.80R 光学取景仪 + 受试者标签 + 光码/3D 离轴参数 + 诊断视频录制开关。
struct LabConsoleView: View {
    @EnvironmentObject var store: StrabismusLabStore
    @State private var checkingDepth = false

    private let schemes: [LabCodingScheme] = [.mSequence, .manchester, .sparsePulse, .steady, .dark]

    var body: some View {
        if checkingDepth {
            DepthCheckView(camera: store.camera, check: store.camera.depthCheck) {
                checkingDepth = false
            }
        } else {
            console
        }
    }

    private var console: some View {
        ZStack(alignment: .bottom) {
            LabPalette.canvas.ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    HStack {
                        Button(action: store.backToConsole) {
                            Image(systemName: "chevron.left").frame(width: 44, height: 44)
                        }.accessibilityLabel("回到首页")
                        Text("自定义协议").font(LabFont.title).foregroundColor(LabPalette.inkPrimary)
                        Spacer()
                        Button("测量报告", action: store.openHistory).frame(minHeight: 44)
                    }

                    Button { checkingDepth = true } label: {
                        HStack {
                            Label("测距校验", systemImage: "ruler")
                            Spacer()
                            Text("TrueDepth").font(LabFont.metricMono)
                            Image(systemName: "chevron.right")
                        }
                        .font(LabFont.section).foregroundColor(LabPalette.accent)
                        .padding(.horizontal, 14).frame(minHeight: 48)
                        .background(LabPalette.accentSoft, in: RoundedRectangle(cornerRadius: 12))
                    }
                    .disabled(!store.cameraAuthorized)

                    // 光学取景仪
                    VStack(spacing: 10) {
                        HStack {
                            Circle()
                                .fill(store.live.faceDetected ? LabPalette.verified : LabPalette.caution)
                                .frame(width: 8, height: 8)
                            Text("光学取景仪 · \(Int(store.config.searchRadiusFraction * 100))%R")
                                .font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                            Spacer()
                            Toggle("标注", isOn: $store.showPreviewOverlay)
                                .labelsHidden()
                                .tint(LabPalette.accent)
                        }

                        ZStack {
                            if store.cameraAuthorized {
                                LabCameraPreviewView(previewLayer: store.camera.sharedPreviewLayer)
                                if store.showPreviewOverlay {
                                    LabViewfinderOverlay(live: store.live)
                                }
                                VStack {
                                    HStack {
                                        hudPill(
                                            store.live.distanceCm > 0
                                                ? String(format: "%.1f / %d cm", store.live.distanceCm, Int(store.config.targetDistanceCm))
                                                : "-- / \(Int(store.config.targetDistanceCm)) cm",
                                            store.live.distanceOk ? LabPalette.verified : LabPalette.caution
                                        )
                                        Spacer()
                                        hudPill(
                                            String(format: "%.0f fps · L%d/R%d", store.live.fps, store.live.leftCandidates.count, store.live.rightCandidates.count),
                                            LabPalette.accent
                                        )
                                    }
                                    Spacer()
                                }
                                .padding(8)
                            } else {
                                VStack(spacing: 10) {
                                    Text("需要前置相机权限进行 4K 光学采集").font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                                    Button("授权前置相机", action: store.checkPermission)
                                        .padding(.horizontal, 16).padding(.vertical, 10)
                                        .background(LabPalette.accent)
                                        .foregroundColor(LabPalette.onAccent)
                                        .clipShape(RoundedRectangle(cornerRadius: 10))
                                }
                            }
                        }
                        .aspectRatio(4.0 / 3.0, contentMode: .fit)
                        .background(Color.black)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(LabPalette.hairline, lineWidth: 1))

                        HStack(spacing: 8) {
                            miniMetric("虹膜 L/R", "\(Int(store.live.leftIrisDiameterPx))/\(Int(store.live.rightIrisDiameterPx)) px")
                            miniMetric("YAW", store.live.yawDeg.map { String(format: "%+.0f°", $0.floatValue) } ?? "—")
                            miniMetric("PITCH", store.live.pitchDeg.map { String(format: "%+.0f°", $0.floatValue) } ?? "—")
                            miniMetric("对比度", "\(Int(store.live.leftVisibilityContrast?.floatValue ?? 0))/\(Int(store.live.rightVisibilityContrast?.floatValue ?? 0))")
                        }
                    }
                    .labCard()

                    // 受试者与录制选项
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Text("受试者与条件标签").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                            Spacer()
                            Toggle("录制叠加诊断视频", isOn: $store.recordVideo)
                                .font(LabFont.caption)
                                .foregroundColor(LabPalette.inkSecondary)
                                .tint(LabPalette.verified)
                                .fixedSize()
                        }
                        HStack(spacing: 10) {
                            TextField("匿名编号", text: Binding(
                                get: { store.config.subjectId },
                                set: { v in store.updateConfig { copyConfig($0, subjectId: v) } }
                            ))
                            .textFieldStyle(.plain)
                            .padding(10)
                            .background(LabPalette.surfaceElevated)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(LabPalette.hairline, lineWidth: 1))

                            TextField("PACT 真值备注", text: Binding(
                                get: { store.config.clinicalNote },
                                set: { v in store.updateConfig { copyConfig($0, clinicalNote: v) } }
                            ))
                            .textFieldStyle(.plain)
                            .padding(10)
                            .background(LabPalette.surfaceElevated)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(LabPalette.hairline, lineWidth: 1))
                        }
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(["裸眼", "框架眼镜", "隐形眼镜"], id: \.self) { g in
                                    pillButton(g, active: store.config.glassesState == g) {
                                        store.feedback.toggle()
                                        store.updateConfig { copyConfig($0, glassesState: g) }
                                    }
                                }
                            }
                        }

                        Divider().background(LabPalette.hairline)
                        LabFeedbackControlBar(feedback: store.feedback)
                    }
                    .labCard()

                    // 光码、搜索半径与 3D 离轴光源参数
                    VStack(alignment: .leading, spacing: 10) {
                        Text("光码协议与 3D 光学参数").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(schemes, id: \.name) { s in
                                    pillButton(s.label, active: store.config.codingScheme == s) {
                                        // 曼彻斯特双相每码元含前后两个半周期：默认推荐 500ms（半周期 250ms），仍可手动切回 250ms 做消融对照
                                        let nextChip: Int64 = (s == .manchester && store.config.chipDurationMs < 500) ? 500 : store.config.chipDurationMs
                                        store.updateConfig { copyConfig($0, codingScheme: s, chipDurationMs: nextChip) }
                                    }
                                }
                            }
                        }
                        HStack {
                            Text("虹膜搜索半径").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                            Spacer()
                            Text(String(format: "%.2f R (%.0f%% 面积)", store.config.searchRadiusFraction, store.config.searchRadiusFraction * store.config.searchRadiusFraction * 100))
                                .font(LabFont.microMono).foregroundColor(LabPalette.accent)
                        }
                        Slider(
                            value: Binding(
                                get: { Double(store.config.searchRadiusFraction) },
                                set: { v in store.updateConfig { copyConfig($0, searchRadiusFraction: Float((v * 20).rounded() / 20)) } }
                            ),
                            in: 0.60...0.90,
                            step: 0.05
                        )
                        .tint(LabPalette.accent)

                        HStack {
                            Text("白点直径（随距离规范）").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                            Spacer()
                            Text(String(format: "Ø%.0f mm · Δy %.0f mm", store.config.stimulusDiameterMm, store.config.lightOffsetYMm))
                                .font(LabFont.microMono)
                                .foregroundColor(LabPalette.accent)
                                .padding(.horizontal, 10).padding(.vertical, 6)
                                .background(LabPalette.accentSoft)
                                .clipShape(Capsule())
                                .overlay(Capsule().stroke(LabPalette.accent, lineWidth: 1))
                        }

                        HStack {
                            Text("白点-前摄水平离轴 Δx").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                            Spacer()
                            Text(String(format: "%+.1f mm", store.config.lightOffsetXMm))
                                .font(LabFont.microMono).foregroundColor(LabPalette.accent)
                        }
                        Slider(
                            value: Binding(
                                get: { store.config.lightOffsetXMm },
                                set: { v in store.updateConfig { copyConfig($0, lightOffsetXMm: (v * 10).rounded() / 10) } }
                            ),
                            in: -10.0...10.0,
                            step: 0.5
                        )
                        .tint(LabPalette.accent)

                        HStack {
                            Text("白点-前摄垂直离轴 Δy").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                            Spacer()
                            Text(String(format: "%.0f mm", store.config.lightOffsetYMm))
                                .font(LabFont.microMono).foregroundColor(LabPalette.accent)
                        }
                        Slider(
                            value: Binding(
                                get: { store.config.lightOffsetYMm },
                                set: { v in store.updateConfig { copyConfig($0, lightOffsetYMm: v.rounded()) } }
                            ),
                            in: 8.0...40.0,
                            step: 1.0
                        )
                        .tint(LabPalette.accent)

                        HStack {
                            Text("测试流程").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                            Spacer()
                            Text("目标 \(Int(store.config.targetDistanceCm)) cm · 约 \(store.config.estimatedDurationSec)s")
                                .font(LabFont.microMono).foregroundColor(LabPalette.accent)
                        }
                        // 展开每个阶段的独立选择，不让预设悄悄带上遮盖。

                        HStack(spacing: 8) {
                            pillButton("看近 \(store.config.nearDurationSec)s", active: store.config.includeNear) {
                                store.updateConfig { copyConfig($0, includeNear: !$0.includeNear) }
                            }
                            pillButton("看远 \(store.config.farDurationSec)s", active: store.config.includeFar) {
                                store.updateConfig { copyConfig($0, includeFar: !$0.includeFar) }
                            }
                            pillButton("遮盖对照", active: store.config.includeCover) {
                                store.updateConfig { copyConfig($0, includeCover: !$0.includeCover) }
                            }
                        }

                        HStack {
                            Text("工作距离").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                            Spacer()
                            ForEach([Float(25.0), 33.0], id: \.self) { dist in
                                let diam = Int(StrabismusLabStore.recommendedStimulusDiameterMm(forDistanceCm: dist))
                                pillButton("\(Int(dist)) cm · Ø\(diam)", active: abs(store.config.targetDistanceCm - dist) < 0.5) {
                                    store.feedback.toggle()
                                    store.setTargetDistance(dist)
                                }
                            }
                        }

                        HStack {
                            Text("码元时长").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                            Spacer()
                            ForEach([Int64(125), 250, 500], id: \.self) { ms in
                                pillButton("\(ms)ms", active: store.config.chipDurationMs == ms) {
                                    store.updateConfig { copyConfig($0, chipDurationMs: ms) }
                                }
                            }
                        }
                    }
                    .labCard()
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
                .padding(.bottom, 96)
            }

            // 底部主 CTA
            VStack(spacing: 0) {
                Divider().background(LabPalette.hairline)
                Button(action: store.startCapture) {
                    HStack(spacing: 8) {
                        Image(systemName: store.recordVideo ? "record.circle.fill" : "play.fill")
                        Text("开始采集（\(store.config.activeStages.count) 阶段 · 约 \(store.config.estimatedDurationSec)s\(store.recordVideo ? " · 录视频" : "")）").font(LabFont.section)
                    }
                    .frame(maxWidth: .infinity, minHeight: 50)
                    .background(store.cameraAuthorized && !store.config.activeStages.isEmpty ? LabPalette.accent : LabPalette.surfaceElevated)
                    .foregroundColor(store.cameraAuthorized ? LabPalette.onAccent : LabPalette.inkTertiary)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                }
                .disabled(!store.cameraAuthorized || store.config.activeStages.isEmpty)
                .padding(.horizontal, 16).padding(.vertical, 12)
            }
            .background(LabPalette.canvas.opacity(0.95))
        }
    }
}

/// 全屏协议的提示和操作叠在画布边缘，不能把固视点挤离屏幕中心。
struct LabCaptureStageView: View {
    @EnvironmentObject var store: StrabismusLabStore

    private var waiting: Bool { store.live.stageWaitingConfirm }
    private var startBlocked: Bool {
        store.fullScreenCoded && (store.live.alignmentGuide?.ready != true || store.live.countdownSec > 0)
    }
    private var cover: Bool { store.live.stage == .coverTest }
    private var priming: Bool { waiting || store.live.inReactionBuffer }
    private var canSkip: Bool { cover || store.live.stage == .farFixation }
    private var idle: Bool { waiting && store.live.capturedFrames == 0 }

    var body: some View {
        if store.fullScreenCoded {
            fullScreenStage
                .foregroundColor(LabPalette.inkPrimary)
                .background(LabPalette.stimulusBlack.ignoresSafeArea())
        } else {
            legacyStage
        }
    }

    private var legacyStage: some View {
        TimelineView(.animation) { context in
            VStack(spacing: 0) {
                LabCaptureTarget(stage: store.live.stage, config: store.config,
                                 intensity: store.analyzing ? 0 : (priming ? 1 : store.renderedIntensity),
                                 lowerLamp: !priming && store.lowerCoverLamp,
                                 fixedDual: store.quickNear ? store.captureDual : nil)
                    .layoutPriority(1)
                if store.analyzing {
                    Spacer()
                    ProgressView("正在核对双眼映光").tint(LabPalette.accent)
                    Spacer()
                } else if waiting {
                    ScrollView {
                        briefing.padding(.horizontal, 20).padding(.vertical, 12)
                    }
                } else {
                    Spacer(minLength: 0)
                    if cover {
                        Text(store.live.coverHolding ? "保持" : store.live.coverInstruction)
                            .font(LabFont.title).multilineTextAlignment(.center)
                            .foregroundColor(store.live.coverHolding ? LabPalette.verified : LabPalette.inkPrimary)
                        if !store.config.codingScheme.usesTemporalCode {
                            Button("手动确认本步遮盖", action: store.manualAdvanceCover)
                                .font(LabFont.caption).frame(minHeight: 44)
                        }
                    }
                    Spacer(minLength: 0)
                    progress
                }
                actions
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .foregroundColor(LabPalette.inkPrimary)
            .background(LabPalette.stimulusBlack.ignoresSafeArea())
            .onAppear { store.onDisplayTick() }
            .onChange(of: context.date) { _ in store.onDisplayTick() }
        }
    }

    private var fullScreenStage: some View {
        ZStack(alignment: .topTrailing) {
            // 固视点在整屏物理中心，提示卡和退出按钮留在安全区内。
            LabScreenCanvas(tick: store.onScreenRefresh)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .overlay {
                    ZStack {
                        Circle().fill(LabPalette.stimulusBlack).frame(width: 30, height: 30)
                        Circle().stroke(LabPalette.inkPrimary.opacity(0.72), lineWidth: 1.5).frame(width: 30, height: 30)
                        Circle().fill(LabPalette.accent).frame(width: 12, height: 12)
                    }
                }
                .allowsHitTesting(false)
                .accessibilityHidden(true)
                .ignoresSafeArea()
            if store.analyzing {
                ProgressView("正在核对采集记录").tint(LabPalette.accent)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(LabPalette.stimulusBlack.ignoresSafeArea())
            } else if waiting {
                VStack(spacing: 0) {
                    VStack(spacing: 8) {
                        Text("台架对准中央蓝点，请勿直视").font(LabFont.section)
                        if store.live.retryAvailable {
                            Text(store.live.stageBriefingBody)
                                .font(LabFont.body).foregroundColor(LabPalette.caution)
                        }
                        HStack(spacing: 8) {
                            let guide = store.live.alignmentGuide
                            Text(guide?.hint ?? "等待相机画面").font(LabFont.body)
                                .foregroundColor(guide?.ready == true ? LabPalette.verified : LabPalette.caution)
                            Text(guide?.reading ?? "— cm").font(LabFont.metricMono)
                            Spacer(minLength: 0)
                            Button(action: store.replayGuidance) {
                                Image(systemName: "speaker.wave.2").frame(width: 44, height: 44)
                            }.accessibilityLabel("重播引导")
                                .disabled(store.live.countdownSec > 0)
                        }
                    }
                    .padding(.horizontal, 16).padding(.top, 12)
                    .background(LabPalette.surface, in: RoundedRectangle(cornerRadius: 16))
                    .padding(.horizontal, 16)
                    Spacer(minLength: 40)
                    actions.padding(.top, 8).background(LabPalette.surface)
                }
            } else {
                Button(action: store.finishEarlyAndAnalyze) {
                    Text("结束").font(LabFont.caption).foregroundColor(LabPalette.inkPrimary)
                        .padding(.horizontal, 10).padding(.vertical, 5)
                        .background(LabPalette.surface, in: Capsule())
                        .frame(minWidth: 52, minHeight: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("结束全屏编码，保留已采帧")
                .padding(.trailing, 8)
            }
        }
    }

    private var targetHint: String {
        if cover { return "看两灯之间的小蓝点" }
        if store.quickNear { return "一直看蓝色小点" }
        if store.live.stage == .farFixation { return "越过手机，看 6 米外的目标" }
        return store.config.codingScheme == .dark ? "保持正视" : "看白灯中央的小蓝点"
    }


    private var briefing: some View {
        VStack(spacing: 12) {
            Text(targetHint).font(LabFont.title).multilineTextAlignment(.center)
            if store.live.retryAvailable {
                Text("还能再试一次 · \(store.live.stageBriefingBody)").font(LabFont.body)
                    .foregroundColor(LabPalette.caution).fixedSize(horizontal: false, vertical: true)
            } else {
                Text(cover ? "先睁开双眼，听到口令再遮眼。" :
                     store.quickNear && store.captureDual ? "白灯上下交替，视线留在中间。可以正常眨眼。" :
                     store.live.stage == .farFixation ? "保持手机位置不动。" :
                        store.config.codingScheme == .dark ? "此轮不亮灯。" : "灯闪时继续看这个点，可以正常眨眼。")
                    .font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
                    .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            }
            VStack(spacing: 9) {
                Text(store.live.readinessMessage).font(LabFont.section)
                    .foregroundColor(store.live.readyForCapture ? LabPalette.verified : LabPalette.caution)
                Text(store.live.distanceCm > 0 ?
                     String(format: "%.1f cm  /  目标 %.0f cm", store.live.distanceCm, store.live.targetDistanceCm) :
                        "目标距离 \(Int(store.live.targetDistanceCm)) cm")
                    .font(LabFont.metricMono).foregroundColor(LabPalette.inkSecondary)
                if store.live.autoStartArmed {
                    ProgressView(value: Double(min(1, max(0, store.live.readyHoldProgress)))).tint(LabPalette.verified)
                        .accessibilityLabel("自动开始")
                }
            }.padding(14).frame(maxWidth: .infinity)
                .background(LabPalette.surface, in: RoundedRectangle(cornerRadius: 14))
            HStack {
                Text("\(store.live.stageIndex)/\(store.live.totalStages)  \(store.live.stage.title)")
                    .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                Spacer()
                Button {
                    store.replayGuidance()
                } label: {
                    Label("重播", systemImage: "speaker.wave.2").font(LabFont.caption)
                        .foregroundColor(LabPalette.accent).frame(minWidth: 60, minHeight: 44)
                }
            }
        }
    }

    private var progress: some View {
        VStack(spacing: 10) {
            HStack {
                Text(store.live.warning ?? (cover ? "保持注视中间的小点" : store.live.prompt))
                    .font(LabFont.body)
                    .foregroundColor(store.live.warning == nil ? LabPalette.inkSecondary : LabPalette.caution)
                Spacer()
                Text(cover ? "\(min(store.live.coverStepTotal, store.live.coverStepIndex + 1))/\(store.live.coverStepTotal)" :
                     "\(store.live.remainingSec) 秒").font(LabFont.metricMono).foregroundColor(LabPalette.accent)
            }
            ProgressView(value: Double(min(1, max(0, store.live.stageProgress)))).tint(LabPalette.accent)
                .accessibilityLabel("采集进度")
        }.padding(.horizontal, 20)
    }

    private var actions: some View {
        VStack(spacing: store.fullScreenCoded ? 8 : 2) {
            if waiting {
                Button(action: store.confirmStageReady) {
                    Text(store.live.countdownSec > 0 ? "倒计时 \(store.live.countdownSec) 秒" :
                         store.live.autoStartArmed ? "立即开始" : store.live.retryAvailable ? "再试一次" :
                         store.fullScreenCoded ? "开始全屏编码 · 8 秒" : "开始")
                        .font(LabFont.section).foregroundColor(LabPalette.onAccent)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(LabPalette.accent, in: RoundedRectangle(cornerRadius: 14))
                }
                .disabled(startBlocked)
                .opacity(startBlocked && store.live.countdownSec == 0 ? 0.5 : 1)
            }
            HStack {
                if canSkip { Button(cover ? "跳过遮盖" : "跳过看远", action: store.skipStage).frame(minHeight: 44) }
                Spacer()
                Button(idle ? "退出" : "结束并保存") {
                    if idle { store.cancelCapture() } else { store.finishEarlyAndAnalyze() }
                }.frame(minWidth: 60, minHeight: 44)
            }.font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
        }
        .padding(.horizontal, 20).padding(.top, 6)
        .disabled(store.analyzing)
    }
}

/// 5-Tab 全景数据可视化、叠加视频回放与 Debug 工作台。
struct LabDashboardView: View {
    @EnvironmentObject var store: StrabismusLabStore
    let report: LabSessionReport
    private var fullScreen: Bool { report.config.stimulusLayout == .fullScreenCoded }

    @State private var tab = 0
    @State private var stageChoice = 0
    @State private var eyeChoice = 0
    @State private var videoMode = 0 // 0 = 四联科研拼接 annotated.mp4 (16:9), 1 = 原始高清 original.mp4 (9:16)
    @State private var shareItem: URL?
    @State private var exportError: String?

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button(action: {
                    store.backToConsole()
                }) {
                    Image(systemName: "chevron.left").foregroundColor(LabPalette.inkPrimary).frame(width: 44, height: 44)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(report.config.subjectId).font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                    Text("\(report.algorithmVersion) · \(report.sourceWidth)×\(report.sourceHeight)")
                        .font(LabFont.microMono).foregroundColor(LabPalette.inkSecondary)
                }
                Spacer()
                Menu {
                    if fullScreen {
                        Button(store.datasetExportingZip ? "正在打包…" : "本次全屏会话 (ZIP)", action: exportFullScreen)
                            .disabled(store.renderingVideo || store.datasetExportingZip)
                    }
                    ForEach(LabExportFormat.allCases) { fmt in
                        if let url = store.exportURL(for: report, format: fmt) {
                            Button(fmt.label) { shareItem = url }
                        }
                    }
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "square.and.arrow.up")
                        Text("导出").font(LabFont.caption)
                    }
                    .foregroundColor(LabPalette.onAccent)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background(LabPalette.accent)
                    .clipShape(Capsule())
                    .frame(minHeight: 44)
                }
            }
            .padding(.horizontal, 12).padding(.vertical, 6)

            if store.renderingVideo {
                HStack(spacing: 8) {
                    ProgressView(value: store.videoRenderProgress).tint(LabPalette.accent)
                    Text("合成叠加视频 \(Int(store.videoRenderProgress * 100))%")
                        .font(LabFont.microMono).foregroundColor(LabPalette.accent)
                }
                .padding(.horizontal, 16).padding(.bottom, 6)
            }
            if let exportError {
                Text(exportError).font(LabFont.body).foregroundColor(LabPalette.caution)
                    .padding(.horizontal, 16).padding(.bottom, 6)
            }

            Picker("Tab", selection: $tab) {
                Text("总览").tag(0)
                Text("光码").tag(1)
                Text("时序").tag(2)
                Text("视频").tag(3)
                Text("逐帧").tag(4)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 14).padding(.bottom, 8)

            ScrollView {
                VStack(spacing: 14) {
                    if tab == 0 {
                        overviewContent
                    } else if tab == 1 {
                        if fullScreen {
                            fullScreenArchive
                        } else if let review = report.fixedReview {
                            LabFixedSummary(review: review)
                        } else {
                            codedContent
                        }
                    } else if tab == 2 {
                        debugContent
                    } else if tab == 3 {
                        videoContent
                    } else {
                        framesContent
                    }
                }
                .padding(16)
            }
        }
        .background(LabPalette.canvas.ignoresSafeArea())
        .sheet(isPresented: Binding(get: { shareItem != nil }, set: { if !$0 { shareItem = nil } })) {
            if let url = shareItem {
                LabShareSheet(items: [url])
            }
        }
    }

    private func exportFullScreen() {
        exportError = nil
        store.exportFullScreenZip(report) { url in
            guard store.activeReport?.sessionId == report.sessionId else { return }
            if let url { shareItem = url }
            else { exportError = store.datasetExportError ?? "本次会话未打包完成，请稍后重试。" }
        }
    }

    private func alignmentCard(_ title: String, _ metrics: LabAlignmentMetrics?, _ color: Color) -> some View {
        let horizontal = (metrics?.hde3dPrism ?? metrics?.hdeVergence3dPrism).map { String(format: "%+.1fΔ", $0.doubleValue) } ?? "未输出"
        let raw = metrics?.hde3dPrism == nil && metrics?.hdeVergence3dPrism != nil
        let vertical = metrics?.vde3dPrism.map { String(format: "%+.1fΔ", $0.doubleValue) } ?? "未输出"
        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(title).font(LabFont.section).foregroundColor(color)
                Spacer()
                Text("\(metrics?.validBinocularFrames ?? 0) 帧双眼有效")
                    .font(LabFont.microMono).foregroundColor(LabPalette.inkSecondary)
            }
            HStack(spacing: 12) {
                axisValue(raw ? "水平聚散（未校准）" : "水平 HDE", horizontal)
                Divider().overlay(LabPalette.hairline)
                axisValue("垂直 VDE", vertical)
            }
        }.labCard()
    }

    private func axisValue(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
            Text(value).font(value == "未输出" ? LabFont.body : LabFont.metricHero).foregroundColor(LabPalette.inkPrimary)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private var overviewContent: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(report.captureLabel)
                        .font(LabFont.caption)
                        .foregroundColor(captureColor(report))
                        .padding(.horizontal, 10).padding(.vertical, 4)
                        .background(captureColor(report).opacity(0.16))
                        .clipShape(Capsule())
                    Spacer()
                    Text(report.fixedPlan?.title ?? (report.guidedReport ? report.captureDetail : "置信 \(Int(report.confidenceScore * 100))%"))
                        .font(LabFont.microMono).foregroundColor(LabPalette.inkSecondary)
                }
                Text(report.headline).font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                if let check = report.fixedReview {
                    Text(check.lampLabel + " · " + check.irisLabel)
                        .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                }
                if let status = store.archiveStatus {
                    Text(status.description)
                        .font(LabFont.caption)
                        .foregroundColor(status.finished && !status.saved ? LabPalette.caution : LabPalette.inkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let cls = report.coverClassification {
                    Text("遮盖分型：\(cls)").font(LabFont.caption).foregroundColor(LabPalette.verified)
                }
                if !report.summaryNotes.isEmpty {
                    DisclosureGroup("查看判读说明") {
                        ForEach(report.summaryNotes, id: \.self) { note in
                            Text(note).font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                                .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 4)
                        }
                    }.font(LabFont.body).tint(LabPalette.accent)
                }
            }
            .labCard()

            if report.config.includeNear && !fullScreen {
                alignmentCard("近距 · \(Int(report.config.targetDistanceCm)) cm", report.nearMetrics, LabPalette.accent)
            }
            if report.config.includeFar {
                alignmentCard("远距 · 6 m", report.farMetrics, LabPalette.rightEye)
            }
            if report.config.includeCover {
                VStack(alignment: .leading, spacing: 10) {
                    Text("遮盖与去遮盖").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                    auditRow("显斜", report.coverTropiaMedianPrism.map { String(format: "%.1fΔ", $0.doubleValue) } ?? "未输出")
                    auditRow("隐斜", report.coverPhoriaMedianPrism.map { String(format: "%.1fΔ", $0.doubleValue) } ?? "未输出")
                }.labCard()
            }

            if report.fixedPlan == nil, let nm = report.nearMetrics, nm.hdeVergence3dPrism != nil {
                DisclosureGroup("查看几何与线性对照") {
                    auditRow("水平眼位 / 原始聚散", "\(nm.hde3dPrism.map { String(format: "%+.1fΔ", $0.doubleValue) } ?? "—") / \(nm.hdeVergence3dPrism.map { String(format: "%+.1fΔ", $0.doubleValue) } ?? "—")")
                    auditRow("线性 175.5 HDE / 3D SD", "\(nm.hdePrism.map { String(format: "%+.1fΔ", $0.doubleValue) } ?? "—") / ±\(nm.hde3dSdPrism.map { String(format: "%.1fΔ", $0.doubleValue) } ?? "—")")
                    if let sg = nm.sigmaGeomHdePrism?.doubleValue {
                        let ind = nm.sigmaGeomIndependentPrism?.doubleValue ?? 0
                        let sh = nm.sigmaGeomSharedPrism?.doubleValue ?? 0
                        let pq = nm.physicalQualityScore.map { String(format: "%.2f", $0.doubleValue) } ?? "—"
                        auditRow("理论误差 σ_geom · 物理质量", "±\(String(format: "%.1fΔ", sg)) (独立 \(String(format: "%.1f", ind)) / 共享 \(String(format: "%.1f", sh))) · Q=\(pq)")
                    }
                    if let intr = report.cameraIntrinsics {
                        auditRow("相机内参 fx/fy · 离轴 Δx/Δy", "\(String(format: "%.0f/%.0f px", intr.fx, intr.fy)) · \(String(format: "%+.1f/%.0f mm", intr.lightOffsetXMm, intr.lightOffsetYMm))")
                    }
                }.font(LabFont.body).tint(LabPalette.accent)
                .labCard()
            }

            if report.fixedPlan == nil && !fullScreen {
                VStack(alignment: .leading, spacing: 10) {
                    Text("双目虹膜归一化角膜映光靶图").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                    LabBinocularTargetMap(
                        leftPoints: report.leftScatter,
                        rightPoints: report.rightScatter,
                        leftAnchor: (report.nearLeftCode?.referenceRelX?.doubleValue, report.nearLeftCode?.referenceRelY?.doubleValue),
                        rightAnchor: (report.nearRightCode?.referenceRelX?.doubleValue, report.nearRightCode?.referenceRelY?.doubleValue),
                        searchRadius: report.config.searchRadiusFraction
                    )
                }.labCard()
            }
        }
    }

    private var fullScreenArchive: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("全屏编码 · 3×2").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
            auditRow("协议", report.config.stimulusLayout.protocolId)
            ForEach(report.fullScreenTimings, id: \.attempt) { timing in
                auditRow("第 \(timing.attempt) 次", timing.summary)
            }
            auditRow("显示回调", "\(report.displayEvents.count) 次")
            auditRow("引擎帧", "\(report.totalFrames) 帧")
            if let status = store.archiveStatus {
                auditRow("眼区日志", "\(status.patchFrames) / \(status.engineFrames) 行")
                if status.finished {
                    auditRow("录像索引", "\(status.indexedFrames) / \(status.engineFrames) 帧")
                    if let dropped = status.queueReplacements {
                        auditRow("排队替换", "\(dropped) 帧")
                    }
                }
            }
            Text("用完整报告、显示事件和双眼灰度眼区离线定位屏幕中心。日志也保留缺眼的帧。")
                .font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
        }.labCard()
    }

    private var codedContent: some View {
        let active: CornealCodeV8Result? = stageChoice == 0
            ? (eyeChoice == 0 ? report.nearLeftCode : report.nearRightCode)
            : (eyeChoice == 0 ? report.farLeftCode : report.farRightCode)
        let tint = eyeChoice == 0 ? LabPalette.accent : LabPalette.rightEye

        return VStack(spacing: 14) {
            HStack(spacing: 8) {
                pillButton("看近", active: stageChoice == 0) { stageChoice = 0 }
                pillButton("看远", active: stageChoice == 1) { stageChoice = 1 }
                pillButton("左眼 L", active: eyeChoice == 0) { eyeChoice = 0 }
                pillButton("右眼 R", active: eyeChoice == 1) { eyeChoice = 1 }
            }
            if let res = active {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text(res.codeVerified ? "光码验证通过" : "未通过光码显著性门槛")
                            .font(LabFont.section)
                            .foregroundColor(res.codeVerified ? LabPalette.verified : LabPalette.caution)
                        Spacer()
                        Text("lag \(res.lagMs.map { String(format: "%.0f ms", $0.doubleValue) } ?? "—")")
                            .font(LabFont.microMono).foregroundColor(LabPalette.accent)
                    }
                    HStack(spacing: 8) {
                        metricBox("训练 r", res.trainCorrelation.map { String(format: "%.3f", $0.doubleValue) } ?? "—", "≥0.35", tint)
                        metricBox("留出 r", res.heldOutCorrelation.map { String(format: "%.3f", $0.doubleValue) } ?? "—", "≥0.30", res.codeVerified ? LabPalette.verified : LabPalette.caution)
                        metricBox("错码 |r|", res.maxWrongCodeCorrelation.map { String(format: "%.3f", $0.doubleValue) } ?? "—", "63 错码", LabPalette.inkSecondary)
                    }
                }
                .labCard()

                LabCodedWaveformChart(waveform: res.waveform, tint: tint)
                LabShiftNullChart(result: res, tint: tint)

                if let audit = res.emissionAudit {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("亮灭发射审计").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                        auditRow("亮灯 / 灭灯 / 低电平", "\(audit.stableOnFrames) / \(audit.stableOffFrames) / \(audit.stableDimFrames)")
                        auditRow("过渡 / 未知帧", "\(audit.transitionFrames) / \(audit.unknownFrames)")
                        auditRow("门控前独立灭灯检出", "\(audit.independentOffMeasurements) 帧")
                        auditRow("抑制数 / 最终灭灯检出", "\(audit.suppressedMeasurements) / \(audit.finalOffMeasurements)")
                    }
                    .labCard()
                }
            } else {
                Text("该阶段/眼别暂无光码观测数据").font(LabFont.body).foregroundColor(LabPalette.inkTertiary).labCard()
            }
        }
    }

    private var debugContent: some View {
        let frames = report.frames
        let target = Double(report.config.targetDistanceCm)
        let tolerance = Double(report.config.distanceToleranceCm)
        let hde3d = frames.compactMap { f in f.hde3dPrism.map { (f.elapsedSec, $0.doubleValue) } }
        let hdeLin = frames.compactMap { f in f.hdePrism.map { (f.elapsedSec, $0.doubleValue) } }
        let vde3d = frames.compactMap { f in (f.vde3dPrism ?? f.vdePrism).map { (f.elapsedSec, $0.doubleValue) } }
        let dist = frames.filter { $0.distanceCm > 0 }.map { ($0.elapsedSec, Double($0.distanceCm)) }
        let lVis = frames.compactMap { f in f.leftVisibilityContrast.map { (f.elapsedSec, Double($0.floatValue)) } }
        let rVis = frames.compactMap { f in f.rightVisibilityContrast.map { (f.elapsedSec, Double($0.floatValue)) } }
        let markers = report.coverRefixations.map(\.uncoveredAtSec)

        return VStack(spacing: 14) {
            if !fullScreen {
                LabTimeSeriesChart(
                    title: "逐帧水平不对称量与垂直偏差",
                    unit: "Δ",
                    series: [
                        LabLineSeries(name: "3D 水平", color: LabPalette.accent, points: hde3d),
                        LabLineSeries(name: "线性水平", color: LabPalette.inkSecondary, points: hdeLin),
                        LabLineSeries(name: "3D VDE", color: LabPalette.rightEye, points: vde3d),
                    ],
                    referenceLines: [(10, LabPalette.danger), (-10, LabPalette.danger), (0, LabPalette.hairlineStrong)],
                    eventMarkersSec: markers
                )
            }

            if !report.coverRefixations.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    Text("遮盖/去遮盖毫秒级再注视动力学曲线（共 \(report.coverRefixations.count) 次）")
                        .font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                    ForEach(Array(report.coverRefixations.enumerated()), id: \.offset) { _, ev in
                        LabCoverKinematicsChart(event: ev)
                    }
                }
                .labCard()
            }

            LabTimeSeriesChart(
                title: String(format: "虹膜测距（%.0f ± %g cm）", target, tolerance),
                unit: "cm",
                series: [LabLineSeries(name: "距离", color: LabPalette.verified, points: dist)],
                referenceLines: [(target - tolerance, LabPalette.caution), (target, LabPalette.accent), (target + tolerance, LabPalette.caution)]
            )
            LabTimeSeriesChart(
                title: fullScreen ? "左右眼像素可见性对比度" : "左右眼像素可见性对比度（遮盖拐点信号）",
                unit: "gray",
                series: [
                    LabLineSeries(name: "左眼", color: LabPalette.accent, points: lVis),
                    LabLineSeries(name: "右眼", color: LabPalette.rightEye, points: rVis),
                ],
                eventMarkersSec: markers
            )
        }
    }

    private var videoContent: some View {
        let activeURL = (videoMode == 0 ? store.annotatedVideoURL : store.originalVideoURL)
            ?? store.annotatedVideoURL ?? store.originalVideoURL
        let isQuad = (activeURL == store.annotatedVideoURL)

        return VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                pillButton("四联科研拼接 (16:9)", active: videoMode == 0) { videoMode = 0 }
                pillButton("原始高清视频 (9:16)", active: videoMode == 1) { videoMode = 1 }
            }

            if store.renderingVideo {
                VStack(spacing: 10) {
                    ProgressView(value: store.videoRenderProgress).tint(LabPalette.accent)
                    Text("正在合成 1280×720 四联科研对比视频（\(Int(store.videoRenderProgress * 100))%）…")
                        .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                }
                .labCard()
            } else if let url = activeURL {
                LabZoomableVideoPlayer(url: url, aspectRatio: isQuad ? (16.0 / 9.0) : (9.0 / 16.0))
                    .id(url)
                    .labCard()

                HStack(spacing: 10) {
                    Button {
                        store.saveVideoToPhotos(url)
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "photo.on.rectangle.angled")
                            Text("保存到相册").font(LabFont.caption)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(LabPalette.accent)
                        .foregroundColor(LabPalette.onAccent)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                    }
                    Button {
                        shareItem = url
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "square.and.arrow.up")
                            Text("分享 MP4").font(LabFont.caption)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(LabPalette.surfaceElevated)
                        .foregroundColor(LabPalette.inkPrimary)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(LabPalette.hairline, lineWidth: 1))
                    }
                }
                if let banner = store.photoSaveBanner {
                    Text(banner).font(LabFont.caption).foregroundColor(LabPalette.verified)
                }
            } else {
                VStack(alignment: .leading, spacing: 6) {
                    Text("本次记录暂无可回放的视频文件").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                    Text("请在控制台开启「录制叠加诊断视频」开关后再开始采集。").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                }
                .labCard()
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("四联科研拼接视频图例").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                auditRow("中上 / 中下两排", "原始纯净眼区放大 vs 同帧映光叠加对照")
                auditRow("左右格顺序", "与主画面左右完全一致（不交叉错位）")
                if fullScreen {
                    auditRow("十字 / 白小圈", "虹膜中心 / 单帧亮点候选")
                } else {
                    auditRow("绿十字 / 白小圈 / 琥珀虚圈", "实测映光 / 单帧候选池 / 灭灯预测")
                }
                auditRow("交互操作", "双指 1–6× 缩放 · 拖动 · 双击 · ±1帧单步")
            }
            .labCard()
        }
    }

    private var framesContent: some View {
        VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 8) {
                Text("导出科研文件与视频").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                VStack(spacing: 8) {
                    ForEach(LabExportFormat.allCases) { fmt in
                        if let url = store.exportURL(for: report, format: fmt) {
                            Button {
                                shareItem = url
                            } label: {
                                HStack {
                                    Text(fmt.label).font(LabFont.caption).foregroundColor(LabPalette.inkPrimary)
                                    Spacer()
                                    Image(systemName: "square.and.arrow.up").foregroundColor(LabPalette.accent)
                                }
                                .padding(10).frame(minHeight: 44)
                                .background(LabPalette.surfaceElevated)
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                .overlay(RoundedRectangle(cornerRadius: 8).stroke(LabPalette.hairline, lineWidth: 1))
                            }
                        }
                    }
                }
            }
            .labCard()

            ForEach(Array(report.frames.prefix(150)), id: \.index) { f in
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("#\(f.index) · \(String(format: "%.2fs", f.elapsedSec)) · \(f.stage.title)")
                            .font(LabFont.microMono).foregroundColor(LabPalette.inkPrimary)
                        Spacer()
                        if fullScreen {
                            Text(f.rejectionReason ?? (f.valid ? "有效帧" : "已排除"))
                                .font(LabFont.microMono).foregroundColor(f.valid ? LabPalette.verified : LabPalette.caution)
                        } else {
                            let dispHde = f.hde3dPrism ?? f.hdePrism
                            Text(dispHde.map { String(format: "水平 %+.1fΔ", $0.doubleValue) } ?? (f.rejectionReason ?? f.leftEmissionPhase.label))
                                .font(LabFont.microMono).foregroundColor(dispHde != nil ? LabPalette.accent : LabPalette.inkSecondary)
                        }
                    }
                    if fullScreen {
                        let lock = f.exposureLocked.map { $0.boolValue ? "已锁曝" : "未锁曝" } ?? "锁曝状态未知"
                        Text(String(format: "%.1f cm", f.distanceCm) + " · " + lock)
                            .font(LabFont.microMono).foregroundColor(LabPalette.inkSecondary)
                    } else {
                        Text("d=\(String(format: "%.1f", f.distanceCm))cm · L:\(f.leftGlintSource.label) R:\(f.rightGlintSource.label) · 候选:\(f.leftCandidateCount)/\(f.rightCandidateCount)")
                            .font(LabFont.microMono).foregroundColor(LabPalette.inkTertiary)
                    }
                }
                .padding(10)
                .background(LabPalette.surface)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(f.valid ? LabPalette.hairline : LabPalette.danger.opacity(0.45), lineWidth: 1))
            }
        }
    }
}

struct LabHistoryView: View {
    @EnvironmentObject var store: StrabismusLabStore

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button(action: store.backToConsole) {
                    Image(systemName: "chevron.left").foregroundColor(LabPalette.inkPrimary).frame(width: 44, height: 44)
                }
                Text("科研实验记录 (\(store.history.count))").font(LabFont.title).foregroundColor(LabPalette.inkPrimary)
                Spacer()
            }
            .padding(.horizontal, 12)
            Divider().background(LabPalette.hairline)

            if store.history.isEmpty {
                Spacer()
                Text("暂无科研采集记录").font(LabFont.body).foregroundColor(LabPalette.inkTertiary)
                Spacer()
            } else {
                List {
                    ForEach(store.history) { item in
                        Button {
                            store.openReport(item.report)
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                HStack {
                                    Text(item.report.config.subjectId).font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                                    if item.hasAnnotatedVideo {
                                        Text("MP4").font(LabFont.microMono).foregroundColor(LabPalette.verified)
                                            .padding(.horizontal, 6).padding(.vertical, 2)
                                            .background(LabPalette.verified.opacity(0.15))
                                            .clipShape(Capsule())
                                    }
                                    Spacer()
                                    Text(item.report.captureLabel).font(LabFont.microMono).foregroundColor(captureColor(item.report))
                                }
                                let mode = item.report.config.stimulusLayout == .fullScreenCoded
                                    ? "全屏编码 · " + item.report.config.glassesState
                                    : "\(item.report.config.codingScheme.label) · \(Int(item.report.config.searchRadiusFraction * 100))%R"
                                Text("\(mode) · \(item.report.validFrames)/\(item.report.totalFrames) 帧")
                                    .font(LabFont.microMono).foregroundColor(LabPalette.inkSecondary)
                            }
                            .padding(.vertical, 4)
                        }
                        .listRowBackground(LabPalette.surface)
                    }
                    .onDelete { offsets in
                        for i in offsets { store.deleteSession(store.history[i].id) }
                    }
                }
                .scrollContentBackground(.hidden)
            }
        }
        .background(LabPalette.canvas.ignoresSafeArea())
    }
}

struct LabFeedbackControlBar: View {
    @ObservedObject var feedback: StrabismusLabFeedback

    var body: some View {
        HStack(spacing: 12) {
            Toggle(isOn: $feedback.voiceEnabled) {
                HStack(spacing: 5) {
                    Image(systemName: feedback.voiceEnabled ? "speaker.wave.2.fill" : "speaker.slash")
                        .foregroundColor(feedback.voiceEnabled ? LabPalette.accent : LabPalette.inkTertiary)
                    Text("语音提示").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                }
            }
            .tint(LabPalette.accent)

            Toggle(isOn: $feedback.soundHapticsEnabled) {
                HStack(spacing: 5) {
                    Image(systemName: feedback.soundHapticsEnabled ? "waveform.circle.fill" : "waveform.circle")
                        .foregroundColor(feedback.soundHapticsEnabled ? LabPalette.verified : LabPalette.inkTertiary)
                    Text("音效震动").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                }
            }
            .tint(LabPalette.verified)
        }
        .onChange(of: feedback.voiceEnabled) { _ in feedback.toggle() }
        .onChange(of: feedback.soundHapticsEnabled) { on in if on { feedback.play(.tick) } }
    }
}

struct LabShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }
    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

// MARK: - Helpers

private struct LabFixedSummary: View {
    let review: LabFixedReview

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(review.plan.title + " · 8 秒").font(LabFont.section)
            auditRow("显示码元", "\(review.shownChips) / 64")
            auditRow("亮码分布", review.displayLabel)
            auditRow("前 2 秒", review.prefixLabel)
            Divider().background(LabPalette.hairline)
            Text(review.mainLabel).font(LabFont.section)
                .foregroundColor(review.usable && review.eight.warnings.isEmpty ? LabPalette.verified : LabPalette.caution)
            auditRow("映光", review.lampLabel)
            if review.plan.dual {
                Text("整段上下灯纵向位移 · 实测 / 预期").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                auditRow("左眼", review.leftMotion)
                auditRow("右眼", review.rightMotion)
            }
            auditRow("虹膜", review.irisLabel)
            if !review.warningLabel.isEmpty {
                Text(review.warningLabel).font(LabFont.caption).foregroundColor(LabPalette.caution)
            }
            auditRow("前后 4 秒最大差", review.eight.gapLabel)
            Divider().background(LabPalette.hairline)
            Text("提前结束试算").font(LabFont.section)
            auditRow("前后 3 秒最大差", review.six.gapLabel)
            auditRow("前 6 秒", review.six.statusLabel)
            Text(review.shadowLabel).font(LabFont.metricMono)
                .foregroundColor(review.suggestStopAtSix && !review.shadowAgrees ? LabPalette.caution : LabPalette.accent)
            Text("实际保留 8 秒。试算只使用前 6 秒，不改变本次结果。")
                .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
        }.labCard()
    }
}

private extension View {
    func labCard() -> some View {
        self
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(LabPalette.surface)
            .clipShape(RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(LabPalette.hairline, lineWidth: 1))
    }
}

private func hudPill(_ text: String, _ color: Color) -> some View {
    Text(text)
        .font(LabFont.microMono)
        .foregroundColor(color)
        .padding(.horizontal, 10).padding(.vertical, 4)
        .background(LabPalette.canvas.opacity(0.8))
        .clipShape(Capsule())
        .overlay(Capsule().stroke(color.opacity(0.5), lineWidth: 1))
}

private func miniMetric(_ label: String, _ value: String) -> some View {
    VStack(alignment: .leading, spacing: 2) {
        Text(label).font(LabFont.microMono).foregroundColor(LabPalette.inkTertiary)
        Text(value).font(LabFont.metricMono).foregroundColor(LabPalette.inkPrimary)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .padding(8)
    .background(LabPalette.surfaceElevated)
    .clipShape(RoundedRectangle(cornerRadius: 10))
    .overlay(RoundedRectangle(cornerRadius: 10).stroke(LabPalette.hairline, lineWidth: 1))
}

private func metricBox(_ title: String, _ primary: String, _ sub: String, _ tint: Color) -> some View {
    VStack(alignment: .leading, spacing: 4) {
        Text(title).font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
        Text(primary).font(LabFont.metricHero).foregroundColor(tint)
        Text(sub).font(LabFont.microMono).foregroundColor(LabPalette.inkSecondary)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .padding(12)
    .background(LabPalette.surface)
    .clipShape(RoundedRectangle(cornerRadius: 14))
    .overlay(RoundedRectangle(cornerRadius: 14).stroke(LabPalette.hairline, lineWidth: 1))
}

private func pillButton(_ label: String, active: Bool, action: @escaping () -> Void) -> some View {
    Button(action: action) {
        Text(label)
            .font(LabFont.caption)
            .foregroundColor(active ? LabPalette.accent : LabPalette.inkSecondary)
            .padding(.horizontal, 12).padding(.vertical, 7)
            .background(active ? LabPalette.accentSoft : LabPalette.surfaceElevated)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(active ? LabPalette.accent : LabPalette.hairline, lineWidth: 1))
    }
}

private func auditRow(_ label: String, _ value: String) -> some View {
    HStack {
        Text(label).font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
        Spacer()
        Text(value).font(LabFont.microMono).foregroundColor(LabPalette.inkPrimary)
    }
}

private func captureColor(_ report: LabSessionReport) -> Color {
    if report.fixedReview?.eight.warnings.isEmpty == false { return LabPalette.caution }
    if report.guidedReport { return report.captureComplete ? LabPalette.verified : LabPalette.caution }
    let grade = report.riskGrade
    switch grade {
    case .normal: return LabPalette.verified
    case .suspect: return LabPalette.caution
    case .highRisk: return LabPalette.danger
    default: return LabPalette.inkSecondary
    }
}

func copyConfig(
    _ base: LabProtocolConfig,
    subjectId: String? = nil,
    glassesState: String? = nil,
    lightingCondition: String? = nil,
    clinicalNote: String? = nil,
    codingScheme: LabCodingScheme? = nil,
    searchRadiusFraction: Float? = nil,
    chipDurationMs: Int64? = nil,
    stimulusDiameterMm: Double? = nil,
    fixationDotDiameterMm: Double? = nil,
    includeNear: Bool? = nil,
    includeFar: Bool? = nil,
    includeCover: Bool? = nil,
    includePursuit: Bool? = nil,
    lightOffsetXMm: Double? = nil,
    lightOffsetYMm: Double? = nil,
    targetDistanceCm: Float? = nil,
    distanceToleranceCm: Float? = nil,
    autoStartWhenReady: Bool? = nil,
    reactionBufferMs: Int64? = nil,
    stimulusLayout: LabStimulusLayout? = nil
) -> LabProtocolConfig {
    LabProtocolConfig(
        subjectId: subjectId ?? base.subjectId,
        glassesState: glassesState ?? base.glassesState,
        lightingCondition: lightingCondition ?? base.lightingCondition,
        clinicalNote: clinicalNote ?? base.clinicalNote,
        codingScheme: codingScheme ?? base.codingScheme,
        searchRadiusFraction: searchRadiusFraction ?? base.searchRadiusFraction,
        chipDurationMs: chipDurationMs ?? base.chipDurationMs,
        stimulusDiameterMm: stimulusDiameterMm ?? base.stimulusDiameterMm,
        fixationDotDiameterMm: fixationDotDiameterMm ?? base.fixationDotDiameterMm,
        nearDurationSec: base.nearDurationSec,
        farDurationSec: base.farDurationSec,
        pursuitDurationSec: base.pursuitDurationSec,
        includeNear: includeNear ?? base.includeNear,
        includeFar: includeFar ?? base.includeFar,
        includeCover: includeCover ?? base.includeCover,
        includePursuit: includePursuit ?? base.includePursuit,
        lightOffsetXMm: lightOffsetXMm ?? base.lightOffsetXMm,
        lightOffsetYMm: lightOffsetYMm ?? base.lightOffsetYMm,
        targetDistanceCm: targetDistanceCm ?? base.targetDistanceCm,
        distanceToleranceCm: distanceToleranceCm ?? base.distanceToleranceCm,
        autoStartWhenReady: autoStartWhenReady ?? base.autoStartWhenReady,
        reactionBufferMs: reactionBufferMs ?? base.reactionBufferMs,
        stimulusLayout: stimulusLayout ?? base.stimulusLayout
    )
}
