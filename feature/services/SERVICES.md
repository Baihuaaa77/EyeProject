# 四项自测 · `:feature:services`

**游戏版 `feat/gamified-screenings`** 使用 `SproutWateringAnswerPad` / `SproutWateringAnswerPadView` 和萤火虫固视靶，配色见 `EyeGamePalette` / `EyeStyle.Game`。干眼默认 `theaterMode = false`，保留 E 字作答。同步正常版 `master` 时单独核对 `DryEyeEngine`、`DryEyeProtocol` 与双端交互。

## 从哪里改

- **Android** · [服务页与路由](src/main/java/com/zkyjss/eyeproject/feature/services/navigation/ServicesNavigation.kt)连接 `ServicesScreen` 和各自测页。跨模块跳转由 `app` 的 `EyeProjectNavHost` 注入回调。ViewModel 通过 `AndroidScreeningPlatform` 连接 `core:camera`、传感器和记录仓储。
- **iOS** · [EyeShell.swift](../../iosApp/Sources/EyeShell.swift) 的 `ServicesPage` 打开 `EyeTestView`，`EyeRuntime` 通过 `MobileScreeningController` 驱动同一套引擎。
- **游戏场景** · [湖景和夜林原画](../../shared/guide/README.md)由双端 `GameLandscape` 绘制。Android 的 `SproutWateringScenes.kt` 和 `EyechoGuideStage.kt` 分别对应 iOS 的 `EyeTestView.swift` 和 `TestGuideView.swift`。正式斜视暗室与色觉图独立绘制。
- **双端规则** · 在 [shared/screening 的 services 包](../../shared/screening/src/commonMain/kotlin/com/zkyjss/eyeproject/feature/services/) 修改流程、时限、判定与记录格式。平台负责输入和展示。约束见 [共享核心](../../shared/SHARED.md)。
- **无相机试玩** · 两版都能从选人页进入。Android 查 `SubjectPicker`、`EyeOfflineSessionPage`，iOS 查 `OfflineSession.swift`，素材在 [shared/offline-assets](../../shared/offline-assets/)。试玩与正式自测分开，不能用试玩结果评估筛查效果。

## 测前选人和问卷

翻页时立即停止旧题播报，读题任务绑定当前页与题目，只朗读该页实际显示的题干。回退修改答案时按新题序重新计算。

- 干眼、老视、眼位先选人，再逐题作答。Android 用 `SubjectPicker` 和 `IntakeFlow`，iOS 用 `SubjectPickerView` 和 `PreTestCheckView`。两端都用 `PreTestCheck.visible/choose/clean` 处理追问、多选互斥和回改。旧版答案仅用于判读历史记录。
- 老视首题列出不戴眼镜、近视眼镜、老花镜（阅读时戴）、渐进或多焦点眼镜、其他眼镜或不确定。仅最后一项立即追问是否矫正远视或散光及镜片类型，再问看远清晰度。其他路径按需追问，最后询问阅读小字时拿远才能看清的频率，合计最多四题。选择「经常」且其余指标未提示异常时建议复核，不单凭问卷判为老视。换镜重测只预填看远清晰度。保留 A1、A2、B、C 分流。老视访客仍只走基础项目。干眼访客可填写症状或直接开始，切换访客后不可归到原成员。
- 入场读欢迎语，换题只读题干，选项与翻页使用测试设置里的音效和振动。进入准备页立即播正对手机的口令，首条语音不等相机稳定。移近口令每次测试只在第一次开始移近时说一次，失距恢复、换轮都不重播。开启全局语音作答并授权麦克风后，移近时接受「模糊」「看不清」，方向题沿用单独开关。播报回声和「跳过」不计为模糊。

## 正式自测

| 项目 | Android 页面 | 共享实现与排查要点 |
|---|---|---|
| 干眼 | `DryEyeScreen.kt` | `DryEyeEngine` 从练习进入自然眨眼，转段提示结束后开始持续睁眼。游戏版干眼协议 v3 目标 35±5 cm，练习 8 秒，每题最多 4 秒、题间 0.5 秒。每段首次答对后循环播放随包的《清晨小芽》，音量跟随音效设置。视标、超时与时长查 `DryEyeProtocol`，采集质量查 `DryEyeReliability`。 |
| 老视 | `ScreeningScreens.kt` | `PresbyopiaIntake` 按戴镜情况分流。`PresbyopiaStateMachine` 处理近视力和双眼多距离，只有 A1、A2 继续双眼移近法和可选的远近切换。 |
| 眼位（斜视） | `ScreeningScreens.kt`、`StrabismusDarkSession.kt` | `StrabismusStateMachine` 依次处理看近、越过手机看远、交替遮盖。遮盖结束后直接结算。光码分析查 `SymmetricDualCodeAnalyzer` 与 `ScreeningResultWriter`。 |
| 色觉 | `ColorVisionScreen.kt` | `ColorVisionEngine` 无需相机，先看示例图再答检测图。图版与有效性查 `ColorVision.kt`。示例答错时本轮无效。色觉不在 `RecordSummaries.EXPLAINABLE_KINDS` 中。 |

## 改动边界与调试

- 视标尺寸按物理几何计算，移近法保持固定尺寸。界面变化应核对实际呈现回报、方向和时间。眼别按受测者左右，采样坐标使用转正且未镜像的图像。演示与帮助期间保持正式计时、采样暂停。
- 三项测试通过 `DistanceGuide` 共用三帧中位数、目标区、滑块和取景比例。引导页随目标距离和前摄内参调整头肩线，最终以虹膜测距为准。静态距离偏离持续 1.5 秒才提醒。安卓环境光低于 5 lux 时仅建议正面补光。
- 多距离视力在引导页和作答页均可跳过 67 cm 检查，直接进入 50 cm。方向键中央的“看不清”仅记录本题。
- 游戏版眼位准备页使用正式的上下双灯和中央萤火虫，隐藏前摄画面，后台继续测距。点击「现在开始」进入 3 秒倒计时，按设置每秒振动一次。倒计时不记采样、不写光码，到点再次检查距离，失去测距则回到准备页。
- 眼位全程手机距眼 33 cm，看远只换注视目标。测距见 `StrabismusDistance` 和 `StrabismusProtocol`，最近三帧中位数在 30–36 cm 内连续保持 600 ms 才能开始。采集中丢弃越界帧，同方向持续越界 1.5 秒 才暂停。独立 Lab 保持原有实验范围。
- 游戏版老视规则 `presbyopia-binocular-rules-5`。40 cm 近视力仍依次测右眼、左眼、双眼。`NearAcuity` 从 0.5 档试探，两次不同方向均在 1.8 秒内答对可先试更细档，回访保留该档答案。每档最多四次，三对通过、两错止测该档，试探本身不算通过。屏幕不足时降低起始档，未能显示 0.5 且测至屏限时不分级。
- E 字总视角为 5 角分除以小数视力，笔画宽为全高的五分之一，至少 3 像素。视力题按实时距离换算，作答时与期望边长偏差超过 4% 或当前档不可显示便重出。iOS 老视优先使用已有校准值，否则按原生屏幕分辨率、显示缩放换算绘制密度。Android 用设备 xdpi。真机仍需拿尺核对物理尺寸。
- 移近法从至少 40 cm 开始，两眼自然睁开，E 字按 40 cm 计算后固定尺寸。任一眼眨眼或刚睁眼时中断采样，界面最多沿用最后实测值 350 毫秒。冻结值不计入轨迹、速度或终点，恢复后重新积累三帧。排除出框及边界不可靠的观测，近处单侧出框时可用另一只眼测距。连续三帧均严格小于 12 cm 自动记为「< 12 cm」，不需要点按。双眼做两次，分别按 100 / cm 换算为 D 后取算术平均，低于 12 cm 沿用 12 cm 计入。两次均为「< 12 cm」时双眼调焦项直接显示正常，封顶值不用于年龄比较或反推调节年龄。近视力与自述阅读困难仍独立评估。失距期间禁用作答，6 秒内恢复须重新取得三帧，超时可重测本次或跳过移近。轨迹不补写近点。旧版单眼记录不混入新均值，双眼同龄参考与 ADD 仅供探索性评估。
- 50/25 cm 切换在两个距离确认清晰后正式计时 30 秒。报告按实测时长和完整循环数显示（`flipper_seconds`、`flipper_cycles`），历史对比按每分钟折算（`flipper_cycles_per_min`），不参与风险分级。
- 眼位自测的看近、看远和遮盖引导口令优先于距离提示。进入遮盖引导页先说明动作，开始后立即切换为「遮右眼」「移开」等短口令，保持期间不重复。
- 近视力遮盖明确错误持续 0.9 秒或失锁持续 1.8 秒时只作废当前题。重新确认遮盖和距离后，保留已答题目、眼别和档位，换方向自动补题。
- iOS 老视尝试短边视场更宽且支持 30 fps 的 4∶3 前摄格式，无合适格式时保留默认取景。验机需用实际宽高和标定核对近处读数。中断记录的 `pushInterruptions` 提供眼别、轮次、最近和最后有效距离、失距时长、相机停帧标志，以及本轮拒收帧分类计数。计数不包含图像，也不能单凭掉点推断虹膜出框。复测时应检查单眼、眨眼、短时离框和超时后的恢复。
- 干眼与老视定距阶段排除眨眼和睁眼初期的虹膜样本，短眨眼最多保持 350 毫秒的显示，闭眼帧不会刷新测距时间。移近法确认终点时必须有新读数。
- 老视与眼位的阶段语音由共用的 `screeningVoiceCue` 生成，遮盖保留动作口令。总体数据不足时报告展示已测单项和分环节原因，仍保留未知风险等级。
- 老视与眼位共用 `ScreeningEngine`。相机帧查 `ScreeningFrameProcessor`，遮盖查 `CoverDetector`。眼位只接受相机确认的遮盖动作。上下灯按 125 ms 分时切换，`CodedCover` 独立验码，`CoverGlintTrack` 把两灯观测统一到上灯坐标。
- 协议 13 保持 33 cm 竖向双灯，灯位距镜头 27、67 mm，64 个 125 ms 码元，单段 8 秒。看近、看远均使用共享算法 v46（EXP-232 的 V40 配置）。前半段锁点和时延，后半段验亮灭码及灯号。两眼的前、后半段共四次独立测方向，至少三次符合竖直方向。详细参数和真机复跑方法见[共享层说明](../../shared/SHARED.md#竖向双灯真机回放)。
- 保留前段网络与差分定位、弱信号局部背景和欠采样重分组作为初始几何参考。单眼 `localBackground` 仅记录初始拟合方式，所有点均重新验码。诊断记录新增两段极性、灯序分数与排名、方向票数、候选数。缺少有效候选时不允许从初始定位直接出结果。
- 看近反光通过验证后才可作为遮盖跟踪参考。遮盖动作识别和反光验证分开报告。缺单眼参考时显示已确认反光的帧数及其他失败原因，不展示未校准眼位。遮盖标定、光学反演、眼位分级规则保持不变。
- [看近录像离线复核](../../tools/prepare_near_replay.py)使用本地 iPhone 竖屏诊断目录。运行 `python tools/prepare_near_replay.py <诊断目录> <私有目录>/one.near --result <同次结果.json>`，把 `EYE_NEAR_REPLAY` 设为私有目录，执行 `./gradlew -p shared :screening:jvmTest --rerun --tests '*NearVideoReplayTest*'`，在 JUnit XML 按左眼、右眼顺序查看 REPLAY 行。替换录像后须保留 --rerun。校准文件可省略，此时仅复核光信号。录像降帧和压缩会改变信号，不能代替原始相机流。录像、眼区文件和校准值仅供本地使用，勿提交。
- 眼位的距离越界只重测当前段。恢复后自动开始。反光分析在后台运行，缺失证据不强制重做，遮盖动作等待 15 秒超时则按已采集证据结算。达不到验真要求的段不参与分级，五项正常时显示健康。
- 报告查 `ResultReport.kt`，分项读数与排序查 `ResultReadings.kt`。沿用 `Evidence.components` 的分眼、分方向判断，眼位统一用棱镜度（Δ）。展示查 `ReportComponents.kt` 和 `ResultReportView.swift`。查漏存、重测覆盖时看 `ScreeningPersistence` 和各引擎保存回调。历史记录由 `LocalRecordCatalog` 读取，保留原结论。

三项结果页在无法分级时统一显示「本次数据不足」，已测单项和缺测原因由共享引擎提供。移近记录的每轮数值与单位保存在 `readings[].rounds`，按测量顺序显示，窄屏按整轮换行。旧版导出仍用 `value`，缺少 `rounds` 时按普通读数渲染。

## 验证

在目标版本的工作树根目录按改动选择，改 Kotlin 先做编译检查。

```powershell
.\gradlew.bat :app:compileDebugKotlin
.\gradlew.bat -p shared :screening:jvmTest
.\gradlew.bat :feature:services:testDebugUnitTest
python scripts/ios/check_project.py
```

`ServiceVisualTest` 的截图在 `feature/services/build/reports/ui/`。iOS 编译与模拟器测试需在 macOS 运行 `./scripts/ios/verify.sh`。相机、曝光、手势与视标实际尺寸仍需真机验证。自测仅提供筛查提示。

[原服务说明](../../docs/archive/services/原服务说明.md)仅供追溯历史版本。
