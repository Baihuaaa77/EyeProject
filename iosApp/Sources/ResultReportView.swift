import SwiftUI

/// 判读和排序由共享引擎提供。界面只展示本次结果，不根据读数另算风险。
struct ResultReportView: View {
    @ObservedObject var runtime: EyeRuntime
    var onReplay: (() -> Void)? = nil
    @State private var dataOpen = false
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        if let report = ReportModel(runtime.state["report"] as? [String: Any]) {
            VStack(alignment: .leading, spacing: EyeStyle.spacing) {
                ResultHero(report: report)
                if !runtime.string("saveError").isEmpty {
                    Text(runtime.string("saveError")).font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.readableText(EyeStyle.danger))
                        .padding(.horizontal, 4).frame(maxWidth: .infinity, alignment: .leading)
                }
                if !report.readings.isEmpty {
                    ReadingPanel(readings: report.readings)
                }
                if !report.valid && !report.problems.isEmpty {
                    Text("数据不足的环节与原因").font(EyeStyle.subtitle)
                    ForEach(report.problems.indices, id: \.self) { index in
                        Text("· \(report.problems[index])").font(EyeStyle.body)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                if report.valid && (runtime.kind == "DRY_EYE" || runtime.kind == "PRESBYOPIA") {
                    SproutBloomResultCardView(
                        testTitle: runtime.kind == "DRY_EYE" ? "干眼自测完成" : "老视自测完成",
                        report: report
                    )
                }
                if !runtime.string("savedFile").isEmpty {
                    AiExplanationView(fileName: runtime.string("savedFile"))
                }
                dataActions
                if let onReplay {
                    Button("回看诊断视频", action: onReplay).buttonStyle(EyeButtonStyle(role: .secondary))
                }
                if !report.footnote.isEmpty {
                    Text(report.footnote).font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary)
                }
                retestActions
            }
            .fullScreenCover(isPresented: $dataOpen) { ReportDataSheet(report: report, exportURL: exportURL) }
        }
    }

    /// 导出仍使用完整的已保存记录，界面精简不影响原始数据。
    private var exportURL: URL? {
        let name = runtime.string("savedFile")
        return name.isEmpty ? nil : EyeRuntime.recordsDirectory.appendingPathComponent(name)
    }

    private var dataActions: some View {
        let layout = textSize >= .xxLarge ? AnyLayout(VStackLayout(spacing: 10)) : AnyLayout(HStackLayout(spacing: 10))
        return layout {
            Button("查看本次数据") { dataOpen = true }.buttonStyle(EyeButtonStyle(role: .secondary))
            if let file = exportURL {
                ShareLink(item: file) { Text("导出数据") }.buttonStyle(EyeButtonStyle(role: .secondary))
            }
        }
    }

    @ViewBuilder private var retestActions: some View {
        if runtime.bool("canExtend") {
            Button("延长测试（3 分钟）") { runtime.act("extended") }.buttonStyle(EyeButtonStyle(role: .secondary))
        }
        if runtime.bool("canRest") {
            Button("闭眼休息 1 分钟后再测") { runtime.act("rest") }.buttonStyle(EyeButtonStyle(role: .secondary))
        }
        if runtime.kind == "PRESBYOPIA" && !runtime.string("subjectId").isEmpty {
            Button("换一种戴镜方式再测") { runtime.act("otherGlasses") }.buttonStyle(EyeButtonStyle(role: .secondary))
        }
        Button(runtime.kind == "DRY_EYE" || runtime.kind == "COLOR_VISION" ? "重新检测" : "重新测试") {
            runtime.act("restart")
        }.buttonStyle(EyeButtonStyle())
    }
}

struct ReportModel {
    struct Reading: Identifiable {
        let id: Int
        let label: String, value: String, status: String, verdict: String, note: String
        let rounds: [String]
    }
    struct Row: Identifiable { let id: Int; let label: String; let value: String }
    struct Section: Identifiable { let id: Int; let title: String; let rows: [Row] }

    let level: String, dataStatus: String, title: String, advice: String, footnote: String
    let valid: Bool
    let problems: [String]
    let readings: [Reading]
    let userSections: [Section]
    var attentionCount: Int { readings.filter { $0.status == "ABNORMAL" }.count }

    init?(_ dict: [String: Any]?) {
        guard let d = dict, let level = d["level"] as? String else { return nil }
        self.level = level
        valid = level != "UNKNOWN" && (d["valid"] as? Bool ?? true)
        dataStatus = valid ? (d["dataStatus"] as? String ?? "自测完成") : "需要重测"
        title = d["title"] as? String ?? d["badge"] as? String ?? ""
        let tip = d["advice"] as? String ?? ""
        advice = !valid && tip.isEmpty ? "请按提示重新测试。" : tip
        footnote = d["footnote"] as? String ?? ""

        problems = d["problems"] as? [String] ?? []
        // 仅展示共享引擎明确保留的单项，不推断旧记录中哪些结果可用。
        let showReadings = valid || (d["hasPartialReadings"] as? Bool == true)
        let items = showReadings ? (d["readings"] as? [[String: Any]] ?? []) : []
        readings = items.enumerated().compactMap { index, item in
            guard let label = item["label"] as? String, !label.isEmpty,
                  let value = item["value"] as? String, !value.isEmpty,
                  let verdict = item["verdict"] as? String, !verdict.isEmpty else { return nil }
            return Reading(id: index, label: label, value: value, status: item["status"] as? String ?? "UNAVAILABLE",
                           verdict: verdict, note: item["note"] as? String ?? "", rounds: item["rounds"] as? [String] ?? [])
        }
        // 仅缺少新字段的旧记录回退。显式空数组表示本次没有适合用户查看的明细。
        let sections = (d["userSections"] ?? d["sections"]) as? [[String: Any]] ?? []
        userSections = sections.enumerated().compactMap { index, section in
            let values = section["rows"] as? [[String: Any]] ?? []
            let rows: [Row] = values.enumerated().compactMap { rowIndex, row in
                guard let value = row["value"] as? String, !value.isEmpty else { return nil }
                return Row(id: rowIndex, label: row["label"] as? String ?? "", value: value)
            }
            guard !rows.isEmpty else { return nil }
            return Section(id: index, title: section["title"] as? String ?? "", rows: rows)
        }
    }
}

private enum ReportTone {
    static func level(_ value: String) -> Color {
        switch value {
        case "LOW": return EyeStyle.success
        case "MEDIUM": return EyeStyle.warning
        case "HIGH": return EyeStyle.danger
        case "UNCERTAIN": return EyeStyle.primary
        default: return EyeStyle.text
        }
    }

    static func status(_ value: String) -> (Color, Color) {
        switch value {
        case "NORMAL": return (EyeStyle.success, EyeStyle.successSoft)
        case "ABNORMAL": return (EyeStyle.warning, EyeStyle.warningSoft)
        case "UNCERTAIN": return (EyeStyle.primary, EyeStyle.primarySoft)
        default: return (EyeStyle.secondary, EyeStyle.neutralSoft)
        }
    }
}

private struct ResultHero: View {
    let report: ReportModel
    var body: some View {
        EyeHeroCard {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(report.dataStatus).foregroundStyle(EyeStyle.secondary)
                Spacer(minLength: 0)
                if report.attentionCount > 0 {
                    Text("\(report.attentionCount) 项需关注").foregroundStyle(EyeStyle.warning)
                        .multilineTextAlignment(.trailing)
                }
            }.font(EyeStyle.button)
            Text(report.title)
                .font(report.title.count > 8 ? EyeStyle.title : EyeStyle.headline)
                .foregroundStyle(report.valid ? ReportTone.level(report.level) : EyeStyle.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if !report.advice.isEmpty {
                Text(report.advice).font(EyeStyle.body).foregroundStyle(EyeStyle.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

private struct ReadingPanel: View {
    let readings: [ReportModel.Reading]

    var body: some View {
        EyeCard(spacing: 0) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("测试指标")
                Spacer(minLength: 0)
                Text("判断依据").multilineTextAlignment(.trailing)
            }
            .font(EyeStyle.subtitle).foregroundStyle(EyeStyle.text)
            .padding(.bottom, 4)
            .accessibilityElement(children: .combine).accessibilityAddTraits(.isHeader)
            ForEach(readings) { reading in
                Rectangle().fill(EyeStyle.borderSubtle).frame(height: 0.5).padding(.vertical, EyeSpacing.itemGap)
                ReadingRow(item: reading)
            }
        }
    }
}

/// 宽度不足时先将读数移到名称下方，再将判断另起一行。数值、单位和判断均不截断。
private struct ReadingRow: View {
    let item: ReportModel.Reading

    private var value: some View {
        Text(item.value).font(EyeStyle.subtitle).monospacedDigit().foregroundStyle(EyeStyle.text)
    }

    private var verdict: some View {
        let tone = ReportTone.status(item.status)
        return Text(item.verdict).font(EyeStyle.button).foregroundStyle(tone.0)
            .padding(.horizontal, 10).padding(.vertical, 5)
            .background(tone.1, in: EyeStyle.chipShape)
    }

    private var roundValues: some View {
        ForEach(item.rounds.indices, id: \.self) { index in
            Text(item.rounds[index].replacingOccurrences(of: " ", with: "\u{00a0}"))
                .font(EyeStyle.subtitle).monospacedDigit().fixedSize(horizontal: false, vertical: true)
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if !item.rounds.isEmpty {
                HStack(spacing: 8) {
                    Text(item.label).fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                    verdict.fixedSize()
                }
                // 窄屏和大字号按整轮换行，单位不能单独落到下一行。
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 16) { roundValues }.fixedSize()
                    VStack(alignment: .leading, spacing: 4) { roundValues }
                }
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) {
                        Text(item.label).fixedSize()
                        Spacer(minLength: 0)
                        value.fixedSize()
                        verdict.fixedSize()
                    }
                    VStack(alignment: .leading, spacing: 6) {
                        Text(item.label)
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 8) {
                                value.fixedSize()
                                Spacer(minLength: 0)
                                verdict.fixedSize()
                            }
                            VStack(alignment: .leading, spacing: 6) { value; verdict }
                        }
                    }
                }
            }
            if !item.note.isEmpty {
                Text(item.note).font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary)
            }
        }
        .font(EyeStyle.body).foregroundStyle(EyeStyle.text)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

private struct ReportDataSheet: View {
    let report: ReportModel
    let exportURL: URL?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: EyeStyle.spacing) {
                    if report.userSections.isEmpty {
                        Text("本次暂无数据").font(EyeStyle.body).foregroundStyle(EyeStyle.secondary)
                    }
                    ForEach(report.userSections) { section in
                        EyeCard {
                            if !section.title.isEmpty {
                                Text(section.title).font(EyeStyle.subtitle).accessibilityAddTraits(.isHeader)
                            }
                            ForEach(section.rows) { row in
                                if row.label.isEmpty {
                                    Text(row.value).font(EyeStyle.body).foregroundStyle(EyeStyle.secondary)
                                } else {
                                    ViewThatFits(in: .horizontal) {
                                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                                            Text(row.label).foregroundStyle(EyeStyle.secondary).fixedSize()
                                            Spacer(minLength: 0)
                                            Text(row.value).fixedSize()
                                        }
                                        VStack(alignment: .leading, spacing: 4) {
                                            Text(row.label).foregroundStyle(EyeStyle.secondary)
                                            Text(row.value)
                                        }
                                    }
                                    .font(EyeStyle.body).accessibilityElement(children: .combine)
                                }
                            }
                        }
                    }
                }.padding(16)
            }
            .background(EyeStyle.background.ignoresSafeArea())
            .navigationTitle("本次测试数据").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } }
                if let url = exportURL {
                    ToolbarItem(placement: .primaryAction) { ShareLink(item: url) { Text("导出") } }
                }
            }
        }
        .foregroundStyle(EyeStyle.text).tint(EyeStyle.primary)
    }
}

#if SCREENSHOT_CAPTURE
extension ResultReportView {
    @ViewBuilder static func captureData(_ value: [String: Any]) -> some View {
        if let model = ReportModel(value) { ReportDataSheet(report: model, exportURL: nil) }
    }
}
#endif
