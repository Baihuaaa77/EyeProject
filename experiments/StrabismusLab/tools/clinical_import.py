"""独立眼位采集版 S1 的只读导入。压缩包中的文件名从不作为任意相对路径解压。"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import subprocess
import tempfile
import zipfile

from fixed_replay import DATA

PROTOCOL = "S1-33-CENTER-8-V1"
NAME = re.compile(r"(S1-[0-9A-F]{4}-(?!0000)\d{4})_33cm_(bare|glasses)_(\d{13})", re.ASCII)
FILENAMES = frozenset({"dataset_meta.json", "capture_status.json", "original.mp4", "eye_patches.jsonl",
                       "display_events.jsonl", "frames.csv", "frames.jsonl", "video_frames.jsonl",
                       "session_summary.json", "SHA256SUMS"})
MIB = 1024 * 1024


def check(condition, message):
    if not condition:
        raise ValueError(message)


def sha256(path):
    with path.open("rb") as f:
        digest = hashlib.sha256()
        for block in iter(lambda: f.read(MIB), b""):
            digest.update(block)
    return digest.hexdigest()


def read_obj(path):
    obj = json.loads(path.read_text(encoding="utf-8-sig"))
    check(isinstance(obj, dict), "无效 JSON 对象")
    return obj


def check_file(filename, size):
    check(filename in FILENAMES, f"采集包内出现非协议文件 {filename!r}")
    limit = 512 if filename == "original.mp4" else 1 if filename in (
        "dataset_meta.json", "capture_status.json", "SHA256SUMS") else 128
    check(0 <= size <= limit * MIB, f"{filename} 大小异常")


def ordinary(path):
    return not (path.is_symlink() or getattr(os.path, "isjunction", lambda p: False)(path))


def stage_zip(source, work):
    with zipfile.ZipFile(source) as archive:
        total = 0
        for entry in archive.infolist():
            name = entry.filename
            part = PurePosixPath(name)
            check(part.parts and not part.is_absolute() and ".." not in part.parts and "\\" not in name and ":" not in name
                  and not stat.S_ISLNK(entry.external_attr >> 16), "导出包路径无效")
            if entry.is_dir() or part.parts[0] == "__MACOSX" or part.name.startswith("."):
                continue
            path = part.parts[1:] if part.parts[0] == "ClinicalS1" else part.parts
            check(len(path) == 2 and NAME.fullmatch(path[0]), "需要眼位采集版导出的 ZIP 或 ClinicalS1 目录")
            sample, file = path
            check_file(file, entry.file_size)
            total += entry.file_size
            check(total <= 256 * 1024 * MIB, "导出包展开后过大，请分批导入")
            (work/sample).mkdir(exist_ok=True)
            with archive.open(entry) as src, (work/sample/file).open("xb") as dst:
                shutil.copyfileobj(src, dst, MIB)


def stage_folder(source, work):
    folder = source/"ClinicalS1" if (source/"ClinicalS1").is_dir() else source
    check(ordinary(folder) and folder.is_dir(), "不导入链接目录或非目录")
    items = [folder] if NAME.fullmatch(folder.name) else sorted(folder.iterdir())
    for src in items:
        if src.name.startswith("."):
            continue
        check(ordinary(src) and src.is_dir() and NAME.fullmatch(src.name), "请选择 ClinicalS1 导出目录或单条记录")
        dest = work/src.name
        dest.mkdir()
        for path in src.iterdir():
            if path.name.startswith("."):
                continue
            check(ordinary(path) and path.is_file(), "不导入链接或目录内的子目录")
            check_file(path.name, path.stat().st_size)
            with path.open("rb") as f, (dest/path.name).open("xb") as g:
                shutil.copyfileobj(f, g, MIB)


def stage_android(work, remote):
    # 只允许读取医生在本机 Download 主目录明确保存的 S1 文件。
    candidates = subprocess.check_output(["adb", "shell", "ls", "-1", "/sdcard/Download"], text=True,
                                         encoding="utf-8", errors="replace").splitlines()
    names = sorted(x.strip() for x in candidates if re.fullmatch(r"ClinicalS1-[0-9]{13}\.zip", x.strip()))
    if remote == "latest":
        check(names, "请先在安卓端点导出数据，保存到 Download 根目录")
        remote = names[-1]
    check(remote in names, "没有找到指定的 ClinicalS1 导出包")
    print("读取安卓本地导出包", remote)
    with tempfile.TemporaryDirectory(dir=work.parent) as temp:
        copy = Path(temp)/remote
        subprocess.run(["adb", "pull", "/sdcard/Download/" + remote, str(copy)], check=True)
        stage_zip(copy, work)


async def stage_ios(work, root, bundle):
    from pymobiledevice3.lockdown import create_using_usbmux
    from pymobiledevice3.services.house_arrest import HouseArrestService
    from pymobiledevice3.services.installation_proxy import InstallationProxyService
    from pymobiledevice3.usbmux import list_devices

    phones = [x for x in await list_devices() if x.connection_type == "USB"]
    check(len(phones) == 1, "请只连接一部已信任并解锁的 iPhone")
    skipped = []
    async with await create_using_usbmux(serial=phones[0].serial, autopair=False, connection_type="USB") as client:
        async with InstallationProxyService(client) as service:
            apps = await service.get_apps(application_type="User")
        ids = [k for k, app in apps.items() if app.get("CFBundleExecutable") == "StrabismusClinical"
               and (not bundle or k == bundle)]
        check(len(ids) == 1, "未找到唯一的眼位采集版，可用 --bundle 指定重签后的临床包名")
        async with await HouseArrestService.create(client, ids[0], documents_only=True) as device:
            folder = "/Documents/ClinicalS1"
            for name in sorted(await device.listdir(folder)):
                if not NAME.fullmatch(name):
                    continue
                source = f"{folder}/{name}"
                files = set(x for x in await device.listdir(source) if not x.startswith("."))
                check(files.issubset(FILENAMES), "手机上出现非协议文件，请单独检查")
                # 先读体积小的签收清单。已存在的样本仍重验本机文件，避免沿用坏拷贝。
                sums = None
                if "SHA256SUMS" in files:
                    check_file("SHA256SUMS", int((await device.stat(source+"/SHA256SUMS"))["st_size"]))
                    sums = await device.get_file_contents(source+"/SHA256SUMS")
                if sums and (root/name/"SHA256SUMS").is_file() and (root/name/"SHA256SUMS").read_bytes() == sums:
                    check(set(fingerprint(root/name)) | {"SHA256SUMS"} == files, "手机文件集合有变化")
                    skipped.append(name)
                    continue
                dest = work/name
                dest.mkdir()
                for file in sorted(files):
                    full = source + "/" + file
                    info = await device.stat(full)
                    check(info["st_ifmt"] == "S_IFREG", "手机记录不是普通文件")
                    check_file(file, info["st_size"])
                    data = await device.get_file_contents(full)
                    check(len(data) == info["st_size"], f"{name}/{file} 传输不完整")
                    (dest/file).write_bytes(data)
                check(set(x for x in await device.listdir(source) if not x.startswith(".")) == files and
                      (sums is None or (dest/"SHA256SUMS").read_bytes() == sums), "手机仍在保存，请完成后再导入")
    return skipped


def fingerprint(folder, unsealed=False):
    check(ordinary(folder) and folder.is_dir(), "采集目录无效")
    actual = {}
    for path in folder.iterdir():
        if path.name.startswith("."):
            continue
        check(ordinary(path) and path.is_file(), "采集目录中不能包含链接")
        check_file(path.name, path.stat().st_size)
        if path.name != "SHA256SUMS":
            actual[path.name] = sha256(path)
    seal = folder/"SHA256SUMS"
    if unsealed and not seal.exists():
        return actual
    check(seal.is_file(), f"{folder.name} 缺少 SHA256SUMS")
    claimed = {}
    for line in seal.read_text("utf-8").splitlines():
        match = re.fullmatch(r"([0-9a-f]{64})  ([a-zA-Z0-9._]+)", line)
        check(match and match[2] not in claimed, "SHA256SUMS 格式无效或文件重复")
        claimed[match[2]] = match[1]
    check(claimed and actual == claimed, f"{folder.name} 文件摘要不符，保留现有文件，请重导")
    return actual


def validate_id(folder, synthetic):
    obj = read_obj(folder/"dataset_meta.json")
    match = NAME.fullmatch(folder.name)
    check(match and obj.get("sampleId") == match[0] and obj.get("subjectId") == match[1]
          and obj.get("glasses") == match[2] and obj.get("pressedAtEpochMs") == int(match[3])
          and type(obj.get("take")) is int and obj.get("take") in (1, 2)
          and obj.get("protocol") == PROTOCOL and obj.get("schema") == 1,
          f"{folder.name} 样本标识与元数据不一致")
    model = obj.get("deviceModel", "")
    simulated = model in ("SYNTHETIC", "SIMULATOR") or str(model).startswith("Google sdk_gphone")
    check(bool(model) and simulated == synthetic,
          "模拟记录必须使用 --test-root，真人记录只能进入 StrabismusDataset")
    return obj


def commit_batch(work, root, synthetic, skipped=()):
    # 全批次先验收。相同样本逐文件比对，既不覆盖同名异内容记录，也不改动手机或输入包。
    queue, duplicate, fragments = [], list(skipped), []
    for source in sorted(work.iterdir()):
        check(NAME.fullmatch(source.name), "目录编号异常")
        stamps = fingerprint(source, unsealed=True)
        if not stamps and not (source/"SHA256SUMS").is_file():
            # 建目录后即被中断，没有数据可保存。不因空目录丢掉同批其余档案。
            continue
        validate_id(source, synthetic)
        if not (source/"SHA256SUMS").exists():
            key = hashlib.sha256(json.dumps(stamps, sort_keys=True).encode()).hexdigest()
            destination = root.parent/(root.name+"-fragments")/source.name/key
            fragments.append(source.name)
        else:
            destination = root/source.name
        if destination.exists():
            check(fingerprint(destination, unsealed=destination.parent != root) == stamps,
                  f"{source.name} 已存在不同记录，拒绝覆盖")
            duplicate.append(source.name)
        else:
            queue.append((source, destination))
    check(queue or duplicate, "找不到可导入的采集记录")
    for source, dest in queue:
        check(not dest.exists() and dest.resolve().is_relative_to(root.parent.resolve()), "导入冲突")
        dest.parent.mkdir(parents=True, exist_ok=True)
        source.rename(dest)
    return dict(imported=[dest.name for _, dest in queue if dest.parent == root], duplicate=duplicate, fragments=fragments)


def ingest(args, root, synthetic):
    import asyncio
    root.parent.mkdir(parents=True, exist_ok=True)
    if args.source:
        src = args.source.resolve(strict=True)
        check(not root.is_relative_to(src) and not src.is_relative_to(root) and not root.parent.is_relative_to(src),
              "来源和归档目录不能重叠，已入库数据请用 --replay")
    with tempfile.TemporaryDirectory(prefix=".collect_s1_", dir=root.parent) as temp:
        work = Path(temp)
        skipped = []
        if args.iphone:
            skipped = asyncio.run(stage_ios(work, root, args.bundle))
        elif args.android:
            stage_android(work, args.android)
        elif src.is_file():
            stage_zip(src, work)
        else:
            stage_folder(src, work)
        return commit_batch(work, root, synthetic, skipped)
