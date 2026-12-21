"""用临时生成的小尺寸 MP4 和双时间线测试导出契约，不读取设备数据。"""
import json
import tempfile
import unittest
from pathlib import Path

import cv2
import numpy as np

from audit_internal_capture import PROBE, summarize


def write_lines(path, rows):
    path.write_text("".join(json.dumps(row) + "\n" for row in rows), encoding="utf-8")


def write_video(path, n):
    writer = cv2.VideoWriter(str(path), cv2.VideoWriter_fourcc(*"mp4v"), 8, (32, 32))
    if not writer.isOpened():
        raise RuntimeError("OpenCV 无法创建测试 MP4")
    try:
        for idx in range(n):
            writer.write(np.full((32, 32, 3), idx, dtype=np.uint8))
    finally:
        writer.release()


def create(directory, index):
    directory.mkdir()
    slots = [2, 0, 2, 0] * 16 if index == 0 else [1, 0, 2, 0] * 16
    trial = dict(groupId="unit", mode="paired", order=["lower", "alternating"], index=index, attempt=1)
    info = dict(trial=trial, lighting="窗边", reflection="未判断", probeStartMs=1000, formalStartMs=3000,
                probeStepMs=250, probeSlots=PROBE, probeFrameCount=16, probeEventCount=8,
                probeExposureLockedFrames=16, chipSlotMap=slots)
    geom = dict(switchHostTimeMs=3000, enabled=index == 1, chipSlotMap=slots, fixationOffsetXMm=0,
                fixationOffsetYMm=47, pos1OffsetXMm=0, pos1OffsetYMm=27, pos2OffsetXMm=0, pos2OffsetYMm=67)
    meta = dict(sampleId=directory.name, subjectId="UNIT", glasses="glasses", targetDistanceCm=33,
                internalCapture=info, dualPositionPilot=geom, durationSec=8, chipDurationMs=125,
                stimulusDiameterMm=32, deviceModel="test")
    (directory / "dataset_meta.json").write_text(json.dumps(meta), encoding="utf-8")
    write_lines(directory / "probe_display_events.jsonl",
                [dict(step=i, hostTimeMs=1000 + 250*i, activeLightSlot=s) for i, s in enumerate(PROBE)])
    write_lines(directory / "display_events.jsonl", [dict(chip=i, intensity=int(s > 0)) for i, s in enumerate(slots)])
    for prefix, start, table in [("probe_", 1000, [v for s in PROBE for v in [s, s]]), ("", 3000, slots)]:
        write_lines(directory / (prefix + "video_frames.jsonl"),
                    [dict(videoFrameIndex=i, hostTimeMs=start + 125*i, activeLightSlot=s,
                          exposureLocked=True, distanceCm=33) for i, s in enumerate(table)])
        write_video(directory / (prefix + "original.mp4"), len(table))
    return meta


class CaptureAuditTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.meta = create(self.root / "a", 0)

    def test_match_with_interrupted_attempt(self):
        create(self.root / "b", 1)
        interrupted = self.root / "aborted"
        interrupted.mkdir()
        record = {**self.meta, **self.meta["internalCapture"], "reason": "距离偏远"}
        record["trial"]["attempt"] = 2
        (interrupted / "interrupted_trial.json").write_text(json.dumps(record), encoding="utf-8")
        out = summarize(self.root)
        self.assertFalse(out["errors"])
        group = out["groups"][0]
        self.assertEqual(group["issues"], [])
        self.assertEqual([r["status"] for r in group["attempts"]], ["saved", "interrupted", "saved"])
        self.assertEqual(group["attempts"][0]["framesPerProbeStep"], [2] * 8)

    def test_missing_partner_and_broken_probe(self):
        (self.root / "a" / "probe_video_frames.jsonl").write_text("", encoding="utf-8")
        group = summarize(self.root)["groups"][0]
        self.assertTrue(group["issues"])
        self.assertEqual(group["attempts"][0]["status"], "check")

    def test_changed_condition_and_wrong_light(self):
        b = self.root / "b"
        meta = create(b, 1)
        meta["glasses"] = "bare"
        (b / "dataset_meta.json").write_text(json.dumps(meta), encoding="utf-8")
        self.assertIn("组内受试者或条件改变", summarize(self.root)["groups"][0]["issues"])
        path = b / "video_frames.jsonl"
        frames = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
        frames[0]["activeLightSlot"] = 2
        write_lines(path, frames)
        self.assertEqual(summarize(self.root)["groups"][0]["attempts"][1]["status"], "check")


if __name__ == "__main__":
    unittest.main()
