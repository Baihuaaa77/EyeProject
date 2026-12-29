# Agent 上下文与科研交接

本文是给后续 agent、研究协作者和维护者使用的项目上下文入口。它描述如何判断当前事实、如何恢复工作，以及哪些结论已经被验证。产品规则仍以代码和测试为准，研究结论仍以带数据版本的实验记录为准。

## 1. 接手顺序

每次接手先按以下顺序读取，读取后再修改代码或提出研究结论。

1. 运行 `python scripts/workspace.py` 或 `git worktree list`，确认实际路径和分支。
2. 在目标树运行 `git status -sb`，记录基线提交、未提交文件和是否存在其他 agent 的改动。
3. 阅读本文件、根目录 `AGENTS.md`、`README.md`、`PLAN.md`，再阅读目标模块说明。
4. 用 `git log -5 --oneline --decorate` 和 `git diff --stat` 建立时间边界。未提交改动不能被当作已发布行为。
5. 运行与改动范围匹配的验证命令。没有验证的内容标为“假设”或“待验证”，不能写成结论。
6. 完成后更新本文件的状态、失败记录和下一步，并在 `PLAN.md` 追加一条变更记录。

## 2. 当前产品上下文

- 默认工作树是游戏版 `build/worktrees/gamified-screenings`，分支为 `feat/gamified-screenings`。
- 正常版 `build/worktrees/standard-master` 和独立斜视研究树 `build/worktrees/strabismus-lab-ios` 不属于本轮改动范围。
- Android 与 iOS 的测试协议、评分和记录字段优先放在 `shared/screening`，平台代码只实现系统能力端口。
- 爱尔眼科指定的 UI 系统保持不变。研究改动优先放在测量可靠性、引导、质量控制、解释和性能，不重做视觉品牌。
- 四项自测共用 Kotlin Multiplatform 引擎。当前重点是干眼和老视，斜视研究实验保留在独立工作树。

## 3. 事实来源和可信度

按以下优先级解决冲突。

| 优先级 | 来源 | 用途 |
|---|---|---|
| 1 | 当前工作树的源代码和通过的测试 | 当前行为、接口和数据格式 |
| 2 | 当前提交对应的 `PLAN.md`、本文件和模块说明 | 研究假设、边界和操作流程 |
| 3 | CI 日志、云编译 artifact、带提交号的实验报告 | 跨平台和可复现验证证据 |
| 4 | `docs/archive`、旧截图、旧交付包 | 历史背景，不能覆盖当前实现 |

任何文档如果没有提交号、日期或验证命令，只能作为线索。发现过时内容时直接修订，并在变更记录中说明。

## 4. 工程地图

- `shared/screening/src/commonMain/.../ScreeningEngine.kt` 负责老视、眼位等共用流程状态机。
- `shared/screening/src/commonMain/.../DryEyeEngine.kt` 负责干眼流程、逐帧处理和质量统计。
- `shared/screening/src/commonMain/.../ScreeningPlatform.kt` 定义显示、相机、光照、记录和检查点端口。
- `shared/screening/src/commonMain/.../ScreeningSessionContext.kt` 为一次自测提供 session ID、生命周期事件和轻量检查点。
- `feature/services/.../AndroidScreeningPlatform.kt` 负责 Android 文件落盘和系统能力接线。
- `shared/screening/src/commonMain/.../MobileScreeningController.kt` 与 `iosApp/Sources/EyeRuntime.swift` 负责 iOS 桥接和检查点落盘回调。
- `shared/screening/src/commonTest` 保存跨平台协议、规则和记录格式测试。
- `experiments/StrabismusLab` 只在独立斜视研究树中维护，不把其中的未提交实验代码拷入游戏版。

### 本轮运行时上下文改动

- 每次自测生成稳定的会话边界和 `sessionId`，记录选人、问卷、相机、暂停、恢复、中断、重启和保存结果等生命周期事件。
- 检查点只保存阶段、质量摘要和最近 64 个事件，不保存原始视频。平台采用临时文件替换目标文件，减少部分写入风险。
- Android 检查点位于 `filesDir/Screening/checkpoints/`，iOS 位于 `Documents/Screening/checkpoints/`。
- 干眼逐帧处理改为有界队列加单一消费者，记录接收、处理和丢弃帧。其他相机引擎也不允许用无限队列无界积压。
- 结果记录带 session ID、帧统计和保存失败事件，成功保存后清理检查点。

## 5. 科研状态

### 已提出的核心假设

1. 老视移近法可以利用前摄距离和屏幕实际显示形成显示—感知闭环，保持视标角尺寸，并用语音、动画和一次一动作的引导降低老年人操作负担。
2. 干眼风险应使用症状量表、眨眼事件、视觉稳定性、距离、姿态和采集质量等多源特征，不能把单一 EAR 阈值当作诊断。
3. 风险模型先采用可解释的规则或逻辑回归并保留 `UNKNOWN/UNCERTAIN` 拒判，再比较树模型和轻量时序模型。
4. 模型训练、校准和测试按受试者划分，并保留未见设备或外部中心做验证。低质量输入不能被模型解释为低风险。

### 当前证据边界

- 目前没有预注册、按受试者划分且有临床金标准的干眼或老视数据集。
- 不能从现有规则分数宣称敏感度、特异度、疾病概率或临床诊断能力。
- 检查点解决的是页面重建和研究审计的上下文连续性，不是进程死亡后完整恢复相机、计时器和原始视频的机制。
- iOS 真机行为必须通过云编译 unsigned IPA 后由 iPhone 验证，Windows 本地检查不能替代真机结果。

## 6. 实验与数据管理

每个实验在 `experiments/` 或带日期的研究目录中保存以下内容。

- `README` 或 `PLAN` 记录假设、主要终点、排除标准、样本量依据和停止规则。
- 代码记录提交号、环境、设备型号、系统版本和随机种子。
- 数据只使用伪 ID，原始视频和眼区图像必须有单独同意、加密存储和可撤回路径。
- 训练、校准、测试按受试者划分。重复测量不能跨集合泄漏。
- 报告连续指标的偏差、95% 一致性界限、ICC/SEM 和失败率，分类指标还要报告校准和 95% CI。
- 每个结果标注 `observed`、`derived` 或 `hypothesis`，并链接到生成命令或实验报告。

## 7. 验证与发布

在游戏版根目录优先使用以下命令。若全局 Gradle 缓存锁不可访问，可使用工作树内的 `GRADLE_USER_HOME`，但要把原因记录在失败日志中。

```powershell
python scripts/ios/check_project.py
.\gradlew.bat :app:compileDebugKotlin
.\gradlew.bat -p shared :screening:jvmTest
.\gradlew.bat :feature:services:testDebugUnitTest
git diff --check
```

先看[游戏版云编译与交付](iOS适配与双端构建.md#游戏版云编译与交付)。主流程先上传 IPA，继续运行模拟器回归。推送触发的独立监测负责排队备用和容量重试，避免手工重复派发。分别记录出包和回归结果。

用户的 iPhone 测试流程是推送游戏版提交到 `https://github.com/Baihuaaa77/EyeProject.git`，触发双端 unsigned-IPA workflow，下载新的 artifact，并以 artifact 对应的提交号进行真机记录。旧提交的 IPA 不能作为新代码证据。

## 8. 失败与未决记录

| 日期 | 事项 | 结论 | 后续 |
|---|---|---|---|
| 2026-12-25 | 全局 Gradle wrapper 的 `.zip.lck` 文件拒绝访问 | 改用工作树 `.gradle-local` 缓存启动 Gradle，未改变产品代码 | 在 CI 和后续真机编译中复核 |
| 2026-12-25 | 检查点是否能完整恢复进程死亡前测试 | 当前只验证了轻量检查点和顺序写入 | 后续设计阶段恢复协议和用户可见的恢复/放弃选择 |
| 2026-12-25 | 干眼与临床标签关系 | 没有金标准数据，不能训练或宣称诊断模型 | 先完成量表、临床标签和重测协议 |
| 2026-12-25 | CI Run `#203` 的 Android 与 iOS 回归 | 共用 JVM 和 iOS 模拟器 Gradle 测试通过；Android Gradle 主步骤失败，iOS `scripts/ios/verify.sh` 失败，公开页面没有具体日志 | workflow 已改为保留失败状态并继续尝试上传 iOS unsigned IPA |
| 2026-12-25 | CI Run `#204` 的 IPA 容错验证 | iOS 回归步骤失败，但 unsigned-IPA 构建与 `ios-unsigned-ipa-game` artifact 上传成功；job 仍按汇总步骤失败 | 下载该 artifact 在 iPhone 上测试，同时登录 GitHub 查看 `verify.sh` 的完整日志 |

## 8.1 上下文管理健康度

当前上下文管理可以支持新 agent 在不依赖聊天历史的情况下接手工程和科研工作，依据是工作树规则、模块地图、事实来源优先级、验证入口、实验数据约束和交接模板都已落到仓库文档中，并且一次自测运行会生成可追踪的 `sessionId`、生命周期事件、帧统计和轻量检查点。它仍然不是完整的自动恢复系统，也没有替代临床数据、预注册或人工审阅。

后续维护时用下面的标准判断上下文是否仍然可信。

- **可接手**：能定位目标工作树、分支、提交号和未提交改动，并能找到目标模块与验证命令。
- **可复现**：代码、规则、模型和实验报告带提交号、日期、设备或环境信息，失败命令和原因有记录。
- **可持续**：每轮工作更新 `PLAN.md`、本文件的失败/下一步记录和实验目录中的 README 或 PLAN，不把聊天中的临时结论当作项目事实。
- **可审计**：用户结果保留规则版本、质量字段、证据族和原始等级；研究结果区分 `observed`、`derived` 与 `hypothesis`。
- **有边界**：进程死亡后的完整相机恢复、跨设备临床泛化和诊断性能仍是未完成事项，任何 agent 都必须先检查这些限制再扩展结论。

本轮代码提交 `75f3df79`、文档提交 `93952230` 和 workflow 提交 `e2042297` 已推送。CI Run `#204` 已证实 iOS 回归失败时仍能生成并上传 unsigned IPA，但 Android 主步骤和 iOS `verify.sh` 的具体失败行仍需要登录后查看日志或下载报告才能定因。IPA 可用于真机复现，不能作为双端回归全绿的证据。

## 9. 交接模板

后续 agent 完成一轮工作时，在本文件或对应实验 `README` 中写清楚以下内容。

```text
工作树/分支：
基线提交：
本轮提交：
改动文件：
已验证命令与结果：
新增或更新的研究假设：
已证实事实：
仍是猜测或限制：
失败与环境问题：
下一步最小可执行任务：
```

