import SwiftUI

/// 测试舞台：纯色卡片（不描边、不投影，2026-11 改版），视标内部继续保留白色背景。与安卓 TestStageCard 一致。
struct TestStagePanel: ViewModifier {
    var expanded = false
    @ViewBuilder func body(content: Content) -> some View {
        content.padding(expanded ? EyeSpacing.xs : EyeSpacing.cardPadding).frame(maxWidth: .infinity)
            .eyeGlass()
    }
}

/// 使用共用核心给出的目标与容差，仅呈现距离状态，不改变采样门控。
/// 刚换目标距离、还在移过去的路上时（共用核心给出 distanceMoveToCm），提示「请移动到 xx 厘米处」而不是太近 / 太远。
struct TestDistanceBanner: View {
    @ObservedObject var runtime: EyeRuntime
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let target = Int(runtime.number("targetDistanceCm"))
        let minimum = runtime.bool("minimumOnly")
        let position = runtime.number("distancePosition")
        let oneEye = !runtime.bool("guidePending") && ["NEAR_VISION", "PUSH_UP", "COVER"].contains(runtime.string("phase"))
        let known = position >= 0 && runtime.number("distanceCm") > 0 && (runtime.bool("faceDetected") || oneEye)
        let close = known && position < 0.375
        let far = known && !minimum && position > 0.625
        let ready = known && runtime.bool("distanceInRange") && !runtime.alignmentBlocked
        let cue = !known ? "请正对" : close ? "拿远一点" : far ? "拿近一点" : ready ? "已就位" : "请保持"
        let foreground = close ? EyeStyle.testTooClose : far ? EyeStyle.testTooFarText : ready ? EyeStyle.testReady : EyeStyle.secondary
        let background = close ? EyeStyle.dangerSoft : far ? EyeStyle.warningSoft : ready ? EyeStyle.testReadySoft : EyeStyle.surfaceVariant
        VStack(spacing: 0) {
            HStack {
                Text(minimum ? "起点 ≥ \(target) cm" : "目标 \(target) cm")
                Spacer()
                Text(known ? runtime.string("distanceLabel") : "测距中").monospacedDigit()
                Spacer()
                Text(cue).foregroundStyle(foreground)
            }.font(EyeStyle.bodySecondary).lineLimit(1).minimumScaleFactor(0.75)
            GeometryReader { geo in
                let span = max(0, geo.size.width - 14)
                let x = 7 + span * (minimum ? 0.375 : 0.5)
                ZStack(alignment: .leading) {
                    Capsule().fill(EyeStyle.secondary.opacity(0.24)).frame(height: 7)
                    Capsule().fill(EyeStyle.Game.Sprout.badgeStable)
                        .frame(width: span * (minimum ? 0.625 : 0.25) + 9, height: 10)
                        .offset(x: 2.5 + span * 0.375)
                    Rectangle().fill(EyeStyle.text).frame(width: 2, height: 9).offset(x: x - 1)
                    if known {
                        Circle().fill(EyeStyle.text).frame(width: 14, height: 14)
                            .overlay(Circle().strokeBorder(foreground, lineWidth: 2))
                            .offset(x: span * CGFloat(position))
                            .animation(reduceMotion ? nil : .linear(duration: 0.125), value: position)
                    }
                }.frame(height: 20)
            }.frame(height: 20).accessibilityHidden(true)
        }.padding(.horizontal, 12).padding(.vertical, 7)
            .background(background, in: RoundedRectangle(cornerRadius: EyeStyle.radiusLarge, style: .continuous))
            .accessibilityElement(children: .combine)
    }
}

/// 任务中的质量提醒：浅色胶囊淡入，消失时收起。
/// 注视类任务（校准、注视、遮盖、追踪）用的提示位：始终占住固定高度，提示出现或消失都不挤动下方画布。
/// 画布一移动，屏幕上的校准点和注视目标就跟着移动，受试者刚才看的位置与记录的位置不再一致。与安卓 TestNoticeSlot 一致。
struct TestNoticeSlot: View {
    let text: String
    var body: some View {
        ZStack {
            if !text.isEmpty {
                Text(text).font(.body).foregroundStyle(EyeStyle.readableText(EyeStyle.warning)).multilineTextAlignment(.center).lineLimit(2)
                    .padding(.horizontal, 16).padding(.vertical, 8).frame(maxWidth: .infinity)
                    .background(EyeStyle.warning.opacity(0.12), in: EyeStyle.chipShape)
                    .transition(.opacity)
            }
        }.frame(maxWidth: .infinity).frame(height: 64)
    }
}

/// [floating] 时浮在视标卡片上方：不透明底 + 轻阴影，只淡入淡出，不占布局。
struct TestNotice: View {
    let text: String
    var floating = false
    var body: some View {
        if !text.isEmpty {
            Text(text).font(.body).foregroundStyle(EyeStyle.readableText(EyeStyle.warning)).multilineTextAlignment(.center).lineLimit(floating ? 2 : nil)
                .padding(.horizontal, 16).padding(.vertical, 10).frame(maxWidth: .infinity)
                .background(EyeStyle.warning.opacity(0.12), in: EyeStyle.chipShape)
                .background(floating ? EyeStyle.panel : Color.clear, in: EyeStyle.chipShape)
                .shadow(color: floating ? .black.opacity(0.12) : .clear, radius: 4, y: 2)
                .transition(floating ? .opacity : .opacity.combined(with: .move(edge: .top)))
        }
    }
}

/// 圆环计时：浅色底环 + 主色进度弧，中间放读数。
struct TimerRing<Content: View>: View {
    let progress: Double
    @ViewBuilder let content: Content
    var body: some View {
        ZStack {
            Circle().stroke(EyeStyle.surfaceVariant, lineWidth: 8)
            Circle().trim(from: 0, to: min(1, max(0, progress)))
                .stroke(EyeStyle.primary, style: StrokeStyle(lineWidth: 8, lineCap: .round))
                .rotationEffect(.degrees(-90))
            content
        }
    }
}

/// 倒计时：每秒环走一圈，数字缩放淡入；系统减弱动态效果时保持静止。
struct CountdownRing: View {
    let seconds: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var sweep = 1.0
    var body: some View {
        TimerRing(progress: sweep) {
            Text("\(seconds)").font(.system(size: 64, weight: .semibold, design: .rounded)).monospacedDigit()
                .foregroundStyle(EyeStyle.readableText(EyeStyle.primary)).id(seconds)
                .transition(reduceMotion ? AnyTransition.identity : AnyTransition.scale(scale: 0.6).combined(with: .opacity))
        }.frame(width: 168, height: 168)
            .animation(reduceMotion ? nil : .spring(response: 0.3, dampingFraction: 0.7), value: seconds)
            .onAppear { restart() }
            .onChange(of: seconds) { _ in restart() }
    }
    private func restart() {
        var snap = Transaction(); snap.disablesAnimations = true
        withTransaction(snap) { sweep = 1 }
        guard !reduceMotion else { return }
        // 下一轮主循环再开始走环，避免与复位合并成同一次无动画更新。
        DispatchQueue.main.async { withAnimation(.linear(duration: 1)) { sweep = 0 } }
    }
}

/// 与安卓 OptotypeAnswerPad 同规格的圆键：直径 68、间距 8，按下缩到 90% 并换浅主色底，不可作答时变淡。
enum AnswerKey {
    static let size: CGFloat = 68
    static let gap: CGFloat = 8
}

/// 方向键：浅填充圆底、不描边，按下或手势命中换浅主色底（2026-11 改版）。
struct DirectionKeyStyle: ButtonStyle {
    var highlighted = false
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .frame(width: AnswerKey.size, height: AnswerKey.size)
            .background((configuration.isPressed || highlighted) && enabled ? EyeStyle.primarySoft : EyeStyle.surfaceVariant, in: Circle())
            .contentShape(Circle())
            .scaleEffect(configuration.isPressed && enabled ? 0.9 : 1)
            .opacity(enabled ? 1 : 0.35)
            .animation(EyeStyle.pressSpring, value: configuration.isPressed)
            .animation(.easeOut(duration: 0.16), value: highlighted)
            .animation(.easeOut(duration: 0.16), value: enabled)
    }
}

/// 绘制的箭头（基准朝右），不依赖系统符号字形，两端外观一致。
struct ArrowGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let w = rect.width, h = rect.height
        var path = Path()
        path.move(to: CGPoint(x: rect.minX + w * 0.12, y: rect.minY + h * 0.5)); path.addLine(to: CGPoint(x: rect.minX + w * 0.86, y: rect.minY + h * 0.5))
        path.move(to: CGPoint(x: rect.minX + w * 0.54, y: rect.minY + h * 0.18)); path.addLine(to: CGPoint(x: rect.minX + w * 0.86, y: rect.minY + h * 0.5))
        path.addLine(to: CGPoint(x: rect.minX + w * 0.54, y: rect.minY + h * 0.82))
        return path
    }
}

/// 中央「看不清」：与方向键同尺寸、不加底色的文字键，区分为次要动作。
struct SkipKeyStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(EyeStyle.body.weight(.semibold)).foregroundStyle(EyeStyle.secondary)
            .lineLimit(1).minimumScaleFactor(0.7)
            .frame(width: AnswerKey.size, height: AnswerKey.size)
            .background(configuration.isPressed && enabled ? EyeStyle.surfaceVariant : Color.clear, in: Circle())
            .contentShape(Circle())
            .scaleEffect(configuration.isPressed && enabled ? 0.9 : 1)
            .opacity(enabled ? 1 : 0.4)
            .animation(EyeStyle.pressSpring, value: configuration.isPressed)
            .animation(.easeOut(duration: 0.16), value: enabled)
    }
}

/// 测试顶栏：与安卓 TestSessionLayout 一致，左侧主色返回箭头、居中标题、右侧实心齿轮，不用系统导航栏的玻璃胶囊。
struct TestTopBar: View {
    let title: String
    let onBack: () -> Void
    let onSettings: () -> Void
    var onHelp: (() -> Void)? = nil
    var body: some View {
        ZStack {
            Text(title).font(EyeStyle.subtitle).foregroundStyle(EyeStyle.text).lineLimit(1)
            HStack {
                Button(action: onBack) {
                    Image(systemName: "chevron.left").font(.system(size: 19, weight: .semibold))
                        .frame(width: 48, height: 48).contentShape(Rectangle())
                }.accessibilityLabel("返回")
                Spacer()
                if let onHelp {
                    Button(action: onHelp) {
                        Image(systemName: "questionmark.circle").font(EyeStyle.subtitle)
                            .frame(width: 48, height: 48).contentShape(Rectangle())
                    }.accessibilityLabel("当前环节演示与说明")
                }
                Button(action: onSettings) {
                    Image(systemName: "gearshape.fill").font(.system(size: 22))
                        .frame(width: 48, height: 48).contentShape(Rectangle())
                }.accessibilityLabel("系统设置")
            }.buttonStyle(TopBarIconStyle())
        }.frame(height: 52)
    }
}

private struct TopBarIconStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.foregroundStyle(EyeStyle.primary)
            .opacity(configuration.isPressed ? 0.55 : 1)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

/// 测试开始后顶部的整体进度与剩余时间：细条加一行小字。
struct TestProgressBar: View {
    let fraction: Double
    let text: String
    var body: some View {
        HStack(spacing: 10) {
            GeometryReader { geometry in
                ZStack(alignment: .leading) {
                    EyeStyle.chipShape.fill(EyeStyle.surfaceVariant)
                    EyeStyle.chipShape.fill(EyeStyle.primary).frame(width: geometry.size.width * min(1, max(0, fraction)))
                }
            }.frame(height: 4)
            Text(text).font(.footnote).foregroundStyle(EyeStyle.secondary).monospacedDigit()
        }.animation(.easeInOut(duration: 0.7), value: fraction)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("测试进度").accessibilityValue("\(Int(fraction * 100))%，\(text)")
    }
}

/// 进行中任务能放下时，舞台中可伸展的元素（刺激区、注视画布）吸收剩余高度。
private struct StageFillKey: EnvironmentKey { static let defaultValue = false }
extension EnvironmentValues {
    var stageFill: Bool {
        get { self[StageFillKey.self] }
        set { self[StageFillKey.self] = newValue }
    }
}

private struct StageHeight: ViewModifier {
    let base: CGFloat
    @Environment(\.stageFill) private var fill
    @ViewBuilder func body(content: Content) -> some View {
        if fill { content.frame(minHeight: base, maxHeight: .infinity) } else { content.frame(height: base) }
    }
}

extension View {
    /// 基础高度；可伸展时最小为该高度、其余吸收剩余空间。每屏只应有一个伸展元素。
    func stageHeight(_ base: CGFloat) -> some View { modifier(StageHeight(base: base)) }
}
