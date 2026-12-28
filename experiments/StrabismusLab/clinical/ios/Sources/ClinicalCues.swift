import AVFoundation
import UIKit

/// 语音与 Android 同源，使用系统媒体音量，不打断其他应用的音频会话。
final class ClinicalCues {
    private var clips: [String: AVAudioPlayer] = [:]
    private var voice: AVAudioPlayer?
    private var pending: DispatchWorkItem?
    private var last = ""
    private var lastAt: TimeInterval = 0
    private let tap = UIImpactFeedbackGenerator(style: .light)

    init() {
        let audio = AVAudioSession.sharedInstance()
        try? audio.setCategory(.playback, mode: .default, options: [.mixWithOthers])
        for name in ["guide", "near", "far", "pose", "ready", "blue", "one", "two", "pause",
                     "eye_start", "eye_complete", "eye_warning", "eye_count"] {
            let effect = name.hasPrefix("eye_")
            if let file = Bundle.main.url(forResource: effect ? name : "s1_" + name, withExtension: effect ? "wav" : "m4a"),
               let player = try? AVAudioPlayer(contentsOf: file) {
                player.prepareToPlay()
                clips[name] = player
            }
        }
    }

    private func sound(_ name: String, _ level: Float) {
        guard let clip = clips[name] else { return }
        clip.volume = level
        clip.currentTime = 0
        clip.play()
    }

    private func speak(_ name: String) {
        voice?.stop()
        voice = clips[name]
        last = name
        lastAt = ProcessInfo.processInfo.systemUptime
        sound(name, 1)
    }

    func hush() {
        pending?.cancel()
        pending = nil
        voice?.stop()
        last = ""
    }

    func guide() {
        hush()
        try? AVAudioSession.sharedInstance().setActive(true)
        tap.prepare()
        speak("guide")
    }

    func hint(_ text: String, ready: Bool) {
        pending?.cancel()
        let key = ready ? "ready" : text.contains("后退") ? "near" : text.contains("靠近") ? "far" :
            text.contains("头部") ? "pose" : "guide"
        let since = ProcessInfo.processInfo.systemUptime - lastAt
        guard key != last || since >= 6 else { return }
        let item = DispatchWorkItem { [weak self] in
            if ready { self?.tap.impactOccurred(intensity: 0.55) }
            self?.speak(key)
        }
        pending = item
        DispatchQueue.main.asyncAfter(deadline: .now() + max(ready ? 0.45 : 1.05, 2.55 - since), execute: item)
    }

    func begin() {
        hush()
        tap.impactOccurred(intensity: 0.7)
        sound("eye_count", 0.26)
        speak("blue")
    }

    func tick() {
        tap.impactOccurred(intensity: 0.4)
        sound("eye_count", 0.2)
    }
    func startLight() { sound("eye_start", 0.3) }

    func saved(_ count: Int, complete: Bool, speakResult: Bool) {
        hush()
        UINotificationFeedbackGenerator().notificationOccurred(complete ? .success : .warning)
        sound(complete ? "eye_complete" : "eye_warning", 0.4)
        guard speakResult else { return }
        let item = DispatchWorkItem { [weak self] in self?.speak(complete ? (count == 2 ? "two" : "one") : "pause") }
        pending = item
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.36, execute: item)
    }
}
