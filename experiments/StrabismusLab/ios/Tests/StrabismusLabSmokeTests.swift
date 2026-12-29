import EyeScreening
import XCTest
@testable import StrabismusLab

final class StrabismusLabSmokeTests: XCTestCase {
    func testMatchedProbeAndFixedVsAlternating() throws {
        XCTAssertEqual(ProbeSchedule.durationMs, 2000)
        XCTAssertNil(ProbeSchedule.step(at: -1))
        XCTAssertNil(ProbeSchedule.step(at: 2000))
        XCTAssertEqual((0..<8).compactMap { ProbeSchedule.step(at: Int64($0 * 250)) }, Array(0..<8))
        XCTAssertEqual(ProbeSchedule.slots, [0, 1, 0, 2, 0, 2, 0, 1])
        for lamp in InternalLamp.allCases where lamp != .spatial {
            let table = lamp.slotMap
            XCTAssertEqual(table.count, 64)
            XCTAssertEqual(table.filter { $0 != 0 }.count, 32)
            XCTAssertEqual(table.map { $0 != 0 }, DatasetDualPositionMode.perOnChipSlotMap.map { $0 != 0 })
            XCTAssertEqual(table.filter { $0 == 1 }.count, lamp == .upper ? 32 : (lamp == .lower ? 0 : 16))
        }
        for first in [true, false] {
            var trial = InternalTrial(mode: .paired, lamp: .lower, fixedFirst: first)
            let group = trial.groupId
            XCTAssertEqual(trial.lamp, first ? .lower : .alternating)
            trial.attempt += 1
            XCTAssertTrue(trial.hasNext)
            trial.advance()
            XCTAssertFalse(trial.hasNext)
            XCTAssertEqual(trial.attempt, 1)
            XCTAssertEqual(trial.groupId, group)
            XCTAssertEqual(trial.lamp, first ? .alternating : .lower)
            XCTAssertEqual(try JSONDecoder().decode(InternalTrial.self, from: JSONEncoder().encode(trial)), trial)
        }
    }

    func testDistancePromptsSuppressJitterAndRepeats() {
        var voice = DistancePrompter()
        XCTAssertNil(voice.prompt(distance: 25, target: 33, inRange: false, nowMs: 2900))
        XCTAssertNil(voice.prompt(distance: 42, target: 33, inRange: false, nowMs: 3200))
        XCTAssertEqual(voice.prompt(distance: 40, target: 33, inRange: false, nowMs: 3800), "手机靠近一点")
        XCTAssertNil(voice.prompt(distance: 41, target: 33, inRange: false, nowMs: 4000))
        XCTAssertNil(voice.prompt(distance: 33, target: 33, inRange: true, nowMs: 8000))
    }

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
            reactionBufferMs: 500,
            stimulusLayout: .point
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
        // 从带遮盖的自定义协议进入全屏实验，编辑编号和矫正方式后仍应保持独立模式。
        let full = StrabismusLabStore.fullScreenConfig(cfg)
        let edited = copyConfig(full, subjectId: "FS-TEST", glassesState: "框架眼镜")
        XCTAssertEqual(edited.stimulusLayout, .fullScreenCoded)
        XCTAssertEqual(edited.stimulusLayout.protocolId, "FULLSCREEN-CODED-3X2-V1")
        XCTAssertEqual(edited.codingScheme, .mSequence)
        XCTAssertEqual(edited.activeStages.count, 1)
        XCTAssertTrue(edited.includeNear)
        XCTAssertFalse(edited.includeCover)
        XCTAssertFalse(edited.autoStartWhenReady)
        XCTAssertEqual(edited.targetDistanceCm, 33)
        XCTAssertEqual(edited.distanceToleranceCm, 3)
        XCTAssertEqual(edited.reactionBufferMs, 500)
        XCTAssertEqual(edited.nearDurationSec, 8)
        XCTAssertEqual(edited.chipDurationMs, 125)
        XCTAssertEqual(cfg.stimulusLayout, .point)
        XCTAssertTrue(cfg.includeCover)
        XCTAssertEqual(LabExportFormat.eyePatchesJsonl.fileName, "eye_patches.jsonl")
        XCTAssertEqual(LabExportFormat.captureStatusJson.fileName, "capture_status.json")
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

    func testFullScreenSessionArchiveKeepsIncompleteRows() throws {
        let fm = FileManager.default
        let tmp = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? fm.removeItem(at: tmp) }
        let dir = tmp.appendingPathComponent("FS-TEST", isDirectory: true)
        let journal = LabEyeJournal(directory: dir)
        journal.append(#"{"engineFrameIndex":1,"left":null,"right":null}"#)
        XCTAssertTrue(journal.finish().ok)
        let inputs: [LabExportFormat] = [.summaryJson, .displayEventsJsonl, .framesJsonl, .framesCsv, .captureStatusJson]
        for input in inputs {
            try Data().write(to: dir.appendingPathComponent(input.fileName))
        }
        let entries = StrabismusDatasetArchive.collectEntries(from: [dir], rootFolderName: "")
        let names = (inputs + [.eyePatchesJsonl]).map { "FS-TEST/" + $0.fileName }
        XCTAssertEqual(Set(entries.map { $0.relativePath }), Set(names))
        let output = tmp.appendingPathComponent("FullScreen_FS-TEST.zip")
        try StrabismusDatasetArchive.writeZip(entries: entries, to: output)
        let zip = try Data(contentsOf: output)
        XCTAssertNotNil(zip.range(of: Data(#""left":null,"right":null"#.utf8)))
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

    func testBenchtopPhase0AndPhase47SlotMapsAndEqualEnergySingleLamp() throws {
        // 1) 现行 Phase 0 与 EXP-037 候选 Phase 47 必须逐位精确匹配冻结规范
        let p0Str = BenchtopCodingSchedule.phase0DualSlotMap.map(String.init).joined()
        let p47Str = BenchtopCodingSchedule.phase47DualSlotMap.map(String.init).joined()
        XCTAssertEqual(p0Str, "1212120000010000210002010021210200012100200102102120120012010200")
        XCTAssertEqual(p47Str, "1200010200121201000212001002012012102100210201021212100000200000")

        // 2) Phase 0 与 Phase 47 均满足前后半程严格 8+8 均衡、局部计数界 <= 1
        for slots in [BenchtopCodingSchedule.phase0DualSlotMap, BenchtopCodingSchedule.phase47DualSlotMap] {
            XCTAssertEqual(slots.count, 64)
            XCTAssertEqual(slots.filter { $0 == 0 }.count, 32)
            XCTAssertEqual(slots.filter { $0 == 1 }.count, 16)
            XCTAssertEqual(slots.filter { $0 == 2 }.count, 16)
            XCTAssertEqual(slots.prefix(32).filter { $0 == 1 }.count, 8)
            XCTAssertEqual(slots.prefix(32).filter { $0 == 2 }.count, 8)
            XCTAssertEqual(slots.suffix(32).filter { $0 == 1 }.count, 8)
            XCTAssertEqual(slots.suffix(32).filter { $0 == 2 }.count, 8)
            var runSum = 0
            var minPref = 0
            var maxPref = 0
            for s in slots {
                if s == 1 { runSum += 1 }
                else if s == 2 { runSum -= 1 }
                minPref = min(minPref, runSum)
                maxPref = max(maxPref, runSum)
            }
            XCTAssertLessThanOrEqual(maxPref - minPref, 1)
        }

        // 3) 单灯布局与双灯布局严格等总光量（均为 32 ON 码元），无编码常亮为 64 格全亮
        let singleP47 = BenchtopCodingSchedule.phase47.slotMap(for: .fixedCenter)
        XCTAssertEqual(singleP47.filter { $0 == 1 }.count, 32)
        XCTAssertEqual(singleP47.filter { $0 == 2 }.count, 0)
        let steady = BenchtopCodingSchedule.uncodedSteady.slotMap(for: .fixedCenter)
        XCTAssertEqual(steady.filter { $0 == 1 }.count, 64)
    }

    func testBenchtopIndependentCoordinatesAndMetaRoundTrip() throws {
        // 独立固视锚点始终固定在 (cameraOffsetXMm, 47.0 mm)，不随固定上/下/中心或双灯方向偏移（纯静态函数零相机副作用）
        let expectedFixX = 7.3
        let expectedFixY = StrabismusLabStore.benchtopFixationCenterYMm
        for layout in BenchtopLightLayout.allCases {
            let g = StrabismusLabStore.computeBenchtopGeometry(
                layout: layout,
                aperture: .d24_b39,
                cameraOffsetXMm: expectedFixX,
                screenWidthPt: 393.0
            )
            XCTAssertEqual(g.fixX, expectedFixX, accuracy: 1e-6)
            XCTAssertEqual(g.fixY, expectedFixY, accuracy: 1e-6)
            if layout.isDual {
                let baseline = hypot(g.deltaX, g.deltaY)
                XCTAssertEqual(baseline, 39.0, accuracy: 0.05, "Ø24/39mm 下 \(layout.rawValue) 应无裁切达到严格 39mm 等基线")
            } else {
                XCTAssertEqual(g.pos1X, g.pos2X, accuracy: 1e-6)
                XCTAssertEqual(g.pos1Y, g.pos2Y, accuracy: 1e-6)
            }
        }

        // 等光量亮度缩放验证：Ø32 匹配 Ø24 -> 线性增益 (24/32)^2 = 0.5625
        let flux = StrabismusLabStore.computeBenchtopEqualFlux(diameterMm: 32.0, equalFluxToD24: true)
        XCTAssertEqual(flux.linearGain, 0.5625, accuracy: 1e-6)
        XCTAssertEqual(flux.peakWhite, pow(0.5625, 1.0 / 2.2), accuracy: 1e-5)

        // BenchtopExperimentMeta JSON 往返与旧归档可选字段兼容
        let btMeta = DatasetSampleMeta.BenchtopExperimentMeta(
            enabled: true,
            protocolVersion: "benchtop-v1.1.0",
            layout: BenchtopLightLayout.dualDiagPos45.rawValue,
            isDualPosition: true,
            codingSchedule: BenchtopCodingSchedule.phase47.rawValue,
            aperturePreset: BenchtopAperturePreset.d24_b39.rawValue,
            diameterMm: 24.0,
            requestedBaselineMm: 39.0,
            actualBaselineMm: 39.0,
            equalFluxScaledToD24: false,
            equalFluxLinearGain: 1.0,
            renderedPeakWhite: 1.0,
            totalOnChips: 32,
            chipSlotMap: BenchtopCodingSchedule.phase47DualSlotMap,
            cameraOffsetXMm: 7.3,
            pos1OffsetXMm: 21.089,
            pos1OffsetYMm: 33.211,
            pos2OffsetXMm: -6.489,
            pos2OffsetYMm: 60.789,
            fixationOffsetXMm: 7.3,
            fixationOffsetYMm: 47.0,
            screenWidthPt: 393.0,
            screenHeightPt: 852.0,
            ptPerMm: 6.05,
            allowNoFace: true,
            targetType: BenchtopTargetType.phantomBinocular.rawValue,
            opticalProfile: "phantom_nbk7",
            stressStratum: BenchtopStressStratum.s2GhostOverlap.rawValue,
            mechanicalDistanceCm: 33.0,
            mechanicalAngleDeg: 15.0,
            repeatIndex: 1,
            showFixationReticle: false,
            faceDetectedFrameCount: 0,
            totalRecordedFrameCount: 240,
            recordingStartHostTimeMs: 1000,
            recordingEndHostTimeMs: 9000
        )
        let data = try JSONEncoder().encode(btMeta)
        let decoded = try JSONDecoder().decode(DatasetSampleMeta.BenchtopExperimentMeta.self, from: data)
        XCTAssertTrue(decoded.enabled)
        XCTAssertEqual(decoded.layout, "DUAL_DIAG_POS45")
        XCTAssertEqual(decoded.codingSchedule, "MSEQ_PHASE_47")
        XCTAssertEqual(decoded.opticalProfile, "phantom_nbk7")
        XCTAssertEqual(decoded.chipSlotMap.count, 64)
    }
}
