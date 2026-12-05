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

/// 独立 4K 前置相机采集管线：MediaPipe 478 关键点 + KMP ScreenPointOptics（0.80R）+ 完整相机内参矩阵提取。
final class StrabismusLabCamera: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    let captureSession = AVCaptureSession()
    /// 全局唯一的相机预览层（在 captureSession 启动前即一次性绑定，切页时仅无锁迁移父图层，彻底消除主线程卡顿）。
    let sharedPreviewLayer: AVCaptureVideoPreviewLayer
    /// 回调参数：关键点帧、完整相机内参 (fx,fy,cx,cy)、单调时钟 ms、单帧硬件审计元数据、原始视频帧缓冲（供无阻塞视频录制）。
    var onFrame: ((FaceLandmarkFrame, LabCameraIntrinsics, Int64, LabFrameCaptureMeta, CVPixelBuffer) -> Void)?
    var onError: ((String) -> Void)?

    override init() {
        let layer = AVCaptureVideoPreviewLayer(session: captureSession)
        layer.videoGravity = .resizeAspectFill
        self.sharedPreviewLayer = layer
        super.init()
    }

    private let queue = DispatchQueue(label: "com.zkyjss.strabismuslab.camera", autoreleaseFrequency: .workItem)
    private let resizeContext = CIContext(options: [.cacheIntermediates: false])
    private var detector: FaceLandmarker?
    private var device: AVCaptureDevice?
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
            if self.exposureLockedFlag == locked { return }
            self.exposureLockedFlag = locked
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
                // 个别机型锁配置瞬时失败不中断采集流程
            }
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
            if let dev = self.device {
                try? dev.lockForConfiguration()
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

    private func configureSession() throws {
        captureSession.beginConfiguration()
        defer { captureSession.commitConfiguration() }

        guard let cam = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front) else {
            throw NSError(domain: "StrabismusLabCamera", code: 1, userInfo: [NSLocalizedDescriptionKey: "未找到前置摄像头"])
        }
        self.device = cam
        let input = try AVCaptureDeviceInput(device: cam)
        if captureSession.canAddInput(input) { captureSession.addInput(input) }

        let output = AVCaptureVideoDataOutput()
        output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(self, queue: queue)
        if captureSession.canAddOutput(output) { captureSession.addOutput(output) }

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

        if let conn = output.connection(with: .video) {
            if conn.isVideoOrientationSupported { conn.videoOrientation = .portrait }
            if conn.isVideoMirroringSupported {
                conn.automaticallyAdjustsVideoMirroring = false
                conn.isVideoMirrored = false
            }
            if conn.isCameraIntrinsicMatrixDeliverySupported { conn.isCameraIntrinsicMatrixDeliveryEnabled = true }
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
        autoreleasepool { process(sampleBuffer) }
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
            let mat = data.withUnsafeBytes { $0.load(as: simd_float3x3.self) }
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

    private func process(_ sampleBuffer: CMSampleBuffer) {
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
            let sourceTsMs: Int64 = ptsSec.isFinite && ptsSec > 0 ? Int64(ptsSec * 1000.0) : nowMs
            let measuredExposureSec: KotlinDouble? = device.flatMap { dev in
                let sec = CMTimeGetSeconds(dev.exposureDuration)
                return (sec.isFinite && sec > 0.0001 && sec < 0.25) ? KotlinDouble(value: sec) : nil
            }
            let captureMeta = LabFrameCaptureMeta(
                exposureSec: measuredExposureSec,
                exposureSource: measuredExposureSec != nil ? "AVCAPTURE_DEVICE" : "FPS_APPROX",
                sourceTimestampMs: KotlinLong(value: sourceTsMs),
                intrinsicsSource: intrinsicsSource,
                mirrored: false,
                cropNote: "\(activePresetTag)_\(gray.width)x\(gray.height)",
                exposureLocked: exposureLockedFlag,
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
                sourceElapsedRealtimeMs: KotlinLong(value: sourceTsMs)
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
