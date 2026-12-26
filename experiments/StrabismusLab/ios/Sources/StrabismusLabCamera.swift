import AVFoundation
import CoreImage
import CoreMedia
import CoreVideo
import EyeScreening
import MediaPipeTasksVision
import simd
import SwiftUI
import UIKit

/// 将单帧 CVPixelBuffer 暴露给 KMP 共用光学算法的临时灰度视图，处理完毕后必须立刻 release 归还相机缓冲池。
final class LabGrayFrame: NSObject, GrayImage {
    private var buffer: CVPixelBuffer?
    let width: Int32
    let height: Int32

    init(_ buffer: CVPixelBuffer) {
        self.buffer = buffer
        self.width = Int32(CVPixelBufferGetWidth(buffer))
        self.height = Int32(CVPixelBufferGetHeight(buffer))
        super.init()
    }

    func release() { buffer = nil }

    func grayRegion(left: Int32, top: Int32, width: Int32, height: Int32) -> KotlinIntArray {
        guard let buffer = buffer else { return KotlinIntArray(size: width * height) }
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return KotlinIntArray(size: width * height) }
        let stride = Int32(CVPixelBufferGetBytesPerRow(buffer))
        return BgraPixels.shared.grayRegion(
            base: base.assumingMemoryBound(to: UInt8.self),
            bytesPerRow: stride,
            left: left,
            top: top,
            width: width,
            height: height
        )
    }
}

/// 常规采集只打开前置广角 RGB。只有独立测距校验页录制同步深度供离线评分。
final class StrabismusLabCamera: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, AVCaptureDataOutputSynchronizerDelegate {
    let captureSession = AVCaptureSession()
    /// 全局唯一的相机预览层（在 captureSession 启动前即一次性绑定，切页时仅无锁迁移父图层，彻底消除主线程卡顿）。
    let sharedPreviewLayer: AVCaptureVideoPreviewLayer
    /// 常规回调仅传递 RGB 关键点、相机内参、时间与采集元数据、原始视频帧。
    var onFrame: ((FaceLandmarkFrame, LabCameraIntrinsics, Int64, LabFrameCaptureMeta, CVPixelBuffer) -> Void)?
    var onError: ((String) -> Void)?

    override init() {
        let layer = AVCaptureVideoPreviewLayer(session: captureSession)
        layer.videoGravity = .resizeAspectFill
        self.sharedPreviewLayer = layer
        super.init()
    }

    private let queue = DispatchQueue(label: "com.zkyjss.strabismuslab.camera", autoreleaseFrequency: .workItem)
    #if CLINICAL_S1
    // 临床目标复用相机、内参和取眼区逻辑，只在相机队列处理采集状态。
    func clinicalQueue(_ work: @escaping () -> Void) { queue.async(execute: work) }
    private let depthEnabled = false
    #else
    private var depthEnabled: Bool { depthCheck.active }
    let depthCheck = DepthCheck()

    func controlDepthCheck(_ command: DepthCheck.Command) {
        queue.async {
            if command == .enter || command == .leave {
                do {
                    try self.configureSession(forDepthCheck: command == .enter)
                    self.configured = true
                } catch {
                    self.configured = false
                    if command == .leave {
                        // 即便前置广角暂时不可用，离开时也须撤掉深度输出。随后仅重试一次普通相机。
                        self.captureSession.beginConfiguration()
                        self.detachCamera()
                        self.captureSession.commitConfiguration()
                        if self.active { self.start(searchRadius: self.searchRadius) }
                    } else {
                        DispatchQueue.main.async { self.onError?("切换前置相机失败：\(error.localizedDescription)") }
                    }
                }
            }
            self.depthCheck.control(command, available: self.depthOutput != nil, queue: self.queue)
        }
    }
    #endif
    private let resizeContext = CIContext(options: [.cacheIntermediates: false])
    private var detector: FaceLandmarker?
    private var device: AVCaptureDevice?
    private var videoOutput: AVCaptureVideoDataOutput?
    private var depthOutput: AVCaptureDepthDataOutput?
    private var outputSynchronizer: AVCaptureDataOutputSynchronizer?
    private var active = false
    private var configured = false
    private var usingGpu = true
    private var searchRadius: Float = 0.80
    private var lastAnalyzedMs: Int64 = 0
    private var smoothedFps: Float = 30
    private var lastFrameNanos: UInt64 = 0
    private var activePresetTag: String = "UNKNOWN"
    private var exposureLockedFlag: Bool = false
    private var droppedSinceLastAnalyzed: Int32 = 0

    func setSearchRadius(_ radius: Float) {
        queue.async { self.searchRadius = min(0.95, max(0.55, radius)) }
    }

    /// 主动光学采集阶段锁定前摄曝光与白平衡，防止白点明灭触发 AE 自动压暗环境反光产生虚假负相关；
    /// 退出采集或切入下一阶段准备页时恢复连续自动测光。
    func setExposureLocked(_ locked: Bool) {
        queue.async {
            if locked && self.exposureLockedFlag && self.device?.exposureMode == .locked { return }
            guard let dev = self.device else { return }
            do {
                try dev.lockForConfiguration()
                defer { dev.unlockForConfiguration() }
                if locked {
                    if dev.isExposureModeSupported(.locked) {
                        dev.exposureMode = .locked
                    }
                    if dev.isWhiteBalanceModeSupported(.locked) {
                        dev.whiteBalanceMode = .locked
                    }
                } else {
                    if dev.isExposureModeSupported(.continuousAutoExposure) {
                        dev.exposureMode = .continuousAutoExposure
                    }
                    if dev.isWhiteBalanceModeSupported(.continuousAutoWhiteBalance) {
                        dev.whiteBalanceMode = .continuousAutoWhiteBalance
                    }
                }
            } catch {
                // 不能把请求锁定误记成设备已实际锁定。
            }
            self.exposureLockedFlag = (dev.exposureMode == .locked)
        }
    }

    func start(searchRadius: Float) {
        queue.async {
            self.searchRadius = min(0.95, max(0.55, searchRadius))
            self.active = true
            do {
                if !self.configured {
                    try self.configureSession()
                    self.configured = true
                }
                if self.detector == nil {
                    self.detector = try self.makeDetector(gpu: true)
                    self.usingGpu = true
                }
                if !self.captureSession.isRunning {
                    self.captureSession.startRunning()
                }
            } catch {
                DispatchQueue.main.async { self.onError?("前置相机启动失败：\(error.localizedDescription)") }
            }
        }
    }

    func stop() {
        queue.async {
            self.active = false
            self.exposureLockedFlag = false
            if let dev = self.device, (try? dev.lockForConfiguration()) != nil {
                if dev.isExposureModeSupported(.continuousAutoExposure) {
                    dev.exposureMode = .continuousAutoExposure
                }
                if dev.isWhiteBalanceModeSupported(.continuousAutoWhiteBalance) {
                    dev.whiteBalanceMode = .continuousAutoWhiteBalance
                }
                dev.unlockForConfiguration()
            }
            if self.captureSession.isRunning {
                self.captureSession.stopRunning()
            }
        }
    }

    /// 在会话配置事务内撤掉旧相机，保留预览层。切换前已排队的旧帧还会由回调检查来源。
    private func detachCamera() {
        outputSynchronizer = nil
        depthOutput = nil
        videoOutput = nil
        device = nil
        exposureLockedFlag = false
        droppedSinceLastAnalyzed = 0
        lastFrameNanos = 0
        for output in captureSession.outputs { captureSession.removeOutput(output) }
        for old in captureSession.inputs { captureSession.removeInput(old) }
    }

    private func configureSession(forDepthCheck: Bool = false) throws {
        let cameraType: AVCaptureDevice.DeviceType = forDepthCheck ? .builtInTrueDepthCamera : .builtInWideAngleCamera
        if configured && device?.deviceType == cameraType { return }
        guard let cam = AVCaptureDevice.default(cameraType, for: .video, position: .front) else {
            if forDepthCheck { return }  // 无深度相机时保留常规预览，校验页显示不可用。
            throw NSError(domain: "StrabismusLabCamera", code: 1, userInfo: [NSLocalizedDescriptionKey: "未找到前置摄像头"])
        }
        let input = try AVCaptureDeviceInput(device: cam)
        captureSession.beginConfiguration()
        defer { captureSession.commitConfiguration() }
        detachCamera()
        if captureSession.canSetSessionPreset(.high) { captureSession.sessionPreset = .high }
        guard captureSession.canAddInput(input) else {
            throw NSError(domain: "StrabismusLabCamera", code: 3, userInfo: [NSLocalizedDescriptionKey: "无法切换前置相机"])
        }
        captureSession.addInput(input)
        self.device = cam

        let vOut = AVCaptureVideoDataOutput()
        vOut.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        vOut.alwaysDiscardsLateVideoFrames = true
        guard captureSession.canAddOutput(vOut) else {
            throw NSError(domain: "StrabismusLabCamera", code: 4, userInfo: [NSLocalizedDescriptionKey: "无法读取前置画面"])
        }
        captureSession.addOutput(vOut)
        self.videoOutput = vOut

        if forDepthCheck {
            let dOut = AVCaptureDepthDataOutput()
            dOut.isFilteringEnabled = false
            dOut.alwaysDiscardsLateDepthData = true
            if captureSession.canAddOutput(dOut) {
                captureSession.addOutput(dOut)
                captureSession.sessionPreset = .inputPriority
                if configureBestTrueDepthFormat(for: cam), let dConn = dOut.connection(with: .depthData) {
                    dConn.isEnabled = true
                    if dConn.isVideoOrientationSupported { dConn.videoOrientation = .portrait }
                    if dConn.isVideoMirroringSupported {
                        dConn.automaticallyAdjustsVideoMirroring = false
                        dConn.isVideoMirrored = false
                    }
                    let sync = AVCaptureDataOutputSynchronizer(dataOutputs: [vOut, dOut])
                    sync.setDelegate(self, queue: queue)
                    self.depthOutput = dOut
                    self.outputSynchronizer = sync
                } else {
                    captureSession.removeOutput(dOut)
                }
            }
        }

        if depthOutput == nil {
            vOut.setSampleBufferDelegate(self, queue: queue)
            if captureSession.canSetSessionPreset(.hd4K3840x2160) {
                captureSession.sessionPreset = .hd4K3840x2160
                activePresetTag = "AVCAPTURE_4K_3840x2160"
            } else if captureSession.canSetSessionPreset(.hd1920x1080) {
                captureSession.sessionPreset = .hd1920x1080
                activePresetTag = "AVCAPTURE_1080P_FALLBACK"
            } else {
                captureSession.sessionPreset = .hd1280x720
                activePresetTag = "AVCAPTURE_720P_FALLBACK"
            }
        }

        if let conn = vOut.connection(with: .video) {
            if conn.isVideoOrientationSupported { conn.videoOrientation = .portrait }
            if conn.isVideoMirroringSupported {
                conn.automaticallyAdjustsVideoMirroring = false
                conn.isVideoMirrored = false
            }
            if conn.isCameraIntrinsicMatrixDeliverySupported { conn.isCameraIntrinsicMatrixDeliveryEnabled = true }
        }
    }

    /// 为 TrueDepth 选取同时支持 Float32 深度输出与最高视频分辨率（优先 1920×1080 @ 30fps）的硬件格式。
    private func configureBestTrueDepthFormat(for cam: AVCaptureDevice) -> Bool {
        let candidates = cam.formats.filter { fmt in
            guard !fmt.supportedDepthDataFormats.isEmpty else { return false }
            let has30fps = fmt.videoSupportedFrameRateRanges.contains { $0.maxFrameRate >= 29.5 }
            return has30fps
        }
        // 优先 1920x1080（与录像输出尺寸 1080x1920 完美对齐，无需额外缩放损失），其次按视频像素总数与深度分辨率降序选优
        let sorted = candidates.sorted { a, b in
            let da = CMVideoFormatDescriptionGetDimensions(a.formatDescription)
            let db = CMVideoFormatDescriptionGetDimensions(b.formatDescription)
            let a1080 = (da.width == 1920 && da.height == 1080) ? 1 : 0
            let b1080 = (db.width == 1920 && db.height == 1080) ? 1 : 0
            if a1080 != b1080 { return a1080 > b1080 }
            let pixA = Int(da.width) * Int(da.height)
            let pixB = Int(db.width) * Int(db.height)
            if pixA != pixB { return pixA > pixB }
            return a.supportedDepthDataFormats.count > b.supportedDepthDataFormats.count
        }
        guard let best = sorted.first else { return false }
        let bestDepth = best.supportedDepthDataFormats
            .filter {
                let sub = CMFormatDescriptionGetMediaSubType($0.formatDescription)
                return sub == kCVPixelFormatType_DepthFloat32 || sub == kCVPixelFormatType_DepthFloat16
            }
            .max { a, b in
                let da = CMVideoFormatDescriptionGetDimensions(a.formatDescription)
                let db = CMVideoFormatDescriptionGetDimensions(b.formatDescription)
                return Int(da.width) * Int(da.height) < Int(db.width) * Int(db.height)
            } ?? best.supportedDepthDataFormats.first

        guard let depthFmt = bestDepth else { return false }
        do {
            try cam.lockForConfiguration()
            defer { cam.unlockForConfiguration() }
            cam.activeFormat = best
            cam.activeDepthDataFormat = depthFmt
            let dims = CMVideoFormatDescriptionGetDimensions(best.formatDescription)
            activePresetTag = "TRUEDEPTH_\(dims.width)x\(dims.height)"
            return true
        } catch {
            return false
        }
    }

    private func makeDetector(gpu: Bool) throws -> FaceLandmarker {
        guard let modelPath = Bundle.main.path(forResource: "face_landmarker", ofType: "task") else {
            throw NSError(domain: "StrabismusLabCamera", code: 2, userInfo: [NSLocalizedDescriptionKey: "缺少 face_landmarker.task 模型"])
        }
        let options = FaceLandmarkerOptions()
        options.baseOptions.modelAssetPath = modelPath
        options.baseOptions.delegate = gpu ? .GPU : .CPU
        options.runningMode = .video
        options.numFaces = 1
        options.minFaceDetectionConfidence = 0.5
        options.minFacePresenceConfidence = 0.5
        options.minTrackingConfidence = 0.5
        options.outputFacialTransformationMatrixes = true
        return try FaceLandmarker(options: options)
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard output === videoOutput, !depthEnabled else { return }
        autoreleasepool { process(sampleBuffer, depthData: nil) }
    }

    func dataOutputSynchronizer(_ synchronizer: AVCaptureDataOutputSynchronizer, didOutput synchronizedDataCollection: AVCaptureSynchronizedDataCollection) {
        autoreleasepool {
            guard synchronizer === outputSynchronizer, depthEnabled, let vOut = videoOutput,
                  let syncVideo = synchronizedDataCollection.synchronizedData(for: vOut) as? AVCaptureSynchronizedSampleBufferData,
                  !syncVideo.sampleBufferWasDropped else { return }
            var depthData: AVDepthData? = nil
            var depthTime = CMTime.invalid
            if let dOut = depthOutput,
               let syncDepth = synchronizedDataCollection.synchronizedData(for: dOut) as? AVCaptureSynchronizedDepthData,
               !syncDepth.depthDataWasDropped {
                depthData = syncDepth.depthData
                depthTime = syncDepth.timestamp
            }
            process(syncVideo.sampleBuffer, depthData: depthData, depthTime: depthTime)
        }
    }

    private func inferenceBuffer(from buffer: CVPixelBuffer) throws -> CVPixelBuffer {
        let w = CVPixelBufferGetWidth(buffer)
        let h = CVPixelBufferGetHeight(buffer)
        let scale = min(1.0, 1280.0 / Double(max(w, h)))
        guard scale < 1.0 else { return buffer }
        var scaled: CVPixelBuffer?
        let status = CVPixelBufferCreate(
            kCFAllocatorDefault,
            Int(Double(w) * scale),
            Int(Double(h) * scale),
            kCVPixelFormatType_32BGRA,
            [kCVPixelBufferIOSurfacePropertiesKey as String: [:]] as CFDictionary,
            &scaled
        )
        guard status == kCVReturnSuccess, let out = scaled else { return buffer }
        resizeContext.render(CIImage(cvPixelBuffer: buffer).transformed(by: CGAffineTransform(scaleX: scale, y: scale)), to: out)
        return out
    }

    private func resolveIntrinsics(_ sampleBuffer: CMSampleBuffer, width: Int32, height: Int32) -> (LabCameraIntrinsics, String) {
        var fx = 0.0
        var fy = 0.0
        var cx = Double(width) * 0.5
        var cy = Double(height) * 0.5
        var source = "UNAVAILABLE"
        if let data = CMGetAttachment(sampleBuffer, key: kCMSampleBufferAttachmentKey_CameraIntrinsicMatrix, attachmentModeOut: nil) as? Data,
           data.count >= MemoryLayout<simd_float3x3>.size {
            let mat = data.withUnsafeBytes { $0.loadUnaligned(as: simd_float3x3.self) }
            let mFx = Double(mat.columns.0.x)
            let mFy = Double(mat.columns.1.y)
            let mCx = Double(mat.columns.2.x)
            let mCy = Double(mat.columns.2.y)
            if mFx > 10 && mFy > 10 {
                fx = mFx
                fy = mFy
                source = "AVCAPTURE_INTRINSIC_MATRIX"
                // 若主点与当前竖屏图像尺寸相符则采用实测主点，否则居中兜底
                if mCx > 10 && mCx < Double(width) && mCy > 10 && mCy < Double(height) {
                    cx = mCx
                    cy = mCy
                }
            }
        }
        if fx <= 10, let dev = device {
            let fovRad = Double(dev.activeFormat.videoFieldOfView) * Double.pi / 180.0
            let f = Double(max(width, height)) / (2.0 * tan(fovRad / 2.0))
            fx = f
            fy = f
            source = "AVCAPTURE_FOV_FALLBACK"
        }
        return (LabCameraIntrinsics(fx: fx, fy: fy, cx: cx, cy: cy, lightOffsetXMm: 0.0, lightOffsetYMm: 27.0), source)
    }

    private func process(_ sampleBuffer: CMSampleBuffer, depthData: AVDepthData?, depthTime: CMTime = .invalid) {
        guard active, let detector = detector, let buffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let nowMs = Int64(ProcessInfo.processInfo.systemUptime * 1000)
        if nowMs - lastAnalyzedMs < 28 {
            droppedSinceLastAnalyzed += 1
            return
        }
        let dropped = droppedSinceLastAnalyzed
        droppedSinceLastAnalyzed = 0
        lastAnalyzedMs = nowMs

        let startNanos = DispatchTime.now().uptimeNanoseconds
        if lastFrameNanos > 0 && startNanos > lastFrameNanos {
            let inst = Float(1_000_000_000.0 / Double(startNanos - lastFrameNanos))
            smoothedFps = smoothedFps * 0.8 + inst * 0.2
        }
        lastFrameNanos = startNanos

        do {
            let inferBuf = try inferenceBuffer(from: buffer)
            let mpImage = try MPImage(pixelBuffer: inferBuf, orientation: .up)
            let result: FaceLandmarkerResult
            do {
                result = try detector.detect(videoFrame: mpImage, timestampInMilliseconds: Int(nowMs))
            } catch {
                guard usingGpu else { throw error }
                self.detector = try makeDetector(gpu: false)
                self.usingGpu = false
                return
            }

            let points = result.faceLandmarks.first ?? []
            var flat = [Float](repeating: 0, count: points.count * 3)
            for (i, p) in points.enumerated() {
                flat[i * 3] = p.x
                flat[i * 3 + 1] = p.y
                flat[i * 3 + 2] = p.z
            }
            #if !CLINICAL_S1
            if depthCheck.active, let device = device {
                let (intrinsics, source) = resolveIntrinsics(
                    sampleBuffer, width: Int32(CVPixelBufferGetWidth(buffer)), height: Int32(CVPixelBufferGetHeight(buffer))
                )
                depthCheck.receive(
                    video: buffer, time: CMSampleBufferGetPresentationTimeStamp(sampleBuffer),
                    depth: depthData, depthTime: depthTime, device: device,
                    intrinsics: intrinsics, source: source, points: flat, queue: queue
                )
                return
            }
            #endif
            let ktPoints = flat.withUnsafeMutableBufferPointer { raw in
                raw.baseAddress.map { BgraPixels.shared.floats(base: $0, count: Int32(raw.count)) } ?? KotlinFloatArray(size: 0)
            }
            let matrix = result.facialTransformationMatrixes.first
            let ktTransform = KotlinFloatArray(size: matrix == nil ? 0 : 16)
            if let m = matrix {
                for r in 0..<4 {
                    for c in 0..<4 {
                        ktTransform.set(index: Int32(c * 4 + r), value: m.data[r * 4 + c])
                    }
                }
            }

            let gray = LabGrayFrame(buffer)
            defer { gray.release() }

            let (intrinsics, intrinsicsSource) = resolveIntrinsics(sampleBuffer, width: gray.width, height: gray.height)
            let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
            let ptsSec = CMTimeGetSeconds(pts)
            #if CLINICAL_S1
            // 临床记录缺少相机时间时保留空值，禁止借用到帧时间参与验码。
            let sourceStamp: KotlinLong? = ptsSec.isFinite && ptsSec > 0 ? KotlinLong(value: Int64(ptsSec * 1000.0)) : nil
            #else
            let sourceStamp = KotlinLong(value: ptsSec.isFinite && ptsSec > 0 ? Int64(ptsSec * 1000.0) : nowMs)
            #endif
            let measuredExposureSec: KotlinDouble? = device.flatMap { dev in
                let sec = CMTimeGetSeconds(dev.exposureDuration)
                return (sec.isFinite && sec > 0.0001 && sec < 0.25) ? KotlinDouble(value: sec) : nil
            }
            let captureMeta = LabFrameCaptureMeta(
                exposureSec: measuredExposureSec,
                exposureSource: measuredExposureSec != nil ? "AVCAPTURE_DEVICE" : "FPS_APPROX",
                sourceTimestampMs: sourceStamp,
                intrinsicsSource: intrinsicsSource,
                mirrored: false,
                cropNote: "\(activePresetTag)_\(gray.width)x\(gray.height)",
                exposureLocked: device?.exposureMode == .locked,
                droppedSincePrev: dropped
            )
            let face: FaceMetrics? = points.isEmpty ? nil : ScreenPointOptics.shared.face(
                points: ktPoints,
                matrix: ktTransform,
                image: gray,
                searchRadiusFraction: searchRadius
            )
            let latencyMs = Int64((DispatchTime.now().uptimeNanoseconds - startNanos) / 1_000_000)
            let frame = FaceLandmarkFrame(
                faces: face.map { [$0] } ?? [],
                sourceWidth: gray.width,
                sourceHeight: gray.height,
                timestampMillis: Int64(Date().timeIntervalSince1970 * 1000),
                detectionLatencyMillis: latencyMs,
                fps: smoothedFps,
                imageBrightness: KotlinFloat(value: 0),
                analysisElapsedRealtimeMs: KotlinLong(value: nowMs),
                sourceElapsedRealtimeMs: sourceStamp
            )
            onFrame?(frame, intrinsics, nowMs, captureMeta, buffer)
        } catch {
            DispatchQueue.main.async { self.onError?("帧分析异常：\(error.localizedDescription)") }
        }
    }
}

/// SwiftUI 原生相机预览包装器：复用全局唯一 `sharedPreviewLayer` 无锁迁移父图层，避免跨页切换时在主线程重连 4K `AVCaptureSession`。
struct LabCameraPreviewView: UIViewRepresentable {
    let previewLayer: AVCaptureVideoPreviewLayer

    final class PreviewHostView: UIView {
        weak var attachedLayer: AVCaptureVideoPreviewLayer?

        func attach(_ layerToAttach: AVCaptureVideoPreviewLayer) {
            attachedLayer = layerToAttach
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            if layerToAttach.superlayer !== self.layer {
                layerToAttach.removeFromSuperlayer()
                self.layer.addSublayer(layerToAttach)
            }
            layerToAttach.frame = bounds
            CATransaction.commit()
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            guard let attached = attachedLayer, attached.superlayer === self.layer else { return }
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            attached.frame = bounds
            CATransaction.commit()
        }
    }

    func makeUIView(context: Context) -> PreviewHostView {
        let view = PreviewHostView()
        view.clipsToBounds = true
        view.backgroundColor = .black
        view.attach(previewLayer)
        return view
    }

    func updateUIView(_ uiView: PreviewHostView, context: Context) {
        uiView.attach(previewLayer)
    }
}
