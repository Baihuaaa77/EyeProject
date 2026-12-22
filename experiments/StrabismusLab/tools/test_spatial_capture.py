"""不依赖原片的多位置归档和曝光边界测试。"""
import itertools
import json
import tempfile
import unittest
from pathlib import Path

from audit_internal_capture import summarize
from audit_spatial_capture import P0, design, review, steady_assignments, worst_area
from test_audit_internal_capture import write_lines, write_video


def make_archive(directory, bench=False, adaptive=False):
    directory.mkdir()
    offsets = [(0, -20), (0, 20), (-15, 48), (15, 48), (-15, 30), (15, 30), (-15, -14), (15, -14)]
    points = {i: (7.3-x, 47+y) for i, (x, y) in enumerate(offsets, 1)}
    lights = [dict(id=i, xMm=x, yMm=y, dxPt=(7.3-x)*6.05, dyPt=(y-47)*6.05) for i, (x, y) in points.items()]
    chosen = list(max(itertools.combinations(points, 4), key=lambda q: worst_area(points, q)))
    order = iter([s for seq in [chosen, chosen[::-1]] for s in seq for _ in range(4)])
    table = [next(order) if bit == "1" else 0 for bit in P0]
    probe = [] if bench else [v for i in (1, 5, 2, 6, 3, 7, 4, 8) for v in (0, i)]
    if adaptive:
        probe = []
        chosen = [3, 1, 5, 6, 7, 8, 2, 4]
        decisions = []
        for start, stop, seq in [(0, 16, [2, 4]), (16, 32, [7, 8, 2, 4]), (32, 64, chosen)]:
            cycle = itertools.cycle(seq)
            table[start:stop] = [next(cycle) if k == "1" else 0 for k in P0[start:stop]]
        for chip, reason, seq in [(16, "add_upper", [7, 8, 2, 4]), (32, "add_remaining", chosen), (48, "full_set", chosen)]:
            decisions.append(dict(elapsedMs=chip*125, fromChip=chip, segment=1, leftSupport=[2],
                                  frameCount=chip, leftScores={"2": [18, 3]}, rightScores={},
                                  rightSupport=[], reason=reason, schedule=seq))
        raw = [dict(stage="formal", chip=i, slot=slot, hostMs=3000+i*125,
                    **({} if bench else {"range": {"state": "stable", "segment": 1}})) for i, slot in enumerate(table)]
        data = dict(version="capture-q2", alignmentMs=46, frames=raw, decisions=decisions)
        (directory/"capture_quality.json").write_text(json.dumps(data), encoding="utf8")
    plan = dict(layout="W8", diameterMm=32, scaleSource="NOMINAL_6.05_PT_PER_MM", ptPerMm=6.05,
                screenWidthPt=393, usableHeightPt=705, fixationYPt=226.8, fixationOffsetXMm=7.3,
                fixationOffsetYMm=47, lights=lights, selectedSlots=chosen, chipSlotMap=table,
                selectionMethod="MAX_MIN_AREA_4", cadence="BLOCK", probeSlots=probe)
    meta = dict(sampleId=directory.name, deviceModel="TEST", subjectId="UNIT", targetDistanceCm=33,
                glasses="bare", spatialPlan=plan, chipDurationMs=125, durationSec=8, stimulusDiameterMm=32,
                displayEventCount=64, videoFrameCount=64)
    if bench:
        meta["benchtopExperiment"] = dict(chipSlotMap=table, mechanicalAngleDeg=0, repeatIndex=1,
                                          recordingStartHostTimeMs=3000, recordingEndHostTimeMs=11000,
                                          opticalProfile="phantom_nbk7")
    else:
        trial = dict(groupId="testGroup", mode="spatial", order=["spatial"], index=0, attempt=1)
        meta["internalCapture"] = dict(chipSlotMap=table, probeStartMs=1000, formalStartMs=3000, trial=trial,
                                       probeSlots=probe, probeStepMs=125, probeFrameCount=16, probeEventCount=16,
                                       probeExposureLockedFrames=16, lighting="室内均匀光")
    if adaptive:
        plan.update(selectionMethod="ADAPTIVE_24_V1", cadence="PER_ON")
        if not bench:
            trial["mode"] = "adaptive"
            meta["internalCapture"].update(probeFrameCount=0, probeEventCount=0, probeObservedSteps=[],
                                           probeExposureLockedFrames=0, probeStartMs=3000)
    for prefix, t0, sequence in [("", 3000, table), ("probe_", 1000, probe)]:
        if not sequence:
            continue
        frames, events = [], []
        for i, s in enumerate(sequence):
            now = t0 + 125*i
            tags = dict(activeLightSlot=s)
            if s:
                tags.update(activeLightOffsetXMm=points[s][0], activeLightOffsetYMm=points[s][1])
            events.append(dict(step=i, chip=i, hostTimeMs=now, hostTimeSec=now/1000, intensity=int(s > 0), **tags))
            frames.append(dict(sourceTimestampMs=now+50, hostTimeMs=now+70, exposureSec=.010,
                               exposureLocked=True, videoFrameIndex=i, distanceCm=33, **tags))
        write_lines(directory / (prefix+"display_events.jsonl"), events)
        write_lines(directory / (prefix+"video_frames.jsonl"), frames)
        write_video(directory / (prefix+"original.mp4"), len(sequence))
    (directory/"frames.jsonl").write_bytes((directory/"video_frames.jsonl").read_bytes())
    (directory/"frames.csv").write_text("index\\n0\\n", encoding="utf-8")
    (directory/"session_summary.json").write_text("{}", encoding="utf-8")
    (directory/"dataset_meta.json").write_text(json.dumps(meta), encoding="utf-8")
    return meta


class SpatialTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def test_adaptive(self):
        for bench in (True, False):
            directory = self.root / str(bench)
            meta = make_archive(directory, bench, adaptive=True)
            result = review(directory, meta)
            self.assertEqual([], result["issues"])
            self.assertEqual(3, len(result["quality"]["decisions"]))
            self.assertEqual(64, result["formal"]["chipsWithFrames"])
            meta["spatialPlan"]["chipSlotMap"][0] = 7
            self.assertTrue(any("重建" in i for i in review(directory,meta)["issues"]))
        self.assertFalse(summarize(self.root)["groups"][0]["issues"])

    def test_full_probe_and_bench(self):
        for bench in (True, False):
            directory = self.root / str(bench)
            meta = make_archive(directory, bench)
            result = review(directory, meta)
            self.assertEqual([], result["issues"])
            self.assertEqual(64, result["formal"]["chipsWithFrames"])
            self.assertEqual([8, 8, 8, 8, 32], sorted(result["formal"]["steadyFrames"].values()))
            self.assertEqual([3, 4, 7, 8], list(result["config"]["bestSubset"]))
        stats = summarize(self.root)
        self.assertFalse(stats["errors"])
        self.assertEqual(1, len(stats["groups"]))
        self.assertEqual([], stats["groups"][0]["issues"])

    def test_overlap_allowed_clipping_rejected(self):
        plan = make_archive(self.root/"capture")["spatialPlan"]
        issues = []
        design(plan, issues)
        self.assertFalse(issues)
        plan["lights"][2]["dxPt"] = 500
        plan["selectedSlots"] = [1, 2, 3, 4]
        design(plan, issues)
        self.assertTrue(any("70" in x for x in issues))
        self.assertTrue(any("裁切" in x for x in issues))

    def test_missing_slot_and_timing(self):
        directory = self.root/"bench"
        meta = make_archive(directory, True)
        path = directory/"display_events.jsonl"
        rows = [json.loads(line) for line in path.read_text().splitlines()]
        rows[1]["activeLightSlot"] = 2
        write_lines(path, rows[:-1])
        result = review(directory, meta)
        self.assertEqual("check", result["status"])
        self.assertTrue(any("显示灯号" in x for x in result["issues"]))
        self.assertTrue(any("覆盖" in x for x in result["issues"]))

    def test_exposure_straddle_and_late_display(self):
        rows = [dict(sourceTimestampMs=t, exposureSec=.010, exposureLocked=True) for t in (100, 133, 152, 200, 247)]
        self.assertEqual({1: 2, 2: 1}, steady_assignments(rows, [0, 155], [1, 2], 250, 0))
        self.assertEqual({1: 3, 2: 2}, steady_assignments(rows, [0, 155], [1, 2], 250, 25))


if __name__ == "__main__":
    unittest.main()
