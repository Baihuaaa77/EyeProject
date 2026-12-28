import EyeScreening
import Foundation
import SwiftUI
import UIKit

private enum RecordFiles {
    static func read() throws -> [ClinicalRecord] {
        let index = ClinicalIndex()
        let dirs = try FileManager.default.contentsOfDirectory(at: ClinicalFiles.root, includingPropertiesForKeys: nil)
        for dir in dirs where dir.lastPathComponent.hasPrefix("S1-") {
            func text(_ name: String) -> String {
                (try? String(contentsOf: dir.appendingPathComponent(name), encoding: .utf8)) ?? ""
            }
            index.add(folder: dir.lastPathComponent, metadata: text("dataset_meta.json"),
                      status: text("capture_status.json"),
                      hasSeal: FileManager.default.fileExists(atPath: dir.appendingPathComponent("SHA256SUMS").path))
        }
        return index.rows()
    }

    /// 临时目录只含所选编号。压缩结束立即移除暂存链接，原始归档不变。
    static func pack(_ names: [String]) throws -> URL {
        let fm = FileManager.default
        guard !names.isEmpty else { throw ClinicalError.storage }
        let parent = fm.temporaryDirectory.appendingPathComponent("ClinicalShare", isDirectory: true)
        try fm.createDirectory(at: parent, withIntermediateDirectories: true)
        let old = try fm.contentsOfDirectory(at: parent, includingPropertiesForKeys: [.contentModificationDateKey])
        for url in old {
            if let date = try url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate,
               date.timeIntervalSinceNow < -86400 { try? fm.removeItem(at: url) }
        }
        let work = parent.appendingPathComponent(UUID().uuidString, isDirectory: true)
        let stage = work.appendingPathComponent("ClinicalS1", isDirectory: true)
        try fm.createDirectory(at: stage, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: work) }
        for name in names {
            let source = ClinicalFiles.root.appendingPathComponent(name, isDirectory: true)
            let dest = stage.appendingPathComponent(name, isDirectory: true)
            let folder = try source.resourceValues(forKeys: [.isSymbolicLinkKey, .isDirectoryKey])
            guard folder.isDirectory == true, folder.isSymbolicLink != true else { throw ClinicalError.storage }
            try fm.createDirectory(at: dest, withIntermediateDirectories: false)
            let files = try fm.contentsOfDirectory(at: source, includingPropertiesForKeys: [.isRegularFileKey],
                                                    options: [.skipsHiddenFiles])
            for file in files {
                let values = try file.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
                guard values.isRegularFile == true, values.isSymbolicLink != true else { throw ClinicalError.storage }
                let target = dest.appendingPathComponent(file.lastPathComponent)
                do { try fm.linkItem(at: file, to: target) }
                catch { try fm.copyItem(at: file, to: target) }
            }
        }
        let result = parent.appendingPathComponent("ClinicalS1-\(Int64(Date().timeIntervalSince1970 * 1000)).zip")
        var failure: NSError?
        var writeError: Error?
        NSFileCoordinator().coordinate(readingItemAt: stage, options: .forUploading, error: &failure) { zip in
            do { try fm.moveItem(at: zip, to: result) }
            catch { writeError = error }
        }
        if let failure { throw failure }
        if let writeError { throw writeError }
        guard fm.fileExists(atPath: result.path) else { throw ClinicalError.storage }
        return result
    }
}

private struct ShareFile: Identifiable {
    let id: URL
}

private struct SharePanel: UIViewControllerRepresentable {
    let file: URL
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [file], applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

struct ClinicalRecords: View {
    @Environment(\.dismiss) private var close
    @State private var rows: [ClinicalRecord] = []
    @State private var chosen = Set<String>()
    @State private var message = "正在读取…"
    @State private var packing = false
    @State private var archive: ShareFile?
    @State private var export = false
    private static let clock: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_CN")
        f.dateFormat = "yyyy-MM-dd HH:mm"
        return f
    }()

    var body: some View {
        VStack(spacing: 14) {
            HStack {
                Button("返回") { close() }.frame(minWidth: 44, minHeight: 44)
                Spacer()
                Text("测试记录").font(.title3.bold())
                Spacer()
                Button("另存全部") { export = true }.frame(minHeight: 44).disabled(rows.isEmpty)
            }.disabled(packing)
            if let first = rows.first {
                Text("设备 \(first.subject.dropFirst(3).prefix(4))  ·  \(rows.count) 例  ·  可点选分享")
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .foregroundStyle(LabPalette.inkSecondary)
            }
            ScrollView {
                LazyVStack(spacing: 12) {
                    ForEach(rows, id: \.subject) { row in
                        card(row)
                    }
                }
            }.disabled(packing)
            if !message.isEmpty { Text(message).foregroundStyle(LabPalette.caution) }
            if !rows.isEmpty {
                Text("包含面部视频和 SPCT，请核对接收人")
                    .font(.subheadline).foregroundStyle(LabPalette.inkSecondary)
                let label = chosen.isEmpty ? "打包分享全部（\(rows.count) 例）" : "打包分享所选（\(chosen.count) 例）"
                ActionButton(label: packing ? "正在打包…" : label, enabled: !packing) { share() }
            }
        }
        .padding(20)
        .background(LabPalette.canvas.ignoresSafeArea())
        .foregroundStyle(LabPalette.inkPrimary)
        .preferredColorScheme(.dark)
        .tint(LabPalette.accent)
        .interactiveDismissDisabled(packing)
        .sheet(isPresented: $export) { ClinicalExport() }
        .sheet(item: $archive) { item in SharePanel(file: item.id) }
        .task {
            do {
                rows = try await Task.detached(priority: .userInitiated) { try RecordFiles.read() }.value
                message = rows.isEmpty ? "暂无测试记录" : ""
            } catch { message = "无法读取记录，请检查本机存储" }
        }
    }

    private func card(_ row: ClinicalRecord) -> some View {
        let checked = chosen.contains(row.subject)
        return Button {
            if checked { chosen.remove(row.subject) } else { chosen.insert(row.subject) }
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 6) {
                    Text("\(row.subject.suffix(4))   \(row.wear)   \(row.count)/2")
                        .font(.title3.bold().monospacedDigit())
                    Text(row.reference).font(.body.monospacedDigit()).foregroundStyle(LabPalette.accent)
                    ForEach(row.attempts.indices, id: \.self) { i in
                        let item = row.attempts[i]
                        let date = Date(timeIntervalSince1970: Double(item.timeMs) / 1000)
                        Text(item.label + "   " + Self.clock.string(from: date))
                            .font(.subheadline.monospacedDigit()).foregroundStyle(LabPalette.inkSecondary)
                    }
                }
                Spacer()
                Image(systemName: checked ? "checkmark.circle.fill" : "circle")
                    .font(.title2).foregroundStyle(checked ? LabPalette.accent : LabPalette.inkSecondary)
            }
            .padding(16)
            .background(checked ? LabPalette.accentSoft : LabPalette.surface,
                        in: RoundedRectangle(cornerRadius: 18))
        }.buttonStyle(.plain).accessibilityAddTraits(checked ? [.isSelected] : [])
    }

    private func share() {
        guard !packing else { return }
        let names = rows.filter { chosen.isEmpty || chosen.contains($0.subject) }.flatMap { $0.folders }
        packing = true
        message = ""
        Task { @MainActor in
            defer { packing = false }
            do {
                let url = try await Task.detached(priority: .userInitiated) { try RecordFiles.pack(names) }.value
                archive = ShareFile(id: url)
            } catch { message = "打包失败，请检查空间或另存全部" }
        }
    }
}
