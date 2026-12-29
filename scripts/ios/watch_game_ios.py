"""游戏版推送后监测 Mac 排队。独立于主工作流，避免主任务取消时无法重试。"""
import json
import os
import subprocess
import time
from datetime import datetime, timezone

BRANCH = "feat/gamified-screenings"
MAIN = "verify-dual-platform.yml"
BACKUP = "game-ipa-intel.yml"
IOS_JOB = "iOS 共用算法与模拟器测试（不需要签名）"
QUEUE_SECONDS = 180


def api(path, body=None):
    command = ["gh", "api", f"repos/{os.environ['GITHUB_REPOSITORY']}/{path}"]
    if body is not None:
        command.extend(["--method", "POST", "--input", "-"])
    # 读请求容忍短时网络波动。写操作不盲重放，避免重复分配 Mac。
    for attempt in range(3):
        try:
            result = subprocess.run(command, text=True, capture_output=True, timeout=35,
                                    input=json.dumps(body) if body is not None else None)
            if result.returncode:
                raise RuntimeError(f"{path}: {result.stderr.strip()}")
            return json.loads(result.stdout) if result.stdout.strip() else {}
        except (RuntimeError, subprocess.TimeoutExpired, json.JSONDecodeError):
            if body is not None or attempt == 2:
                raise
            time.sleep(5)


def runs(workflow, sha, event):
    data = api(f"actions/workflows/{workflow}/runs?event={event}&head_sha={sha}&per_page=20")
    return [r for r in data["workflow_runs"] if r["head_branch"] == BRANCH and r["head_sha"] == sha]


def capacity_failure(job):
    if job["conclusion"] not in ("failure", "cancelled", "timed_out"):
        return False
    check = job["check_run_url"].split("/")[-1]
    annotations = api(f"check-runs/{check}/annotations")
    return any("not acquired by runner" in item["message"].lower() or
               "capacity constraints" in item["message"].lower() for item in annotations)


def decide(run, job, elapsed, dispatched, is_capacity=capacity_failure):
    # 一旦开始执行步骤，代码、依赖或测试失败都交给主流程报告。
    if any(step.get("started_at") for step in (job.get("steps") or [])):
        return "done"
    if run["run_attempt"] != 1:
        return "done"
    if job["status"] == "completed":
        if not is_capacity(job):
            return "done"
        if not dispatched:
            return "backup"
        # GitHub 只允许对已结束的工作流发起单项重跑。
        return "retry" if run["status"] == "completed" else "wait"
    if run["status"] == "completed":
        return "done"
    if not dispatched and elapsed >= QUEUE_SECONDS:
        return "backup"
    return "wait"


def watch(sha):
    dispatched = False
    deadline = time.monotonic() + 26 * 60
    while time.monotonic() < deadline:
        active = runs(MAIN, sha, "push")
        if active:
            run = active[0]
            data = api(f"actions/runs/{run['id']}/jobs?filter=latest")
            job = next((j for j in data["jobs"] if j["name"] == IOS_JOB), None)
            if job:
                started = datetime.fromisoformat(job["created_at"].replace("Z", "+00:00"))
                elapsed = (datetime.now(timezone.utc) - started).total_seconds()
                action = decide(run, job, elapsed, dispatched)
                print(f"主流程 {run['id']}，iOS {job['id']}，{int(elapsed)} 秒，{action}", flush=True)
                if action == "done":
                    return
                if action in ("backup", "retry"):
                    if api(f"git/ref/heads/{BRANCH}")["object"]["sha"] != sha:
                        print("分支已更新，停止处理旧提交。")
                        return
                    if action == "retry":
                        api(f"actions/jobs/{job['id']}/rerun", {})
                        print("已申请重跑一次 ARM 构建及模拟器回归。")
                        return
                    if not any(r["conclusion"] in (None, "success") for r in runs(BACKUP, sha, "workflow_dispatch")):
                        api(f"actions/workflows/{BACKUP}/dispatches",
                            {"ref": BRANCH, "inputs": {"expected_sha": sha}})
                        print("已启动 Intel 备用真机包。")
                    dispatched = True
            elif run["status"] == "completed":
                return
        time.sleep(30)
    raise RuntimeError("等待主流程超时，请检查双端回归和 Intel 备用任务。")


if __name__ == "__main__":
    watch(os.environ["GITHUB_SHA"])
