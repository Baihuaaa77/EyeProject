"""在 dataset_eval.py 之后核对人体预检、正式段和同组配对，保留每次重拍及中断。"""
from __future__ import annotations

import argparse
import json
from bisect import bisect_right
from collections import Counter, defaultdict
from pathlib import Path

from dataset_eval import audit_sample, probe_mp4_frame_count, read_jsonl, write_utf8

PROBE = [0, 1, 0, 2, 0, 2, 0, 1]


def review(directory: Path, meta: dict) -> dict:
    if meta.get("spatialPlan"):
        from audit_spatial_capture import review as review_spatial
        return review_spatial(directory, meta)
    info = meta["internalCapture"]
    trial = info["trial"]
    formal = audit_sample(directory)
    issues = list(formal.issues)
    frames = read_jsonl(directory / "probe_video_frames.jsonl")
    events = read_jsonl(directory / "probe_display_events.jsonl")
    video = directory / "probe_original.mp4"
    n = probe_mp4_frame_count(video) if video.is_file() else -1
    if not frames or n == -1 or len(frames) != info["probeFrameCount"] or (n is not None and n != len(frames)):
        issues.append("预检视频及逐帧映射不完整")
    if [f["videoFrameIndex"] for f in frames] != list(range(len(frames))):
        issues.append("预检视频帧号不连续")
    t0, t1 = info["probeStartMs"], info["formalStartMs"]
    probe_times = [e["hostTimeMs"] for e in events]
    if not (2000 <= t1 - t0 < 2250) or info["probeStepMs"] != 250 or info["probeSlots"] != PROBE:
        issues.append("预检节拍或切换时刻异常")
    if (not events or len(events) != info["probeEventCount"] or probe_times != sorted(probe_times)
            or {e["step"] for e in events} != set(range(8))
            or any(e["step"] != (e["hostTimeMs"] - t0) // 250 or
                   e["activeLightSlot"] != PROBE[e["step"]] for e in events)):
        issues.append("预检显示记录与方案不一致")
    slots = Counter()
    by_step = Counter()
    mismatch = 0
    for frame in frames:
        # 仅核对导出标签是否对应显示回调。实际曝光与屏幕发光的延迟仍需独立测量。
        host = frame["hostTimeMs"]
        event = bisect_right(probe_times, host) - 1
        slot = frame["activeLightSlot"]
        if not (t0 <= host < t1) or event < 0 or events[event]["activeLightSlot"] != slot:
            mismatch += 1
        else:
            slots[slot] += 1
            by_step[events[event]["step"]] += 1
    if mismatch or len(by_step) != 8:
        issues.append("预检有时段无帧或灯位标签与回调不符")
    locked = sum(bool(f.get("exposureLocked")) for f in frames)
    if locked != info["probeExposureLockedFrames"] or not locked:
        issues.append("预检曝光锁定记录异常")

    geom = meta["dualPositionPilot"]
    if not 0 <= trial["index"] < len(trial["order"]) or trial["attempt"] < 1:
        raise ValueError("遍次或尝试编号错误")
    lamp = trial["order"][trial["index"]]
    table = info["chipSlotMap"]
    expected = {"alternating": [1, 2] * 16, "upper": [1] * 32, "lower": [2] * 32}[lamp]
    if (len(table) != 64 or [s for s in table if s] != expected or table != geom["chipSlotMap"]
            or meta["chipDurationMs"] != 125 or meta["durationSec"] != 8
            or geom["switchHostTimeMs"] != t1 or geom["enabled"] != (lamp == "alternating")):
        issues.append("正式段灯位或时间参数错误")
    ticks = read_jsonl(directory / "display_events.jsonl")
    if ({e["chip"] for e in ticks} != set(range(64)) or len(table) != 64
            or any((e["intensity"] > .5) != bool(table[e["chip"]]) for e in ticks)):
        issues.append("正式段缺码元或亮灭与码表不一致")
    rows = read_jsonl(directory / "video_frames.jsonl")
    if any(f["hostTimeMs"] < t1 for f in rows):
        issues.append("正式段包含预检帧")
    seen = {f["activeLightSlot"] for f in rows}
    if len(table) == 64 and any(f["activeLightSlot"] != table[(f["hostTimeMs"] - t1) // 125]
                                for f in rows if 0 <= f["hostTimeMs"] - t1 < 8000):
        issues.append("正式段逐帧灯位与码表不一致")
    if seen != set(table):
        issues.append("正式段视频灯位缺失或混入其他灯位")
    return dict(
        sampleId=directory.name, trial=trial, status="check" if issues else "saved", issues=issues,
        framesPerProbeStep=[by_step[i] for i in range(8)], probeLocked=locked,
        off=slots[0], upper=slots[1], lower=slots[2], formalFrames=len(rows), probeDurationMs=t1 - t0,
        formalLockedRatio=formal.exposure_locked_ratio, reflection=info["reflection"],
        fixation=[geom["fixationOffsetXMm"], geom["fixationOffsetYMm"]],
        geometry=[geom[k] for k in ("pos1OffsetXMm", "pos1OffsetYMm", "pos2OffsetXMm", "pos2OffsetYMm")],
        diameter=meta["stimulusDiameterMm"], timing=[bool(s) for s in table], device=meta["deviceModel"],
    )


def summarize(root: Path) -> dict:
    groups = defaultdict(list)
    errors = []
    for path in sorted([*root.rglob("dataset_meta.json"), *root.rglob("interrupted_trial.json")]):
        try:
            meta = json.loads(path.read_text(encoding="utf-8"))
            if path.name == "interrupted_trial.json":
                info = meta
                result = dict(sampleId=path.parent.name, trial=info["trial"], status="interrupted", reason=info["reason"])
            elif meta.get("internalCapture"):
                info = meta["internalCapture"]
                result = review(path.parent, meta)
            else:
                continue
            result.update(subjectId=meta["subjectId"], glasses=meta["glasses"], distance=meta["targetDistanceCm"],
                          lighting=info["lighting"])
            if info["lighting"] == "室内均匀光" and info.get("reflection") == "未判断":
                # 本批的默认组合不提供人工光线或反光标签，原始文件仍保留。
                result.update(lighting=None, reflection=None)
            groups[info["trial"]["groupId"]].append(result)
        except (OSError, KeyError, TypeError, ValueError, IndexError) as exc:
            errors.append(dict(sampleId=path.parent.name, reason=str(exc)))
    output = []
    for group_id, rows in groups.items():
        rows.sort(key=lambda r: (r["trial"]["index"], r["trial"]["attempt"]))
        issues = []
        trial = rows[0]["trial"]
        order = trial["order"]
        pair = trial["mode"] == "paired"
        if not pair and (trial["mode"] not in ("probe", "spatial", "adaptive") or len(order) != 1):
            issues.append("单次预检方案异常")
        if pair and (len(order) != 2 or order.count("alternating") != 1 or not {"lower", "upper"}.intersection(order)):
            issues.append("配对灯位设置不符")
        if any(r["trial"]["order"] != order or r["trial"]["mode"] != trial["mode"] for r in rows):
            issues.append("组内顺序或模式不一致")
        if any(len({r[k] for r in rows}) != 1 for k in ("subjectId", "glasses", "distance", "lighting")):
            issues.append("组内受试者或条件改变")
        saved = [r for r in rows if r["status"] == "saved"]
        if {r["trial"]["index"] for r in saved} != set(range(len(order))):
            issues.append("未录齐或存在待核查记录")
        if len({(r["trial"]["index"], r["trial"]["attempt"]) for r in rows}) != len(rows):
            issues.append("同一遍的尝试编号重复")
        if len({r["trial"]["index"] for r in saved}) < len(saved):
            issues.append("同一遍多次录完，需按预定规则选取")
        if saved and any(any(r[key] != saved[0][key] for key in ("device", "fixation", "geometry", "diameter", "timing"))
                         for r in saved[1:]):
            issues.append("组内设备、几何、固视或亮灭时序改变")
        output.append(dict(groupId=group_id, mode=trial["mode"], issues=issues, attempts=rows))
    return dict(groups=output, errors=errors)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    if not args.root.is_dir():
        parser.error("数据目录不存在")
    result = summarize(args.root)
    if args.report:
        if args.report.resolve().is_relative_to(args.root.resolve()):
            parser.error("请将报告写在数据根目录以外")
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    groups = result["groups"]
    pairs = [g for g in groups if g["mode"] == "paired"]
    spatial = sum(g["mode"] == "spatial" for g in groups)
    adaptive = sum(g["mode"] == "adaptive" for g in groups)
    count = Counter(r["status"] for g in groups for r in g["attempts"])
    write_utf8(f"配对共 {len(pairs)} 组，记录齐全 {sum(not g['issues'] for g in pairs)} 组。"
               f"单次预检 {len(groups) - len(pairs) - spatial - adaptive} 组，多位置 {spatial} 组，按需补灯 {adaptive} 组。全部尝试中断 {count['interrupted']} 次，"
               f"待核查 {count['check']} 条，读取错误 {len(result['errors'])} 条。")
    for group in groups:
        for issue in group["issues"]:
            write_utf8(f"{group['groupId'][:8]}  {issue}")
    return int(bool(result["errors"] or count["check"] or any(g["issues"] for g in groups)))


if __name__ == "__main__":
    raise SystemExit(main())
