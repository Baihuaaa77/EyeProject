import SwiftUI
import UIKit
import EyeScreening

/// 被测者（本人与家庭成员）：原先每项测试开头的问卷合并为一份资料，在「我的」维护，测试时只选「这次测谁」。
/// 题目、必需项与年龄换算全部来自共用 SubjectProfiles；本机以 JSON 文件保存，登录并同意后经 CloudModel 与云端同步。
struct SubjectProfileItem: Identifiable, Equatable {
    var id: String
    var relation: String
    var nickname: String
    var fields: [String: String]
    var updatedAt: Double

    var displayName: String { nickname.isEmpty ? SubjectProfiles.shared.relationLabel(code: relation) : nickname }
    var json: [String: Any] { ["id": id, "relation": relation, "nickname": nickname, "fields": fields, "updatedAt": updatedAt] }
    var jsonText: String {
        (try? JSONSerialization.data(withJSONObject: json)).flatMap { String(data: $0, encoding: .utf8) } ?? "{}"
    }
}

final class SubjectStore: ObservableObject {
    static let shared = SubjectStore()
    @Published private(set) var subjects: [SubjectProfileItem] = []
    private let file = EyeRuntime.recordsDirectory.deletingLastPathComponent().appendingPathComponent("subjects.json")

    private init() {
        let data = (try? Data(contentsOf: file)).flatMap { try? JSONSerialization.jsonObject(with: $0) as? [[String: Any]] } ?? []
        subjects = data.compactMap(Self.item)
        // 首次使用：建立空白的「本人」并立即保存，编号固定下来（记录与云端同步都按编号归属）
        if !subjects.contains(where: { $0.relation == "SELF" }) {
            subjects.insert(SubjectProfileItem(id: UUID().uuidString.lowercased(), relation: "SELF", nickname: "小林", fields: [:], updatedAt: 0), at: 0)
            persist()
        }
    }

    private static func item(_ o: [String: Any]) -> SubjectProfileItem? {
        guard let id = o["id"] as? String else { return nil }
        return SubjectProfileItem(id: id, relation: o["relation"] as? String ?? "OTHER", nickname: o["nickname"] as? String ?? "",
                                  fields: o["fields"] as? [String: String] ?? [:], updatedAt: (o["updatedAt"] as? NSNumber)?.doubleValue ?? 0)
    }

    /// 全部成员（SubjectProfiles.toJson 同格式），供云端同步读取。
    var jsonText: String {
        (try? JSONSerialization.data(withJSONObject: subjects.map(\.json))).flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
    }

    /// 云端拉下来的成员：原样写入（保留云端的修改时间，不触发再次上传）。
    func upsertFromCloud(_ json: String) {
        guard let object = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any], let item = Self.item(object) else { return }
        if let index = subjects.firstIndex(where: { $0.id == item.id }) { subjects[index] = item } else { subjects.append(item) }
        persist()
    }

    /// 别的设备已删除的成员。
    func removeFromCloud(_ id: String) {
        subjects.removeAll { $0.id == id && $0.relation != "SELF" }
        persist()
    }

    func save(_ item: SubjectProfileItem) {
        var next = item
        next.updatedAt = Date().timeIntervalSince1970 * 1000
        if next.nickname.trimmingCharacters(in: .whitespaces).isEmpty {
            next.nickname = next.relation == "SELF" ? "小林" : SubjectProfiles.shared.relationLabel(code: next.relation)
        }
        if let index = subjects.firstIndex(where: { $0.id == item.id }) { subjects[index] = next } else { subjects.append(next) }
        persist()
        CloudModel.shared.subjectsChanged()
    }

    func delete(_ id: String) {
        subjects.removeAll { $0.id == id && $0.relation != "SELF" }
        persist()
        CloudModel.shared.subjectsChanged()
    }

    private func persist() {
        let sorted = subjects.sorted { ($0.relation == "SELF" ? 0 : 1) < ($1.relation == "SELF" ? 0 : 1) }
        subjects = sorted
        if let data = try? JSONSerialization.data(withJSONObject: sorted.map(\.json)) { try? data.write(to: file, options: .atomic) }
    }
}

/// 一行摘要：关系 · 年龄；还没填过资料时提示「待完善」（与安卓 summary 一致，年龄由共用 SubjectProfiles 换算）。
func subjectSummary(_ s: SubjectProfileItem) -> String {
    var parts = [SubjectProfiles.shared.relationLabel(code: s.relation)]
    if let age = SubjectProfiles.shared.age(fields: s.fields, nowMs: Int64(Date().timeIntervalSince1970 * 1000)) { parts.append("\(age.intValue) 岁") }
    if s.fields.values.allSatisfy({ $0.trimmingCharacters(in: .whitespaces).isEmpty }) { parts.append("资料待完善") }
    return parts.joined(separator: " · ")
}

/// 「我的 → 家庭成员」完整页面：每人一行（头像字 · 称呼 · 关系与年龄），点开编辑资料；末行添加成员。与安卓 SubjectsScreen 同一排版。
struct SubjectsPage: View {
    @ObservedObject var store = SubjectStore.shared
    /// 编辑某位成员；nil 为新建
    let edit: (String?) -> Void
    private static let help = "选好家人后，自动填入资料，结果存入对应档案。"
    var body: some View {
        SubPage(title: "档案列表") {
            HStack(spacing: 0) {
                Text("共 \(store.subjects.count) 人").font(EyeStyle.body).foregroundStyle(EyeStyle.secondary)
                HelpButton(title: "家庭成员", text: Self.help)
            }.padding(.leading, 4)
            ListGroup {
                ForEach(store.subjects) { s in
                    Button { EyeHaptics.tap(); edit(s.id) } label: {
                        VStack(spacing: 0) {
                            HStack(spacing: 12) {
                                Text(String(s.displayName.prefix(1))).font(EyeStyle.subtitle).foregroundStyle(EyeStyle.readableText(EyeStyle.primary))
                                    .frame(width: 40, height: 40).background(EyeStyle.primarySoft, in: Circle())
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(s.displayName).font(EyeStyle.body).foregroundStyle(EyeStyle.text)
                                    Text(subjectSummary(s)).font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary)
                                }.frame(maxWidth: .infinity, alignment: .leading)
                                Image(systemName: "chevron.right").font(.system(size: 13, weight: .semibold)).foregroundStyle(EyeStyle.secondary.opacity(0.7))
                            }.padding(.horizontal, 16).padding(.vertical, 10).frame(minHeight: 64)
                            Rectangle().fill(EyeStyle.borderSubtle).frame(height: 1).padding(.leading, 68)
                        }.contentShape(Rectangle())
                    }.buttonStyle(RowPressStyle())
                }
                Button { EyeHaptics.tap(); edit(nil) } label: {
                    HStack(spacing: 12) {
                        Text("添加家庭成员").font(EyeStyle.body).foregroundStyle(EyeStyle.readableText(EyeStyle.primary)).frame(maxWidth: .infinity, alignment: .leading)
                        Text("+").font(EyeStyle.title).foregroundStyle(EyeStyle.readableText(EyeStyle.primary))
                            .frame(width: 36, height: 36).background(EyeStyle.primarySoft, in: Circle())
                    }.padding(.horizontal, 16).padding(.vertical, 10).frame(minHeight: 60).contentShape(Rectangle())
                }.buttonStyle(RowPressStyle())
            }
        }
    }
}

extension SubjectStore {
    static func newMember() -> SubjectProfileItem {
        SubjectProfileItem(id: UUID().uuidString.lowercased(), relation: "CHILD", nickname: "", fields: [:], updatedAt: 0)
    }
}

/// 资料编辑（完整页面）：题目分组与追问（如选了白内障手术才出现人工晶体类型）由共用 editorJson 给出。
/// 从「我的」推入时用系统返回；测试开始页缺资料时以全屏呈现（[modal]），左上角「取消」。
struct SubjectEditView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var draft: SubjectProfileItem
    @State private var confirmDelete = false
    @State private var error: String?
    private let isNew: Bool
    private let modal: Bool

    init(item: SubjectProfileItem, modal: Bool = false) {
        _draft = State(initialValue: item)
        isNew = !SubjectStore.shared.subjects.contains { $0.id == item.id }
        self.modal = modal
    }

    private var sections: [[String: Any]] {
        let fieldsJson = (try? JSONSerialization.data(withJSONObject: draft.fields)).flatMap { String(data: $0, encoding: .utf8) } ?? "{}"
        return (try? JSONSerialization.jsonObject(with: Data(SubjectProfiles.shared.editorJson(fieldsJson: fieldsJson).utf8))) as? [[String: Any]] ?? []
    }

    var body: some View {
        ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    card("成员") {
                        TextField("称呼", text: $draft.nickname,
                                  prompt: Text(draft.relation == "SELF" ? "小林" : "称呼，如：小明、妈妈").foregroundColor(EyeStyle.secondary))
                            .eyeInputField()
                        if draft.relation != "SELF" {
                            Text("与你的关系").font(EyeStyle.subtitle)
                            // 关系代码与共用 SubjectProfiles.RELATIONS 一致（「本人」不可选）
                            LazyVGrid(columns: choiceColumns(compact: true), spacing: 8) {
                                ForEach(["CHILD", "PARENT", "SPOUSE", "OTHER"], id: \.self) { code in
                                    choiceRow(SubjectProfiles.shared.relationLabel(code: code), hint: nil, selected: draft.relation == code) { draft.relation = code }
                                }
                            }
                        }
                    }
                    ForEach(Array(sections.prefix(1).enumerated()), id: \.offset) { _, section in
                        card(section["title"] as? String ?? "") {
                            ForEach(Array((section["questions"] as? [[String: Any]] ?? []).enumerated()), id: \.offset) { _, q in question(q) }
                        }
                    }
                    DisclosureGroup("更多健康资料（可选）") {
                    ForEach(Array(sections.dropFirst().enumerated()), id: \.offset) { _, section in
                        card(section["title"] as? String ?? "") {
                            ForEach(Array((section["questions"] as? [[String: Any]] ?? []).enumerated()), id: \.offset) { _, q in question(q) }
                        }
                    }
                    }.font(EyeStyle.body)
                    if let error { Text(error).foregroundStyle(EyeStyle.readableText(EyeStyle.danger)) }
                    if confirmDelete { Text("将删除该成员的资料，测试记录保留。").font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary) }
                    HStack(spacing: 8) {
                        if draft.relation != "SELF" && !isNew {
                            Button(confirmDelete ? "确认删除" : "删除成员") {
                                if confirmDelete { SubjectStore.shared.delete(draft.id); EyeHaptics.success(); dismiss() }
                                else { EyeHaptics.failure(); confirmDelete = true }
                            }.buttonStyle(EyeButtonStyle(role: .danger))
                        }
                        Button("保存") { EyeHaptics.tap(); save() }.buttonStyle(EyeButtonStyle())
                    }
                }.padding(20)
            }.scrollDismissesKeyboard(.interactively).background(EyeStyle.background.ignoresSafeArea())
                .navigationTitle(isNew ? "添加家庭成员" : "\(draft.displayName)的资料").navigationBarTitleDisplayMode(.inline)
                .toolbarBackground(EyeStyle.background, for: .navigationBar)
                .onDisappear { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder),to: nil,from: nil,for: nil) }
                .toolbar {
                    ToolbarItemGroup(placement: .keyboard) { Spacer(); Button("完成") { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder),to: nil,from: nil,for: nil) } }
                    ToolbarItem(placement: .cancellationAction) {
                        if modal { Button("取消") { dismiss() } }
                    }
                }
    }

    private func choiceColumns(compact: Bool) -> [GridItem] {
        Array(repeating: GridItem(.flexible(), spacing: 8), count: compact && typeSize <= .xLarge ? 2 : 1)
    }

    private func save() {
        // 填了就必须有效；隐藏的追问（如取消手术后的手术类型）不保存
        let fieldsJson = (try? JSONSerialization.data(withJSONObject: draft.fields)).flatMap { String(data: $0, encoding: .utf8) } ?? "{}"
        if let message = SubjectProfiles.shared.validationErrorJson(fieldsJson: fieldsJson) { error = message; EyeHaptics.failure(); return }
        let visible = sections.flatMap { $0["questions"] as? [[String: Any]] ?? [] }
        if let bad = visible.first(where: { $0["valid"] as? Bool == false }) {
            error = "「\(bad["title"] as? String ?? "")」填写有误"; EyeHaptics.failure(); return
        }
        let keys = Set(visible.compactMap { $0["key"] as? String })
        draft.fields = draft.fields.filter { keys.contains($0.key) && !$0.value.isEmpty }
        SubjectStore.shared.save(draft)
        EyeHaptics.success()
        dismiss()
    }

    @ViewBuilder private func question(_ q: [String: Any]) -> some View {
        let key = q["key"] as? String ?? ""
        let value = draft.fields[key] ?? ""
        VStack(alignment: .leading, spacing: 8) {
            Text((q["title"] as? String ?? key) + (q["multiple"] as? Bool == true ? "（可多选）" : "")).font(EyeStyle.subtitle)
            if let options = q["options"] as? [String] {
                let hints = q["hints"] as? [String: String] ?? [:]
                LazyVGrid(columns: choiceColumns(compact: hints.isEmpty && options.allSatisfy { $0.count <= 6 }), spacing: 8) {
                    ForEach(options, id: \.self) { option in
                        let selected = ("、" + value + "、").contains("、" + option + "、")
                        choiceRow(option, hint: hints[option], selected: selected) {
                            if q["multiple"] as? Bool == true {
                                let exclusive = Set(q["exclusive"] as? [String] ?? [])
                                var chosen = options.filter { ("、" + value + "、").contains("、" + $0 + "、") }
                                if selected { chosen.removeAll { $0 == option } }
                                else if exclusive.contains(option) { chosen = [option] }
                                else { chosen.removeAll { exclusive.contains($0) }; chosen.append(option) }
                                draft.fields[key] = chosen.joined(separator: "、")
                            } else { draft.fields[key] = selected ? "" : option }
                        }
                    }
                }
            } else {
                let inputKind = q["inputKind"] as? String ?? "TEXT"
                let limit = q["maxLength"] as? Int ?? 200
                let placeholder = key == "出生年份" ? "如：1980" : (q["placeholder"] as? String ?? "请输入")
                TextField(placeholder, text: Binding(get: { draft.fields[key] ?? "" },
                    set: { text in
                        let filtered = text.filter { char in
                            switch inputKind {
                            case "INTEGER": return char.isNumber
                            case "DECIMAL": return char.isNumber || "+-.".contains(char)
                            case "DATE": return char.isNumber || char == "-"
                            default: return true
                            }
                        }
                        draft.fields[key] = String(filtered.prefix(limit))
                    }), prompt: Text(placeholder).foregroundColor(EyeStyle.secondary))
                    // 度数要输入正负号、日期要输入「-」：用带符号的数字键盘
                    .keyboardType(inputKind == "INTEGER" ? .numberPad : inputKind == "TEXT" ? .default : .numbersAndPunctuation)
                    .eyeInputField()
            }
        }
    }

    private func choiceRow(_ label: String, hint: String?, selected: Bool, action: @escaping () -> Void) -> some View {
        Button { EyeHaptics.tap(); action() } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(label)
                    if let hint { Text(hint).font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary) }
                }
                Spacer()
                if selected { Image(systemName: "checkmark").foregroundStyle(EyeStyle.primary) }
            }
        }.buttonStyle(EyeCardButtonStyle(selected: selected))
    }

    private func card<Content: View>(_ title: String, @ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(EyeStyle.subtitle).foregroundStyle(EyeStyle.text)
            content()
        }.padding(16).frame(maxWidth: .infinity, alignment: .leading)
            .eyeGlass()
    }
}

/// 选人和测前快问分别呈现，测前快问只保留当前题。
struct SubjectPickerView: View {
    @ObservedObject var runtime: EyeRuntime
    @ObservedObject var store = SubjectStore.shared
    @State private var editing: SubjectProfileItem?
    @State private var chosenId: String?
    @State private var skipped = false
    @State private var practice: OfflineSession?

    private var chosen: SubjectProfileItem? {
        skipped ? nil : store.subjects.first { $0.id == chosenId }
    }
    private var missing: [String] { chosen.map { runtime.missing($0) } ?? [] }
    private var canAsk: Bool {
        if skipped { return runtime.kind == "DRY_EYE" }
        return chosen != nil && missing.isEmpty && runtime.checkNeeded
    }

    var body: some View {
        Group {
            if runtime.intakePage >= 0 && canAsk {
                PreTestCheckView(runtime: runtime, initial: skipped ? [:] : runtime.checkInitial, guest: skipped)
                    .id(skipped ? "guest" : chosenId ?? "")
            } else {
                selection
            }
        }
        .fullScreenCover(item: $practice) { OfflineSessionCover(session: $0) }
        .fullScreenCover(item: $editing) { item in
            NavigationStack { SubjectEditView(item: item, modal: true) }.tint(EyeStyle.primary)
        }
        .onChange(of: store.subjects.map(\.updatedAt)) { _ in
            if let chosen { runtime.useSubject(chosen) }
            if !canAsk { runtime.intakePage = -1 }
        }
        .onAppear {
            if chosenId == nil, !runtime.string("subjectId").isEmpty { chosenId = runtime.string("subjectId") }
        }
    }

    private var selection: some View {
        VStack(alignment: .leading, spacing: 12) {
            if runtime.kind != "COLOR_VISION" { IntakeArtwork(kind: runtime.kind) }
            HStack {
                Text("选择测试者").font(EyeStyle.title)
                Spacer()
                Button("添加家庭成员") { runtime.intakeTap(); editing = SubjectStore.newMember() }
                    .font(EyeStyle.label).frame(minHeight: 48)
            }
            ForEach(store.subjects) { member in
                memberButton(member.displayName, subjectSummary(member), chosen?.id == member.id) {
                    skipped = false
                    if chosenId != member.id { chosenId = member.id; runtime.useSubject(member) }
                }
            }
            memberButton("访客", runtime.kind == "PRESBYOPIA" ? "无需建档，仅测近视力和多距离视力" : "无需建档，保留本次记录", skipped) {
                skipped = true
            }
            if let chosen {
                HStack {
                    Text(missing.isEmpty ? "将保存到该成员的记录" : "需补充：" + missing.joined(separator: "、"))
                        .font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary)
                    Spacer()
                    Button(missing.contains("出生年份") ? "补充出生年份" : "编辑资料") {
                        runtime.intakeTap(); editing = chosen
                    }.font(EyeStyle.label).frame(minHeight: 44)
                }
            }
            Button(canAsk ? "开始答题" : "继续自测") {
                runtime.intakeTap(next: true)
                if canAsk { runtime.intakePage = 0 }
                else { runtime.act(skipped ? "skipProfile" : "continueProfile") }
            }.buttonStyle(EyeButtonStyle()).disabled(!skipped && (chosen == nil || !missing.isEmpty))
            if skipped && canAsk {
                Button("跳过症状直接测试") { runtime.intakeTap(); runtime.act("skipProfile") }
                    .font(EyeStyle.label).frame(minHeight: 44)
            }
            if runtime.kind == "STRABISMUS" {
                Text("视频只存本机，可在测试记录回看、导出。").font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary)
            }
            if let session = OfflineSession(test: runtime.kind) {
                Button(session == .color ? "试玩 · 不存记录" : "无相机试玩 · 不存记录") {
                    runtime.intakeTap(); practice = session
                }.font(EyeStyle.label).frame(maxWidth: .infinity, minHeight: 44)
            }
        }
    }

    private func memberButton(_ name: String, _ detail: String, _ selected: Bool, action: @escaping () -> Void) -> some View {
        Button { runtime.intakeTap(); action() } label: {
            HStack(spacing: 12) {
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .foregroundStyle(selected ? EyeStyle.primary : EyeStyle.secondary).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(name).font(EyeStyle.body)
                    Text(detail).font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.secondary)
                }
                Spacer(minLength: 0)
            }.multilineTextAlignment(.leading)
        }.buttonStyle(EyeCardButtonStyle(selected: selected))
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct IntakeArtwork: View {
    let kind: String
    var body: some View {
        Canvas { ctx, size in
            let h = size.height, x = size.width * 0.5
            if kind == "STRABISMUS" {
                GameLandscape.forest.draw(ctx, size: size)
                MoonlitFireflyRenderer.firefly(ctx, center: CGPoint(x: x, y: h * 0.52), radius: h * 0.23, wingPhase: 0.2, glowIntensity: 1)
                MoonlitFireflyRenderer.firefly(ctx, center: CGPoint(x: x - h * 0.8, y: h * 0.65), radius: h * 0.09, wingPhase: 0.45, glowIntensity: 1)
                MoonlitFireflyRenderer.firefly(ctx, center: CGPoint(x: x + h * 0.87, y: h * 0.32), radius: h * 0.075, wingPhase: 0.7, glowIntensity: 1)
            } else {
                GameLandscape.lake.draw(ctx, size: size)
                SproutSceneRenderer.drawPottedSprout(ctx, center: CGPoint(x: x - h * 0.49, y: h * 0.91),
                    scale: h / 155, growthStage: 2, wilted: false, wave: 0.25)
                let center = CGPoint(x: x + h * 0.42, y: h * 0.59), r = h * 0.25
                SproutSceneRenderer.drawDropletMascot(ctx, center: center, radius: r, cheer: 0.12)
                if kind == "PRESBYOPIA" {
                    let ink = GraphicsContext.Shading.color(EyeStyle.Game.Sprout.arrowDark)
                    for side in [CGFloat(-1), CGFloat(1)] {
                        let rect = CGRect(x: center.x + (side * 0.26 - 0.23) * r, y: center.y - 0.01 * r, width: r * 0.46, height: r * 0.46)
                        ctx.stroke(Path(ellipseIn: rect), with: ink, lineWidth: r * 0.055)
                    }
                    var bridge = Path()
                    bridge.move(to: CGPoint(x: center.x - r * 0.03, y: center.y + r * 0.22))
                    bridge.addLine(to: CGPoint(x: center.x + r * 0.03, y: center.y + r * 0.22))
                    ctx.stroke(bridge, with: ink, lineWidth: r * 0.05)
                }
            }
        }.frame(height: UIScreen.main.bounds.height < 700 ? 88 : 122)
            .clipShape(RoundedRectangle(cornerRadius: EyeStyle.radiusLarge, style: .continuous))
            .accessibilityHidden(true)
    }
}

struct PreTestCheckView: View {
    @ObservedObject var runtime: EyeRuntime
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var answers: [String: String]
    let guest: Bool

    init(runtime: EyeRuntime, initial: [String: String] = [:], guest: Bool = false) {
        self.runtime = runtime
        self.guest = guest
        _answers = State(initialValue: initial)
    }

    var body: some View {
        let questions = runtime.checkQuestions(answers)
        let index = min(max(0, runtime.intakePage), max(0, questions.count - 1))
        if questions.indices.contains(index) {
            let q = questions[index]
            let key = q["key"] as? String ?? ""
            let title = q["title"] as? String ?? key
            let multiple = q["multiple"] as? Bool == true
            let last = index + 1 == questions.count
            let options = q["options"] as? [String] ?? []
            VStack(alignment: .leading, spacing: options.count == 5 ? 12 : 18) {
                if UIScreen.main.bounds.height >= (options.count == 5 ? 810 : 750) && typeSize < .xxLarge {
                    IntakeArtwork(kind: runtime.kind)
                }
                HStack {
                    Text("测前快问").font(EyeStyle.label).foregroundStyle(EyeStyle.secondary)
                    Spacer()
                    Text("\(index + 1) / \(questions.count)").font(EyeStyle.subtitle).foregroundStyle(EyeStyle.primary)
                }
                HStack(spacing: 6) {
                    ForEach(questions.indices, id: \.self) { n in
                        Capsule().fill(n <= index ? EyeStyle.primary : EyeStyle.borderSubtle).frame(height: 5)
                    }
                }.accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 6) {
                    Text(title).font(EyeStyle.title).fixedSize(horizontal: false, vertical: true)
                    if multiple { Text("可多选").font(EyeStyle.label).foregroundStyle(EyeStyle.secondary) }
                }
                choices(options, key: key, multiple: multiple)
                if let error = runtime.error {
                    Text(error).font(EyeStyle.bodySecondary).foregroundStyle(EyeStyle.readableText(EyeStyle.danger))
                }
                HStack(spacing: 12) {
                    Button(index == 0 ? "重新选人" : "上一题") { runtime.previousQuestion() }
                        .buttonStyle(EyeButtonStyle(role: .secondary))
                    Button(last ? "开始测试" : "下一题") {
                        runtime.intakeTap(next: true)
                        if last { runtime.confirmCheck(answers, guest: guest) }
                        else { runtime.intakePage = index + 1 }
                    }.buttonStyle(EyeButtonStyle())
                        .disabled((answers[key] ?? "").isEmpty || (last && !runtime.checkComplete(answers)))
                }
            }
            .padding(.top, 12)
            // 追问会改变页码和顺序。任务绑定当前题目，页面切换自动取消旧任务。
            .task(id: key) { @MainActor in
                await Task.yield()
                guard !Task.isCancelled, runtime.intakePage == index else { return }
                runtime.readQuestion(title)
            }
        }
    }

    private func choices(_ options: [String], key: String, multiple: Bool) -> some View {
        let grid = options.count > 5 && typeSize < .xxLarge
        let tail = grid && !options.count.isMultiple(of: 2) ? options.last : nil
        let columns = Array(repeating: GridItem(.flexible(), spacing: 10), count: grid ? 2 : 1)
        return VStack(spacing: 10) {
            LazyVGrid(columns: columns, spacing: 10) {
                ForEach(options.dropLast(tail == nil ? 0 : 1), id: \.self) { option in
                    choice(option, key: key, multiple: multiple, dense: grid || options.count == 5)
                }
            }
            if let tail { choice(tail, key: key, multiple: multiple, dense: true) }
        }
    }

    private func choice(_ option: String, key: String, multiple: Bool, dense: Bool) -> some View {
        let selected = ("、" + (answers[key] ?? "") + "、").contains("、" + option + "、")
        return Button {
            runtime.intakeTap()
            answers = runtime.choose(answers, key: key, option: option)
        } label: {
            HStack(spacing: 8) {
                Image(systemName: multiple ? (selected ? "checkmark.square.fill" : "square") :
                    (selected ? "largecircle.fill.circle" : "circle"))
                    .foregroundStyle(selected ? EyeStyle.primary : EyeStyle.secondary)
                    .accessibilityHidden(true)
                Text(option).font(EyeStyle.body).foregroundStyle(EyeStyle.text)
                    .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
            }.frame(minHeight: dense && multiple ? 42 : 36)
        }.buttonStyle(EyeCardButtonStyle(selected: selected, dense: dense))
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

#if SCREENSHOT_CAPTURE
extension SubjectStore {
    func capture(_ values: [SubjectProfileItem]) { subjects = values }
}
#endif
