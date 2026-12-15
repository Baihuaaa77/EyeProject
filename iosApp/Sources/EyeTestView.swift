import SwiftUI
import UIKit
import EyeScreening

struct EyeTestView: View {
    @StateObject private var runtime: EyeRuntime
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var pixelsPerMm = UserDefaults.standard.float(forKey: "eye.pixelsPerMm")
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
                    TestStepLayout {
                        stepContent(step)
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
                                    resume: { runtime.act("resumeBackground") }, stop: { runtime.act("restart") })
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
                        testVoiceAnswers: ["DRY_EYE", "PRESBYOPIA"].contains(runtime.kind) ? $runtime.voiceAnswersForThisTest : nil,
                        moving: phase == "PUSH_UP",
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
        runtime.bool("stabilityInterrupted") ? "本段已中断" : phase == "COVER" ? "动态遮盖 (\(Int(runtime.number("coverDone")))/4) · \(runtime.string("coverPrompt"))"
                     : phase == "FAR_FIXATION" ? (runtime.bool("farWaiting") ? "越过手机看 6 米外目标，准备好后开始" : "越过手机看 6 米外 · \(Int(runtime.number("secondsLeft"))) 秒")
                     : "盯住中央红绿准星 · \(Int(runtime.number("secondsLeft"))) 秒"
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
            if !displayReady {
                ScreenCalibrationView { value in
                    pixelsPerMm = value; UserDefaults.standard.set(value, forKey: "eye.pixelsPerMm")
                    runtime.prepare(pixelsPerMm: value)
                }
                if let session = OfflineSession(test: runtime.kind) {
                    Button("无相机试玩 · 不存记录") { practice = session }.buttonStyle(EyeButtonStyle(role: .secondary))
                }
            } else {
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
            }
        }.fullScreenCover(item: $practice) { OfflineSessionCover(session: $0) }
        .animation(.easeInOut(duration: 0.28), value: isOpticTask ? "" : noticeText)
    }
    private var noticeText: String {
        let notice = runtime.error ?? runtime.cameraNote ?? warningText
        if notice.isEmpty && (!runtime.pushApproaching || runtime.pushDistanceReady) && runtime.bool("voiceActive") && runtime.voiceAnswersForThisTest &&
            runtime.voice.answersEnabled && runtime.voice.answerUnavailable {
            return "语音不可用，请点按"
        }
        return notice
    }
    /// 视标类任务：提示浮层显示，不占布局
    private var isOpticTask: Bool {
        pixelsPerMm > 0 && preparationStep == nil && ["NEAR_VISION","PUSH_UP","DISTANCE_CURVE","FLIPPER"].contains(phase)
    }
    private var phase: String { runtime.string("phase") }
    /// 色觉自测不需要毫米级视标尺寸，不必先用尺子校准屏幕；其余测试校准后才能开始。
    private var displayReady: Bool { pixelsPerMm > 0 || runtime.kind == "COLOR_VISION" }
    /// 未校准时的名义像素密度（约 460 ppi），只用于记录，色觉判定与之无关。
    private static let nominalPixelsPerMm: Float = Float(UIScreen.main.scale) * 163 / 25.4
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
    private var answerOptions: AnswerOptionsView {
        AnswerOptionsView(voice: runtime.voice, useVoice: $runtime.voiceAnswersForThisTest, moving: phase == "PUSH_UP")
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

    @ViewBuilder private func stepContent(_ step: PreparationStep) -> some View {
        switch step {
        case .setup:
            let target = Int(runtime.calibrationDistanceCm)
            Text(runtime.kind == "DRY_EYE" ? ScreeningInstructions.shared.countdownCue : "保持\(target)cm")
                .font(EyeStyle.title).multilineTextAlignment(.center)
            HeadAlignmentGuideView(runtime: runtime, setup: true)
            currentDistance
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
            TestGuideView(motion: .acuity, title: "视标练习 · 约 \(ScreeningInstructions.shared.practiceDuration)",
                          cue: ScreeningInstructions.shared.practiceCue)
            answerOptions
        case .formal:
            let seconds = max(1, Int(runtime.number("naturalSeconds")))
            let title = runtime.bool("afterRest") ? "准备复测" : "正式测试"
            TestGuideView(motion: .fva, title: title, cue: ScreeningInstructions.shared.formalCue(naturalSeconds: Int32(seconds)))
            answerOptions
        case .openCue:
            TestStepCue(symbol: "eye", text: ScreeningInstructions.shared.openTransition)
        case .glasses:
            TestStepCue(symbol: "eyeglasses", text: runtime.string("guideText"))
        case .guide:
            TestGuideView(motion: .forStep(phase, selfCover: runtime.state["coverSelf"] as? Bool ?? false),
                          title: runtime.string("stepTitle"),
                          cue: runtime.string("guideText").isEmpty ? runtime.string("instruction") : runtime.string("guideText"))
            if runtime.kind == "PRESBYOPIA" { answerOptions }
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
            Text("闭眼休息").font(EyeStyle.title)
            TimerRing(progress: 1 - runtime.number("progress")) {
                Text("\(Int(runtime.number("secondsLeft")))").font(EyeStyle.display)
                    .monospacedDigit().foregroundStyle(EyeStyle.readableText(EyeStyle.primary))
            }.frame(width: 184, height: 184).animation(.linear(duration: 0.25), value: runtime.number("progress"))
            let tip = runtime.string("restTip")
            if !tip.isEmpty {
                Text(tip).font(EyeStyle.body).foregroundStyle(EyeStyle.secondary).multilineTextAlignment(.center)
            }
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
            distanceButton("开始正式测试") { runtime.act("formal") }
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
            StageCaption(text: phase == "COVER" ? "动态遮盖 · \(Int(runtime.number("coverDone")))/4" : "剩余 \(Int(runtime.number("secondsLeft"))) 秒")
            if runtime.bool("stabilityInterrupted") {
                Button(runtime.bool("stabilityReady") ? "已稳定，重新开始本段" : "请回到原位并保持稳定") { runtime.act("restartStableStage") }
                    .buttonStyle(EyeButtonStyle()).disabled(!runtime.bool("stabilityReady"))
                Button("重新开始整个测试") { runtime.act("restart") }.buttonStyle(EyeButtonStyle(role: .secondary))
            }
            if phase == "COVER" { CoverPanel(runtime: runtime) }
        } else {
            if phase == "Natural" || phase == "Open" || phase == "Practice" {
                HStack {
                    Text(phase == "Natural" ? "自然眨眼" : phase == "Open" ? "持续睁眼" : "练习")
                    Spacer(); Text("\(Int(runtime.number("secondsLeft"))) 秒").monospacedDigit()
                }
            } else if phase == "NEAR_VISION" {
                let eye = ["RIGHT": "右眼", "LEFT": "左眼", "BOTH": "双眼"][runtime.string("eye")] ?? ""
                Text("第 \(Int(runtime.number("visionRound")))/3 轮 · \(eye)").font(EyeStyle.subtitle)
            } else if phase == "DISTANCE_CURVE" {
                Text("双眼看 · \(Int(runtime.number("targetDistanceCm"))) cm").font(EyeStyle.subtitle)
            } else if phase == "FLIPPER" {
                HStack {
                    Text((runtime.bool("flipperCheck") ? "先确认看得清 · " : "") + "\(Int(runtime.number("targetDistanceCm"))) cm")
                    Spacer()
                    if phase == "FLIPPER" && !runtime.bool("flipperCheck") { Text("\(Int(runtime.number("secondsLeft"))) 秒").monospacedDigit() }
                }
            } else if phase == "PUSH_UP" {
                Text("第 \(Int(runtime.number("visionRound")))/2 轮 · \(runtime.string("pushEye"))").font(EyeStyle.subtitle)
                StageCaption(text: "本眼第 \(min(Int(runtime.number("pushDone")) + 1, 3))/3 次")
            }
            if phase == "PUSH_UP" {
                Text("慢慢移近，每秒约 1–3 cm")
                    .opacity(runtime.pushDistanceReady ? 1 : 0)
                    .accessibilityHidden(!runtime.pushDistanceReady)
                TumblingEView(runtime: runtime).stageHeight(max(180, ringDiameter(CGFloat(runtime.number("optotypePx")) / UIScreen.main.scale) + 24))
                    .background(EyeStyle.optotypeSurround, in: RoundedRectangle(cornerRadius: EyeStyle.radiusLarge, style: .continuous))
                Button(runtime.pushBlurTitle) { runtime.act("blur") }
                    .buttonStyle(EyeButtonStyle()).disabled(!runtime.pushDistanceReady)
                if runtime.pushDistanceReady && runtime.bool("pushStillClearAvailable") {
                    Button("仍看得清") { runtime.act("pushStillClear") }.buttonStyle(EyeButtonStyle(role: .secondary))
                }
            } else {
                OptotypeAnswerPad(runtime: runtime)
                if runtime.bool("canSkipCurve67") {
                    Button("跳过 67 cm，测下一组") { runtime.act("skipCurve67") }
                        .buttonStyle(EyeButtonStyle(role: .secondary))
                }
            }
        }
    }
}

private struct ScreenCalibrationView: View {
    let complete: (Float) -> Void
    @State private var length: Double = 280
    var body: some View {
        VStack(spacing: EyeStyle.spacing) {
            Text("先校准屏幕尺寸").font(EyeStyle.title)
            Text("用尺量下面的线段，调整到实际长度正好为 5 cm。完成后这台手机会记住设置。")
            Rectangle().fill(EyeStyle.text).frame(width: length, height: 3).padding(.vertical, 24)
            Slider(value: $length, in: 140...Double(UIScreen.main.bounds.width - 40))
            Button("已量好：线段为 5 cm") { complete(Float(length * UIScreen.main.scale / 50)) }.buttonStyle(EyeButtonStyle())
        }
    }
}

/// 「看不清」与方向键都只回答当前题。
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
            VStack(spacing: AnswerKey.gap) {
                arrow("向上", 3)
                HStack(spacing: AnswerKey.gap) {
                    arrow("向左", 2)
                    Button { runtime.answer(-1) } label: { Text("看不清") }
                        .buttonStyle(SkipKeyStyle()).accessibilityHint("本题无法辨认时选择")
                    arrow("向右", 0)
                }
                arrow("向下", 1)
            }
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

/// 精简动态遮盖 4 步进度条（遮右 1.5s → 移开 1.4s → 遮左 1.5s → 移开 1.4s）。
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
            EyechoGuideImage(name: "eyecho_guide_open")
                .frame(width: 64, height: 64).accessibilityLabel("爱科")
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
            TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: !["PURSUIT","FIXATION","FAR_FIXATION","COVER"].contains(phase) || runtime.bool("stabilityInterrupted"))) { _ in
                let symChip = runtime.controller.symmetricChip()
                let symSlot = Int(runtime.controller.symmetricSlot(chip: symChip))
                let reticleDir = Int(runtime.controller.symmetricReticleDirection())
                let reticleRed = runtime.controller.symmetricReticleRed()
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
                            .stroke(EyeStyle.primary.opacity(l1On ? 0.45 : 0.14), lineWidth: 1.2)
                            .frame(width: diameter + 10, height: diameter + 10)
                            .position(l1Center)
                    }
                    // 下灯 L2（相对 L1 下移 40 mm，高频互斥对称编码）
                    if isDualStage {
                        Circle()
                            .fill(EyeStyle.reflectionTarget)
                            .frame(width: diameter, height: diameter)
                            .opacity(l2On ? 1 : 0)
                            .position(l2Center)
                        if phase != "FAR_FIXATION" {
                            Circle()
                                .stroke(EyeStyle.primary.opacity(l2On ? 0.45 : 0.14), lineWidth: 1.2)
                                .frame(width: diameter + 10, height: diameter + 10)
                                .position(l2Center)
                        }
                    }
                    // 看近与动态遮盖环节：中央红绿向心缩圈动态准星靶（位于 L1/L2 几何正中）
                    if phase == "FIXATION" || phase == "COVER" {
                        SymmetricFovealReticleView(direction: reticleDir, isRed: reticleRed, progress: symProgress)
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
    @ViewBuilder let content: Content
    @ViewBuilder let actions: Actions

    var body: some View {
        VStack(spacing: EyeSpacing.xs) {
            ScrollView {
                VStack(spacing: EyeSpacing.lg) { content }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, EyeSpacing.xl)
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

/// StrabismusLab 中央红绿向心缩圈动态准星靶（位于上下对称双灯正中，发光面积 < 0.6%，零映光残留）。
private struct SymmetricFovealReticleView: View {
    let direction: Int
    let isRed: Bool
    let progress: Double
    var body: some View {
        let color = isRed ? EyeStyle.danger : EyeStyle.success
        let shrink = CGFloat(max(16, 34 - 18 * min(1, max(0, progress))))
        ZStack {
            Circle().fill(EyeStyle.reflectionBackground).frame(width: 36, height: 36)
            Circle().stroke(color, lineWidth: 1.4).frame(width: shrink, height: shrink)
            Path { p in
                p.move(to: CGPoint(x: 6, y: 18)); p.addLine(to: CGPoint(x: 30, y: 18))
                p.move(to: CGPoint(x: 18, y: 6)); p.addLine(to: CGPoint(x: 18, y: 30))
            }.stroke(color.opacity(0.72), lineWidth: 1)
            Image(systemName: "arrowtriangle.up.fill")
                .font(.system(size: 11, weight: .bold))
                .foregroundStyle(color)
                .rotationEffect(.degrees(Double(direction % 4) * 90))
        }.frame(width: 36, height: 36)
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
