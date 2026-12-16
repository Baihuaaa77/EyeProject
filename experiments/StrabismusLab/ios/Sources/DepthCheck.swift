import AVFoundation
import EyeScreening
import SwiftUI

struct DepthCheckView: View {
    let camera: StrabismusLabCamera
    @ObservedObject var check: DepthCheck
    let close: () -> Void
    @Environment(\.scenePhase) private var phase

    var body: some View {
        let state = check.display
        VStack(spacing: 16) {
            HStack {
                Button(action: close) {
                    Label("返回", systemImage: "chevron.left").frame(minWidth: 64, minHeight: 44)
                }
                .disabled(state.recording || state.saving)
                Spacer()
                Text("测距校验").font(LabFont.title)
                Spacer()
                Text(String(format: "%02d:%02d", state.seconds / 60, state.seconds % 60))
                    .font(LabFont.metricMono).frame(minWidth: 64)
                    .foregroundColor(state.recording ? LabPalette.danger : LabPalette.inkSecondary)
            }
            LabCameraPreviewView(previewLayer: camera.sharedPreviewLayer)
                .clipShape(RoundedRectangle(cornerRadius: 18))
                .overlay(alignment: .topLeading) {
                    if state.recording {
                        Label("录制中", systemImage: "record.circle.fill")
                            .font(LabFont.section).padding(10)
                            .background(LabPalette.danger, in: Capsule()).padding(12)
                    }
                }
            HStack {
                Text("TrueDepth").font(LabFont.section)
                Spacer()
                Text(state.cm.map { String(format: "%.1f cm", $0) } ?? "— cm")
                    .font(LabFont.metricHero)
                    .foregroundColor(state.cm == nil ? LabPalette.caution : LabPalette.verified)
            }
            Text(state.message).font(LabFont.section).foregroundColor(LabPalette.inkSecondary)
                .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            Button {
                camera.controlDepthCheck(state.recording ? .stop : .start)
            } label: {
                Text(state.saving ? "正在保存…" : state.recording ? "停止并保存" : "开始录制")
                    .font(LabFont.section).frame(maxWidth: .infinity, minHeight: 54)
                    .foregroundColor(LabPalette.onAccent)
                    .background(state.recording ? LabPalette.caution : LabPalette.accent,
                                in: RoundedRectangle(cornerRadius: 14))
                    .opacity(state.canTap ? 1 : 0.45)
            }
            .disabled(!state.canTap)
        }
        .padding().foregroundColor(LabPalette.inkPrimary).tint(LabPalette.accent)
        .background(LabPalette.canvas.ignoresSafeArea())
        .onAppear { camera.controlDepthCheck(.enter) }
        .onDisappear { camera.controlDepthCheck(.leave) }
        .onChange(of: phase) { value in
            if value != .active { camera.controlDepthCheck(.stop) }
        }
    }
}

/// 采集状态和录像器只在相机串行队列访问，主线程只读显示快照。
final class DepthCheck: ObservableObject {
    enum Command { case enter, start, stop, leave }
    struct Display {
        var cm: Float?
        var recording = false
        var saving = false
        var seconds = 0
        var message = "正在连接 TrueDepth…"
        var canTap: Bool { !saving && (recording || cm != nil) }
    }

    @Published private(set) var display = Display()
    private var status = Display()
    private(set) var active = false
    private var clip: DepthClip?
    private var notice: String?
    private var lastUpdate = 0.0
    private var lastFrame = 0.0

    private func publish() {
        let snapshot = status
        DispatchQueue.main.async { self.display = snapshot }
    }

    func control(_ command: Command, available: Bool, queue: DispatchQueue) {
        switch command {
        case .enter:
            active = true
            status = Display()
            notice = nil
            if !available { status.message = "未连接 TrueDepth" }
            publish()
        case .start:
            guard active, available, status.cm != nil, !status.saving, !status.recording,
                  ProcessInfo.processInfo.systemUptime - lastFrame < 1 else { return }
            notice = nil
            status.recording = true
            status.seconds = 0
            status.message = "慢慢移近，再移远"
            publish()
        case .stop, .leave:
            if command == .leave { active = false }
            finish(queue: queue)
        }
    }

    func receive(video: CVPixelBuffer, time: CMTime, depth: AVDepthData?, depthTime: CMTime,
                 device: AVCaptureDevice, intrinsics: LabCameraIntrinsics, source: String,
                 points: [Float], queue: DispatchQueue) {
        let now = ProcessInfo.processInfo.systemUptime
        lastFrame = now
        let iris = points.count >= 478 * 3 ? Array(points[(468 * 3)..<(478 * 3)]) : []
        let map = depth.map {
            $0.depthDataType == kCVPixelFormatType_DepthFloat32 ? $0 :
                $0.converting(toDepthDataType: kCVPixelFormatType_DepthFloat32)
        }
        status.cm = Self.eyeDistance(map, iris: iris, video: video)
        if status.recording, time.isNumeric {
            do {
                if clip == nil { clip = try DepthClip(video: video, device: device) }
                if let clip = clip {
                    try clip.append(video: video, time: time, depth: map, depthTime: depthTime,
                                    device: device, intrinsics: intrinsics, source: source,
                                    iris: iris, liveCm: status.cm)
                    status.seconds = clip.seconds
                }
            } catch {
                finish(queue: queue, failure: error.localizedDescription)
                return
            }
        }
        if now - lastUpdate > 0.10 {
            lastUpdate = now
            if !status.saving {
                status.message = notice ?? (status.cm == nil ? "请正对手机，露出双眼" :
                    (status.recording ? "慢慢移近，再移远" : "准备好后开始录制"))
            }
            publish()
        }
    }

    private func finish(queue: DispatchQueue, failure: String? = nil) {
        guard status.recording else { return }
        status.recording = false
        guard let recording = clip else {
            notice = failure ?? "没有录到画面，请重试"
            status.message = notice ?? ""
            publish()
            return
        }
        clip = nil
        status.saving = true
        status.message = "正在保存…"
        publish()
        recording.finish(queue: queue, failure: failure) { message in
            self.status.saving = false
            self.notice = message
            self.status.message = message
            self.publish()
        }
    }

    /// 每眼独立取虹膜中心邻域中位数，避免鼻梁混入。实时值仅提示，离线从原图重新选区。
    private static func eyeDistance(_ depth: AVDepthData?, iris: [Float], video: CVPixelBuffer) -> Float? {
        guard let depth = depth, depth.depthDataAccuracy == .absolute, iris.count == 30 else { return nil }
        let map = depth.depthDataMap
        let w = CVPixelBufferGetWidth(map), h = CVPixelBufferGetHeight(map)
        let aspect = Double(CVPixelBufferGetWidth(video)) / Double(CVPixelBufferGetHeight(video))
        guard w > 8, h > 8, abs(Double(w) / Double(h) - aspect) < 0.02,
              CVPixelBufferLockBaseAddress(map, .readOnly) == kCVReturnSuccess else { return nil }
        defer { CVPixelBufferUnlockBaseAddress(map, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(map) else { return nil }
        var eyes: [Float] = []
        for i in [0, 15] {
            guard (0...1).contains(iris[i]), (0...1).contains(iris[i+1]) else { continue }
            let x = Int((iris[i] * Float(w-1)).rounded()), y = Int((iris[i+1] * Float(h-1)).rounded())
            var values: [Float] = []
            for row in max(0, y-2)...min(h-1, y+2) {
                let ptr = base.advanced(by: row * CVPixelBufferGetBytesPerRow(map)).assumingMemoryBound(to: Float.self)
                for col in max(0, x-2)...min(w-1, x+2) where ptr[col].isFinite && ptr[col] > 0.08 && ptr[col] < 2 {
                    values.append(ptr[col])
                }
            }
            if values.count >= 5 { eyes.append(values.sorted()[values.count / 2]) }
        }
        guard !eyes.isEmpty else { return nil }
        return eyes.reduce(0, +) * 100 / Float(eyes.count)
    }
}
