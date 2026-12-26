"""从只读真机日志批量调用与 App 相同的共享 KMP 复算器。"""
import os
import subprocess
from hashlib import sha256
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ROOT = TOOLS.parent.parent.parent
DATA = Path("E:/MyProjects/AierEye/StrabismusDataset")


def libraries():
    """只从当前检出版本的构建目录取研究引擎。打包时一并固定依赖和摘要。"""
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
    return jars


def portable_libraries(folder):
    jars = []
    for line in (folder/"SHA256SUMS").read_text("utf-8").splitlines():
        digest, filename = line.split("  ", 1)
        path = folder/filename
        if path.name != filename or path.suffix != ".jar" or path.is_symlink() or not path.is_file() or \
                sha256(path.read_bytes()).hexdigest() != digest:
            raise ValueError(f"离线复算组件不完整 {filename}")
        jars.append(path)
    if len(jars) != 8 or not any(p.name == "FixedReplay.jar" for p in jars):
        raise ValueError("缺少复算引擎，请重新解压")
    return jars


def compile_bridge(output, bridge):
    output = Path(output).resolve()
    if output.is_relative_to(DATA.resolve()):
        raise ValueError("请使用独立的 build 目录存放结果")
    folder = TOOLS/"runtime"
    portable = bridge == "FixedReplay.java" and folder.is_dir()
    jars = portable_libraries(folder) if portable else libraries()
    classes = output / "jvm"
    cp = os.pathsep.join(map(str, ([] if portable else [classes])+jars))
    (output/"audit-jars.txt").write_text("".join(
        f"{sha256(f.read_bytes()).hexdigest()}  {f.name}\n" for f in jars), encoding="utf-8")
    if portable:
        return cp
    classes.mkdir(parents=True, exist_ok=True)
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
