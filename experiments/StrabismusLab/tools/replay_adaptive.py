"""只读复算 iPhone 1.4 的双眼补灯决策，按实际参与决策的帧数切片。"""
from __future__ import annotations

import argparse
import base64
from collections import Counter, defaultdict
import json
from pathlib import Path
import sys

import cv2
import numpy as np

RADIUS = 14
KERNEL = np.ones((3, 3), dtype=np.uint8)
Y, X = np.indices((33, 33))


def compute(frames: list, key: str, segment: int, limit: int):
    dark = []
    pulses = defaultdict(lambda: defaultdict(list))
    counts = Counter()
    for f in frames:
        current = f.get("range", {})
        if f["stage"] != "formal" or current.get("segment", 1) != segment:
            continue
        if current.get("state", "stable") != "stable":
            counts["range"] += 1
            continue
        chip = f.get("chip")
        if chip is None:
            counts["unassigned"] += 1
            continue
        if not limit-32 <= chip < limit:
            continue
        sample = f.get(key)
        if not sample:
            counts["missingPatch"] += 1
            continue
        if sample["clipped"] > 50:
            counts["clipped"] += 1
            continue
        raw = base64.b64decode(sample["profile"], validate=True)
        image = np.frombuffer(raw, dtype=np.uint8).reshape(33, 33)
        if f["slot"] == 0:
            dark.append(image)
        else:
            pulses[f["slot"]][chip].append(image)
    stats = dict(rejected=dict(counts), darkFrames=len(dark),
                 pulses={str(k): len(d) for k, d in pulses.items()})
    scores = {}
    if len(dark) >= 3:
        background = np.median(dark[-15:], axis=0).astype(np.int16)
        floor = np.maximum(cv2.dilate(background, KERNEL), 64)
        for slot, groups in pulses.items():
            if len(groups) < 2:
                continue
            values = [cv2.dilate(np.mean(group, axis=0).astype(np.int16)-floor, KERNEL)
                      for group in groups.values()]
            second = np.sort(values, axis=0)[-2]
            region = np.where((X-16)**2 + (Y-16)**2 <= RADIUS**2, np.maximum(0, second), 0)
            y, x = np.unravel_index(np.argmax(region), region.shape)
            other = np.max(region[(X-x)**2 + (Y-y)**2 > 36])
            scores[str(slot)] = [int(region[y, x]), int(other)]
    support = sorted(int(k) for k, (a, b) in scores.items() if a >= 12 and 4*b < 3*a)
    return dict(scores=scores, support=support, **stats)


def replay(record):
    if record["version"] != "capture-q2":
        raise ValueError("质量记录版本不符")
    events, issues = [], []
    frames = record["frames"]
    schedule = [2, 4]
    previous = 0
    if [d["elapsedMs"]//2000 for d in record["decisions"]] != [1, 2, 3]:
        issues.append("缺少检查点")
    for d in record["decisions"]:
        n = d["frameCount"]
        if not previous <= n <= len(frames):
            raise ValueError("决策帧数越界或倒序")
        previous = n
        seen = frames[:n]
        last = seen[-1].get("range", {}) if seen else {}
        segment = last.get("segment", 1)
        valid = last.get("state", "stable") == "stable"
        cut = d["elapsedMs"] // 125
        if segment != d["segment"] or cut != d["fromChip"]:
            issues.append(f"{cut} 码元或机位编号不符")
        recent = next((f for f in reversed(seen)
                       if f["stage"] == "formal" and f.get("range", {}).get("segment") == segment
                       and f["range"]["state"] == "stable"), None)
        require = not valid and (last["state"] == "recovering" or recent is None
                                 or seen[-1]["hostMs"]-recent["hostMs"] > 350)
        event = dict(chip=cut, frames=n, segment=segment, rangeValid=valid, rangeRequiresExpansion=require)
        for side in ["left", "right"]:
            side_data = compute(seen, side, segment, cut)
            if side_data["scores"] != d[side+"Scores"] or side_data["support"] != d[side+"Support"]:
                issues.append(f"{cut} {side} 得分或支持灯不符")
            event[side] = side_data
        reason = "both_eyes"
        if require or any(len(event[side]["support"]) < 2 for side in ("left", "right")):
            if len(schedule) == 2:
                schedule, reason = [7, 8, 2, 4], "add_upper"
            elif len(schedule) == 4:
                schedule, reason = [3, 1, 5, 6, 7, 8, 2, 4], "add_remaining"
            else:
                reason = "full_set"
        if reason != d["reason"] or schedule != d["schedule"]:
            issues.append(f"{cut} 补灯原因或灯序不符")
        events.append(dict(event, reason=reason, schedule=schedule))
    return dict(issues=issues, checkpoints=events,
                prompts=sum(bool(f.get("range", {}).get("prompt")) for f in frames))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", required=True, type=Path)
    parser.add_argument("--report", required=True, type=Path)
    args = parser.parse_args()
    root, out = args.root.resolve(strict=True), args.report.resolve()
    if not root.is_dir() or root == out or root in out.parents:
        parser.error("请把报告写在数据目录外")
    results = []
    for path in sorted(root.glob("*/dataset_meta.json")):
        meta = json.loads(path.read_text(encoding="utf-8"))
        if (meta.get("spatialPlan") or {}).get("selectionMethod") != "ADAPTIVE_24_V1":
            continue
        try:
            result = replay(json.loads((path.parent/"capture_quality.json").read_text(encoding="utf-8")))
        except (ValueError, OSError, TypeError, KeyError, IndexError) as e:
            result = dict(issues=[str(e)])
        results.append(dict(sample=path.parent.name, **result))
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    failed = sum(bool(i["issues"]) for i in results)
    print(f"完整归档 {len(results)} 条按需补灯，决策不一致或缺失 {failed} 条")
    return 1 if failed else (0 if results else 2)


if __name__ == "__main__":
    sys.exit(main())
