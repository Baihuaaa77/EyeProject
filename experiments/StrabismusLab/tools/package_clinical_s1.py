"""把当前源码对应的 KMP/JVM 复算器及最小导入工具打成离线包。"""
import argparse
import hashlib
import os
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

from fixed_replay import DATA, TOOLS, libraries, portable_libraries


def build(folder: Path):
    folder = folder.resolve()
    if folder.is_relative_to(DATA.resolve()) or folder.exists():
        raise ValueError("打包目录须为数据根之外的新目录")
    runtime = folder/"tools/runtime"
    runtime.mkdir(parents=True)
    jars = libraries()
    with tempfile.TemporaryDirectory() as classes:
        subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, jars)),
                        "-d", classes, str(TOOLS/"FixedReplay.java")], check=True)
        with zipfile.ZipFile(runtime/"FixedReplay.jar", "x", zipfile.ZIP_DEFLATED) as z:
            z.write(Path(classes)/"FixedReplay.class", "FixedReplay.class")
    for jar in jars:
        shutil.copyfile(jar, runtime/jar.name)
    sums = "".join(f"{hashlib.sha256(x.read_bytes()).hexdigest()}  {x.name}\n" for x in sorted(runtime.glob("*.jar")))
    (runtime/"SHA256SUMS").write_text(sums, encoding="utf-8", newline="\n")
    portable_libraries(runtime)
    for src in ("dataset_eval.py", "clinical_import.py", "clinical_s1.py", "fixed_replay.py"):
        shutil.copyfile(TOOLS/src, folder/"tools"/src)
    for src, dst in (("README.md", "使用说明.md"), ("医生操作单.md", "医生操作单.md")):
        shutil.copyfile(TOOLS.parent/"clinical"/src, folder/dst)
    # 使用系统已有的离线工具。启动器不联网安装软件，不读用户配置或设置签名。
    for title, option in (("01-拖入导出包或目录", '--source "%~1"'), ("02-已配对iPhone导入", "--iphone"),
                          ("03-已调试安卓导入", "--android"), ("04-只复算", "--replay")):
        body = ["@echo off", "setlocal", "set PYTHONUTF8=1"]
        if "--source" in option:
            body += ['if "%~1"=="" (', '  echo Drag the ZIP file or ClinicalS1 folder onto this script.',
                     "  pause", "  exit /b 1", ")"]
        body += [f'python -B "%~dp0tools\\clinical_s1.py" {option}', 'set "RESULT=%ERRORLEVEL%"',
                 "pause", "exit /b %RESULT%"]
        (folder/(title+".cmd")).write_bytes(("\r\n".join(body)+"\r\n").encode("ascii"))
    filename = folder.with_suffix(".zip") if "." not in folder.name else folder.parent/(folder.name+".zip")
    with zipfile.ZipFile(filename, "x", zipfile.ZIP_DEFLATED, allowZip64=True) as archive:
        for path in sorted(folder.rglob("*")):
            if path.is_file():
                archive.write(path, path.relative_to(folder.parent).as_posix())
    return filename


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    print(build(parser.parse_args().folder))
