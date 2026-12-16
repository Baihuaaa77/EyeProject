import AVFoundation
import EyeScreening

/// 每个成功送入编码器的 RGB 帧对应一条记录。无深度也保留这一帧，不拿前一帧填补。
final class DepthClip {
    private let folder: URL
    private let writer: AVAssetWriter
    private let input: AVAssetWriterInput
    private let adaptor: AVAssetWriterInputPixelBufferAdaptor
    private let maps: FileHandle
    private let rows: FileHandle
    private let csv: FileHandle
    private var firstUs: Int64?
    private var lastUs: Int64 = -1
    private var frameCount = 0
    private var depthCount = 0
    private var liveCount = 0
    private var skipped = 0
    private var bytes = 0
    private var calibrated = false
    private var summary: [String: Any]
    private(set) var seconds = 0

    private static func error(_ message: String) -> NSError {
        NSError(domain: "TrueDepthCheck", code: 1, userInfo: [NSLocalizedDescriptionKey: message])
    }

    init(video: CVPixelBuffer, device: AVCaptureDevice) throws {
        let manager = FileManager.default
        let root = try manager.url(for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        var url = root.appendingPathComponent("TrueDepthChecks").appendingPathComponent(UUID().uuidString)
        try manager.createDirectory(at: url, withIntermediateDirectories: true)
        var attributes = URLResourceValues()
        attributes.isExcludedFromBackup = true
        try url.setResourceValues(attributes)
        folder = url
        let w = CVPixelBufferGetWidth(video), h = CVPixelBufferGetHeight(video)
        summary = [
            "schema": "truedepth-v1", "complete": false, "created": ISO8601DateFormatter().string(from: Date()),
            "camera": device.deviceType.rawValue, "width": w, "height": h, "mirrored": false,
            "orientation": "portrait", "depthFormat": "float32-le-meters", "frameCount": 0, "depthCount": 0,
            "build": Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        ]
        func file(_ name: String) throws -> FileHandle {
            let path = url.appendingPathComponent(name)
            try Data().write(to: path, options: .withoutOverwriting)
            return try FileHandle(forWritingTo: path)
        }
        maps = try file("depth.f32")
        rows = try file("frames.jsonl")
        csv = try file("frames.csv")
        try csv.write(contentsOf: Data("index,ptsUs,sourceUs,depthUs,depthOffset,depthWidth,depthHeight,liveCm,fx,fy,depthAccuracy,depthQuality,filtered\n".utf8))
        writer = try AVAssetWriter(outputURL: url.appendingPathComponent("original.mp4"), fileType: .mp4)
        let compression: [String: Any] = [
            AVVideoAverageBitRateKey: 24_000_000, AVVideoAllowFrameReorderingKey: false,
            AVVideoMaxKeyFrameIntervalKey: 30
        ]
        let settings: [String: Any] = [
            AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: w, AVVideoHeightKey: h,
            AVVideoCompressionPropertiesKey: compression
        ]
        input = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
        input.expectsMediaDataInRealTime = true
        input.mediaTimeScale = 1_000_000
        adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: nil)
        guard writer.canAdd(input) else { throw Self.error("无法创建录像") }
        writer.add(input)
        try writeSummary()
        guard writer.startWriting() else { throw writer.error ?? Self.error("无法开始录制") }
        writer.startSession(atSourceTime: .zero)
    }

    private func writeSummary() throws {
        let data = try JSONSerialization.data(withJSONObject: summary, options: [.prettyPrinted, .sortedKeys])
        try data.write(to: folder.appendingPathComponent("session_summary.json"), options: .atomic)
    }

    func append(video: CVPixelBuffer, time: CMTime, depth: AVDepthData?, depthTime: CMTime,
                device: AVCaptureDevice, intrinsics k: LabCameraIntrinsics, source: String,
                iris: [Float], liveCm: Float?) throws {
        guard writer.status == .writing else { throw writer.error ?? Self.error("录制中断") }
        let us = CMTimeConvertScale(time, timescale: 1_000_000, method: .default).value
        guard input.isReadyForMoreMediaData, us > lastUs else { skipped += 1; return }
        let pts = us - (firstUs ?? us)
        guard adaptor.append(video, withPresentationTime: CMTime(value: pts, timescale: 1_000_000)) else {
            throw writer.error ?? Self.error("写入视频失败")
        }
        firstUs = firstUs ?? us
        lastUs = us
        seconds = Int(pts / 1_000_000)
        let depthUs: Int64 = depthTime.isNumeric ? CMTimeConvertScale(depthTime, timescale: 1_000_000, method: .default).value : -1
        var offset = -1, dw = 0, dh = 0
        var accuracy = "missing", quality = "missing"
        let filtered = depth?.isDepthDataFiltered ?? false
        if let depth = depth {
            let map = depth.depthDataMap
            dw = CVPixelBufferGetWidth(map)
            dh = CVPixelBufferGetHeight(map)
            offset = bytes
            try writeDepth(map, width: dw, height: dh)
            bytes += dw * dh * MemoryLayout<Float>.size
            depthCount += 1
            accuracy = depth.depthDataAccuracy == .absolute ? "absolute" : "relative"
            quality = depth.depthDataQuality == .high ? "high" : "low"
            if !calibrated, let calibration = depth.cameraCalibrationData {
                let m = calibration.intrinsicMatrix.columns
                let size = calibration.intrinsicMatrixReferenceDimensions
                let center = calibration.lensDistortionCenter
                var info: [String: Any] = [
                    "fx": m.0.x, "fy": m.1.y, "cx": m.2.x, "cy": m.2.y,
                    "width": size.width, "height": size.height, "pixelSize": calibration.pixelSize,
                    "distortionCenter": [center.x, center.y]
                ]
                info["distortionLUT"] = calibration.lensDistortionLookupTable?.base64EncodedString()
                info["inverseDistortionLUT"] = calibration.inverseLensDistortionLookupTable?.base64EncodedString()
                if JSONSerialization.isValidJSONObject(info) { summary["depthCalibration"] = info }
                calibrated = true
            }
        }
        if liveCm != nil { liveCount += 1 }
        let exposure = CMTimeGetSeconds(device.exposureDuration)
        let cm = liveCm ?? -1
        let frame: [String: Any] = [
            "index": frameCount, "ptsUs": pts, "sourceUs": us, "depthUs": depthUs,
            "width": CVPixelBufferGetWidth(video), "height": CVPixelBufferGetHeight(video),
            "depthWidth": dw, "depthHeight": dh, "depthOffset": offset, "filtered": filtered,
            "depthAccuracy": accuracy, "depthQuality": quality, "liveCm": cm,
            "fx": k.fx, "fy": k.fy, "cx": k.cx, "cy": k.cy, "intrinsicsSource": source,
            "fovDeg": device.activeFormat.videoFieldOfView, "iso": device.iso,
            "exposureSec": exposure.isFinite ? exposure : -1, "lensPosition": device.lensPosition,
            "iris": iris.allSatisfy({ $0.isFinite }) ? iris : []
        ]
        var json = try JSONSerialization.data(withJSONObject: frame)
        json.append(10)
        try rows.write(contentsOf: json)
        let line = "\(frameCount),\(pts),\(us),\(depthUs),\(offset),\(dw),\(dh),\(cm),\(k.fx),\(k.fy),\(accuracy),\(quality),\(filtered)\n"
        try csv.write(contentsOf: Data(line.utf8))
        frameCount += 1
    }

    private func writeDepth(_ map: CVPixelBuffer, width: Int, height: Int) throws {
        guard CVPixelBufferLockBaseAddress(map, .readOnly) == kCVReturnSuccess else {
            throw Self.error("无法读取深度图")
        }
        defer { CVPixelBufferUnlockBaseAddress(map, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(map) else { throw Self.error("深度图为空") }
        let stride = CVPixelBufferGetBytesPerRow(map)
        let used = width * MemoryLayout<Float>.size
        if stride == used {
            try maps.write(contentsOf: Data(bytesNoCopy: base, count: used * height, deallocator: .none))
        } else {
            var data = Data(capacity: used * height)
            for y in 0..<height {
                data.append(base.advanced(by: y * stride).assumingMemoryBound(to: UInt8.self), count: used)
            }
            try maps.write(contentsOf: data)
        }
    }

    func finish(queue: DispatchQueue, failure: String?, completion: @escaping (String) -> Void) {
        let finalize = { [self] in
            queue.async { [self] in
                do {
                    try maps.close()
                    try rows.close()
                    try csv.close()
                    let ok = failure == nil && writer.status == .completed && frameCount > 0 && depthCount > 0
                    summary["frameCount"] = frameCount
                    summary["depthCount"] = depthCount
                    summary["liveCount"] = liveCount
                    summary["skippedByWriter"] = skipped
                    summary["complete"] = ok
                    summary["error"] = failure ?? writer.error?.localizedDescription
                    try writeSummary()
                    if ok && liveCount > 0 {
                        completion("已保存 · \(seconds) 秒 · \(depthCount) 帧深度")
                    } else {
                        completion(failure ?? writer.error?.localizedDescription ?? "缺少有效深度，请重录")
                    }
                } catch { completion("保存失败，请检查剩余空间") }
            }
        }
        if writer.status == .writing && frameCount > 0 {
            input.markAsFinished()
            writer.finishWriting(completionHandler: finalize)
        } else {
            if writer.status == .writing { writer.cancelWriting() }
            finalize()
        }
    }
}
