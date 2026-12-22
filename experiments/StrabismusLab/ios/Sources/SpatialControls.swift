import SwiftUI

/// 图中圆点只标注中心，位置和归档共用冻结器。配置页不点亮测量光源。
struct SpatialControls: View {
    @EnvironmentObject private var store: StrabismusLabStore
    @State private var showScale = false
    private var choice: SpatialSettings { store.spatialChoice }

    var body: some View {
        let plan = store.makeSpatialPlan()
        VStack(alignment: .leading, spacing: 12) {
            if !store.wantsAdaptive {
                HStack {
                    Picker("布局", selection: Binding(get: { choice.layout }, set: { layout in
                        store.spatialChoice.layout = layout
                        store.spatialChoice.fixed = nil
                        store.spatialChoice.partner = nil
                        store.spatialChoice.robustFour = false
                        store.spatialChoice.manualFour = nil
                    })) {
                        ForEach(SpatialLayout.allCases.filter { choice.diameter == 24 || $0 != .axes }) { layout in
                            Text(layout.title).tag(layout)
                        }
                    }.pickerStyle(.menu).tint(LabPalette.accent).frame(minHeight: 44)
                    Spacer()
                    Picker("光斑直径", selection: Binding(get: { choice.diameter }, set: { value in
                        store.spatialChoice.diameter = value
                        if value == 32 && choice.layout == .axes {
                            store.spatialChoice.layout = .diagonal
                            store.spatialChoice.fixed = nil
                            store.spatialChoice.partner = nil
                            store.spatialChoice.robustFour = false
                            store.spatialChoice.manualFour = nil
                        }
                    })) {
                        Text("32 mm").tag(32.0)
                        Text("24 mm").tag(24.0)
                    }.pickerStyle(.segmented).frame(maxWidth: 152)
                }
            }
            if let plan, plan.adaptive {
                HStack(spacing: 16) {
                    SpatialMap(plan: plan).frame(width: 96, height: 142)
                    VStack(alignment: .leading, spacing: 8) {
                        Text("2 + 4 号起步").font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                        Text("双眼信号不足时，先补上方两点，最多用八点。")
                            .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                        Text("33 cm · Ø32 mm · 8 秒").font(LabFont.microMono).foregroundColor(LabPalette.accent)
                    }
                }
            } else if let plan {
                HStack(spacing: 16) {
                    SpatialMap(plan: plan).frame(width: 104, height: 152)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(plan.fixedSlot.map { "固定 \($0) 号" } ?? "每点 \(32 / plan.selectedSlots.count) 个亮码元")
                            .font(LabFont.section).foregroundColor(LabPalette.inkPrimary)
                        Text(description(for: plan)).font(LabFont.caption)
                            .foregroundColor(LabPalette.inkSecondary).fixedSize(horizontal: false, vertical: true)
                        Text("33 cm · P0 · 8 秒").font(LabFont.microMono).foregroundColor(LabPalette.accent)
                    }
                }
                menu(for: plan)
                if let four = choice.manualFour {
                    manualControls(four)
                } else if choice.partner != nil {
                    HStack {
                        lampPicker(plan, second: false)
                        Text("+").foregroundColor(LabPalette.inkSecondary)
                        lampPicker(plan, second: true)
                    }
                } else if choice.robustFour {
                    Text("正式段用 " + plan.selectedSlots.map(String.init).joined(separator: "、") + " 号。假设任一点被挡，尽量保留另外三点围成的面积。")
                        .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if plan.fixedSlot == nil {
                    Picker("切换节奏", selection: Binding(get: { choice.interleave },
                                                         set: { store.spatialChoice.interleave = $0 })) {
                        Text("分段轮换").tag(false)
                        Text("逐亮切换").tag(true)
                    }.pickerStyle(.segmented)
                }
            } else {
                Text("屏幕空间不足，请核对有效屏宽或换用斜向布局。")
                    .foregroundColor(LabPalette.caution).font(LabFont.body)
            }
            DisclosureGroup(isExpanded: $showScale) {
                VStack(alignment: .leading, spacing: 10) {
                    Text("竖屏量取实际发光区宽度，不含边框。坐标以标称前摄为原点，向屏幕左、下为正。")
                        .font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                    Toggle("使用实测屏宽", isOn: Binding(get: { store.displayWidthMm > 0 }, set: { enabled in
                        store.displayWidthMm = enabled ? (Double(UIScreen.main.bounds.width) / 6.05 * 10).rounded() / 10 : 0
                    })).tint(LabPalette.accent)
                    if store.displayWidthMm > 0 {
                        Stepper(value: $store.displayWidthMm, in: 48...88, step: 0.1) {
                            Text(String(format: "%.1f mm", store.displayWidthMm)).font(LabFont.metricMono)
                        }
                    }
                    if let plan {
                        ForEach(plan.lights) { p in
                            Text(String(format: "%d 号    x %+.1f    y %+.1f mm", p.id, p.xMm, p.yMm))
                                .font(LabFont.microMono)
                        }
                    }
                }.padding(.vertical, 8)
            } label: {
                Text(store.displayWidthMm > 0 ? String(format: "实测屏宽 %.1f mm · 灯位表", store.displayWidthMm) : "标称屏宽与灯位表")
                    .frame(minHeight: 44)
            }.font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
        }
    }

    private func manualControls(_ four: [Int]) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("选一个已选灯号，再指定替换位置").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
            HStack(spacing: 6) {
                ForEach(four, id: \.self) { current in
                    Menu {
                        ForEach((1...8).filter { !four.contains($0) }, id: \.self) { candidate in
                            Button("换成 \(candidate) 号") {
                                store.spatialChoice.manualFour = four.map { $0 == current ? candidate : $0 }.sorted()
                            }
                        }
                    } label: {
                        Text("\(current) 号").font(LabFont.body)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(LabPalette.accentSoft, in: RoundedRectangle(cornerRadius: 9))
                    }.accessibilityLabel("替换 \(current) 号灯")
                }
            }.foregroundColor(LabPalette.accent)
        }
    }

    private func menu(for plan: SpatialPlan) -> some View {
        let selection = Binding<Int>(get: {
            if choice.manualFour != nil { return -5 }
            if choice.robustFour { return -4 }
            if choice.partner != nil { return -2 }
            return choice.fixed ?? 0
        }, set: { value in
            var next = choice
            next.manualFour = value == -5 ? [1, 2, 3, 4] : nil
            next.robustFour = value == -4
            next.partner = value == -2 ? 2 : nil
            next.fixed = value == -2 ? 1 : (value > 0 ? value : nil)
            store.spatialChoice = next
        })
        return HStack {
            Text("正式段").font(LabFont.body).foregroundColor(LabPalette.inkSecondary)
            Spacer()
            Picker("正式段灯位", selection: selection) {
                Text("全部轮换").tag(0)
                if plan.lights.count == 8 {
                    Text("留一选四").tag(-4)
                    Text("指定四灯").tag(-5)
                }
                if plan.lights.count > 2 { Text("指定双灯").tag(-2) }
                ForEach(plan.lights) { p in Text("固定 \(p.id) 号").tag(p.id) }
            }.pickerStyle(.menu).tint(LabPalette.accent).frame(minHeight: 44)
        }
    }

    private func lampPicker(_ plan: SpatialPlan, second: Bool) -> some View {
        let blocked = second ? choice.fixed : choice.partner
        return Picker(second ? "第二灯" : "第一灯", selection: Binding(get: {
            (second ? choice.partner : choice.fixed) ?? 1
        }, set: { id in
            if second { store.spatialChoice.partner = id }
            else { store.spatialChoice.fixed = id }
        })) {
            ForEach(plan.lights.filter { $0.id != blocked }) { light in
                Text("\(light.id) 号").tag(light.id)
            }
        }.pickerStyle(.menu).tint(LabPalette.accent).frame(minHeight: 44)
    }

    private func description(for plan: SpatialPlan) -> String {
        if plan.fixedSlot != nil {
            return store.datasetBenchtopModeEnabled ? "同一位置亮 32 次，复核单灯表现。" : "预检仍试亮全部位置。正式段只用选中的位置。"
        }
        switch plan.layout {
        case .vertical: return "以原上下灯为参照。可保持灯位不动，单独比较直径。"
        case .axes: return "上下左右等距分布。仅小光斑开放此布局。"
        case .diagonal: return "斜向四点离中心同样远，优先保留完整光斑。"
        case .ring: return "沿等距圆弧采样，比较方向，避开屏幕边缘。"
        case .spread: return "保留上下两点，再从可用区域选取六个分散位置。"
        }
    }
}

private struct SpatialMap: View {
    let plan: SpatialPlan
    var body: some View {
        GeometryReader { geo in
            let unit = min((geo.size.width - 22) / 40, (geo.size.height - 22) / 70)
            let mid = geo.size.width / 2
            let origin = plan.layout == .spread ? 11 + unit * 20 : geo.size.height / 2
            ZStack {
                RoundedRectangle(cornerRadius: 14).fill(LabPalette.canvas)
                Image(systemName: "plus").font(LabFont.caption).foregroundColor(LabPalette.inkSecondary)
                    .position(x: mid, y: origin)
                ForEach(plan.lights) { p in
                    let active = plan.selectedSlots.contains(p.id)
                    Text(String(p.id)).font(LabFont.microMono)
                        .foregroundColor(active ? LabPalette.onAccent : LabPalette.inkPrimary)
                        .frame(width: 18, height: 18)
                        .background(active ? LabPalette.accent : LabPalette.hairlineStrong, in: Circle())
                        .position(x: mid + CGFloat(p.dxPt / plan.ptPerMm) * unit,
                                  y: origin + CGFloat(p.dyPt / plan.ptPerMm) * unit)
                }
            }
        }.accessibilityElement(children: .ignore).accessibilityLabel("灯位示意，\(plan.label)，十字为固视点")
    }
}
