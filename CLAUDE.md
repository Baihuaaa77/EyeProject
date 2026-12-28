# EyeProject 协作约定

用中文交流、写注释和文档。改动前先确认目标工作树。运行 `python scripts/workspace.py` 或 `git worktree list`，在目标目录按路径核对改动，例如 `git status -sb -- feature/services`。**正常版用 `master`，游戏版用 `feat/gamified-screenings`，独立斜视研究用 `feat/strabismus-lab-ios`**。四个长期分支的分工和历史标签见[工作树与版本管理](docs/WORKTREES.md)。科研树维护实验，医院采集只在 `codex/strabismus-clinical-1-7` 发布。跨树按提交同步，禁止覆盖整棵目录。工作树共享 Git 历史，各自有独立文件。本机根 `build/` 含活动工作树和备份，实验 `build/` 含证据，禁止整目录清空。

## 只读任务相关内容

- [README](README.md) 按任务定位模块。改动前读目标模块说明，长文按章节查。改工程代码先看 [NIA 规范](docs/NIA项目开发规范.md) 和 [构建约定](build-logic/CONVENTIONS.md)。改模型或原生层先查对应模块与集成记录。
- 独立斜视研究先看该树 `experiments/StrabismusLab/AGENTS.md` 和 `PLAN.md`（如有）。不改动原始样本。历史方案、截图和日志按需检索，勿当成当前需求。
- [文档索引](docs/README.md) 收录工具、构建、议题和历史资料。修改本文件须同步 `CLAUDE.md`，两份内容一致。

## 开发约束

- 按周围代码风格。跨端模型、算法、自测规则与同步契约改 `shared/`。安卓 feature 互不依赖，core 不依赖 feature 或 app。仓储接口、实现与 DI 绑定同处一个 core 模块，读用 Flow，写用 suspend。app 只装配平台端口和导航。
- 导航用 `XRoute`、`navigateToX()`、`NavGraphBuilder.xScreen()`。UI 用 `StateFlow<XUiState>`，事件用 lambda 上抛。用真实接口的测试替身，禁用 mock 库。
- 界面简洁，省去重复标签与说明。样式取自 `core:designsystem` 令牌，禁止写死颜色和字号。改界面前用 `.claude/skills/ui-ux-pro-max/scripts/search.py` 查规范，交付前对照该技能的 `references/pro-rules.md`。
- 改 Kotlin 后先跑 `.\gradlew.bat :app:compileDebugKotlin`，再按 [验证入口](README.md#验证) 跑相关测试。Windows 脚本注意 GBK，中文输出可用 `sys.stdout.buffer.write` 写 UTF-8。
