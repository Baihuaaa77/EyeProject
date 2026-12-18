import EyeScreening
import SwiftUI

/// 预演只使用本地时钟，不参与编码、曝光或采集。
struct LabStagePreview: View {
    let stage: LabStage
    let scheme: LabCodingScheme
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var start = Date()

    private var cover: Bool { stage == .coverTest }
    private var dark: Bool { stage == .nearFixation && scheme == .dark }

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: reduced || dark)) { context in
            let t = reduced ? CGFloat(0.72) : CGFloat(context.date.timeIntervalSince(start) / 4)
                .truncatingRemainder(dividingBy: 1)
            GeometryReader { geo in
                ZStack {
                    LabPalette.stimulusBlack
                    if stage == .farFixation {
                        DistanceSightLine(phase: t, ink: LabPalette.stimulusWhite,
                                          accent: LabPalette.accent, leaf: LabPalette.verified.opacity(0.55))
                            .padding(.bottom, 22)
                        caption("越过手机上沿，看 6 米外")
                    } else if stage == .pursuit {
                        Circle().fill(LabPalette.rightEye).frame(width: 16, height: 16)
                            .overlay(Circle().fill(LabPalette.stimulusWhite).frame(width: 5, height: 5))
                            .offset(x: geo.size.width * 0.35 * sin(t * 2 * .pi))
                        caption("只用眼睛跟随橙点")
                    } else if dark {
                        Text("全黑对照，保持正视").font(LabFont.body).foregroundColor(LabPalette.inkPrimary)
                    } else {
                        lamps(t, width: geo.size.width)
                    }
                }
            }
        }
        .frame(height: cover ? 210 : 174)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    private func caption(_ text: String) -> some View {
        Text(text).font(LabFont.body).foregroundColor(LabPalette.inkPrimary)
            .padding(.bottom, 4).frame(maxHeight: .infinity, alignment: .bottom)
    }

    private func lamps(_ t: CGFloat, width: CGFloat) -> some View {
        let upper = Int(t * 8) % 2 == 0
        let d: CGFloat = cover ? 70 : 100
        let ring = 38 + 4 * sin(t * 4 * .pi)
        return ZStack {
            if cover || upper || reduced || scheme == .steady {
                Circle().fill(LabPalette.stimulusWhite.opacity(0.72)).frame(width: d, height: d)
                    .offset(y: cover ? (upper ? -61 : 61) : 0)
            }
            if cover && reduced {
                Circle().fill(LabPalette.stimulusWhite.opacity(0.72)).frame(width: d, height: d)
                    .offset(y: -61)
            }
            if cover {
                LabCoverFocus(diameter: 18)
            } else {
                Circle().fill(LabPalette.stimulusBlack).frame(width: 26, height: 26)
                LabNearFocus(diameter: 18)
            }
            Circle().stroke(LabPalette.stimulusBlack, lineWidth: 4).frame(width: ring, height: ring)
            Circle().stroke(LabPalette.accent, lineWidth: 2).frame(width: ring, height: ring)
            Text("全程盯住这里看").font(LabFont.body).foregroundColor(LabPalette.inkPrimary)
                .multilineTextAlignment(.center)
                .padding(.leading, cover ? 25 : 54)
                .frame(width: width / 2)
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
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

/// 从侧面看放置位置，手机不动，视线越过机顶到达远处的树。
private struct DistanceSightLine: View {
    let phase: CGFloat
    let ink: Color
    let accent: Color
    let leaf: Color

    var body: some View {
        Canvas { ctx, size in
            let u = min(size.width / 300, size.height / 154)
            ctx.translateBy(x: (size.width - 300 * u) / 2, y: (size.height - 154 * u) / 2)
            ctx.scaleBy(x: u, y: u)
            func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }
            func disc(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> Path {
                Path(ellipseIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r))
            }
            func line(_ a: CGPoint, _ b: CGPoint, _ color: Color, _ width: CGFloat) {
                var path = Path()
                path.move(to: a)
                path.addLine(to: b)
                ctx.stroke(path, with: .color(color), style: StrokeStyle(lineWidth: width, lineCap: .round))
            }
            // 与 Android 共用同一套侧脸轮廓坐标，眼睛始终对准水平视线。
            var face = Path()
            face.move(to: point(5, 118))
            face.addCurve(to: point(25, 96), control1: point(7, 107), control2: point(24, 105))
            face.addCurve(to: point(24, 78), control1: point(26, 91), control2: point(26, 83))
            face.addCurve(to: point(10, 46), control1: point(21, 71), control2: point(10, 63))
            face.addCurve(to: point(39, 17), control1: point(10, 28), control2: point(22, 17))
            face.addCurve(to: point(66, 43), control1: point(55, 17), control2: point(66, 27))
            face.addCurve(to: point(65, 51), control1: point(66, 46), control2: point(64, 48))
            face.addCurve(to: point(72, 61), control1: point(66, 55), control2: point(72, 59))
            face.addCurve(to: point(67, 65), control1: point(72, 64), control2: point(68, 64))
            face.addCurve(to: point(67, 71), control1: point(66, 67), control2: point(69, 69))
            face.addCurve(to: point(66, 78), control1: point(69, 74), control2: point(66, 75))
            face.addCurve(to: point(53, 86), control1: point(67, 88), control2: point(59, 87))
            face.addCurve(to: point(53, 100), control1: point(50, 90), control2: point(51, 97))
            face.addCurve(to: point(72, 118), control1: point(57, 106), control2: point(69, 107))
            var hair = Path()
            hair.move(to: point(65, 39))
            hair.addCurve(to: point(47, 34), control1: point(59, 41), control2: point(52, 38))
            hair.addCurve(to: point(37, 51), control1: point(46, 41), control2: point(42, 48))
            hair.addCurve(to: point(28, 55), control1: point(34, 45), control2: point(26, 48))
            hair.addCurve(to: point(36, 61), control1: point(29, 59), control2: point(32, 63))
            hair.addCurve(to: point(24, 78), control1: point(33, 67), control2: point(30, 73))
            hair.addCurve(to: point(10, 46), control1: point(21, 71), control2: point(10, 63))
            hair.addCurve(to: point(39, 17), control1: point(10, 28), control2: point(22, 17))
            hair.addCurve(to: point(65, 39), control1: point(54, 17), control2: point(64, 26))
            var details = Path()
            details.move(to: point(32, 54))
            details.addCurve(to: point(35, 56), control1: point(33, 52), control2: point(35, 54))
            details.move(to: point(51, 44))
            details.addCurve(to: point(60, 44), control1: point(54, 42), control2: point(58, 42))
            details.move(to: point(60, 71))
            details.addCurve(to: point(67, 71), control1: point(62, 72), control2: point(65, 72))
            details.move(to: point(44, 83))
            details.addCurve(to: point(53, 86), control1: point(47, 85), control2: point(50, 86))
            details.move(to: point(21, 101))
            details.addCurve(to: point(56, 103), control1: point(26, 113), control2: point(49, 114))
            ctx.fill(face, with: .color(ink.opacity(0.12)))
            ctx.fill(hair, with: .color(ink.opacity(0.22)))
            ctx.stroke(face, with: .color(ink), style: StrokeStyle(lineWidth: 2.2, lineCap: .round))
            ctx.stroke(details, with: .color(ink.opacity(0.85)), style: StrokeStyle(lineWidth: 1.7, lineCap: .round))
            ctx.fill(disc(56,51,4.3), with: .color(ink))
            ctx.fill(disc(57.5,51,2.3), with: .color(accent))
            ctx.stroke(Path(roundedRect: CGRect(x: 106, y: 65, width: 28, height: 72), cornerRadius: 5),
                       with: .color(ink), lineWidth: 2)
            line(point(117,70), point(123,70), accent, 3)
            line(point(114,132), point(126,132), ink, 1.5)
            line(point(228,111), point(290,111), ink.opacity(0.45), 2)
            line(point(261,67), point(261,108), ink, 6)
            ctx.fill(disc(247,63,22), with: .color(leaf))
            ctx.fill(disc(272,63,21), with: .color(leaf))
            ctx.fill(disc(261,41,23), with: .color(leaf))
            let reach = min(1, phase * 1.8)
            let x = 77 + 184 * reach
            for i in 0..<15 {
                let a = CGFloat(77 + 12 * i)
                line(point(a,51), point(a + 6,51), accent.opacity(a <= x ? 1 : 0.24), 2.5)
            }
            ctx.fill(disc(x,51,4), with: .color(accent))
            if reach >= 1 {
                ctx.stroke(disc(261,51,9 + (phase - 0.56) * 14), with: .color(accent), lineWidth: 2)
            }
        }
    }
}
