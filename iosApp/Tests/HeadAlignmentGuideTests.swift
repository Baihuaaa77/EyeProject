import SwiftUI
import XCTest
@testable import EyeProject

final class HeadAlignmentGuideTests: XCTestCase {
    func testNearScreenScaleAndDisplayZoom() {
        for (height, ppi) in [(2622, 460), (2340, 476), (2688, 458), (1792, 326), (1920, 401)] {
            for ratio: CGFloat in [2.6, 3.0, 3.2] {
                let density = EyeTestView.nearPixelsPerMm(native: CGSize(width: 1000, height: CGFloat(height)),
                                                         scale: 3, nativeScale: ratio, tablet: false)
                XCTAssertEqual(density * Float(ratio / 3) * 25.4, Float(ppi), accuracy: 0.001)
            }
        }
    }

    func testDistanceChangesBothPreviewHeightAndHeadWidth() {
        for cm: CGFloat in [25, 33, 35, 40, 50, 67] {
            let outline = HeadAndShoulders(targetCm: cm)
            let height = 360 / outline.aspect
            let path = outline.path(in: CGRect(x: 0, y: 0, width: 360, height: height))
            XCTAssertTrue(path.contains(CGPoint(x: 180 + 360 * 0.23 * 40 / cm, y: height * 0.42)))
            XCTAssertFalse(path.contains(CGPoint(x: 180 + 360 * 0.29 * 40 / cm, y: height * 0.42)))
        }
    }

    @MainActor
    func testFarGuideUsesCalibratedTargetInsteadOfCurrentReading() {
        let runtime = EyeRuntime(kind: "PRESBYOPIA")
        for reference: Double in [0.36, 0.5, 0.66] {
            for current in [52, 67] {
                runtime.state = ["targetDistanceCm": 67, "distanceCm": current, "guideReferenceWidth": reference]
                let outline = HeadAndShoulders.guide(for: runtime)
                let width: CGFloat = 350
                let height = width / outline.aspect
                let projected = width * CGFloat(reference) * 40 / 67
                let path = outline.path(in: CGRect(x: 0, y: 0, width: width, height: height))
                XCTAssertTrue(path.contains(CGPoint(x: width / 2 + projected * 0.49, y: height * 0.42)))
                XCTAssertFalse(path.contains(CGPoint(x: width / 2 + projected * 0.54, y: height * 0.42)))
                for side: CGFloat in [-1, 1] {
                    XCTAssertTrue(path.contains(CGPoint(x: width / 2 + side * projected * 0.94, y: height * 0.96)))
                    XCTAssertFalse(path.contains(CGPoint(x: width / 2 + side * projected * 1.05, y: height * 0.96)))
                }
            }
        }
    }

    func testCloserEyePositionProvidesMoreHeadroomWithinPreview() {
        let close = HeadAndShoulders(targetCm: 33)
        XCTAssertLessThan(close.aspect, HeadAndShoulders.previewAspect)
        for width: CGFloat in [280, 353, 420] {
            let height = width / close.aspect
            let path = close.path(in: CGRect(x: 0, y: 0, width: width, height: height))
            XCTAssertLessThan(path.boundingRect.minX, 0)
            XCTAssertGreaterThan(path.boundingRect.maxX, width)
            XCTAssertGreaterThan(path.boundingRect.minY, 0)
            for side: CGFloat in [-1, 1] {
                XCTAssertTrue(path.contains(CGPoint(x: (0.5 + side * 0.29) * width, y: height * 0.42)))
                XCTAssertFalse(path.contains(CGPoint(x: (0.5 + side * 0.34) * width, y: height * 0.42)))
            }
        }
    }

    @MainActor
    func testAlignmentButtonUsesEngineReadinessAndNotJustCurrentDistance() {
        let runtime = EyeRuntime(kind: "STRABISMUS")
        runtime.state = ["alignmentDistanceRequired": true, "targetDistanceCm": 33, "distanceCm": 33, "alignmentDistanceCue": "请保持不动"]
        XCTAssertEqual(runtime.calibrationDistanceCm, 33)
        XCTAssertTrue(runtime.alignmentBlocked)
        XCTAssertEqual(runtime.alignmentCue, "请保持不动")
        runtime.state["alignmentDistanceReady"] = true
        XCTAssertFalse(runtime.alignmentBlocked)
        runtime.state = ["phase": "FAR_FIXATION", "guidePending": true, "alignmentDistanceRequired": false]
        XCTAssertFalse(runtime.alignmentBlocked)
    }

    @MainActor
    func testPushUpRequiresCurrentMeasurementAndOffersRetryOnlyAfterInterruption() {
        let runtime = EyeRuntime(kind: "PRESBYOPIA")
        runtime.state = ["phase": "PUSH_UP", "pushStage": "APPROACH", "distanceCm": 23.5,
                         "pushDistanceReady": false, "faceDetected": true]
        XCTAssertFalse(runtime.pushDistanceReady)
        XCTAssertEqual(runtime.pushBlurTitle, "测不到距离，请稍微拿远")
        XCTAssertEqual(runtime.pushVoicePrompt, runtime.pushBlurTitle)
        XCTAssertNil(runtime.pushRetryNotice)

        // 遮盖时允许单眼有效测距，不能要求双眼都在画面中。
        runtime.state["faceDetected"] = false
        runtime.state["pushDistanceReady"] = true
        XCTAssertTrue(runtime.pushDistanceReady)
        XCTAssertEqual(runtime.pushBlurTitle, "持续模糊，点这里")
        XCTAssertTrue(runtime.pushVoicePrompt?.contains("移近") == true)

        runtime.state["pushStage"] = "READY"
        XCTAssertFalse(runtime.pushDistanceReady)
        XCTAssertNil(runtime.pushVoicePrompt)
        runtime.state["pushDistanceRetry"] = true
        XCTAssertEqual(runtime.pushRetryNotice, "测距中断，本次未记录")
        XCTAssertEqual(runtime.pushVoicePrompt, runtime.pushRetryNotice)
        runtime.state["guidePending"] = true
        XCTAssertNil(runtime.pushRetryNotice)
        runtime.state["pushStage"] = "APPROACH"
        XCTAssertNil(runtime.pushVoicePrompt)
        XCTAssertFalse(runtime.pushDistanceReady)
    }

    @MainActor
    func testDryEyeReadinessOnlyGatesSetupAndFormalGuide() {
        let runtime = EyeRuntime(kind: "DRY_EYE")
        runtime.state = ["phase": "Setup", "targetDistanceCm": 35, "distanceToleranceCm": 5, "gateReady": false]
        XCTAssertEqual(runtime.calibrationDistanceCm, 35)
        XCTAssertEqual(runtime.distanceActionCue, "请正对手机")
        runtime.state["phase"] = "PracticeGuide"
        XCTAssertNil(runtime.distanceActionCue)
        runtime.state["phase"] = "FormalGuide"
        runtime.state["faceDetected"] = true
        runtime.state["distanceCm"] = 45.3
        XCTAssertEqual(runtime.distanceActionCue, "手机拿近至35cm")
        runtime.state["distanceCm"] = 40
        runtime.state["gateReady"] = true
        XCTAssertNil(runtime.distanceActionCue)
    }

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
