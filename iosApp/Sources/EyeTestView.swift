import SwiftUI
import UIKit
import EyeScreening

struct EyeTestView: View {
    @StateObject private var runtime: EyeRuntime
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var pixelsPerMm: Float = EyeTestView.resolvedPixelsPerMm()
    @State private var brightness: CGFloat?
    @State private var previousIdleDisabled = false
    @State private var settingsOpen = false
    @State private var helpOpen = false
    @State private var diagnosticsOpen = false
    @State private var suspended = false
    @State private var confirmingExit = false
    @State private var calibratingDistance = false
    @State private var darkControlsHeight: CGFloat = 230
    init(kind: String) { _runtime = StateObject(wrappedValue: EyeRuntime(kind: kind)) }
#if SCREENSHOT_CAPTURE
    private var captureOnly = false
    /// 只在专用截图构建中注入呈现快照，不启动相机、计时或记录保存。
    init(captureKind: String, snapshot: [String: Any], calibrated: Bool = true, exitDialog: Bool = false) {
        let value = EyeRuntime(kind: captureKind)
        value.controller.selectTest(name: captureKind)
        value.state = snapshot
        _runtime = StateObject(wrappedValue: value)
        _pixelsPerMm = State(initialValue: calibrated ? 18 : 0)
        _confirmingExit = State(initialValue: exitDialog)
        captureOnly = true
    }
#endif

    var body: some View {
        Group {
        if isReflectionTask { darkGazeSession } else {
        VStack(spacing: 0) {
            TestTopBar(title: runtime.string("title").isEmpty ? "眼健康自测" : runtime.string("title"),
                onBack: { if needsExitConfirm { confirmingExit = true } else { runtime.close(); dismiss() } },
                onSettings: { settingsOpen = true },
                onHelp: isProfile || ["Result", "RESULT"].contains(phase) ? nil : { runtime.setHelpPresented(true); helpOpen = true })
                .padding(.horizontal, 4)
            if let progress = runtime.state["overallProgress"] as? NSNumber, displayReady {
                TestProgressBar(fraction: progress.doubleValue, text: runtime.string("remainingText"))
                    .padding(.horizontal, 16).padding(.bottom, 8)
                    .transition(.opacity)
            }
            if showsDistance && !distanceAtBottom {
                TestDistanceBanner(runtime: runtime).padding(.horizontal, 16).padding(.top, 4)
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
            GeometryReader { viewport in
                if let step = preparationStep {
                    TestStepLayout(cameraSetup: step == .setup) {
                        stepContent(step, viewport: viewport.size)
                        if let issue = runtime.error ?? runtime.cameraNote, !issue.isEmpty {
                            TestNotice(text: issue)
                        } else if step == .push, let notice = runtime.pushRetryNotice {
                            TestNotice(text: notice)
                        } else if step != .openCue && step != .calibration && warningText != ScreeningInstructions.shared.pushReady &&
                                    warningText != runtime.string("presbyopiaCoverHint") {
                            TestNotice(text: warningText)
                        }
                    } actions: {
                        stepActions(step)
                    }
                    .id(step)
                } else if isRunning {
                    // 进行中的任务：放得下时舞台伸展占满剩余高度，避免卡片上下大片留白；放不下时滚动。
                    ViewThatFits(in: .vertical) {
                        pageContent.environment(\.stageFill, true).padding()
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        ScrollView {
                            pageContent.padding().frame(maxWidth: .infinity, minHeight: viewport.size.height)
                        }
                    }
                } else {
                    ScrollView {
                        pageContent.padding().frame(maxWidth: .infinity, minHeight: viewport.size.height, alignment: .top)
                    }
                }
            }
            // 视标类任务（近视力、移近法、多距离视力、翻转拍）：提示浮在上方淡入，不把视标卡片往下挤（与安卓 TestNoticeOverlay 一致）
            .overlay(alignment: .top) {
                if isOpticTask { TestNotice(text: noticeText, floating: true).padding(.horizontal).padding(.top, 8) }
            }
            .animation(.easeInOut(duration: 0.28), value: isOpticTask ? noticeText : "")
            // 斜视：距离条放到底部，注视目标紧贴顶栏下方（与安卓一致）
            if showsDistance && distanceAtBottom {
                TestDistanceBanner(runtime: runtime).padding(.horizontal, 16).padding(.bottom, 8)
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
            }
        }
        }
        }.foregroundStyle(EyeStyle.text).tint(EyeStyle.primary)
            .overlay {
                if confirmingExit {
                    TestExitConfirm(diagnosticSaved: runtime.kind == "STRABISMUS", stay: { confirmingExit = false }, exit: { confirmingExit = false; runtime.close(); dismiss() })
                }
            }
            // 暂停时遮住正式测量，恢复后保留进度。
            .overlay {
                if runtime.bool("paused") {
                    DryEyePauseView(runtime: runtime, reason: runtime.string("pauseReason"), ready: runtime.bool("gateReady"),
                                    resume: { runtime.act("resume") }, stop: { runtime.act("restart") })
                } else if runtime.bool("pausedForBackground") {
                    DryEyePauseView(runtime: runtime, reason: "", ready: true,
                                    resume: { runtime.act("resumeBackground") }, stop: { runtime.act("restart") })
                }
            }
            // 全屏呈现：背景铺满到灵动岛与底部，内容留在安全区内。
            .background(EyeStyle.background.ignoresSafeArea())
            // 系统设置以完整页面盖在测试上（不用底部弹窗），右上角「完成」回到测试
            .fullScreenCover(isPresented: $settingsOpen) {
                NavigationStack {
                    SystemSettingsPage(voice: runtime.voice, feedback: runtime.feedback, inTest: true,
                        testVoiceAnswers: runtime.kind == "PRESBYOPIA" ? $runtime.voiceAnswersForThisTest : nil,
                        showGestureAnswers: ["DRY_EYE", "PRESBYOPIA"].contains(runtime.kind))
                }.tint(EyeStyle.primary)
            }
            .sheet(isPresented: $diagnosticsOpen) { StrabismusDiagnosticLibrary() }
            .sheet(isPresented: $helpOpen, onDismiss: { runtime.setHelpPresented(false) }) {
                TestHelpView(motion: .forHelp(runtime.string("helpMotion")), title: runtime.string("helpTitle"), cue: runtime.string("helpCue")) {
                    helpOpen = false; runtime.setHelpPresented(false)
                }
            }
            .onChange(of: settingsOpen) { runtime.setSettingsPresented($0) }
            .onChange(of: confirmingExit) { runtime.setExitConfirmationPresented($0) }
            .onAppear {
#if SCREENSHOT_CAPTURE
                guard !captureOnly else { return }
#endif
                brightness = UIScreen.main.brightness; UIScreen.main.brightness = 1
                previousIdleDisabled = UIApplication.shared.isIdleTimerDisabled
                UIApplication.shared.isIdleTimerDisabled = true
                if displayReady { runtime.prepare(pixelsPerMm: pixelsPerMm > 0 ? pixelsPerMm : Self.nominalPixelsPerMm) }
            }
            .onDisappear {
#if SCREENSHOT_CAPTURE
                guard !captureOnly else { return }
#endif
                runtime.close(); UIApplication.shared.isIdleTimerDisabled = previousIdleDisabled
                if let value = brightness { UIScreen.main.brightness = value }
            }
            .onChange(of: calibratingDistance) { runtime.setDistanceCalibration($0) }
            .onChange(of: phase) { _ in
                calibratingDistance = false
                UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder),to: nil,from: nil,for: nil)
            }
            .onChange(of: scenePhase) { phase in
#if SCREENSHOT_CAPTURE
                guard !captureOnly else { return }
#endif
                // 只在真正进入后台时中断；权限弹窗、控制中心等短暂失焦（inactive）不打断测试。
                if phase == .background {
                    if !suspended { suspended = true; runtime.interrupt() }
                    if let value = brightness { UIScreen.main.brightness = value }
                } else if phase == .active {
                    UIScreen.main.brightness = 1
                    if suspended { suspended = false; runtime.resume() }
                }
            }
    }
    private var darkStageCaption: String {
        if runtime.bool("stabilityInterrupted") { return "本段已中断" }
        if phase == "COVER" {
            return runtime.bool("coverHolding") ? "保持：\(runtime.string("coverCurrent"))，看着上方小星光" : runtime.string("coverPrompt")
        }
        if phase == "FAR_FIXATION" {
            return runtime.bool("farWaiting") ? "越过手机看 6 米外目标，准备好后开始" : "越过手机看 6 米外 · \(Int(runtime.number("secondsLeft"))) 秒"
        }
        return "盯住中央星光小萤火虫 · \(Int(runtime.number("secondsLeft"))) 秒"
    }
    private var darkGazeSession: some View {
        ZStack(alignment: .bottom) {
            EyeStyle.reflectionBackground.ignoresSafeArea()
            GazeTargetView(runtime: runtime, pixelsPerMm: pixelsPerMm)
                .padding(.bottom, darkControlsHeight)
            VStack(alignment: .leading, spacing: 8) {
                Text(darkStageCaption)
                    .font(EyeStyle.subtitle).foregroundStyle(EyeStyle.reflectionTarget)
                if phase == "COVER", runtime.bool("coverHolding"), runtime.number("coverHoldMs") > 0 {
                    HoldProgress(key: Int(runtime.number("coverDone")), holdMs: runtime.number("coverHoldMs"),
                                 remainingMs: runtime.number("coverRemainingMs"), label: "保持当前动作", dark: true)
                }
                if runtime.bool("stabilityInterrupted") {
                    Text(runtime.string("stabilityReason")).font(EyeStyle.body).foregroundStyle(EyeStyle.testTooClose)
                    Button(runtime.bool("stabilityReady") ? "已稳定，重新开始本段" : "请回到原位并保持稳定") { runtime.act("restartStableStage") }
                        .buttonStyle(EyeButtonStyle()).disabled(!runtime.bool("stabilityReady"))
                    Button("重新开始整个测试") { runtime.act("restart") }.buttonStyle(EyeButtonStyle(role: .secondary))
                } else if runtime.bool("farWaiting") {
                    distanceButton("已在看远处，开始（8 秒）") { runtime.act("farStart") }
                } else if runtime.bool("coverRetryAvailable") {
                    Button("已做好动作，继续") { runtime.act("cover") }.buttonStyle(EyeButtonStyle())
                    Button("重新识别本段") { runtime.act("retryCover") }.buttonStyle(EyeButtonStyle(role: .secondary))
                }
                if phase == "COVER", !runtime.bool("coverHolding"), !runtime.string("warning").isEmpty {
                    Text(runtime.string("warning")).font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.reflectionTarget)
                }
                TestDistanceBanner(runtime: runtime)
                HStack {
                    Button("退出") { confirmingExit = true }
                    Spacer()
                    Button("说明") { runtime.setHelpPresented(true); helpOpen = true }
                    Spacer()
                    Button("设置") { settingsOpen = true }
                }.font(EyeStyle.body).padding(.vertical, 8)
            }.padding(16).background(GeometryReader { geometry in Color.clear.preference(key: DarkControlsHeight.self,value: geometry.size.height) })
        }.onPreferenceChange(DarkControlsHeight.self) { darkControlsHeight = $0 }
    }
    @State private var practice: OfflineSession?
    private var pageContent: some View {
        VStack(spacing: EyeStyle.spacing) {
            // 注视类任务的提示位放在舞台下方：舞台紧贴顶部，提示出现与否不挪动目标
            if !isGazeTask && !isOpticTask { TestNotice(text: noticeText) }
            if isProfile {
                if runtime.kind == "STRABISMUS" { Text("视频只存本机，可在测试记录回看、导出。").font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary) }
                SubjectPickerView(runtime: runtime)
            }
            else if runtime.kind == "COLOR_VISION" { ColorVisionContent(runtime: runtime) }
            else if isRunning { VStack(spacing: EyeStyle.spacing) { testContent }.modifier(TestStagePanel(expanded: phase == "PURSUIT")) }
            else { testContent }
            if isGazeTask { TestNoticeSlot(text: noticeText) }
        }.fullScreenCover(item: $practice) { OfflineSessionCover(session: $0) }
        .animation(.easeInOut(duration: 0.28), value: isOpticTask ? "" : noticeText)
    }
    private var noticeText: String {
        return runtime.error ?? runtime.cameraNote ?? warningText
    }
    /// 视标类任务：提示浮层显示，不占布局
    private var isOpticTask: Bool {
        pixelsPerMm > 0 && preparationStep == nil && ["NEAR_VISION","PUSH_UP","DISTANCE_CURVE","FLIPPER"].contains(phase)
    }
    private var phase: String { runtime.string("phase") }
    /// 直接采用本机屏幕像素密度，不再要求用户使用尺子测量 5 cm 线段。
    private var displayReady: Bool { true }
    /// 本机名义像素密度（3x 屏约 460 ppi / 2x 屏约 326 ppi）。
    private static let nominalPixelsPerMm: Float = Float(UIScreen.main.scale) * 163 / 25.4
    private static func resolvedPixelsPerMm() -> Float {
        let saved = UserDefaults.standard.float(forKey: "eye.pixelsPerMm")
        return saved > 0 ? saved : nominalPixelsPerMm
    }
    private var warningText: String {
        let text = runtime.string("warning")
        if text == "慢慢移近" || text.hasPrefix("保持遮住") { return "" }
        if runtime.number("targetDistanceCm") > 0 && (text.hasPrefix("太近") || text.hasPrefix("太远") || text == "请正对屏幕") { return "" }
        return text
    }
    private var isProfile: Bool { phase == "Profile" || phase == "PROFILE" }
    /// 注视类任务：提示位固定高度，画布位置不随提示变化
    private var isGazeTask: Bool {
        pixelsPerMm > 0 && !runtime.bool("guidePending") && ["FIXATION","FAR_FIXATION","COVER","PURSUIT"].contains(phase)
    }
    /// 映光采集使用黑底白色光源；眼动跟随使用黑底主题橙色圆点。
    private var isReflectionTask: Bool {
        pixelsPerMm > 0 && !runtime.bool("guidePending") && ["FIXATION","FAR_FIXATION","COVER"].contains(phase)
    }
    private var showsDistance: Bool {
        pixelsPerMm > 0 && runtime.number("targetDistanceCm") > 0 &&
            (preparationStep == nil || preparationStep == .formal || preparationStep == .countdown)
    }
    private var distanceAtBottom: Bool { runtime.kind == "STRABISMUS" }
    /// 测试进行中（选人页、准备页、结果页以外）点返回先确认；规则与安卓各测试页一致。
    private var needsExitConfirm: Bool {
        !phase.isEmpty && !["Profile", "PROFILE", "Setup", "ENVIRONMENT", "Result", "RESULT"].contains(phase)
    }
    private var isRunning: Bool {
        pixelsPerMm > 0 && !runtime.bool("guidePending") && ["Practice","Natural","Open",
            "NEAR_VISION","PUSH_UP","DISTANCE_CURVE","FLIPPER","FIXATION","FAR_FIXATION","COVER","PURSUIT"].contains(phase)
    }
    /// 准备和转场各占一整页，正式视标、相机和计时仍由原引擎控制。
    private enum PreparationStep: Hashable {
        case setup, colorSetup, calibration, practice, formal, openCue, glasses, guide, near, retry, push, resolution, countdown, rest
    }
    private var preparationStep: PreparationStep? {
        if runtime.kind == "COLOR_VISION" { return phase == "Setup" ? .colorSetup : nil }
        guard displayReady, !isProfile, !["Result", "RESULT"].contains(phase) else { return nil }
        switch phase {
        case "Setup", "ENVIRONMENT": return calibratingDistance ? .calibration : .setup
        case "PracticeGuide": return .practice
        case "FormalGuide": return .formal
        case "OpenCue": return .openCue
        case "Countdown": return .countdown
        case "Rest": return .rest
        default: break
        }
        if runtime.bool("guidePending") { return runtime.bool("glassesCheck") ? .glasses : .guide }
        if runtime.bool("resolutionAdvancePending") { return .resolution }
        if phase == "NEAR_VISION" {
            if runtime.bool("nearAwaitingEyeReady") || !runtime.bool("presbyopiaCoverReady") { return .near }
            if runtime.bool("nearRetryRequired") { return .retry }
        }
        if phase == "PUSH_UP" && runtime.string("pushStage") == "READY" { return .push }
        return nil
    }

    @ViewBuilder private var currentDistance: some View {
        let cm = runtime.number("distanceCm")
        if cm.isFinite && cm > 0 {
            // 未达起始距离时不四舍五入为 40cm，避免读数与按钮状态矛盾。
            let tooClose = preparationStep == .push && cm < 40
            Text(tooClose ? "\(Int(cm))cm，拿远一点" : "当前 \(Int(cm.rounded()))cm")
                .font(EyeStyle.body).monospacedDigit()
                .foregroundStyle(tooClose ? EyeStyle.warning : EyeStyle.secondary)
        }
    }

    @ViewBuilder private func stepContent(_ step: PreparationStep, viewport: CGSize) -> some View {
        switch step {
        case .setup:
            if runtime.kind == "DRY_EYE" || runtime.kind == "PRESBYOPIA" {
                // 顶栏以下优先保留完整取景和底部操作，短屏将小芽与水滴移到文字两侧。
                let cameraWidth = min(HeadAndShoulders.maxWidth, viewport.width - EyeSpacing.gutter * 2)
                let remaining = viewport.height - cameraWidth / HeadAndShoulders.previewAspect
                SproutSetupCardView(
                    compact: remaining < 390,
                    title: runtime.kind == "DRY_EYE" ? "戴眼镜" : "近视力浇水挑战",
                    distanceCm: runtime.number("distanceCm"),
                    targetCm: runtime.number("targetDistanceCm"),
                    toleranceCm: runtime.number("distanceToleranceCm"),
                    faceDetected: runtime.bool("faceDetected")
                )
            } else {
                let cameraWidth = min(HeadAndShoulders.maxWidth, viewport.width - EyeSpacing.gutter * 2)
                let outline = HeadAndShoulders(targetCm: CGFloat(runtime.number("targetDistanceCm")))
                FireflySetupCardView(
                    compact: viewport.height - cameraWidth / outline.aspect < 470,
                    title: "星光小萤火虫",
                    subtitle: "看近、看远、遮眼，约 30 秒",
                    distanceCm: runtime.number("distanceCm"),
                    targetCm: runtime.number("targetDistanceCm"),
                    toleranceCm: runtime.number("distanceToleranceCm"),
                    faceDetected: runtime.bool("faceDetected"),
                    distanceReady: runtime.bool("alignmentDistanceReady")
                )
            }
            HeadAlignmentGuideView(runtime: runtime, setup: true)
        case .colorSetup:
            TestStepCue(symbol: "sun.max", text: "在明亮处测试")
            Text("关闭护眼和夜间模式，保持40cm").font(EyeStyle.body)
                .foregroundStyle(EyeStyle.secondary).multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        case .calibration:
            Text("用尺确认眼睛距手机\(Int(runtime.calibrationDistanceCm))cm").font(EyeStyle.title).multilineTextAlignment(.center)
            HeadAlignmentGuideView(runtime: runtime, setup: true)
            currentDistance
        case .practice:
            TestGuideView(motion: .acuity, title: "热身浇水练习 · 约 \(ScreeningInstructions.shared.practiceDuration)",
                          cue: ScreeningInstructions.shared.practiceCue)
        case .formal:
            let seconds = max(1, Int(runtime.number("naturalSeconds")))
            let title = runtime.bool("afterRest") ? "准备复测" : "浇水挑战"
            TestGuideView(motion: .blink, title: title, cue: ScreeningInstructions.shared.formalCue(naturalSeconds: Int32(seconds)))
        case .openCue:
            TestStepCue(symbol: "eye", text: ScreeningInstructions.shared.openTransition)
        case .glasses:
            SproutGlassesMascotCardView()
            Text(runtime.string("guideText")).font(EyeStyle.title).multilineTextAlignment(.center)
        case .guide:
            TestGuideView(motion: .forStep(phase, selfCover: runtime.state["coverSelf"] as? Bool ?? false),
                          title: runtime.string("stepTitle"),
                          cue: runtime.string("guideText").isEmpty ? runtime.string("instruction") : runtime.string("guideText"))
        case .near, .retry, .push:
            Text(runtime.string("presbyopiaCoverHint")).font(EyeStyle.title)
                .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            let limit: Double = step == .push ? 25 : 20
            HeadAlignmentGuideView(runtime: runtime, yawLimit: limit, pitchLimit: limit)
            currentDistance
        case .resolution:
            TestStepCue(symbol: "iphone", text: runtime.string("resolutionLimitMessage"))
        case .countdown:
            CountdownRing(seconds: Int(runtime.number("secondsLeft")))
                .padding(.top, EyeSpacing.xxl)
        case .rest:
            let tip = runtime.string("restTip")
            Text("闭眼休息").font(EyeStyle.title)
            TimerRing(progress: 1 - runtime.number("progress")) {
                Text("\(Int(runtime.number("secondsLeft")))").font(EyeStyle.display)
                    .monospacedDigit().foregroundStyle(EyeStyle.readableText(EyeStyle.primary))
            }.frame(width: 184, height: 184).animation(.linear(duration: 0.25), value: runtime.number("progress"))
            Text(tip.isEmpty ? "轻轻闭眼，倒计时结束再睁眼" : tip)
                .font(EyeStyle.body).foregroundStyle(EyeStyle.secondary).multilineTextAlignment(.center)
        }
    }

    private func distanceButton(_ title: String, action: @escaping () -> Void) -> some View {
        let cue = runtime.distanceActionCue
        return Button(cue ?? title, action: action)
            .buttonStyle(EyeButtonStyle())
            .disabled(cue != nil)
    }

    @ViewBuilder private func stepActions(_ step: PreparationStep) -> some View {
        switch step {
        case .setup:
            HStack(spacing: EyeSpacing.lg) {
                Button { runtime.act("retryCamera") } label: {
                    Text("重试相机").frame(minHeight: 44).contentShape(Rectangle())
                }
                Button { calibratingDistance = true } label: {
                    Text("测距校准").frame(minHeight: 44).contentShape(Rectangle())
                }
            }.font(EyeStyle.body)
            distanceButton("开始测试") { runtime.act("begin") }
        case .colorSetup:
            Button("先练一张") { EyeHaptics.tap(); runtime.act("colorStart") }.buttonStyle(EyeButtonStyle())
        case .calibration:
            let measured = runtime.number("distanceCm")
            let target = runtime.calibrationDistanceCm
            Button("确认\(Int(target))cm，校准测距") {
                guard target > 0, measured > 10 && measured < 100 else { return }
                runtime.camera.distanceScale *= Float(target / measured)
                runtime.act("distanceCalibrated")
                UserDefaults.standard.set(true, forKey: "eye.distanceCalibrated")
                calibratingDistance = false
            }.buttonStyle(EyeButtonStyle()).disabled(!(target > 0 && measured > 10 && measured < 100))
            Button("取消") { calibratingDistance = false }.buttonStyle(EyeButtonStyle(role: .secondary))
        case .practice:
            Button("准备好了") { runtime.act("practice") }.buttonStyle(EyeButtonStyle())
        case .formal:
            distanceButton("开始浇水挑战") { runtime.act("formal") }
        case .openCue:
            Button("我明白了") { EyeHaptics.tap(); runtime.act("confirmOpenCue") }.buttonStyle(EyeButtonStyle())
        case .glasses:
            Button(runtime.string("glassesButton")) { runtime.act("glassesConfirmed") }.buttonStyle(EyeButtonStyle())
        case .guide:
            distanceButton("准备好了") { runtime.act("guide") }
            if phase == "FLIPPER" {
                Button("跳过，查看结果") { runtime.act("skipFlipper") }.buttonStyle(EyeButtonStyle(role: .secondary))
            }
        case .resolution:
            Button("继续") { runtime.act("advanceAfterDisplayLimit") }.buttonStyle(EyeButtonStyle())
        case .retry:
            Button("重做本题") { runtime.act("retryNearQuestion") }.buttonStyle(EyeButtonStyle())
        case .push:
            let retry = runtime.pushRetryNotice != nil
            Button(retry ? "重测本次" : "开始第 \(Int(runtime.number("pushDone")) + 1) 次") { runtime.act("pushStart") }
                .buttonStyle(EyeButtonStyle())
                .disabled(!runtime.bool("presbyopiaCoverReady") || runtime.number("distanceCm") < 40)
            if retry {
                Button("跳过移近") { runtime.act("skipPushUp") }.buttonStyle(EyeButtonStyle(role: .secondary))
            }
        case .near, .countdown, .rest:
            EmptyView()
        }
    }

    @ViewBuilder private var testContent: some View {
        if phase == "Result" || phase == "RESULT" {
            // 结论、关键指标、判断依据、本次数据与导出：与安卓共用 ResultReport 内容
            ResultReportView(runtime: runtime, onReplay: runtime.kind == "STRABISMUS" ? { diagnosticsOpen = true } : nil)
        } else if phase == "FAR_FIXATION" {
            let meters = Int(runtime.number("farTargetM"))
            let waiting = runtime.bool("farWaiting")
            FarFixationPanel(seconds: Int(runtime.number("secondsLeft")), meters: meters, waiting: waiting)
            StageCaption(text: waiting ? "看远处 · 准备" : "剩余 \(Int(runtime.number("secondsLeft"))) 秒")
            if waiting {
                distanceButton("已在看 \(meters) 米外的目标，开始") { EyeHaptics.tap(); runtime.act("farStart") }
            }
        } else if phase == "FIXATION" || phase == "COVER" || phase == "PURSUIT" {
            GazeTargetView(runtime: runtime, pixelsPerMm: pixelsPerMm)
            StageCaption(text: phase == "COVER" ? "交替遮盖 · \(Int(runtime.number("coverDone")))/4" : "剩余 \(Int(runtime.number("secondsLeft"))) 秒")
            if runtime.bool("stabilityInterrupted") {
                Button(runtime.bool("stabilityReady") ? "已稳定，重新开始本段" : "请回到原位并保持稳定") { runtime.act("restartStableStage") }
                    .buttonStyle(EyeButtonStyle()).disabled(!runtime.bool("stabilityReady"))
                Button("重新开始整个测试") { runtime.act("restart") }.buttonStyle(EyeButtonStyle(role: .secondary))
            }
            if phase == "COVER" { CoverPanel(runtime: runtime) }
        } else if phase == "Natural" || phase == "Open" || phase == "Practice" {
            let blinks = Int(runtime.number(phase == "Open" ? "phase2BlinkCount" : "phase1BlinkCount"))
            let label = phase == "Practice" ? "热身浇水" : phase == "Open" ? "持续睁眼" : "自然眨眼"
            let headline = phase == "Practice" ? "热身练习 · 40cm 看清 E 字" : phase == "Open" ? "稳住睁眼 · 40cm 看清 E 字" : "第一关 | 40cm 看清 E 字"
            HStack {
                Text(label).font(EyeStyle.subtitle).foregroundStyle(phase == "Open" ? EyeStyle.warning : EyeStyle.primary)
                Spacer()
                if phase != "Practice" {
                    Text("已眨眼 \(blinks) 次").font(EyeStyle.caption).foregroundStyle(EyeStyle.secondary)
                }
                Text("剩余 \(Int(runtime.number("secondsLeft"))) 秒").font(EyeStyle.subtitle).monospacedDigit()
            }
            SproutWateringAnswerPadView(
                runtime: runtime,
                stageBadge: runtime.bool("gateReady") ? "40cm 保持稳定" : "40cm 校准中",
                stageHeadline: headline
            )
        } else {
            if phase == "NEAR_VISION" {
                let eye = ["RIGHT": "右眼", "LEFT": "左眼", "BOTH": "双眼"][runtime.string("eye")] ?? ""
                Text("第一关 | 40cm 看清 E 字 · \(eye) (\(Int(runtime.number("visionRound")))/3)").font(EyeStyle.subtitle)
            } else if phase == "DISTANCE_CURVE" {
                Text("多距离浇水 · 双眼 \(Int(runtime.number("targetDistanceCm"))) cm (\(Int(runtime.number("visionRound")))/3)").font(EyeStyle.subtitle)
            } else if phase == "FLIPPER" {
                HStack {
                    Text((runtime.bool("flipperCheck") ? "先确认看得清 · " : "远近浇水 · ") + "\(Int(runtime.number("targetDistanceCm"))) cm")
                    Spacer()
                    if !runtime.bool("flipperCheck") { Text("\(Int(runtime.number("secondsLeft"))) 秒").monospacedDigit() }
                }
            } else if phase == "PUSH_UP" {
                Text("第二关 · 慢慢靠近").font(EyeStyle.subtitle)
            }
            if phase == "PUSH_UP" {
                SproutPushUpStageView(runtime: runtime)
            } else {
                if phase == "DISTANCE_CURVE" {
                    let targetCm = Int(runtime.number("targetDistanceCm"))
                    Text(targetCm >= 60 ? "够不到可跳过这一组" : "移到 \(targetCm) cm，停稳后出题")
                        .font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary).multilineTextAlignment(.center)
                }
                let badge: String = phase == "NEAR_VISION"
                    ? "40cm · 第 \(min(4, Int(runtime.number("visionQuestion"))))/4 题"
                    : phase == "DISTANCE_CURVE"
                        ? "双眼 \(Int(runtime.number("targetDistanceCm")))cm · 第 \(Int(runtime.number("visionQuestion")))/3 题"
                        : "\(Int(runtime.number("targetDistanceCm")))cm 切换"
                let head: String = phase == "NEAR_VISION"
                    ? "看 E 的开口方向"
                    : phase == "DISTANCE_CURVE"
                        ? "双眼观看 · \(Int(runtime.number("targetDistanceCm")))cm 看清 E 字"
                        : (runtime.bool("flipperCheck") ? "先确认 \(Int(runtime.number("targetDistanceCm")))cm 能看清" : "剩余 \(Int(runtime.number("secondsLeft"))) 秒")
                SproutWateringAnswerPadView(runtime: runtime, stageBadge: badge, stageHeadline: head)
                if runtime.bool("canSkipCurve67") {
                    Button("跳过 67 cm，测下一组") { runtime.act("skipCurve67") }
                        .buttonStyle(EyeButtonStyle(role: .secondary))
                }
            }
        }
    }
}

/// 视标单独位于上方白色刺激区；下方十字作答键：「跳过」居中，上下左右四键环绕。
/// 留白环按视标对角线取径，大视标的四角也完整落在环内。
private func ringDiameter(_ edge: CGFloat) -> CGFloat { max(96, edge * 1.42 + 16) }

private struct OptotypeAnswerPad: View {
    @ObservedObject var runtime: EyeRuntime
    var body: some View {
        VStack(spacing: 14) {
            TumblingEView(runtime: runtime)
                .stageHeight(max(152, ringDiameter(CGFloat(runtime.number("optotypePx")) / UIScreen.main.scale) + 24))
                // 视标恒为白底黑字（与安卓一致，深色模式下不变）
                .background(EyeStyle.optotypeSurround, in: RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous))
            StandardCrossAnswerKeysView(runtime: runtime)
        }.disabled(!runtime.bool("trialVisible"))
    }
}

/// 标准版同款十字方向作答键：「跳过」居中，上下左右四键环绕，支持点击与手势确认环（游戏版复用）。
private struct StandardCrossAnswerKeysView: View {
    @ObservedObject var runtime: EyeRuntime
    var body: some View {
        VStack(spacing: AnswerKey.gap) {
            arrow("向上", 3)
            HStack(spacing: AnswerKey.gap) {
                arrow("向左", 2)
                Button { runtime.answer(-1) } label: { Text("跳过") }
                    .buttonStyle(SkipKeyStyle()).accessibilityHint("看不清时跳过本题")
                arrow("向右", 0)
            }
            arrow("向下", 1)
        }.disabled(!runtime.bool("trialVisible"))
    }
    /// 基准箭头朝右，按视标方向编码旋转：0=右 1=下 2=左 3=上；手势命中时同步高亮并显示确认进度环。
    private func arrow(_ label: String, _ direction: Int) -> some View {
        let visible = runtime.bool("trialVisible")
        let matched = visible && (runtime.state["gestureDirection"] as? NSNumber)?.intValue == direction
        let needsRelease = matched && runtime.bool("gestureNeedsRelease")
        let holding = matched && !needsRelease
        let progress = holding ? max(0.08, min(1, runtime.number("gestureProgress"))) : 0
        return Button { runtime.answer(direction) } label: {
            ArrowGlyph().stroke(holding ? EyeStyle.primary : EyeStyle.text,
                style: StrokeStyle(lineWidth: 24 * 0.11, lineCap: .round, lineJoin: .round))
                .frame(width: 24, height: 24).rotationEffect(.degrees(Double(direction) * 90))
        }
        .buttonStyle(DirectionKeyStyle(highlighted: holding))
        .overlay {
            if holding {
                Circle().stroke(EyeStyle.primary.opacity(0.18), lineWidth: 3).padding(1.5).allowsHitTesting(false)
                Circle().trim(from: 0, to: CGFloat(progress))
                    .stroke(EyeStyle.primary, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    .padding(1.5)
                    .animation(.easeOut(duration: 0.1), value: progress)
                    .allowsHitTesting(false)
            } else if needsRelease {
                Circle().stroke(EyeStyle.primary.opacity(0.35), lineWidth: 2).padding(1).allowsHitTesting(false)
            }
        }
        .accessibilityLabel(label)
    }
}

private struct TumblingEView: View {
    @ObservedObject var runtime: EyeRuntime
    var body: some View {
        Canvas { context, size in
            let edge = max(0, CGFloat(runtime.number("optotypePx")) / UIScreen.main.scale)
            let diameter = ringDiameter(edge)
            context.fill(Path(ellipseIn: CGRect(x: (size.width - diameter) / 2, y: (size.height - diameter) / 2,
                width: diameter, height: diameter)), with: .color(EyeStyle.optotypeField))
            guard runtime.bool("trialVisible"), edge > 0 else { return }
            context.translateBy(x: size.width / 2, y: size.height / 2)
            context.rotate(by: .degrees(Double(runtime.number("direction")) * 90))
            let bar = edge / 5
            context.fill(Path(CGRect(x: -edge / 2, y: -edge / 2, width: bar, height: edge)), with: .color(.black))
            for row in [0, 2, 4] { context.fill(Path(CGRect(x: -edge / 2, y: -edge / 2 + CGFloat(row) * bar, width: edge, height: bar)), with: .color(.black)) }
        }
            .overlay {
                let diameter = ringDiameter(CGFloat(runtime.number("optotypePx")) / UIScreen.main.scale)
                Circle().stroke(EyeStyle.primary.opacity(runtime.bool("trialVisible") ? 0.72 : 0.2), lineWidth: 2)
                    .frame(width: diameter, height: diameter).allowsHitTesting(false)
                    .animation(.easeOut(duration: 0.16), value: runtime.bool("trialVisible"))
            }
            .onChange(of: runtime.number("trialId")) { id in
                runtime.schedulePresented(Int32(id))
            }
            .onAppear { runtime.schedulePresented(Int32(runtime.number("trialId"))) }
    }
}

/// 与安卓 CoverContent 一致：当前动作的保持进度条 → 下一步 → 序列进度 → 点按键。
/// 保持期间不播报，保持结束时由震动与音效提示，并只读出下一动作。
private struct CoverPanel: View {
    @ObservedObject var runtime: EyeRuntime
    var body: some View {
        let done = Int(runtime.number("coverDone"))
        let next = runtime.string("coverNext")
        VStack(alignment: .leading, spacing: 10) {
            if runtime.state["coverHolding"] as? Bool == true, done > 0, runtime.number("coverHoldMs") > 0 {
                HoldProgress(key: done, holdMs: runtime.number("coverHoldMs"), remainingMs: runtime.number("coverRemainingMs"), label: "保持：\(runtime.string("coverCurrent"))")
            }
            if runtime.state["coverHolding"] as? Bool != true { Text(next.isEmpty ? "遮盖完成" : "下一步：\(next)").font(EyeStyle.title) }
            CoverSequenceStrip(done: done)
            Text(next.isEmpty ? "遮盖完成" : runtime.state["coverHolding"] as? Bool == true ? "相机已识别，请保持当前动作" : "等待相机识别：\(next)").font(EyeStyle.body).foregroundStyle(EyeStyle.secondary)
            if runtime.state["coverRetryAvailable"] as? Bool == true {
                Button("重新识别本段") { runtime.act("retryCover") }.buttonStyle(EyeButtonStyle(role: .secondary))
            }
        }
    }
}

/// 当前动作需保持的时长（原文 2 秒 / 交替 1 秒）：进度条走满后变为「可以进行下一步」。
private struct HoldProgress: View {
    let key: Int
    let holdMs: Double
    let remainingMs: Double
    let label: String
    var dark: Bool = false
    @State private var progress = 0.0
    @State private var finished = false
    @State private var generation = 0
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(finished ? "可以进行下一步" : label).font(EyeStyle.body)
                .foregroundStyle(dark ? EyeStyle.reflectionTarget : finished ? EyeStyle.testReady : EyeStyle.secondary)
            GeometryReader { geometry in
                ZStack(alignment: .leading) {
                    EyeStyle.chipShape.fill(EyeStyle.surfaceVariant)
                    EyeStyle.chipShape.fill(EyeStyle.primary).frame(width: geometry.size.width * progress)
                }
            }.frame(height: 6)
        }
        .onAppear(perform: restart)
        .onChange(of: key) { _ in restart() }
    }
    private func restart() {
        var snap = Transaction(); snap.disablesAnimations = true
        withTransaction(snap) { progress = min(max(1 - remainingMs / max(holdMs, 1), 0), 1); finished = false }
        generation += 1
        let token = generation
        DispatchQueue.main.async {
            withAnimation(.linear(duration: max(remainingMs, 0) / 1000)) { progress = 1 }
            // 动画数值不会触发文字切换，到点后单独标记完成；期间换到下一动作则作废。
            DispatchQueue.main.asyncAfter(deadline: .now() + max(remainingMs, 0) / 1000) { if token == generation { finished = true } }
        }
    }
}

/// 精简 4 步遮盖序列一览：遮右 1.5s → 移开 1.4s → 遮左 1.5s → 移开 1.4s。
private struct CoverSequenceStrip: View {
    let done: Int
    private let weights: [CGFloat] = [1.5, 1.4, 1.5, 1.4]
    var body: some View {
        GeometryReader { geometry in
            let unit = (geometry.size.width - CGFloat(weights.count - 1) * 4) / weights.reduce(0, +)
            HStack(spacing: 4) {
                ForEach(weights.indices, id: \.self) { index in
                    RoundedRectangle(cornerRadius: 4)
                        .fill(index < done ? EyeStyle.primary : index == done ? EyeStyle.accent : EyeStyle.surfaceVariant)
                        .frame(width: unit * weights[index], height: 8)
                }
            }
        }.frame(height: 8)
    }
}

/// 看远：受试者越过手机看 6 米外的目标，屏幕是给协助者看的。舞台用深色，避免整块亮屏在角膜上映出一大片光，
/// 只留顶部的映光点；大号倒计时，最后 3 秒有节拍音、结束有提示音。与安卓 FarFixationContent 一致。
private struct FarFixationPanel: View {
    let seconds: Int
    let meters: Int
    /// 等协助者确认已经在看远处：此时不计时、不采集
    let waiting: Bool
    var body: some View {
        VStack(spacing: 10) {
            FarStarFireflyBadgeView()
            if waiting {
                Text("看着 \(meters) 米外的目标").font(EyeStyle.title).foregroundStyle(.white).multilineTextAlignment(.center)
                Text("看好以后，点下面的按钮开始计时").font(EyeStyle.bodySecondary).foregroundStyle(.white.opacity(0.72))
                    .multilineTextAlignment(.center)
            } else {
                Text("\(seconds)").font(EyeStyle.headline).monospacedDigit().foregroundStyle(.white)
                Text("眼睛越过手机，看着远处的目标").font(EyeStyle.subtitle).foregroundStyle(.white).multilineTextAlignment(.center)
                Text("本人看远处，头和手机不动").font(EyeStyle.bodySecondary).foregroundStyle(.white.opacity(0.72))
                    .multilineTextAlignment(.center)
            }
        }
        .padding(20).frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(EyeStyle.ink, in: RoundedRectangle(cornerRadius: EyeStyle.radius))
        .stageHeight(240)
    }
}

/// 注视类舞台下方的一行说明（计时、进度）：舞台本身紧贴顶部。与安卓 StageCaption 一致。
private struct StageCaption: View {
    let text: String
    var body: some View {
        Text(text).font(EyeStyle.subtitle).foregroundStyle(EyeStyle.secondary).monospacedDigit().frame(maxWidth: .infinity)
    }
}

/// 测试中点返回：屏幕中间弹出确认框。「继续测试」关闭，「确认退出」才离开。与安卓 TestExitDialog 同一文案。
private struct TestExitConfirm: View {
    var diagnosticSaved = false
    let stay: () -> Void
    let exit: () -> Void
    var body: some View {
        ZStack {
            EyeStyle.ink.opacity(0.55).ignoresSafeArea().contentShape(Rectangle()).onTapGesture { stay() }
            VStack(spacing: 0) {
                VStack(spacing: 12) {
                    Text("确定要退出测试吗？").font(EyeStyle.title).foregroundStyle(EyeStyle.text)
                    Text(diagnosticSaved ? "下次需重测，已录视频可在测试记录回看。" : "退出不保存，下次需重新测试。").font(EyeStyle.body).foregroundStyle(EyeStyle.secondary)
                        .multilineTextAlignment(.center)
                    Button("继续测试") { EyeHaptics.tap(); stay() }.buttonStyle(EyeButtonStyle())
                    Button("确认退出") { EyeHaptics.tap(); exit() }.buttonStyle(EyeButtonStyle(role: .secondary))
                }
                .padding(24).frame(maxWidth: .infinity)
                .background(EyeStyle.panel, in: RoundedRectangle(cornerRadius: EyeStyle.radius, style: .continuous))
            }
            .padding(24)
        }
        .accessibilityAddTraits(.isModal)
    }
}

private struct GazeTargetView: View {
    @ObservedObject var runtime: EyeRuntime
    let pixelsPerMm: Float
    private var reflection: Bool { ["FIXATION","FAR_FIXATION","COVER"].contains(runtime.string("phase")) }
    var body: some View {
        if reflection { canvas } else {
            canvas.stageHeight(EyeStyle.gazeCanvasBaseHeight(UIScreen.main.bounds.height))
                .clipShape(RoundedRectangle(cornerRadius: EyeStyle.radius))
        }
    }
    private var canvas: some View {
        GeometryReader { geometry in
            let size = geometry.size
            let phase = runtime.string("phase")
            let isDualStage = phase == "FIXATION" || phase == "FAR_FIXATION" || phase == "COVER"
            TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: !["PURSUIT","FIXATION","FAR_FIXATION","COVER"].contains(phase) || runtime.bool("stabilityInterrupted"))) { timeline in
                let t = timeline.date.timeIntervalSinceReferenceDate
                let wingPhase = CGFloat((t.truncatingRemainder(dividingBy: 0.52)) / 0.52)
                let symChip = runtime.controller.symmetricChip()
                let symSlot = Int(runtime.controller.symmetricSlot(chip: symChip))
                let reticleDir = Int(runtime.controller.symmetricReticleDirection())
                let reticleWarm = runtime.controller.symmetricReticleRed()
                let symProgress = Double(runtime.controller.symmetricProgress())
                let pointsPerMm = CGFloat(pixelsPerMm > 0 ? pixelsPerMm : 18) / UIScreen.main.scale
                let diameter = min(CGFloat(runtime.number("targetDiameterMm")) * pointsPerMm, min(size.width, size.height) / 2.1)
                let radius = diameter / 2
                let l1Center = CGPoint(x: size.width / 2, y: radius + 4)
                let vShiftPt = min(CGFloat(40.0) * pointsPerMm, max(radius * 2.1, size.height - l1Center.y - radius - 8))
                let l2Center = CGPoint(x: size.width / 2, y: l1Center.y + vShiftPt)
                let fixationPoint = (phase == "FIXATION" || phase == "COVER") ? CGPoint(x: size.width / 2, y: (l1Center.y + l2Center.y) * 0.5) : l1Center
                let l1On = symSlot == 1
                let l2On = isDualStage && symSlot == 2
                let haloTint = EyeStyle.Game.Firefly.glowOuter

                ZStack(alignment: .topLeading) {
                    EyeStyle.reflectionBackground
                    // 上灯 L1（看近、看远时双灯编码，遮盖时仅上灯常亮）
                    Circle()
                        .fill(EyeStyle.reflectionTarget)
                        .frame(width: diameter, height: diameter)
                        .opacity(l1On ? 1 : 0)
                        .position(l1Center)
                    if phase != "FAR_FIXATION" {
                        Circle()
                            .stroke(haloTint.opacity(l1On ? 0.42 : 0.14), lineWidth: 1.2)
                            .frame(width: diameter + 10, height: diameter + 10)
                            .position(l1Center)
                    }
                    // 下灯 L2（下移 40 mm，高频互斥对称编码）
                    if isDualStage {
                        Circle()
                            .fill(EyeStyle.reflectionTarget)
                            .frame(width: diameter, height: diameter)
                            .opacity(l2On ? 1 : 0)
                            .position(l2Center)
                        if phase != "FAR_FIXATION" {
                            Circle()
                                .stroke(haloTint.opacity(l2On ? 0.42 : 0.14), lineWidth: 1.2)
                                .frame(width: diameter + 10, height: diameter + 10)
                                .position(l2Center)
                        }
                    }
                    // 看近与动态遮盖环节：中央趣味「星光魔法小萤火虫」向心缩圈固视靶（位于 L1/L2 几何正中）
                    if phase == "FIXATION" || phase == "COVER" {
                        StarlightFireflyReticleView(direction: reticleDir, warmTone: reticleWarm, progress: symProgress, wingPhase: wingPhase)
                            .position(fixationPoint)
                    }
                }
                .transaction { $0.animation = nil }
                .onAppear {
                    report(geometry, fixationPoint)
                    if isDualStage { runtime.controller.reportSymmetricLight(chip: symChip, slot: Int32(symSlot)) }
                }
                .onChange(of: symChip) { newChip in
                    if isDualStage {
                        let slot = runtime.controller.symmetricSlot(chip: newChip)
                        runtime.controller.reportSymmetricLight(chip: newChip, slot: slot)
                    }
                    report(geometry, fixationPoint)
                }
                .onChange(of: geometry.frame(in: .global).origin) { _ in report(geometry, fixationPoint) }
                .onChange(of: geometry.size) { _ in report(geometry, fixationPoint) }
            }
        }
    }
    private func target(in size: CGSize, trajectory: GazePoint) -> CGPoint {
        if runtime.string("phase") == "PURSUIT" {
            let limits = pursuitLimits(in: size)
            let offset = StrabismusProtocol.shared.pursuitDisplayOffset(
                target: trajectory, maxX: limits.x, maxY: limits.y, distanceCm: pursuitDistanceCm)
            let pointsPerMm = CGFloat(pixelsPerMm) / UIScreen.main.scale
            return CGPoint(x: size.width / 2 + CGFloat(offset.x) * pointsPerMm,
                           y: size.height / 2 - CGFloat(offset.y) * pointsPerMm)
        }
        // 注视、遮盖：目标放在画布顶部、尽量靠近顶部的映光点（专家建议），头顶嫩芽也留在画布内
        let width = CGFloat(runtime.number("targetDiameterMm") * Double(pixelsPerMm)) / UIScreen.main.scale
        return CGPoint(x: size.width / 2, y: width / 2 + 4)
    }
    private var pursuitDistanceCm: Float {
        StrabismusProtocol.shared.pursuitDisplayDistance(measuredCm: Float(runtime.number("distanceCm")))
    }
    private func pursuitLimits(in size: CGSize) -> (x: Float, y: Float) {
        let pointsPerMm = CGFloat(pixelsPerMm) / UIScreen.main.scale
        let protocolRules = StrabismusProtocol.shared
        return (protocolRules.pursuitDisplayLimit(halfSpanMm: Float((size.width / 2 - 16) / pointsPerMm), distanceCm: pursuitDistanceCm),
                protocolRules.pursuitDisplayLimit(halfSpanMm: Float((size.height / 2 - 16) / pointsPerMm), distanceCm: pursuitDistanceCm))
    }
    private func report(_ geometry: GeometryProxy,_ point: CGPoint) {
        guard geometry.size.width > 1, geometry.size.height > 1 else { return }
        let frame = geometry.frame(in: .global), scale = UIScreen.main.scale
        runtime.controller.reportTarget(xPx: Float((frame.minX + point.x) * scale), yPx: Float((frame.minY + point.y) * scale))
        if runtime.string("phase") == "PURSUIT" {
            let limits = pursuitLimits(in: geometry.size)
            runtime.controller.reportPursuitCapacity(xDeg: limits.x, yDeg: limits.y)
        }
    }
}

private extension EyeRuntime {
    var stateKeyForTarget: String {
        "\(string("phase"))-\(number("targetX"))-\(number("targetY"))"
    }
}

private struct PursuitDot: View {
    var body: some View {
        ZStack {
            Circle().fill(EyeStyle.primary.opacity(0.18)).frame(width: 32, height: 32)
            Circle().fill(EyeStyle.primary).frame(width: 16, height: 16)
        }.frame(width: 80, height: 80)
    }
}

/// 转场保留测试顶栏和进度，正文独立滚动，按钮始终留在安全区内。
private struct TestStepLayout<Content: View, Actions: View>: View {
    var cameraSetup = false
    @ViewBuilder let content: Content
    @ViewBuilder let actions: Actions

    var body: some View {
        VStack(spacing: EyeSpacing.xs) {
            ScrollView {
                // 准备页把场景周围的空白让给预览，短屏上仍可滚动，操作区留在底部。
                VStack(spacing: cameraSetup ? EyeSpacing.xs : EyeSpacing.lg) { content }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, cameraSetup ? EyeSpacing.xs : EyeSpacing.xl)
            }
            VStack(spacing: EyeSpacing.xs) { actions }
        }
        .padding(.horizontal, EyeSpacing.gutter)
        .padding(.bottom, EyeSpacing.md)
    }
}

private struct TestStepCue: View {
    let symbol: String
    let text: String
    var body: some View {
        VStack(spacing: EyeSpacing.xl) {
            Image(systemName: symbol)
                .resizable().scaledToFit()
                .frame(width: 112, height: 80)
                .foregroundStyle(EyeStyle.primary)
                .accessibilityHidden(true)
            Text(text).font(EyeStyle.title).multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }.padding(.top, EyeSpacing.xxl)
    }
}

/// 暂停不重新开始计时，恢复后仍由引擎决定是否可以继续。
private struct DryEyePauseView: View {
    @ObservedObject var runtime: EyeRuntime
    let reason: String
    let ready: Bool
    let resume: () -> Void
    let stop: () -> Void
    var body: some View {
        VStack(spacing: EyeSpacing.xs) {
            Text("测试已暂停").font(EyeStyle.subtitle).frame(minHeight: 52)
            if let progress = runtime.state["overallProgress"] as? NSNumber {
                TestProgressBar(fraction: progress.doubleValue, text: runtime.string("remainingText"))
                    .padding(.horizontal, EyeSpacing.md)
            }
            TestStepLayout {
                TestStepCue(symbol: "pause", text: ready ? "已保留进度" : (reason.isEmpty ? "请正对手机，保持40cm" : reason))
            } actions: {
                Button("继续测试") { EyeHaptics.tap(); resume() }.buttonStyle(EyeButtonStyle()).disabled(!ready)
                Button("结束测试") { EyeHaptics.tap(); stop() }.buttonStyle(EyeButtonStyle(role: .secondary))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(EyeStyle.background.ignoresSafeArea())
        .contentShape(Rectangle())
        .accessibilityAddTraits(.isModal)
    }
}

/// 色觉自测（与安卓 ColorVisionScreen 同一排版与文案）：准备 → 示例图 → 8 张检测图（选看到的数字或「看不出」）→ 结果。
/// 图由共用代码生成，两端完全一致；不用相机。
struct ColorVisionContent: View {
    @ObservedObject var runtime: EyeRuntime
    var body: some View {
        let phase = runtime.string("phase")
        if phase == "Demo" || phase == "Plates" {
            plate
        } else if phase == "Result" {
            ResultReportView(runtime: runtime)
        }
    }

    private var plate: some View {
        let plateId = runtime.string("plateId")
        let options = runtime.state["options"] as? [String] ?? []
        let demo = runtime.bool("demo")
        return VStack(spacing: 16) {
            Text(demo ? "试一试" : "第 \(Int(runtime.number("plateNumber"))) / \(Int(runtime.number("plateCount"))) 张")
                .font(EyeStyle.subtitle).foregroundStyle(EyeStyle.readableText(EyeStyle.primary))
            ColorPlateCanvas(dots: runtime.colorPlateDots(plateId))
                .aspectRatio(1, contentMode: .fit).frame(maxWidth: 360)
                .id(plateId)
                .onAppear { DispatchQueue.main.async { runtime.colorPlateShown() } }
            Text("图里是什么数字？").font(EyeStyle.title).foregroundStyle(EyeStyle.text)
            HStack(spacing: 10) {
                ForEach(options.filter { $0 != "看不出" }, id: \.self) { option in
                    Button(option) { EyeHaptics.tap(); runtime.colorAnswer(option) }.buttonStyle(EyeButtonStyle())
                }
            }
            if options.contains("看不出") {
                Button("看不出") { EyeHaptics.tap(); runtime.colorAnswer("看不出") }
                    .buttonStyle(EyeButtonStyle(role: .secondary))
            }
        }.frame(maxWidth: .infinity)
    }
}

/// 画一张假同色图：面板底上逐个画色点（颜色由共用代码给出，不随主题换色）。
struct ColorPlateCanvas: View {
    let dots: [Double]
    var body: some View {
        Canvas { context, size in
            let radius = min(size.width, size.height) / 2
            let center = CGPoint(x: size.width / 2, y: size.height / 2)
            var i = 0
            while i + 3 < dots.count {
                let r = dots[i + 2] * radius
                let x = center.x + dots[i] * radius
                let y = center.y + dots[i + 1] * radius
                let argb = UInt32(truncatingIfNeeded: Int64(dots[i + 3]))
                let color = Color(.sRGB, red: Double((argb >> 16) & 0xFF) / 255, green: Double((argb >> 8) & 0xFF) / 255,
                                  blue: Double(argb & 0xFF) / 255, opacity: 1)
                context.fill(Path(ellipseIn: CGRect(x: x - r, y: y - r, width: r * 2, height: r * 2)), with: .color(color))
                i += 4
            }
        }
        .padding(8)
        .eyeGlass()
        .accessibilityLabel("色觉检测图")
    }
}

private struct DarkControlsHeight: PreferenceKey {
    static let defaultValue: CGFloat = 230
    static func reduce(value: inout CGFloat,nextValue: () -> CGFloat) { value = nextValue() }
}

// MARK: - 三项自测趣味小游戏场景（干眼与老视：高保真小芽浇水挑战 + 浇水/蒸发动画；斜视：月夜森林萤火虫）

enum SproutBackdropMode { case scenic, clean }

/// 湖景准备页展示距离读数和目标区间。
private struct SproutSetupCardView: View {
    let compact: Bool
    let title: String
    let distanceCm: Double
    let targetCm: Double
    let toleranceCm: Double
    let faceDetected: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let inRange = faceDetected && distanceCm > 0 && abs(distanceCm - targetCm) <= toleranceCm
        let statusChipText: String = (!faceDetected || distanceCm <= 0)
            ? "请保持约 \(Int(targetCm)) cm · 检测中…"
            : inRange
                ? "\(Int(distanceCm)) cm · 距离正好"
                : distanceCm < targetCm - toleranceCm
                    ? "\(Int(distanceCm)) cm · 请拿远一点至 \(Int(targetCm)) cm"
                    : "\(Int(distanceCm)) cm · 请拿近一点至 \(Int(targetCm)) cm"
        let ratio = (faceDetected && distanceCm > 0) ? min(max((distanceCm - 20) / 40, 0.06), 0.94) : 0.5
        let sweetCenter = min(max((targetCm - 20) / 40, 0.2), 0.8)
        let sweetHalf = min(max(toleranceCm / 40, 0.06), 0.22)

        TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: reduceMotion)) { timeline in
            let wave: CGFloat = reduceMotion ? 0.35 : CGFloat(timeline.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 3.4) / 3.4)
            ZStack {
                Canvas { ctx, size in
                    GameLandscape.bank.draw(ctx, size: size)
                    let w = size.width, h = size.height
                    let sc = min(max(min(w, h) / 260, 0.55), 1.32)
                    let bounce: CGFloat = inRange ? 1 + 0.04 * sin(wave * 4 * .pi) : 1
                    SproutSceneRenderer.drawPottedSprout(
                        ctx,
                        center: CGPoint(x: w * (compact ? 0.13 : 0.44), y: h * (compact ? 0.62 : 0.69)),
                        scale: sc,
                        growthStage: inRange ? 2 : 1,
                        wilted: false,
                        wave: wave,
                        bounce: bounce,
                        moistness: inRange ? 0.55 : 0.15
                    )
                    SproutSceneRenderer.drawDropletMascot(
                        ctx,
                        center: CGPoint(x: w * (compact ? 0.87 : 0.76), y: h * (compact ? 0.52 : 0.635) + sin(wave * 2 * .pi) * 4),
                        radius: min(w, h) * 0.102,
                        cheer: inRange ? 0.42 : 0.08,
                        wave: wave
                    )
                    if !compact {
                        SproutSceneRenderer.drawWaterDrop(ctx, center: CGPoint(x: w * 0.64, y: h * 0.37 + sin(wave * 2 * .pi) * 5), radius: 7.5)
                        SproutSceneRenderer.drawWaterDrop(ctx, center: CGPoint(x: w * 0.74, y: h * 0.48 - sin(wave * 2 * .pi) * 4), radius: 5.8)
                    }
                    if inRange && !compact {
                        SproutSceneRenderer.drawFourPointStar(ctx, center: CGPoint(x: w * 0.30, y: h * 0.40), radius: 5.5 + 2 * sin(wave * 4 * .pi), color: EyeStyle.Game.Sprout.skySunWarm.opacity(0.92))
                    }
                }
                VStack(spacing: 8) {
                    Text(title)
                        .font(EyeStyle.title)
                        .foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 14).padding(.vertical, 4)
                        .background(EyeStyle.Game.Sprout.glassSurface.opacity(0.36), in: EyeStyle.chipShape)

                    HStack(spacing: 6) {
                        Circle()
                            .fill(inRange ? EyeStyle.Game.Sprout.badgeStable : EyeStyle.Game.Sprout.dropLight)
                            .frame(width: 7, height: 7)
                        Text(statusChipText)
                            .font(EyeStyle.caption)
                            .foregroundStyle(inRange ? EyeStyle.Game.Sprout.leafHighlight : EyeStyle.Game.Sprout.cloudWhite)
                    }
                    .padding(.horizontal, 12).padding(.vertical, 4)
                    .background(EyeStyle.Game.Sprout.glassSurface.opacity(0.72), in: EyeStyle.chipShape)
                    .overlay {
                        EyeStyle.chipShape.strokeBorder(
                            inRange ? EyeStyle.Game.Sprout.badgeStable.opacity(0.65) : EyeStyle.Game.Sprout.cloudWhite.opacity(0.25),
                            lineWidth: 1
                        )
                    }

                    Spacer(minLength: compact ? 24 : 100)

                    Canvas { ctx, sz in
                        let trackY = sz.height * 0.5
                        let trackH: CGFloat = 7
                        let trackRect = CGRect(x: 0, y: trackY - trackH * 0.5, width: sz.width, height: trackH)
                        ctx.fill(Capsule().path(in: trackRect), with: .color(EyeStyle.Game.Sprout.cloudWhite.opacity(0.22)))
                        let sweetL = CGFloat(max(0, sweetCenter - sweetHalf)) * sz.width
                        let sweetR = CGFloat(min(1, sweetCenter + sweetHalf)) * sz.width
                        let sweetRect = CGRect(x: sweetL, y: trackY - trackH * 0.5, width: max(8, sweetR - sweetL), height: trackH)
                        ctx.fill(Capsule().path(in: sweetRect), with: .color(EyeStyle.Game.Sprout.badgeStable.opacity(inRange ? 0.62 : 0.36)))
                        let fillW = max(trackH, sz.width * CGFloat(ratio))
                        let fillRect = CGRect(x: 0, y: trackY - trackH * 0.5, width: fillW, height: trackH)
                        ctx.fill(
                            Capsule().path(in: fillRect),
                            with: .linearGradient(
                                Gradient(colors: [EyeStyle.Game.Sprout.dropBlue, inRange ? EyeStyle.Game.Sprout.badgeStable : EyeStyle.Game.Sprout.dropLight]),
                                startPoint: CGPoint(x: 0, y: trackY),
                                endPoint: CGPoint(x: fillW, y: trackY)
                            )
                        )
                        let knobX = sz.width * CGFloat(ratio)
                        if inRange {
                            let pulse = (wave * 2).truncatingRemainder(dividingBy: 1)
                            let pr = 7.5 + pulse * 8
                            ctx.stroke(Path(ellipseIn: CGRect(x: knobX - pr, y: trackY - pr, width: pr * 2, height: pr * 2)),
                                       with: .color(EyeStyle.Game.Sprout.badgeStable.opacity(Double(1 - pulse) * 0.55)), lineWidth: 1.6)
                        }
                        ctx.fill(Path(ellipseIn: CGRect(x: knobX - 6.5, y: trackY - 6.5, width: 13, height: 13)), with: .color(EyeStyle.Game.Sprout.cloudWhite))
                        ctx.fill(Path(ellipseIn: CGRect(x: knobX - 4, y: trackY - 4, width: 8, height: 8)),
                                 with: .color(inRange ? EyeStyle.Game.Sprout.badgeStable : EyeStyle.Game.Sprout.dropBlue))
                    }
                    .frame(height: 18)
                    .animation(.spring(response: 0.35, dampingFraction: 0.72), value: ratio)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .background(EyeStyle.Game.Sprout.glassSurface.opacity(0.76), in: RoundedRectangle(cornerRadius: EyeStyle.radiusLarge, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: EyeStyle.radiusLarge, style: .continuous)
                            .strokeBorder(EyeStyle.Game.Sprout.cloudWhite.opacity(0.22), lineWidth: 0.8)
                    }
                }
                .padding(compact ? EyeSpacing.xs : EyeSpacing.md)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(title)，\(statusChipText)")
        .clipShape(RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous)
                .strokeBorder(inRange ? EyeStyle.Game.Sprout.badgeStable.opacity(0.78) : EyeStyle.Game.Sprout.dropLight.opacity(0.45), lineWidth: inRange ? 1.5 : 1)
        }
    }
}

/// 看 E 浇水挑战主舞台（干眼与老视共用，融合设计图 3 & 图 6 精修升级）：
/// - 湖景模式：阳光丁达尔光束 + 立体山峦湖景 + 5 阶成长里程碑轨 + 连浇暖金徽章 + 6 颗弧线水柱浇水 + 升阶花瓣星环 + 蒸发白雾；
/// - 清爽模式：纯淡蓝晴空 + 顶部蓝金渐变稳定条 + 视标下方精密临床刻度标尺 + 纯黑高对比 E + 悬垂发光水滴萌芽。
private struct SproutWateringAnswerPadView: View {
    @ObservedObject var runtime: EyeRuntime
    let stageBadge: String
    let stageHeadline: String
    @State private var mode: SproutBackdropMode = .scenic
    @State private var waterStart: Date? = nil
    @State private var evapStart: Date? = nil
    @State private var levelUpStart: Date? = nil
    @State private var prevCorrect = 0
    @State private var prevWrong = 0
    @State private var prevStage = 0
    @State private var streak = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private static func stageFor(_ count: Int) -> Int {
        count >= 10 ? 4 : count >= 6 ? 3 : count >= 3 ? 2 : count >= 1 ? 1 : 0
    }

    var body: some View {
        let visible = runtime.bool("trialVisible")
        let edge = max(0, CGFloat(runtime.number("optotypePx")) / UIScreen.main.scale)
        let direction = Int(runtime.number("direction"))
        let correctCount = Int(runtime.number("correctCount"))
        let wrongCount = Int(runtime.number("wrongCount"))
        let lastCorrect = runtime.state["lastAnswerCorrect"] as? Bool
        let targetCmRaw = runtime.number("targetDistanceCm")
        let targetCm = targetCmRaw > 0 ? targetCmRaw : 40
        let distanceInRange = runtime.bool("distanceInRange")
        let growthStage = Self.stageFor(correctCount)
        let wilted = (lastCorrect == false) && wrongCount > correctCount
        let isClean = mode == .clean
        let headlineColor = EyeStyle.Game.Sprout.arrowDark

        VStack(spacing: 10) {
            TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: reduceMotion)) { timeline in
                let now = timeline.date
                let wave: CGFloat = reduceMotion ? 0.25 : CGFloat(now.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 4.2) / 4.2)
                let wt: CGFloat = {
                    guard !reduceMotion, let start = waterStart else { return 1 }
                    let d = now.timeIntervalSince(start) / 1.20
                    return d >= 0 && d < 1 ? CGFloat(d) : 1
                }()
                let et: CGFloat = {
                    guard !reduceMotion, let start = evapStart else { return 1 }
                    let d = now.timeIntervalSince(start) / 1.05
                    return d >= 0 && d < 1 ? CGFloat(d) : 1
                }()
                let lt: CGFloat = {
                    guard !reduceMotion, let start = levelUpStart else { return 1 }
                    let d = now.timeIntervalSince(start) / 1.10
                    return d >= 0 && d < 1 ? CGFloat(d) : 1
                }()
                let statusText: String = {
                    if wt < 0.98 {
                        if growthStage == 4 { return "小雏菊开花啦！" }
                        if growthStage == 3 { return "小芽长出花苞啦！" }
                        return "小芽长高啦！"
                    }
                    if et < 0.98 { return "看清 E 的开口再选" }
                    if lastCorrect == true { return "已浇水 \(correctCount) 滴" }
                    if lastCorrect == false { return "看清 E 的开口再选" }
                    return "答对就能浇水"
                }()

                ZStack {
                    Canvas { ctx, size in
                        SproutSceneRenderer.drawWateringStage(
                            ctx, size: size, mode: mode, wave: wave,
                            growthStage: growthStage, wilted: wilted,
                            waterPhase: wt, evapPhase: et,
                            levelUpPhase: lt, streak: streak
                        )
                    }

                    // 浇水 / 蒸发飘字气泡（从小芽右上方浮起，不遮挡叶片与刻度尺）
                    if wt >= 0.22 && wt <= 0.96 {
                        let lift = (wt - 0.22) / 0.74
                        let fade = sin(lift * .pi)
                        VStack {
                            Spacer()
                            HStack(spacing: 5) {
                                Text("浇水 +1").font(EyeStyle.chip).foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
                                if streak >= 2 {
                                    Text("· 连浇×\(streak)").font(EyeStyle.caption).foregroundStyle(EyeStyle.Game.Sprout.skySunWarm)
                                }
                            }
                            .padding(.horizontal, 11).padding(.vertical, 4)
                            .background(
                                LinearGradient(colors: [EyeStyle.Game.Sprout.dropBlue, EyeStyle.Game.Sprout.badgeStable], startPoint: .leading, endPoint: .trailing),
                                in: EyeStyle.chipShape
                            )
                            .overlay { EyeStyle.chipShape.strokeBorder(EyeStyle.Game.Sprout.cloudWhite.opacity(0.75), lineWidth: 1) }
                            .opacity(Double(fade))
                            .frame(maxWidth: .infinity, alignment: isClean ? .trailing : .center)
                            .offset(x: isClean ? -6 : 32)
                            .padding(.bottom, isClean ? 58 + lift * 12 : 86 + lift * 10)
                        }
                        .allowsHitTesting(false)
                    } else if et >= 0.08 && et <= 0.92 {
                        let lift = (et - 0.08) / 0.84
                        let fade = sin(lift * .pi)
                        VStack {
                            Spacer()
                            Text("水滴蒸发啦")
                                .font(EyeStyle.chip)
                                .foregroundStyle(EyeStyle.Game.Sprout.daisyCenter)
                                .padding(.horizontal, 12).padding(.vertical, 4)
                                .background(EyeStyle.Game.Sprout.cardSoilBase.opacity(0.88), in: EyeStyle.chipShape)
                                .overlay { EyeStyle.chipShape.strokeBorder(EyeStyle.Game.Sprout.blurAmber.opacity(0.60), lineWidth: 1) }
                                .opacity(Double(fade))
                                .frame(maxWidth: .infinity, alignment: isClean ? .trailing : .center)
                                .offset(x: isClean ? -6 : 32)
                                .padding(.bottom, isClean ? 58 + lift * 12 : 86 + lift * 10)
                        }
                        .allowsHitTesting(false)
                    }

                    VStack(spacing: 5) {
                        HStack {
                            HStack(spacing: 6) {
                                HStack(spacing: 5) {
                                    Circle().fill(EyeStyle.Game.Sprout.cloudWhite).frame(width: 6, height: 6)
                                    Text(stageBadge).font(EyeStyle.chip).foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
                                }
                                .padding(.horizontal, 10).padding(.vertical, 4)
                                .background(distanceInRange ? EyeStyle.Game.Sprout.badgeStable : EyeStyle.Game.Sprout.blurAmber, in: EyeStyle.chipShape)

                                Text("已浇 \(correctCount) 滴")
                                    .font(EyeStyle.caption)
                                    .foregroundStyle(EyeStyle.Game.Sprout.dropLight)
                                    .padding(.horizontal, 9).padding(.vertical, 4)
                                    .background(EyeStyle.Game.Sprout.glassSurface.opacity(0.74), in: EyeStyle.chipShape)
                            }
                            Spacer()
                            Button {
                                mode = isClean ? .scenic : .clean
                            } label: {
                                Text(isClean ? "切湖景背景" : "切清爽背景")
                                    .font(EyeStyle.caption)
                                    .foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
                                    .padding(.horizontal, 10).padding(.vertical, 4)
                                    .background(EyeStyle.Game.Sprout.glassSurface.opacity(0.74), in: EyeStyle.chipShape)
                                    .overlay { EyeStyle.chipShape.strokeBorder(EyeStyle.Game.Sprout.cloudWhite.opacity(0.35), lineWidth: 1) }
                            }
                            .buttonStyle(.plain)
                        }

                        if isClean {
                            SproutCleanDistanceBar(targetCm: targetCm, stable: distanceInRange)
                        } else {
                            SproutGrowthMilestoneStripView(growthStage: growthStage, streak: streak)
                        }

                        if !stageHeadline.isEmpty {
                            Text(stageHeadline).font(EyeStyle.subtitle).foregroundStyle(headlineColor).multilineTextAlignment(.center)
                        }

                        // 中央视标区：按专家建议采用与标准版一致的纯白高对比留白圆环 + 纯黑 E 视标
                        SproutFramedOptotypeView(edge: edge, direction: direction, visible: visible)
                            .padding(.top, 2)

                        if isClean {
                            SproutCleanRulerTicks(distanceCm: targetCm)
                        }

                        Spacer(minLength: isClean ? 68 : 76)

                        // 贴底状态胶囊（流式置于最底端，由内容自然撑开舞台高度，彻底杜绝上下裁切）
                        Text(statusText)
                            .font(EyeStyle.caption)
                            .foregroundStyle(lastCorrect == false ? EyeStyle.Game.Sprout.daisyCenter : EyeStyle.Game.Sprout.cloudWhite)
                            .padding(.horizontal, 12).padding(.vertical, 4)
                            .background(EyeStyle.Game.Sprout.cardSoilBase.opacity(0.84), in: EyeStyle.chipShape)
                            .overlay { EyeStyle.chipShape.strokeBorder(EyeStyle.Game.Sprout.cloudWhite.opacity(0.18), lineWidth: 0.8) }
                            .allowsHitTesting(false)
                    }
                    .padding(.horizontal, 12).padding(.vertical, 12)
                }
                .frame(minHeight: max(306, ringDiameter(edge) + 204))
            }
            .clipShape(RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous)
                    .strokeBorder(distanceInRange ? EyeStyle.glassEdgeTop.opacity(0.45) : EyeStyle.Game.Sprout.blurAmber.opacity(0.75), lineWidth: distanceInRange ? 1 : 1.5)
            }
            .onAppear {
                prevCorrect = correctCount
                prevWrong = wrongCount
                prevStage = growthStage
                runtime.schedulePresented(Int32(runtime.number("trialId")))
            }
            .onChange(of: runtime.number("trialId")) { id in runtime.schedulePresented(Int32(id)) }
            .onChange(of: correctCount) { newVal in
                if newVal > prevCorrect {
                    streak += (newVal - prevCorrect)
                    evapStart = nil
                    waterStart = Date()
                    let ns = Self.stageFor(newVal)
                    if ns > prevStage { levelUpStart = Date() }
                    prevStage = ns
                } else if newVal == 0 {
                    streak = 0
                    prevStage = 0
                }
                prevCorrect = newVal
            }
            .onChange(of: wrongCount) { newVal in
                if newVal > prevWrong {
                    streak = 0
                    waterStart = nil
                    evapStart = Date()
                }
                prevWrong = newVal
            }

            // 按专家建议：下方提供与标准版一致的顺手十字四方位方向键（跳过居中，点击/手势全兼容）
            StandardCrossAnswerKeysView(runtime: runtime)
        }
    }
}

/// 标准版同款纯白高对比留白圆环 + 纯黑 E 视标（独立子视图，避免 SwiftUI 复杂闭包类型推断超时）。
private struct SproutFramedOptotypeView: View {
    let edge: CGFloat
    let direction: Int
    let visible: Bool

    var body: some View {
        let fieldDiameter = ringDiameter(edge)
        ZStack {
            Circle()
                .fill(EyeStyle.optotypeField)
                .frame(width: fieldDiameter, height: fieldDiameter)
            Circle()
                .strokeBorder(EyeStyle.primary.opacity(visible ? 0.72 : 0.2), lineWidth: 2)
                .frame(width: fieldDiameter, height: fieldDiameter)
            if visible && edge > 0 {
                Canvas { ctx, sz in
                    Cartoon.tumblingE(
                        ctx,
                        color: EyeStyle.Game.Sprout.optotypeInk,
                        center: CGPoint(x: sz.width * 0.5, y: sz.height * 0.5),
                        edge: edge,
                        direction: direction
                    )
                }
                .frame(width: fieldDiameter, height: fieldDiameter)
            }
        }
    }
}

private struct SproutGrowthMilestoneStripView: View {
    let growthStage: Int
    let streak: Int

    var body: some View {
        let stageName = ["破土萌芽", "舒展双叶", "繁茂四叶", "含苞待放", "雏菊盛放"][min(max(growthStage, 0), 4)]
        HStack {
            HStack(spacing: 6) {
                ForEach(0..<5, id: \.self) { s in
                    let reached = s <= growthStage
                    let current = s == growthStage
                    let dotColor = (s == 4 && reached)
                        ? EyeStyle.Game.Sprout.daisyCenter
                        : reached
                            ? EyeStyle.Game.Sprout.leafHighlight
                            : EyeStyle.Game.Sprout.cloudWhite.opacity(0.28)
                    Circle()
                        .fill(dotColor)
                        .frame(width: current ? 9 : 7, height: current ? 9 : 7)
                        .overlay {
                            if current { Circle().strokeBorder(EyeStyle.Game.Sprout.cloudWhite, lineWidth: 1.2) }
                        }
                }
                Text(stageName).font(EyeStyle.caption).foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
            }
            Spacer()
            if streak >= 2 {
                Text("连浇 ×\(streak)")
                    .font(EyeStyle.caption)
                    .foregroundStyle(EyeStyle.Game.Sprout.cardSoilBase)
                    .padding(.horizontal, 8).padding(.vertical, 1)
                    .background(EyeStyle.Game.Sprout.comboGold.opacity(0.92), in: EyeStyle.chipShape)
            }
        }
        .padding(.horizontal, 10).padding(.vertical, 4)
        .background(EyeStyle.Game.Sprout.glassSurface.opacity(0.34), in: EyeStyle.chipShape)
    }
}

private struct SproutCleanDistanceBar: View {
    let targetCm: Double
    let stable: Bool

    var body: some View {
        HStack(spacing: 8) {
            Text("\(Int(targetCm))cm").font(EyeStyle.caption).foregroundStyle(EyeStyle.Game.Sprout.arrowDark)
            Capsule()
                .fill(
                    LinearGradient(
                        colors: stable
                            ? [EyeStyle.Game.Sprout.dropBlue, EyeStyle.Game.Sprout.dropLight, EyeStyle.Game.Sprout.rulerGold]
                            : [EyeStyle.Game.Sprout.blurAmber, EyeStyle.Game.Sprout.rulerGold],
                        startPoint: .leading, endPoint: .trailing
                    )
                )
                .frame(height: 6)
            Text(stable ? "稳定" : "微调").font(EyeStyle.caption).foregroundStyle(EyeStyle.Game.Sprout.arrowDark)
        }
        .padding(.horizontal, 6)
    }
}

private struct SproutCleanRulerTicks: View {
    let distanceCm: Double

    var body: some View {
        HStack(spacing: 8) {
            Canvas { ctx, sz in
                let count = 24
                let baseY = sz.height
                for i in 0...count {
                    let x = sz.width * CGFloat(i) / CGFloat(count)
                    let tall = i % 4 == 0
                    let h = tall ? sz.height * 0.92 : sz.height * 0.50
                    var p = Path()
                    p.move(to: CGPoint(x: x, y: baseY))
                    p.addLine(to: CGPoint(x: x, y: baseY - h))
                    ctx.stroke(p, with: .color(EyeStyle.Game.Sprout.arrowDark.opacity(tall ? 0.48 : 0.25)),
                               style: StrokeStyle(lineWidth: tall ? 1.5 : 1, lineCap: .round))
                }
            }
            .frame(height: 14)
            Text("\(Int(distanceCm))cm").font(EyeStyle.caption).foregroundStyle(EyeStyle.Game.Sprout.arrowDark.opacity(0.78))
        }
        .padding(.horizontal, 24)
    }
}

/// 第二关「慢慢靠近」移近法互动舞台（融合设计图 4：实时送水小露 + 发光水滴游标 + 持续模糊缺水萎蔫反馈）。
private struct SproutPushUpStageView: View {
    @ObservedObject var runtime: EyeRuntime
    @State private var mode: SproutBackdropMode = .scenic
    @State private var wiltStart: Date? = nil
    @State private var lastBlurCm: Int? = nil
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let visible = runtime.bool("trialVisible")
        let edge = max(0, CGFloat(runtime.number("optotypePx")) / UIScreen.main.scale)
        let distanceReady = runtime.pushDistanceReady
        let currentCm = distanceReady ? runtime.number("distanceCm") : 0
        let rawStart = runtime.number("pushStartCm")
        let startCm = rawStart > 25 ? rawStart : 67
        let progress = currentCm > 0 ? min(max((startCm - currentCm) / max(startCm - 10, 10), 0.05), 1) : 0.08
        let speed = distanceReady ? (runtime.state["pushSpeedCmPerSec"] as? NSNumber)?.doubleValue : nil
        let fastSpeed = (speed ?? 0) > 3.2
        let steadySpeed = (speed ?? 0) >= 0.25 && !fastSpeed
        let speedText: String = {
            guard let s = speed, s > 0.15 else { return "每秒移近约1–2cm" }
            return fastSpeed ? "慢一点" : "速度合适"
        }()
        let isClean = mode == .clean
        let textColor = EyeStyle.Game.Sprout.arrowDark
        let boxSize = max(114, edge + 36)

        VStack(spacing: 10) {
            TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: reduceMotion)) { timeline in
                let now = timeline.date
                let wave: CGFloat = reduceMotion ? 0.25 : CGFloat(now.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 3.6) / 3.6)
                let wiltPhase: CGFloat = {
                    guard !reduceMotion, let start = wiltStart else { return 0 }
                    let d = now.timeIntervalSince(start) / 1.1
                    return d > 0 && d < 1 ? CGFloat(d) : 0
                }()
                let isWilting = wiltPhase > 0.02
                let wiltStrength: CGFloat = isWilting ? sin(wiltPhase * .pi) : 0

                ZStack {
                    Canvas { ctx, size in
                        let cw = size.width, ch = size.height
                        SproutSceneRenderer.drawBackdrop(ctx, size: size, mode: mode, wave: wave, scene: .approach)
                        let sproutC = CGPoint(x: cw * 0.46, y: ch * 0.70)
                        let sc = min(max(min(cw, ch) / 302, 0.80), 1.02)
                        let stage = (progress > 0.65 && !isWilting) ? 3 : 2
                        SproutSceneRenderer.drawLakeIslandSprout(
                            ctx, center: sproutC, scale: sc, growthStage: stage,
                            wilted: wiltStrength > 0.45, wave: wave,
                            bounce: (steadySpeed && !isWilting) ? (1 + 0.04 * sin(wave * 4 * .pi)) : 1,
                            wiltAmount: wiltStrength,
                            moistness: isWilting ? 0 : CGFloat(0.25 + progress * 0.5)
                        )
                        let mascotX = cw * (0.86 - CGFloat(progress) * 0.16)
                        let mascotY = ch * 0.685 + sin(wave * 4 * .pi) * 3
                        SproutSceneRenderer.drawDropletMascot(
                            ctx, center: CGPoint(x: mascotX, y: mascotY),
                            radius: min(cw, ch) * 0.074,
                            cheer: (steadySpeed && !isWilting) ? 0.30 : 0.06,
                            wave: wave,
                            surprised: (isWilting || fastSpeed) ? 0.72 : 0,
                            holdingDrop: !isWilting
                        )
                        if isWilting {
                            SproutSceneRenderer.drawEvaporationVapor(ctx, origin: CGPoint(x: sproutC.x, y: sproutC.y - 34), phase: min(max(wiltPhase, 0.05), 0.92))
                        } else if distanceReady {
                            for i in 0..<4 {
                                let t = (wave + CGFloat(i) * 0.25).truncatingRemainder(dividingBy: 1)
                                let sx = mascotX - 12, sy = mascotY - 14
                                let cx = (sx + sproutC.x) * 0.5, cy = min(sy, sproutC.y) - 34
                                let inv = 1 - t
                                let dx = inv * inv * sx + 2 * inv * t * cx + t * t * sproutC.x
                                let dy = inv * inv * sy + 2 * inv * t * cy + t * t * (sproutC.y - 18)
                                SproutSceneRenderer.drawWaterDrop(ctx, center: CGPoint(x: dx, y: dy), radius: 5.2 * (1 - t * 0.25), alpha: Double(sin(t * .pi)))
                            }
                            if fastSpeed {
                                let p = (wave * 2).truncatingRemainder(dividingBy: 1)
                                let rr = 26 + p * 26
                                ctx.stroke(Path(ellipseIn: CGRect(x: sproutC.x - rr, y: sproutC.y - rr * 0.24, width: rr * 2, height: rr * 0.48)),
                                           with: .color(EyeStyle.Game.Sprout.daisyCenter.opacity(0.55 * Double(1 - p))), lineWidth: 2)
                            }
                        }
                    }

                    if isWilting {
                        VStack {
                            Spacer()
                            let mark = lastBlurCm.map { " · \($0)cm" } ?? ""
                            Text("小芽缺水萎蔫\(mark)")
                                .font(EyeStyle.chip)
                                .foregroundStyle(EyeStyle.Game.Sprout.daisyCenter)
                                .padding(.horizontal, 12).padding(.vertical, 4)
                                .background(EyeStyle.Game.Sprout.cardSoilBase.opacity(0.88), in: EyeStyle.chipShape)
                                .overlay { EyeStyle.chipShape.strokeBorder(EyeStyle.Game.Sprout.blurAmber.opacity(0.72), lineWidth: 1) }
                                .opacity(Double(wiltStrength))
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.leading, 8)
                                .padding(.bottom, 132 + wiltStrength * 16)
                        }
                        .allowsHitTesting(false)
                    }

                    VStack(spacing: 8) {
                        VStack(spacing: 6) {
                            HStack {
                                Text("起始 \(Int(startCm))cm").font(EyeStyle.caption).foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
                                Spacer()
                                Text(currentCm > 0 ? "当前 \(Int(currentCm))cm" : "测距中…").font(EyeStyle.chip).foregroundStyle(EyeStyle.Game.Sprout.leafHighlight)
                                Spacer()
                                Button { mode = isClean ? .scenic : .clean } label: {
                                    Text(isClean ? "切湖景" : "切清爽")
                                        .font(EyeStyle.caption).foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
                                        .padding(.horizontal, 8).padding(.vertical, 2)
                                        .background(EyeStyle.Game.Sprout.cloudWhite.opacity(0.18), in: EyeStyle.chipShape)
                                }
                                .buttonStyle(.plain)
                            }
                            Canvas { ctx, sz in
                                let cy = sz.height * 0.5, h: CGFloat = 6
                                ctx.fill(Capsule().path(in: CGRect(x: 0, y: cy - h * 0.5, width: sz.width, height: h)),
                                         with: .color(EyeStyle.Game.Sprout.cloudWhite.opacity(0.24)))
                                guard distanceReady else { return }
                                let fillW = max(h, sz.width * CGFloat(progress))
                                ctx.fill(Capsule().path(in: CGRect(x: 0, y: cy - h * 0.5, width: fillW, height: h)),
                                         with: .linearGradient(Gradient(colors: [EyeStyle.Game.Sprout.dropBlue, EyeStyle.Game.Sprout.leafHighlight]),
                                                               startPoint: CGPoint(x: 0, y: cy), endPoint: CGPoint(x: fillW, y: cy)))
                                let kx = min(fillW, sz.width - 5)
                                ctx.fill(Path(ellipseIn: CGRect(x: kx - 5.5, y: cy - 5.5, width: 11, height: 11)), with: .color(EyeStyle.Game.Sprout.cloudWhite))
                                ctx.fill(Path(ellipseIn: CGRect(x: kx - 3.2, y: cy - 3.2, width: 6.4, height: 6.4)),
                                         with: .color(fastSpeed ? EyeStyle.Game.Sprout.daisyCenter : EyeStyle.Game.Sprout.badgeStable))
                            }
                            .frame(height: 12)
                        }
                        .padding(.horizontal, 12).padding(.vertical, 8)
                        .background(EyeStyle.Game.Sprout.glassSurface.opacity(0.62), in: RoundedRectangle(cornerRadius: EyeStyle.radiusMedium, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: EyeStyle.radiusMedium, style: .continuous)
                                .strokeBorder(EyeStyle.Game.Sprout.cloudWhite.opacity(0.22), lineWidth: 0.8)
                        }

                        Text("\(runtime.string("pushEye")) · 第 \(min(Int(runtime.number("pushDone")) + 1, 3))/3 次")
                            .font(EyeStyle.subtitle).foregroundStyle(textColor).multilineTextAlignment(.center)

                        Canvas { ctx, sz in
                            let c = EyeStyle.Game.Sprout.arrowDark.opacity(0.5)
                            let len: CGFloat = 18
                            var brackets = Path()
                            brackets.move(to: CGPoint(x: 0, y: len)); brackets.addLine(to: .zero); brackets.addLine(to: CGPoint(x: len, y: 0))
                            brackets.move(to: CGPoint(x: sz.width - len, y: 0)); brackets.addLine(to: CGPoint(x: sz.width, y: 0)); brackets.addLine(to: CGPoint(x: sz.width, y: len))
                            brackets.move(to: CGPoint(x: 0, y: sz.height - len)); brackets.addLine(to: CGPoint(x: 0, y: sz.height)); brackets.addLine(to: CGPoint(x: len, y: sz.height))
                            brackets.move(to: CGPoint(x: sz.width - len, y: sz.height)); brackets.addLine(to: CGPoint(x: sz.width, y: sz.height)); brackets.addLine(to: CGPoint(x: sz.width, y: sz.height - len))
                            ctx.stroke(brackets, with: .color(c), style: StrokeStyle(lineWidth: 2.6, lineCap: .round))
                            if visible && edge > 0 {
                                Cartoon.tumblingE(ctx, color: EyeStyle.Game.Sprout.optotypeInk,
                                                  center: CGPoint(x: sz.width * 0.5, y: sz.height * 0.5), edge: edge, direction: 0)
                            }
                        }
                        .frame(width: boxSize, height: boxSize)

                        Text("看着 E，慢慢移近手机")
                            .font(EyeStyle.caption).foregroundStyle(textColor.opacity(0.96))
                            .padding(.horizontal, 10).padding(.vertical, 2)
                            .opacity(distanceReady ? 1 : 0).accessibilityHidden(!distanceReady)

                        Spacer(minLength: 62)

                        Text("模糊时停，仍看不清再点按").font(EyeStyle.caption).foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
                            .opacity(distanceReady ? 1 : 0).accessibilityHidden(!distanceReady)
                        Button {
                            // 点按时引擎会再核实距离。只有本次已记录才播放动画。
                            let done = runtime.number("pushDone")
                            let eye = runtime.string("pushEye")
                            runtime.act("blur")
                            guard runtime.number("pushDone") > done || runtime.string("pushEye") != eye else { return }
                            lastBlurCm = Int(currentCm)
                            wiltStart = Date()
                        } label: {
                            Text(runtime.pushBlurTitle)
                                .font(EyeStyle.subtitle)
                                .foregroundStyle(EyeStyle.Game.Sprout.cardSoilBase)
                                .frame(maxWidth: .infinity, minHeight: 52)
                                .background(
                                    LinearGradient(colors: [EyeStyle.Game.Sprout.cloudWhite, EyeStyle.Game.Sprout.cardCream], startPoint: .top, endPoint: .bottom),
                                    in: EyeStyle.chipShape
                                )
                                .overlay { EyeStyle.chipShape.strokeBorder(EyeStyle.Game.Sprout.skySunWarm, lineWidth: 1.5) }
                        }
                        .buttonStyle(PressScale(scale: 0.96))
                        .disabled(!distanceReady)

                        HStack(spacing: 6) {
                            Circle()
                                .fill(fastSpeed ? EyeStyle.Game.Sprout.daisyCenter : EyeStyle.Game.Sprout.leafBright)
                                .frame(width: 7, height: 7)
                            Text(speedText)
                                .font(EyeStyle.caption)
                                .foregroundStyle(fastSpeed ? EyeStyle.Game.Sprout.daisyCenter : EyeStyle.Game.Sprout.leafBright)
                        }
                        .padding(.horizontal, 12).padding(.vertical, 4)
                        .background(EyeStyle.Game.Sprout.cardSoilBase.opacity(0.84), in: EyeStyle.chipShape)
                        .overlay { EyeStyle.chipShape.strokeBorder(EyeStyle.Game.Sprout.cloudWhite.opacity(0.16), lineWidth: 0.8) }
                        .opacity(distanceReady ? 1 : 0).accessibilityHidden(!distanceReady)
                    }
                    .padding(.horizontal, 16).padding(.vertical, 12)
                }
            }
            .stageHeight(max(356, edge + 244))
            .clipShape(RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous)
                    .strokeBorder(fastSpeed ? EyeStyle.Game.Sprout.daisyCenter.opacity(0.75) : EyeStyle.glassEdgeTop.opacity(0.45), lineWidth: fastSpeed ? 1.5 : 1)
            }
            .onChange(of: runtime.number("trialId")) { id in runtime.schedulePresented(Int32(id)) }
            .onAppear { runtime.schedulePresented(Int32(runtime.number("trialId"))) }

            if runtime.pushDistanceReady && runtime.bool("pushStillClearAvailable") {
                Button("仍看得清") { runtime.act("pushStillClear") }.buttonStyle(EyeButtonStyle(role: .secondary))
            }
        }
    }
}

/// 干眼/老视结果页顶部小芽开花/缺水动态成长卡（还原设计图 5：入场绽放动画 + 绕花蝴蝶 + 陶土底座叠层卡）。
struct SproutBloomResultCardView: View {
    let testTitle: String
    let report: ReportModel
    @State private var appearAt: Date = Date()
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let wilted = report.level == "HIGH"
        let bloomed = report.level == "LOW" || report.level == "UNCERTAIN"
        let growthStage = bloomed ? 4 : wilted ? 1 : 3
        let growthMessage: String = report.level == "UNCERTAIN"
            ? "已完成本轮，建议再测一次"
            : (report.level == "LOW" ? "小芽喝饱水，开出了小雏菊！" : "谢谢你陪小芽完成这次自测")
        let shortName = testTitle.hasSuffix("完成") ? String(testTitle.dropLast(2)) : testTitle

        TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: reduceMotion)) { timeline in
            let now = timeline.date
            let wave: CGFloat = reduceMotion ? 0.25 : CGFloat(now.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 4.4) / 4.4)
            let bloomP: CGFloat = reduceMotion ? 1 : min(max(CGFloat(now.timeIntervalSince(appearAt) / 1.1), 0.2), 1)
            ZStack {
                Canvas { ctx, size in
                    GameLandscape.bloom.draw(ctx, size: size)
                }
                VStack(spacing: 6) {
                    Text(testTitle)
                        .font(EyeStyle.title).foregroundStyle(EyeStyle.Game.Sprout.cloudWhite)
                        .padding(.horizontal, 16).padding(.vertical, 4)
                        .background(EyeStyle.Game.Sprout.glassSurface.opacity(0.34), in: EyeStyle.chipShape)

                    Canvas { ctx, size in
                        let cx = size.width * 0.5, by = size.height * 0.94
                        if bloomed {
                            let hr = max(1, 54 * bloomP)
                            let hc = CGPoint(x: cx, y: by - 56)
                            ctx.fill(
                                Path(ellipseIn: CGRect(x: hc.x - hr, y: hc.y - hr, width: hr * 2, height: hr * 2)),
                                with: .radialGradient(
                                    Gradient(stops: [
                                        .init(color: EyeStyle.Game.Sprout.skySunWarm.opacity(0.65 * Double(bloomP)), location: 0),
                                        .init(color: EyeStyle.Game.Sprout.daisyCenter.opacity(0.22 * Double(bloomP)), location: 0.65),
                                        .init(color: .clear, location: 1),
                                    ]),
                                    center: hc, startRadius: 0, endRadius: hr
                                )
                            )
                        }
                        SproutSceneRenderer.drawPottedSprout(
                            ctx, center: CGPoint(x: cx, y: by), scale: 1.14,
                            growthStage: growthStage, wilted: wilted, wave: wave,
                            showPot: false, bounce: 0.92 + 0.08 * bloomP,
                            wiltAmount: wilted ? 0.95 : 0, bloomProgress: bloomP
                        )
                        SproutSceneRenderer.drawDropletMascot(
                            ctx, center: CGPoint(x: size.width * 0.82, y: size.height * 0.74 + sin(wave * 2 * .pi) * 3),
                            radius: 18, cheer: bloomed ? 0.48 : 0.10, wave: wave, surprised: wilted ? 0.45 : 0
                        )
                        if bloomed && bloomP > 0.65 {
                            let t = wave * 2 * .pi
                            let bx = cx - 38 + sin(t) * 26
                            let byf = by - 76 + sin(t * 2) * 10
                            SproutSceneRenderer.drawMiniButterfly(ctx, center: CGPoint(x: bx, y: byf), radius: 8, flap: sin(wave * 16 * .pi))
                            SproutSceneRenderer.drawFourPointStar(ctx, center: CGPoint(x: cx + 34, y: by - 82), radius: 5.5 + 2 * sin(wave * 4 * .pi), color: EyeStyle.Game.Sprout.skySunWarm)
                        } else if wilted {
                            let vp = (wave * 0.7 + 0.15).truncatingRemainder(dividingBy: 0.9)
                            SproutSceneRenderer.drawEvaporationVapor(ctx, origin: CGPoint(x: cx, y: by - 46), phase: vp)
                        }
                    }
                    .frame(width: 216, height: 114)

                    VStack(spacing: 0) {
                        VStack(spacing: 4) {
                            Text(growthMessage)
                                .font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.Game.Sprout.soilDark)
                                .multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 14).padding(.vertical, 12)
                        .background(EyeStyle.Game.Sprout.cardCream, in: RoundedRectangle(cornerRadius: EyeStyle.radiusMedium, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: EyeStyle.radiusMedium, style: .continuous)
                                .strokeBorder(EyeStyle.Game.Sprout.potHighlight.opacity(0.32), lineWidth: 0.8)
                        }
                        .padding(10)
                        if report.level == "LOW" {
                            Text("我完成了\(shortName)，你也来试试？")
                                .font(EyeStyle.caption)
                                .foregroundStyle(EyeStyle.Game.Sprout.cloudWhite.opacity(0.94))
                                .padding(.bottom, 10)
                        }
                    }
                    .background(
                        LinearGradient(colors: [EyeStyle.Game.Sprout.soilDark, EyeStyle.Game.Sprout.cardSoilBase], startPoint: .top, endPoint: .bottom),
                        in: RoundedRectangle(cornerRadius: EyeStyle.radiusLarge, style: .continuous)
                    )
                    .overlay {
                        RoundedRectangle(cornerRadius: EyeStyle.radiusLarge, style: .continuous)
                            .strokeBorder(EyeStyle.Game.Sprout.potHighlight.opacity(0.35), lineWidth: 1)
                    }
                }
                .padding(.horizontal, 18).padding(.vertical, 16)
            }
        }
        .onAppear { appearAt = Date() }
        .clipShape(RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: EyeStyle.radiusHero, style: .continuous)
                .strokeBorder(EyeStyle.Game.Sprout.skySunWarm.opacity(0.55), lineWidth: 1.2)
        }
    }
}

/// 与安卓共用两张原画。单独调整湖岸高度，避免花盆或结算画面悬在水上。
enum GameLandscape {
    case lake, bank, approach, bloom, forest

    private static let day = UIImage(named: "game_sprout_lake.jpg")
    private static let night = UIImage(named: "game_moon_forest.jpg")

    func draw(_ ctx: GraphicsContext, size: CGSize) {
        let w = size.width, h = size.height
        guard w > 0, h > 0 else { return }
        let frame = Path(CGRect(origin: .zero, size: size))
        guard let source = self == .forest ? Self.night : Self.day else {
            ctx.fill(frame, with: .color(self == .forest ? EyeStyle.Game.Firefly.skyTop : EyeStyle.Game.Sprout.skySceneTop))
            return
        }
        let image = ctx.resolve(Image(uiImage: source).renderingMode(.original))
        let fraction = min(1, max(self == .forest ? 0.86 : 0.72, w * source.size.height / (h * source.size.width)))
        let width = w / fraction
        let x = (w - width) / 2
        let shore: CGFloat = self == .bank ? 0.62 : (self == .bloom ? 0.47 : 0.72)
        var layer = ctx
        layer.clip(to: frame)
        if shore == 0.72 {
            layer.draw(image, in: CGRect(x: x, y: 0, width: width, height: h))
        } else {
            let boundary = (h * shore).rounded()
            var upper = layer
            upper.clip(to: Path(CGRect(x: 0, y: 0, width: w, height: boundary)))
            upper.draw(image, in: CGRect(x: x, y: 0, width: width, height: boundary / 0.72))
            var lower = layer
            lower.clip(to: Path(CGRect(x: 0, y: boundary, width: w, height: h - boundary)))
            let groundHeight = (h - boundary) / 0.28
            lower.draw(image, in: CGRect(x: x, y: h - groundHeight, width: width, height: groundHeight))
        }
        if self == .approach {
            // 沿山脊铺一层浅雾，避免在视标附近形成亮暗圆斑。
            let mist = EyeStyle.Game.Sprout.skyHorizonMist
            ctx.fill(frame, with: .linearGradient(Gradient(stops: [
                .init(color: mist.opacity(0), location: 0),
                .init(color: mist.opacity(0.2), location: 0.24),
                .init(color: mist.opacity(0.5), location: 0.36),
                .init(color: mist.opacity(0.46), location: 0.48),
                .init(color: mist.opacity(0), location: 0.62),
            ]), startPoint: .zero, endPoint: CGPoint(x: 0, y: h)))
            ctx.fill(frame, with: .linearGradient(Gradient(stops: [
                .init(color: .clear, location: 0.67),
                .init(color: EyeStyle.Game.Sprout.glassSurface.opacity(0.62), location: 0.77),
                .init(color: EyeStyle.Game.Sprout.grassDeep.opacity(0.4), location: 1),
            ]), startPoint: .zero, endPoint: CGPoint(x: 0, y: h)))
        } else if self != .forest {
            ctx.fill(frame, with: .linearGradient(Gradient(stops: [
                .init(color: EyeStyle.Game.Sprout.glassSurface.opacity(0.27), location: 0),
                .init(color: .clear, location: 0.26), .init(color: .clear, location: 0.64),
                .init(color: EyeStyle.Game.Sprout.grassDeep.opacity(0.36), location: 1),
            ]), startPoint: .zero, endPoint: CGPoint(x: 0, y: h)))
        }
    }
}

/// 绘制小芽、水滴以及随作答变化的浇水与蒸发动画。
enum SproutSceneRenderer {
    static func drawWateringStage(
        _ ctx: GraphicsContext, size: CGSize, mode: SproutBackdropMode, wave: CGFloat,
        growthStage: Int, wilted: Bool, waterPhase wt: CGFloat, evapPhase et: CGFloat,
        levelUpPhase lt: CGFloat = 1, streak: Int = 0
    ) {
        let cw = size.width, ch = size.height
        let isClean = mode == .clean
        drawBackdrop(ctx, size: size, mode: mode, wave: wave)
        let plantBounce: CGFloat = (wt >= 0.40 && wt <= 0.96)
            ? {
                let u = (wt - 0.40) / 0.56
                return 1 + 0.18 * sin(u * .pi) + 0.05 * sin(u * 3 * .pi) * (1 - u)
            }()
            : 1
        let wiltShake: CGFloat = et < 0.85 ? sin(et * 6 * .pi) * (1 - et) * 7 : 0
        let dynamicWilt: CGFloat = {
            if et < 0.95 { return min(1, sin(et * .pi) * 0.55 + (wilted ? 0.45 : 0)) }
            return wilted ? 0.85 : 0
        }()
        let moistness: CGFloat = (wt >= 0.38 && wt <= 0.98) ? sin(((wt - 0.38) / 0.60) * .pi) : 0.20
        let sproutCenter = CGPoint(x: cw * (isClean ? 0.50 : 0.32) + wiltShake, y: ch * 0.86)
        let sproutScale = min(max(min(cw, ch) / 302, 0.82), 1.32)
        let mascotCenter = CGPoint(x: cw * 0.78, y: ch * 0.787 + sin(wave * 2 * .pi) * 3)

        if isClean {
            drawLakeIslandSprout(ctx, center: sproutCenter, scale: sproutScale, growthStage: growthStage, wilted: wilted, wave: wave, bounce: plantBounce, wiltAmount: dynamicWilt, moistness: moistness)
        } else {
            drawPottedSprout(ctx, center: sproutCenter, scale: sproutScale, growthStage: growthStage, wilted: wilted, wave: wave, bounce: plantBounce, wiltAmount: dynamicWilt, moistness: moistness)
            let cheerJump: CGFloat = wt < 0.68 ? sin((wt / 0.68) * .pi) : 0
            let surpriseAmt: CGFloat = et < 0.85 ? sin((et / 0.85) * .pi) : 0
            drawDropletMascot(
                ctx,
                center: CGPoint(x: mascotCenter.x - cheerJump * 11, y: mascotCenter.y - cheerJump * 18),
                radius: min(cw, ch) * 0.094,
                cheer: cheerJump,
                wave: wave,
                surprised: surpriseAmt
            )
        }

        // 1. 答对电影级浇水喷泉 + 弧形水帘 + 水花涟漪 + 5 颗金白星光
        if wt < 0.99 {
            let targetSoil = CGPoint(x: sproutCenter.x, y: sproutCenter.y - 24 * sproutScale)
            if isClean {
                let fallT = min(max(wt / 0.52, 0), 1)
                if wt < 0.55 {
                    let dy = sproutCenter.y - 72 + fallT * fallT * 50
                    var tail = Path()
                    tail.move(to: CGPoint(x: sproutCenter.x, y: dy - 22))
                    tail.addLine(to: CGPoint(x: sproutCenter.x, y: dy))
                    ctx.stroke(tail, with: .linearGradient(Gradient(colors: [.clear, EyeStyle.Game.Sprout.dropLight.opacity(0.7)]),
                                                           startPoint: CGPoint(x: sproutCenter.x, y: dy - 22), endPoint: CGPoint(x: sproutCenter.x, y: dy)),
                               style: StrokeStyle(lineWidth: 4, lineCap: .round))
                    drawWaterDrop(ctx, center: CGPoint(x: sproutCenter.x, y: dy), radius: 10 * (1 - fallT * 0.22))
                }
            } else {
                let startPt = CGPoint(x: mascotCenter.x - 16, y: mascotCenter.y - 24)
                let ctrlPt = CGPoint(x: (startPt.x + targetSoil.x) * 0.5, y: min(startPt.y, targetSoil.y) - 62)
                if wt >= 0.04 && wt <= 0.58 {
                    let ra = Double(sin(((wt - 0.04) / 0.54) * .pi)) * 0.45
                    var arc = Path()
                    arc.move(to: startPt)
                    arc.addQuadCurve(to: targetSoil, control: ctrlPt)
                    ctx.stroke(arc, with: .color(EyeStyle.Game.Sprout.dropLight.opacity(ra)), style: StrokeStyle(lineWidth: 3.2, lineCap: .round))
                }
                for i in 0..<6 {
                    let localT = min(max((wt - CGFloat(i) * 0.055) / 0.46, 0), 1)
                    if localT > 0.01 && localT < 0.99 {
                        let inv = 1 - localT
                        let px = inv * inv * startPt.x + 2 * inv * localT * ctrlPt.x + localT * localT * targetSoil.x
                        let py = inv * inv * startPt.y + 2 * inv * localT * ctrlPt.y + localT * localT * targetSoil.y
                        let prevT = max(0, localT - 0.08)
                        let pinv = 1 - prevT
                        let ppx = pinv * pinv * startPt.x + 2 * pinv * prevT * ctrlPt.x + prevT * prevT * targetSoil.x
                        let ppy = pinv * pinv * startPt.y + 2 * pinv * prevT * ctrlPt.y + prevT * prevT * targetSoil.y
                        var trail = Path()
                        trail.move(to: CGPoint(x: ppx, y: ppy))
                        trail.addLine(to: CGPoint(x: px, y: py))
                        ctx.stroke(trail, with: .color(EyeStyle.Game.Sprout.dropLight.opacity(0.78)), style: StrokeStyle(lineWidth: 4.6, lineCap: .round))
                        drawWaterDrop(ctx, center: CGPoint(x: px, y: py), radius: 7.6 - CGFloat(i) * 0.48)
                    }
                }
            }
            if wt >= 0.38 && wt <= 0.98 {
                let sp = min(max((wt - 0.38) / 0.60, 0), 1)
                let alpha = Double(max(0, 1 - sp))
                for ring in 0..<2 {
                    let rr = 10 + sp * (40 + CGFloat(ring) * 20)
                    ctx.stroke(Path(ellipseIn: CGRect(x: targetSoil.x - rr, y: targetSoil.y + 12 - rr * 0.34, width: rr * 2, height: rr * 0.68)),
                               with: .color(EyeStyle.Game.Sprout.dropLight.opacity(alpha * (0.88 - Double(ring) * 0.3))), lineWidth: 2.4)
                }
                for k in 0..<10 {
                    let angle = -CGFloat.pi * (0.08 + CGFloat(k) * 0.092)
                    let dist = 10 + sp * 46
                    let sx = targetSoil.x + cos(angle) * dist
                    let sy = targetSoil.y + sin(angle) * dist + sp * sp * 20
                    let sr = 3.4 * (1 - sp * 0.45)
                    let dropCol = (streak >= 3 && k % 3 == 0) ? EyeStyle.Game.Sprout.comboGold : EyeStyle.Game.Sprout.dropLight
                    ctx.fill(Path(ellipseIn: CGRect(x: sx - sr, y: sy - sr, width: sr * 2, height: sr * 2)),
                             with: .color(dropCol.opacity(alpha * 0.95)))
                }
                let starA = sin(sp * .pi)
                let stars: [(CGFloat, CGFloat, Color)] = [
                    (-38, -34, EyeStyle.Game.Sprout.daisyCenter),
                    (38, -44, EyeStyle.Game.Sprout.cloudWhite),
                    (-22, -68, EyeStyle.Game.Sprout.dropLight),
                    (26, -18, EyeStyle.Game.Sprout.daisyCenter),
                    (0, -78, EyeStyle.Game.Sprout.comboGold),
                ]
                for (dx, dy, col) in stars {
                    drawFourPointStar(ctx, center: CGPoint(x: targetSoil.x + dx, y: targetSoil.y + dy - sp * 14),
                                      radius: 7.8 * starA, color: col.opacity(Double(starA)))
                }
            }
        } else if isClean {
            let dc = CGPoint(x: sproutCenter.x, y: sproutCenter.y - 56 + sin(wave * 2 * .pi) * 3.5)
            ctx.fill(Path(ellipseIn: CGRect(x: dc.x - 18, y: dc.y - 18, width: 36, height: 36)),
                     with: .radialGradient(Gradient(colors: [EyeStyle.Game.Sprout.dropLight.opacity(0.42), .clear]), center: dc, startRadius: 0, endRadius: 18))
            drawWaterDrop(ctx, center: dc, radius: 9.2)
        }

        // 1b. 成长升阶专属光环与花瓣礼花
        if lt >= 0.01 && lt <= 0.98 {
            let la = Double(sin(lt * .pi))
            let ringR = 18 + lt * 58
            let rc = CGPoint(x: sproutCenter.x, y: sproutCenter.y - 34)
            ctx.stroke(Path(ellipseIn: CGRect(x: rc.x - ringR, y: rc.y - ringR, width: ringR * 2, height: ringR * 2)),
                       with: .color(EyeStyle.Game.Sprout.comboGold.opacity(la * 0.55)), lineWidth: 2.2)
            for p in 0..<6 {
                let ang = CGFloat(p) * (.pi / 3) + lt * 1.1
                let px = rc.x + cos(ang) * ringR * 0.85
                let py = rc.y + sin(ang) * ringR * 0.65 - lt * 18
                let col = (p % 2 == 0) ? EyeStyle.Game.Sprout.daisyPetal : EyeStyle.Game.Sprout.leafHighlight
                ctx.fill(Path(ellipseIn: CGRect(x: px - 3.2, y: py - 3.2, width: 6.4, height: 6.4)), with: .color(col.opacity(la * 0.9)))
            }
        }

        // 2. 答错/跳过：自然错落水滴蒸发白雾
        if et < 0.99 {
            drawEvaporationVapor(ctx, origin: CGPoint(x: sproutCenter.x, y: sproutCenter.y - 44), phase: et)
        }
    }

    static func drawBackdrop(_ ctx: GraphicsContext, size: CGSize, mode: SproutBackdropMode, wave: CGFloat, scene: GameLandscape = .lake) {
        let w = size.width, h = size.height
        if mode == .clean {
            ctx.fill(Path(CGRect(origin: .zero, size: size)),
                     with: .linearGradient(Gradient(stops: [
                        .init(color: EyeStyle.Game.Sprout.skyCleanTop, location: 0),
                        .init(color: EyeStyle.Game.Sprout.skyCleanMid, location: 0.42),
                        .init(color: EyeStyle.Game.Sprout.skyCleanGlow, location: 0.66),
                        .init(color: EyeStyle.Game.Sprout.lakeTop, location: 1),
                     ]), startPoint: .zero, endPoint: CGPoint(x: 0, y: h)))
            let horizon = h * 0.72
            var hill = Path()
            hill.move(to: CGPoint(x: 0, y: horizon))
            hill.addQuadCurve(to: CGPoint(x: w * 0.34, y: horizon - h * 0.01), control: CGPoint(x: w * 0.16, y: horizon - h * 0.085))
            hill.addQuadCurve(to: CGPoint(x: w * 0.78, y: horizon - h * 0.095), control: CGPoint(x: w * 0.56, y: horizon - h * 0.035))
            hill.addQuadCurve(to: CGPoint(x: w, y: horizon - h * 0.02), control: CGPoint(x: w * 0.92, y: horizon - h * 0.06))
            hill.addLine(to: CGPoint(x: w, y: horizon))
            hill.closeSubpath()
            ctx.fill(hill, with: .linearGradient(Gradient(colors: [EyeStyle.Game.Sprout.mountainFar.opacity(0.42), EyeStyle.Game.Sprout.mountainMist.opacity(0.26)]),
                                                 startPoint: CGPoint(x: 0, y: horizon - h * 0.10), endPoint: CGPoint(x: 0, y: horizon)))
            ctx.fill(Path(CGRect(x: 0, y: horizon, width: w, height: h - horizon)),
                     with: .linearGradient(Gradient(stops: [
                        .init(color: EyeStyle.Game.Sprout.mountainMist.opacity(0.62), location: 0),
                        .init(color: EyeStyle.Game.Sprout.lakeTop.opacity(0.74), location: 0.18),
                        .init(color: EyeStyle.Game.Sprout.lakeDeep.opacity(0.90), location: 1),
                     ]), startPoint: CGPoint(x: 0, y: horizon), endPoint: CGPoint(x: 0, y: h)))
            for i in 0..<4 {
                let ry = horizon + (h - horizon) * (0.20 + CGFloat(i) * 0.21)
                let rx = w * (0.5 + sin((wave + CGFloat(i) * 0.27) * 2 * .pi) * 0.032)
                var line = Path()
                line.move(to: CGPoint(x: rx - w * (0.28 - CGFloat(i) * 0.045), y: ry))
                line.addLine(to: CGPoint(x: rx + w * (0.28 - CGFloat(i) * 0.045), y: ry))
                ctx.stroke(line, with: .color(EyeStyle.Game.Sprout.lakeRipple.opacity(0.52 - Double(i) * 0.10)), style: StrokeStyle(lineWidth: 2, lineCap: .round))
            }
            return
        }

        scene.draw(ctx, size: size)
    }

    static func drawLakeIslandSprout(
        _ ctx: GraphicsContext, center: CGPoint, scale s: CGFloat, growthStage: Int, wilted: Bool, wave: CGFloat,
        bounce: CGFloat = 1, wiltAmount: CGFloat? = nil, moistness: CGFloat = 0, bloomProgress: CGFloat = 1
    ) {
        let wAmt = wiltAmount ?? (wilted ? 1 : 0)
        for i in 0..<2 {
            let rx = (29 + CGFloat(i) * 8 + sin(wave * 2 * .pi) * 1.75) * s
            let ry = (7 + CGFloat(i) * 2.8) * s
            let ring = CGRect(x: center.x - rx, y: center.y + 3 * s - ry, width: 2 * rx, height: 2 * ry)
            ctx.stroke(Path(ellipseIn: ring), with: .color(Garden.lakeRipple.opacity(0.62 - Double(i) * 0.26)),
                       lineWidth: (1.5 - CGFloat(i) * 0.5) * s)
        }
        drawSproutBank(ctx, center: center, s: s, moistness: moistness, wilt: wAmt, island: true)
        drawPlant(ctx, base: CGPoint(x: center.x, y: center.y - 2 * s), s: s * bounce, growthStage: growthStage, wilted: wilted, wave: wave, wiltAmount: wAmt, bloomProgress: bloomProgress)
    }

    private typealias Garden = EyeStyle.Game.Sprout

    // 仅在绘本素材的两种已有令牌之间过渡，跟随浇水和萎蔫进度。
    private static func gardenTone(_ dry: Color, _ wet: Color, _ t: CGFloat) -> Color {
        if t <= 0 { return dry }
        if t >= 1 { return wet }
        guard let a = dry.cgColor?.components, let b = wet.cgColor?.components,
              a.count >= 3, b.count >= 3 else { return t < 0.5 ? dry : wet }
        func channel(_ i: Int) -> Double { Double(a[i] + (b[i] - a[i]) * t) }
        return Color(red: channel(0), green: channel(1), blue: channel(2))
    }

    private static func gardenOval(_ p: CGPoint, _ rx: CGFloat, _ ry: CGFloat) -> Path {
        Path(ellipseIn: CGRect(x: p.x - rx, y: p.y - ry, width: 2 * rx, height: 2 * ry))
    }

    private static func drawSproutShadow(_ ctx: GraphicsContext, _ c: CGPoint, _ r: CGFloat, _ alpha: Double) {
        let color = Garden.soilMoist
        let fade = GraphicsContext.Shading.linearGradient(Gradient(stops: [
            .init(color: color.opacity(0), location: 0),
            .init(color: color.opacity(alpha), location: 0.42),
            .init(color: color.opacity(0), location: 1),
        ]), startPoint: CGPoint(x: c.x - r, y: c.y), endPoint: CGPoint(x: c.x + r, y: c.y))
        ctx.fill(gardenOval(c, r, r * 0.21), with: fade)
        ctx.fill(gardenOval(CGPoint(x: c.x - r * 0.06, y: c.y), r * 0.66, r * 0.125), with: fade)
    }

    private static func drawGardenSoil(_ ctx: GraphicsContext, center: CGPoint, rx: CGFloat, ry: CGFloat, moistness: CGFloat) {
        let clay = gardenTone(Garden.potBody, Garden.soilDark, moistness)
        let earth = gardenTone(Garden.soilDark, Garden.soilMoist, moistness)
        let light = CGPoint(x: center.x - rx * 0.34, y: center.y - ry * 0.5)
        ctx.fill(gardenOval(center, rx, ry), with: .radialGradient(
            Gradient(colors: [clay, earth, Garden.soilMoist]), center: light, startRadius: 0, endRadius: rx * 1.20))
        let glint = gardenTone(Garden.potHighlight, Garden.lakeRipple, moistness).opacity(0.62)
        for i in 0...8 {
            let x = center.x + CGFloat(i - 4) * rx * 0.20
            let y = center.y + CGFloat((i * 5 % 7) - 3) * ry * 0.16
            let r = (0.041 + CGFloat(i % 3) * 0.013) * rx
            let dark = CGPoint(x: x, y: y + r * 0.25)
            let lit = CGPoint(x: x - r * 0.275, y: y - r * 0.23)
            ctx.fill(gardenOval(dark, r, 0.55 * r), with: .color(Garden.soilMoist.opacity(0.7)))
            ctx.fill(gardenOval(lit, 0.725 * r, 0.41 * r), with: .color(glint))
        }
    }

    private static func drawSproutBank(_ ctx: GraphicsContext, center: CGPoint, s: CGFloat, moistness: CGFloat, wilt: CGFloat, island: Bool) {
        let rx = (island ? 24 : 32) * s
        let moss = gardenTone(Garden.grassDeep, Garden.leafWiltDeep, wilt)
        let light = gardenTone(Garden.mossHighlight, Garden.leafWilt, wilt)
        drawSproutShadow(ctx, CGPoint(x: center.x + rx * 0.13, y: center.y + 3 * s), rx * 1.32, 0.42)
        let ground = CGPoint(x: center.x, y: center.y + 0.6 * s)
        ctx.fill(gardenOval(ground, rx, 6.6 * s), with: .linearGradient(
            Gradient(colors: [moss, Garden.soilDark, Garden.soilMoist]),
            startPoint: CGPoint(x: center.x, y: center.y - 5 * s), endPoint: CGPoint(x: center.x, y: center.y + 7 * s)))
        drawGardenSoil(ctx, center: CGPoint(x: center.x, y: center.y - 2 * s), rx: rx * 0.87, ry: 6.5 * s, moistness: moistness)
        // 两边的苔团向外延伸，保留土丘中央的发芽点。
        for i in 0...9 {
            let t = (CGFloat(i) - 4.5) / 4.5
            let r = rx * (0.14 + CGFloat(i * 3 % 4) * 0.025)
            let c = CGPoint(x: center.x + rx * t, y: center.y + (5.1 - 4 * t * t) * s)
            func point(_ u: CGFloat, _ v: CGFloat) -> CGPoint { CGPoint(x: c.x + r * u, y: c.y + r * v) }
            ctx.fill(gardenOval(point(0, -0.07), r, r * 0.5), with: .linearGradient(
                Gradient(colors: [light, moss, Garden.soilDark]), startPoint: point(0, -0.78), endPoint: point(0, 1)))
            if i == 1 || i == 7 || i == 9 {
                var tuft = Path()
                tuft.move(to: c)
                tuft.addQuadCurve(to: point(-1, -1.55), control: point(-1.1, -0.6))
                tuft.addQuadCurve(to: point(0, -0.45), control: point(-0.3, -1.3))
                tuft.addQuadCurve(to: point(0.83, -1.2), control: point(0, -1))
                tuft.addQuadCurve(to: c, control: point(0.64, -0.3))
                ctx.fill(tuft, with: .linearGradient(Gradient(colors: [light, moss]), startPoint: point(0, -1.4), endPoint: c))
            }
        }
    }

    static func drawPottedSprout(
        _ ctx: GraphicsContext, center: CGPoint, scale s: CGFloat, growthStage: Int, wilted: Bool, wave: CGFloat,
        showPot: Bool = true, bounce: CGFloat = 1, wiltAmount: CGFloat? = nil, moistness: CGFloat = 0, bloomProgress: CGFloat = 1
    ) {
        let wAmt = wiltAmount ?? (wilted ? 1 : 0)
        if showPot {
            let x = center.x, y = center.y - 38 * s
            func point(_ u: CGFloat, _ v: CGFloat) -> CGPoint { CGPoint(x: x + s * u, y: y + s * v) }
            drawSproutShadow(ctx, point(5, 39.4), 34 * s, 0.40)
            let clay = GraphicsContext.Shading.linearGradient(Gradient(stops: [
                .init(color: Garden.potBody, location: 0),
                .init(color: Garden.potHighlight, location: 0.19),
                .init(color: Garden.butterflyAccent, location: 0.34),
                .init(color: Garden.potRim, location: 0.56),
                .init(color: Garden.potBody, location: 0.80),
                .init(color: Garden.soilDark, location: 0.94),
                .init(color: Garden.potRim, location: 1),
            ]), startPoint: point(-26, 0), endPoint: point(26, 0))
            var body = Path()
            body.move(to: point(-22, 6))
            body.addLine(to: point(22, 6))
            body.addLine(to: point(17, 34))
            body.addCurve(to: point(-17, 34), control1: point(16, 41), control2: point(-16, 41))
            body.closeSubpath()
            ctx.fill(body, with: clay)
            func arc(_ half: CGFloat, _ h: CGFloat, _ dip: CGFloat) -> Path {
                var path = Path()
                path.move(to: point(-half, h))
                path.addQuadCurve(to: point(half, h), control: point(0, h + 2 * dip))
                return path
            }
            ctx.stroke(arc(21, 9.6, 6), with: .color(Garden.soilDark.opacity(0.38)), lineWidth: 4.3 * s)
            ctx.stroke(arc(17.3, 32, 4.1), with: .color(Garden.soilDark.opacity(0.34)), lineWidth: 1.5 * s)
            var hl = Path()
            hl.move(to: point(-15, 17))
            hl.addLine(to: point(-13, 29))
            ctx.stroke(hl, with: .color(Garden.skySunWarm.opacity(0.52)), style: StrokeStyle(lineWidth: 2.4 * s, lineCap: .round))
            for i in 0...4 {
                let a = (CGFloat(i) * 0.4 - 0.5) * .pi
                let c = point(-1.5 + cos(a) * 2.85, 25.5 + sin(a) * 2.85)
                ctx.fill(gardenOval(c, 1.95 * s, 1.95 * s), with: .color(Garden.cardCream.opacity(0.84)))
            }
            ctx.fill(gardenOval(point(-1.5, 25.5), 1.8 * s, 1.8 * s), with: .color(Garden.daisyCenter))
            var rim = Path()
            rim.move(to: point(-26, 0))
            rim.addLine(to: point(26, 0))
            rim.addLine(to: point(25.5, 7))
            rim.addCurve(to: point(-25.5, 7), control1: point(25, 17), control2: point(-25, 17))
            rim.closeSubpath()
            ctx.fill(rim, with: clay)
            ctx.fill(gardenOval(point(0, 0), 26 * s, 6.7 * s), with: .linearGradient(
                Gradient(colors: [Garden.potHighlight, Garden.butterflyWing, Garden.potRim]),
                startPoint: point(-26, 0), endPoint: point(26, 0)))
            drawGardenSoil(ctx, center: point(0, 0), rx: 22.8 * s, ry: 4.8 * s, moistness: moistness)
            ctx.stroke(arc(23, 3.4, 5.4), with: .color(Garden.skySunWarm.opacity(0.40)), lineWidth: 1.1 * s)
        } else {
            drawSproutBank(ctx, center: center, s: s, moistness: moistness, wilt: wAmt, island: false)
        }
        let base = CGPoint(x: center.x, y: center.y - (showPot ? 38 : 4) * s)
        drawPlant(ctx, base: base, s: s * bounce, growthStage: growthStage, wilted: wilted, wave: wave, wiltAmount: wAmt, bloomProgress: bloomProgress)
    }

    static func drawPlant(
        _ ctx: GraphicsContext, base: CGPoint, s: CGFloat, growthStage: Int, wilted: Bool, wave: CGFloat,
        wiltAmount: CGFloat? = nil, bloomProgress: CGFloat = 1
    ) {
        let wAmt = min(max(wiltAmount ?? (wilted ? 1 : 0), 0), 1)
        let sway = sin(wave * 2 * .pi) * (2.6 * (1 - wAmt * 0.5)) * s
        let stemH = (24 + CGFloat(growthStage) * 7.8) * s * (1 - 0.22 * wAmt)
        let bend = sway + 12.5 * wAmt * s
        let top = CGPoint(x: base.x + bend, y: base.y - stemH)
        let leafLight = gardenTone(Garden.leafHighlight, Garden.leafWilt, wAmt)
        let leafPrimary = gardenTone(Garden.leafBright, Garden.leafWilt, wAmt)
        let leafSecondary = gardenTone(Garden.grassDeep, Garden.leafWiltDeep, wAmt)
        var stem = Path()
        stem.move(to: base)
        stem.addQuadCurve(to: top, control: CGPoint(x: base.x + bend * 0.32, y: base.y - stemH * 0.52))
        ctx.stroke(stem, with: .color(leafSecondary), style: StrokeStyle(lineWidth: 4.9 * s, lineCap: .round))
        ctx.stroke(stem, with: .linearGradient(Gradient(colors: [leafLight, leafPrimary, leafSecondary]),
            startPoint: top, endPoint: base), style: StrokeStyle(lineWidth: 3.2 * s, lineCap: .round))
        let foot = CGPoint(x: base.x + 0.5 * s, y: base.y + 1.3 * s)
        ctx.fill(gardenOval(foot, 4.5 * s, 1.3 * s), with: .color(Garden.soilMoist.opacity(0.55)))

        let leafLen = (17.5 + CGFloat(growthStage) * 2.4) * s
        let droop = (-9.0 + 19.5 * wAmt) * s
        let joint = CGPoint(x: top.x, y: top.y + 4 * s)
        drawLeaf(ctx, anchor: joint, dx: -leafLen, dy: droop, width: 10.2 * s, topColor: leafLight, midColor: leafPrimary, vein: leafSecondary, showDew: wAmt < 0.25)
        drawLeaf(ctx, anchor: joint, dx: leafLen, dy: droop * 1.20, width: 10.2 * s, topColor: leafLight, midColor: leafPrimary, vein: leafSecondary, showDew: false)
        if growthStage >= 2 {
            let mid = CGPoint(x: base.x + bend * 0.45, y: base.y - stemH * 0.46)
            drawLeaf(ctx, anchor: mid, dx: -leafLen * 0.86, dy: droop * 0.78, width: 8.2 * s, topColor: leafLight, midColor: leafPrimary, vein: leafSecondary, showDew: false)
            drawLeaf(ctx, anchor: mid, dx: leafLen * 0.86, dy: droop * 0.50, width: 8.2 * s, topColor: leafLight, midColor: leafPrimary, vein: leafSecondary, showDew: wAmt < 0.25)
        }
        if growthStage == 3 && wAmt < 0.4 {
            let budC = CGPoint(x: top.x, y: top.y - 5.5 * s)
            let r0 = 6.2 * s, r1 = 6.6 * s * bloomProgress, r2 = 4.2 * s * bloomProgress
            ctx.fill(Path(ellipseIn: CGRect(x: budC.x - r0, y: budC.y + 2.5 * s - r0, width: r0 * 2, height: r0 * 2)), with: .color(EyeStyle.Game.Sprout.leafMid))
            ctx.fill(Path(ellipseIn: CGRect(x: budC.x - r1, y: budC.y - r1, width: r1 * 2, height: r1 * 2)), with: .color(EyeStyle.Game.Sprout.daisyCenter))
            ctx.fill(Path(ellipseIn: CGRect(x: budC.x - r2, y: budC.y - 3.6 * s - r2, width: r2 * 2, height: r2 * 2)), with: .color(EyeStyle.Game.Sprout.daisyPetal))
        } else if growthStage >= 4 && wAmt < 0.4 {
            let bp = min(max(bloomProgress, 0.25), 1)
            let fc = CGPoint(x: top.x, y: top.y - 11 * s)
            let petalW = 6.2 * s * bp, petalH = 14.2 * s * bp, petalDist = 11.5 * s * bp
            for i in 0..<12 {
                let layerIndex = (i % 6) * 2 + i / 6
                let deg = Double(layerIndex) * 30.0 + Double(1 - bp) * 24.0
                Cartoon.rotated(ctx, deg, around: fc) { layer in
                    let sr = CGRect(x: fc.x - petalW * 0.52, y: fc.y - petalDist - petalH * 0.46 + 1.2 * s, width: petalW * 1.04, height: petalH)
                    layer.fill(Path(ellipseIn: sr), with: .color(EyeStyle.Game.Sprout.skyHorizonMist.opacity(0.68)))
                    let pr = CGRect(x: fc.x - petalW * 0.5, y: fc.y - petalDist - petalH * 0.5, width: petalW, height: petalH)
                    layer.fill(Path(ellipseIn: pr), with: .linearGradient(Gradient(colors: [Garden.daisyPetal, Garden.cardCream, Garden.butterflyWing]),
                                                                          startPoint: CGPoint(x: fc.x, y: pr.minY), endPoint: CGPoint(x: fc.x, y: fc.y)))
                }
            }
            let cr = 8.4 * s * bp
            ctx.fill(Path(ellipseIn: CGRect(x: fc.x - cr, y: fc.y - cr, width: cr * 2, height: cr * 2)),
                     with: .radialGradient(Gradient(stops: [
                        .init(color: EyeStyle.Game.Sprout.skySunWarm, location: 0),
                        .init(color: EyeStyle.Game.Sprout.daisyCenter, location: 0.48),
                        .init(color: EyeStyle.Game.Sprout.comboGold, location: 1),
                     ]), center: CGPoint(x: fc.x - 2 * s, y: fc.y - 2 * s), startRadius: 0, endRadius: 9.2 * s * bp))
            for i in 0...8 {
                let a = CGFloat(i) * (2 * CGFloat.pi / 9)
                let span = 5.8 * s * bp
                let grain = CGPoint(x: fc.x + cos(a) * span, y: fc.y + sin(a) * span)
                let r = 0.86 * s * bp
                ctx.fill(gardenOval(grain, r, r), with: .color(i < 5 ? Garden.blurAmber : Garden.skySunWarm))
            }
            let hr = 1.7 * s * bp
            let highlight = CGPoint(x: fc.x - 2 * s * bp, y: fc.y - 2 * s * bp)
            ctx.fill(gardenOval(highlight, hr, hr), with: .color(Garden.cloudWhite.opacity(0.74)))
        }
    }

    private static func drawLeaf(_ ctx: GraphicsContext, anchor: CGPoint, dx: CGFloat, dy: CGFloat, width: CGFloat, topColor: Color, midColor: Color, vein: Color, showDew: Bool) {
        // 以叶柄到叶尖的连线为基准，萎蔫时保留叶片厚度和叶脉。
        func point(_ t: CGFloat, _ h: CGFloat) -> CGPoint {
            CGPoint(x: anchor.x + dx * t, y: anchor.y + dy * t + width * h)
        }
        let tip = point(1, -0.09)
        let ridge = point(0.48, -0.33)
        var leaf = Path()
        leaf.move(to: anchor)
        leaf.addCurve(to: tip, control1: point(0.20, -1.03), control2: point(0.67, -1.08))
        leaf.addCurve(to: anchor, control1: point(0.76, 0.75), control2: point(0.29, 0.84))
        leaf.closeSubpath()
        ctx.fill(leaf, with: .linearGradient(Gradient(colors: [vein, midColor, topColor]), startPoint: anchor, endPoint: tip))
        var fold = Path()
        fold.move(to: anchor)
        fold.addQuadCurve(to: tip, control: ridge)
        fold.addCurve(to: anchor, control1: point(0.76, 0.75), control2: point(0.29, 0.84))
        ctx.fill(fold, with: .linearGradient(Gradient(colors: [vein, vein.opacity(0.34)]), startPoint: anchor, endPoint: tip))
        ctx.stroke(leaf, with: .color(vein.opacity(0.62)), lineWidth: width * 0.085)
        var ribs = Path()
        ribs.move(to: anchor)
        ribs.addQuadCurve(to: tip, control: ridge)
        for i in 0...1 {
            let t = 0.28 + CGFloat(i) * 0.25
            ribs.move(to: point(t + 0.13, -0.63))
            ribs.addLine(to: point(t, -0.16))
            ribs.addLine(to: point(t + 0.20, 0.28))
        }
        ctx.stroke(ribs, with: .color(Garden.skySunWarm.opacity(0.60)), style: StrokeStyle(lineWidth: width * 0.085, lineCap: .round))
        if showDew {
            let dew = point(0.64, -0.42)
            let r = width * 0.23
            let dropShadow = CGPoint(x: dew.x + 0.22 * r, y: dew.y + 0.38 * r)
            let light = CGPoint(x: dew.x - 0.3 * r, y: dew.y - 0.3 * r)
            ctx.fill(gardenOval(dropShadow, r, r), with: .color(vein.opacity(0.55)))
            ctx.fill(gardenOval(dew, r, r), with: .radialGradient(
                Gradient(colors: [Garden.cloudWhite, Garden.dropLight, Garden.lakeTop]), center: light, startRadius: 0, endRadius: r * 1.6))
            ctx.fill(gardenOval(light, r * 0.42, r * 0.42), with: .color(Garden.cloudWhite))
        }
    }

    static func drawDropletMascot(
        _ ctx: GraphicsContext, center: CGPoint, radius: CGFloat,
        cheer: CGFloat = 0, wave: CGFloat = 0, surprised: CGFloat = 0, holdingDrop: Bool = false
    ) {
        let r = radius
        func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: center.x + r * x, y: center.y + r * y) }
        drawSproutShadow(ctx, point(0.12, 1.03), r * 0.85, 0.28 * Double(1 - cheer * 0.38))
        Cartoon.rotated(ctx, Double(-cheer * 16 + surprised * 6), around: center) { layer in
            let waveHand = sin(wave * 4 * .pi) * radius * 0.08
            let leftHand = CGPoint(x: center.x - radius * 0.86, y: center.y + radius * 0.32 - cheer * radius * 0.40 + waveHand)
            let rightHand = CGPoint(x: center.x + radius * 0.86, y: center.y + radius * 0.32 - cheer * radius * 0.20 - waveHand)
            let blue = GraphicsContext.Shading.linearGradient(Gradient(colors: [Garden.dropLight, Garden.dropBlue, Garden.dropDeep]),
                                                             startPoint: point(0, -0.15), endPoint: point(0, 0.52))
            layer.fill(gardenOval(leftHand, r * 0.205, r * 0.205), with: blue)
            layer.fill(gardenOval(rightHand, r * 0.205, r * 0.205), with: blue)
            layer.fill(gardenOval(point(-0.32, 0.91), r * 0.21, r * 0.14), with: .color(Garden.dropDeep))
            layer.fill(gardenOval(point(0.32, 0.91), r * 0.21, r * 0.14), with: .color(Garden.dropDeep))
            // 卷起的水滴尖和微亮的轮廓，与安卓的湖面反光方向保持一致。
            var shell = Path()
            shell.move(to: point(-0.12, -1.17))
            shell.addCurve(to: point(0.91, 0.19), control1: point(0.06, -1.16), control2: point(0.91, -0.36))
            shell.addCurve(to: point(-0.91, 0.19), control1: point(0.91, 1.17), control2: point(-0.91, 1.17))
            shell.addCurve(to: point(-0.19, -1.10), control1: point(-0.91, -0.36), control2: point(-0.21, -0.74))
            shell.addCurve(to: point(-0.12, -1.17), control1: point(-0.19, -1.15), control2: point(-0.17, -1.18))
            let shineColors = Gradient(stops: [
                .init(color: Garden.cloudWhite, location: 0),
                .init(color: Garden.dropLight, location: 0.27),
                .init(color: Garden.dropBlue, location: 0.62),
                .init(color: Garden.dropDeep, location: 0.89),
                .init(color: Garden.lakeTop, location: 1),
            ])
            layer.fill(shell, with: .radialGradient(shineColors, center: point(-0.33, -0.48), startRadius: 0, endRadius: r * 1.52))
            layer.stroke(shell, with: .color(Garden.lakeRipple.opacity(0.8)), lineWidth: r * 0.048)
            var shine = Path()
            shine.move(to: point(-0.57, -0.17))
            shine.addQuadCurve(to: point(-0.36, -0.50), control: point(-0.53, -0.36))
            layer.stroke(shine, with: .color(Garden.cloudWhite.opacity(0.9)), style: StrokeStyle(lineWidth: r * 0.105, lineCap: .round))
            layer.fill(gardenOval(point(-0.63, -0.02), r * 0.052, r * 0.052), with: .color(Garden.cloudWhite))
            layer.fill(gardenOval(point(0.64, 0.03), r * 0.065, r * 0.065), with: .color(Garden.dropLight.opacity(0.8)))
            let face = Gradient(colors: [Garden.cloudWhite, Garden.cardCream, Garden.skyHorizonMist])
            layer.fill(gardenOval(point(0, 0.34), 0.60 * r, 0.42 * r),
                       with: .linearGradient(face, startPoint: center, endPoint: point(0, 0.76)))
            let blush = EyeStyle.Game.Theater.dryCoral
            for side: CGFloat in [-1, 1] {
                let cheek = point(0.38 * side, 0.39)
                layer.fill(gardenOval(cheek, 0.17 * r, 0.17 * r), with: .radialGradient(
                    Gradient(colors: [blush.opacity(0.68), blush.opacity(0)]), center: cheek, startRadius: 0, endRadius: r * 0.17))
            }

            let isBlinking = cheer <= 0.15 && surprised <= 0.15 && (wave >= 0.84 && wave <= 0.90)
            if cheer > 0.25 {
                for sx: CGFloat in [-0.22, 0.22] {
                    var arc = Path()
                    arc.move(to: CGPoint(x: center.x + radius * (sx - 0.11), y: center.y + radius * 0.28))
                    arc.addQuadCurve(to: CGPoint(x: center.x + radius * (sx + 0.11), y: center.y + radius * 0.28),
                                     control: CGPoint(x: center.x + radius * sx, y: center.y + radius * 0.13))
                    layer.stroke(arc, with: .color(EyeStyle.Game.Sprout.arrowDark), style: StrokeStyle(lineWidth: radius * 0.085, lineCap: .round))
                }
            } else if isBlinking {
                for sx: CGFloat in [-0.22, 0.22] {
                    var blink = Path()
                    blink.move(to: CGPoint(x: center.x + radius * (sx - 0.10), y: center.y + radius * 0.26))
                    blink.addLine(to: CGPoint(x: center.x + radius * (sx + 0.10), y: center.y + radius * 0.26))
                    layer.stroke(blink, with: .color(EyeStyle.Game.Sprout.arrowDark), style: StrokeStyle(lineWidth: radius * 0.08, lineCap: .round))
                }
            } else {
                let er = radius * 0.11 * (surprised > 0.25 ? 1.16 : 1)
                layer.fill(Path(ellipseIn: CGRect(x: center.x - radius * 0.22 - er, y: center.y + radius * 0.25 - er, width: er * 2, height: er * 2)), with: .color(EyeStyle.Game.Sprout.arrowDark))
                layer.fill(Path(ellipseIn: CGRect(x: center.x + radius * 0.22 - er, y: center.y + radius * 0.25 - er, width: er * 2, height: er * 2)), with: .color(EyeStyle.Game.Sprout.arrowDark))
                let spR = radius * 0.042
                layer.fill(Path(ellipseIn: CGRect(x: center.x - radius * 0.25 - spR, y: center.y + radius * 0.21 - spR, width: spR * 2, height: spR * 2)), with: .color(EyeStyle.Game.Sprout.cloudWhite))
                layer.fill(Path(ellipseIn: CGRect(x: center.x + radius * 0.19 - spR, y: center.y + radius * 0.21 - spR, width: spR * 2, height: spR * 2)), with: .color(EyeStyle.Game.Sprout.cloudWhite))
            }

            if surprised > 0.25 {
                let mr = radius * 0.095
                layer.stroke(Path(ellipseIn: CGRect(x: center.x - mr, y: center.y + radius * 0.49 - mr, width: mr * 2, height: mr * 2)),
                             with: .color(EyeStyle.Game.Sprout.arrowDark), lineWidth: radius * 0.07)
                drawWaterDrop(layer, center: CGPoint(x: center.x + radius * 0.62, y: center.y - radius * 0.34), radius: radius * 0.22)
            } else {
                var smile = Path()
                smile.move(to: CGPoint(x: center.x - radius * 0.16, y: center.y + radius * 0.42))
                smile.addQuadCurve(to: CGPoint(x: center.x + radius * 0.16, y: center.y + radius * 0.42),
                                   control: CGPoint(x: center.x, y: center.y + radius * (0.58 + cheer * 0.12)))
                layer.stroke(smile, with: .color(EyeStyle.Game.Sprout.arrowDark), style: StrokeStyle(lineWidth: radius * 0.085, lineCap: .round))
            }

            if holdingDrop {
                drawWaterDrop(layer, center: CGPoint(x: leftHand.x - radius * 0.12, y: leftHand.y - radius * 0.28), radius: radius * 0.36)
            }
        }
    }

    static func drawWaterDrop(_ ctx: GraphicsContext, center: CGPoint, radius: CGFloat, alpha: Double = 1) {
        guard alpha > 0.01 && radius > 0.4 else { return }
        var drop = Path()
        drop.move(to: CGPoint(x: center.x, y: center.y - radius * 1.25))
        drop.addCurve(to: CGPoint(x: center.x + radius * 0.90, y: center.y + radius * 0.56),
                      control1: CGPoint(x: center.x + radius * 0.48, y: center.y - radius * 0.42),
                      control2: CGPoint(x: center.x + radius * 0.96, y: center.y + radius * 0.18))
        drop.addCurve(to: CGPoint(x: center.x - radius * 0.90, y: center.y + radius * 0.56),
                      control1: CGPoint(x: center.x + radius * 0.85, y: center.y + radius * 1.05),
                      control2: CGPoint(x: center.x - radius * 0.85, y: center.y + radius * 1.05))
        drop.addCurve(to: CGPoint(x: center.x, y: center.y - radius * 1.25),
                      control1: CGPoint(x: center.x - radius * 0.96, y: center.y + radius * 0.18),
                      control2: CGPoint(x: center.x - radius * 0.48, y: center.y - radius * 0.42))
        drop.closeSubpath()
        ctx.fill(drop, with: .linearGradient(Gradient(colors: [
            EyeStyle.Game.Sprout.dropLight.opacity(alpha),
            EyeStyle.Game.Sprout.dropBlue.opacity(alpha),
            EyeStyle.Game.Sprout.dropDeep.opacity(alpha),
        ]), startPoint: CGPoint(x: center.x, y: center.y - radius * 1.2), endPoint: CGPoint(x: center.x, y: center.y + radius)))
        let hr = radius * 0.19
        ctx.fill(Path(ellipseIn: CGRect(x: center.x - radius * 0.28 - hr, y: center.y + radius * 0.18 - hr, width: hr * 2, height: hr * 2)),
                 with: .color(EyeStyle.Game.Sprout.cloudWhite.opacity(0.86 * alpha)))
        ctx.fill(Path(ellipseIn: CGRect(x: center.x - radius * 0.34, y: center.y + radius * 0.62, width: radius * 0.68, height: radius * 0.20)),
                 with: .color(EyeStyle.Game.Sprout.dropLight.opacity(0.42 * alpha)))
    }

    static func drawEvaporationVapor(_ ctx: GraphicsContext, origin: CGPoint, phase: CGFloat) {
        let alpha = Double(max(0, 1 - phase))
        if phase < 0.45 {
            let ds = 1 - phase / 0.45
            let r = 7.5 * ds
            ctx.fill(Path(ellipseIn: CGRect(x: origin.x - r, y: origin.y - phase * 14 - r, width: r * 2, height: r * 2)),
                     with: .color(EyeStyle.Game.Sprout.dropLight.opacity(Double(ds) * 0.68)))
        }
        let strands: [(CGFloat, CGFloat, CGFloat)] = [(-16, 0.0, 18), (0, 0.14, 24), (16, 0.07, 16)]
        for (idx, (dx, lag, len)) in strands.enumerated() {
            let local = min(max((phase - lag) / (1 - lag), 0), 1)
            if local > 0.02 {
                let sa = Double(sin(local * .pi)) * alpha * 0.72
                let sx = origin.x + dx
                let by = origin.y + 8 - local * 28
                let sway = sin((local * 3.2 + CGFloat(idx) * 1.1) * .pi) * 7
                var v = Path()
                v.move(to: CGPoint(x: sx, y: by))
                v.addCurve(to: CGPoint(x: sx + sway * 0.4, y: by - len),
                           control1: CGPoint(x: sx + sway, y: by - len * 0.35),
                           control2: CGPoint(x: sx - sway, y: by - len * 0.72))
                ctx.stroke(v, with: .color(EyeStyle.Game.Sprout.cloudWhite.opacity(sa)),
                           style: StrokeStyle(lineWidth: 2.6 * (1 - local * 0.45), lineCap: .round))
            }
        }
        let bubbles: [(CGFloat, CGFloat, CGFloat)] = [(-20, 8, 2.2), (-7, 22, 3.0), (9, 14, 2.4), (21, 26, 2.8), (2, 32, 2.0)]
        for (i, (dx, dy, r0)) in bubbles.enumerated() {
            let bx = origin.x + dx + sin(phase * 6 + CGFloat(i) * 1.4) * 5
            let by = origin.y - (dy + phase * 26)
            let br = r0 + phase * 1.8
            ctx.stroke(Path(ellipseIn: CGRect(x: bx - br, y: by - br, width: br * 2, height: br * 2)),
                       with: .color(EyeStyle.Game.Sprout.cloudWhite.opacity(alpha * 0.62)), lineWidth: 1.3)
        }
    }

    static func drawMiniButterfly(_ ctx: GraphicsContext, center: CGPoint, radius: CGFloat, flap: CGFloat) {
        let wingW = radius * (0.65 + 0.35 * abs(flap))
        ctx.fill(Path(ellipseIn: CGRect(x: center.x - wingW - radius * 0.1, y: center.y - radius * 0.75, width: wingW, height: radius * 0.90)),
                 with: .color(EyeStyle.Game.Sprout.butterflyWing))
        ctx.fill(Path(ellipseIn: CGRect(x: center.x + radius * 0.1, y: center.y - radius * 0.75, width: wingW, height: radius * 0.90)),
                 with: .color(EyeStyle.Game.Sprout.butterflyWing))
        ctx.fill(Path(ellipseIn: CGRect(x: center.x - wingW * 0.75 - radius * 0.08, y: center.y + radius * 0.05, width: wingW * 0.75, height: radius * 0.62)),
                 with: .color(EyeStyle.Game.Sprout.butterflyAccent.opacity(0.85)))
        ctx.fill(Path(ellipseIn: CGRect(x: center.x + radius * 0.08, y: center.y + radius * 0.05, width: wingW * 0.75, height: radius * 0.62)),
                 with: .color(EyeStyle.Game.Sprout.butterflyAccent.opacity(0.85)))
        var body = Path()
        body.move(to: CGPoint(x: center.x, y: center.y - radius * 0.45))
        body.addLine(to: CGPoint(x: center.x, y: center.y + radius * 0.45))
        ctx.stroke(body, with: .color(EyeStyle.Game.Sprout.cardSoilBase), style: StrokeStyle(lineWidth: 2, lineCap: .round))
    }

    static func drawFourPointStar(_ ctx: GraphicsContext, center: CGPoint, radius: CGFloat, color: Color) {
        guard radius > 0.5 else { return }
        let inner = radius * 0.28
        var p = Path()
        p.move(to: CGPoint(x: center.x, y: center.y - radius))
        p.addQuadCurve(to: CGPoint(x: center.x + radius, y: center.y), control: CGPoint(x: center.x + inner * 0.3, y: center.y - inner * 0.3))
        p.addQuadCurve(to: CGPoint(x: center.x, y: center.y + radius), control: CGPoint(x: center.x + inner * 0.3, y: center.y + inner * 0.3))
        p.addQuadCurve(to: CGPoint(x: center.x - radius, y: center.y), control: CGPoint(x: center.x - inner * 0.3, y: center.y + inner * 0.3))
        p.addQuadCurve(to: CGPoint(x: center.x, y: center.y - radius), control: CGPoint(x: center.x - inner * 0.3, y: center.y - inner * 0.3))
        p.closeSubpath()
        ctx.fill(p, with: .color(color))
    }
}

enum MoonlitFireflyRenderer {
    static func firefly(_ ctx: GraphicsContext, center: CGPoint, radius: CGFloat, wingPhase: CGFloat, glowIntensity: Double, tiltDeg: Double = -18) {
        let glowAlpha = min(1, max(0.25, glowIntensity))
        let glowR = radius * (2.6 + 0.25 * CGFloat(sin(Double(wingPhase) * 2 * .pi)))
        ctx.fill(Path(ellipseIn: CGRect(x: center.x - glowR, y: center.y - glowR, width: glowR * 2, height: glowR * 2)),
                 with: .radialGradient(Gradient(stops: [
                    .init(color: EyeStyle.Game.Firefly.glowCore.opacity(0.92 * glowAlpha), location: 0),
                    .init(color: EyeStyle.Game.Firefly.glowMid.opacity(0.58 * glowAlpha), location: 0.35),
                    .init(color: EyeStyle.Game.Firefly.glowOuter.opacity(0.22 * glowAlpha), location: 0.70),
                    .init(color: .clear, location: 1),
                 ]), center: center, startRadius: 0, endRadius: glowR))
        Cartoon.rotated(ctx, tiltDeg, around: center) { layer in
            let flap = sin(Double(wingPhase) * 2 * .pi) * 14
            for side: CGFloat in [-1, 1] {
                Cartoon.rotated(layer, Double(side) * (34 + flap * 0.6), around: CGPoint(x: center.x, y: center.y - radius * 0.35)) { wl in
                    let rect = CGRect(x: center.x + (side < 0 ? -radius * 1.15 : radius * 0.05),
                                      y: center.y - radius * 1.05, width: radius * 1.10, height: radius * 0.56)
                    wl.fill(Path(ellipseIn: rect), with: .color(EyeStyle.Game.Firefly.wing.opacity(0.78)))
                }
            }
            let hr = radius * 0.34
            layer.fill(Path(ellipseIn: CGRect(x: center.x - hr, y: center.y - radius * 0.62 - hr, width: hr * 2, height: hr * 2)),
                       with: .color(EyeStyle.Game.Firefly.bodyDark))
            layer.fill(Path(ellipseIn: CGRect(x: center.x - radius * 0.36, y: center.y - radius * 0.42, width: radius * 0.72, height: radius * 0.46)),
                       with: .color(EyeStyle.Game.Firefly.bodyWarm))
            for (scale, color) in [(0.52, EyeStyle.Game.Firefly.glowOuter), (0.38, EyeStyle.Game.Firefly.glowMid), (0.22, EyeStyle.Game.Firefly.glowCore)] {
                let r = radius * CGFloat(scale)
                layer.fill(Path(ellipseIn: CGRect(x: center.x - r, y: center.y - r, width: r * 2, height: r * 2)),
                           with: .color(color.opacity(glowAlpha)))
            }
        }
    }

    static func trail(_ ctx: GraphicsContext, points: [CGPoint], radius: CGFloat) {
        guard points.count >= 2 else { return }
        let total = CGFloat(points.count)
        for (idx, pt) in points.enumerated() {
            let ratio = CGFloat(idx + 1) / total
            let r = radius * (0.14 + ratio * 0.22)
            ctx.fill(Path(ellipseIn: CGRect(x: pt.x - r, y: pt.y - r, width: r * 2, height: r * 2)),
                     with: .color(EyeStyle.Game.Firefly.glowMid.opacity(Double(ratio) * 0.34)))
        }
    }
}

/// 游戏版 StrabismusLab 中央趣味「星光魔法小萤火虫」向心缩圈固视靶：
/// 严格限定在 36 pt 纯黑隔离圆内，向心星光环随 8 秒进度收拢，小萤火虫轻扇翅膀并随节拍四向微探头，
/// 发光总面积控制在主白点 < 0.6%，兼顾高抓眼趣味性与零角膜映光污染。
private struct StarlightFireflyReticleView: View {
    let direction: Int
    let warmTone: Bool
    let progress: Double
    let wingPhase: CGFloat

    var body: some View {
        let accent = warmTone ? EyeStyle.Game.Firefly.glowCore : EyeStyle.Game.Sprout.leafHighlight
        let shrink = CGFloat(max(17, 34 - 17 * min(1, max(0, progress))))
        let flap = Double(sin(wingPhase * 2 * .pi) * 22)
        let nudge: CGFloat = 1.6
        let bugOffset: CGSize = {
            switch direction % 4 {
            case 0: return CGSize(width: 0, height: -nudge)
            case 1: return CGSize(width: nudge, height: 0)
            case 2: return CGSize(width: 0, height: nudge)
            default: return CGSize(width: -nudge, height: 0)
            }
        }()

        ZStack {
            Circle().fill(EyeStyle.reflectionBackground).frame(width: 36, height: 36)
            Circle().stroke(accent.opacity(0.72), lineWidth: 1.3).frame(width: shrink, height: shrink)
            Canvas { ctx, sz in
                let cx = sz.width / 2, cy = sz.height / 2
                let r = shrink / 2
                for i in 0..<4 {
                    let ang = Double(i) * (.pi / 2) + progress * .pi
                    let pt = CGPoint(x: cx + cos(ang) * r, y: cy + sin(ang) * r)
                    ctx.fill(Path(ellipseIn: CGRect(x: pt.x - 1.3, y: pt.y - 1.3, width: 2.6, height: 2.6)), with: .color(accent.opacity(0.85)))
                }
            }
            .frame(width: 36, height: 36)

            // 迷你小萤火虫核心
            ZStack {
                Ellipse()
                    .fill(EyeStyle.Game.Firefly.wing.opacity(0.58))
                    .frame(width: 6.2, height: 3.2)
                    .offset(x: -4.2, y: -1)
                    .rotationEffect(.degrees(-26 - flap))
                Ellipse()
                    .fill(EyeStyle.Game.Firefly.wing.opacity(0.58))
                    .frame(width: 6.2, height: 3.2)
                    .offset(x: 4.2, y: -1)
                    .rotationEffect(.degrees(26 + flap))
                Circle().fill(accent.opacity(0.30)).frame(width: 12, height: 12)
                Circle().fill(accent).frame(width: 6.4, height: 6.4)
                Circle().fill(EyeStyle.Game.Firefly.bodyDark).frame(width: 4.4, height: 4.4).offset(y: -3.8)
            }
            .offset(bugOffset)
        }
        .frame(width: 36, height: 36)
    }
}

/// 前摄按宽度铺满并居中裁切。以 40 cm 取景为参考，头部约占画面宽度的一半，眼睛落在略高于中线的位置。
struct HeadAndShoulders: Shape {
    static let previewAspect: CGFloat = 7.0 / 6.0
    static let maxWidth: CGFloat = 420
    var targetCm: CGFloat = 40
    // 取景按宽度裁切。近距离时同时增高预览与放宽头部，肩线不超出画面。
    private var scale: CGFloat { targetCm > 0 ? min(1.3, max(1, 40 / targetCm)) : 1 }
    var aspect: CGFloat { Self.previewAspect / scale }

    func path(in rect: CGRect) -> Path {
        func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            let scaledX = min(0.47, max(-0.47, x * scale))
            return CGPoint(x: rect.midX + scaledX * rect.width, y: rect.minY + y * rect.height)
        }
        var path = Path()
        path.move(to: point(-0.47, 1.03))
        path.addCurve(to: point(-0.175, 0.735), control1: point(-0.45, 0.79), control2: point(-0.32, 0.835))
        path.addCurve(to: point(-0.16, 0.68), control1: point(-0.16, 0.725), control2: point(-0.16, 0.70))
        path.addCurve(to: point(-0.225, 0.535), control1: point(-0.205, 0.64), control2: point(-0.22, 0.58))
        path.addCurve(to: point(-0.255, 0.39), control1: point(-0.25, 0.515), control2: point(-0.26, 0.44))
        path.addCurve(to: point(0, 0.035), control1: point(-0.28, 0.14), control2: point(-0.235, 0.035))
        path.addCurve(to: point(0.255, 0.39), control1: point(0.235, 0.035), control2: point(0.28, 0.14))
        path.addCurve(to: point(0.225, 0.535), control1: point(0.26, 0.44), control2: point(0.25, 0.515))
        path.addCurve(to: point(0.16, 0.68), control1: point(0.22, 0.58), control2: point(0.205, 0.64))
        path.addCurve(to: point(0.175, 0.735), control1: point(0.16, 0.70), control2: point(0.16, 0.725))
        path.addCurve(to: point(0.47, 1.03), control1: point(0.32, 0.835), control2: point(0.45, 0.79))
        return path
    }
}

struct HeadAlignmentGuideView: View {
    @ObservedObject var runtime: EyeRuntime
    var setup = false
    var yawLimit: Double = 20
    var pitchLimit: Double = 20

    private var faceCenterX: Double? { (runtime.state["faceCenterX"] as? NSNumber)?.doubleValue }
    private var faceCenterY: Double? { (runtime.state["faceCenterY"] as? NSNumber)?.doubleValue }
    private var yaw: Double? { (runtime.state["headYawDeg"] as? NSNumber)?.doubleValue }
    private var pitch: Double? { (runtime.state["headPitchDeg"] as? NSNumber)?.doubleValue }
    private var roll: Double? { (runtime.state["headRollDeg"] as? NSNumber)?.doubleValue }
    private var monocularEye: String { runtime.string("monocularEye") }
    private var coverReady: Bool { monocularEye.isEmpty || runtime.bool("presbyopiaCoverReady") }

    private var aligned: Bool {
        guard let fx = faceCenterX, let fy = faceCenterY else { return false }
        let centered = abs(fx - 0.5) <= 0.24 && abs(fy - 0.5) <= 0.24
        let poseOk = abs(yaw ?? 0) <= yawLimit && abs(pitch ?? 0) <= pitchLimit && abs(roll ?? 0) <= 18
        let distanceReady = runtime.bool(runtime.kind == "STRABISMUS" ? "alignmentDistanceReady" : "distanceInRange")
        return centered && poseOk && coverReady && (!setup || distanceReady)
    }

    var body: some View {
        let outline = HeadAndShoulders(targetCm: setup ? CGFloat(runtime.calibrationDistanceCm) : 40)
        Rectangle().fill(EyeStyle.ink)
            .aspectRatio(outline.aspect, contentMode: .fit)
            .frame(maxWidth: HeadAndShoulders.maxWidth)
            .overlay { LivePreview(view: runtime.previewView) }
            .overlay(alignment: .bottom) {
                LinearGradient(colors: [.clear, EyeStyle.ink.opacity(0.78)], startPoint: .top, endPoint: .bottom)
                    .frame(height: 88)
            }
            .overlay {
                outline
                    .stroke(aligned ? EyeStyle.testReady : EyeStyle.text,
                            style: StrokeStyle(lineWidth: 2.5, lineCap: .round, dash: [8, 6]))
                    .shadow(color: EyeStyle.ink.opacity(0.6), radius: 2)
            }
            .overlay(alignment: .bottom) {
                Text("请正对手机").font(EyeStyle.subtitle).foregroundStyle(EyeStyle.text)
                    .lineLimit(1).minimumScaleFactor(0.75)
                    .padding(.bottom, EyeSpacing.lg)
            }
            .clipShape(RoundedRectangle(cornerRadius: EyeStyle.radiusLarge, style: .continuous))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("请正对手机")
            .accessibilityValue(aligned ? "已对准" : "")
    }
}
