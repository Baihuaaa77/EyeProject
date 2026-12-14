# 安卓设计令牌 · core:designsystem

主应用按 [DESIGN.md](../../DESIGN.md) 使用棕色深色界面。`EyeProjectTheme` 始终分发 `DarkEyeColors`，`darkTheme` 参数和 `LightEyeColors` 仅兼容旧调用。新颜色、字号和画刷集中定义在本模块。通用控件放 [core:ui](../ui/UI.md)，业务规则留在上层或共享核心。

## 到哪里改

在 [theme 目录](src/main/java/com/zkyjss/eyeproject/core/designsystem/theme/) 按符号定位。页面通过 `EyeTheme.colors`、`EyeTheme.typography` 或 `LocalEyeColors.current`、`LocalEyeTypography.current` 读取。

| 需求 | 源码与令牌 |
|---|---|
| 颜色、表面 | `Color.kt` 定义 `EyeColors`。`EyeBrown.surface` 提供暖棕渐变，`loadColor` 和 `loadTrackColor` 分别用于负荷读数和轨道。`eyeLiquidGlass` 已转给 `eyeSoftSurface`，`eyeGlowBorder` 只画细边。 |
| 字阶、数字 | `Type.kt` 的 `EyeTypographyDefaults` 定义实际样式。正文用 `EyeTextFamily`，等宽数字特性用 `EYE_TABULAR_NUMBERS`。[分数字体授权](FONTS.md)与正文字体授权均随应用打包。 |
| 布局、动效 | `EyeSpacing` 管间距，`EyeShapes` 管圆角，`EyeControlSizes` 管作答按键、引导和注视画布。`EyeMotion` 定义过渡，按 `rememberReducedMotion()` 跳过非必要动画。 |

## 变更边界与验证

界面调整应保持视标物理尺寸、色觉刺激、采样和评分规则不变。`EyeDiagnosticColors` 只用于诊断视频。负荷插画来自 [共享资源](../../shared/artwork/res/)，只表达已有等级。

游戏版的 `GameScenePalette.kt` 通过 `EyeGamePalette` 提供 `Theater`、`PostOffice`、`Firefly` 和 `Sprout` 场景色。正常版没有这个对象，跨版本同步时需检查引用。

改基础配色时同步核对 [安卓启动窗口](src/main/res/values/colors.xml)、[iOS 令牌](../../iosApp/Sources/EyeStyle.swift)、[iOS 棕色组件](../../iosApp/Sources/BrownComponents.swift) 和 [离线样式](../../shared/offline-assets/EyeOffline/session.css)。在工作树根运行 `python scripts/ios/check_project.py` 检查部分配色和资源打包，另在实际页面核对视觉效果。
