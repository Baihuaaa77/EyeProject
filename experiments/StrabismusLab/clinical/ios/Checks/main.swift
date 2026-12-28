import Foundation
import AVFoundation

// 用真实编码器写非等间隔样本，覆盖 600/1000 旧时基和 1000/1000 新时基。全程只用合成黑帧。
func roundTrip(movieScale: Int32) throws {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".mp4")
    defer { try? FileManager.default.removeItem(at: url) }
    let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)
    writer.movieTimeScale = movieScale
    let settings: [String: Any] = [
        AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: 320, AVVideoHeightKey: 240,
        AVVideoCompressionPropertiesKey: [AVVideoAllowFrameReorderingKey: false]
    ]
    let input = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
    input.mediaTimeScale = 1000
    let format = kCVPixelFormatType_32BGRA
    let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
        kCVPixelBufferPixelFormatTypeKey as String: format,
        kCVPixelBufferWidthKey as String: 320, kCVPixelBufferHeightKey as String: 240
    ])
    writer.add(input)
    precondition(writer.startWriting())
    writer.startSession(atSourceTime: .zero)
    var pixel: CVPixelBuffer?
    precondition(CVPixelBufferCreate(nil, 320, 240, format, nil, &pixel) == kCVReturnSuccess)
    let buffer = pixel!
    CVPixelBufferLockBaseAddress(buffer, [])
    memset(CVPixelBufferGetBaseAddress(buffer)!, 0, CVPixelBufferGetDataSize(buffer))
    CVPixelBufferUnlockBaseAddress(buffer, [])
    var stamps: [Int64] = [0, 38, 99, 184, 230, 265]
    while stamps.count < 254 { stamps.append(stamps.last! + (stamps.count % 3 == 0 ? 34 : 33)) }
    let deadline = Date().addingTimeInterval(30)
    for time in stamps {
        while !input.isReadyForMoreMediaData && Date() < deadline { Thread.sleep(forTimeInterval: 0.002) }
        precondition(input.isReadyForMoreMediaData)
        precondition(adaptor.append(buffer, withPresentationTime: CMTime(value: time, timescale: 1000)))
    }
    input.markAsFinished()
    let done = DispatchSemaphore(value: 0)
    writer.finishWriting { done.signal() }
    precondition(done.wait(timeout: .now() + 30) == .success && writer.status == .completed)
    let bytes = try Data(contentsOf: url)
    precondition(ClinicalVideoClock.verify(url: url, submitted: stamps))
    let table = ClinicalVideoClock.table(bytes, limit: stamps.count)
    if let table { precondition(table == stamps) }
    precondition(ClinicalVideoClock.table(Data(bytes.dropLast(12)), limit: stamps.count) == nil)
    precondition(!ClinicalVideoClock.verify(url: url, submitted: Array(stamps.dropLast())))
    stamps[1] += 1
    precondition(!ClinicalVideoClock.verify(url: url, submitted: stamps))
    print("时基", movieScale, "不等帧间隔核验通过", table?.count ?? 0)
}
try roundTrip(movieScale: 600)
try roundTrip(movieScale: 1000)
