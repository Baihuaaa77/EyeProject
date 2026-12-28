# 安卓首页 · feature:home

[首页源码](src/main/java/com/zkyjss/eyeproject/feature/home/)从 `HomeScreen.kt` 进入。`HomeContent` 调用 `BrownHomeOverview`，首页可见入口以这里的调用为准。正常版和游戏版都有护眼操小游戏。

## 页面与跳转

`navigation/HomeNavigation.kt` 定义路由。`app` 的 `EyeProjectNavHost` 通过 `homeScreen` 和 `eyeCareScreens` 接线，跨模块跳转走 `HomeNavigation` 回调。模型测试入口仅在调试包显示。

| 用户操作 | 修改位置与行为 |
|---|---|
| 看用眼负荷、查每日记录 | `BrownHomeOverview` 展示负荷等级，分数越高负荷越重。缺数据时显示「暂无读数」。点「用眼全记录」打开 `V16DailyRecords`。 |
| 看周趋势、记录感受 | `V16HomeWeek` 默认上周，支持按日查看。感受和备注记到今天。用眼报告 `V16WeeklyTrend` 默认本周，缺测不计入均值。 |
| 问诊、挂号 | `EyeChatPage.kt` 包含在线对话、今日护眼参考和离线干眼问诊演示。发送时检查账户和数据同意，选项确认偏好单独处理。智能挂号复用 [离线会话](../../shared/offline-assets/EyeOffline/booking.js)，演示号源只产生模拟回执。 |
| 打卡、休息、护眼 | `RestBreakPage` 处理闭眼、远眺和热敷计时，完成后才记账。「休息一下」控制系统提醒。「日常护眼」可进入护眼操和屏幕光页面。 |

## 状态与相机

- `HomeViewModel` 合并本机账本、用屏、环境、本人资料、自测记录与提醒状态，调用共享的 `EyeCareEngine.report`，向界面提供 `StateFlow<HomeUiState>`。数据操作走 `HomeActions`，样式取自 `core:designsystem`。
- 订阅期间 `HomeClock` 按整分钟触发刷新。首页和用眼报告回前台时重新读取统计。用眼报告缺少使用情况访问权限时会引导到系统设置。
- 实时检测由用户开启。`LiveEyeSection` 通过 `LiveEyeViewModel` 连接 `live/LiveEyeTracker`。相机统一走 `core:camera`，离开首页后由 `LiveEyeService` 支持无预览分析，熄屏暂停。页面或通知中点停止、从最近任务划掉应用都会结束检测。
- `LiveEyeMonitor` 统计眨眼和距离等指标，每十分钟、跨日或结束时尝试分段记账。护眼操优先复用检测帧，单独采集时退出要释放相机，无权限时仍可跟随节奏练习。

## 验证

在本工作树根目录运行 `./gradlew.bat :feature:home:testDebugUnitTest`。`HomeClockTest` 核查跨日与取消订阅，`HomeVisualTest` 覆盖首页交互、问诊同意和护眼操等，截图写入 `feature/home/build/reports/ui/`。改相机流程后另用真机检查前后台切换、熄屏恢复和停止检测。

[旧版说明](../../docs/archive/ui/原首页说明.md)仅用于追溯界面演变。
