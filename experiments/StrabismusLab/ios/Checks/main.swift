import Foundation

// 在打包机上直接运行与 App 同一份求解器，无需摄像头或模拟器。
let p0 = "1111110000010000110001010011110100011100100101101110110011010100".map { $0 == "1" ? 1 : 0 }
var checks = 0
var overlap = false
for width in [320.0, 375, 393, 430] {
    for layout in SpatialLayout.allCases {
        for diameter in [24.0, 32] where layout != .axes || diameter == 24 {
            for offset in 0..<layout.count {
                for kind in 0..<6 where kind < 4 || layout.count == 8 {
                    var option = SpatialSettings(layout: layout, diameter: diameter)
                    if kind == 1 { option.interleave = true }
                    if kind == 2 { option.fixed = layout.count }
                    if kind == 3 { option.fixed = 1; option.partner = layout.count }
                    if kind == 4 { option.robustFour = true }
                    if kind == 5 { option.manualFour = [6, 2, 8, 1] }
                    let scale = width == 320 ? 5.5 : 6.05
                    let h = width == 320 ? 510.0 : 705.0
                    let plan = SpatialPlan.make(settings: option, width: width, height: h, scale: scale,
                                                cameraX: 7.3, offset: offset, p0: p0, hasProbe: true)!
                    let bench = SpatialPlan.make(settings: option, width: width, height: h, scale: scale,
                                                 cameraX: 7.3, offset: offset, p0: p0, hasProbe: false)!
                    precondition(bench.probeSlots.isEmpty && bench.lights == plan.lights && bench.chipSlotMap == plan.chipSlotMap)
                    let slots = plan.chipSlotMap
                    precondition(slots.count == 64 && slots.map { $0 > 0 ? 1 : 0 } == p0)
                    precondition(plan.slot(at: -1) == 0 && plan.slot(at: 8000) == 0 && plan.slot(at: 0) == slots[0])
                    precondition(plan.probeSlots.count == 16 && plan.probeSlots.filter { $0 == 0 }.count == 8)
                    let selected = Set(slots.filter { $0 > 0 })
                    precondition(selected == Set(plan.selectedSlots))
                    for slot in selected {
                        precondition(slots.prefix(32).filter { $0 == slot }.count == 16 / selected.count)
                        precondition(slots.suffix(32).filter { $0 == slot }.count == 16 / selected.count)
                    }
                    for p in plan.lights {
                        precondition(plan.probeSlots.filter { $0 == p.id }.count == 8 / layout.count)
                        let radius = diameter * scale / 2
                        precondition(abs(p.dxPt) + radius <= width / 2 - 3.99)
                        precondition(plan.fixationYPt + p.dyPt - radius >= 3.99)
                        precondition(plan.fixationYPt + p.dyPt + radius <= h - 75.99)
                        precondition(abs((7.3 - p.xMm) * scale - p.dxPt) < 1e-6)
                        precondition(hypot(p.dxPt, p.dyPt) >= radius + 18.99)
                        for q in plan.lights where p.id != q.id {
                            if hypot(p.dxPt - q.dxPt, p.dyPt - q.dyPt) < 2 * radius { overlap = true }
                        }
                    }
                    if kind == 5 { precondition(plan.selectedSlots == [1, 2, 6, 8]) }
                    if kind == 4 {
                        precondition(selected.count == 4)
                        if width == 393 && offset == 0 && diameter == 32 {
                            print(layout.rawValue, "留一选四", plan.selectedSlots)
                        }
                    }
                    let data = try JSONEncoder().encode(plan)
                    let decoded = try JSONDecoder().decode(SpatialPlan.self, from: data)
                    precondition(plan == decoded)
                    checks += 1
                }
            }
        }
    }
}
precondition(overlap)
precondition(SpatialPlan.make(settings: SpatialSettings(), width: 120, height: 200, scale: 6.05,
                              cameraX: 0, offset: 0, p0: p0, hasProbe: true) == nil)
print("空间编码自检通过", checks)

// 有效时间累计、单帧跳动、闭眼、持续移动和同组复拍。
var gate = CaptureRange()
for ms in stride(from: 0, through: 600, by: 40) {
    _ = gate.arm(33, span: 470, now: Int64(ms))
}
let held = gate.progress
_ = gate.arm(nil, span: nil, now: 770)
precondition(gate.progress == held && held < 1)
_ = gate.arm(33, span: 470, now: 840)
precondition(gate.progress < 1)
for ms in stride(from: 880, through: 1080, by: 40) {
    _ = gate.arm(33, span: 470, now: Int64(ms))
}
precondition(gate.progress == 1)
precondition(!gate.sample(47, span: 470, now: 1120).usable)
precondition(!gate.sample(nil, span: nil, now: 1160).usable)
precondition(gate.sample(33, span: 470, now: 1280).segment == 1)
var prompts = 0
for ms in stride(from: 1320, through: 2640, by: 40) {
    let result = gate.sample(33, span: 550, now: Int64(ms))
    precondition(!result.usable)
    if result.prompt { prompts += 1 }
}
precondition(prompts == 1)
for ms in stride(from: 2680, through: 3080, by: 40) {
    _ = gate.sample(33, span: 470, now: Int64(ms))
}
let recovered = gate.sample(33, span: 470, now: 3120)
precondition(recovered.usable && recovered.segment == 2)
let previous = SpatialSettings(layout: .axes, diameter: 24, fixed: 1)
let adaptive = previous.resolved(adaptive: true)
precondition(previous.resolved(adaptive: false) == previous)
precondition(adaptive == SpatialSettings(layout: .spread, diameter: 32, fixed: 2, partner: 4, interleave: true))
var seed = SpatialPlan.make(settings: adaptive,
                            width: 393, height: 705, scale: 6.05, cameraX: 7.3, offset: 0,
                            p0: p0, hasProbe: false)!
seed.selectionMethod = "ADAPTIVE_24_V1"
// 持续供帧、单眼缺失、供帧中断分开验证。第六秒不能复用前两秒的亮斑。
for scenario in ["steady", "missing_right", "stale"] {
    var trace = CaptureTrace()
    var plan = seed
    for ms: Int64 in [1999,2000,2020,4000,6000,8000] {
        let n = Int(ms / 125)
        let end = scenario == "stale" ? min(n, 16) : n
        while trace.frames.count < end {
            let k = trace.frames.count
            let slot = plan.chipSlotMap[k]
            var profile = Data(repeating: 64, count: 1089)
            profile[544] = slot == 0 ? 78 : 114
            let peak = CapturePatch(profile: profile, clipped: 0)
            trace.frames.append(.init(hostMs: Int64(k * 125), stage: "formal", range: nil,
                                      chip: k, slot: slot, left: peak, right: scenario == "missing_right" ? nil : peak))
        }
        let old = plan.chipSlotMap
        trace.update(plan: &plan, elapsed: ms)
        precondition(plan.chipSlotMap.prefix(n) == old.prefix(n))
        precondition(plan.chipSlotMap.map { $0 > 0 ? 1 : 0 } == p0)
    }
    let expected: [String]
    switch scenario {
    case "steady": expected = ["both_eyes", "both_eyes", "both_eyes"]
    case "missing_right": expected = ["add_upper", "add_remaining", "full_set"]
    default: expected = ["both_eyes", "both_eyes", "add_upper"]
    }
    precondition(trace.decisions.map { $0.reason } == expected)
    precondition(plan.probeSlots.isEmpty && Set(plan.chipSlotMap.filter { $0 != 0 }) == Set(plan.selectedSlots))
    precondition(seed.selectedSlots == [2,4])
    let data = try JSONEncoder().encode(trace)
    let replay = try JSONDecoder().decode(CaptureTrace.self, from: data)
    precondition(replay.decisions.count == 3 && replay.frames.count == (scenario == "stale" ? 16 : 64))
}
// 正好在检查点眨眼也不强行扩展。超过宽限或转到新机位时不借用之前的稳定距离。
var blinking = CaptureTrace()
func qualityFrame(_ time: Int64, _ phase: String, _ segment: Int = 1) -> CaptureTrace.Frame {
    let reading = CaptureRange.Reading(distance: nil, spanRatio: nil, state: phase, segment: segment, prompt: false)
    return .init(hostMs: time, stage: "formal", range: reading,
                 chip: nil, slot: nil, left: nil, right: nil)
}
blinking.frames.append(qualityFrame(1800, "stable"))
blinking.frames.append(qualityFrame(2000, "missing"))
precondition(!blinking.rangeRequiresExpansion)
blinking.frames.append(qualityFrame(2170, "missing"))
precondition(blinking.rangeRequiresExpansion)
blinking.frames.append(qualityFrame(2500, "stable"))
blinking.frames.append(qualityFrame(2530, "missing", 2))
precondition(blinking.rangeRequiresExpansion)
var glare = [UInt8](repeating: 64, count: 1089)
glare[544] = 124
let repeated = [2: [0: [glare], 2: [glare]]]
let staticPeaks = CapturePatch.scores(repeated, dark: [glare, glare, glare])
precondition(staticPeaks[2] == [0,0])
glare[554] = 119
let blank = [UInt8](repeating: 64, count: 1089)
let competing = CapturePatch.scores([2: [0: [glare], 2: [glare]]], dark: [blank,blank,blank])
precondition(competing[2] == [60,55])
print("测距分段、补灯与原码保持自检通过")
