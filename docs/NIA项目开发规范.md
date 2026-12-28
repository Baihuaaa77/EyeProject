# EyeProject 的 NIA 开发规范

沿用 [Now in Android](https://github.com/android/nowinandroid) 的分层、单向数据流和模块边界。这里列本项目实际采用的规则。模块清单看 [settings.gradle.kts](../settings.gradle.kts) 与 [shared/settings.gradle.kts](../shared/settings.gradle.kts)。

## 0. 改动前快速判断

- 只在一个页面使用的展示与交互放对应 feature。多处共用的通用件按职责下沉。
- 两端要一致的协议、模型、算法或记录格式改 `shared`，平台只提供输入、系统服务和展示。
- 加页面检查路由与 NavHost 接线。加模块检查依赖方向、插件、注册、说明和测试。
- 先读目标模块说明，核对目标分支代码。历史截图与旧规格不能决定当前行为。

## 1. 数据流

界面发送事件，ViewModel 调用仓储或用例。数据由仓储经 Flow 进入 ViewModel，再以不可变状态交给界面。相机帧与页面状态分开管理。

## 2. 模块化

### 2.1 职责

| 位置 | 职责 |
|---|---|
| `app` | 入口、NavHost、系统组件、平台端口装配 |
| `feature` | 单项业务页面、ViewModel、本模块导航 |
| `core` | 安卓相机、数据、网络、通知、样式和通用组件 |
| `shared` | 公共模型、领域算法、四项自测、同步与报告 |
| `iosApp`、`backend/server` | SwiftUI 与平台适配、独立 Ktor 服务端 |

### 2.2 依赖规则

- `app` 汇聚功能。feature 之间禁止依赖，跨功能跳转由 app 传回调。core 禁止依赖 feature 或 app。
- `commonMain` 禁止引入 Android、Java 或 UIKit。平台实现放对应源集或应用层。
- 安卓 `core:model` 和 `core:domain` 转发 KMP 的 JVM API，修改模型和算法先查 [shared](../shared/SHARED.md)。共享包名含 `feature.services` 也可能属于 KMP，按实际源集判断。
- `api` 仅用于需传递给调用方的公开类型，内部实现用 `implementation`。

## 3. UI 与导航

- ViewModel 对外提供 `StateFlow<XUiState>`，区分加载、成功和失败等状态，Screen 渲染并用 lambda 上抛事件。耗时操作移出 UI 线程。
- 在 feature 的 `navigation/` 定义 `@Serializable XRoute`、`NavController.navigateToX()`、`NavGraphBuilder.xScreen()`。app 注册页面，顶层切换保留单实例与状态恢复。
- `core:designsystem` 提供令牌，`core:ui` 提供通用组件。样式按 [DESIGN.md](../DESIGN.md)，测试视标、坐标与时间独立于装饰。

## 4. 领域

共享算法尽量保持可独立测试。多个 ViewModel 重复组合业务规则时，提取用例并使用 `operator fun invoke`。简单读取可直接依赖仓储。系统能力通过端口注入。

## 5. 数据与依赖注入

- Repository 读操作返回 Flow，禁用快照 getter。写操作用 suspend。本地记录优先保存，云端同步由授权与登录状态控制。
- 接口、实现、Hilt 绑定放在同一 core 模块。`app/di` 只装配 domain 或 feature 需要的平台端口。
- 传输与仓储分开。修改账号、同意或记录格式时核对 `shared/sync`、安卓数据层、iOS 和服务端兼容性。

## 6. 构建

见[约定插件与接入步骤](../build-logic/CONVENTIONS.md)。依赖可见性按 §2.2 判断。模块的个别配置留在模块内。

## 7. 测试

使用真实接口的测试替身，不引入 Mockito、MockK 等 mock 库。共用规则补 `commonTest`，平台交互补相应模块测试。按[验证入口](../README.md#验证)选择任务，避免并发构建同一份共享产物。

## 8. 验收

[双端回归](../.github/workflows/verify-dual-platform.yml)列出实际任务。普通测试输出到模块的 `build/`，不覆盖文档图册。相机、权限、时序和测距需要真机验证，汇报时区分静态检查、模拟器与真机结果。

## 9. 与 NIA 示例的差异

本项目 feature 使用单模块加导航子包。安卓有 `core:network` 和 WorkManager 同步任务，本地记录与偏好由现有仓储保存。共享引擎、SwiftUI 和服务端各有独立构建入口。新增代码沿用所在模块的依赖和插件组合。
