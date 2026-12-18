import SwiftUI

/// 教学和采集使用独立的时钟。预演没有相机、计时器或光码上报入口。
struct AlignmentGuide: View {
    let phase: String
    let title: String
    let cue: String
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var start = Date()
    @State private var showCover = false
    private var far: Bool { phase == "FAR_FIXATION" }

    var body: some View {
        VStack(spacing: 12) {
            if phase == "COVER" && showCover {
                TestGuideView(motion: .coverSelf, title: title, cue: cue)
            } else {
                Text(title).font(EyeStyle.title)
                TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: reduceMotion)) { frame in
                    let elapsed = max(0, frame.date.timeIntervalSince(start))
                    let t = reduceMotion ? 0.72 : (elapsed / 4).truncatingRemainder(dividingBy: 1)
                    if far {
                        DistanceSightLine(phase: CGFloat(t), ink: EyeStyle.reflectionTarget,
                            accent: EyeStyle.primary, leaf: EyeStyle.success.opacity(0.58))
                            .padding(.bottom, 28)
                            .overlay(alignment: .bottom) {
                                Text("越过手机上沿，看 6 米外").font(EyeStyle.body)
                                    .foregroundStyle(EyeStyle.reflectionTarget).padding(.bottom, 8)
                            }
                    } else {
                        lights(t)
                    }
                }
                .frame(height: far ? 210 : (phase == "COVER" ? 248 : 288))
                .background(EyeStyle.reflectionBackground, in: RoundedRectangle(cornerRadius: EyeStyle.radiusLarge))
                Text(cue).font(EyeStyle.body).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            }
            if phase == "COVER" {
                Button(showCover ? "返回双灯示范" : "查看遮盖动作") { showCover.toggle() }
                    .buttonStyle(EyeButtonStyle(role: .secondary))
            }
        }.frame(maxWidth: .infinity)
    }

    private func lights(_ t: Double) -> some View {
        GeometryReader { geo in
            let diameter = min(phase == "COVER" ? CGFloat(82) : 102, geo.size.width * 0.42)
            let gap: CGFloat = phase == "COVER" ? 71 : 81
            let upper = Int(t * 8) % 2 == 0
            let ring = CGFloat(48 + 4 * sin(t * 4 * .pi))
            ZStack {
                ForEach(0..<2, id: \.self) { lamp in
                    Circle().fill(EyeStyle.reflectionTarget.opacity(reduceMotion || upper == (lamp == 0) ? 0.72 : 0))
                        .frame(width: diameter, height: diameter)
                        .overlay(Circle().stroke(EyeStyle.primary.opacity(0.45), lineWidth: 1).padding(-3))
                        .offset(y: lamp == 0 ? -gap : gap)
                }
                Circle().stroke(EyeStyle.primary, lineWidth: 2).frame(width: ring, height: ring)
                StarlightFireflyReticleView(progress: t, wingPhase: reduceMotion ? 0 : CGFloat(t * 8))
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .overlay(alignment: .trailing) {
                Text("全程盯住这里看").font(EyeStyle.body).foregroundStyle(EyeStyle.reflectionTarget)
                    .multilineTextAlignment(.center).lineLimit(1).minimumScaleFactor(0.78)
                    .padding(.leading, 32).padding(.trailing, 4)
                    .frame(width: geo.size.width / 2)
            }
        }
    }
}

/// 腹灯保持在两灯的几何中点。用细翼轮廓和短弧代替大面积光晕。
struct StarlightFireflyReticleView: View {
    let progress: Double
    let wingPhase: CGFloat
    var body: some View {
        let gold = EyeStyle.Game.Firefly.glowMid
        let wing = EyeStyle.Game.Firefly.wing
        let radius = CGFloat(17 - 2 * min(1, max(0, progress)))
        let flap = 14 * sin(Double(wingPhase) * 2 * .pi)
        Canvas { ctx, _ in
            ctx.translateBy(x: 18, y: 18)
            func disc(_ r: CGFloat, y: CGFloat = 0) -> Path {
                Path(ellipseIn: CGRect(x: -r, y: y - r, width: 2 * r, height: 2 * r))
            }
            ctx.fill(disc(18), with: .color(EyeStyle.reflectionBackground))
            for i in 0..<4 {
                var arc = Path()
                let angle = Double(i * 90 + 31)
                arc.addArc(center: .zero, radius: radius, startAngle: .degrees(angle), endAngle: .degrees(angle + 28), clockwise: false)
                ctx.stroke(arc, with: .color(gold.opacity(0.62)), style: StrokeStyle(lineWidth: 1.3, lineCap: .round))
            }
            for side in [CGFloat(-1), CGFloat(1)] {
                var rotated = ctx
                rotated.rotate(by: .degrees(-Double(side) * (30 + flap)))
                let edge = Path(ellipseIn: CGRect(x: side < 0 ? -13 : 3, y: -2.8, width: 10, height: 5.6))
                rotated.fill(edge, with: .color(wing.opacity(0.16)))
                rotated.stroke(edge, with: .color(wing.opacity(0.82)), lineWidth: 1.05)
                var antenna = Path()
                antenna.move(to: CGPoint(x: side, y: -7))
                antenna.addLine(to: CGPoint(x: side * 3.8, y: -11.5))
                ctx.stroke(antenna, with: .color(gold.opacity(0.8)), style: StrokeStyle(lineWidth: 1, lineCap: .round))
            }
            ctx.stroke(disc(2.6, y: -6.8), with: .color(gold.opacity(0.85)), lineWidth: 1)
            ctx.fill(disc(4.2), with: .color(gold))
            ctx.fill(disc(1.25), with: .color(EyeStyle.reflectionBackground))
        }.frame(width: 36, height: 36)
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
