"""EXP-156 的纯 RGB 缓存对照。先预测后配对，TrueDepth 不进入测距端。"""
import argparse
import csv
import hashlib
import json
from pathlib import Path
from statistics import mean
import subprocess

from fixed_replay import compile_bridge, ROOT, DATA


def sha(path):
    with path.open("rb") as f:
        h = hashlib.sha256()
        for chunk in iter(lambda: f.read(1048576), b""):
            h.update(chunk)
    return h.hexdigest()


def stats(rows):
    result = {"n": len(rows), "reference": sum(bool(r["referenceCm"]) for r in rows)}
    for key in ("lab", "base", "guide"):
        paired = [(float(r[key+"Cm"]), float(r["referenceCm"])) for r in rows if r["referenceCm"] and r[key+"Cm"]]
        diff = [x-y for x, y in paired]
        err = sorted(map(abs, diff))
        at = (len(err)-1) * .95
        chosen = [float(r["referenceCm"]) for r in rows if r["referenceCm"] and r[key+"Ready"] == "1"]
        result[key] = dict(paired=len(err), mae=mean(err), bias=mean(diff),
                           p95=err[int(at)]+(at-int(at))*(err[min(int(at)+1, len(err)-1)]-err[int(at)]),
                           ready=len(chosen), outside=sum(abs(x-33) > 3 for x in chosen))
    return result


def main(root, out):
    if out.is_relative_to(DATA.resolve()) or out.is_relative_to(root):
        raise ValueError("输出应使用独立的新目录")
    out.mkdir(parents=True, exist_ok=False)
    cp = compile_bridge(out, "ClinicalGuideReplay.java")
    model = sha(ROOT/"core/camera/src/main/assets/face_landmarker.task")
    labels = ("A0", "A1", "A2", "B1")
    for label in labels:
        cache = root/"rgb-only/cache"/label
        meta = json.loads((cache/"rgb.json").read_text("utf-8"))
        if meta["sha256"]["face_landmarker.task"] != model or sha(cache/"rgb.bin") != meta["sha256"]["rgb.bin"]:
            raise ValueError("模型或纯 RGB 输入与原记录不同")
        with (cache/"rgb.bin").open("rb") as src, (out/f"{label}.csv").open("xb") as dst:
            subprocess.run(["java", "-cp", cp, "ClinicalGuideReplay"], stdin=src, stdout=dst, check=True)
    report, all_rows = {}, []
    for label in labels:
        rows = []
        with (out/f"{label}.csv").open() as a, (root/"compare02"/label/"replay/frames.csv").open(encoding="utf-8-sig") as b:
            for p, t in zip(csv.DictReader(a), csv.DictReader(b), strict=True):
                if any(p[k] != t[k] for k in ("index", "sourceUs", "ptsUs")):
                    raise ValueError("参考帧未对齐")
                rows.append(dict(**p, clip=label, referenceCm=t["referenceCm"], reason=t["reason"], motion=t["motion"]))
        report[label] = stats(rows)
        all_rows.extend(rows)
    with (out/"paired.csv").open("x", encoding="utf-8-sig", newline="") as f:
        table = csv.DictWriter(f, fieldnames=list(all_rows[0]))
        table.writeheader()
        table.writerows(all_rows)
    report["total"] = stats(all_rows)
    for motion in sorted({r["motion"] for r in all_rows}):
        subset = [r for r in all_rows if r["motion"] == motion and r["referenceCm"]]
        if len(subset) > 15:
            report["motion_" + motion] = stats(subset)
    (out/"report.json").write_text(json.dumps(report, indent=2), "utf-8")
    print(report["total"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    a = parser.parse_args()
    main(a.root.resolve(), a.out.resolve())
