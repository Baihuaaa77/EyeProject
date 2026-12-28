# 文档索引

先查[四个工作树与版本标签](WORKTREES.md)。

[根目录](../README.md) 负责版本选择、业务模块与常用命令。本页用于找更具体的材料。旧设计和曾经的验证结果仅用于追溯。

## 开发与发布

| 总体路线 | [游戏版科研与工程计划](../PLAN.md) |

| 场景 | 位置 |
|---|---|
| 加页面、改依赖 | [分层与导航](NIA项目开发规范.md) · [构建约定](../build-logic/CONVENTIONS.md) · [模块注册](../settings.gradle.kts) |
| 模型和摄像头 | [共享核心](../shared/SHARED.md) · [相机](../core/camera/CAMERAX.md) · [LiteRT 与注视实验](../feature/testmodel/TESTMODEL.md) |
| 安卓基础模块 | [模型](../core/model/MODEL.md) · [领域](../core/domain/DOMAIN.md) · [格式化](../core/common/COMMON.md) · [通知](../core/notifications/NOTIFICATIONS.md) · [字体](../core/designsystem/FONTS.md) |
| 双端测试和打包 | [iOS 与双端构建](iOS适配与双端构建.md) · [工作流](../.github/workflows/) · [本地回归](../tools/Test-Local.ps1) |
| 云端与离线研究 | [Ktor 服务端](../backend/server/SERVER.md) · [部署说明](后端部署说明.md) · [离线训练](../backend/README.md) |
| 独立实验 | [GazeLab](../experiments/GazeLab/README.md) · [CornealCodeLab](../experiments/CornealCodeLab/README.md) · 斜视实验切到 `feat/strabismus-lab-ios` 查 `experiments/StrabismusLab/` |
| 素材 | [插画](../shared/artwork/README.md) · [演示](../shared/guide/README.md) · [生成脚本](../scripts/) · [原图](素材/) |

## 协作

- [Agent 上下文与科研交接](AGENT_CONTEXT.md)记录工作树事实、研究假设、验证证据、失败日志和交接模板。
- [本地议题](agents/issue-tracker.md)放在 `.scratch/<feature-slug>/`，使用[五种状态](agents/triage-labels.md)。[领域文档](agents/domain.md)约定按需创建术语与决策记录。
- [仓库技能](../.claude/skills/)按任务选用。新增页面看 `new-screen`，新增模块看 `new-module`，审查依赖看 `nia-check`，性能采集看 `perf-capture`。会话与记忆工具只在有对应任务时使用。
- 模块说明记录当前入口、约束和测试。历史过程放入 [archive](archive/README.md)，避免在活动文档顶部累积变更日记。共用说明跨版本调整时，在两个产品工作树分别验证。`python scripts/ios/check_project.py` 检查协作文件一致性及三个入口的本地链接。

## 参考与历史

- [原始需求与研究材料](references/)包含早期规格、视标资料、文献清单和选题幻灯片。当前协议看目标分支的 `shared/screening` 及其测试。
- [风险评估旧稿](三病种风险评估现状与改进方案-2026-10-16.md)与[专家待确认清单](待眼科专家确认的问题-2026-10-16.md)保留原路径，供算法注释与服务端知识库引用。
- 本机 `newpart/`、V16 离线包和光码独立交付包仅供对照。默认搜索跳过归档、参考材料、V16 离线包和大型渲染输出，精确范围见 [搜索规则](../.rgignore)。显式查旧资料可运行 `rg --no-ignore "关键词" docs/archive -g "*.md"`。
