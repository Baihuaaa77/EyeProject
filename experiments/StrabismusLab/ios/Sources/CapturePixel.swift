import CoreVideo
import Foundation

// 仅在已对齐的曝光窗内取两个小区域，不复制整幅 4K 画面，也不替代离线映光定位。
extension CapturePatch {
    static func measure(_ buffer: CVPixelBuffer, x: Float?, y: Float?, diameter: Float?) -> CapturePatch? {
        guard let x, let y, let diameter, x.isFinite, y.isFinite, (18...240).contains(diameter),
              x >= diameter, y >= diameter, x + diameter < Float(CVPixelBufferGetWidth(buffer)),
              y + diameter < Float(CVPixelBufferGetHeight(buffer)),
              CVPixelBufferGetPixelFormatType(buffer) == kCVPixelFormatType_32BGRA,
              CVPixelBufferLockBaseAddress(buffer, .readOnly) == kCVReturnSuccess else { return nil }
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(buffer)?.assumingMemoryBound(to: UInt8.self) else { return nil }
        let strideBytes = CVPixelBufferGetBytesPerRow(buffer)
        func gray(_ a: Int, _ b: Int) -> Int {
            let k = b * strideBytes + a * 4
            return (Int(base[k]) + 2 * Int(base[k+1]) + Int(base[k+2])) / 4
        }
        let gridX = (-20...20).map { Int((x + Float($0) * diameter / 48).rounded()) }
        let gridY = (-20...20).map { Int((y + Float($0) * diameter / 48).rounded()) }
        var patch = [Int]()
        patch.reserveCapacity(1681)
        for v in gridY {
            for u in gridX { patch.append(gray(u,v)) }
        }
        var profile = [UInt8]()
        var clipped = 0
        profile.reserveCapacity(1089)
        for v in 4...36 {
            for u in 4...36 {
                let k = v * 41 + u
                let bg = (patch[k-4] + patch[k+4] + patch[k-164] + patch[k+164]) / 4
                if patch[k] >= 245 { clipped += 1 }
                profile.append(UInt8(min(191, max(1, patch[k] - bg + 64))))
            }
        }
        return CapturePatch(profile: Data(profile), clipped: 1000 * clipped / 1089)
    }
}
