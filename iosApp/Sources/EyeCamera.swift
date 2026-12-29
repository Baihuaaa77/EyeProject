import AVFoundation
import CoreMedia
import CoreVideo
import CoreImage
import ImageIO
import UIKit
import EyeScreening
import MediaPipeTasksVision

/// PixelBuffer 只在本帧处理期间可用；显式使用 BGRA→RGB 灰度，不用 YUV 亮度代替。
/// 像素由共用核心的 BgraPixels 一次读完（逐像素跨桥会把分析帧率拖到每秒几帧）。
///
/// 本对象会传进 Kotlin（共用几何与光学算法），Kotlin/Native 持有它直到自己下一次垃圾回收。
/// 若它一直引用相机的像素缓冲，缓冲池会被占满，相机只能等回收后才送下一帧（表现为每秒 1 帧、卡几秒又恢复）。
/// 所以本帧处理完立即 [release]，之后 Kotlin 那边只留一个不含像素的空壳。
final class CameraGrayImage: NSObject, GrayImage {
    private var buffer: CVPixelBuffer?
    let width: Int32
    let height: Int32
    init(_ buffer: CVPixelBuffer) {
        self.buffer = buffer
        width = Int32(CVPixelBufferGetWidth(buffer)); height = Int32(CVPixelBufferGetHeight(buffer))
        super.init()
    }
    /// 归还相机像素缓冲（本帧处理完立即调用）。
    func release() { buffer = nil }
    private func withPixels<T>(_ fallback: T, _ body: (UnsafeMutablePointer<UInt8>, Int32) -> T) -> T {
        guard let buffer = buffer else { return fallback }
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return fallback }
        return body(base.assumingMemoryBound(to: UInt8.self), Int32(CVPixelBufferGetBytesPerRow(buffer)))
    }
    func grayRegion(left: Int32, top: Int32, width: Int32, height: Int32) -> KotlinIntArray {
        withPixels(KotlinIntArray(size: width * height)) { bytes, stride in
            BgraPixels.shared.grayRegion(base: bytes, bytesPerRow: stride, left: left, top: top, width: width, height: height)
        }
    }
    func brightness() -> Float {
        withPixels(Float(0)) { bytes, stride in BgraPixels.shared.brightness(base: bytes, bytesPerRow: stride, width: width, height: height) }
    }
}

/// 相机队列 → 主线程的帧信箱：主线程忙时不无限排队。
/// 以前每帧各派发一次主线程任务，主线程跟不上时积压越来越多：画面处理越来越滞后（「迟钝」），
/// 看门狗按帧时间判断「未收到相机数据」。现在同一时刻最多一次待执行的派发，一次取走全部积压；
/// 积压超过 [limit] 帧时丢最旧的帧，延迟有上限。[dropped] 为累计丢弃数（诊断用）。
final class FrameMailbox<Frame> {
    private let lock = NSLock()
    private var pending: [Frame] = []
    private var scheduled = false
    private var droppedCount = 0
    private let limit: Int
    private let deliver: ([Frame]) -> Void
    init(limit: Int, deliver: @escaping ([Frame]) -> Void) { self.limit = limit; self.deliver = deliver }
    var dropped: Int { lock.lock(); defer { lock.unlock() }; return droppedCount }
    func post(_ frame: Frame) {
        lock.lock()
        pending.append(frame)
        if pending.count > limit { droppedCount += pending.count - limit; pending.removeFirst(pending.count - limit) }
        let schedule = !scheduled
        scheduled = true
        lock.unlock()
        if schedule { DispatchQueue.main.async { [weak self] in self?.drain() } }
    }
    /// 丢弃尚未送达的帧（页面关闭、相机停止时）。
    func clear() { lock.lock(); pending.removeAll(); lock.unlock() }
    private func drain() {
        lock.lock(); let batch = pending; pending.removeAll(); scheduled = false; lock.unlock()
        if !batch.isEmpty { deliver(batch) }
    }
}

/// 相机诊断读数（眨眼对比页显示）：相机送来的帧率、实际分析的帧率、每帧关键点检测与整帧耗时、推理后端。
struct CameraStats {
    var inputFps = 0.0
    var analyzedFps = 0.0
    var detectMs = 0.0
    var frameMs = 0.0
    var backend = ""
    /// 最近一秒系统丢掉的帧数与最近一次原因
    var droppedFps = 0.0
    var dropReason = ""
}

/// 整帧交给主线程，避免排队时混用另一帧的曝光时长。
struct CameraSample {
    let face: FaceMetrics?
    let width: Int32, height: Int32
    let focal: Float
    let distanceScale: Float
    let time: Int64
    let brightness: Float
    let sourceTimestampMs: Int64?
    let exposureSec: Double?
}

final class EyeCamera: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    var onFrame: ((CameraSample) -> Void)?
    var onError: ((String) -> Void)?
    /// 系统压力（发热、耗电）提示：降帧时给一句说明，恢复后为 nil。在相机队列回调。
    var onPressure: ((String?) -> Void)?
    /// 眨眼对比实验页用：同一帧的原始像素与共用几何结果，在相机队列上同步回调（回调返回前像素缓冲有效）。
    var onAnalyzedFrame: ((CVPixelBuffer, FaceMetrics?, Int64) -> Void)?
    /// 首页实时检测的预览用；正式测试不显示预览。预览层只能在会话空闲时（首次 start 之前）挂上，见 EyeLiveModel。
    var captureSession: AVCaptureSession { session }
    /// 是否测量瞳孔 / 角膜反光（斜视用；干眼与眨眼对比用不到，关掉省下每帧的眼区像素计算）。在 start 前设置。
    var measureOptics = true
    var opticalPrecision = false
    var widePortrait = false
    /// 自定义分析频率，仅在启动前设置；空值沿用原采样策略。
    var analysisFramesPerSecond: Double?
    private let resizeContext = CIContext(options: [.cacheIntermediates: false])
    /// 最近一秒的诊断读数；相机队列写、界面读。
    var stats: CameraStats { statsLock.lock(); defer { statsLock.unlock() }; return currentStats }
    private let statsLock = NSLock()
    private var currentStats = CameraStats()
    private var windowStart: Int64 = 0
    private var windowInput = 0
    private var windowAnalyzed = 0
    private var windowDropped = 0
    private var lastDropReason = ""
    private var usingGpu = false
    // 每个任务结束即清空自动释放池：MediaPipe 的 Objective-C 临时对象会引用像素缓冲，不能攒到线程空闲才释放
    private let queue = DispatchQueue(label: "eye.camera.analysis", autoreleaseFrequency: .workItem)
    private let session = AVCaptureSession()
    private var detector: FaceLandmarker?
    private var handAnalyzer: HandGestureAnalyzer?

    func setHandAnalyzer(_ analyzer: HandGestureAnalyzer?) {
        queue.async { self.handAnalyzer = analyzer }
    }

    /// 斜视对称双灯采集期间锁定前置相机自动曝光与白平衡，避免亮暗切换引发画面增益震荡。
    func setExposureLocked(_ locked: Bool) {
        queue.async {
            guard let dev = self.device else { return }
            do {
                try dev.lockForConfiguration()
                if locked {
                    if dev.isExposureModeSupported(.locked) { dev.exposureMode = .locked }
                    if dev.isWhiteBalanceModeSupported(.locked) { dev.whiteBalanceMode = .locked }
                } else {
                    if dev.isExposureModeSupported(.continuousAutoExposure) { dev.exposureMode = .continuousAutoExposure }
                    if dev.isWhiteBalanceModeSupported(.continuousAutoWhiteBalance) { dev.whiteBalanceMode = .continuousAutoWhiteBalance }
                }
                dev.unlockForConfiguration()
            } catch {}
        }
    }
    private var device: AVCaptureDevice?
    private var lastTime: Int64 = 0
    private var nextAnalysisTime: Double?
    private var active = false
    private var generation = 0
    private let requestLock = NSLock()
    private var requestNumber = 0
    private var pressureObservation: NSKeyValueObservation?
    private var pressureThrottled = false
    private var notificationTokens: [NSObjectProtocol] = []
    private var videoOrientation: AVCaptureVideoOrientation = .portrait

    override init() {
        super.init()
        // 运行中出错（如媒体服务重置）或被打断（来电、其他应用占用相机）后恢复采集；未在使用相机时不重启。
        let center = NotificationCenter.default
        notificationTokens.append(center.addObserver(forName: AVCaptureSession.runtimeErrorNotification, object: session, queue: nil) { [weak self] _ in
            self?.queue.asyncAfter(deadline: .now() + 0.5) { self?.resumeIfNeeded() }
        })
        notificationTokens.append(center.addObserver(forName: AVCaptureSession.interruptionEndedNotification, object: session, queue: nil) { [weak self] _ in
            self?.queue.async { self?.resumeIfNeeded() }
        })
    }
    /// 会话与 MediaPipe 检测器交给相机队列停止并释放，不在调用方（通常是主线程）析构：
    /// 主线程析构会话或检测器时要等相机队列上正在进行的 stopRunning / 推理结束，而 stopRunning 有时反过来要等主线程，
    /// 两边互等即整个界面卡死（退出测试、离开首页实时检测时偶发）。
    deinit {
        for token in notificationTokens { NotificationCenter.default.removeObserver(token) }
        pressureObservation?.invalidate()
        let session = self.session, detector = self.detector
        queue.async {
            if session.isRunning { session.stopRunning() }
            withExtendedLifetime(detector) {}
        }
    }

    private func resumeIfNeeded() {
        guard active, !session.isRunning else { return }
        lastTime = 0
        nextAnalysisTime = nil
        session.startRunning()
    }

    /// 系统压力升到 serious / critical 时主动降到每秒 15 帧（苹果建议的做法，避免相机被系统直接停掉），
    /// 回到 nominal / fair 时恢复默认帧率。眨眼最短约 100 ms，15 帧仍能至少采到一帧闭眼。
    private func applyPressure(_ level: AVCaptureDevice.SystemPressureState.Level) {
        guard let device = device else { return }
        let throttle = level == .serious || level == .critical || level == .shutdown
        if throttle != pressureThrottled,
           !throttle || device.activeFormat.videoSupportedFrameRateRanges.contains(where: { $0.minFrameRate <= 15 }) {
            do {
                try device.lockForConfiguration()
                let duration = throttle ? CMTime(value: 1, timescale: 15) : CMTime.invalid
                device.activeVideoMinFrameDuration = duration
                device.activeVideoMaxFrameDuration = duration
                device.unlockForConfiguration()
                pressureThrottled = throttle
            } catch {}
        }
        onPressure?(level == .nominal || level == .fair ? nil
            : level == .serious ? "手机较热，相机已降为每秒 15 帧，测试可继续。"
            : "手机过热，相机可能暂停。请停止充电、取下手机壳，稍候再测。")
    }
    // 旧标定同时吸收了关键点直径的偏差，不能叠加到精修测距上。旧记录和偏好保留。
    static let distanceScaleKey = "eye.distanceScale.refinedIris.v1"

    static func rulerScale(in defaults: UserDefaults = .standard) -> Float? {
        let value = defaults.float(forKey: distanceScaleKey)
        return value.isFinite && value > 0 ? value : nil
    }

    var distanceScale: Float {
        get { Self.rulerScale() ?? 1 }
        set {
            guard newValue.isFinite, newValue > 0 else { return }
            UserDefaults.standard.set(newValue, forKey: Self.distanceScaleKey)
        }
    }
    /// 独立注视实验按当前界面方向分析，默认仍为主 App 使用的竖屏。
    func setVideoOrientation(_ orientation: AVCaptureVideoOrientation) {
        queue.async {
            self.videoOrientation = orientation
            for output in self.session.outputs {
                guard let connection = output.connection(with: .video), connection.isVideoOrientationSupported else { continue }
                connection.videoOrientation = orientation
            }
        }
    }

    func start() {
        requestLock.lock(); requestNumber += 1; let ticket = requestNumber; requestLock.unlock()
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: queue.async { self.startAuthorized(ticket) }
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in
                if granted { self.queue.async { self.startAuthorized(ticket) } }
                else { self.onError?("请在系统设置中允许相机权限。") }
            }
        default: onError?("相机权限未授予，请在设置中允许后重试。")
        }
    }
    private func startAuthorized(_ ticket: Int) {
        requestLock.lock(); let valid = requestNumber == ticket; requestLock.unlock()
        guard valid else { return }
        guard !active else { return }
        do {
            if detector == nil {
                // 与安卓一致优先用 GPU：CPU 推理每帧约 60–70 ms，只有十几帧/秒，眨眼常常一帧都采不到；
                // GPU 不可用（模拟器、旧机型）时退回 CPU。
                do { detector = try Self.makeDetector(gpu: true); usingGpu = true }
                catch { detector = try Self.makeDetector(gpu: false); usingGpu = false }
            }
            if session.inputs.isEmpty {
                guard let front = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front) else {
                    throw NSError(domain: "EyeCamera", code: 2, userInfo: [NSLocalizedDescriptionKey: "没有前置摄像头"])
                }
                device = front
                pressureObservation = front.observe(\.systemPressureState, options: [.initial, .new]) { [weak self] device, _ in
                    let level = device.systemPressureState.level
                    self?.queue.async { self?.applyPressure(level) }
                }
                session.beginConfiguration()
                let input = try AVCaptureDeviceInput(device: front)
                guard session.canAddInput(input) else { session.commitConfiguration(); return }
                session.addInput(input)
                let output = AVCaptureVideoDataOutput()
                output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
                output.alwaysDiscardsLateVideoFrames = true; output.setSampleBufferDelegate(self, queue: queue)
                guard session.canAddOutput(output) else { session.commitConfiguration(); return }
                session.addOutput(output)
                let requested: AVCaptureSession.Preset = opticalPrecision ? .hd4K3840x2160 : .hd1280x720
                session.sessionPreset = session.canSetSessionPreset(requested) ? requested
                    : session.canSetSessionPreset(.hd1920x1080) ? .hd1920x1080 : .hd1280x720
                if widePortrait && !opticalPrecision { widenPortraitIfAvailable(front) }
                if let connection = output.connection(with: .video) {
                    if connection.isVideoOrientationSupported { connection.videoOrientation = videoOrientation }
                    if connection.isVideoMirroringSupported { connection.automaticallyAdjustsVideoMirroring = false; connection.isVideoMirrored = false }
                    if connection.isCameraIntrinsicMatrixDeliverySupported { connection.isCameraIntrinsicMatrixDeliveryEnabled = true }
                }
                session.commitConfiguration()
            }
            active = true; generation += 1; lastTime = 0; nextAnalysisTime = nil
            session.startRunning()
        } catch { onError?("相机启动失败：\(error.localizedDescription)") }
    }
    /// 移近时纵握手机的横向取景最容易裁掉测试眼。只采用短边视场确实增加的 4:3 格式，
    /// 保留原有帧内参换算与 30 fps。设备不支持时沿用 720p。
    private func widenPortraitIfAvailable(_ front: AVCaptureDevice) {
        func span(_ format: AVCaptureDevice.Format) -> Double {
            let d = CMVideoFormatDescriptionGetDimensions(format.formatDescription)
            return tan(Double(format.videoFieldOfView) * .pi / 360) * Double(d.height) / Double(d.width)
        }
        let candidates = front.formats.filter { format in
            let d = CMVideoFormatDescriptionGetDimensions(format.formatDescription)
            return d.width >= 960 && d.width <= 1920 && d.width * 3 == d.height * 4 &&
                format.videoSupportedFrameRateRanges.contains { $0.minFrameRate <= 30 && $0.maxFrameRate >= 30 }
        }
        guard let best = candidates.max(by: { span($0) < span($1) }),
              span(best) > span(front.activeFormat) * 1.03, session.canSetSessionPreset(.inputPriority),
              (try? front.lockForConfiguration()) != nil else { return }
        defer { front.unlockForConfiguration() }
        session.sessionPreset = .inputPriority
        front.activeFormat = best
        front.activeVideoMinFrameDuration = CMTime(value: 1, timescale: 30)
        front.activeVideoMaxFrameDuration = CMTime(value: 1, timescale: 30)
    }

    static func makeDetector(gpu: Bool) throws -> FaceLandmarker {
        guard let model = Bundle.main.path(forResource: "face_landmarker", ofType: "task") else {
            throw NSError(domain: "EyeCamera", code: 1, userInfo: [NSLocalizedDescriptionKey: "缺少眼部检测模型"])
        }
        let options = FaceLandmarkerOptions()
        options.baseOptions.modelAssetPath = model
        options.baseOptions.delegate = gpu ? .GPU : .CPU
        options.runningMode = .video; options.numFaces = 1
        options.minFaceDetectionConfidence = 0.5; options.minFacePresenceConfidence = 0.5
        options.minTrackingConfidence = 0.5; options.outputFacialTransformationMatrixes = true
        return try FaceLandmarker(options: options)
    }

    /// 每秒汇总一次诊断读数。
    private func recordStats(analyzed: Bool, detectMs: Double = 0, frameMs: Double = 0, now: Int64) {
        statsLock.lock()
        windowInput += 1
        if analyzed { windowAnalyzed += 1; currentStats.detectMs = detectMs; currentStats.frameMs = frameMs }
        currentStats.backend = usingGpu ? "GPU" : "CPU"
        rollWindowLocked(now: now)
        statsLock.unlock()
    }

    /// 满一秒换算成每秒读数（调用方持有 statsLock）。相机完全送不出帧时只有丢帧回调，也要靠它刷新读数。
    private func rollWindowLocked(now: Int64) {
        if windowStart == 0 { windowStart = now }
        if now - windowStart >= 1_000 {
            let seconds = Double(now - windowStart) / 1000
            currentStats.inputFps = Double(windowInput) / seconds
            currentStats.analyzedFps = Double(windowAnalyzed) / seconds
            currentStats.droppedFps = Double(windowDropped) / seconds
            currentStats.dropReason = windowDropped > 0 ? lastDropReason : ""
            windowStart = now; windowInput = 0; windowAnalyzed = 0; windowDropped = 0
        }
    }

    func stop() {
        requestLock.lock(); requestNumber += 1; requestLock.unlock()
        queue.async { self.active = false; self.generation += 1; if self.session.isRunning { self.session.stopRunning() } }
    }
    /// 系统丢掉的帧：按原因计数（OutOfBuffers = 缓冲被占着没还；FrameWasLate = 上一帧没处理完）。
    func captureOutput(_ output: AVCaptureOutput, didDrop sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        let reason = CMGetAttachment(sampleBuffer, key: kCMSampleBufferAttachmentKey_DroppedFrameReason, attachmentModeOut: nil) as? String
        statsLock.lock()
        windowDropped += 1
        if let reason = reason { lastDropReason = reason }
        rollWindowLocked(now: Int64(ProcessInfo.processInfo.systemUptime * 1000))
        statsLock.unlock()
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        // 本帧产生的临时对象（含 MediaPipe 对像素缓冲的引用）在返回前全部释放
        autoreleasepool { process(sampleBuffer) }
    }

    private func inferenceImage(_ buffer: CVPixelBuffer) throws -> CVPixelBuffer {
        let width = CVPixelBufferGetWidth(buffer), height = CVPixelBufferGetHeight(buffer)
        let factor = min(1,1280.0 / Double(max(width,height)))
        guard factor < 1 else { return buffer }
        var scaled: CVPixelBuffer?
        let status = CVPixelBufferCreate(kCFAllocatorDefault, Int(Double(width)*factor), Int(Double(height)*factor),
            kCVPixelFormatType_32BGRA,[kCVPixelBufferIOSurfacePropertiesKey as String: [:]] as CFDictionary,&scaled)
        guard status == kCVReturnSuccess, let scaled else {
            throw NSError(domain: "EyeCamera",code: Int(status),userInfo: [NSLocalizedDescriptionKey: "相机推理图分配失败"])
        }
        resizeContext.render(CIImage(cvPixelBuffer: buffer).transformed(by: CGAffineTransform(scaleX: CGFloat(factor),y: CGFloat(factor))),to: scaled)
        return scaled
    }

    /// 只用相机时刻与当前主机时刻的差值，对齐界面灯光使用的 systemUptime。
    static func sourceTimeMs(pts: CMTime, sessionClock: CMClock?, hostNow: CMTime, uptime: Double) -> Int64? {
        guard pts.isNumeric, let sessionClock else { return nil }
        let hostPTS = CMSyncConvertTime(pts, from: sessionClock, to: CMClockGetHostTimeClock())
        let delay = CMTimeSubtract(hostNow, hostPTS).seconds
        guard delay.isFinite, (0...1).contains(delay), uptime > delay else { return nil }
        return Int64((uptime - delay) * 1000)
    }

    private func exposureSeconds(_ sample: CMSampleBuffer) -> Double? {
        // 部分设备给出帧级 EXIF，缺失时在相机回调入口读取当前曝光，避免等待推理与主线程队列。
        if let exif = CMGetAttachment(sample, key: kCGImagePropertyExifDictionary, attachmentModeOut: nil) as? [String: Any],
           let duration = (exif[kCGImagePropertyExifExposureTime as String] as? NSNumber)?.doubleValue,
           duration.isFinite, duration > 0 { return duration }
        return device?.exposureDuration.seconds
    }

    private func process(_ sampleBuffer: CMSampleBuffer) {
        let hostNow = CMClockGetTime(CMClockGetHostTimeClock())
        let uptime = ProcessInfo.processInfo.systemUptime
        let time = Int64(uptime * 1000)
        guard active else { return }
        // 约 30 帧/秒：眨眼只持续 100–150 ms，帧率过低会漏检；追随速度相关也需要足够的相邻帧。
        guard let buffer = CMSampleBufferGetImageBuffer(sampleBuffer), let detector = detector, shouldAnalyze(at: time) else {
            recordStats(analyzed: false, now: time); return
        }
        lastTime = time
        let sourceTimestampMs = opticalPrecision ? Self.sourceTimeMs(
            pts: CMSampleBufferGetPresentationTimeStamp(sampleBuffer), sessionClock: session.synchronizationClock,
            hostNow: hostNow, uptime: uptime
        ) : nil
        let exposureSec = opticalPrecision ? exposureSeconds(sampleBuffer) : nil
        handAnalyzer?.offer(buffer, time: time)
        let started = DispatchTime.now().uptimeNanoseconds
        do {
            // 归一化关键点不依赖推理图大小；保留相机原像素给光学检测。
            let inferenceBuffer = try inferenceImage(buffer)
            let image = try MPImage(pixelBuffer: inferenceBuffer, orientation: .up)
            let result: FaceLandmarkerResult
            do { result = try detector.detect(videoFrame: image, timestampInMilliseconds: Int(time)) }
            catch {
                // GPU 推理在个别机型上运行时失败：换 CPU 重建一次，本帧丢弃；CPU 也失败才报错
                guard usingGpu else { throw error }
                self.detector = try Self.makeDetector(gpu: false); usingGpu = false
                recordStats(analyzed: false, now: time); return
            }
            let detected = DispatchTime.now().uptimeNanoseconds
            let points = result.faceLandmarks.first ?? []
            // 关键点先写进 Swift 连续数组，再一次拷给 Kotlin（逐个跨桥写 1434 次会拖慢每帧）
            var flat = [Float](repeating: 0, count: points.count * 3)
            for (i, point) in points.enumerated() {
                flat[i * 3] = point.x; flat[i * 3 + 1] = point.y; flat[i * 3 + 2] = point.z
            }
            let array = flat.withUnsafeMutableBufferPointer { raw in
                raw.baseAddress.map { BgraPixels.shared.floats(base: $0, count: Int32(raw.count)) } ?? KotlinFloatArray(size: 0)
            }
            let matrix = result.facialTransformationMatrixes.first
            let transform = KotlinFloatArray(size: matrix == nil ? 0 : 16)
            if let matrix = matrix {
                // MediaPipe Matrix 使用行列访问；共用引擎接收列主序 4×4 矩阵。
                for row in 0..<4 { for column in 0..<4 {
                    transform.set(index: Int32(column * 4 + row), value: matrix.data[row * 4 + column])
                }}
            }
            let frame = CameraGrayImage(buffer)
            defer { frame.release() }
            var focal: Float = 0
            if let data = CMGetAttachment(sampleBuffer, key: kCMSampleBufferAttachmentKey_CameraIntrinsicMatrix, attachmentModeOut: nil) as? Data, data.count >= 48 {
                let values = data.withUnsafeBytes { raw -> [Float] in Array(raw.bindMemory(to: Float.self)) }
                if values.count >= 12 { focal = max(values[0], values[5]) }
            }
            if focal <= 0, let device = device {
                let fov = device.activeFormat.videoFieldOfView * Float.pi / 180
                focal = Float(max(frame.width, frame.height)) / (2 * tan(fov / 2))
            }
            // 关键点几何与光学测量在相机队列完成，主线程只接收结果。
            let face = points.isEmpty ? nil : opticalPrecision
                ? ScreenPointOptics.shared.face(points: array, matrix: transform, image: frame, searchRadiusFraction: ScreenPointOptics.shared.RESEARCH_SEARCH_RADIUS)
                : LandmarkGeometry.shared.face(points: array, matrix: transform, image: frame, optics: measureOptics)
            onAnalyzedFrame?(buffer, face, time)
            onFrame?(CameraSample(face: face, width: frame.width, height: frame.height, focal: focal,
                distanceScale: distanceScale, time: time, brightness: frame.brightness(),
                sourceTimestampMs: sourceTimestampMs, exposureSec: exposureSec))
            let finished = DispatchTime.now().uptimeNanoseconds
            recordStats(analyzed: true, detectMs: Double(detected - started) / 1_000_000, frameMs: Double(finished - started) / 1_000_000, now: time)
        } catch { onError?("眼部检测失败：\(error.localizedDescription)") }
    }

    private func shouldAnalyze(at time: Int64) -> Bool {
        guard let rate = analysisFramesPerSecond, rate.isFinite, rate > 0 else { return time - lastTime >= 30 }
        let period = 1000 / rate
        let current = Double(time)
        let deadline = nextAnalysisTime ?? current
        guard current >= deadline else { return false }
        // 按原节拍前进，遇到丢帧只跳过已错过的时刻，避免不断向后漂移或补跑积压。
        nextAnalysisTime = deadline + ((current - deadline) / period).rounded(.down) * period + period
        return true
    }
}
