#if SCREENSHOT_CAPTURE
import SwiftUI
import EyeScreening
import UIKit
import XCTest
@testable import EyeProject

/// 在 iPhone 模拟器窗口中逐张拍摄真实页面；演示快照不启动相机、不发送消息、不保存测试记录。
@MainActor
final class ScreenshotCatalogTests: XCTestCase {
    private var window: UIWindow!
    private var rows: [[String: Any]] = []
    // 模拟器 XCTest 与源代码共用宿主文件系统，直接写到宿主导出目录，避免测试结束后设备已关闭而无法取容器。
    private let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .appendingPathComponent("build/page-captures", isDirectory: true)

    func testCaptureAllPages() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        window = UIWindow(windowScene: scene)
        window.frame = UIScreen.main.bounds
        window.windowLevel = .alert + 1
        defer { window.isHidden = true; window.rootViewController = nil }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        UserDefaults.standard.set(18.0, forKey: "eye.pixelsPerMm")
        let me = SubjectProfileItem(id: "capture-self", relation: "SELF", nickname: "示例用户",
            fields: ["出生年份": "1986", "性别": "女", "职业": "办公室工作", "日常矫正方式": "框架眼镜", "既往眼病": "无"], updatedAt: 0)
        SubjectStore.shared.capture([me, SubjectProfileItem(id: "capture-family", relation: "PARENT", nickname: "示例家人", fields: ["出生年份": "1966", "性别": "男"], updatedAt: 0)])

        for dark in [false, true] {
            window.overrideUserInterfaceStyle = dark ? .dark : .light
            seedHome()
            CloudModel.shared.capture(state: ["configured": false, "signedIn": false], chat: ["state": "ready", "messages": []])
            try await capture("01-首页", CaptureMainPage(tab: .home), dark, scroll: true)
            try await capture("02-今日不适打卡", BrownHomePage(captureFeeling: true), dark)
            try await capture("03-服务", CaptureMainPage(tab: .services), dark, scroll: true)
            try await capture("04-我的", CaptureMainPage(tab: .mine), dark, scroll: true)
            try await capture("05-用眼趋势", TrendPage(), dark, navigation: true, scroll: true)
            try await capture("06-健康建议", AdvicePage(openTest: { _ in }), dark, navigation: true, scroll: true)
            try await capture("07-屏幕光", BrightnessPage(), dark, navigation: true, scroll: true)
            try await capture("08-护眼操", EyeExerciseView(), dark)
            try await capture("08a-远眺-等待开始", RestBreakView(captureTitle: "远眺20秒",seconds: 20,hint: "看向6米外的远处。\n放松视线，持续20秒。"), dark)
            try await capture("08b-闭眼休息-计时中", RestBreakView(captureTitle: "闭眼休息",seconds: 30,hint: "轻轻闭眼。\n让眼睛休息30秒。",elapsed: 10), dark)
            try await capture("08c-热敷眼睛-计时中", RestBreakView(captureTitle: "热敷眼睛",seconds: 180,hint: "准备温度舒适的热敷用品。\n遵循用品说明，不适时停止。",elapsed: 10), dark)
            try await capture("08d-休息-完成", RestBreakView(captureTitle: "远眺20秒",seconds: 20,hint: "",elapsed: 20), dark)
            try await capture("09-账户登录", AccountPage(openCloudSync: {}), dark, navigation: true, scroll: true)
            try await capture("10-账户注册", SubPage(title: "账户") { SignInForm(captureMode: 1) }, dark, navigation: true)
            try await capture("11-家庭成员", SubjectsPage(edit: { _ in }), dark, navigation: true, scroll: true)
            try await capture("12-资料编辑", SubjectEditView(item: me), dark, navigation: true, scroll: true)
            try await capture("13-测试记录空态", RecordsPage(), dark, navigation: true)
            try await capture("14-云端同步", CloudSyncPage(openAccount: {}), dark, navigation: true, scroll: true)
            try await capture("15-权限与通知", PermissionsPage(), dark, navigation: true, scroll: true)
            try await capture("16-系统设置", SystemSettingsPage(voice: EyeVoice(), feedback: EyeFeedback()), dark, navigation: true, scroll: true)
            try await capture("17-欢迎页", WelcomeView(done: {}), dark, scroll: true)
            try await capture("18-AI问诊开场", AiChatPage(openAccount: {}), dark, navigation: true, scroll: true)
            seedChat()
            try await capture("19-AI问诊对话与选项", AiChatPage(openAccount: {}), dark, navigation: true, scroll: true)
            try await capture("20-AI问诊选项确认", AiChatPage(captureOption: "有些干涩"), dark, navigation: true)
            try await capture("21-AI问诊同意弹窗", AiChatPage(captureConsent: true), dark, navigation: true)

            try await testShot("30-屏幕尺寸校准", "DRY_EYE", "Setup", dark, calibrated: false)
            for kind in ["DRY_EYE", "PRESBYOPIA", "STRABISMUS"] {
                try await testShot("31-选择被测者-" + kind, kind, kind == "DRY_EYE" ? "Profile" : "PROFILE", dark)
                let runtime = fixture(kind, kind == "DRY_EYE" ? "Profile" : "PROFILE")
                try await capture("32-测前快问-" + kind, SubPage(title: "测前快问") { PreTestCheckView(runtime: runtime) }, dark, navigation: true, scroll: true)
                for (tag, cm) in [("距离合适", 40.0), ("太近了", 24.0), ("太远了", 62.0)] {
                    let target = kind == "STRABISMUS" ? 33.0 : kind == "DRY_EYE" ? 35.0 : 40.0
                    try await testShot("33-测试准备-\(kind)-\(tag)", kind, kind == "DRY_EYE" ? "Setup" : "ENVIRONMENT", dark,
                        values: ["distanceCm": tag == "距离合适" ? target : cm, "targetDistanceCm": target], scroll: true)
                }
            }

            try await testShot("40-干眼-视标练习演示", "DRY_EYE", "PracticeGuide", dark)
            try await testShot("41-干眼-练习作答", "DRY_EYE", "Practice", dark)
            try await testShot("42-干眼-正式方法演示", "DRY_EYE", "FormalGuide", dark)
            try await testShot("43-干眼-倒计时", "DRY_EYE", "Countdown", dark, values: ["secondsLeft": 3])
            for phase in ["Natural", "Open"] {
                for (tag, cm) in [("距离合适", 35.0), ("太近了", 24.0), ("太远了", 62.0)] {
                    try await testShot("44-干眼-\(phase == "Natural" ? "自然眨眼" : "持续睁眼")-\(tag)", "DRY_EYE", phase, dark, values: ["distanceCm": cm])
                }
            }
            try await testShot("44a-干眼-睁眼转场", "DRY_EYE", "OpenCue", dark,
                values: ["instruction": ScreeningInstructions.shared.openTransition, "trialVisible": false])
            try await testShot("45-干眼-看不到人脸", "DRY_EYE", "Natural", dark, values: ["faceDetected": false, "distanceCm": 0, "trialVisible": false])
            try await testShot("46-干眼-异常暂停", "DRY_EYE", "Natural", dark,
                values: ["paused": true, "gateReady": false, "pauseReason": "距离太近，请把手机往远处移", "distanceCm": 24])
            try await testShot("47-干眼-暂停后可继续", "DRY_EYE", "Natural", dark,
                values: ["paused": true, "gateReady": true, "pauseReason": "距离已恢复，可以继续测试"])
            try await testShot("48-干眼-闭眼休息", "DRY_EYE", "Rest", dark, values: ["secondsLeft": 38, "progress": 0.36, "targetDistanceCm": 0])
            try await testShot("49-干眼-复测演示", "DRY_EYE", "FormalGuide", dark, values: ["afterRest": true])

            let nearGuide: [String: Any] = ["guidePending": true, "stepTitle": "近视力", "guideText": ScreeningInstructions.shared.nearCue]
            try await testShot("50-老视-戴镜确认", "PRESBYOPIA", "NEAR_VISION", dark,
                values: nearGuide.merging(["glassesCheck": true, "guideText": "请戴好近视眼镜", "glassesButton": "已戴好"], uniquingKeysWith: { _, b in b }))
            try await testShot("51-老视-近视力演示", "PRESBYOPIA", "NEAR_VISION", dark, values: nearGuide)
            try await testShot("52-老视-遮盖准备", "PRESBYOPIA", "NEAR_VISION", dark,
                values: ["nearAwaitingEyeReady": true, "monocularEye": "RIGHT", "presbyopiaCoverReady": false,
                         "presbyopiaCoverHint": "请遮住左眼，保持40cm"])
            try await testShot("52a-老视-建立基线", "PRESBYOPIA", "NEAR_VISION", dark,
                values: ["nearAwaitingEyeReady": true, "presbyopiaCoverReady": false, "presbyopiaCoverHint": "请露出双眼"])
            for eye in ["RIGHT", "LEFT", "BOTH"] {
                try await testShot("53-老视-近视力-" + eye, "PRESBYOPIA", "NEAR_VISION", dark, values: ["eye": eye])
            }
            for (tag, cm) in [("太近了", 24.0), ("太远了", 62.0)] {
                try await testShot("54-老视-近视力-" + tag, "PRESBYOPIA", "NEAR_VISION", dark, values: ["distanceCm": cm, "trialVisible": false])
            }
            try await testShot("55-老视-移近法演示", "PRESBYOPIA", "PUSH_UP", dark,
                values: ["guidePending": true, "stepTitle": ScreeningInstructions.shared.pushTitle, "guideText": ScreeningInstructions.shared.pushCue])
            try await testShot("56-老视-移近法准备", "PRESBYOPIA", "PUSH_UP", dark,
                values: ["pushRepeats": 2, "pushEye": "双眼", "eye": "BOTH", "pushStage": "READY",
                         "presbyopiaCoverHint": "请露出双眼，保持40cm", "distanceCm": 40])
            try await testShot("56a-老视-移近法距离不足", "PRESBYOPIA", "PUSH_UP", dark,
                values: ["pushRepeats": 2, "pushEye": "双眼", "eye": "BOTH", "pushStage": "READY", "presbyopiaCoverHint": "请露出双眼，保持40cm",
                         "distanceCm": 31])
            try await testShot("57-老视-移近法进行中", "PRESBYOPIA", "PUSH_UP", dark,
                values: ["pushRepeats": 2, "pushEye": "双眼", "eye": "BOTH", "pushStage": "APPROACH", "pushDone": 1, "pushStartCm": 40, "pushDistanceReady": true, "distanceCm": 29])
            try await testShot("57a-老视-移近法测不到距离", "PRESBYOPIA", "PUSH_UP", dark,
                values: ["pushRepeats": 2, "pushEye": "双眼", "eye": "BOTH", "pushStage": "APPROACH", "pushDone": 1, "pushStartCm": 40, "pushDistanceReady": false,
                         "distanceCm": 0, "faceDetected": false])
            try await testShot("57b-老视-移近法测距中断", "PRESBYOPIA", "PUSH_UP", dark,
                values: ["pushRepeats": 2, "pushEye": "双眼", "eye": "BOTH", "pushStage": "READY", "pushDone": 1, "pushDistanceRetry": true, "presbyopiaCoverHint": "请露出双眼，保持40cm"])
            for distance in [67, 50, 33] {
                try await testShot("58-老视-多距离视力-\(distance)厘米", "PRESBYOPIA", "DISTANCE_CURVE", dark,
                    values: ["targetDistanceCm": distance, "distanceCm": distance])
            }
            try await testShot("59-老视-正在移动到新距离", "PRESBYOPIA", "DISTANCE_CURVE", dark,
                values: ["targetDistanceCm": 33, "distanceMoveToCm": 33, "distanceCm": 50, "trialVisible": false])
            for distance in [50, 25] {
                try await testShot("60-老视-远近切换-\(distance)厘米", "PRESBYOPIA", "FLIPPER", dark,
                    values: ["targetDistanceCm": distance, "distanceCm": distance, "secondsLeft": 42])
            }

            try await testShot("70-眼位-注视方法演示", "STRABISMUS", "FIXATION", dark,
                values: ["guidePending": true, "stepTitle": "看近 · 8 秒", "guideText": "手机离眼约 33 cm。全程盯住中间的萤火虫，不要跟着上下两盏灯看。"])
            try await testShot("74-眼位-正式注视", "STRABISMUS", "FIXATION", dark)
            for (tag, cm) in [("太近了", 20.0), ("太远了", 52.0)] {
                try await testShot("75-眼位-注视-" + tag, "STRABISMUS", "FIXATION", dark, values: ["distanceCm": cm])
            }
            try await testShot("75a-眼位-等待距离恢复", "STRABISMUS", "FIXATION", dark,
                values: ["distanceCm": 45, "distanceZone": 1, "stabilityInterrupted": true, "instruction": "距离过远，请拿近一点"])
            try await testShot("75b-眼位-自动重测", "STRABISMUS", "FIXATION", dark,
                values: ["distanceCm": 33, "distanceZone": 0, "stabilityInterrupted": true, "instruction": "请保持稳定，即将自动重测"])
            try await testShot("75c-老视-多距离引导", "PRESBYOPIA", "DISTANCE_CURVE", dark,
                values: ["distanceCm": 52, "targetDistanceCm": 67, "guidePending": true, "stepTitle": "多距离视力",
                         "guideText": "双眼看 E 选方向，够不到可跳过 67 cm。"])
            try await testShot("76-眼位-看远准备", "STRABISMUS", "FAR_FIXATION", dark, values: ["guidePending": true, "stepTitle": "看远 · 8 秒", "guideText": ScreeningInstructions.shared.farTarget])
            try await testShot("76a-眼位-看远距离偏远", "STRABISMUS", "FAR_FIXATION", dark,
                values: ["guidePending": true, "stepTitle": "看远 · 8 秒", "guideText": ScreeningInstructions.shared.farTarget, "distanceCm": 38.52])
            try await testShot("77-眼位-看远计时", "STRABISMUS", "FAR_FIXATION", dark, values: ["farWaiting": false, "secondsLeft": 7])
            for selfCover in [false, true] {
                try await testShot("78-眼位-交替遮盖演示-\(selfCover ? "自行遮眼" : "协助者")", "STRABISMUS", "COVER", dark,
                    values: ["guidePending": true, "coverSelf": selfCover, "stepTitle": ScreeningInstructions.shared.coverTitle, "guideText": ScreeningInstructions.shared.coverCue])
            }
            let coverSteps = ScreeningInstructions.shared.coverActions
            for (index, action) in coverSteps.enumerated() {
                try await testShot("79-眼位-交替遮盖步骤\(index + 1)", "STRABISMUS", "COVER", dark,
                    values: ["coverDone": index + 1, "coverHolding": true, "coverCurrent": action.label, "coverNext": coverSteps[min(index + 1, coverSteps.count - 1)].label,
                             "coverPrompt": action.label, "coverHoldMs": action.holdMs, "coverRemainingMs": 650])
            }
            try await testShot("80-眼位-等待相机确认遮盖", "STRABISMUS", "COVER", dark, values: ["coverHolding": false, "coverNext": "遮右眼", "coverPrompt": "请自己遮住右眼"])
            try await testShot("81-眼位-追踪演示", "STRABISMUS", "PURSUIT", dark,
                values: ["guidePending": true, "stepTitle": "追踪移动目标", "guideText": "只用眼睛跟随移动的圆点，头和手机保持不动。"])
            try await testShot("82-眼位-追踪移动目标", "STRABISMUS", "PURSUIT", dark)
            try await testShot("83-测试中退出确认", "STRABISMUS", "FIXATION", dark, exitDialog: true)

            try await testShot("90-色觉-测前准备", "COLOR_VISION", "Setup", dark)
            try await testShot("91-色觉-示例图", "COLOR_VISION", "Demo", dark,
                values: ["plateId": "demo", "options": ["12", "17", "72", "看不出"], "demo": true])
            for plate in ["p1", "d1"] {
                try await testShot("92-色觉-检测图-" + plate, "COLOR_VISION", "Plates", dark,
                    values: ["plateId": plate, "options": ["8", "3", "6", "看不出"], "plateNumber": 1, "plateCount": 8])
            }
            for kind in ["DRY_EYE", "PRESBYOPIA", "STRABISMUS", "COLOR_VISION"] {
                let report = sampleReport(kind)
                var values: [String: Any] = ["report": report, "targetDistanceCm": 0, "canRest": kind == "DRY_EYE"]
                if kind == "PRESBYOPIA" { values["subjectId"] = "capture-self" }
                try await testShot("95-结果报告-" + kind, kind, kind == "STRABISMUS" || kind == "PRESBYOPIA" ? "RESULT" : "Result", dark,
                    values: values, scroll: true)
            }
            let largeText = fixture("PRESBYOPIA", "RESULT", ["report": sampleReport("PRESBYOPIA"), "subjectId": "capture-self"])
            try await capture("95a-结果报告-小屏大字", EyeTestView(captureKind: "PRESBYOPIA", snapshot: largeText.state)
                .frame(maxWidth: 320).environment(\.dynamicTypeSize, .accessibility1), dark, scroll: true)
            let invalid: [String: Any] = [
                "valid": false, "level": "UNKNOWN", "dataStatus": "需要重测", "title": "这次没能看清眼位",
                "advice": "请正对手机，保持双眼清晰可见后再测。", "footnote": "截图示例，仅供展示。",
                "userSections": [["title": "本次结果", "rows": [["label": "", "value": "这次没能看清眼位"]]]]
            ]
            try await testShot("96-结果报告-无效数据", "STRABISMUS", "RESULT", dark, values: ["report": invalid, "targetDistanceCm": 0], scroll: true)
            try await capture("97-本次数据明细", ResultReportView.captureData(sampleReport("PRESBYOPIA")), dark, navigation: true, scroll: true)
            try await capture("98-测试内设置", SystemSettingsPage(voice: EyeVoice(), feedback: EyeFeedback(), inTest: true), dark, navigation: true, scroll: true)
        }
        let data = try JSONSerialization.data(withJSONObject: ["platform": "iPhone Simulator", "system": UIDevice.current.systemVersion,
            "fixtureData": true, "screenshots": rows], options: [.prettyPrinted, .sortedKeys])
        try data.write(to: root.appendingPathComponent("截图清单.json"))
        XCTAssertTrue(rows.contains { ($0["page"] as? String)?.contains("太近了") == true })
        XCTAssertTrue(rows.contains { ($0["page"] as? String)?.contains("太远了") == true })
        XCTAssertGreaterThan(rows.count, 150)
    }

    private func testShot(_ name: String, _ kind: String, _ phase: String, _ dark: Bool,
                          values: [String: Any] = [:], calibrated: Bool = true, exitDialog: Bool = false, scroll: Bool = false) async throws {
        let runtime = fixture(kind, phase, values)
        try await capture(name, EyeTestView(captureKind: kind, snapshot: runtime.state, calibrated: calibrated, exitDialog: exitDialog), dark, scroll: scroll)
    }

    private func fixture(_ kind: String, _ phase: String, _ values: [String: Any] = [:]) -> EyeRuntime {
        let runtime = EyeRuntime(kind: kind)
        runtime.controller.selectTest(name: kind)
        let target = kind == "COLOR_VISION" ? 0.0 : kind == "STRABISMUS" ? 33.0 : kind == "DRY_EYE" ? 35.0 : 40.0
        runtime.state = ["phase": phase, "title": ["DRY_EYE":"干眼自测", "PRESBYOPIA":"老视自测", "STRABISMUS":"眼位自测", "COLOR_VISION":"色觉自测"][kind]!,
            "instruction": "保持头和手机稳定，按提示完成测试", "distanceCm": target, "targetDistanceCm": target, "distanceToleranceCm": 5.0,
            "faceDetected": true, "gateReady": true, "trialVisible": true, "trialId": 1, "direction": 0, "optotypePx": 42.0,
            "secondsLeft": phase == "Open" ? 12 : 18, "naturalSeconds": 30, "overallProgress": 0.35, "remainingText": "剩余约 2 分钟",
            "presbyopiaCoverReady": true, "eye": "RIGHT", "pushEye": "右眼", "pushStage": "APPROACH", "targetX": 0.5, "targetY": 0.5,
            "targetDiameterMm": 8, "farTargetM": 6, "subjectId": "capture-self", "subjectName": "示例用户"]
        // 与核心快照一致：选人、结果、休息和不采集距离的阶段不额外塞入距离条。
        if ["Profile", "PROFILE", "Result", "RESULT"].contains(phase) {
            runtime.state.removeValue(forKey: "overallProgress")
            runtime.state.removeValue(forKey: "subjectId")
            runtime.state["targetDistanceCm"] = 0
        }
        if kind == "DRY_EYE" && !["Setup", "PracticeGuide", "FormalGuide", "Countdown", "Practice", "Natural", "OpenCue", "Open"].contains(phase) {
            runtime.state["targetDistanceCm"] = 0
        }
        runtime.state.merge(values, uniquingKeysWith: { _, new in new })
        if kind == "STRABISMUS" {
            runtime.state["distanceToleranceCm"] = 3.0
            let guide = runtime.bool("guidePending") && ["FIXATION", "FAR_FIXATION", "COVER", "PURSUIT"].contains(phase)
            runtime.state["alignmentDistanceRequired"] = phase == "ENVIRONMENT" || guide || runtime.bool("farWaiting")
            let cm = runtime.number("distanceCm")
            let seen = runtime.bool("faceDetected") && cm > 0
            runtime.state["alignmentDistanceReady"] = seen && abs(cm - target) <= 3
            runtime.state["alignmentDistanceCue"] = !seen ? "请正对手机" : runtime.bool("alignmentDistanceReady") ? "距离合适" :
                (cm > target ? "手机拿近至\(Int(target))cm" : "手机拿远至\(Int(target))cm")
        }
        if kind == "PRESBYOPIA" { runtime.state["distanceToleranceCm"] = 4.0 }
        if phase == "PUSH_UP" && runtime.string("pushStage") == "APPROACH" && !runtime.bool("guidePending") { runtime.state["targetDistanceCm"] = 0 }
        let current = runtime.number("distanceCm")
        let goal = runtime.number("targetDistanceCm")
        let minimum = phase == "PUSH_UP"
        runtime.state["minimumOnly"] = minimum
        runtime.state["canSkipCurve67"] = phase == "DISTANCE_CURVE" && goal == 67
        runtime.state["distanceLabel"] = DistanceGuide.shared.label(cm: Float(current))
        runtime.state["distancePosition"] = DistanceGuide.shared.position(cm: Float(current), target: Float(goal),
            tolerance: Float(runtime.number("distanceToleranceCm")), minimumOnly: minimum)
        let inRange = current > 0 && goal > 0 && (minimum ? current >= goal : abs(current - goal) <= runtime.number("distanceToleranceCm"))
        runtime.state["distanceInRange"] = runtime.bool("faceDetected") && inRange
        if kind == "DRY_EYE" && (phase == "Setup" || phase == "FormalGuide") {
            runtime.state["gateReady"] = runtime.bool("distanceInRange")
        }
        return runtime
    }

    private func capture<V: View>(_ name: String, _ view: V, _ dark: Bool, navigation: Bool = false, scroll: Bool = false) async throws {
        let theme = dark ? "深色" : "浅色"
        let directory = root.appendingPathComponent(theme, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let content = Group {
            if navigation { NavigationStack { view } } else { view }
        }.tint(EyeStyle.primary).foregroundStyle(EyeStyle.text)
            .background(EyeStyle.background.ignoresSafeArea()).scrollIndicators(.hidden)
            .environment(\.colorScheme, dark ? .dark : .light)
            .transaction { $0.disablesAnimations = true }
        let host = UIHostingController(rootView: content)
        window.rootViewController = host
        window.makeKeyAndVisible()
        host.view.setNeedsLayout(); host.view.layoutIfNeeded()
        try await Task.sleep(nanoseconds: 450_000_000)
        if let scroller = scrollViews(host.view).filter({ $0.bounds.height > 200 }).max(by: { $0.contentSize.height < $1.contentSize.height }) {
            scroller.setContentOffset(CGPoint(x: 0, y: -scroller.adjustedContentInset.top), animated: false)
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        try save(name, theme, directory, offset: 0)
        if scroll, let scroller = scrollViews(host.view).filter({ $0.bounds.height > 200 && $0.contentSize.height > $0.bounds.height + 100 })
            .max(by: { $0.contentSize.height < $1.contentSize.height }) {
            let bottom = max(0, scroller.contentSize.height - scroller.bounds.height + scroller.adjustedContentInset.bottom)
            let step = scroller.bounds.height * 0.82
            var index = 1
            var y = min(step, bottom)
            while y > 0, index <= 4 {
                scroller.setContentOffset(CGPoint(x: 0, y: y), animated: false)
                try await Task.sleep(nanoseconds: 150_000_000)
                try save(name + "-下滚\(index)", theme, directory, offset: y)
                if y >= bottom { break }
                y = min(y + step, bottom); index += 1
            }
        }
    }

    private func save(_ name: String, _ theme: String, _ directory: URL, offset: CGFloat) throws {
        let renderer = UIGraphicsImageRenderer(bounds: window.bounds)
        let image = renderer.image { _ in window.drawHierarchy(in: window.bounds, afterScreenUpdates: true) }
        let data = try XCTUnwrap(image.pngData())
        XCTAssertGreaterThan(data.count, 5000, "页面不能为空白：" + name)
        let filename = name + ".png"
        try data.write(to: directory.appendingPathComponent(filename))
        rows.append(["page": name, "theme": theme, "file": theme + "/" + filename,
                     "width": image.cgImage!.width, "height": image.cgImage!.height, "scrollOffset": Double(offset)])
    }

    private func scrollViews(_ view: UIView) -> [UIScrollView] {
        ((view as? UIScrollView).map { [$0] } ?? []) + view.subviews.flatMap { scrollViews($0) }
    }

    private func seedHome() {
        var report = CareReport()
        report.loaded = true; report.level = "LOW"; report.score = 8; report.label = "轻松"; report.mood = "HAPPY"
        report.headline = "今天保持着不错的用眼节奏"; report.checkedInToday = true; report.checkInDays = 5
        report.signals = [.init(id: "blink", group: "BASIC", label: "眨眼频率", value: "18 次/分", status: "NORMAL", note: ""),
                         .init(id: "distance", group: "BASIC", label: "平均距离", value: "39 cm", status: "NORMAL", note: ""),
                         .init(id: "light", group: "BASIC", label: "环境光", value: "适宜", status: "NORMAL", note: ""),
                         .init(id: "screen", group: "BASIC", label: "今日用屏", value: "2 小时 18 分", status: "NORMAL", note: "")]
        // 当前首页按 ISO 周和 yyyy-MM-dd 匹配趋势，示例日期须遵循同一契约。
        var calendar = Calendar(identifier: .iso8601); calendar.timeZone = .current
        let monday = calendar.dateInterval(of: .weekOfYear, for: Date())!.start
        let formatter = DateFormatter(); formatter.dateFormat = "yyyy-MM-dd"
        report.days = (0..<7).map { offset in
            let date = calendar.date(byAdding: .day, value: offset, to: monday)!
            return .init(id: formatter.string(from: date), label: "\(calendar.component(.day, from: date))日",
                         blinksPerMinute: Double(15 + offset), score: 8 + offset * 3, screenMinutes: 90 + offset * 8)
        }
        EyeCareStore.shared.capture(report)
    }

    private func seedChat() {
        let messages: [[String: Any]] = [["role": "assistant", "text": "你好，我是爱科。最近看屏幕后，眼睛有什么感受？"],
            ["role": "user", "text": "下午用电脑久了，会有些干涩。"],
            ["role": "assistant", "text": "我记下了，我们再了解一下最近的用眼情况。",
             "question": ["prompt": "这种感受大约持续多久了？", "options": ["今天才有", "最近几天", "一周以上", "不太确定"]]]]
        CloudModel.shared.capture(state: ["configured": true, "signedIn": true, "email": "demo@example.com"], chat: ["state": "ready", "messages": messages, "sending": false])
    }

    /// 只用于检查排版和状态显示，数值不参与风险计算。
    private func sampleReport(_ kind: String) -> [String: Any] {
        let level: String, title: String, advice: String
        let readings: [[String: String]]
        switch kind {
        case "DRY_EYE":
            level = "MEDIUM"
            title = "干眼评估：中风险"
            advice = "如不适持续或加重，请到眼科检查。"
            readings = [
                ["label": "眨眼频率", "value": "26 次/分", "status": "ABNORMAL", "verdict": "偏高"],
                ["label": "最长睁眼时间", "value": "12 秒", "status": "NORMAL", "verdict": "正常"],
                ["label": "自然眨眼时视力", "value": "稳定", "status": "NORMAL", "verdict": "正常"]
            ]
        case "PRESBYOPIA":
            level = "HIGH"
            title = "老视评估：高风险"
            advice = "建议到眼科验光，评估是否需要老花镜。"
            readings = [
                ["label": "右眼近视力", "value": "0.3", "status": "ABNORMAL", "verdict": "偏低"],
                ["label": "右眼最近看清距离", "value": "42.5 cm", "status": "ABNORMAL", "verdict": "调焦偏弱"],
                ["label": "左眼近视力", "value": "0.8", "status": "NORMAL", "verdict": "正常"]
            ]
        case "STRABISMUS":
            level = "UNCERTAIN"
            title = "斜视评估：低风险"
            advice = "建议在光线均匀处再测一次。"
            readings = [
                ["label": "看近水平偏斜", "value": "10.5 Δ", "status": "UNCERTAIN", "verdict": "待确认", "note": "两次结果不一致"],
                ["label": "看远水平偏斜", "value": "0.4 Δ", "status": "NORMAL", "verdict": "正常"],
                ["label": "移开遮盖后眼动", "value": "—", "status": "UNAVAILABLE", "verdict": "未测到"]
            ]
        default:
            level = "LOW"
            title = "红绿色觉未见明显异常"
            advice = "请定期关注眼睛的变化。"
            readings = [
                ["label": "红色觉图", "value": "答对 4/4", "status": "NORMAL", "verdict": "正常"],
                ["label": "绿色觉图", "value": "答对 4/4", "status": "NORMAL", "verdict": "正常"]
            ]
        }
        let rows = readings.map { item -> [String: String] in
            let value = item["value"] ?? "—"
            let verdict = item["verdict"] ?? ""
            return ["label": item["label"] ?? "", "value": value == "—" ? verdict : value + " · " + verdict]
        }
        return ["valid": true, "level": level, "title": title, "advice": advice, "readings": readings,
                "dataStatus": level == "UNCERTAIN" ? "结果待确认" : "自测完成",
                "footnote": "截图示例，仅供展示。", "userSections": [["title": "测试指标", "rows": rows]]]
    }

    func testReportUsesSharedReadingsAndUserSections() async throws {
        var value = sampleReport("PRESBYOPIA")
        value["sections"] = [["title": "旧版数据", "rows": [["label": "项目", "value": "旧版内容"]]]]
        let model = try XCTUnwrap(ReportModel(value))
        XCTAssertEqual(model.readings.map(\.label), ["右眼近视力", "右眼最近看清距离", "左眼近视力"])
        XCTAssertEqual(model.attentionCount, 2)
        XCTAssertEqual(model.userSections.map(\.title), ["测试指标"])
        let uncertain = try XCTUnwrap(ReportModel(sampleReport("STRABISMUS")))
        XCTAssertEqual(uncertain.attentionCount, 0)
        XCTAssertEqual(uncertain.readings.first?.value, "10.5 Δ")
        XCTAssertEqual(uncertain.readings.first?.note, "两次结果不一致")
        XCTAssertEqual(uncertain.readings.last?.verdict, "未测到")
        value["valid"] = false
        value["userSections"] = []
        let invalid = try XCTUnwrap(ReportModel(value))
        XCTAssertTrue(invalid.readings.isEmpty)
        XCTAssertTrue(invalid.userSections.isEmpty)
        value["hasPartialReadings"] = true
        value["problems"] = ["左眼移近测距中断"]
        let partial = try XCTUnwrap(ReportModel(value))
        XCTAssertFalse(partial.valid)
        XCTAssertEqual(partial.readings.first?.label, "右眼近视力")
        XCTAssertEqual(partial.problems, ["左眼移近测距中断"])
        XCTAssertEqual(partial.readings.first?.rounds, [])
        value["readings"] = [["label": "左眼移近记录", "value": "31.0、31.0 cm", "verdict": "已测得",
                              "rounds": ["31.0 cm", "31.0 cm"]]]
        XCTAssertEqual(ReportModel(value)?.readings.first?.rounds, ["31.0 cm", "31.0 cm"])
        value.removeValue(forKey: "userSections")
        XCTAssertEqual(ReportModel(value)?.userSections.first?.title, "旧版数据")
    }
}
#endif
