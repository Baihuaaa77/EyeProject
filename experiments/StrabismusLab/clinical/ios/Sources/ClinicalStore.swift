import AVFoundation
import EyeScreening
import SwiftUI
import UIKit

/// 主线程只处理交互与实际显示时钟。相机队列拥有本条记录和引擎，结束后移交归档。
final class ClinicalStore: NSObject, ObservableObject {
    enum Page { case desk, guide, collecting, saving }
    @Published private(set) var page = Page.desk
    @Published private(set) var visit = Visit(subject: "—")
    @Published private(set) var guide: ClinicalGuide?
    @Published private(set) var count = 0
    @Published private(set) var lit = true
    @Published private(set) var percent = 0
    @Published private(set) var message = ""
    @Published private(set) var busy = false
    @Published var needPermission = false
    private(set) var config: LabProtocolConfig?
    private let files = ClinicalFiles()
    private let camera = StrabismusLabCamera()
    private let cues = ClinicalCues()
    private var timer: CADisplayLink?
    private var initialBrightness: CGFloat?
    private var initialIdle = false
    private var pressed: Int64 = -1
    private var lastFrame: Int64 = 0
    private var backgroundJob: UIBackgroundTaskIdentifier = .invalid
    // 以下两个引用只在相机队列读写。
    private var current: ClinicalRun?
    private var archive: ClinicalArchive?
    private static var ms: Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }
    private static var deviceID: String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: info.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }

    override init() {
        super.init()
        load()
        camera.onError = { [weak self] _ in self?.stop("CAMERA_ERROR") }
        camera.onFrame = { [weak self] frame, intrinsics, ms, meta, buffer in
            guard let self, let run = self.current else { return }
            self.archive?.prepare(buffer)
            let row = run.frame(frame: frame, intrinsics: intrinsics, nowMs: ms, meta: meta)
            if let row { self.archive?.append(buffer, index: run.frameCount, host: ms, patch: row) }
            let next = run.pressedMs < 0 ? run.guide : nil
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.lastFrame = Self.ms
                guard self.page == .guide, let next else { return }
                if self.guide?.hint != next.hint || self.guide?.ready != next.ready {
                    self.cues.hint(next.hint, ready: next.ready)
                }
                if self.guide?.hint != next.hint || self.guide?.reading != next.reading ||
                    self.guide?.ready != next.ready { self.guide = next }
            }
            if run.report != nil { self.closeOnCameraQueue("") }
        }
    }

    private func load(next: Bool = false) {
        do {
            visit = try next ? files.advance() : files.visit()
            message = ""
        } catch {
            message = "无法打开本机记录，请检查存储空间"
        }
    }

    func select(_ glasses: Bool) {
        guard page == .desk, !visit.attempted, !busy else { return }
        visit.glasses = glasses
    }

    func register(_ entry: SpctInput) {
        guard page == .desk, !visit.attempted, !busy else { return }
        visit.spct = entry
        message = ""
    }

    func advance() {
        guard page == .desk, !busy, visit.attempted else { return }
        cues.hush()
        load(next: true)
    }

    func prepare() {
        guard page == .desk, !busy, visit.completed < 2, visit.spct?.ready != false, visit.subject != "—", visit.glasses != nil else { return }
        guard files.enoughSpace else {
            message = "空间不足，请先导出并腾出空间"
            return
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: open()
        case .notDetermined:
            busy = true
            AVCaptureDevice.requestAccess(for: .video) { [weak self] allowed in
                DispatchQueue.main.async {
                    guard let self else { return }
                    self.busy = false
                    if !allowed { self.needPermission = true }
                    else if UIApplication.shared.applicationState != .background { self.open() }
                }
            }
        default: needPermission = true
        }
    }

    private func open() {
        guard page == .desk, let glasses = visit.glasses else { return }
        let model = Self.deviceID
        let offset = ["iPhone15,2", "iPhone15,3", "iPhone15,4", "iPhone15,5", "iPhone16,", "iPhone17,", "iPhone18,"]
            .contains { model.hasPrefix($0) } ? 7.3 : 0.0
        let bundle = Bundle.main
        let run = ClinicalRun(subject: visit.subject, glasses: glasses, take: Int32(visit.completed + 1),
                              platform: "iOS", model: model,
                              version: bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "",
                              revision: bundle.object(forInfoDictionaryKey: "LabGitCommit") as? String ?? "",
                              xMm: offset, nowMs: Self.ms)
        if let entry = visit.spct { run.attachSpct(entry: entry) }
        config = run.config
        camera.clinicalQueue { [weak self] in self?.current = run }
        pressed = -1
        message = ""
        guide = nil
        count = 0
        lit = true
        percent = 0
        lastFrame = Self.ms
        initialBrightness = UIScreen.main.brightness
        initialIdle = UIApplication.shared.isIdleTimerDisabled
        UIScreen.main.brightness = 1
        UIApplication.shared.isIdleTimerDisabled = true
        page = .guide
        cues.guide()
        let link = CADisplayLink(target: self, selector: #selector(tick))
        link.preferredFramesPerSecond = 60
        link.add(to: .main, forMode: .common)
        timer = link
        camera.start(searchRadius: 0.8)
    }

    func start() {
        guard page == .guide, guide?.ready == true, !busy else { return }
        busy = true
        camera.clinicalQueue { [weak self] in
            guard let self, let run = self.current else { return }
            let now = Self.ms
            guard run.press(nowMs: now, wallTimeMs: Int64(Date().timeIntervalSince1970 * 1000)) else {
                DispatchQueue.main.async { self.busy = false }
                return
            }
            do {
                self.archive = try ClinicalArchive(run: run)
                DispatchQueue.main.async {
                    guard self.page == .guide else { return }
                    self.pressed = now
                    self.count = Int(ClinicalS1.shared.countdown(elapsedMs: 0))
                    self.busy = false
                    self.page = .collecting
                    self.cues.begin()
                }
            } catch { self.closeOnCameraQueue("STORAGE") }
        }
    }

    @objc private func tick() {
        let now = Self.ms
        guard page == .collecting || page == .guide else { return }
        let setting = UIScreen.main.brightness
        if setting < 0.999 { UIScreen.main.brightness = 1 }
        if now - lastFrame > 8000 || (pressed >= 0 && now - pressed > ClinicalS1.shared.timeoutMs()) {
            stop("CAMERA_TIMEOUT")
            return
        }
        if page == .guide && now - lastFrame > 650 && guide != nil {
            guide = nil
            cues.hush()
        }
        guard pressed >= 0 else { return }
        let elapsed = now - pressed
        let digit = Int(ClinicalS1.shared.countdown(elapsedMs: elapsed))
        if digit != count {
            count = digit
            if digit > 0 { cues.tick() }
            else {
                camera.setExposureLocked(true)
                cues.startLight()
            }
        }
        let bright = ClinicalS1.shared.illuminated(elapsedMs: elapsed)
        if bright != lit { lit = bright }
        let value = Int(ClinicalS1.shared.progress(elapsedMs: elapsed) * 100)
        if value != percent { percent = value }
        camera.clinicalQueue { [weak self] in self?.current?.display(nowMs: now, brightness: Double(setting)) }
    }

    private func restoreScreen() {
        timer?.invalidate()
        timer = nil
        if let level = initialBrightness {
            UIScreen.main.brightness = level
            initialBrightness = nil
            UIApplication.shared.isIdleTimerDisabled = initialIdle
        }
        cues.hush()
    }

    func resign() {
        guard page != .desk else { cues.hush(); return }
        if backgroundJob == .invalid {
            backgroundJob = UIApplication.shared.beginBackgroundTask(withName: "保存眼位采集") { [weak self] in
                self?.endBackgroundJob()
            }
        }
        stop("BACKGROUND")
    }

    private func endBackgroundJob() {
        if backgroundJob != .invalid {
            UIApplication.shared.endBackgroundTask(backgroundJob)
            backgroundJob = .invalid
        }
    }

    func stop(_ reason: String) {
        guard page == .guide || page == .collecting else { return }
        page = .saving
        restoreScreen()
        camera.clinicalQueue { [weak self] in self?.closeOnCameraQueue(reason) }
    }

    private func closeOnCameraQueue(_ reason: String) {
        guard let run = current else { return }
        current = nil
        let file = archive
        archive = nil
        camera.stop()
        if run.report == nil && run.pressedMs >= 0 { run.interrupt(nowMs: Self.ms, reason: reason) }
        let attempted = run.pressedMs >= 0
        DispatchQueue.main.async {
            self.page = .saving
            self.restoreScreen()
        }
        let done: (Bool, String) -> Void = { [weak self] complete, problem in
            DispatchQueue.main.async {
                guard let self else { return }
                let old = self.visit
                self.load()
                if !self.visit.attempted { self.visit = old }
                self.busy = false
                self.config = nil
                self.guide = nil
                self.pressed = -1
                self.page = .desk
                if !complete {
                    if reason == "STORAGE" || problem == "STORAGE" { self.message = "无法写入，请检查存储空间" }
                    else if !problem.isEmpty { self.message = "保存核验异常，请保留记录并联系研究人员（\(problem)）" }
                    else if attempted { self.message = "拍摄中断，请重新采集本条" }
                    else if reason.hasPrefix("CAMERA") { self.message = "相机不可用，请重新打开" }
                }
                if attempted && UIApplication.shared.applicationState == .active {
                    self.cues.saved(self.visit.completed, complete: complete, speakResult: problem.isEmpty && reason != "STORAGE")
                }
                self.endBackgroundJob()
            }
        }
        if let file { file.finish(run, completion: done) } else { done(false, "") }
    }
}
