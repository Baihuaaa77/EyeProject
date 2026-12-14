# 构建约定

根 [settings.gradle.kts](../settings.gradle.kts) 注册 Android 模块，并通过 `includeBuild` 引入本目录与 [shared](../shared/settings.gradle.kts)。根构建文件保持最小。Ktor 服务端从 `backend/server` 单独构建。

## 插件组合

以下 ID 均加 `eyeproject.` 前缀。已有模块的 `build.gradle.kts` 是接入示例。

| 需求 | 选用插件 |
|---|---|
| Android 应用或库 | `android.application` 或 `android.library`，统一 SDK 与 Java 17 |
| Compose | 在对应基础插件上加 `android.application.compose` 或 `android.library.compose` |
| Hilt 与 KSP | 加 `android.hilt` |
| 类型安全路由等序列化 | 加 `kotlin.serialization` |

新增 feature 参考 [services](../feature/services/build.gradle.kts)。先在根设置中注册，声明 namespace 与必要依赖，再由 app 引用并接入导航。依赖方向见 [NIA §2](../docs/NIA项目开发规范.md)。模块根补说明，在 [README](../README.md) 的任务表登记。无复用需求的配置留在模块内。

## 版本与环境

- 六个插件在 [convention/build.gradle.kts](convention/build.gradle.kts) 注册，实现位于 `convention/src/main/kotlin`。插件实现依赖和[主工程版本表](../gradle/libs.versions.toml)分别维护，升级时同步核对。共享构建独立管理 Kotlin/Native，保持 JVM 端兼容。
- Android 使用 JDK 17、NDK **27.3.13750724**、CMake 3.22.1。本机 NDK 28 安装不完整，保留现有 ndkVersion。主应用 Release 保留 arm64-v8a，Debug 另支持 x86_64 模拟器。勿删除 ABI 过滤。
- 保留 AGP 9 与 KSP 所需的 `android.disallowKotlinSourceSets=false` 等现有配置。首次 CMake 构建可能需联网拉取 abseil、flatbuffers、OpenCL。
- 快速验证用 `.\gradlew.bat :app:compileDebugKotlin`，主应用调试包用 `.\gradlew.bat :app:assembleDebug`。需要全部安卓调试包时运行 `.\gradlew.bat assembleDebug`。
