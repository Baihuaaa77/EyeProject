"""从只读真机日志批量调用与 App 相同的共享 KMP 复算器。"""
import os
import subprocess
from hashlib import sha256
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ROOT = TOOLS.parents[2]
DATA = Path("E:/MyProjects/AierEye/StrabismusDataset")


def compile_bridge(output, bridge):
    output = Path(output).resolve()
    if output.is_relative_to(DATA.resolve()):
        raise ValueError("请使用独立的 build 目录存放结果")
    classes = output / "jvm"
    classes.mkdir(parents=True, exist_ok=True)
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home()/".gradle"))/"caches/modules-2/files-2.1"
    jars = []
    for module in ("screening", "model", "domain"):
        choices = list((ROOT/"shared"/module/"build/libs").glob("*-jvm-*.jar"))
        if len(choices) != 1:
            raise RuntimeError(f"需先运行 gradlew -p shared :{module}:jvmJar，当前有 {len(choices)} 个候选")
        jars.extend(choices)
    for name, version in [("kotlin-stdlib", "2.4.21"), ("kotlinx-serialization-core-jvm", "1.9.0"),
                          ("kotlinx-serialization-json-jvm", "1.9.0"), ("kotlinx-coroutines-core-jvm", "1.10.2")]:
        org = "org.jetbrains.kotlin" if name == "kotlin-stdlib" else "org.jetbrains.kotlinx"
        jars.append(next((cache/org/name/version).glob(f"*/{name}-{version}.jar")))
    cp = os.pathsep.join(map(str, [classes]+jars))
    (output/"audit-jars.txt").write_text("".join(
        f"{sha256(f.read_bytes()).hexdigest()}  {f.name}\n" for f in jars), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", cp, "-d", str(classes),
                    str(TOOLS/bridge)], check=True)
    return cp


def run(batch, output):
    output = Path(output).resolve()
    cp = compile_bridge(output, "FixedReplay.java")
    manifest = output/"replay-inputs.tsv"
    items = [(Path(src).resolve(), Path(dst).resolve()) for src, dst in batch]
    if any(not dst.is_relative_to(output) or dst.is_relative_to(src) for src, dst in items):
        raise ValueError("结果必须保存在独立输出目录")
    manifest.write_text("".join(f"{s}\t{d}\n" for s, d in items), encoding="utf-8")
    if items:
        subprocess.run(["java", "-Xmx1536m", "-cp", cp, "FixedReplay", str(manifest)], check=True)
