import SwiftUI
import XCTest
@testable import EyeProject

final class HeadAlignmentGuideTests: XCTestCase {
    /// 40 cm 真机取景中头宽约占 47%，预览最宽处需给两侧留出余量。
    func testGuideFitsHeadAndShouldersAtFortyCm() {
        for width: CGFloat in [280, 353, 420] {
            let height = width / HeadAndShoulders.previewAspect
            let guide = HeadAndShoulders().path(in: CGRect(x: 0, y: 0, width: width, height: height))
            func inside(_ x: CGFloat, _ y: CGFloat) -> Bool {
                guide.contains(CGPoint(x: x * width, y: y * height))
            }
            XCTAssertGreaterThanOrEqual(height, width * 0.82)
            XCTAssertTrue(inside(0.5, 0.06))
            for side: CGFloat in [-1, 1] {
                XCTAssertTrue(inside(0.5 + side * 0.235, 0.42))
                XCTAssertFalse(inside(0.5 + side * 0.30, 0.42))
                XCTAssertTrue(inside(0.5 + side * 0.36, 0.94))
            }
        }
    }
}
