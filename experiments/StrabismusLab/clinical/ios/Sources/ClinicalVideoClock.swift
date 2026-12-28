import Foundation
import AVFoundation

/// 只处理本机写出的单轨、无 B 帧、从零开始的 MP4。所有匹配都要求逐帧相等。
enum ClinicalVideoClock {
    static func verify(url: URL, submitted: [Int64]) -> Bool {
        guard submitted.first == 0, zip(submitted, submitted.dropFirst()).allSatisfy({ $0.0 < $0.1 }) else {
            return false
        }
        // 直接核对媒体时基中的 stts 和 stsz，避免读回时经过电影时间线的二次取整。
        if let data = try? Data(contentsOf: url, options: .mappedIfSafe),
           let exact = table(data, limit: submitted.count) {
            return exact == submitted
        }
        // 系统可能生成另一种封装。只接受读到结尾且逐个相符的原始样本。
        let asset = AVURLAsset(url: url)
        guard let reader = try? AVAssetReader(asset: asset),
              let track = asset.tracks(withMediaType: .video).first else { return false }
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: nil)
        guard reader.canAdd(output) else { return false }
        reader.add(output)
        guard reader.startReading() else { return false }
        var n = 0
        while let sample = output.copyNextSampleBuffer() {
            let pts = CMSampleBufferGetPresentationTimeStamp(sample)
            guard n < submitted.count, CMSampleBufferGetNumSamples(sample) == 1, pts.isNumeric,
                  CMTimeCompare(pts, CMTime(value: submitted[n], timescale: 1000)) == 0 else {
                reader.cancelReading()
                return false
            }
            n += 1
        }
        return reader.status == .completed && n == submitted.count
    }

    /// 仅在格式、样本数和时间结构可证实时返回时间戳。按范围读大端整数，不复制图像。
    static func table(_ data: Data, limit: Int) -> [Int64]? {
        typealias Box = Range<Int>
        func word(_ i: Int) -> Int {
            (Int(data[i]) << 24) | (Int(data[i+1]) << 16) | (Int(data[i+2]) << 8) | Int(data[i+3])
        }
        func boxes(_ range: Box) -> [String: Box]? {
            var i = range.lowerBound
            var items = [String: Box]()
            while i < range.upperBound {
                guard range.upperBound - i >= 8 else { return nil }
                var size = word(i)
                var header = 8
                if size == 1 {
                    // AVAssetWriter 为 mdat 保留了 64 位长度。S1 文件小于 4 GiB。
                    guard range.upperBound - i >= 16, word(i+8) == 0 else { return nil }
                    size = word(i+12)
                    header = 16
                }
                guard size >= header, size <= range.upperBound - i else { return nil }
                let name = String(decoding: data[(i+4)..<(i+8)], as: UTF8.self)
                if name == "trak" && items[name] != nil { return nil }
                items[name] = (i+header)..<(i+size)
                i += size
            }
            return items
        }
        guard limit > 0, limit <= 4096,
              let top = boxes(0..<data.count), top["mdat"] != nil, top["moof"] == nil,
              let movie = top["moov"], let track = boxes(movie)?["trak"], let parts = boxes(track),
              let media = parts["mdia"], let fields = boxes(media),
              let header = fields["mdhd"], header.count >= 20, data[header.lowerBound] == 0,
              word(header.lowerBound + 12) == 1000,
              let info = fields["minf"], let samples = boxes(info)?["stbl"], let items = boxes(samples),
              items["ctts"] == nil, let sizes = items["stsz"], sizes.count >= 12,
              word(sizes.lowerBound + 8) == limit,
              let timing = items["stts"], timing.count >= 8 else { return nil }
        if let edits = parts["edts"] {
            guard let list = boxes(edits)?["elst"], list.count == 20,
                  word(list.lowerBound) == 0, word(list.lowerBound + 4) == 1,
                  word(list.lowerBound + 12) == 0, word(list.lowerBound + 16) == 65536 else { return nil }
        }
        let runs = word(timing.lowerBound + 4)
        guard timing.count == 8 + 8 * runs, runs <= limit else { return nil }
        var result = [Int64]()
        var time: Int64 = 0
        for i in 0..<runs {
            let entry = timing.lowerBound + 8 + 8 * i
            let count = word(entry)
            let delta = Int64(word(entry + 4))
            guard count > 0, count <= limit - result.count else { return nil }
            for _ in 0..<count {
                result.append(time)
                time += delta
            }
        }
        return result.count == limit ? result : nil
    }
}
