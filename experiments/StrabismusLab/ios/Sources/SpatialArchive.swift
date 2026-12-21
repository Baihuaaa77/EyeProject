import Foundation

extension SpatialPlan {
    /// 只确认文件、回调、逐灯覆盖。相机曝光、反光来源和测角精度另行核验。
    func recordingWarning(directory: URL) -> String? {
        struct Tick: Decodable { let activeLightSlot: Int; let chip: Int }
        struct Frame: Decodable { let activeLightSlot: Int }
        let decoder = JSONDecoder()
        do {
            let body = try Data(contentsOf: directory.appendingPathComponent("display_events.jsonl"))
            let frames = try Data(contentsOf: directory.appendingPathComponent("video_frames.jsonl"))
            var chips = Set<Int>()
            for line in body.split(separator: 10) {
                let tick = try decoder.decode(Tick.self, from: Data(line))
                guard chipSlotMap.indices.contains(tick.chip), tick.activeLightSlot == chipSlotMap[tick.chip] else {
                    return "实际显示灯位与计划不符，请保留本条并重拍。"
                }
                chips.insert(tick.chip)
            }
            guard chips.count == chipSlotMap.count else { return "仅覆盖 \(chips.count) / 64 个码元，记录已保留。" }
            var slots = Set<Int>()
            for line in frames.split(separator: 10) {
                slots.insert(try decoder.decode(Frame.self, from: Data(line)).activeLightSlot)
            }
            guard slots == Set(chipSlotMap) else { return "正式段有灯位缺帧或编号异常，建议重拍。" }
        } catch {
            return "无法核对多位置时间线，建议重拍。"
        }
        return nil
    }
}

/// 无脸台架走独立原片录制，只导出采集事实，避免用人体模型填充测量结果。
enum BenchRawArchive {
    static func export(directory: URL, metadata: DatasetSampleMeta) throws {
        let stamps = try Data(contentsOf: directory.appendingPathComponent("video_frames.jsonl"))
        let columns = ["videoFrameIndex", "hostTimeMs", "sourceTimestampMs", "ptsMs", "exposureSec", "exposureLocked",
                       "activeLightSlot", "activeLightOffsetXMm", "activeLightOffsetYMm", "stimulusIntensity",
                       "stimulusCode", "rawDistanceCm", "yawDeg", "pitchDeg", "rollDeg"]
        var csv = columns.joined(separator: ",") + "\n"
        for line in stamps.split(separator: 10) {
            guard let row = try JSONSerialization.jsonObject(with: Data(line)) as? [String: Any] else {
                throw CocoaError(.fileReadCorruptFile)
            }
            csv += columns.map { (row[$0] as? NSNumber)?.stringValue ?? "" }.joined(separator: ",") + "\n"
        }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let summary = try encoder.encode(metadata)
        try stamps.write(to: directory.appendingPathComponent("frames.jsonl"), options: .atomic)
        try csv.write(to: directory.appendingPathComponent("frames.csv"), atomically: true, encoding: .utf8)
        try summary.write(to: directory.appendingPathComponent("session_summary.json"), options: .atomic)
    }
}
