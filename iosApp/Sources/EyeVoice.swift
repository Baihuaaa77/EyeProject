import Foundation
import Combine
import AVFoundation
import Speech

/// 三项测试使用同一发声人。播报与音效期间不停止收听（每次停再启动都会丢掉这段时间说的话），
/// 播报期间及结束后 600 ms 内只丢弃提示语里也出现的指令（回声），并丢弃该识别会话已累积的文字。
final class EyeVoice: NSObject, ObservableObject, AVSpeechSynthesizerDelegate {
    @Published var enabled = UserDefaults.standard.object(forKey: "eye.speechEnabled") as? Bool ?? true {
        didSet { UserDefaults.standard.set(enabled, forKey: "eye.speechEnabled"); if !enabled { stop() } }
    }
    /// 语音辅助偏好独立于本次作答选择，未授权时仍可点按。
    @Published var answersEnabled = UserDefaults.standard.object(forKey: "eye.answersEnabled") as? Bool ?? true {
        didSet {
            UserDefaults.standard.set(answersEnabled, forKey: "eye.answersEnabled")
            if !answersEnabled { cancelVoiceAnswer() }
        }
    }
    /// 用户在设置里选的发声人；为空时自动挑选。
    @Published var voiceIdentifier = UserDefaults.standard.string(forKey: "eye.voiceIdentifier") ?? "" {
        didSet { UserDefaults.standard.set(voiceIdentifier, forKey: "eye.voiceIdentifier") }
    }
    @Published var volume = UserDefaults.standard.object(forKey: "eye.speechVolume") as? Double ?? 1 {
        didSet { UserDefaults.standard.set(volume, forKey: "eye.speechVolume") }
    }
    /// 语速倍率 0.7–1.4，乘在系统默认语速上。
    @Published var rate = UserDefaults.standard.object(forKey: "eye.speechRate") as? Double ?? 1.05 {
        didSet { UserDefaults.standard.set(rate, forKey: "eye.speechRate") }
    }
    @Published private(set) var status = ""
    @Published private(set) var answerUnavailable = false
    /// 正在说话时到来的非紧急提示：等这句说完再说最新的一条，避免逐句打断。
    private var queued: String?
    /// 识别到的文字与回声来源（正在或刚刚播报的文本）；返回 1 已作答、0 无指令、-1 回声。
    var onAnswer: ((String, String?) -> Int)?
    private var lastSpoken = ""
    private let synthesizer = AVSpeechSynthesizer()
    private let recognizer = SFSpeechRecognizer(locale: Locale(identifier: "zh-CN"))
    private let audio = AVAudioEngine()
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var hasTap = false
    @Published private(set) var authorized = false
    private var wanted = false
    private var generation = 0
    private var permissionGeneration = 0
    /// 播报结束后的回声保护截止时间。
    private var echoUntil = Date.distantPast
    private var retryAfter = Date.distantPast

    override init() {
        super.init(); synthesizer.delegate = self
        authorized = SFSpeechRecognizer.authorizationStatus() == .authorized && AVAudioSession.sharedInstance().recordPermission == .granted
    }

    /// 准备时只读授权，用户在引导页选择语音后再申请权限。
    func prepareForTest(useVoice: Bool) {
        authorized = SFSpeechRecognizer.authorizationStatus() == .authorized && AVAudioSession.sharedInstance().recordPermission == .granted
        EyeAudioSession.activate(recording: useVoice && answersEnabled && authorized)
        if authorized { answerUnavailable = false; describeRecognizer() }
    }

    /// 检查权限不启动录音。仅本次作答开关提供回调，关闭或退出后忽略迟到的授权。
    func requestPermission(onResult: ((Bool) -> Void)? = nil) {
        permissionGeneration += 1
        let ticket = permissionGeneration
        let resolve: (Bool) -> Void = { [weak self] allowed in
            guard let self, self.permissionGeneration == ticket else { return }
            self.authorized = allowed
            self.answerUnavailable = !allowed
            if allowed { self.describeRecognizer() }
            else { self.status = "请在系统设置中允许麦克风和语音识别。" }
            onResult?(allowed)
        }
        SFSpeechRecognizer.requestAuthorization { [weak self] speech in
            DispatchQueue.main.async {
                guard let self, self.permissionGeneration == ticket else { return }
                guard speech == .authorized else { resolve(false); return }
                AVAudioSession.sharedInstance().requestRecordPermission { microphone in
                    DispatchQueue.main.async { resolve(microphone) }
                }
            }
        }
    }

    func cancelVoiceAnswer() {
        permissionGeneration += 1
        setListening(false)
        EyeAudioSession.activate(recording: false)
    }

    private func describeRecognizer() {
        guard answersEnabled, authorized else { return }
        status = recognizer?.supportsOnDeviceRecognition == true ? "语音作答已就绪（离线识别，录音不离开手机）。"
            : "本机未下载离线中文识别，将使用苹果系统在线识别；也可以直接用方向按钮。"
    }

    /// [interrupt] 为 true 时（距离提醒）立即打断当前播报；否则等当前这句说完。
    func speak(_ text: String, interrupt: Bool = true) {
        guard enabled, !text.isEmpty else { return }
        if !interrupt && synthesizer.isSpeaking { queued = text; return }
        queued = nil
        synthesizer.stopSpeaking(at: .immediate)
        lastSpoken = text
        let utterance = AVSpeechUtterance(string: text)
        utterance.voice = selectedVoice
        utterance.rate = min(AVSpeechUtteranceMaximumSpeechRate, AVSpeechUtteranceDefaultSpeechRate * Float(rate))
        utterance.volume = Float(volume)
        utterance.pitchMultiplier = 1
        utterance.preUtteranceDelay = 0.05
        synthesizer.speak(utterance)
    }

    /// 可选的普通话发声人：去掉 Eloquence 合成器与趣味声音（机器腔、怪声），高品质排在前面。
    static var chineseVoices: [AVSpeechSynthesisVoice] {
        AVSpeechSynthesisVoice.speechVoices()
            .filter { $0.language == "zh-CN" && !$0.identifier.contains("eloquence") && !isNovelty($0) }
            .sorted { Self.rank($0) != Self.rank($1) ? Self.rank($0) > Self.rank($1) : $0.name < $1.name }
    }

    private var selectedVoice: AVSpeechSynthesisVoice? {
        if !voiceIdentifier.isEmpty, let chosen = AVSpeechSynthesisVoice(identifier: voiceIdentifier) { return chosen }
        let voices = Self.chineseVoices
        // 同等音质下优先系统默认的普通话声音（通常为婷婷），其次排序第一的声音。
        let system = AVSpeechSynthesisVoice(language: "zh-CN")
        if let best = voices.first, let system = system, Self.rank(system) >= Self.rank(best),
           voices.contains(where: { $0.identifier == system.identifier }) {
            return system
        }
        return voices.first ?? system
    }

    static func rank(_ voice: AVSpeechSynthesisVoice) -> Int {
        switch voice.quality { case .premium: return 3; case .enhanced: return 2; default: return 1 }
    }

    private static func isNovelty(_ voice: AVSpeechSynthesisVoice) -> Bool {
        if #available(iOS 17.0, *) { return voice.voiceTraits.contains(.isNoveltyVoice) || voice.voiceTraits.contains(.isPersonalVoice) }
        return false
    }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        echoUntil = Date().addingTimeInterval(0.6)
        if let next = queued { queued = nil; DispatchQueue.main.async { self.speak(next) } }
    }
    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) { echoUntil = Date().addingTimeInterval(0.6) }

    func setListening(_ value: Bool) {
        wanted = value
        guard wanted, answersEnabled, authorized, Date() >= retryAfter else {
            if task != nil { stopListening() }; return
        }
        if task == nil { startListening() }
    }

    private func startListening() {
        guard let recognizer, recognizer.isAvailable else {
            if !answerUnavailable { answerUnavailable = true; status = "语音不可用，请点按" }
            retryAfter = Date().addingTimeInterval(1)
            return
        }
        do {
            EyeAudioSession.activate(recording: true)
            let next = SFSpeechAudioBufferRecognitionRequest()
            next.shouldReportPartialResults = true
            // 优先设备端识别；本机没有离线中文模型时使用系统在线识别（与安卓回退系统识别服务一致）。
            next.requiresOnDeviceRecognition = recognizer.supportsOnDeviceRecognition
            next.taskHint = .confirmation
            next.contextualStrings = ["上", "下", "左", "右", "看不清", "跳过", "模糊", "开始", "好了"]
            request = next
            let input = audio.inputNode
            let format = input.outputFormat(forBus: 0)
            guard format.sampleRate > 0 && format.channelCount > 0 else { throw NSError(domain: "EyeVoice", code: 1) }
            input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in next.append(buffer) }
            hasTap = true; audio.prepare(); try audio.start()
            generation += 1; let ticket = generation
            task = recognizer.recognitionTask(with: next) { [weak self] result, error in
                DispatchQueue.main.async {
                    guard let self = self, ticket == self.generation, self.wanted else { return }
                    if let result = result {
                        let text = result.bestTranscription.formattedString
                        let echo: String? = self.synthesizer.isSpeaking || Date() < self.echoUntil ? self.lastSpoken : nil
                        // 由共同解析器判断完整短指令，部分结果先完成一次作答，再启动新会话；
                        // 回声同样重启会话，丢掉已累积的提示语文字，免得播报结束后被当成作答。
                        switch self.onAnswer?(text, echo) ?? 0 {
                        case 1:
                            self.stopListening(); self.retryAfter = Date().addingTimeInterval(0.2)
                            self.status = "听到：\(text)"
                            return
                        case -1:
                            self.stopListening(); self.retryAfter = Date().addingTimeInterval(0.05)
                            return
                        default: break
                        }
                    }
                    if error != nil || result?.isFinal == true {
                        self.stopListening(); self.retryAfter = Date().addingTimeInterval(error == nil ? 0.2 : 1)
                        if error != nil { self.status = "语音暂未识别，请重说或用按钮" }
                    }
                }
            }
            answerUnavailable = false
            status = "正在听"
        } catch {
            stopListening()
            retryAfter = Date().addingTimeInterval(2)
            answerUnavailable = true
            status = "麦克风启动失败，请点按"
        }
    }

    func stopListening() {
        generation += 1; task?.cancel(); task = nil; request?.endAudio(); request = nil
        if status == "正在听" { status = "" }
        if audio.isRunning { audio.stop() }
        if hasTap { audio.inputNode.removeTap(onBus: 0); hasTap = false }
    }
    func stop() { queued = nil; synthesizer.stopSpeaking(at: .immediate); stopListening(); echoUntil = Date().addingTimeInterval(0.6) }
    /// 退出测试：主线程只做停播报、取消识别这类即时操作；停录音引擎、移除收音、停用音频会话交给后台串行队列，
    /// 避免录音 I/O 未停就停用会话时主线程被阻塞（表现为退出测试后整页无响应）。
    func close() {
        permissionGeneration += 1
        wanted = false; queued = nil; generation += 1
        synthesizer.stopSpeaking(at: .immediate)
        task?.cancel(); task = nil; request?.endAudio(); request = nil
        let tap = hasTap; hasTap = false
        EyeAudioSession.deactivate(after: audio, removeTap: tap)
    }
}
