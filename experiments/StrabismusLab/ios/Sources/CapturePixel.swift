import CoreVideo
import Foundation

// 仅在已对齐的曝光窗内取两个小区域，不复制整幅 4K 画面，也不替代离线映光定位。
extension CapturePeak {
    static func measure(_ buffer: CVPixelBuffer, x: Float?, y: Float?, diameter: Float?) -> CapturePeak? {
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
        let r = Int(diameter * 0.44)
        let ring = max(2, Int(diameter * 0.085))
        let step = max(1, Int(diameter / 40))
        var px = 0, py = 0, best = 0, n = 0, clipped = 0
        for j in stride(from: -r, through: r, by: step) {
            for i in stride(from: -r, through: r, by: step) where i*i + j*j <= r*r {
                let u = Int(x) + i, v = Int(y) + j
                let center = gray(u,v)
                n += 1
                if center >= 245 { clipped += 1 }
                guard center > best else { continue }
                let h = gray(u-ring,v) + gray(u+ring,v)
                let vertical = gray(u,v-ring) + gray(u,v+ring)
                let score = center - max(h, vertical) / 2
                if score > best { best = score; px = i; py = j }
            }
        }
        return CapturePeak(x: Int(Float(px) * 48 / diameter), y: Int(Float(py) * 48 / diameter),
                           contrast: best, clipped: 1000 * clipped / max(1,n))
    }
}
