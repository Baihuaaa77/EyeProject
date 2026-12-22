import Foundation

/// 灯号按屏幕上看到的位置编号。物理 x 轴沿非镜像相机正向，屏幕向右为负。
enum SpatialLayout: String, CaseIterable, Codable, Identifiable {
    case vertical = "V2", axes = "AX4", diagonal = "DG4", ring = "R8", spread = "W8"
    var id: String { rawValue }

    var title: String {
        switch self {
        case .vertical: return "上下两点"
        case .axes: return "正向四点"
        case .diagonal: return "斜向四点"
        case .ring: return "等距八点"
        case .spread: return "扩展八点"
        }
    }

    var count: Int {
        switch self {
        case .vertical: return 2
        case .axes, .diagonal: return 4
        case .ring, .spread: return 8
        }
    }
}

struct SpatialSettings: Equatable {
    var layout: SpatialLayout = .spread
    var diameter: Double = 32
    var fixed: Int? = nil
    var partner: Int? = nil
    var robustFour = false
    var manualFour: [Int]? = nil
    var interleave = false

    // 手动方案仍保留上次设置。按需模式的光斑、灯位和时序必须一起切换。
    func resolved(adaptive: Bool) -> SpatialSettings {
        if !adaptive { return self }
        return SpatialSettings(layout: .spread, diameter: 32, fixed: 2, partner: 4, interleave: true)
    }
}

/// 物理坐标贯穿全程，按需补灯只允许更新未显示的码元。0 始终为灭灯。
struct SpatialPlan: Codable, Equatable {
    struct Light: Codable, Equatable, Identifiable {
        let id: Int
        let xMm: Double
        let yMm: Double
        let dxPt: Double
        let dyPt: Double
    }

    let version: String
    let layout: SpatialLayout
    let lights: [Light]
    let fixedSlot: Int?
    var selectedSlots: [Int]
    var selectionMethod: String
    var adaptive: Bool { selectionMethod == "ADAPTIVE_24_V1" }
    let cadence: String
    let orderOffset: Int
    let probeSlots: [Int]
    var chipSlotMap: [Int]
    let diameterMm: Double
    let ptPerMm: Double
    let screenWidthPt: Double
    let usableHeightPt: Double
    let fixationYPt: Double
    let fixationOffsetXMm: Double
    let fixationOffsetYMm: Double
    let radiusMm: Double
    let scaleSource: String

    var selectionTitle: String {
        if adaptive { return "双灯起步 · 按需补灯" }
        if selectionMethod == "MAX_MIN_AREA_4" { return "留一选四" }
        if selectionMethod == "MANUAL_FOUR" { return selectedSlots.map(String.init).joined(separator: "·") + " 号" }
        if selectionMethod == "MANUAL_PAIR" { return selectedSlots.map(String.init).joined(separator: " + ") + " 号" }
        return "\(selectedSlots.count) 点"
    }

    var label: String {
        if let id = fixedSlot { return "\(layout.title) · 固定 \(id) 号" }
        if selectionMethod != "ALL" { return layout.title + " · " + selectionTitle }
        return layout.title + (cadence == "PER_ON" ? " · 逐亮切换" : " · 分段轮换")
    }

    var code: String {
        if adaptive { return "W8A24" }
        let ids = selectedSlots.map(String.init).joined()
        let tag = selectionMethod == "MAX_MIN_AREA_4" ? "G" : (selectionMethod == "ALL" ? "" : "S")
        return layout.rawValue + tag + (tag.isEmpty ? "" : ids) + (cadence == "PER_ON" ? "I" : (cadence == "BLOCK" ? "B" : "F"))
    }

    func light(_ slot: Int) -> Light? {
        guard slot > 0, slot <= lights.count else { return nil }
        return lights[slot - 1]
    }

    func slot(at ms: Int64) -> Int {
        guard ms >= 0, ms < 8000 else { return 0 }
        return chipSlotMap[Int(ms / 125)]
    }

    // 局部响应 g = a + J s。若任一灯完全被挡，余下三点的增广设计矩阵
    // [1, x, y] 行列式绝对值等于三角形面积的两倍。枚举所有四点子集，最大化最差面积。
    // 该准则衡量二维响应可辨识性，并不代表已测得的单灯质量。
    static func robustSubset(_ lights: [Light]) -> [Int] {
        guard lights.count == 8 else { return [] }
        func area(_ a: Light, _ b: Light, _ c: Light) -> Double {
            abs((b.xMm - a.xMm) * (c.yMm - a.yMm) - (b.yMm - a.yMm) * (c.xMm - a.xMm))
        }
        var best = 0.0
        var result: [Int] = []
        for i in 0..<5 {
            for j in (i+1)..<6 {
                for k in (j+1)..<7 {
                    for l in (k+1)..<8 {
                        let a = lights[i], b = lights[j], c = lights[k], d = lights[l]
                        let score = min(area(a,b,c), area(a,b,d), area(a,c,d), area(b,c,d))
                        if score > best + 1e-7 {
                            result = [a.id, b.id, c.id, d.id]
                            best = score
                        }
                    }
                }
            }
        }
        return result
    }

    // 仅按几何分散探测点。没有把几何距离当作测量精度或避反光概率。
    static func make(settings: SpatialSettings, width: Double, height: Double, scale: Double,
                     cameraX: Double, offset: Int, p0: [Int], hasProbe: Bool,
                     measuredWidth: Bool = false) -> SpatialPlan? {
        let diameter = settings.diameter
        guard [24.0, 32.0].contains(diameter), scale.isFinite, (5...8).contains(scale),
              width.isFinite, height.isFinite, cameraX.isFinite, offset >= 0,
              p0.count == 64, p0.prefix(32).filter({ $0 > 0 }).count == 16,
              p0.suffix(32).filter({ $0 > 0 }).count == 16 else { return nil }
        let fixY = 36 * scale + 9  // 与原 33 cm 上下双位的固视靶同一锚点（相对安全区）
        // 两种直径共用大圆盘可行域，同机换直径时不偷换灯位。正向四点为小孔径特例。
        let radius = settings.layout == .axes ? diameter / 2 : 16
        let limitX = (width / 2 - 4) / scale - radius
        let limitUp = (fixY - 4) / scale - radius
        let limitDown = (height - fixY - 76) / scale - radius
        let r = settings.layout == .axes ? min(19.5, limitX) : 20
        guard limitX > 0, limitUp >= r, limitDown >= r,
              r - diameter / 2 >= 4, (r - diameter / 2) * scale >= 19 else { return nil }
        let n = settings.layout.count
        if let fixed = settings.fixed, !(1...n).contains(fixed) { return nil }

        // 固视靶在两圆中央，直径 32 mm 时净空 8 mm。左右空间不足时沿等距圆弧布点。
        let angle = asin(min(1, limitX / r))
        struct Center { let x: Double; let y: Double }
        var centers: [Center] = []
        switch settings.layout {
        case .vertical, .spread:
            centers = [Center(x: 0, y: -r), Center(x: 0, y: r)]
        case .axes:
            centers = [Center(x: 0, y: -r), Center(x: r, y: 0),
                       Center(x: 0, y: r), Center(x: -r, y: 0)]
        case .diagonal, .ring:
            let half = n / 2
            // 上、下两段圆弧各自等分，最大化相邻点最小角距，宽屏时恢复等角旋转布局。
            let extent = min(angle, Double.pi / 2 - Double.pi / Double(n))
            guard extent >= .pi / 8 else { return nil }
            for side in [1.0, -1.0] {
                for i in 0..<half {
                    let a = -extent + 2 * extent * Double(i) / Double(half - 1)
                    centers.append(Center(x: side * r * sin(a), y: -side * r * cos(a)))
                }
            }
        }
        if settings.layout == .spread {
            // 保留原 V40 上下锚点。网格内成对加入左右镜像点，使新点与已有点以及两新点之间的最小距离尽量大。
            let down = min(50, limitDown)
            let reach = min(20, limitX)
            let nx = Int(ceil(reach))
            let ny = Int(ceil((down + r) / 2))
            for _ in 0..<3 {
                var best = Center(x: 0, y: 0)
                var farthest = 0.0
                for iy in 0...ny {
                    let y = -r + (down + r) * Double(iy) / Double(ny)
                    for ix in 0...nx {
                        let x = reach * Double(ix) / Double(nx)
                        guard hypot(x, y) >= r - 1e-6 else { continue }
                        var nearest = 2 * x
                        for c in centers { nearest = min(nearest, hypot(x - c.x, y - c.y)) }
                        if nearest > farthest + 1e-7 {
                            best = Center(x: x, y: y)
                            farthest = nearest
                        }
                    }
                }
                guard farthest >= 6 else { return nil }
                centers.append(Center(x: -best.x, y: best.y))
                centers.append(best)
            }
        }
        let lights = centers.enumerated().map { i, pt in
            Light(id: i + 1, xMm: cameraX - pt.x, yMm: 47 + pt.y,
                  dxPt: pt.x * scale, dyPt: pt.y * scale)
        }

        // 交错访问，避免顺时针追灯。每半段的 16 个亮码元按位置均分。
        // 后半段对同一批灯位逆序并错开半圈。暗码元既不点灯也不进位。
        let shift = offset % n
        var order: [Int] = []
        for i in 0..<(n / 2) {
            order.append((i + shift) % n + 1)
            order.append((i + shift + n / 2) % n + 1)
        }
        let second = n == 2 ? order : (0..<n).map { order[(n - 1 - $0 + n / 2) % n] }
        var probe: [Int] = []
        if hasProbe {
            for i in 0..<8 {
                probe.append(0)
                probe.append((i / n).isMultiple(of: 2) ? order[i % n] : second[i % n])
            }
        }
        let selected: [Int]
        let method: String
        if let manual = settings.manualFour {
            guard n == 8, !settings.robustFour, settings.fixed == nil, settings.partner == nil,
                  manual.count == 4, Set(manual).count == 4, manual.allSatisfy({ (1...n).contains($0) }) else { return nil }
            selected = manual.sorted()
            method = "MANUAL_FOUR"
        } else if settings.robustFour {
            guard n == 8, settings.fixed == nil, settings.partner == nil else { return nil }
            selected = robustSubset(lights)
            method = "MAX_MIN_AREA_4"
        } else if let other = settings.partner {
            guard let first = settings.fixed, other != first, (1...n).contains(other) else { return nil }
            selected = [first, other]
            method = "MANUAL_PAIR"
        } else if let fixed = settings.fixed {
            selected = [fixed]
            method = "FIXED"
        } else {
            selected = Array(1...n)
            method = "ALL"
        }
        let m = selected.count
        guard m > 0, 16 % m == 0 else { return nil }
        // 预检顺序只由候选集和起点决定，选择子集不改变预检。
        let firstHalf: [Int]
        let secondHalf: [Int]
        if method == "ALL" {
            firstHalf = order
            secondHalf = second
        } else {
            firstHalf = (0..<m).map { selected[($0 + shift) % m] }
            secondHalf = m <= 2 ? firstHalf : Array(firstHalf.reversed())
        }
        let block = settings.interleave ? 1 : 16 / m
        var on = 0
        var slots: [Int] = []
        for bit in p0 {
            guard bit > 0 else { slots.append(0); continue }
            let index = (on % 16 / block) % m
            slots.append(on < 16 ? firstHalf[index] : secondHalf[index])
            on += 1
        }
        return SpatialPlan(
            version: "spatial-v1", layout: settings.layout, lights: lights,
            fixedSlot: m == 1 ? selected[0] : nil, selectedSlots: selected, selectionMethod: method,
            cadence: m == 1 ? "FIXED" : (settings.interleave ? "PER_ON" : "BLOCK"),
            orderOffset: shift, probeSlots: probe, chipSlotMap: slots, diameterMm: diameter, ptPerMm: scale,
            screenWidthPt: width, usableHeightPt: height, fixationYPt: fixY,
            fixationOffsetXMm: cameraX, fixationOffsetYMm: 47, radiusMm: r,
            scaleSource: measuredWidth ? "MEASURED_DISPLAY_WIDTH" : "NOMINAL_6.05_PT_PER_MM"
        )
    }
}
