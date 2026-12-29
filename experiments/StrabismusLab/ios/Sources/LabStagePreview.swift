import EyeScreening
import SwiftUI
import UIKit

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

    private var diameter: CGFloat { CGFloat(min(220, max(28, config.stimulusDiameterMm * 6.05))) }
    private var gap: CGFloat { 40 * 6.05 }
    private var cover: Bool { stage == .coverTest }
    private var near: Bool { stage == .nearFixation }
    private var dark: Bool { !cover && config.codingScheme == .dark }

    var body: some View {
        if near, let dual = fixedDual {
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

}

/// 仅绑定一次屏幕时钟，避免相机状态触发整个 SwiftUI 舞台重绘。回调不等于出光测量。
struct LabScreenCanvas: UIViewRepresentable {
    let tick: @MainActor () -> Int32

    func makeUIView(context: Context) -> LabScreenView {
        let view = LabScreenView(frame: .zero)
        view.tick = tick
        return view
    }

    func updateUIView(_ view: LabScreenView, context: Context) { view.tick = tick }

    static func dismantleUIView(_ view: LabScreenView, coordinator: ()) {
        view.stop()
        view.tick = nil
    }
}

final class LabScreenView: UIView {
    var tick: (@MainActor () -> Int32)?
    private var link: CADisplayLink?
    private var displayedMask: Int32 = -1
    private let panels = (0..<(LabScreenTiles.rows * LabScreenTiles.columns)).map { _ in CALayer() }
    private let gray = UIColor(LabPalette.stimulusMidGray).cgColor
    private let on = UIColor(LabPalette.stimulusWhite).cgColor
    private let off = UIColor(LabPalette.stimulusBlack).cgColor

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        isOpaque = true
        layer.backgroundColor = gray
        panels.forEach { layer.addSublayer($0) }
        show(0)
    }

    required init?(coder: NSCoder) { return nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        let scale = window?.screen.scale ?? contentScaleFactor
        let width = bounds.width * scale / CGFloat(LabScreenTiles.columns)
        let height = bounds.height * scale / CGFloat(LabScreenTiles.rows)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for (index, panel) in panels.enumerated() {
            let col = CGFloat(index % LabScreenTiles.columns)
            let row = CGFloat(index / LabScreenTiles.columns)
            let x = (col * width).rounded(), y = (row * height).rounded()
            panel.frame = CGRect(x: x / scale, y: y / scale,
                width: (((col + 1) * width).rounded() - x) / scale,
                height: (((row + 1) * height).rounded() - y) / scale)
        }
        CATransaction.commit()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        stop()
        guard window != nil else { return }
        let clock = CADisplayLink(target: self, selector: #selector(refresh))
        clock.preferredFramesPerSecond = 60
        clock.add(to: .main, forMode: .common)
        link = clock
    }

    func stop() {
        link?.invalidate()
        link = nil
        show(0)
    }

    @objc private func refresh() {
        guard window != nil, !bounds.isEmpty, UIApplication.shared.applicationState == .active else {
            show(0)
            return
        }
        show(tick?() ?? 0)
    }

    private func show(_ next: Int32) {
        guard displayedMask != next else { return }
        displayedMask = next
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for (index, panel) in panels.enumerated() {
            let bright = LabScreenTiles.isOn(next, row: index / LabScreenTiles.columns, column: index % LabScreenTiles.columns)
            panel.backgroundColor = next == 0 ? gray : (bright ? on : off)
        }
        CATransaction.commit()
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
