import EyeScreening
import XCTest
@testable import EyeProject

final class AppleEyeTensorsTests: XCTestCase {
    /// 实际加载宿主内的两个模型并跨 Swift/Kotlin 边界推理，输入与实验导出校验一致。
    func testBundledEyeNetworks() throws {
        let off = KotlinByteArray(size: 160 * 96)
        let on = KotlinByteArray(size: 160 * 96)
        for y in 0..<96 {
            for x in 0..<160 {
                let r2 = (x - 79) * (x - 79) + (y - 48) * (y - 48)
                let texture = (x * 3 + y * 5) % 11
                let gray = r2 < 81 ? 25 : (r2 < 576 ? 56 : 155) + texture
                let light = (x - 75) * (x - 75) + (y - 43) * (y - 43) <= 4
                let index = Int32(y * 160 + x)
                off.set(index: index, value: Int8(truncatingIfNeeded: gray))
                on.set(index: index, value: Int8(truncatingIfNeeded: light ? 249 : gray))
            }
        }
        let model = ModelEyeNetworks(runtime: AppleEyeTensors.shared)
        let point = try XCTUnwrap(model.glint(on: on, off: off))
        XCTAssertEqual(point.get(index: 0), 74.9985, accuracy: 0.002)
        XCTAssertEqual(point.get(index: 1), 42.9918, accuracy: 0.002)
        XCTAssertGreaterThan(point.get(index: 2), 0.999)
        let mask = try XCTUnwrap(model.iris(gray: off))
        XCTAssertEqual(mask.labels.get(index: 48 * 160 + 79), 2)
        XCTAssertEqual(mask.iris.get(index: 48 * 160 + 79), 0.99999, accuracy: 0.001)
        XCTAssertEqual(mask.upperLid.get(index: 24 * 160 + 79), 0.78969, accuracy: 0.001)
    }
}
