import SwiftUI
import EyeScreening

/// 只取正式协议的动作顺序。教学循环均分时长，便于看清每一步。
private let coverDemoActions = ScreeningInstructions.shared.coverActions

/// 测试前的方法演示：爱科数字人图片分镜与操作简图，和安卓保持一致。
/// 只出现在准备阶段，不参与正式刺激呈现或计时；系统减弱动态效果时停在关键帧。
enum GuideMotion { case posture, acuity, fva, blink, open, near, move, curve, flip, fixate, far, cover, coverSelf, follow, rest, lighting
    static func forHelp(_ motion: String) -> GuideMotion {
        switch motion {
        case "ACUITY": .acuity
        case "FVA": .fva
        case "BLINK": .blink
        case "OPEN": .open
        case "REST": .rest
        case "LIGHTING": .lighting
        case "NEAR": .near
        case "MOVE": .move
        case "CURVE": .curve
        case "SWITCH": .flip
        case "FIXATE": .fixate
        case "FAR": .far
        case "COVER_SELF": .coverSelf
        case "FOLLOW": .follow
        default: .posture
        }
    }
    /// 与安卓 guideMotion(step) 相同的映射。
    static func forStep(_ step: String, selfCover: Bool = false) -> GuideMotion {
        switch step {
        case "NEAR_VISION": .near
        case "PUSH_UP": .move
        case "DISTANCE_CURVE": .curve
        case "FLIPPER": .flip
        case "FIXATION": .fixate
        case "FAR_FIXATION": .far
        case "COVER": .coverSelf
        case "PURSUIT": .follow
        default: .posture
        }
    }
}

struct TestGuideView: View {
    let motion: GuideMotion
    let title: String
    let cue: String
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var start = Date()

    var body: some View {
        let scene = GuideScene.scene(motion)
        VStack(spacing: EyeSpacing.md) {
            Text(title).font(EyeStyle.title).frame(maxWidth: .infinity, alignment: .leading)
            TimelineView(.animation(paused: reduceMotion)) { timeline in
                let elapsed = timeline.date.timeIntervalSince(start)
                let phase = reduceMotion ? scene.keyframe : (elapsed / scene.cycle).truncatingRemainder(dividingBy: 1)
                GuideStage(scene: scene, phase: phase)
            }
            .accessibilityHidden(true)
            .onChange(of: motion) { _ in start = Date() }
            Text(cue).font(EyeStyle.body).multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }.frame(maxWidth: .infinity)
    }
}

/// 教学动画周期与减弱动态效果时的静帧，不参与正式计时。
struct GuideScene {
    let motion: GuideMotion
    let cycle: Double
    let keyframe: Double

    static func scene(_ motion: GuideMotion) -> GuideScene {
        switch motion {
        case .lighting: GuideScene(motion: motion, cycle: 5.0, keyframe: 0.5)
        case .rest: GuideScene(motion: motion, cycle: 4.0, keyframe: 0.5)
        case .posture: GuideScene(motion: motion, cycle: 5.2, keyframe: 0.7)
        case .blink: GuideScene(motion: motion, cycle: 4.2, keyframe: 0.6)
        case .open: GuideScene(motion: motion, cycle: 4.8, keyframe: 0.5)
        case .near: GuideScene(motion: motion, cycle: 5.6, keyframe: 0.35)
        case .move: GuideScene(motion: motion, cycle: 7.6, keyframe: 0.66)
        case .flip: GuideScene(motion: motion, cycle: 6.4, keyframe: 0.45)
        case .fixate: GuideScene(motion: motion, cycle: 4.0, keyframe: 0.5)
        case .far: GuideScene(motion: motion, cycle: 5.2, keyframe: 0.5)
        case .coverSelf, .cover: GuideScene(motion: motion, cycle: 12.0, keyframe: 0.12)
        case .follow: GuideScene(motion: motion, cycle: 7.2, keyframe: 0.2)
        case .acuity: GuideScene(motion: motion, cycle: 6.0, keyframe: 0.12)
        case .fva: GuideScene(motion: motion, cycle: 7.0, keyframe: 0.3)
        case .curve: GuideScene(motion: motion, cycle: 6.6, keyframe: 0.2)
        }
    }
}

enum GuidePose: String {
    case open, blink, left, right
    case lightingOpen = "lighting_open", lightingLeft = "lighting_left", lightingRight = "lighting_right"
    case sideFar = "side_far", sideNear = "side_near"
    var image: String { "eyecho_guide_" + rawValue }
    var label: String {
        switch self {
        case .open: "双眼注视"
        case .blink: "自然眨眼"
        case .left: "遮左眼"
        case .right: "遮右眼"
        case .lightingOpen: "双眼注视 · 屏幕映光"
        case .lightingLeft: "本人遮左眼 · 屏幕映光"
        case .lightingRight: "本人遮右眼 · 屏幕映光"
        case .sideFar: "遮左眼 · \(ScreeningInstructions.shared.pushReady)"
        case .sideNear: "保持遮眼 · 慢慢移近手机"
        }
    }
    /// 与安卓相同的十二秒教学循环；左右以被测者自身为准，图片不做镜像。
    static func at(_ motion: GuideMotion, _ phase: Double) -> GuidePose {
        let p = min(0.999999, max(0, phase))
        if motion == .rest { return .blink }
        if motion == .lighting { return .open }
        if motion == .cover || motion == .coverSelf {
            let action = coverDemoActions[Int(p * Double(coverDemoActions.count))]
            if action.covered == .right { return .right }
            if action.covered == .left { return .left }
            return .open
        }
        if motion == .near {
            if p < 0.06 || (p >= 0.62 && p <= 0.68) || p >= 0.94 { return .open }
            return p < 0.62 ? .left : .right
        }
        if motion == .move { return p >= 0.45 && p <= 0.8 ? .sideNear : .sideFar }
        let times: [Double]
        switch motion {
        case .blink: times = [0.2, 0.5, 0.8]
        case .fva: times = p < 0.68 ? [0.2, 0.45] : []
        case .open: times = [0.92]
        default: times = []
        }
        return times.contains(where: { abs(p - $0) < 0.025 }) ? .blink : .open
    }
}

/// 完整展示头顶、手势与胸前标识；图像等比适配，不使用圆形裁切。
private struct GuideStage: View {
    let scene: GuideScene
    let phase: Double
    var height: CGFloat = EyeStyle.guideStageHeight
    private var portraitOnly: Bool { [.cover, .coverSelf, .blink, .open, .rest, .lighting, .move].contains(scene.motion) }
    var body: some View {
        let pose = GuidePose.at(scene.motion, phase)
        VStack(spacing: 8) {
            GeometryReader { proxy in
                HStack(spacing: 8) {
                    EyechoGuideImage(name: pose.image)
                        .frame(width: portraitOnly ? proxy.size.width : (proxy.size.width - 8) * 2 / 3, height: proxy.size.height)
                        .clipShape(RoundedRectangle(cornerRadius: EyeStyle.radiusLarge))
                        .accessibilityLabel("爱科示范：" + pose.label)
                    if !portraitOnly {
                        VStack(spacing: 0) {
                            GuideDiagram(motion: scene.motion, phase: phase)
                            Text(guideDiagramLabel(scene.motion, phase)).font(EyeStyle.chip)
                                .foregroundStyle(EyeStyle.ink).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                        }.frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                }
            }
            if portraitOnly || scene.motion == .near {
                Text(scene.motion == .rest ? "闭眼休息" : pose.label).font(EyeStyle.chip).foregroundStyle(EyeStyle.ink)
            }
        }.padding(8).frame(height: height).frame(maxWidth: .infinity)
            .background(EyeStyle.guideBackground, in: RoundedRectangle(cornerRadius: EyeStyle.radiusLarge))
            .environment(\.colorScheme, .light)
    }
}

/// 服务页示范与测试引导共用分镜，系统减弱动态效果时停在关键帧。
struct GuideFrame: View {
    let motion: GuideMotion
    let phase: Double
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body: some View {
        let scene = GuideScene.scene(motion)
        GuideStage(scene: scene, phase: reduceMotion ? scene.keyframe : phase, height: 190)
    }
}

private func guideDiagramLabel(_ motion: GuideMotion, _ p: Double) -> String {
    switch motion {
    case .posture: "调整到提示距离"
    case .acuity: Int(p * 5) == 2 ? "超时后视标变大" : "\(ScreeningInstructions.shared.trialWindow)内选方向"
    case .fva: p < 0.68 ? "自然眨眼" : "确认后睁眼"
    case .near: "看 E · 点选方向"
    case .move: p < 0.68 ? "慢慢移近" : "持续模糊时确认"
    case .curve: p < 0.34 ? "67 cm" : p < 0.68 ? "50 cm" : "33 cm"
    case .flip: p < 0.3 || p >= 0.7 ? "远处停稳作答" : "近处停稳作答"
    case .fixate: "看准星 · 头不动"
    case .follow: "跟随圆点 · 头不动"
    case .far: ScreeningInstructions.shared.farTarget
    default: ""
    }
}

/// 手机、视标与注视点保留为矢量操作简图，正式测试沿用原来的刺激组件。
private struct GuideDiagram: View {
    let motion: GuideMotion
    let phase: Double
    var body: some View {
        Canvas { context, size in
            let p = min(1, max(0, phase))
            let unit = min(size.width / 100, size.height / 170)
            func at(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
                CGPoint(x: size.width / 2 + (x - 50) * unit, y: size.height / 2 + (y - 85) * unit)
            }
            let approach: Double
            switch motion {
            case .move: approach = p < 0.15 ? 0 : p < 0.68 ? (p - 0.15) / 0.53 : p < 0.8 ? 1 : (1 - p) / 0.2
            case .flip: approach = p < 0.15 || p > 0.7 ? 0 : p < 0.3 ? (p - 0.15) / 0.15 : p < 0.55 ? 1 : (0.7 - p) / 0.15
            case .curve: approach = p < 0.3 ? 0 : p < 0.38 ? (p - 0.3) / 0.08 * 0.6 : p < 0.64 ? 0.6 : p < 0.72 ? 0.6 + (p - 0.64) / 0.08 * 0.4 : 1
            default: approach = 0.5
            }
            let phoneHeight: CGFloat = motion == .far ? 76 : 106 + CGFloat(approach) * 36
            let (tl, screen) = Cartoon.phone(context, center: at(50, motion == .far ? 116 : 85), height: phoneHeight * unit)
            let target = CGPoint(x: tl.x + screen.width / 2, y: tl.y + screen.height * 0.3)
            switch motion {
            case .far:
                Cartoon.fixationTarget(context, center: at(50, 27), size: 22 * unit)
                context.stroke(Cartoon.segment(at(50, 46), at(50, 66)), with: .color(EyeStyle.primary), lineWidth: 2 * unit)
            case .posture:
                let r = screen.width * 0.28
                let c = CGPoint(x: target.x, y: tl.y + screen.height / 2)
                context.stroke(Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: r * 2, height: r * 2)),
                               with: .color(EyeStyle.success), lineWidth: 2 * unit)
            case .fixate, .follow:
                let relative: CGPoint
                if p < 0.36 {
                    relative = CGPoint(x: 0.32 * sin(p / 0.36 * 2 * Double.pi), y: 0)
                } else if p < 0.72 {
                    relative = CGPoint(x: 0, y: 0.32 * sin((p - 0.36) / 0.36 * 2 * Double.pi))
                } else {
                    let t = (p - 0.72) / 0.28
                    let wave = t < 0.5 ? t * 4 - 1 : 3 - t * 4
                    relative = CGPoint(x: 0.32 * wave, y: -0.32 * wave)
                }
                let dot = motion == .follow ? CGPoint(x: tl.x + screen.width * (0.5 + relative.x),
                    y: tl.y + screen.height * (0.5 + relative.y)) : target
                context.fill(Path(CGRect(origin: tl,size: screen)),with: .color(EyeStyle.reflectionBackground))
                context.fill(Path(ellipseIn: CGRect(x: dot.x-3.5*unit,y: dot.y-3.5*unit,width: 7*unit,height: 7*unit)),with: .color(EyeStyle.reflectionTarget))
            default:
                let step = min(4, max(0, Int(p * 5)))
                let direction = [0, 3, 2, 1, 0][step]
                let edge = screen.width * (motion == .acuity && step == 1 ? 0.26 : 0.36)
                Cartoon.tumblingE(context, color: EyeStyle.ink, center: target, edge: edge, direction: direction)
                let offsets = [CGPoint(x: 1, y: 0), CGPoint(x: 0, y: 1), CGPoint(x: -1, y: 0), CGPoint(x: 0, y: -1)]
                for (index, offset) in offsets.enumerated() {
                    let c = CGPoint(x: target.x + offset.x * screen.width * 0.32, y: tl.y + screen.height * 0.7 + offset.y * screen.width * 0.32)
                    let r = screen.width * 0.12
                    context.fill(Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: r * 2, height: r * 2)),
                                 with: .color(index == direction ? EyeStyle.primary : EyeStyle.borderSubtle))
                    let ink = index == direction ? Color.white : EyeStyle.ink
                    let length = screen.width * 0.055
                    let tip = CGPoint(x: c.x + offset.x * length, y: c.y + offset.y * length)
                    let normal = CGPoint(x: -offset.y * length, y: offset.x * length)
                    context.stroke(Cartoon.segment(CGPoint(x: c.x - offset.x * length, y: c.y - offset.y * length), tip), with: .color(ink), lineWidth: unit)
                    context.stroke(Cartoon.segment(tip, CGPoint(x: c.x + normal.x, y: c.y + normal.y)), with: .color(ink), lineWidth: unit)
                    context.stroke(Cartoon.segment(tip, CGPoint(x: c.x - normal.x, y: c.y - normal.y)), with: .color(ink), lineWidth: unit)
                }
            }
        }.accessibilityLabel("操作示意")
    }
}
