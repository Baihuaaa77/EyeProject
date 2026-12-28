# 工作树与版本管理

从所在工作树的根目录运行 `python -B scripts/workspace.py`。按任务选择工作树，再检查目标路径的改动。目录名称只用于本机定位，分支和提交以 Git 输出为准。

| 任务 | 长期分支 | 本机路径（相对 EyeProject） |
|---|---|---|
| 眼健康助手正常版 | `master` | `build/worktrees/standard-master` |
| 眼健康助手游戏版 | `feat/gamified-screenings` | `build/worktrees/gamified-screenings` |
| 科研采集、算法、实验记录与论文 | `feat/strabismus-lab-ios` | 根目录 |
| 医院用独立眼位采集，Android 和 iOS | `codex/strabismus-clinical-1-7` | `build/worktrees/strabismus-clinical17` |

## 开发与发布

- 同一份仓库历史保留四个工作入口。不要在根目录切换产品分支、复制整棵工作树或整目录清空 `build/`。仓库根目录含活动工作树，科研模块的构建目录还有实验依据。
- 科研树包含临床版的历史基线。临床版本只从临床树发布。共享算法在科研树验证后，按提交选取需要的改动，在临床树重新验证双端和导入。医院采集中冻结的协议如需调整，另记协议版本与适用批次。
- 新版本在对应长期分支上开发。短期试验可按任务建临时分支。结束前核对未提交及忽略文件，验证关键提交可恢复，再移除已归档的临时工作树。
- 发布时给通过验证的确切提交打标签，显式推送该标签。已发布标签不移动。记录提交号、双端构建号、协议、安装包摘要和验证结果。查历史可运行 `git show --no-patch clinical/v1.7.2`。如需对照源代码，用 `git worktree add --detach <空目录> <标签>`，完成后用 `git worktree remove <对照目录>`。
- 只按路径暂存和检查。推送前查看 `git log --oneline @{upstream}..HEAD`（PowerShell 中给范围加引号）和待推送文件，指定目标分支。不批量推送标签或所有分支。原片、临床记录、受试者资料、样本目录、未发表稿件、密钥和本地安装包留在本机。
- 实验编号、算法和报告版本在科研树维护。设备原片和离线证据单独备份。Git 标签仅定位源码，不能代替数据备份。

## 历史定位

| 旧入口 | 可复查的标签 |
|---|---|
| capture-1-2（末次实际为 1.3） | `lab/v1.2`、`lab/v1.3` |
| adaptive-1-4、robust-1-5、dual-1-6 | `lab/v1.4`、`lab/v1.5`、`lab/v1.6` |
| 眼位采集首轮三个版本 | `clinical/v1.7.0`、`clinical/v1.7.1`、`clinical/v1.7.2` |
| 早期注视与免标定实验 | `archive/gaze-lab-ios`、`archive/gaze-lab-model-switches`、`archive/strabismus-no-calibration` |
| 非游戏版眼位移植，未合入的独立提交 | 本机 `local/strabismus-lab-main`，提交 `a2900708`，仅供核对 |

2026-12-28 的本机整理备份位于仓库同级 `EyeProject-Backups/git-layout-20261228/`。先看其中的恢复说明，在新目录核对，不覆盖活动工作树。
