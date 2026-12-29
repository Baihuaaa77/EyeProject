import EyeScreening
import SwiftUI

/// 采集画布按行读取 KMP 给出的屏幕掩码。
enum LabScreenTiles {
    static let rows = 3
    static let columns = 2

    static func isOn(_ mask: Int32, row: Int, column: Int) -> Bool {
        (mask & (Int32(1) << (row * columns + column))) != 0
    }
}

/// 准备、反应缓冲和录制都使用同一块画布。准备期间只保持首码亮度，不产生显示事件。
struct LabCaptureTarget: View {
    let stage: LabStage
    let config: LabProtocolConfig
    let intensity: Float
    let lowerLamp: Bool
    var fixedDual: Bool? = nil
    var screenPatternMask: Int32 = 0

    private var diameter: CGFloat { CGFloat(min(220, max(28, config.stimulusDiameterMm * 6.05))) }
    private var gap: CGFloat { 40 * 6.05 }
    private var cover: Bool { stage == .coverTest }
    private var near: Bool { stage == .nearFixation }
    private var dark: Bool { !cover && config.codingScheme == .dark }

    var body: some View {
        if near && config.stimulusLayout == .fullScreenCoded {
            fullScreenCodedTarget
        } else if near, let dual = fixedDual {
            // 无论单双灯，固视靶始终位于两灯中点，且与遮盖环节同形同位。
            let fix = CGFloat(config.fixationDotDiameterMm * 6.05)
            let middle = (diameter + gap) / 2
            let offset = dual ? (lowerLamp ? gap : 0) : gap / 2
            ZStack(alignment: .top) {
                Circle().fill(Color(white: Double(min(1, max(0, intensity)))))
                    .frame(width: diameter, height: diameter).offset(y: offset)
                ZStack {
                    Circle().fill(LabPalette.stimulusBlack)
                    LabCoverFocus(diameter: fix)
                }.frame(width: fix, height: fix).offset(y: middle - fix / 2)
            }
            .frame(maxWidth: .infinity, alignment: .top)
            .frame(height: diameter + gap, alignment: .top)
            .padding(.top, 9)
            .transaction { $0.animation = nil }
            .accessibilityHidden(true)
        } else if stage.usesOpticalStimulus && !dark {
            let fix = CGFloat(min(26, max(cover ? 4 : 0, config.fixationDotDiameterMm * 6.05)))
            ZStack(alignment: .top) {
                if near {
                    Circle().stroke(LabPalette.accent.opacity(0.45), lineWidth: 1.5)
                        .frame(width: diameter + 10, height: diameter + 10).offset(y: -5)
                }
                Circle()
                    .fill(cover ? LabPalette.stimulusWhite : Color(white: Double(min(1, max(0, intensity)))))
                    .frame(width: diameter, height: diameter)
                    .offset(y: cover && lowerLamp ? gap : 0)
                if cover {
                    LabCoverFocus(diameter: fix).offset(y: (diameter + gap - fix) / 2)
                } else if near {
                    LabNearFocus(diameter: fix).offset(y: (diameter - fix) / 2)
                }
            }
            .frame(maxWidth: .infinity, alignment: .top)
            .frame(height: diameter + (cover ? gap : 0), alignment: .top)
            .padding(.top, near || cover ? 9 : 4)
            .transaction { $0.animation = nil }
            .accessibilityHidden(true)
        }
    }

    /// 对准、缓冲和采集中共用一个固视点。掩码为零时不显示任何编码块。
    private var fullScreenCodedTarget: some View {
        GeometryReader { proxy in
            let tileWidth = max(1, proxy.size.width / CGFloat(LabScreenTiles.columns))
            let tileHeight = max(1, proxy.size.height / CGFloat(LabScreenTiles.rows))
            ZStack {
                if screenPatternMask == 0 {
                    LabPalette.stimulusMidGray
                } else {
                    VStack(spacing: 0) {
                        ForEach(0..<LabScreenTiles.rows, id: \.self) { row in
                            HStack(spacing: 0) {
                                ForEach(0..<LabScreenTiles.columns, id: \.self) { column in
                                    let on = LabScreenTiles.isOn(screenPatternMask, row: row, column: column)
                                    (on ? LabPalette.stimulusWhite : LabPalette.stimulusBlack)
                                        .frame(width: tileWidth, height: tileHeight)
                                }
                            }
                        }
                    }
                }
                Circle().fill(LabPalette.stimulusBlack).frame(width: 30, height: 30)
                Circle().stroke(LabPalette.inkPrimary.opacity(0.72), lineWidth: 1.5)
                    .frame(width: 30, height: 30)
                Circle().fill(LabPalette.accent).frame(width: 12, height: 12)
            }
            .frame(width: proxy.size.width, height: proxy.size.height)
            .background(LabPalette.stimulusBlack)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .transaction { $0.animation = nil }
        .accessibilityHidden(true)
    }
}

// 保留原来的黑色遮挡范围，亮暗切换时中心仍可辨认。
struct LabNearFocus: View {
    let diameter: CGFloat

    var body: some View {
        let core: CGFloat = diameter >= 8 ? 4 : 2.5
        ZStack {
            if diameter >= 4 {
                Circle().fill(LabPalette.stimulusBlack).frame(width: diameter, height: diameter)
            }
            Circle().fill(LabPalette.accent.opacity(0.85)).frame(width: core, height: core)
        }
    }
}

struct LabCoverFocus: View {
    let diameter: CGFloat

    var body: some View {
        ZStack {
            Circle().fill(LabPalette.accent.opacity(0.78))
            Circle().fill(LabPalette.stimulusBlack).scaleEffect(0.62)
            Circle().fill(LabPalette.accent).scaleEffect(0.26)
        }
        .frame(width: diameter, height: diameter)
    }
}
