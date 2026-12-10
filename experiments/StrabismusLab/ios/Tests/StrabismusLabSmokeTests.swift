import EyeScreening
import XCTest
@testable import StrabismusLab

final class StrabismusLabSmokeTests: XCTestCase {
    func testResearchRadiusDefaultIs080() {
        XCTAssertEqual(ScreenPointOptics.shared.RESEARCH_SEARCH_RADIUS, 0.80, accuracy: 0.0001)
        let cfg = LabProtocolConfig(
            subjectId: "IOS-TEST",
            glassesState: "裸眼",
            lightingCondition: "室内",
            clinicalNote: "",
            codingScheme: .mSequence,
            searchRadiusFraction: 0.80,
            chipDurationMs: 125,
            stimulusDiameterMm: 32.0,
            fixationDotDiameterMm: 2.8,
            nearDurationSec: 8,
            farDurationSec: 8,
            pursuitDurationSec: 9,
            includeNear: true,
            includeFar: false,
            includeCover: true,
            includePursuit: false,
            lightOffsetXMm: 7.3,
            lightOffsetYMm: 27.0,
            targetDistanceCm: 25.0,
            distanceToleranceCm: 3.0,
            autoStartWhenReady: false,
            reactionBufferMs: 500
        )
        XCTAssertEqual(cfg.searchRadiusFraction, 0.80, accuracy: 0.0001)
        XCTAssertEqual(cfg.targetDistanceCm, 25.0, accuracy: 0.0001)
        XCTAssertEqual(cfg.stimulusDiameterMm, 32.0, accuracy: 0.0001)
        XCTAssertEqual(cfg.fixationDotDiameterMm, 2.8, accuracy: 0.0001)
        XCTAssertEqual(cfg.lightOffsetYMm, 27.0, accuracy: 0.0001)
        XCTAssertFalse(cfg.autoStartWhenReady)
        XCTAssertEqual(cfg.reactionBufferMs, 500)
        XCTAssertEqual(cfg.activeStages.count, 2)
        XCTAssertEqual(cfg.withPreset(preset: .fullLab).activeStages.count, 4)
        XCTAssertEqual(StrabismusLabStore.defaultLightOffsetXMm(for: "iPhone15,2"), 7.3, accuracy: 0.01)
        XCTAssertEqual(StrabismusLabStore.defaultLightOffsetXMm(for: "iPhone14,2"), 0.0, accuracy: 0.01)
    }

    func testDatasetDistanceSupervisorArmingAndAbort() {
        var sup = DatasetDistanceSupervisor(targetCm: 25.0, toleranceCm: 2.0, armHoldMs: 600, maxOutOfRangeFrames: 2)

        // 超出 ±2 cm 时不能开始
        let far = sup.evaluateArming(faceDetected: true, rawDistanceCm: 28.2, nowMs: 1000)
        if case .waiting(_, let inRange, let progress, _) = far {
            XCTAssertFalse(inRange)
            XCTAssertEqual(progress, 0.0, accuracy: 0.001)
        } else {
            XCTFail("距离越界时不应允许开始")
        }

        // 进入 25±2 cm 并稳定保持 >= 600 ms 后自动放行
        _ = sup.evaluateArming(faceDetected: true, rawDistanceCm: 25.4, nowMs: 2000)
        _ = sup.evaluateArming(faceDetected: true, rawDistanceCm: 25.2, nowMs: 2300)
        let ready = sup.evaluateArming(faceDetected: true, rawDistanceCm: 25.1, nowMs: 2650)
        if case .readyToStart(let dist) = ready {
            XCTAssertTrue(abs(dist - 25.0) <= 2.0)
        } else {
            XCTFail("稳定 600ms 后应自动进入录制")
        }

        // 采集中单帧毛刺不应误中断，连续偏离超过 2 cm 必须触发中断重来
        sup.beginRecordingWindow()
        let singleSpike = sup.evaluateRecording(faceDetected: true, rawDistanceCm: 27.6)
        if case .abort = singleSpike {
            XCTFail("单帧轻微跳动不应立即误中断")
        }
        _ = sup.evaluateRecording(faceDetected: true, rawDistanceCm: 27.8)
        let aborted = sup.evaluateRecording(faceDetected: true, rawDistanceCm: 28.0)
        if case .abort = aborted {
            // expected
        } else {
            XCTFail("采集中连续偏离超过 2 cm 必须触发中断重来")
        }
    }

    func testDatasetZipArchiveProducesValidZipHeader() throws {
        let fm = FileManager.default
        let tmp = fm.temporaryDirectory.appendingPathComponent("StrabismusZipTest_\(UUID().uuidString)", isDirectory: true)
        let sampleDir = tmp.appendingPathComponent("SUBJ-001_25cm_bare", isDirectory: true)
        try fm.createDirectory(at: sampleDir, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: tmp) }

        try "{\"ok\":true}\n".write(to: sampleDir.appendingPathComponent("dataset_meta.json"), atomically: true, encoding: .utf8)
        let zipURL = tmp.appendingPathComponent("out.zip")
        let entries = StrabismusDatasetArchive.collectEntries(from: [sampleDir], rootFolderName: "StrabismusDataset")
        try StrabismusDatasetArchive.writeZip(entries: entries, to: zipURL)

        let data = try Data(contentsOf: zipURL)
        XCTAssertTrue(data.count > 40)
        // ZIP Local File Header signature: PK\x03\x04
        XCTAssertEqual(Array(data.prefix(4)), [0x50, 0x4B, 0x03, 0x04])
    }

    func testSymmetricDualPositionSlotMapMatchesKmpMSequenceAndIsBalanced() throws {
        let slots = DatasetDualPositionMode.perOnChipSlotMap
        XCTAssertEqual(slots.count, 64)
        // 与共享 KMP StimulusCodeV8.bits 逐位对齐（0=OFF, 1/2=ON）
        let kmpBits = StimulusCodeV8.shared.bits
        for i in 0..<64 {
            let bit = kmpBits.get(index: Int32(i))
            if bit > 0 {
                XCTAssertTrue(slots[i] == 1 || slots[i] == 2, "chip \(i) 应为 ON 槽位")
            } else {
                XCTAssertEqual(slots[i], 0, "chip \(i) 应为 OFF")
            }
        }
        // 全程及前后半程均严格 16/16 与 8/8 均衡
        XCTAssertEqual(slots.filter { $0 == 0 }.count, 32)
        XCTAssertEqual(slots.filter { $0 == 1 }.count, 16)
        XCTAssertEqual(slots.filter { $0 == 2 }.count, 16)
        XCTAssertEqual(slots.prefix(32).filter { $0 == 1 }.count, 8)
        XCTAssertEqual(slots.prefix(32).filter { $0 == 2 }.count, 8)
        XCTAssertEqual(slots.suffix(32).filter { $0 == 1 }.count, 8)
        XCTAssertEqual(slots.suffix(32).filter { $0 == 2 }.count, 8)

        // 向后兼容旧版 4s/4s DualPositionPilotMeta JSON 解码
        let legacyJson = """
        {"enabled":true,"axis":"VERTICAL","deltaYMm":40.0,"upperOffsetYMm":27.0,"lowerOffsetYMm":67.0,"switchElapsedMs":4000,"switchHostTimeMs":123456}
        """
        let decoded = try JSONDecoder().decode(DatasetSampleMeta.DualPositionPilotMeta.self, from: Data(legacyJson.utf8))
        XCTAssertTrue(decoded.enabled)
        XCTAssertEqual(decoded.deltaYMm, 40.0, accuracy: 0.001)
        XCTAssertNil(decoded.mode)
        XCTAssertNil(decoded.chipSlotMap)
    }

    func testEccentricRulerTargetsAndMetaRoundTrip() throws {
        // 9 档偏心注视标尺：0Δ + L10/L20/L30/L40 + R10/R20/R30/R40（33 cm 对应每 10Δ = 3.3 cm）
        XCTAssertEqual(DatasetRulerTarget.allCases.count, 9)
        XCTAssertEqual(DatasetRulerTarget.center0.nominalPd, 0)
        XCTAssertEqual(DatasetRulerTarget.center0.offsetXCm, 0.0, accuracy: 0.001)
        XCTAssertEqual(DatasetRulerTarget.left10.nominalPd, -10)
        XCTAssertEqual(DatasetRulerTarget.left10.offsetXCm, -3.3, accuracy: 0.001)
        XCTAssertEqual(DatasetRulerTarget.right40.nominalPd, 40)
        XCTAssertEqual(DatasetRulerTarget.right40.offsetXCm, 13.2, accuracy: 0.001)

        let meta = DatasetSampleMeta.EccentricRulerMeta(
            enabled: true,
            targetId: DatasetRulerTarget.left20.rawValue,
            nominalPd: DatasetRulerTarget.left20.nominalPd,
            offsetXCm: DatasetRulerTarget.left20.offsetXCm,
            stripWidthMm: StrabismusLabStore.datasetRulerStripWidthMm,
            stripMount: "SCREEN_FRONT",
            depthExtraCm: 0.0,
            meanYawDeg: -0.4,
            maxAbsYawDeg: 1.8
        )
        let encoded = try JSONEncoder().encode(meta)
        let decoded = try JSONDecoder().decode(DatasetSampleMeta.EccentricRulerMeta.self, from: encoded)
        XCTAssertTrue(decoded.enabled)
        XCTAssertEqual(decoded.targetId, "L20")
        XCTAssertEqual(decoded.nominalPd, -20)
        XCTAssertEqual(decoded.stripWidthMm, 10.0, accuracy: 0.001)
        XCTAssertEqual(decoded.depthExtraCm, 0.0, accuracy: 0.001)
    }
}
