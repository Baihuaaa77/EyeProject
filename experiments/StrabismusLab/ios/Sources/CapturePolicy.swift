import Foundation

// 只决定何时开始、是否需要更多灯位和哪些帧应分开复算。不产生眼位或临床判定。
struct CaptureRange {
    struct Reading: Codable {
        let distance: Float?
        let spanRatio: Float?
        let state: String
        let segment: Int
        let prompt: Bool
        var usable: Bool { state == "stable" }
    }
    private var values = [Float]()
    private var spans = [Float]()
    private var start: Int64?
    private var lastGood: Int64?
    private var suspect: Int64?
    private var recovering: Int64?
    private var lastTime: Int64?
    private var separated = false
    private var prompted = false
    private var segment = 1
    private(set) var progress = 0.0
    let target: Float
    init(target: Float = 33) { self.target = target }

    private mutating func smooth(_ raw: Float?) -> Float? {
        guard let raw, raw.isFinite, raw > 8, raw < 120 else { return nil }
        values.append(raw)
        if values.count > 5 { values.removeFirst() }
        return values.sorted()[values.count / 2]
    }

    // 眨眼时冻结进度，恢复后补足有效时间。失联或持续偏离时重新确认。
    mutating func arm(_ raw: Float?, span: Float?, now: Int64) -> (Float?, Bool) {
        if let t = lastGood, now - t > 350 { self = CaptureRange(target: target) }
        let distance = smooth(raw)
        guard let d = distance, abs(d - target) <= 2, let raw, abs(raw - target) <= 2,
              let span, span.isFinite, span > 0 else {
            return (distance, false)
        }
        if let t = lastGood, now - t > 80 { start = (start ?? t) + (now - t) }
        if start == nil { start = now }
        lastGood = now
        spans.append(span)
        if spans.count > 24 { spans.removeFirst() }
        progress = min(1, Double(now - (start ?? now)) / 800)
        return (d, true)
    }

    mutating func sample(_ raw: Float?, span: Float?, now: Int64) -> Reading {
        if let t = lastTime, now - t > 450 {
            separated = true
            recovering = nil
            values.removeAll()
        }
        lastTime = now
        let distance = smooth(raw)
        let ratio = spans.isEmpty ? nil : span.map { $0 / spans.sorted()[spans.count / 2] }
        let moved = ratio.map { abs($0 - 1) > 0.065 } ?? false
        var state = "stable"
        if distance == nil || span == nil { state = "missing" }
        else if moved { state = "scale" }
        else if abs((distance ?? target) - target) > 2 || abs((raw ?? target) - target) > 2 {
            state = "distance"
        }
        var prompt = false
        if state != "stable" {
            recovering = nil
            if suspect == nil { suspect = now }
            let duration = now - (suspect ?? now)
            if duration >= 450 { separated = true }
            if duration >= 1000 && !prompted { prompt = true; prompted = true }
        } else {
            suspect = nil
            if separated {
                if recovering == nil { recovering = now }
                if now - (recovering ?? now) >= 400 {
                    segment += 1
                    separated = false
                    recovering = nil
                } else { state = "recovering" }
            }
        }
        return Reading(distance: distance, spanRatio: ratio, state: state, segment: segment, prompt: prompt)
    }
}

struct CapturePeak: Codable {
    let x: Int
    let y: Int
    let contrast: Int
    let clipped: Int
}

struct CaptureTrace: Codable {
    struct Frame: Codable {
        let hostMs: Int64
        let stage: String
        let range: CaptureRange.Reading?
        let chip: Int?
        let slot: Int?
        let left: CapturePeak?
        let right: CapturePeak?
    }
    struct Decision: Codable {
        let elapsedMs: Int64
        let fromChip: Int
        let segment: Int
        let leftSupport: [Int]
        let rightSupport: [Int]
        let reason: String
        let schedule: [Int]
    }
    var version = "capture-q1"
    var alignmentMs = 46
    var frames = [Frame]()
    var decisions = [Decision]()
    var longestSegmentMs: Int64 {
        var windows = [Int: Int64]()
        var prev: Frame?
        for frame in frames where frame.stage == "formal" {
            if let v = frame.range, v.usable, let p = prev, p.range?.usable == true, p.range?.segment == v.segment {
                windows[v.segment, default: 0] += min(80, max(0, frame.hostMs - p.hostMs))
            }
            prev = frame
        }
        return windows.values.max() ?? 0
    }

    // 亮暗用相同的局部峰定义。每个亮码元只投一票，两个不同码元的峰须同位且超过暗场。
    func supported(left: Bool, segment: Int, before chip: Int) -> [Int] {
        var dark = [Int]()
        var peaks = [Int: [Int: CapturePeak]]()
        for f in frames where f.stage == "formal" && (f.range?.segment ?? 1) == segment {
            guard f.range?.usable != false, let k = f.chip, k < chip, let slot = f.slot,
                  let p = left ? f.left : f.right, p.clipped <= 50 else { continue }
            if slot == 0 { dark.append(p.contrast) }
            else if (peaks[slot]?[k]?.contrast ?? -1) < p.contrast { peaks[slot, default: [:]][k] = p }
        }
        guard dark.count >= 3 else { return [] }
        let threshold = max(15, dark.sorted()[dark.count / 2] + 8)
        return peaks.keys.sorted().filter { key in
            let hits = peaks[key]!.values.filter { $0.contrast >= threshold }
            return hits.contains { a in
                hits.filter { b in
                    let dx = a.x - b.x, dy = a.y - b.y
                    return dx * dx + dy * dy <= 36
                }.count >= 2
            }
        }
    }

    // 以显示回调为界，只给未显示的亮码元重新分配位置，亮灭节奏和总时长不变。
    mutating func update(plan: inout SpatialPlan, elapsed: Int64) {
        guard plan.adaptive, elapsed >= 2000, elapsed < 8000,
              (decisions.last?.elapsedMs ?? 0) / 2000 < elapsed / 2000 else { return }
        let chip = Int(elapsed / 125)
        let segment = frames.last?.range?.segment ?? 1
        let l = supported(left: true, segment: segment, before: chip)
        let r = supported(left: false, segment: segment, before: chip)
        var schedule = plan.selectedSlots
        var reason = "both_eyes"
        if l.count < 2 || r.count < 2 || frames.last?.range?.usable == false {
            // 优先补与起始下方双灯纵向分离的上方两角，此后补足八点。先发新增灯。
            if schedule.count == 2 { schedule = [7,8,2,4]; reason = "add_upper" }
            else if schedule.count == 4 { schedule = [3,1,5,6,7,8,2,4]; reason = "add_remaining" }
            else { reason = "full_set" }
            if schedule.count > plan.selectedSlots.count {
                var on = 0
                for k in chip..<64 where plan.chipSlotMap[k] != 0 {
                    plan.chipSlotMap[k] = schedule[on % schedule.count]
                    on += 1
                }
                plan.selectedSlots = schedule
            }
        }
        decisions.append(Decision(elapsedMs: elapsed, fromChip: chip, segment: segment,
                                  leftSupport: l, rightSupport: r, reason: reason, schedule: schedule))
    }

    func write(to directory: URL) {
        do {
            try JSONEncoder().encode(self).write(to: directory.appendingPathComponent("capture_quality.json"), options: .atomic)
        } catch { NSLog("采集质量记录写入失败 %@", error.localizedDescription) }
    }
}
