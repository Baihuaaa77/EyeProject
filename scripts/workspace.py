"""只读列出 Git 登记的工作树。在任一工作树运行，无需安装第三方库。"""

from pathlib import Path
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]
ROLES = {
    "master": "正常版",
    "feat/gamified-screenings": "游戏版",
    "feat/strabismus-lab-ios": "独立斜视研究",
    "codex/strabismus-clinical-1-7": "独立临床采集",
}


def worktree_status(path):
    # 不刷新索引，也不展开未跟踪目录中的实验数据。
    status = subprocess.run(
        ["git", "--no-optional-locks", "status", "--porcelain", "-z", "-unormal"],
        cwd=path, stdout=subprocess.PIPE,
    )
    if status.returncode:
        return "状态未知"
    return "有本地改动" if status.stdout else "干净"


def main():
    result = subprocess.run(
        ["git", "worktree", "list", "--porcelain", "-z"], cwd=ROOT, stdout=subprocess.PIPE
    )
    if result.returncode:
        return result.returncode

    lines = ["与本地记录的上游比较，未联网刷新。"]
    for record in result.stdout.decode("utf-8").strip("\0").split("\0\0"):
        # Git 用空字符分隔字段，目录名可含空格和中文。
        fields = {}
        for field in record.split("\0"):
            key, _, value = field.partition(" ")
            fields[key] = value
        if "bare" in fields:
            continue
        path = Path(fields["worktree"])
        branch = fields.get("branch", "").removeprefix("refs/heads/")
        role = ROLES.get(branch, "其他分支" if branch else "分离头指针")
        missing = "prunable" in fields or not (path / ".git").exists()
        status = "目录不可用" if missing else worktree_status(path)
        if not missing and branch:
            count = subprocess.run(
                ["git", "--no-optional-locks", "rev-list", "--left-right", "--count", "HEAD...@{upstream}"],
                cwd=path, capture_output=True, text=True,
            )
            if count.returncode:
                status += " · 无法比较上游"
            else:
                ahead, behind = count.stdout.split()
                status += f" · 领先 {ahead} / 落后 {behind}" if (ahead, behind) != ("0", "0") else " · 已对齐"
        marker = "当前" if path == ROOT else "    "
        lines.append(f"{marker}  {role}  {branch}  {fields.get('HEAD', '')[:8]}  {status}\n      {path}")
    sys.stdout.buffer.write(("\n".join(lines) + "\n").encode("utf-8"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
