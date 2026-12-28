# 研究分支的主应用自测 · `:feature:services`

**先确认工作树。** `feat/strabismus-lab-ios` 保留了较早的游戏化主应用。双端均显示“眼健康助手（游戏版）”，Android 包名 `com.zkyjss.eyeproject` 与正常版相同，iOS 标识 `com.zkyjss.eyeproject.ios.game` 与游戏版相同。装机前核对标识，避免覆盖已有应用。

维护正常版请定位 `master`，维护游戏版请定位 `feat/gamified-screenings`。用 `git worktree list` 查路径。独立眼位研究程序从 [StrabismusLab](../../experiments/StrabismusLab/README.md) 进入，算法在共享模块的 [strabismuslab 包](../../shared/screening/src/commonMain/kotlin/com/zkyjss/eyeproject/strabismuslab/)。下文只描述本分支主应用。

## 从哪里改

- **Android** · [服务路由](src/main/java/com/zkyjss/eyeproject/feature/services/navigation/ServicesNavigation.kt)连接 `ServicesScreen` 和各自测页。跨模块跳转由 `app` 的 `EyeProjectNavHost` 注入回调。ViewModel 通过 `AndroidScreeningPlatform` 连接相机、传感器和记录仓储。
- **iOS** · [EyeShell.swift](../../iosApp/Sources/EyeShell.swift) 的 `ServicesPage` 打开 `EyeTestView`，`EyeRuntime` 通过 `MobileScreeningController` 驱动引擎。
- **双端规则** · 在 [shared/screening 的 services 包](../../shared/screening/src/commonMain/kotlin/com/zkyjss/eyeproject/feature/services/) 修改流程、时限、判定与记录格式。平台负责输入和展示。约束见 [共享核心](../../shared/SHARED.md)。
- **无相机试玩** · 从选人页进入，独立于正式筛查。Android 查 `SubjectPicker`、`EyeOfflineSessionPage`，iOS 查 `OfflineSession.swift`，素材在 [shared/offline-assets](../../shared/offline-assets/)。

## 正式自测

| 项目 | 页面与流程 | 共享实现 |
|---|---|---|
| 干眼 | `DryEyeCinemaTheater` / `DryEyeStoryTheaterView` 播放科普分镜，记录自然眨眼，再进入持续睁眼挑战。 | `DryEyeTestViewModel` 与 `MobileScreeningController` 都显式传入 `theaterMode = true`。`DryEyeEngine` 跳过 E 字练习和正式答题，分镜查 `DryEyeStoryScript`。 |
| 老视 | 星空邮局作答台见 `PostOfficeEnvelopePad` / `PostOfficeAnswerPad`。先测近视力和双眼多距离。 | `PresbyopiaIntake` 按戴镜情况分流。`PresbyopiaStateMachine` 仅让 A1、A2 继续单眼移近法和可选的远近切换。 |
| 眼位（斜视） | `StrabismusDarkSession.kt`、`ScreeningScreens.kt` 与 `EyeTestView.swift` 呈现萤火虫目标。 | `StrabismusStateMachine` 依次处理看近、越过手机看远、交替遮盖、移动追视。遮盖完成后调用 `startPursuit()`，跟随判断查 `PursuitMotionCheck`。 |
| 色觉 | `ColorVisionScreen.kt` / `EyeTestView.swift` 先展示示例图再进入检测图，无需相机。 | `ColorVisionEngine` 驱动流程。图版与判定查 `ColorVision.kt`。示例答错时本轮无效。色觉不在 `RecordSummaries.EXPLAINABLE_KINDS` 中。 |

## 改动边界与调试

- 视标按物理几何计算，移近法保持固定尺寸。追视检查实际屏幕目标位置与时间。眼别按受测者左右，图像转正后不镜像。演示与帮助期间暂停正式计时和采样。
- 老视与眼位共用 `ScreeningEngine`。相机帧查 `ScreeningFrameProcessor`，遮盖查 `CoverDetector`。眼位的 `USER_CONFIRMED` 和 `TIMEOUT` 只推进流程，计算去遮盖再注视时必须排除。
- 报告查 `ResultReport.kt`，漏存与重测覆盖查 `ScreeningPersistence` 和各引擎保存回调，历史读取查 `LocalRecordCatalog`。筛查提示和独立研究结果都不能当作临床诊断。

## 验证

在本工作树根目录按改动选择，改 Kotlin 先做编译检查。

```powershell
.\gradlew.bat :app:compileDebugKotlin
.\gradlew.bat -p shared :screening:jvmTest
.\gradlew.bat :feature:services:testDebugUnitTest
python scripts/ios/check_project.py
```

`ServiceVisualTest` 截图在 `feature/services/build/reports/ui/`。iOS 编译与模拟器测试需在 macOS 运行 `./scripts/ios/verify.sh`。相机、曝光、手势与视标尺寸仍需真机验证。

[原服务说明](../../docs/archive/services/原服务说明.md)仅供追溯历史版本。
