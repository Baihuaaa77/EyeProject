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

### 竖向双灯真机回放

游戏版的 [双灯分析入口](screening/src/commonMain/kotlin/com/zkyjss/eyeproject/strabismuslab/SymmetricDualCodeAnalyzer.kt) 使用协议 13 和算法 `strabismuslab-sym-v46-v40-motion-cover`。Android/iOS 共享同一个 V40 解码器，模型不变。看近和看远共用最多两个后台工作槽。两眼可并行，原始输入、模型会话只读，图像、张量和矩阵工作区按眼分开。设备侧只运行竖向双灯配置。

1. EXP-232 前段在虹膜对齐后以局部纹理跟踪残余运动。在原图、全补偿、半补偿三路及 40、44、48 ms 分组下搜索差分峰对，合并重复候选，连同原定位最多保留 10 组。仅前半段选择唯一一组位置和 28 至 60 ms 的读取延时。
2. 锁点后屏蔽中心 16 px，独立估计外围运动。读出只保留 27×27 邻域，按前后段分别用外环估计背景噪声。对三路信号以 0.15、0.50、0.35 加权。各路前段拟合的权重直接用于留出段，正确码和对照使用相同曝光积分、帧和滤波器。
3. 亮灭相关前段 ≥ 0.35，留出段 ≥ 0.30，超过最强错位码 > 0.15。每眼两段极性均须为正。留出段 16 个亮槽按上灯 8 个、下灯 8 个枚举 12,870 种分配，真序得分为正且含并列名次 ≤ 643。两眼两段各在同一 5.8 px 圆内为上下灯自由找峰，至少三票偏角严格小于 22.5°。不按留出结果换候选或改时延。
4. 本地验收使用科研树的 EXP-230 原眼区帧包、EXP-231 标定和对照帧包、EXP-232 冻结参考结果。仅在结果比对时读取离线定位。Windows 如遇运行库初始化错误，按上文只为 JVM 回放选用 Temurin 25。在游戏工作树运行以下命令，目录应包含上述三个实验的 build 子目录。

```powershell
$env:EYE_V40_REPLAY = 'E:\MyProjects\AierEye\EyeProject\experiments\StrabismusLab'
.\gradlew.bat -p shared :screening:jvmTest --rerun --tests '*DualDeviceReplayTest*'
Remove-Item Env:EYE_V40_REPLAY
```

[回放测试](screening/src/jvmTest/kotlin/com/zkyjss/eyeproject/strabismuslab/DualDeviceReplayTest.kt) 不提供目录时不读本机录像。输入和参考记录只留在本地，禁止提交。验收集含 62 段真机看近录像、相同录像留出段轮移 30 帧与 60 帧的 124 次对照，以及 82 段其他灯位录像。逐条核对通过名单、单眼判定、方向票、定位和分数。V40 原始回放与离线版均为 56/62，v45 通过的 39 段全部保留。206 次对照均未通过。浮点卷积与亚像素插值可产生微小差异，坐标误差限 0.001 px，分数误差限 0.001。以上是同一批录像的反光检测复现结果，报告仍需满足遮盖标定等条件。

## 验证

新增规则用例放对应模块 `src/commonTest`。在仓库根按[验证入口](../README.md#验证)执行 JVM 和安卓测试，再按 [iOS 指南](../docs/iOS适配与双端构建.md)检查模拟器。KMP 工具链看 [build.gradle.kts](build.gradle.kts)，修改时保持安卓 JVM API 兼容。

[早期版本和判据记录](../docs/archive/engineering/原共享核心说明.md)仅供追溯。
