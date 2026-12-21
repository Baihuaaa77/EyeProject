"""多位置采集的复核入口。只读归档，按实际显示回调统计各灯位，保留不完整记录。"""
from __future__ import annotations

import argparse
import itertools
import json
import math
from bisect import bisect_right
from collections import Counter
from pathlib import Path

from dataset_eval import audit_sample, probe_mp4_frame_count, read_jsonl, write_utf8

P0 = "1111110000010000110001010011110100011100100101101110110011010100"


def worst_area(points, slots):
    """删去任一灯位后剩余三点围成的最小面积，单位 mm²。"""
    def area(a, b, c):
        return abs((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])) / 2
    return min(area(points[i], points[j], points[k]) for i, j, k in itertools.combinations(slots, 3))


def design(plan, issues):
    lights = plan["lights"]
    points = {p["id"]: (p["xMm"], p["yMm"]) for p in lights}
    chosen = plan["selectedSlots"]
    order = plan["chipSlotMap"]
    count = len(lights)
    n = len(chosen)
    if (count not in (2, 4, 8) or len(points) != count or set(points) != set(range(1, count + 1))
            or n not in (1, 2, 4, 8) or len(set(chosen)) != n or not set(chosen) <= set(points)):
        raise ValueError("灯位数量或编号错误")
    if ("".join("1" if i else "0" for i in order) != P0
            or any(Counter(x for x in half if x) != Counter({i: 16 // n for i in chosen})
                   for half in (order[:32], order[32:]))):
        issues.append("P0 亮灭节拍或分段亮码元数量错误")
    scale = plan["ptPerMm"]
    radius = plan["diameterMm"] * scale / 2
    if (not math.isfinite(scale) or not 5 <= scale <= 8 or plan["diameterMm"] not in (24, 32)
            or len(set(points.values())) != count):
        issues.append("孔径、比例或候选中心异常")
    for light in lights:
        x, y = light["dxPt"], light["dyPt"]
        cx, cy = points[light["id"]]
        if (not all(math.isfinite(q) for q in (x, y, cx, cy))
                or abs((plan["fixationOffsetXMm"] - cx) * scale - x) > .01
                or abs((cy - plan["fixationOffsetYMm"]) * scale - y) > .01
                or abs(x) + radius > plan["screenWidthPt"] / 2 - 3.99
                or plan["fixationYPt"] + y - radius < 3.99
                or plan["fixationYPt"] + y + radius > plan["usableHeightPt"] - 75.99
                or math.hypot(x, y) < radius + 18.99):
            issues.append("光斑裁切、固视净空或相机坐标异常")
            break
    result = dict(layout=plan["layout"], selected=chosen, method=plan["selectionMethod"], cadence=plan["cadence"])
    if (plan["selectionMethod"] == "MAX_MIN_AREA_4" and count != 8
            or plan["selectionMethod"] == "MANUAL_FOUR" and n != 4
            or plan["selectionMethod"] == "MANUAL_PAIR" and n != 2
            or plan["selectionMethod"] == "ALL" and n != count
            or plan["selectionMethod"] == "FIXED" and (n != 1 or chosen[0] != plan.get("fixedSlot"))):
        issues.append("正式段灯位数与选择方法不符")
    if n == 4:
        result["minTriangleAreaMm2"] = worst_area(points, chosen)
    if count == 8:
        subsets = list(itertools.combinations(sorted(points), 4))
        scores = [worst_area(points, subset) for subset in subsets]
        best = max(scores)
        result["bestSubset"] = next(q for q, s in zip(subsets, scores) if s >= best - 1e-7)
        result["maxMinAreaMm2"] = best
        result["allSeventy"] = [{"slots": subset, "minAreaMm2": round(value, 4)}
                                  for subset, value in zip(subsets, scores)]
        if plan["selectionMethod"] == "MAX_MIN_AREA_4" and (
                n != 4 or worst_area(points, chosen) < best - 1e-6):
            issues.append("四点组合未通过 70 组独立枚举复算")
    return points, result


def steady_assignments(rows, starts, slots, end_ms, lag_ms, margin_ms=10):
    """按源时间戳和真实回调筛选曝光稳定帧。时间戳作窗中心，正延迟表示屏幕晚发光。"""
    hits = Counter()
    if not starts:
        return hits
    for f in rows:
        src = f.get("sourceTimestampMs")
        exposure = f.get("exposureSec")
        if src is None or not exposure or exposure <= 0 or not f.get("exposureLocked"):
            continue
        center = src - lag_ms
        padding = 500 * exposure + margin_ms
        left = bisect_right(starts, center - padding) - 1
        right = bisect_right(starts, center + padding) - 1
        if 0 <= left == right and center + padding < end_ms:
            hits[slots[left]] += 1
    return hits


def timeline(directory, plan, points, start, probe, issues, lag_ms):
    prefix = "probe_" if probe else ""
    name = "预检" if probe else "正式段"
    table = plan["probeSlots" if probe else "chipSlotMap"]
    rows = read_jsonl(directory / (prefix + "video_frames.jsonl"))
    events = read_jsonl(directory / (prefix + "display_events.jsonl"))
    if not events or not rows:
        raise ValueError(name + "缺少时间线")
    time = [e["hostTimeMs"] if probe else round(e["hostTimeSec"] * 1000) for e in events]
    chips = [e["step" if probe else "chip"] for e in events]
    if (time != sorted(time) or set(chips) != set(range(len(table)))
            or any(c != (t - start) // 125 for t, c in zip(time, chips))):
        issues.append(name + "显示时钟、覆盖或起点不一致")

    def correct(row, slot):
        if row.get("activeLightSlot") != slot:
            return False
        x, y = row.get("activeLightOffsetXMm"), row.get("activeLightOffsetYMm")
        if slot == 0:
            return x is None and y is None
        return slot in points and x is not None and y is not None and math.dist((x, y), points[slot]) < .01

    if any(not 0 <= c < len(table) or not correct(e, table[c])
           or (not probe and (e["intensity"] > .5) != bool(table[c])) for e, c in zip(events, chips)):
        issues.append(name + "显示灯号、强度或坐标异常")
    starts, values = [], []
    for i, c in enumerate(chips):
        if not i or chips[i - 1] != c:
            starts.append(time[i])
            values.append(events[i]["activeLightSlot"])
    indices = set()
    mismatch = 0
    end = start + 125 * len(table)
    for i, row in enumerate(rows):
        t = row["hostTimeMs"]
        j = bisect_right(time, t) - 1
        if row["videoFrameIndex"] != i or (i and t < rows[i-1]["hostTimeMs"]):
            issues.append(name + "帧号或时钟异常")
            break
        if j < 0 or not correct(row, events[j]["activeLightSlot"] if t < end else 0):
            mismatch += 1
        elif t < end:
            indices.add(chips[j])
    if mismatch:
        issues.append(f"{name}有 {mismatch} 帧标签与回调不符")
    if (probe and len(indices) != 16) or (not probe and set(f["activeLightSlot"] for f in rows) != set(table)):
        issues.append(name + "预检时段或灯位缺帧")
    n = probe_mp4_frame_count(directory / (prefix + "original.mp4"))
    if n is None or n != len(rows):
        issues.append(name + "视频帧数无法核对或与帧表不符")
    frames = steady_assignments(rows, starts, values, end, lag_ms)
    usable = {str(s): frames[s] for s in sorted(set(table))}
    chip_onsets = [(time[i], c) for i, c in enumerate(chips) if not i or chips[i-1] != c]
    delay_by_chip = [t - (start + 125 * c) for t, c in chip_onsets]
    if not all(usable.values()):
        issues.append(name + "在指定延迟下有灯位或暗场缺少稳定锁曝帧")
    return dict(videoFrames=len(rows), displayTicks=len(events), chipsWithFrames=len(indices),
                steadyFrames=usable, lockedFrames=sum(bool(r["exposureLocked"]) for r in rows),
                slotByChip=table, observedSequence=[x for x in values if x],
                commandStartMs=[t for t, c in chip_onsets], maxLateCommandMs=max(delay_by_chip),
                exposureSensitivity={str(lag): dict(steady_assignments(rows, starts, values, end, lag))
                                     for lag in (0, 20, 40, 60)},
                maxTickGapMs=max((b-a for a, b in zip(time, time[1:])), default=0))


def review(directory: Path, meta: dict, lag_ms=0.0):
    plan = meta["spatialPlan"]
    issues = list(audit_sample(directory).issues)
    points, config = design(plan, issues)
    info, bench = meta.get("internalCapture"), meta.get("benchtopExperiment")
    if not all((directory / name).is_file() and (directory / name).stat().st_size > 0
               for name in ("frames.jsonl", "frames.csv", "session_summary.json")):
        issues.append("缺少完整导出文件")
    if bool(info) == bool(bench):
        raise ValueError("内部与台架元数据应严格区分")
    if (meta["targetDistanceCm"] != 33 or meta["durationSec"] != 8 or meta["chipDurationMs"] != 125
            or plan["diameterMm"] != meta["stimulusDiameterMm"] or (info or bench)["chipSlotMap"] != plan["chipSlotMap"]):
        issues.append("距离、孔径、时间或码表与计划不符")
    extra = {}
    if info:
        trial = info["trial"]
        t0, start = info["probeStartMs"], info["formalStartMs"]
        seq = plan["probeSlots"]
        if (trial["mode"] != "spatial" or info["probeStepMs"] != 125 or info["probeSlots"] != seq
                or len(seq) != 16 or any(seq[::2]) or Counter(seq[1::2]) != Counter({i: 8 // len(points) for i in points})
                or not 2000 <= start - t0 < 2250):
            issues.append("预检码表、起点或试亮次数异常")
        probe = timeline(directory, plan, points, t0, True, issues, lag_ms)
        if (probe["videoFrames"] != info["probeFrameCount"] or probe["displayTicks"] != info["probeEventCount"]
                or probe["lockedFrames"] != info["probeExposureLockedFrames"]):
            issues.append("预检汇总与原始帧表不一致")
        extra = dict(trial=trial, probe=probe, reflection=None, lighting=None)
    else:
        start = bench["recordingStartHostTimeMs"]
        if plan["probeSlots"] or bench["recordingEndHostTimeMs"] - start < 8000:
            issues.append("台架中断或含预检")
        extra = dict(angle=bench["mechanicalAngleDeg"], repeat=bench["repeatIndex"], profile=bench["opticalProfile"])
    formal = timeline(directory, plan, points, start, False, issues, lag_ms)
    if formal["displayTicks"] != meta["displayEventCount"] or formal["videoFrames"] != meta["videoFrameCount"]:
        issues.append("正式段汇总与原始帧表不一致")
    return dict(sampleId=directory.name, status="check" if issues else "saved", issues=issues,
                config=config, formal=formal, lagMs=lag_ms, device=meta["deviceModel"],
                subjectId=meta["subjectId"], distance=meta["targetDistanceCm"], glasses=meta["glasses"],
                geometry=points, diameter=plan["diameterMm"], timing=[bool(x) for x in plan["chipSlotMap"]],
                fixation=[plan["fixationOffsetXMm"], plan["fixationOffsetYMm"]], **extra)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--lag-ms", type=float, default=0, help="显示与曝光相对延迟的假设值，毫秒")
    args = parser.parse_args()
    if not args.root.is_dir() or args.report.resolve().is_relative_to(args.root.resolve()):
        parser.error("检查输入目录，报告须位于数据根目录外")
    results = []
    for name in ("dataset_meta.json", "interrupted_trial.json", "interrupted_spatial_plan.json"):
        for f in sorted(args.root.rglob(name)):
            try:
                meta = json.loads(f.read_text(encoding="utf-8"))
                if name == "interrupted_spatial_plan.json" or (name == "interrupted_trial.json" and meta.get("spatialPlan")):
                    results.append(dict(sampleId=f.parent.name, status="interrupted", reason=meta.get("reason", "台架退出")))
                elif meta.get("spatialPlan"):
                    results.append(review(f.parent, meta, args.lag_ms))
            except (OSError, ValueError, TypeError, KeyError, IndexError) as exc:
                results.append(dict(sampleId=f.parent.name, status="check", issues=[str(exc)]))
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    count = Counter(r["status"] for r in results)
    write_utf8(f"多位置记录 {len(results)} 条，文件通过 {count['saved']}，待核查 {count['check']}，中断 {count['interrupted']}。")
    return int(not results or bool(count["check"]))


if __name__ == "__main__":
    raise SystemExit(main())
