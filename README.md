# 眼健康助手 · EyeProject

Android 用 Compose，iOS 用 SwiftUI。干眼、老视、眼位（斜视）、色觉四项自测共用 Kotlin Multiplatform 引擎。结果用于筛查提示，不能代替诊断。

## 先选工作树

从本目录运行 `python scripts/workspace.py`，只读查看分支、路径与本地改动状态。也可用 `git worktree list`。进入目标目录后按任务查看改动，例如 `git status -sb -- feature/services shared/screening`。下面的路径指向**你所在的这份代码**。

| 任务 | Git 分支 | 识别方法 |
|---|---|---|
| 正常版 | `master` | Android 包名 `com.zkyjss.eyeproject`，iOS 标识 `com.zkyjss.eyeproject.ios` |
| 游戏版 | `feat/gamified-screenings` | 两端标识均在正常版末尾加 `.game`。正式自测有独立场景与交互 |
| 独立斜视研究 | `feat/strabismus-lab-ios` | 读该树 `experiments/StrabismusLab/AGENTS.md` 与当前计划。该树主 App 的双端标识混用，交付请进入对应产品树 |
| 独立临床采集 | `codex/strabismus-clinical-1-7` | 眼位采集双端、医生操作与临床复算 |

[工作树位置、版本标签和归档恢复](docs/WORKTREES.md)

两版都有护眼操和无相机试玩。判断版本看分支、[Android 配置](app/build.gradle.kts)和 [iOS 配置](iosApp/project.yml)。跨版修复先运行 `git diff --stat master feat/gamified-screenings -- feature/services shared/screening iosApp`，留意各版干眼协议和平台接线。该命令只比较提交，未提交改动在各树单独检查。

## 按任务找代码

当前游戏版的科研、临床验证与工程改进路线见根目录 [PLAN.md](PLAN.md)。其中的研究假设、数据字典和验证门槛随代码版本维护。后续 agent 的接手顺序、事实来源和交接格式见 [Agent 上下文与科研交接](docs/AGENT_CONTEXT.md)。

| 要改什么 | 先看哪里 |
|---|---|
| 四项自测、协议、评分、记录 | [服务页](feature/services/SERVICES.md) → [共享核心](shared/SHARED.md) → [引擎实现](shared/screening/src/commonMain/kotlin/com/zkyjss/eyeproject/feature/services/) |
| 首页、实时检测、护眼、问诊 | [首页](feature/home/HOME.md) · [相机](core/camera/CAMERAX.md) · [调试实验页](feature/testmodel/TESTMODEL.md) |
| 账户、档案、历史、同步 | [我的](feature/mine/MINE.md) · [数据仓储](core/data/DATA.md) · [网络](core/network/NETWORK.md) · [服务端](backend/server/SERVER.md) |
| 入口、导航、样式 | [安卓装配](app/APP.md) · [iOS 源码](iosApp/Sources/) · [设计规范](DESIGN.md) · [令牌](core/designsystem/DESIGNSYSTEM.md) · [组件](core/ui/UI.md) |
| 其他模块、实验与历史资料 | [文档索引](docs/README.md) · [协作约定](AGENTS.md) |

共享实现位于 `shared/{model,domain,screening,sync}`。安卓 `core:model`、`core:domain` 转发共享 API。未设置服务器时两端有默认地址，安卓支持构建期覆盖。测试记录上传另受登录与授权控制。

## 验证

游戏版提交与交付先看[游戏版云编译与交付](docs/iOS适配与双端构建.md#游戏版云编译与交付)。推送后先取与提交一致的真机 IPA，继续跟进双端回归。

在目标工作树根目录按改动范围串行运行。Android 用 JDK 17、NDK 27.3.13750724 和 CMake 3.22.1。完整打包和平台限制见[构建约定](build-logic/CONVENTIONS.md)与 [iOS 指南](docs/iOS适配与双端构建.md)。

```powershell
python scripts/ios/check_project.py
.\gradlew.bat :app:compileDebugKotlin
.\gradlew.bat -p shared :model:jvmTest :domain:jvmTest :screening:jvmTest :sync:jvmTest
.\gradlew.bat :feature:services:testDebugUnitTest :feature:home:testDebugUnitTest :feature:mine:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
```

本机部分工作树在 `build/worktrees/` 下。勿整目录清理 `build/`、实验数据或本地交付包。普通应用开发无需扫描这些目录。
