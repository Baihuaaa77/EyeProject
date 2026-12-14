# 安卓通用组件 · core:ui

[通用组件](src/main/java/com/zkyjss/eyeproject/core/ui/component/) 采用 Compose Foundation 绘制。新增组件以 `Eye` 开头，样式取自 [设计令牌](../designsystem/DESIGNSYSTEM.md)。调用方提供数据、选中状态和事件回调。路由由 `app` 装配，组件不依赖具体 feature。

## 按任务找符号

| 需求 | 入口 |
|---|---|
| 文字、图标、操作 | `EyeText`、`EyeIcon`、`EyeGlyphIcon`、`EyeButton`、`EyeTextField`、`EyeHelpButton`。装饰图标的 `contentDescription` 传空值，独立按钮保留可读名称。 |
| 选择和列表 | `EyeChoiceList`、`EyeSegmentedRow`、`EyeSwitch`。`EyeListGroup` 组合 `EyeListRow` 和 `EyeSwitchRow`，`EyeDisclosure` 收纳次要内容。 |
| 页面与导航 | `EyePageHeader` 按回调显示账户和设置入口。`EyeNavigationDock` 接收 `EyeNavigationItem` 列表、选中下标和 `onSelect`，保留 Tab 语义。二级页用 `EyeSubPage`，全屏覆盖用 `EyeFullScreenPage`。 |
| 卡片和读数 | `EyeWarmComponents.kt` 提供 `EyeWarmCard`、`EyeLoadArtwork`、`EyeLoadRail`、`EyeTrendRibbon` 和 `EyeWeekUsageCard`。数字与单位排版用 `eyeReading`。保留零值，缺测时让趋势断开。 |
| 容器和反馈 | `EyeSectionCard`、`EyeSelectCard`、`EyeStatusChip`、`EyeProgressRing`、`EyeBarChart`。还可复用 `EyeHeroCard` 和 `EyeCard`。 |
| AI 解读 | `AiExplanationCard` 接收 `AiCardState`，通过 `onAgree` 和 `onGenerate` 分开处理同意与生成。`AiCardText.ADVICE` 用于综合建议，`embedded` 用于记录内嵌。 |

## 资源与排查

- `EyeOfflineSessionPage` 在 WebView 中打开 [随包会话](../../shared/offline-assets/EyeOffline/index.html)，禁止加载网络资源。`EyeOfflineSession` 包含四项试玩、眼部放松和智能挂号。挂号可传入成员显示名，复制草稿与外部跳转由原生层处理，网址限 `officialBookingLinks`。正式采集、自测结果和账号仍由原生流程处理。
- 提示音用 `rememberEyeCueSounds()`，触觉用 `rememberEyeHaptics()`。查漏包时核对 [构建脚本](build.gradle.kts) 中的离线资源和 [共用音效](../../shared/feedback/res/raw/)。
- 改组件后在工作树根运行 `./gradlew.bat :feature:home:testDebugUnitTest` 查看首页回归，截图在 `feature/home/build/reports/ui/`。另按调用页核对小屏大字号、无数据、系统返回和减少动画。
