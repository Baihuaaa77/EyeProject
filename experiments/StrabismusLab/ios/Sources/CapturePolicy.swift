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

struct CapturePatch: Codable {
    // 直径归一到 48 个采样间距。中心 33 × 33 差分图按 int8 偏移 64 存储。
    let profile: Data
    let clipped: Int

    static func scores(_ pulses: [Int: [Int: [[UInt8]]]], dark: [[UInt8]]) -> [Int: [Int]] {
        guard dark.count >= 3 else { return [:] }
        let count = 33 * 33
        var background = [Int](repeating: 0, count: count)
        for k in 0..<count {
            let z = dark.suffix(15).map { Int($0[k]) }.sorted()
            background[k] = (z[z.count / 2] + z[(z.count - 1) / 2]) / 2
        }
        let around = [-34,-33,-32,-1,0,1,32,33,34]
        var floor = [Int](repeating: 64, count: count)
        for y in 1...31 {
            for x in 1...31 {
                let k = y * 33 + x
                for d in around { floor[k] = max(floor[k], background[k+d]) }
            }
        }
        var result = [Int: [Int]]()
        for (slot, chips) in pulses where chips.count >= 2 {
            var first = [Int](repeating: 0, count: count)
            var second = first
            for samples in chips.values {
                var mean = [Int](repeating: 0, count: count)
                for image in samples {
                    for k in 0..<count { mean[k] += Int(image[k]) }
                }
                for k in 0..<count { mean[k] = mean[k] / samples.count - floor[k] }
                for y in 2...30 {
                    for x in 2...30 {
                        let dx = x - 16, dy = y - 16
                        if dx*dx + dy*dy > 196 { continue }
                        let k = y * 33 + x
                        var peak = 0
                        for d in around { peak = max(peak, mean[k+d]) }
                        second[k] = max(second[k], min(first[k], peak))
                        first[k] = max(first[k], peak)
                    }
                }
            }
            var winner = 0
            for k in 0..<count where second[k] > second[winner] { winner = k }
            var other = 0
            for k in 0..<count {
                let x = k % 33 - winner % 33, y = k / 33 - winner / 33
                if x*x + y*y > 36 { other = max(other, second[k]) }
            }
            result[slot] = [second[winner], other]
        }
        return result
    }
}

struct CaptureTrace: Codable {
    struct Frame: Codable {
        let hostMs: Int64
        let stage: String
        let range: CaptureRange.Reading?
        let chip: Int?
        let slot: Int?
        let left: CapturePatch?
        let right: CapturePatch?
    }
    struct Decision: Codable {
        let elapsedMs: Int64
        let fromChip: Int
        let segment: Int
        let frameCount: Int
        let leftScores: [Int: [Int]]
        let rightScores: [Int: [Int]]
        let leftSupport: [Int]
        let rightSupport: [Int]
        let reason: String
        let schedule: [Int]
    }
    var version = "capture-q2"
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

    // 每个码元只投一票。取最近四秒、同一机位内的证据，拒绝亮暗都在的高光及竞争峰。
    func evidence(left: Bool, segment: Int, before chip: Int) -> [Int: [Int]] {
        var dark = [[UInt8]]()
        var pulses = [Int: [Int: [[UInt8]]]]()
        for f in frames where f.stage == "formal" && (f.range?.segment ?? 1) == segment {
            guard f.range?.usable != false, let k = f.chip, k < chip, k >= chip - 32, let slot = f.slot,
                  let p = left ? f.left : f.right, p.clipped <= 50, p.profile.count == 1089 else { continue }
            if slot == 0 { dark.append(Array(p.profile)) }
            else { pulses[slot, default: [:]][k, default: []].append(Array(p.profile)) }
        }
        return CapturePatch.scores(pulses, dark: dark)
    }

    private func supported(_ scores: [Int: [Int]]) -> [Int] {
        scores.keys.sorted().filter { key in
            guard let q = scores[key] else { return false }
            return q[0] >= 12 && 4*q[1] < 3*q[0]
        }
    }

    // 决策恰好遇到一次眨眼时，保留同段近期已有的充分证据，闭眼帧本身不投票。
    var rangeRequiresExpansion: Bool {
        guard let last = frames.last, let r = last.range, !r.usable else { return false }
        guard r.state != "recovering",
              let valid = frames.last(where: {
                  $0.stage == "formal" && $0.range?.segment == r.segment && $0.range?.usable == true
              }) else { return true }
        return last.hostMs - valid.hostMs > 350
    }

    // 以显示回调为界，只给未显示的亮码元重新分配位置，亮灭节奏和总时长不变。
    mutating func update(plan: inout SpatialPlan, elapsed: Int64) {
        guard plan.adaptive, elapsed >= 2000, elapsed < 8000,
              (decisions.last?.elapsedMs ?? 0) / 2000 < elapsed / 2000 else { return }
        let chip = Int(elapsed / 125)
        let segment = frames.last?.range?.segment ?? 1
        let ls = evidence(left: true, segment: segment, before: chip)
        let rs = evidence(left: false, segment: segment, before: chip)
        let l = supported(ls), r = supported(rs)
        var schedule = plan.selectedSlots
        var reason = "both_eyes"
        if l.count < 2 || r.count < 2 || rangeRequiresExpansion {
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
                                  frameCount: frames.count, leftScores: ls, rightScores: rs,
                                  leftSupport: l, rightSupport: r, reason: reason, schedule: schedule))
    }

    func write(to directory: URL) {
        do {
            try JSONEncoder().encode(self).write(to: directory.appendingPathComponent("capture_quality.json"), options: .atomic)
        } catch { NSLog("采集质量记录写入失败 %@", error.localizedDescription) }
    }
}
