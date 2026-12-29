import Foundation

// 构建时在独立临时目录执行，不需要相机。覆盖已结束、部分失败、独立眼区与重入保护。
func verifyArchive() throws {
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let journal = LabEyeJournal(directory: dir)
    for i in 1...35 {
        journal.append("{\"engineFrameIndex\":\(i),\"left\":null,\"right\":null}")
    }
    let saved = journal.finish()
    precondition(saved.ok && saved.count == 35)
    let file = dir.appendingPathComponent("eye_patches.jsonl")
    let data = try Data(contentsOf: file)
    let rows = data.split(separator: 10)
    precondition(rows.count == 35)
    for (i, row) in rows.enumerated() {
        let json = try JSONSerialization.jsonObject(with: Data(row)) as? [String: Any]
        precondition(json?["engineFrameIndex"] as? Int == i + 1)
    }
    let duplicate = LabEyeJournal(directory: dir)
    duplicate.append("禁止覆盖")
    precondition(!duplicate.finish().ok)
    let unchanged = try Data(contentsOf: file)
    precondition(unchanged == data)

    var status = LabCaptureStatus(requested: true, engineFrames: 35)
    status.summary = true
    status.tables = true
    status.patchRequested = true
    status.patchFrames = saved.count
    status.patchComplete = true
    status.indexedFrames = 32
    status.indexComplete = true
    status.finished = true
    status.write(in: dir)
    let failed = LabCaptureStatus.read(in: dir)
    precondition(failed?.saved == false && failed?.patchComplete == true)
    precondition(failed?.description.contains("原片未完成") == true)
    status.rawComplete = true
    precondition(!status.saved)
    status.annotatedComplete = true
    precondition(!status.saved && status.description.contains("32/35"))
    status.indexedFrames = 35
    status.write(in: dir)
    precondition(LabCaptureStatus.read(in: dir)?.saved == true)
    let cause = NSError(domain: "input", code: -10)
    let error = NSError(domain: "writer", code: -1, userInfo: [NSUnderlyingErrorKey: cause])
    status.writerIssue = LabWriterIssue("append", frame: 31, time: 920, error: error)
    status.write(in: dir)
    let issue = LabCaptureStatus.read(in: dir)?.writerIssue
    precondition(issue?.frame == 31 && issue?.code == -1 && issue?.underlyingCode == -10)
    precondition(!status.saved)
    status.writerIssue = nil
    status.patchFrames -= 1
    precondition(!status.saved)

    var noVideo = LabCaptureStatus(requested: false, engineFrames: 10)
    noVideo.summary = true
    noVideo.tables = true
    noVideo.finished = true
    precondition(noVideo.saved)
}
func verifyVideoQueue() {
    var legacy = LabPendingFrames<Int>()
    legacy.append(1)
    legacy.append(2)
    precondition(legacy.replacements == 1 && legacy.pop() == 2)
    var burst = LabPendingFrames<Int>(fullScreen: true)
    for i in 1...4 { burst.append(i) }
    precondition(burst.peak == 4 && burst.replacements == 0)
    precondition(burst.pop() == 1)
    burst.append(5)
    precondition(burst.takeAll() == [2, 3, 4, 5])
    precondition(burst.pop() == nil)
    for i in 6...11 { burst.append(i) }
    precondition(burst.replacements == 2 && burst.peak == 4)
    precondition(burst.takeAll() == [8, 9, 10, 11])
}
verifyVideoQueue()
try verifyArchive()
print("眼区帧序、归档完整性与防覆盖检查通过")
