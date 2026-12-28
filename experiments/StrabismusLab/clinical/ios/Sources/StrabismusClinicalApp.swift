import EyeScreening
import SwiftUI
import UIKit

@main
struct StrabismusClinicalApp: App {
    @Environment(\.scenePhase) private var phase
    @StateObject private var store = ClinicalStore()

    var body: some Scene {
        WindowGroup {
            ZStack {
                LabPalette.canvas.ignoresSafeArea()
                switch store.page {
                case .desk: ClinicalDesk(store: store)
                case .guide, .collecting: ClinicalCameraPage(store: store)
                case .saving:
                    ProgressView("正在保存").tint(LabPalette.accent).font(.title2)
                }
            }
            .foregroundStyle(LabPalette.inkPrimary)
            .preferredColorScheme(.dark)
            .onChange(of: phase) { state in if state != .active { store.resign() } }
        }
    }
}

private struct ActionButton: View {
    let label: String
    let enabled: Bool
    let tap: () -> Void

    var body: some View {
        Button(action: tap) {
            Text(label)
                .font(.title2.bold())
                .lineLimit(1)
                .minimumScaleFactor(0.75)
                .frame(maxWidth: .infinity, minHeight: 64)
                .foregroundStyle(enabled ? LabPalette.onAccent : LabPalette.inkSecondary)
                .background(enabled ? LabPalette.accent : LabPalette.surfaceElevated,
                            in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
    }
}

private struct ClinicalDesk: View {
    @ObservedObject var store: ClinicalStore
    @State private var export = false
    @State private var advance = false
    @Environment(\.openURL) private var openURL
    private var item: Visit { store.visit }
    private var done: Bool { item.completed == 2 }
    private var saved: Bool { item.completed > 0 }

    var body: some View {
        VStack(spacing: 12) {
            HStack {
                Text("眼位采集").font(.title2.bold())
                Spacer()
                if item.archived > 0 {
                    Button("导出数据") { export = true }
                        .frame(minHeight: 48)
                        .foregroundStyle(LabPalette.accent)
                }
            }
            GeometryReader { geo in
                ScrollView(showsIndicators: false) {
                    VStack(spacing: 20) {
                        let tint = saved ? LabPalette.verified : LabPalette.accent
                        if item.attempted || item.glasses == nil {
                            Image(systemName: saved ? "checkmark" : "eye")
                                .font(.largeTitle.weight(.medium))
                                .foregroundStyle(tint)
                                .frame(width: 92, height: 92)
                                .background(tint.opacity(0.08), in: Circle())
                                .overlay(Circle().stroke(tint.opacity(0.35), lineWidth: 1).padding(7))
                                .accessibilityHidden(true)
                        }
                        VStack(spacing: 8) {
                            if saved {
                                Text(done ? "两条已保存" : "第一条已保存")
                                    .font(.title.bold())
                            } else {
                                Text("研究编号").font(.headline).foregroundStyle(LabPalette.inkSecondary)
                            }
                            Text(item.subject)
                                .font(saved ? .title3.monospaced().bold() : .title.monospaced().bold())
                                .foregroundStyle(saved ? LabPalette.inkSecondary : LabPalette.inkPrimary)
                                .lineLimit(1).minimumScaleFactor(0.65)
                        }
                        if item.attempted {
                            Text((item.glasses == true ? "戴镜" : "裸眼") + "    ·    \(item.completed) / 2 条")
                                .font(.title3.weight(.medium))
                            if item.completed == 1 && store.message.isEmpty {
                                Text("请重新坐好，保持原佩戴状态")
                                    .multilineTextAlignment(.center)
                                    .foregroundStyle(LabPalette.inkSecondary)
                            }
                        } else {
                            HStack(spacing: 12) {
                                choice(false)
                                choice(true)
                            }
                            if item.glasses != nil, let entry = item.spct {
                                SpctForm(entry: entry, update: store.register).disabled(store.busy)
                            } else {
                                Text("33 cm   ·   2 条   ·   每条 8 秒")
                                    .foregroundStyle(LabPalette.inkSecondary)
                                    .font(.headline)
                                    .minimumScaleFactor(0.8)
                            }
                        }
                        if !store.message.isEmpty {
                            Text(store.message).multilineTextAlignment(.center).foregroundStyle(LabPalette.caution)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: geo.size.height)
                }.scrollDismissesKeyboard(.interactively)
            }
            if item.attempted && !done {
                Button("结束本例") { advance = true }
                    .frame(minHeight: 44).foregroundStyle(LabPalette.inkSecondary)
            }
            let skip = !item.attempted && item.glasses != nil && item.spct?.skipped == true
            ActionButton(label: done ? "下一位" : saved ? "准备第二条" : skip ? "跳过登记，准备第一条" : "准备第一条",
                         enabled: !store.busy && item.spct?.ready != false && item.glasses != nil && item.subject != "—") {
                if done { store.advance() } else { store.prepare() }
            }
        }
        .padding(.horizontal, 24).padding(.vertical, 14)
        .sheet(isPresented: $export) { ClinicalExport() }
        .alert("还没有完成两条", isPresented: $advance) {
            Button("继续本例", role: .cancel) {}
            Button("保留记录并结束", role: .destructive) { store.advance() }
        } message: {
            Text("已有记录会保留。下一位将使用新编号。")
        }
        .alert("请允许使用相机", isPresented: $store.needPermission) {
            Button("取消", role: .cancel) {}
            Button("打开设置") {
                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
            }
        } message: { Text("需要前置相机测距和采集。") }
    }

    private func choice(_ glasses: Bool) -> some View {
        let selected = item.glasses == glasses
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        return Button { store.select(glasses) } label: {
            HStack(spacing: 8) {
                Image(systemName: glasses ? "eyeglasses" : "eye")
                Text(glasses ? "戴镜" : "裸眼").lineLimit(1)
            }
            .font(.title3.bold()).minimumScaleFactor(0.7)
            .frame(maxWidth: .infinity, minHeight: 72)
            .foregroundStyle(selected ? LabPalette.accent : LabPalette.inkPrimary)
            .background(selected ? LabPalette.accentSoft : LabPalette.surface, in: shape)
            .overlay(shape.stroke(selected ? LabPalette.accent : LabPalette.hairlineStrong, lineWidth: selected ? 2 : 1))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }
}

/// 仅响应医生主动导出。保留本地原件，也可用 USB 增量复制 Documents。
private struct ClinicalExport: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        UIDocumentPickerViewController(forExporting: [ClinicalFiles.root], asCopy: true)
    }
    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}
}

private struct ClinicalCameraPage: View {
    @ObservedObject var store: ClinicalStore
    private var aligning: Bool { store.page == .guide }
    @Environment(\.dynamicTypeSize) private var typeSize: DynamicTypeSize

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .top) {
                LabPalette.stimulusBlack.ignoresSafeArea()
                if let config = store.config {
                    // 直接复用 1.6 的单灯组件。靶点不随下方提示的内容、字号或倒计时移动。
                    LabCaptureTarget(stage: .nearFixation, config: config, intensity: store.lit ? 1 : 0,
                                     lowerLamp: false, fixedDual: false)
                        .frame(maxWidth: .infinity, alignment: .top)
                }
                if aligning {
                    HStack {
                        Button("返回") { store.stop("USER_STOP") }.frame(minWidth: 48, minHeight: 48)
                        Spacer()
                        Text("第 \(store.visit.completed + 1) / 2 条")
                    }
                    .font(.headline).foregroundStyle(LabPalette.inkSecondary)
                    .padding(.horizontal, 22).padding(.top, 10)
                    let compact = geo.size.height < 640 || typeSize >= .xxLarge
                    if compact {
                        Text(store.guide?.reading ?? "— cm")
                            .font(.title2.monospacedDigit().bold())
                            .lineLimit(1).minimumScaleFactor(0.65)
                            .frame(height: 54).padding(.top, 62)
                    }
                    VStack(spacing: compact ? 6 : 12) {
                        ScrollView(showsIndicators: false) {
                            DistanceBar(guide: store.guide, compact: compact)
                        }
                        ActionButton(label: "现在开始", enabled: store.guide?.ready == true && !store.busy,
                                     tap: store.start)
                    }
                    .padding(.horizontal, 24)
                    .padding(.top, compact ? 330 : 348)
                    .padding(.bottom, compact ? 6 : 18)
                } else if store.count > 0 {
                    Path { p in
                        let x = geo.size.width / 2, y = 9 + (32.0 + 40.0) * 6.05 / 2 + 20
                        p.move(to: CGPoint(x: x, y: y + 50))
                        p.addLine(to: CGPoint(x: x, y: y))
                        p.move(to: CGPoint(x: x - 9, y: y + 9))
                        p.addLine(to: CGPoint(x: x, y: y))
                        p.addLine(to: CGPoint(x: x + 9, y: y + 9))
                    }.stroke(LabPalette.onAccent, style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
                    VStack(spacing: 18) {
                        Text("请在采集过程中盯住蓝色点")
                            .font(.title3.bold()).multilineTextAlignment(.center)
                            .lineLimit(2).minimumScaleFactor(0.75)
                        Text("\(store.count)").font(.largeTitle.bold().monospacedDigit())
                            .foregroundStyle(LabPalette.accent)
                            .scaleEffect(1.8).padding(.top, 16)
                    }
                    .padding(.horizontal, 18)
                    .padding(.top, 342)
                } else {
                    VStack(spacing: 8) {
                        Spacer()
                        if store.percent < 100 {
                            ProgressView(value: Double(store.percent), total: 100)
                                .tint(LabPalette.accent.opacity(0.55))
                            Button("停止") { store.stop("USER_STOP") }
                                .font(.body.weight(.medium))
                                .foregroundStyle(LabPalette.inkSecondary)
                                .frame(minWidth: 60, minHeight: 48)
                                .contentShape(Rectangle())
                        } else {
                            Text("正在保存").foregroundStyle(LabPalette.inkSecondary).frame(height: 48)
                        }
                    }
                    .padding(.horizontal, 24).padding(.bottom, 16)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height, alignment: .top)
        }
        .background(LabPalette.stimulusBlack.ignoresSafeArea())
    }
}

private struct DistanceBar: View {
    let guide: ClinicalGuide?
    let compact: Bool

    var body: some View {
        VStack(spacing: compact ? 6 : 12) {
            if !compact {
                Text(guide?.reading ?? "— cm")
                    .font(.largeTitle.monospacedDigit().bold()).lineLimit(1).minimumScaleFactor(0.75)
            }
            GeometryReader { geo in
                let w = max(0, geo.size.width - 26)
                ZStack(alignment: .leading) {
                    Capsule().fill(LabPalette.hairlineStrong).frame(width: w, height: 9)
                    Capsule().fill(LabPalette.verified).frame(width: w * 0.25, height: 9).offset(x: w * 0.375)
                    Rectangle().fill(LabPalette.stimulusBlack).frame(width: 2, height: 9).offset(x: w / 2 - 1)
                    if let guide, guide.position >= 0 {
                        Circle().fill(guide.ready ? LabPalette.verified : LabPalette.caution)
                            .frame(width: 18, height: 18)
                            .overlay(Circle().stroke(LabPalette.inkPrimary, lineWidth: 4))
                            .offset(x: w * CGFloat(guide.position) - 9)
                    }
                }
                .padding(.horizontal, 13)
                .frame(maxHeight: .infinity)
            }.frame(height: 26)
            HStack {
                Text("太近")
                Spacer()
                Text("33 cm").foregroundStyle(LabPalette.verified)
                Spacer()
                Text("太远")
            }.font(.subheadline.weight(.medium)).foregroundStyle(LabPalette.inkSecondary)
            Text(guide?.hint ?? "请正对手机，露出双眼")
                .font(.title3.bold())
                .foregroundStyle(guide?.ready == true ? LabPalette.verified : LabPalette.caution)
                .multilineTextAlignment(.center)
        }
    }
}
