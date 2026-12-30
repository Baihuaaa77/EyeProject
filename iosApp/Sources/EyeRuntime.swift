import Foundation
import UIKit
import SwiftUI
import EyeScreening

/// 快照只用于界面呈现；所有作答、阶段切换和分级事件进入同一 Kotlin 引擎。
final class EyeRuntime: ObservableObject {
    private let diagnosticVideo: StrabismusDiagnosticVideo?
    @Published var state: [String: Any] = [:]
    @Published var error: String?
    /// 相机因发热降帧或可能暂停时的说明（优先于引擎的「未收到相机数据」显示）。
    @Published var cameraNote: String?
    let camera = EyeCamera()
    /// 常驻前置镜像预览视图：在相机尚未启动前一次性挂接会话，离开界面仅摘下不析构，彻底避免主线程死锁。
    let previewView = LivePreviewView()
    let voice = EyeVoice()
    let feedback = EyeFeedback()
    private var timer: Timer?
    private var lastCameraFrame = Date.distantPast
    private var lastReconnect = Date.distantPast
    private var lastSnapshot = ""
    @Published var intakePage = -1 {
        didSet {
            guard oldValue != intakePage else { return }
            promptWork?.cancel()
            voice.stop()
        }
    }
    private var spokenPhase = ""
    private var alignmentTaskCue = ""
    private var moveSpoken = false
    private var entrySpeechUntil = Date.distantPast
    private var lastPrompt = ""
    private var lastBase = ""
    private var lastWasDistance = false
    private var lastWasMove = false
    private var distanceRepeat = 0
    private var lastDistanceAt = Date.distantPast
    private var promptWork: DispatchWorkItem?
    private var prepared = false
    private var closed = false
    private var isForeground = true
    private var settingsPresented = false
    private var exitConfirmationPresented = false
    private var calibratingDistance = false

    // 干眼、眼位校准与准备使用同一个目标距离，其他自测沿用 40 cm 尺量基准。
    var calibrationDistanceCm: Double { (kind == "STRABISMUS" || kind == "DRY_EYE") ? number("targetDistanceCm") : 40 }

    // 准备、教程与看远等待共用引擎的就位判定。校准时按尺量距离操作，暂停测试语音。
    var alignmentBlocked: Bool {
        bool("alignmentDistanceRequired") && !bool("alignmentDistanceReady")
    }
    var alignmentCue: String {
        let cue = string("alignmentDistanceCue")
        return cue.isEmpty ? "请正对手机" : cue
    }
    /// 只在引擎本就拒绝开始的页面替换按钮标题。干眼热身示范不要求先测到距离。
    var distanceActionCue: String? {
        if alignmentBlocked { return alignmentCue }
        guard kind == "DRY_EYE", ["Setup", "FormalGuide"].contains(string("phase")),
              !bool("gateReady") else { return nil }
        let cm = number("distanceCm")
        guard bool("faceDetected"), cm.isFinite, cm > 0 else { return "请正对手机" }
        let target = number("targetDistanceCm")
        let tolerance = number("distanceToleranceCm")
        guard target > 0, tolerance > 0 else { return "请稍等" }
        if cm > target + tolerance { return "手机拿近至\(Int(target))cm" }
        if cm < target - tolerance { return "手机拿远至\(Int(target))cm" }
        return "请稍等"
    }

    // 移近时只有一只眼可见，使用引擎对测试眼的实时测距判断，不从上一帧的数值推断。
    var pushApproaching: Bool {
        kind == "PRESBYOPIA" && string("phase") == "PUSH_UP" && !bool("guidePending") && string("pushStage") == "APPROACH"
    }
    var pushDistanceReady: Bool { pushApproaching && bool("pushDistanceReady") }
    var pushBlurTitle: String {
        if pushDistanceReady { return "持续模糊，点这里" }
        let hint = string("pushAlignmentHint")
        return hint.isEmpty ? ScreeningInstructions.shared.pushDistanceLost : hint
    }
    var pushRetryNotice: String? {
        guard kind == "PRESBYOPIA", string("phase") == "PUSH_UP", !bool("guidePending"),
              string("pushStage") == "READY", bool("pushDistanceRetry") else { return nil }
        return ScreeningInstructions.shared.pushRetry
    }
    var pushVoicePrompt: String? {
        if pushApproaching { return pushDistanceReady ? ScreeningInstructions.shared.pushMove : pushBlurTitle }
        return pushRetryNotice
    }

    func setDistanceCalibration(_ active: Bool) {
        guard calibratingDistance != active else { return }
        calibratingDistance = active
        promptWork?.cancel()
        voice.stop()
        lastPrompt = ""
        lastWasDistance = false
        lastWasMove = false
    }

    private var gestureActive = false
    private var gestureGeneration = 0
    @Published var voiceAnswersForThisTest = false
    private var allowsVoiceAnswer: Bool { kind != "PRESBYOPIA" || voiceAnswersForThisTest || pushApproaching }
    private lazy var presentation = FramePresentationMarker { [weak self] id in
        guard let self = self, !self.closed, self.isForeground else { return }
        self.controller.markPresented(trialId: id)
    }
    let kind: String
    private(set) lazy var controller = MobileScreeningController(systemEvent: { [weak self] event in
        DispatchQueue.main.async {
            guard let self = self, !self.closed else { return }
            if event == "camera:start" {
                self.lastCameraFrame = Date()
                self.camera.start()
            }
            else if event == "camera:stop" { self.camera.stop() }
            else if event == "camera:lockExposure" { self.camera.setExposureLocked(true) }
            else if event == "camera:unlockExposure" { self.camera.setExposureLocked(false) }
        }
    }, recordSaved: { [weak self] name, text in
        do {
            let directory = Self.recordsDirectory
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            var record = Self.object(text)
            let savedScale = EyeCamera.rulerScale()
            record["deviceCalibration"] = ["distanceScale": savedScale ?? 1,
                "distanceCalibrated": savedScale != nil,
                "pixelsPerMm": UserDefaults.standard.float(forKey: "eye.pixelsPerMm"), "systemVersion": UIDevice.current.systemVersion]
            let data = try JSONSerialization.data(withJSONObject: record, options: [.sortedKeys])
            try data.write(to: directory.appendingPathComponent(name), options: .atomic)
            // 登记待上传；登录并同意云端存储后自动上传
            CloudModel.shared.recordSaved(name)
        } catch { DispatchQueue.main.async { self?.error = "保存记录失败：\(error.localizedDescription)" } }
    }, checkpointSaved: { [weak self] sessionId, text in
        do {
            let directory = Self.checkpointsDirectory
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let target = Self.checkpointURL(sessionId: sessionId)
            let temporary = target.appendingPathExtension("tmp")
            try Data(text.utf8).write(to: temporary, options: .atomic)
            if FileManager.default.fileExists(atPath: target.path) {
                _ = try FileManager.default.replaceItemAt(target, withItemAt: temporary)
            } else {
                try FileManager.default.moveItem(at: temporary, to: target)
            }
        } catch { DispatchQueue.main.async { self?.error = "保存测试进度失败：\(error.localizedDescription)" } }
    }, checkpointCleared: { sessionId in
        try? FileManager.default.removeItem(at: Self.checkpointURL(sessionId: sessionId))
        try? FileManager.default.removeItem(at: Self.checkpointURL(sessionId: sessionId).appendingPathExtension("tmp"))
    })
    static var recordsDirectory: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Screening", isDirectory: true)
    }
    static var checkpointsDirectory: URL {
        recordsDirectory.appendingPathComponent("checkpoints", isDirectory: true)
    }
    static func checkpointURL(sessionId: String) -> URL {
        let safe = sessionId.map { character in
            character.isLetter || character.isNumber || character == "_" || character == "-" || character == "." ? String(character) : "_"
        }.joined()
        return checkpointsDirectory.appendingPathComponent("\(safe).json")
    }
    /// 相机帧经信箱成批送到主线程；主线程忙时最多积压 8 帧（约 0.27 秒），不会越积越慢。
    /// 在 init 中建好（相机队列也会访问，不能用线程不安全的 lazy）。
    private var frames: FrameMailbox<CameraSample>!
    init(kind: String) {
        self.kind = kind
        diagnosticVideo = kind == "STRABISMUS" ? StrabismusDiagnosticVideo() : nil
        // 干眼只用关键点与眨眼，不做瞳孔 / 角膜反光测量
        camera.measureOptics = kind == "STRABISMUS" || kind == "PRESBYOPIA"
        camera.opticalPrecision = kind == "STRABISMUS"
        camera.widePortrait = kind == "PRESBYOPIA"
        previewView.previewLayer.session = camera.captureSession
        previewView.previewLayer.videoGravity = .resizeAspectFill
        if kind == "STRABISMUS" {
            controller.setEyeNetworks(value: ModelEyeNetworks(runtime: AppleEyeTensors.shared))
            controller.setDiagnosticObserver(observer: { [weak self] json in self?.diagnosticVideo?.event(json) })
            camera.onAnalyzedFrame = { [weak self] buffer, face, time in self?.diagnosticVideo?.capture(buffer, face: face, time: time) }
        }
        frames = FrameMailbox<CameraSample>(limit: 8) { [weak self] batch in
            guard let self = self, !self.closed else { return }
            if !batch.isEmpty { self.lastCameraFrame = Date() }
            for f in batch {
                self.controller.cameraFace(face: f.face, imageWidth: f.width, imageHeight: f.height,
                    focalLengthPx: f.focal, timeMs: f.time, brightness: f.brightness,
                    sourceTimestampMs: f.sourceTimestampMs ?? -1, exposureSec: f.exposureSec ?? 0,
                    distanceScale: f.distanceScale)
            }
        }
        camera.onFrame = { [weak self] frame in self?.frames.post(frame) }
        camera.onPressure = { [weak self] note in DispatchQueue.main.async { self?.cameraNote = note } }
        camera.onError = { [weak self] message in
            DispatchQueue.main.async { self?.error = message; self?.controller.cameraFailed(message: message) }
        }
        voice.onAnswer = { [weak self] text, echo in
            guard let self, self.isForeground, !self.closed, !self.settingsPresented,
                self.allowsVoiceAnswer, self.voice.answersEnabled else { return 0 }
            return Int(self.controller.voiceAnswer(text: text, echoOf: echo))
        }
    }
    func prepare(pixelsPerMm: Float) {
        guard !prepared else { return }
        prepared = true
        let screen = UIScreen.main
        controller.configureDisplay(widthPixels: Int32(screen.bounds.width * screen.scale),
            heightPixels: Int32(screen.bounds.height * screen.scale), pixelsPerMm: pixelsPerMm)
        controller.selectTest(name: kind)
        voice.prepareForTest(); feedback.prepare()
        let task = Timer(timeInterval: 1.0 / 30.0, repeats: true) { [weak self] _ in self?.refresh() }
        timer = task; RunLoop.main.add(task, forMode: .common)
        refresh()
    }
    func refresh() {
        guard prepared, !closed else { return }
        let cues = controller.feedbackJson(enabled: isForeground && !settingsPresented && (feedback.soundEnabled || feedback.hapticsEnabled))
        if let data = cues.data(using: .utf8), let events = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]] {
            for event in events {
                if let name = event["name"] as? String, let sound = event["sound"] as? String,
                    let pause = event["microphonePauseMs"] as? Int {
                    feedback.play(name: name, sound: sound, microphonePauseMs: pause, voice: voice)
                }
            }
        }
        let snapshot = controller.snapshotJson()
        if snapshot != lastSnapshot {
            lastSnapshot = snapshot
            state = Self.object(snapshot)
        }
        feedback.setWateringMusic(isForeground && !settingsPresented && !exitConfirmationPresented && bool("playWateringMusic"))
        speakPrompts()
        voice.setListening(isForeground && !settingsPresented && allowsVoiceAnswer && bool("voiceActive"))
        updateGestureAnswers()
    }

    private func updateGestureAnswers() {
        let active = isForeground && !closed && !settingsPresented && !exitConfirmationPresented &&
            bool("gestureActive") && GestureAnswerPreference.isEnabled
        guard active != gestureActive else { return }
        gestureActive = active
        gestureGeneration += 1
        controller.resetGestureAnswers()
        if active {
            let generation = gestureGeneration
            camera.setHandAnalyzer(HandGestureAnalyzer { [weak self] direction, time in
                guard let self, self.gestureActive, self.gestureGeneration == generation else { return }
                self.controller.gestureSample(direction: direction, capturedAt: time)
            })
        } else {
            camera.setHandAnalyzer(nil)
        }
    }

    func setExitConfirmationPresented(_ value: Bool) {
        exitConfirmationPresented = value
        updateGestureAnswers()
    }
    /// 与安卓同一套播报：距离偏离优先，持续偏离最多再提醒两次；回到合适距离先肯定一句，主提示有变化再接着说。
    private func speakPrompts() {
        guard isForeground, !settingsPresented, !calibratingDistance else { return }
        let phase = string("phase")
        let preview = phase == "ENVIRONMENT" || (phase == "Setup" && kind == "DRY_EYE")
        if phase != spokenPhase {
            spokenPhase = phase
            entrySpeechUntil = .distantPast
            moveSpoken = false
            if phase == "Profile" || phase == "PROFILE" {
                intakePage = -1
                readQuestion(controller.checkWelcome())
            } else if preview {
                // 首次入镜口令先于距离纠偏，不等摄像头稳定或上一个问题播完。
                let first = kind == "DRY_EYE" ? "请正对手机，保持三十五厘米。" : string("voiceCue")
                readQuestion(first)
                entrySpeechUntil = Date().addingTimeInterval(2.4)
            }
        }
        if pushApproaching && !moveSpoken {
            moveSpoken = true
            readQuestion(ScreeningInstructions.shared.pushSpeech)
            entrySpeechUntil = Date().addingTimeInterval(4.0)
        }
        // 引导先于距离纠偏。遮盖动作切换时立即替换上一句，保持姿势时不重读。
        let task = kind == "STRABISMUS" && !bool("stabilityInterrupted") &&
            ["FIXATION", "FAR_FIXATION", "COVER", "PURSUIT"].contains(phase)
        if task {
            let cue = string("voiceCue")
            if cue != alignmentTaskCue {
                alignmentTaskCue = cue
                readQuestion(cue)
                entrySpeechUntil = Date().addingTimeInterval(4.5)
            }
            if phase == "COVER" && !bool("guidePending") { return }
        } else {
            if !alignmentTaskCue.isEmpty { entrySpeechUntil = .distantPast }
            alignmentTaskCue = ""
        }
        if phase == "Profile" || phase == "PROFILE" || Date() < entrySpeechUntil { return }
        if number("alignmentCountdown") > 0 {
            promptWork?.cancel()
            voice.discardQueuedPrompt()
            lastPrompt = ""
            return
        }
        let coverCue = string("presbyopiaCoverHint")
        let aligning = !bool("guidePending") && !coverCue.isEmpty &&
            (phase == "NEAR_VISION" || (phase == "PUSH_UP" && string("pushStage") == "READY"))
        let base: String
        if preview || task {
            base = ""
        } else if kind == "PRESBYOPIA" || kind == "STRABISMUS" {
            base = string("voiceCue")
        } else if phase == "Rest" {
            let tip = string("restTip")
            base = Int(number("secondsLeft")) <= 1 ? "请睁开眼睛" : (tip.isEmpty ? "请闭上眼睛休息" : tip)
        } else if phase == "OpenCue" {
            base = ScreeningInstructions.shared.openTransitionSpeech
        } else { base = string("instruction") }
        // 建立双眼基线时，单眼未识别的语音不能盖过“请露出双眼”。
        let detectedZone = (state["distanceZone"] as? NSNumber)?.int32Value ?? 0
        let zone: Int32 = aligning && detectedZone >= 2 ? 0 : detectedZone
        let moveTo = bool("guidePending") ? nil : (state["distanceMoveToCm"] as? NSNumber)?.intValue
        let movePrompt = moveTo.map { "请移动到 \($0) 厘米处。" }
        let distanceText = alignmentBlocked ? alignmentCue :
            (movePrompt ?? (zone != 0 ? controller.distancePrompt(zone: zone, count: 0) : nil))
        let prompt = bool("stabilityInterrupted") ? base : (distanceText ?? base)
        if prompt.isEmpty {
            if !lastPrompt.isEmpty {
                promptWork?.cancel()
                voice.discardQueuedPrompt()
                lastPrompt = ""
                lastBase = ""
                lastWasDistance = false
                lastWasMove = false
            }
            return
        }
        if prompt != lastPrompt {
            lastPrompt = prompt; promptWork?.cancel()
            voice.discardQueuedPrompt()
            let isDistance = distanceText != nil
            let isMove = moveTo != nil
            // 「请移动到 xx 厘米处」到位后不说肯定（提示音代替），主提示没变也不重读：远近切换每题都换距离
            if !isDistance && base == lastBase {
                lastWasMove = false
                lastWasDistance = false
                return
            }
            // 语音缓冲区只用来防止反复提醒。没有测距或尚未真正达标时不能肯定距离。
            let confirm = lastWasDistance && kind != "STRABISMUS" && !bool("guidePending") && bool("distanceInRange")
            schedule(prompt, delay: isDistance && !isMove ? 1.5 : 0.65, interrupt: isDistance || (phase == "PUSH_UP" && !pushDistanceReady), confirmDistance: !isDistance && confirm) { [weak self] in
                guard let self = self else { return }
                self.lastWasDistance = isDistance && !isMove
                self.lastWasMove = isMove
                if isDistance { self.distanceRepeat = 1; self.lastDistanceAt = Date() } else { self.lastBase = base }
            }
        } else if let current = distanceText, lastWasDistance, !lastWasMove, moveTo == nil, distanceRepeat <= 2, Date().timeIntervalSince(lastDistanceAt) >= 10 {
            lastDistanceAt = Date()
            if let again = (alignmentBlocked || moveTo != nil) ? Optional(current) : controller.distancePrompt(zone: zone, count: Int32(distanceRepeat)) {
                distanceRepeat += 1; schedule(again, delay: 0) {}
            }
        }
    }
    /// 状态稳定 650 ms 后才开口，避免测距波动不断打断；后台、设置菜单期间不播报。
    private func schedule(_ prompt: String, delay: Double = 0.65, interrupt: Bool = true,
                          confirmDistance: Bool = false, spoken: @escaping () -> Void) {
        promptWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self = self, self.isForeground, !self.closed, !self.settingsPresented, !self.calibratingDistance else { return }
            // 等待期间可能移出有效范围，开口前再核对一次。
            let confirm = confirmDistance && self.bool("distanceInRange") && !self.bool("guidePending")
            let text = confirm ? self.controller.distanceOkPrompt + (prompt != self.lastBase ? prompt : "") : prompt
            self.voice.speak(self.controller.speechText(text: text), interrupt: interrupt); spoken()
        }
        promptWork = work; DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
    }
    func string(_ key: String) -> String { state[key] as? String ?? "" }
    func bool(_ key: String) -> Bool { state[key] as? Bool ?? false }
    func number(_ key: String) -> Double { (state[key] as? NSNumber)?.doubleValue ?? 0 }
    // 引导页短暂切换时不打断正常采集；停帧后只自动重连一次。
    @MainActor func previewStalled() -> Bool {
        prepared && kind == "PRESBYOPIA" && isForeground && !closed && !settingsPresented &&
            !bool("pausedForBackground") && !["PROFILE", "RESULT"].contains(string("phase")) &&
            Date().timeIntervalSince(lastCameraFrame) > 2.5
    }
    @MainActor func reconnectPreview() {
        guard previewStalled(), Date().timeIntervalSince(lastReconnect) > 2 else { return }
        lastReconnect = Date()
        act("retryCamera")
    }

    func act(_ name: String) { controller.action(name: name); refresh() }
    func answer(_ direction: Int) { controller.answer(direction: Int32(direction), byVoice: false); refresh() }
    func schedulePresented(_ id: Int32) { if id > 0 { presentation.schedule(id) } }
    /// 这位成员做当前测试还缺的资料项（共用规则）。
    func missing(_ s: SubjectProfileItem) -> [String] {
        (try? JSONSerialization.jsonObject(with: Data(controller.missingJson(profileJson: s.jsonText).utf8))) as? [String] ?? []
    }
    /// 选定被测者：资料带入共用引擎；有测前快问的（含老视戴镜问卷）答完 [confirmCheck]。
    func useSubject(_ s: SubjectProfileItem) {
        error = nil
        _ = controller.useSubject(profileJson: s.jsonText)
        refresh()
    }
    /// 当前测试有没有测前快问（共用 PreTestCheck；老视为戴镜问卷）。
    var checkNeeded: Bool { controller.checkNeeded() }
    /// 测前快问的预填答案（老视换镜重测时只保留看远清晰度）。
    var checkInitial: [String: String] {
        (try? JSONSerialization.jsonObject(with: Data(controller.checkInitialJson().utf8))) as? [String: String] ?? [:]
    }
    /// 按已选答案应显示的测前快问题目（与资料编辑页同一题目格式）。
    func checkQuestions(_ answers: [String: String]) -> [[String: Any]] {
        (try? JSONSerialization.jsonObject(with: Data(controller.checkQuestionsJson(answersJson: Self.json(answers)).utf8))) as? [[String: Any]] ?? []
    }
    func checkComplete(_ answers: [String: String]) -> Bool { controller.checkComplete(answersJson: Self.json(answers)) }
    func choose(_ answers: [String: String], key: String, option: String) -> [String: String] {
        let updated = controller.chooseCheck(answersJson: Self.json(answers), key: key, option: option)
        return (try? JSONSerialization.jsonObject(with: Data(updated.utf8))) as? [String: String] ?? answers
    }
    func previousQuestion() {
        guard intakePage >= 0 else { return }
        intakeTap()
        intakePage -= 1
    }
    func readQuestion(_ text: String) {
        guard prepared, isForeground, !closed, !settingsPresented, !text.isEmpty else { return }
        promptWork?.cancel()
        voice.discardQueuedPrompt()
        lastPrompt = ""; lastBase = ""; lastWasDistance = false; lastWasMove = false
        voice.speak(controller.speechText(text: text), interrupt: true)
    }
    func intakeTap(next: Bool = false) {
        guard isForeground, !closed, !settingsPresented else { return }
        feedback.play(name: next ? "PHASE" : "ANSWER", sound: next ? "eye_phase" : "eye_answer",
                      microphonePauseMs: next ? 230 : 110, voice: voice)
    }
    /// 测前快问答完：答案只写入本次记录，进入准备页。
    func confirmCheck(_ answers: [String: String], guest: Bool = false) {
        error = nil
        let json = Self.json(answers)
        let confirmed = guest ? controller.confirmGuestCheck(answersJson: json) : controller.confirmCheck(answersJson: json)
        if !confirmed { error = "请先回答完这几个问题，并确认资料里已填出生年份。" }
        refresh()
    }
    private static func json(_ answers: [String: String]) -> String {
        (try? JSONSerialization.data(withJSONObject: answers)).flatMap { String(data: $0, encoding: .utf8) } ?? "{}"
    }
    // MARK: 色觉自测（不用相机，流程与判定在共用 ColorVisionEngine）

    func colorAnswer(_ option: String) { controller.colorAnswer(option: option); refresh() }
    func colorPlateShown() { controller.colorPlateShown() }
    private var colorDots: [String: [Double]] = [:]
    /// 一张图的色点（扁平数组 x, y, r, argb），每张只向共用代码取一次。
    func colorPlateDots(_ plateId: String) -> [Double] {
        if let cached = colorDots[plateId] { return cached }
        let values = (try? JSONSerialization.jsonObject(with: Data(controller.colorPlateDotsJson(plateId: plateId).utf8))) as? [Double] ?? []
        colorDots[plateId] = values
        return values
    }
    func interrupt() {
        isForeground = false
        feedback.stop(); _ = controller.feedbackJson(enabled: false)
        promptWork?.cancel(); presentation.cancel(); voice.stop(); camera.stop(); frames.clear(); controller.interrupt(); refresh()
    }
    func resume() {
        isForeground = true; _ = controller.feedbackJson(enabled: false); lastPrompt = ""
        voice.prepareForTest(); feedback.prepare(); controller.resume(); refresh()
    }
    func setHelpPresented(_ value: Bool) {
        controller.setHelpPresented(presented: value)
        setSettingsPresented(value)
    }
    func setSettingsPresented(_ value: Bool) {
        settingsPresented = value
        if value { promptWork?.cancel(); voice.stop(); feedback.stop() }
        else { lastPrompt = ""; lastSnapshot = "" }
        _ = controller.feedbackJson(enabled: false)
        refresh()
    }
    func close() {
        guard !closed else { return }
        closed = true; updateGestureAnswers(); timer?.invalidate(); promptWork?.cancel(); presentation.cancel(); voice.close(); feedback.stop(); camera.stop(); frames.clear(); controller.close()
    }
    static func object(_ text: String) -> [String: Any] {
        guard let data = text.data(using: .utf8) else { return [:] }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
    }
}

/// 与安卓的两次 withFrameNanos 对齐：经过两个显示刷新回调后才标记题目已呈现。
private final class FramePresentationMarker: NSObject {
    private let presented: (Int32) -> Void
    private var link: CADisplayLink?
    private var id: Int32 = 0
    private var ticks = 0
    init(_ callback: @escaping (Int32) -> Void) { presented = callback; super.init() }
    func schedule(_ id: Int32) {
        cancel(); self.id = id; ticks = 0
        let next = CADisplayLink(target: self, selector: #selector(tick))
        link = next; next.add(to: .main, forMode: .common)
    }
    @objc private func tick() { ticks += 1; if ticks >= 2 { let trial = id; cancel(); presented(trial) } }
    func cancel() { link?.invalidate(); link = nil }
}
