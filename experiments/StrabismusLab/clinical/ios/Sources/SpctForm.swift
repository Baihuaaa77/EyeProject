import EyeScreening
import SwiftUI

/// 只在首次采集前显示，固视引导、采集和完成页均不显示临床数值。
struct SpctForm: View {
    let entry: SpctInput
    let update: (SpctInput) -> Void
    @FocusState private var focused: Int?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("SPCT").font(.title3.bold())
                Text("33 cm · 可跳过").font(.subheadline).foregroundStyle(LabPalette.inkSecondary)
                Spacer()
                if !entry.empty {
                    Button("清空") {
                        focused = nil
                        update(ClinicalSpct.shared.blank())
                    }.frame(minWidth: 44, minHeight: 44)
                }
            }.frame(minHeight: 44)
            axis(false)
            axis(true)
            if !entry.ready {
                Text("请选两轴方向并填正数，未检查的轴选「未测」。")
                    .font(.subheadline).foregroundStyle(LabPalette.caution)
            }
        }
        .tint(LabPalette.accent)
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("完成") { focused = nil }
            }
        }
    }

    private func axis(_ vertical: Bool) -> some View {
        let direction = vertical ? entry.vertical : entry.horizontal
        let value = vertical ? entry.vAmount : entry.hAmount
        let choices = vertical ? ["0", "右高", "左高", "未测"] : ["0", "内", "外", "未测"]
        let index = vertical ? 2 : 1
        return VStack(alignment: .leading, spacing: 8) {
            Text(vertical ? "垂直 · 按患者左右" : "水平").font(.headline)
            HStack(spacing: 6) {
                ForEach(choices, id: \.self) { option in
                    let active = option == direction
                    Button {
                        update(entry.choose(isVertical: vertical, direction: option))
                        focused = option == "0" || option == "未测" ? nil : index
                    } label: {
                        Text(option == "0" ? "0Δ" : option)
                            .font(.headline).lineLimit(1).minimumScaleFactor(0.75)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .foregroundStyle(active ? LabPalette.onAccent : LabPalette.inkPrimary)
                            .background(active ? LabPalette.accent : LabPalette.surfaceElevated,
                                        in: RoundedRectangle(cornerRadius: 13))
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(active ? [.isSelected] : [])
                }
            }
            if !direction.isEmpty && direction != "0" && direction != "未测" {
                HStack {
                    Text(vertical ? "垂直值" : "水平值")
                    TextField("请输入", text: Binding(get: { value }, set: {
                        update(entry.enter(isVertical: vertical, text: $0))
                    }))
                    .keyboardType(.decimalPad).focused($focused, equals: index)
                    .font(.title3.monospacedDigit()).multilineTextAlignment(.trailing)
                    .accessibilityLabel(vertical ? "垂直棱镜度" : "水平棱镜度")
                    Text("Δ")
                }
                .padding(.horizontal, 16).frame(minHeight: 50)
                .background(LabPalette.surface, in: RoundedRectangle(cornerRadius: 12))
            }
        }
    }
}
