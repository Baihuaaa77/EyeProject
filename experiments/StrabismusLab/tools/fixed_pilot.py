"""固定看近采集的排程、归档核验与盲态复算。只读输入，不按测量结果挑选条目。"""
import argparse
import csv
import json
import math
import re
import shutil
import subprocess
import tempfile
from collections import defaultdict
from pathlib import Path

from fixed_replay import DATA, run

VERSION = "lab-near-1.6-fixed-p0"
NEAR = "NEAR_FIXATION"
DUAL, SINGLE = "固定双灯", "中心单灯"
IDS = [f"P16-{group}0{n}" for n in (1, 2, 3, 4) for group in ("G", "N")]
AXES = "hcv"


def schedule():
    for subject in IDS:
        for index in range(1, 5):
            dual = (index in (1, 4)) == (int(subject[-1]) % 2 == 1)
            yield dict(subject=subject, index=index, mode=DUAL if dual else SINGLE,
                       glasses="框架眼镜" if "-G" in subject else "裸眼",
                       seat=1 if index <= 2 else 2, resit=index == 3, cm=33, seconds=8)


def dump_table(path, rows):
    rows = list(rows)
    columns = list(dict.fromkeys(key for row in rows for key in row))
    with path.open("w", newline="", encoding="utf-8-sig") as fp:
        writer = csv.DictWriter(fp, fieldnames=columns)
        writer.writeheader()
        writer.writerows(rows)


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def diff(a, b, name=""):
    """核对所有离散决定，浮点只容忍不同处理器的数值舍入。"""
    if isinstance(a, dict) and isinstance(b, dict) and a.keys() == b.keys():
        for key in a:
            failure = diff(a[key], b[key], f"{name}.{key}")
            if failure:
                return failure
        return ""
    if isinstance(a, list) and isinstance(b, list) and len(a) == len(b):
        for i, (x, y) in enumerate(zip(a, b)):
            failure = diff(x, y, f"{name}[{i}]")
            if failure:
                return failure
        return ""
    if type(a) in (int, float) and type(b) in (int, float):
        ok = math.isclose(a, b, abs_tol=1e-4, rel_tol=1e-6)
    else:
        ok = type(a) == type(b) and a == b
    return "" if ok else (name or "root")


def archive(folder, report):
    status_file = folder/"capture_status.json"
    try:
        status = read(status_file) if status_file.is_file() else {}
    except (ValueError, OSError):
        status = {}
    n = len(report["frames"])
    indexed = status.get("indexedFrames", 0)
    missing = [name for name in ("capture_status.json", "display_events.jsonl", "frames.jsonl",
               "frames.csv", "eye_patches.jsonl", "original.mp4", "video_frames.jsonl", "annotated.mp4")
               if not (folder/name).is_file() or not (folder/name).stat().st_size]
    full = (n > 0 and n == status.get("engineFrames") == status.get("patchFrames")
            and status.get("patchComplete") is True and "eye_patches.jsonl" not in missing)
    video = (n > 0 and n == indexed and status.get("rawComplete") is True
             and status.get("indexComplete") is True and not status.get("writerIssue"))
    issues = []
    if not status.get("finished"):
        issues.append("状态缺失或未完成")
    if missing:
        issues.append("缺文件 " + " ".join(missing))
    if not full:
        issues.append("眼区缺帧")
    if not video:
        issues.append("原片或索引不完整")
    if status.get("errors"):
        issues.append("手机归档报错")
    if not all(status.get(k) for k in ("summary", "tables", "annotatedComplete")):
        issues.append("请核对报告与叠加片")
    packets = None
    probe = shutil.which("ffprobe")
    if probe and "original.mp4" not in missing:
        res = subprocess.run([probe, "-v", "error", "-select_streams", "v:0", "-count_packets",
                              "-show_entries", "stream=nb_read_packets", "-of", "csv=p=0",
                              str(folder/"original.mp4")], capture_output=True, text=True)
        if res.returncode == 0 and res.stdout.strip().isdigit():
            packets = int(res.stdout.strip())
        if packets != indexed:
            issues.append("视频包数与帧表不符")
    return dict(archive=" | ".join(issues) or "完整", frames=n, patches=status.get("patchFrames"),
                indexed=indexed, videoPackets=packets, patchComplete=full)


def values(review):
    eight, six = review["eight"], review["six"]
    dual = review["plan"]["dual"]
    count = (review["shownChips"], review["shownUpper"], review["shownLower"])
    dose = count == ((64, 16, 16) if dual else (64, 32, 0))
    stable = bool(dose and eight["stable"])
    stop = bool(review["suggestStopAtSix"])
    gap = review.get("sixVsEightGap")
    safe = stable and gap is not None and gap <= review["limitPrism"]
    data = dict(dose=dose, shown=count[0], upper=count[1], lower=count[2], stable8=eight["stable"],
                usable=stable, clear=stable and not eight["warnings"], reason8=eight["reason"],
                flags=" ".join(eight["warnings"]), halfGap8=eight["halfGap"],
                slots=" ".join(map(str, eight["commonSlots"])), halfGap6=six["halfGap"],
                shown6=review["shownBySix"], suggested6=stop, reason6=review["stopReason"],
                delta68=gap, agreement6=safe if stop else None,
                disagreement6=stop and not safe, alternativeSeconds=6 if stop else 8)
    for name, window in (("six", six), ("eight", eight)):
        for key in AXES:
            data[name+"_"+key] = (window["full"] or {}).get(key)
    return data


def session(folder, report):
    plan = report["fixedPlan"]
    cfg = report["config"]
    near = [a for a in report["attempts"] if a["stage"] == NEAR]
    rows = [f for f in report["frames"] if f["stage"] == NEAR]
    entered = bool(near and any(f["timestampMs"] >= near[0]["startMs"] for f in rows))
    duration = near[0]["endMs"]-near[0]["startMs"] if near and entered else 0
    review = report.get("fixedReview")
    issues = []
    if report.get("algorithmVersion") != VERSION or report["sessionId"] != folder.name:
        issues.append("版本或文件夹不匹配")
    if (cfg["targetDistanceCm"] != 33 or cfg["nearDurationSec"] != 8 or not cfg["includeNear"]
            or cfg["includeFar"] or cfg["includePursuit"] or cfg["includeCover"] or
            cfg["codingScheme"] != "M_SEQUENCE" or cfg["chipDurationMs"] != 125 or cfg["stimulusDiameterMm"] != 32):
        issues.append("采集协议偏离")
    if (len(plan["slots"]) != 64 or plan["chipMs"] != 125 or plan["fixationYMm"] != 47 or
            plan["diameterMm"] != 32 or plan["separationMm"] != (40 if plan["dual"] else 0) or
            [x for x in plan["slots"] if x] != ([1, 2]*16 if plan["dual"] else [1]*32)):
        issues.append("灯序偏离")
    if review and (review["plan"] != plan or not entered or duration < 8000 or
                   review["actualStopEnabled"] or review["limitPrism"] != 2):
        issues.append("完整时长或计划不匹配")
    if len(near) > 1:
        issues.append("同一会话多次看近")
    state = dict(session=folder.name, subject=cfg["subjectId"], index=plan["pilotIndex"],
                 mode=DUAL if plan["dual"] else SINGLE, glasses=cfg["glassesState"],
                 entered=entered, elapsedMs=duration, recorded8=bool(entered and duration >= 8000 and review),
                 status=report["sessionStatus"], protocol=" | ".join(issues),
                 commit=(report.get("auditMeta") or {}).get("gitCommit", ""),
                 replay="未运行" if review else "无完整复核",
                 **archive(folder, report))
    if review:
        state.update(values(review))
    return state


def planned(records):
    """一格有多次正式尝试时全部保留，整格待核。准备阶段退出不占格。"""
    groups = defaultdict(list)
    for r in records:
        if r.get("entered"):
            groups[r["subject"], r["index"]].append(r)
    for row in schedule():
        attempts = groups[row["subject"], row["index"]]
        out = {**row, "matches": len(attempts), "included": False, "passed": False}
        if not attempts:
            out["result"] = "未见正式记录"
        elif len(attempts) > 1:
            out["result"] = "重复占位待核"
        else:
            x = attempts[0]
            out.update({"session": x["session"], "archive": x["archive"], "replay": x["replay"]})
            if x["mode"] != row["mode"] or x["glasses"] != row["glasses"] or x["protocol"]:
                out["result"] = "协议不匹配"
            else:
                out["included"] = True
                if x["recorded8"]:
                    out.update({k: x[k] for k in ("stable8", "clear", "suggested6", "disagreement6",
                                                   "delta68", "flags", "eight_h", "eight_c", "eight_v")})
                    out["passed"] = x["usable"]
                    out["result"] = ("有复核项" if x["flags"] else "稳定") if x["usable"] else "待复核"
                else:
                    out["result"] = "未完成整段复核"
        yield out


def pairs(rows):
    for subject in IDS:
        for mode in (DUAL, SINGLE):
            a, b = [x for x in rows if x["subject"] == subject and x["mode"] == mode]
            both = a["passed"] and b["passed"]
            delta = {k: abs(a["eight_"+k]-b["eight_"+k]) if both else None for k in AXES}
            gap = max(delta.values()) if both else None
            yield dict(subject=subject, mode=mode, glasses=a["glasses"], first=a["index"],
                       second=b["index"], available=a["included"] and b["included"],
                       both=both, maxGap=gap, joint=both and gap <= 2, **delta)


def summary(rows, links):
    for group in ("框架眼镜", "裸眼", "合计"):
        for mode in (DUAL, SINGLE):
            def in_group(x):
                return (group == "合计" or x["glasses"] == group) and x["mode"] == mode
            g = list(filter(in_group, rows))
            p = list(filter(in_group, links))
            def number(key):
                return sum(bool(x.get(key)) for x in g)
            complete = sum("stable8" in x for x in g)
            stops = number("suggested6")
            yield dict(group=group, mode=mode, planned=len(g), observed=number("included"), complete=complete,
                       passed=number("passed"), clear=number("clear"), pairs=len(p),
                       observedPairs=sum(x["available"] for x in p), joint=sum(x["joint"] for x in p),
                       proposed6=stops, inconsistent=number("disagreement6"),
                       simulatedMeanSeconds=8-2*stops/complete if complete else None)


def process(root, out, replay=False, schedule_only=False):
    if out.resolve().is_relative_to(root.resolve()) or out.resolve().is_relative_to(DATA.resolve()):
        raise ValueError("请将结果写在样本目录之外")
    out.mkdir(parents=True, exist_ok=True)
    dump_table(out/"schedule.csv", schedule())
    if schedule_only:
        return 0
    records, problems, batch = [], [], []
    run_dir = None
    for folder in sorted(root.iterdir()):
        if not folder.is_dir() or not folder.name.startswith(("TRY16_", "P16-")):
            continue
        if not re.fullmatch(r"(?:P16-[GN]0[1-4]|TRY16)_\d+", folder.name):
            problems.append(dict(session=folder.name, issue="编号异常"))
            continue
        try:
            report = read(folder/"session_summary.json")
            x = session(folder, report)
            if x["subject"] != folder.name.rsplit("_", 1)[0]:
                raise ValueError("编号不同")
            records.append(x)
            if x["recorded8"] and replay:
                if run_dir is None:
                    run_dir = Path(tempfile.mkdtemp(prefix="recomputed-", dir=out))
                target = run_dir/(folder.name+".json")
                if (folder/"eye_patches.jsonl").is_file():
                    batch.append((folder, target))
                else:
                    x["replay"] = "眼区日志缺失"
        except (OSError, ValueError, KeyError, TypeError, IndexError) as exc:
            problems.append(dict(session=folder.name, issue="归档无法解释 " + type(exc).__name__))
    if batch:
        # 逐次使用新目录，不把旧缓存当作成功复算结果。
        try:
            run(batch, out)
        except subprocess.CalledProcessError:
            problems.append(dict(session="KMP", issue="复算进程有失败"))
        lookup = {x["session"]: x for x in records}
        for folder, file in batch:
            expected = read(folder/"session_summary.json")["fixedReview"]
            error = diff(expected, read(file)) if file.is_file() else "无复算结果"
            lookup[folder.name]["replay"] = "一致" if not error else "差异 "+error
    for x in records:
        if x["protocol"] or x["archive"] != "完整" or (replay and x["recorded8"] and x["replay"] != "一致"):
            problems.append(dict(session=x["session"], issue=" | ".join([x["protocol"], x["archive"], x["replay"]])))
    table = list(planned(records))
    for x in table:
        if x["result"] in ("重复占位待核", "协议不匹配"):
            problems.append(dict(session=f"{x['subject']} 第{x['index']}条", issue=x["result"]))
    paired = list(pairs(table))
    by_group = list(summary(table, paired))
    for name, data in [("recordings", records), ("checklist", table), ("pairs", paired),
                       ("summary", by_group), ("issues", problems)]:
        dump_table(out/(name+".csv"), data)
    print(f"含试录和中断共 {len(records)} 条，排程已见 {sum(x['included'] for x in table)}/32，需核对 {len(problems)} 项")
    return int(bool(problems))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=DATA/"GuidedSessions")
    parser.add_argument("--out", type=Path, default=Path("build/pilot16"))
    parser.add_argument("--schedule-only", action="store_true")
    parser.add_argument("--replay", action="store_true", help="从灰度眼区和真实时间戳复算全部完整记录")
    args = parser.parse_args()
    raise SystemExit(process(args.root, args.out, args.replay, args.schedule_only))
