"""临床 S1 只读导入、档案核验和 KMP 复算。始终报告所有尝试，以条次而非算法结果配对。"""
from __future__ import annotations

import argparse
import csv
import json
import math
import shutil
import statistics
import subprocess
import sys
import zipfile
from collections import Counter, defaultdict
from datetime import datetime
from pathlib import Path

import fixed_replay
from clinical_import import DATA, FILENAMES, NAME, PROTOCOL, check, fingerprint, ingest, read_obj, validate_id

TOOLS = Path(__file__).resolve().parent
SLOTS = "1111110000010000110001010011110100011100100101101110110011010100"
AXES = dict(h="hdeAsymmetryPrism", c="hdeVergencePrism", v="vdePrism")


def table(file, rows):
    with file.open("x", newline="", encoding="utf-8-sig") as stream:
        writer = csv.DictWriter(stream, fieldnames=list(dict.fromkeys(k for r in rows for k in r)))
        writer.writeheader()
        writer.writerows(rows)


def dump(file, item):
    with file.open("x", encoding="utf-8") as dst:
        json.dump(item, dst, ensure_ascii=False, indent=2, allow_nan=False)


def lines(path):
    with path.open(encoding="utf-8-sig") as f:
        for line in f:
            if line.strip():
                yield json.loads(line)


def dataset_eval(root, out):
    # 保留原工具的曝光和距离警告。不得用其返回值筛除病例或误作光学验码结论。
    report = out/"dataset_eval.json"
    cmd = [sys.executable, "-B", str(TOOLS/"dataset_eval.py"), "--root", str(root), "--report", str(report)]
    with (out/"dataset_eval.log").open("xb") as f:
        proc = subprocess.run(cmd, stdout=f, stderr=subprocess.STDOUT)
    check(proc.returncode in (0, 2) and report.exists(), "基础数据核验未完成，请查看 dataset_eval.log")
    return {x["sample_id"]: x for x in read_obj(report)["samples"]}


def inspect_video(video, status, ledger):
    probe = shutil.which("ffprobe")
    check(probe, "找不到 ffprobe")
    cmd = [probe, "-v", "error", "-show_entries", "stream=codec_type,width,height:frame=best_effort_timestamp_time",
           "-of", "json", str(video)]
    result = subprocess.run(cmd, capture_output=True)
    check(result.returncode == 0 and not result.stderr.strip(), "原片解码错误")
    report = json.loads(result.stdout)
    check(len(report["streams"]) == 1 and report["streams"][0]["codec_type"] == "video", "应为单视频流")
    stream = report["streams"][0]
    check((stream["width"], stream["height"]) == (status["videoWidth"], status["videoHeight"]), "视频尺寸不符")
    pts = [round(float(t["best_effort_timestamp_time"]) * 1e6) for t in report["frames"]]
    check(len(pts) == len(ledger) and all(abs(t - row["ptsUs"]) <= 1 for t, row in zip(pts, ledger)),
          "视频实解时间戳或帧数与帧表不符")


SPCT_FIELDS = ("spctStatus", "spctHDirection", "spctHPrism", "spctVDirection", "spctVPrism")


def spct_fields(meta):
    """参照值独立于光学可用性。空、实测零与历史版本分开保留。"""
    if "spct" not in meta:
        return {"spctStatus": "NOT_RECORDED"}
    obj = meta["spct"]
    if not isinstance(obj, dict):
        return {"spctStatus": "INVALID"}
    fields = {"spctStatus": obj.get("status")}
    for axis, key, directions in (("horizontal", "H", ("内", "外")), ("vertical", "V", ("右高", "左高"))):
        direction, value = obj.get(axis), obj.get(axis+"Prism")
        measured = type(value) in (float, int)
        if axis+"Prism" not in obj or not (
                (direction == "未测" and value is None) or
                (direction == "0" and measured and value == 0) or
                (direction in directions and measured and 0 < value < 1000)):
            return {"spctStatus": "INVALID"}
        fields["spct"+key+"Direction"] = direction
        fields["spct"+key+"Prism"] = value
    skipped = fields["spctHPrism"] is None and fields["spctVPrism"] is None
    if obj.get("status") != ("SKIPPED" if skipped else "RECORDED"):
        return {"spctStatus": "INVALID"}
    return fields


def verify_countdown(meta):
    # 1.7.0 未单列倒计时，实际光码起点仍须由两次单调时钟读数交叉核实。
    legacy = meta["appVersion"] == "1.7.0"
    expected = 3000 if legacy else 5000
    check(meta.get("countdownMs", 3000 if legacy else None) == expected and
          meta["startHostMs"] - meta["pressedHostMs"] == expected + 500, "倒计时或常亮缓冲与版本不符")
    return expected


def legacy_index(rows, prefix):
    # 仅复原原编码器采用的相对主机时刻，后续还须与全部实解帧逐一对照。
    check(len(rows) > len(prefix) == 1, "与旧版首帧索引故障不符")
    keys = ("sourceTimestampMs", "stage", "exposureSec", "exposureSource", "exposureLocked", "distanceCm")
    result = [dict(videoFrameIndex=i, engineFrameIndex=r["index"], hostTimeMs=r["timestampMs"],
                   ptsUs=(r["timestampMs"] - rows[0]["timestampMs"]) * 1000,
                   **{k: r.get(k) for k in keys}) for i, r in enumerate(rows)]
    check(result[0] == prefix[0], "首帧与旧版索引不符")
    return result


def verify_protocol(meta, report):
    cfg, plan = report["config"], report["fixedPlan"]
    check(meta["sessionId"] == report["sessionId"] and cfg["subjectId"] == meta["subjectId"]
          and cfg["glassesState"] == meta["glassesLabel"] == ("框架眼镜" if meta["glasses"] == "glasses" else "裸眼")
          and report["platform"] == meta["platform"] and report["deviceModel"] == meta["deviceModel"],
          "记录与报告身份不一致")
    check(meta["durationMs"] == 8000
          and meta["mirrored"] is False and cfg["targetDistanceCm"] == meta["targetDistanceCm"] == 33
          and cfg["distanceToleranceCm"] == meta["distanceToleranceCm"] == 3 and cfg["reactionBufferMs"] == 500
          and cfg["includeNear"] and cfg["nearDurationSec"] == 8 and not cfg["autoStartWhenReady"]
          and not any(cfg[k] for k in ("includeCover", "includeFar", "includePursuit")), "不符合 33 cm 看近 8 秒协议")
    check(not plan["dual"] and not plan["pilotIndex"] and plan["separationMm"] == 0
          and cfg["lightOffsetXMm"] == plan["fixationXMm"] == meta["fixationXMm"]
          and cfg["lightOffsetYMm"] == plan["fixationYMm"] == meta["fixationYMm"] == 47
          and cfg["fixationDotDiameterMm"] == meta["dotDiameterMm"] == 2.8
          and cfg["stimulusDiameterMm"] == plan["diameterMm"] == meta["diameterMm"] == 32
          and cfg["chipDurationMs"] == plan["chipMs"] == meta["chipMs"] == 125 and cfg["codingScheme"] == "M_SEQUENCE"
          and "".join(map(str, plan["slots"])) == SLOTS, "中心单灯灯位或码序不符")


def inspect(folder, baseline, row, synthetic, output):
    files = fingerprint(folder)
    meta = validate_id(folder, synthetic)
    row.update(spct_fields(meta))
    check("capture_status.json" in files, "缺少归档状态")
    status = read_obj(folder/"capture_status.json")
    check(status["sampleId"] == folder.name and status["protocol"] == PROTOCOL and status["take"] == meta["take"],
          "完成状态与样本不一致")
    row.update(take=meta["take"], platform=meta["platform"], model=meta["deviceModel"], appVersion=meta["appVersion"],
               gitCommit=meta["gitCommit"], guideDistance=meta.get("guideDistance", ""),
               state=status["sessionStatus"], complete=status["complete"], storageIssue=status["storageIssue"],
               brightnessChecks=status.get("brightnessChecks"), belowMax=status.get("belowMaxCallbacks"),
               minBrightness=status.get("minBrightnessSetting"), datasetWarnings=" | ".join(baseline["issues"]),
               exposureLockedRatio=baseline["exposure_locked_ratio"])
    report = read_obj(folder/"session_summary.json")
    verify_protocol(meta, report)
    row["countdownMs"] = verify_countdown(meta)
    row.update(termination=report.get("terminationReason"), width=report["sourceWidth"], height=report["sourceHeight"],
               videoWidth=status["videoWidth"], videoHeight=status["videoHeight"], medianFps=report["medianFps"])
    check(status["sessionStatus"] == report["sessionStatus"], "归档状态与会话状态不同")
    rows = list(lines(folder/"frames.jsonl"))
    events = list(lines(folder/"display_events.jsonl"))
    video = list(lines(folder/"video_frames.jsonl"))
    check(rows == report["frames"] and events == report["displayEvents"], "导出帧或显示事件与报告不一致")
    row.update(frames=len(rows), videoFrames=len(video), displayEvents=len(events),
               missingDistance=sum(not f.get("distanceCm") for f in rows),
               leftMissing=0, rightMissing=0)
    for j, (frame, eye) in enumerate(zip(rows, lines(folder/"eye_patches.jsonl"), strict=True), 1):
        check(frame["index"] == eye["engineFrameIndex"] == j and frame["timestampMs"] == eye["hostTimeMs"] and
              frame["stage"] == eye["stage"] == "NEAR_FIXATION", "眼区表未对齐")
        for side in ("left", "right"):
            if eye[side] is None:
                row[side+"Missing"] += 1
    with (folder/"frames.csv").open(encoding="utf-8-sig", newline="") as f:
        for frame, item in zip(rows, csv.DictReader(f), strict=True):
            check(int(item["index"]) == frame["index"] and int(item["timestamp_ms"]) == frame["timestampMs"],
                  "CSV 与记录未对齐")
    check(len(rows) == status["engineFrames"] == status["patchRows"] and len(video) == status["videoFrames"],
          "记录与归档计数不同")
    recovered = (meta["platform"] == "iOS" and meta["appVersion"] == "1.7.0"
                 and status["storageIssue"] == "MP4_INDEX" and status["fullDuration"]
                 and status["sessionStatus"] == "COMPLETED" and not status["complete"])
    if recovered:
        video = legacy_index(rows, video)
    previous = -1
    aligned = []
    camera_rows = []
    for i, mark in enumerate(video):
        n = mark["engineFrameIndex"]
        check(mark["videoFrameIndex"] == i and 1 <= n <= len(rows) and mark["hostTimeMs"] == rows[n-1]["timestampMs"]
              and mark.get("sourceTimestampMs") == rows[n-1].get("sourceTimestampMs")
              and mark["ptsUs"] > previous and (i == 0 or n > video[i-1]["engineFrameIndex"]), "原片索引未对齐")
        previous = mark["ptsUs"]
        stamp = mark.get("sourceTimestampMs")
        if stamp is not None and 0 <= mark["hostTimeMs"] - stamp <= 250:
            aligned.append(mark["hostTimeMs"] - stamp)
        if "camera2" in mark:
            camera = mark["camera2"]
            offset = camera["timebaseOffsetMs"]
            raw = camera["sensorTimestampMs"]
            check((stamp is None and offset is None) or
                  (offset is not None and raw + offset == stamp and 0 <= mark["hostTimeMs"] - stamp <= 250),
                  "相机原始时刻与换算时刻冲突")
            camera_rows.append(camera)
    if camera_rows:
        check(len(camera_rows) == len(video) and meta["platform"] == "Android", "Camera2 序列不完整")
        focal = [c["focalLengthPx"] for c in camera_rows if c.get("focalLengthPx")]
        row.update(cameraId=" ".join(sorted({c.get("cameraId", "") for c in camera_rows})),
                   sensorTimebase=" ".join(sorted({c["sensorTimebase"] for c in camera_rows})),
                   focalPxMedian=statistics.median(focal) if focal else None,
                   focalReported=sum(c["focalLengthReported"] for c in camera_rows))
    row.update(alignedFrames=len(aligned), unalignedFrames=len(video)-len(aligned),
               medianCaptureLatencyMs=statistics.median(aligned) if aligned else None)
    if video:
        inspect_video(folder/"original.mp4", status, video)
    if not status["complete"] and not recovered:
        row.update(archive="INCOMPLETE", reason="中断或未完整保存")
        return
    check(set(files) == FILENAMES - {"SHA256SUMS"} and status["fullDuration"] and (recovered or not status["storageIssue"])
          and status["sessionStatus"] == "COMPLETED" and len(video) == len(rows) > 0, "完成声明与实存文件冲突")
    attempts = report["attempts"]
    check(len(attempts) == 1 and attempts[0]["stage"] == "NEAR_FIXATION"
          and attempts[0]["startMs"] == meta["startHostMs"]
          and attempts[0]["endMs"] >= meta["startHostMs"] + 8000, "尝试时长或起点不符")
    check(all(a["timestampMs"] < b["timestampMs"] for a, b in zip(rows, rows[1:])), "帧时钟不单调")
    seen = set()
    for event in events:
        chip = event["chip"]
        check(0 <= chip < 64 and event["stage"] == "NEAR_FIXATION", "码片越界")
        on = int(SLOTS[chip])
        check(on == event["activeLightSlot"] and (event["intensity"] > 0.5) == bool(on)
              and (event["code"] > 0) == bool(on), "实发事件与码序不符")
        if on:
            check(event["activeLightOffsetXMm"] == meta["fixationXMm"]
                  and event["activeLightOffsetYMm"] == 47, "实发灯位与中心不符")
        seen.add(chip)
    if recovered:
        dest = output/"recovered"/folder.name
        dest.mkdir(parents=True)
        with (dest/"video_frames.jsonl").open("x", encoding="utf-8") as stream:
            for record in video:
                stream.write(json.dumps(record, ensure_ascii=False, allow_nan=False) + "\n")
        row["recoveredFrames"] = len(video)
    row.update(archive="RECOVERED_INDEX" if recovered else "COMPLETE", shownChips=len(seen), brightChips=sum(int(SLOTS[c]) for c in seen),
               spanMs=rows[-1]["timestampMs"]-rows[0]["timestampMs"],
               maxGapMs=max((b["timestampMs"]-a["timestampMs"] for a, b in zip(rows, rows[1:])), default=0),
               exposureSource=" ".join(sorted(set(f.get("exposureSource") or "" for f in rows))),
               intrinsicsSource=(report.get("auditMeta") or {}).get("intrinsicsSource"),
               callbackBelowMax=sum(e.get("screenBrightness", 0) < .999 for e in events))
    return report.get("fixedReview") or {}


def review(row, previous, prediction):
    eight = prediction["eight"]
    check(prediction["plan"]["dual"] is False and eight["durationMs"] == 8000, "复算配置错误")
    dose = ((prediction["shownChips"], prediction["shownUpper"], prediction["shownLower"]) == (64, 32, 0)
            and row["shownChips"] == 64 and row["brightChips"] == 32)
    clock_available = row.get("alignedFrames", 1) > 0
    valid = bool(eight["stable"] and dose and clock_available and eight["full"] is not None)
    reason = "CAMERA_CLOCK_UNALIGNED" if not clock_available else (
        eight["reason"] if dose else "INCOMPLETE_DISPLAY")
    row.update(replayed=True, doseComplete=dose, usable=valid,
               reason=reason, technicalReason=eight["reason"],
               flags=" ".join(eight["warnings"]), jointFrames=eight["jointFrames"], halfGap=eight["halfGap"],
               sixSuggested=prediction.get("suggestStopAtSix"), sixVsEightGap=prediction.get("sixVsEightGap"))
    old = previous.get("eight")
    if old:
        a, b = old["full"], eight["full"]
        same = (old["stable"] == eight["stable"] and old["reason"] == eight["reason"] and
                old["warnings"] == eight["warnings"] and ((not a and not b) or
                bool(a and b and all(math.isclose(a[k], b[k], abs_tol=.001) for k in AXES))))
        row["deviceReplayMatch"] = same
    for k, name in AXES.items():
        row[name] = eight["full"][k] if valid else None


def pair_rows(rows):
    groups = defaultdict(list)
    for row in rows:
        groups[row["subjectId"]].append(row)
    pairs = []
    for subject, group in sorted(groups.items()):
        saved = {i: [r for r in group if r.get("complete") and r.get("take") == i] for i in (1, 2)}
        # 不因首条失败将第二条改作首条，也不在重复编号中猜测患者身份。
        conflict = len({r["glasses"] for r in group}) != 1 or any(len(v) > 1 for v in saved.values())
        first, second = (v[0] if len(v) == 1 and not conflict else {} for v in saved.values())
        both = bool(first.get("usable") and second.get("usable"))
        pair = dict(subjectId=subject, glasses="CONFLICT" if conflict else group[0]["glasses"], attempts=len(group),
                    incomplete=sum(r.get("archive") != "COMPLETE" for r in group), conflict=conflict,
                    completePair=bool(first and second and first.get("archive") == second.get("archive") == "COMPLETE"),
                    bothUsable=both)
        for n, item in enumerate((first, second), 1):
            pair[f"sample{n}"] = item.get("sampleId")
            pair[f"reason{n}"] = item.get("reason", "CONFLICT" if conflict else "MISSING")
            pair[f"usable{n}"] = item.get("usable", False)
            for name in AXES.values():
                pair[f"{name}{n}"] = item.get(name)
                pair["absDiff_"+name] = abs(first[name]-second[name]) if both else None
        values = {tuple(r.get(k) for k in SPCT_FIELDS) for r in group if "spctStatus" in r}
        if len(values) == 1 and not conflict:
            pair.update(zip(SPCT_FIELDS, next(iter(values))))
        else:
            pair["spctStatus"] = "CONFLICT" if values else "NOT_RECORDED"
        pairs.append(pair)
    return pairs


def stats(rows, pairs):
    result = dict(attempts=len(rows), recovered=sum(r["archive"] == "RECOVERED_INDEX" for r in rows),
                  complete=sum(r["archive"] == "COMPLETE" for r in rows),
                  replayed=sum(r["replayed"] for r in rows), usable=sum(r["usable"] for r in rows),
                  subjects=len(pairs), completePairs=sum(p["completePair"] for p in pairs),
                  firstUsable=sum(p["usable1"] for p in pairs), bothUsable=sum(p["bothUsable"] for p in pairs),
                  noCameraClock=sum(r.get("reason") == "CAMERA_CLOCK_UNALIGNED" for r in rows),
                  needsReview=sum(p["conflict"] or p["spctStatus"] in ("CONFLICT", "INVALID") for p in pairs), replayMismatches=sum(
                      r.get("deviceReplayMatch") is False for r in rows), reasons=dict(Counter(r["reason"] for r in rows)))
    for key in AXES.values():
        values = [p["absDiff_"+key] for p in pairs if p["bothUsable"]]
        result["medianAbsDiff_"+key] = statistics.median(values) if values else None
    return result


def process(root, out, synthetic):
    check(shutil.which("ffprobe"), "原片核验需要 ffprobe")
    items = sorted(x for x in root.iterdir() if NAME.fullmatch(x.name)) if root.is_dir() else []
    if synthetic:
        for item in items:
            validate_id(item, True)
    snapshots = dataset_eval(root, out) if items else {}
    rows, batch, originals = [], [], {}
    for folder in items:
        match = NAME.fullmatch(folder.name)
        row = dict(sampleId=folder.name, subjectId=match[1], glasses=match[2], targetDistanceCm=33, take=None,
                   archive="INVALID", replayed=False, usable=False, reason="ARCHIVE_ERROR")
        rows.append(row)
        try:
            previous = inspect(folder, snapshots[folder.name], row, synthetic, out)
            if previous is not None:
                originals[folder.name] = previous
                batch.append((folder, out/"review"/(folder.name+".json")))
        except (OSError, KeyError, TypeError, ValueError, IndexError) as problem:
            row["issue"] = str(problem)
    # 断电遗留的未封包目录另存。若后续拿到同名完整包，仍保留快照，但不重复计数。
    partial = root.parent/(root.name+"-fragments")
    if partial.is_dir():
        for f in sorted(partial.iterdir()):
            m = NAME.fullmatch(f.name)
            if m and not (root/f.name).exists():
                rows.append(dict(sampleId=f.name, subjectId=m[1], glasses=m[2], targetDistanceCm=33,
                                 archive="UNSEALED", replayed=False, usable=False, reason="UNSEALED"))
    check(rows, "未找到可核对的记录")
    table(out/"audit.csv", rows)
    if batch:
        try:
            fixed_replay.run(batch, out)
        except subprocess.CalledProcessError as ex:
            print("部分记录无法复算，保留对应行和核验结果", ex.returncode)
        lookup = {r["sampleId"]: r for r in rows}
        for sample, file in batch:
            row = lookup[sample.name]
            try:
                review(row, originals[sample.name], read_obj(file))
            except (OSError, TypeError, ValueError, KeyError) as ex:
                row.update(reason="REPLAY_ERROR", replayed=False, usable=False, issue=str(ex))
    pairs = pair_rows(rows)
    result = dict(protocol=PROTOCOL, synthetic=synthetic, total=stats(rows, pairs))
    for group in ("bare", "glasses"):
        part = [r for r in rows if r["glasses"] == group]
        result[group] = stats(part, [p for p in pairs if p["glasses"] == group])
    table(out/"spct.csv", [{k: p.get(k) for k in ("subjectId", "glasses", "sample1", "sample2", *SPCT_FIELDS)}
                           for p in pairs])
    table(out/"recordings.csv", rows)
    table(out/"pairs.csv", pairs)
    dump(out/"summary.json", result)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--source", type=Path, help="保存到电脑的 ZIP、ClinicalS1 或单条目录")
    mode.add_argument("--iphone", action="store_true", help="通过 USB 增量读取临床版文档")
    mode.add_argument("--android", nargs="?", const="latest", help="通过 adb 拉取 Download 下最新或指定的 S1 导出包")
    mode.add_argument("--replay", action="store_true", help="不导入，复算已入库全部记录")
    parser.add_argument("--bundle", help="重签后的临床版 iOS Bundle ID")
    parser.add_argument("--out", type=Path, help="新的核验和复算目录")
    parser.add_argument("--test-root", type=Path, help="仅用于合成输入或模拟器回放的隔离目录")
    args = parser.parse_args()
    synthetic = args.test_root is not None
    data = args.test_root.resolve() if synthetic else DATA.resolve()
    if synthetic:
        check(not data.is_relative_to(DATA.resolve()) and not args.iphone, "模拟数据不得进入正式库")
    root = data/"ClinicalS1"
    out = (args.out or TOOLS.parent/"build/clinical17/offline"/datetime.now().strftime("%Y%m%d-%H%M%S-%f")).resolve()
    check(not out.is_relative_to(DATA.resolve()) and not out.is_relative_to(data) and not out.exists()
          and (not args.source or not out.is_relative_to(args.source.resolve())), "请指定独立的新输出目录")
    check(shutil.which("ffprobe"), "请安装 FFmpeg 并将 ffprobe 加入 PATH")
    out.mkdir(parents=True)
    print("核验输出", out, flush=True)
    if not args.replay:
        transfer = ingest(args, root, synthetic)
        dump(out/"import.json", transfer)
        print("新增", len(transfer["imported"]), "已有", len(transfer["duplicate"]), "待封包", len(transfer["fragments"]))
    total = process(root, out, synthetic)["total"]
    print("尝试 %d 条，档案完整 %d 条，复算 %d 条，双条均可用 %d/%d 例" %
          (total["attempts"], total["complete"], total["replayed"], total["bothUsable"], total["subjects"]))
    if total["recovered"]:
        print("已单独恢复 %d 条旧版视频索引，保留原状态，不计入完成配对" % total["recovered"])
    if total["noCameraClock"]:
        print("有 %d 条记录无一帧可匹配相机时钟，请核查设备时基和视频帧表" % total["noCameraClock"])
    # 单纯光学拒判与现场中断是研究记录。整条相机时钟丢失应明确提示技术复核。
    return 2 if (total["needsReview"] or total["replayMismatches"] or total["noCameraClock"] or
                 any(k in total["reasons"] for k in ("ARCHIVE_ERROR", "REPLAY_ERROR", "UNSEALED"))) else 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, zipfile.BadZipFile, subprocess.CalledProcessError, RuntimeError) as exc:
        print("未完成", exc, file=sys.stderr)
        raise SystemExit(1)
