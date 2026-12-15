# 双端共享核心

[shared](settings.gradle.kts) 是独立的 Kotlin Multiplatform 构建。安卓通过根工程 `includeBuild("shared")` 使用 JVM 包。iOS 由 [screening](screening/build.gradle.kts) 导出静态 `EyeScreening.framework`，包含 model、domain、sync。安卓 `core:model` 与 `core:domain` 转发共享 API。

## 入口

| 改动 | 定位 |
|---|---|
| 跨端类型 | [model](model/src/commonMain/kotlin/) 定义几何、相机帧与领域模型 |
| 视觉与动作 | [domain](domain/src/commonMain/kotlin/) 中的 `BlinkDetector`、`DepthFromIris`、`EyeOpticalAlgorithm`、`LiveEyeMonitor`、`EyeExerciseCoach` |
| 四项自测 | [screening](screening/src/commonMain/kotlin/com/zkyjss/eyeproject/feature/services/) 中的 `DryEyeEngine`、`ScreeningEngine`（老视、眼位）和 `ColorVisionEngine`。分支流程见[服务页说明](../feature/services/SERVICES.md) |
| 资料与记录 | `SubjectProfiles` 保存长期资料，`PreTestCheck` 记录本次回答。保存生命周期看 `ScreeningPersistence`，本机历史看 `LocalRecordCatalog`，报告看 `ResultReport.kt` |
| 首页与趋势 | [eyecare](screening/src/commonMain/kotlin/com/zkyjss/eyeproject/core/eyecare/) 中的 `EyeCareLedger`、`EyeCareEngine.report` 和 `EyeCareBridge`。缺失读数保留空值 |
| 云端契约 | [sync](sync/src/commonMain/kotlin/com/zkyjss/eyeproject/core/sync/) 中的 `SyncContract`、`RecordSummaries`、`RecordSyncEngine`、`client/CloudClient`。记录同步、AI 解读和对话各有授权边界 |

## 平台与数据边界

- `commonMain` 不引入 Android、Java 或 UIKit。平台负责相机、时钟、传感器、语音、存储和展示。安卓接 `AndroidScreeningPlatform`，iOS 通过 `MobileScreeningController` 传入事件并取得状态。
- 时间用单调毫秒。像素取自转正且未镜像的图像，左右眼按受测者定义。目标上报实际显示位置，图像与显示坐标分开。灰度按 `0.2126R + 0.7152G + 0.0722B` 取整，对应帧保留到光学计算结束。
- 测试协议、规则、问卷与 JSON 格式在共享层维护。修改记录要检查版本、旧记录兼容、重测保存回调、同步摘要及服务端读取。平台校准不能靠改动判定阈值补偿。
- 独立实验与产品的眼位实现随分支而异。先核对实际调用和本分支的 `commonTest`，历史规则与仿真结果不能替代真机验证。

## 眼位双灯模型

[eye-networks](eye-networks/) 存放 EXP-024 采用的 3A 映光和 3B 虹膜模型。安卓和 iOS 加载同一份 ONNX。灰度分位数与输入校验在 `EyeNetworks.kt`，高斯局部对比、分类概率和映光亚像素解码在模型图内。推理在本机完成。

在应用工作树根目录，使用 PyTorch 2.9.1、OpenCV、NumPy、ONNX 1.19.1、ONNX Runtime 1.23.2 的导出环境运行 `python -B scripts/export_eye_networks.py <独立实验树中的StrabismusLab目录>`。脚本核对两份权重的哈希，并用合成输入和随机输入对照实验模型。升级权重时同步检查 `scripts/ios/check_project.py`、`OrtEyeNetworksTest` 和 `AppleEyeTensorsTests`。

Windows 运行 `OrtEyeNetworksTest` 时，若 `onnxruntime.dll` 初始化失败，请检查 JDK 自带的 VC++ 运行库是否过旧。可仅为共享层 JVM 测试切换到 Temurin 25。

运行库双端锁定 1.24.3。iOS 的 [两个 podspec](../iosApp/Dependencies/) 从微软 NuGet 提取真机和模拟器框架，从同版 GitHub 标签编译 Objective-C 接口，绕开[上游下载域名故障](https://github.com/microsoft/onnxruntime/issues/34408)。升级时核实 NuGet 公开的 SHA-512 并更新下载校验值。

## 验证

新增规则用例放对应模块 `src/commonTest`。在仓库根按[验证入口](../README.md#验证)执行 JVM 和安卓测试，再按 [iOS 指南](../docs/iOS适配与双端构建.md)检查模拟器。KMP 工具链看 [build.gradle.kts](build.gradle.kts)，修改时保持安卓 JVM API 兼容。

[早期版本和判据记录](../docs/archive/engineering/原共享核心说明.md)仅供追溯。
