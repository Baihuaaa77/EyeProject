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
