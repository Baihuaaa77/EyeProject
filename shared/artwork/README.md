# 棕色界面共用插画

游戏版护眼操「暖夜寻星」使用 `res/drawable-nodpi/game_owl_valley.jpg`。这张原创山谷夜景由 imagegen 生成。猫头鹰、星盘和移动目标由 Android 的 `EyeExerciseGameScene.kt` 与 iOS 的 `EyeHome.swift` 分层绘制。自测场景见[演示素材](../guide/README.md)。

眼睛来自用户提供的「新的 UI 界面（棕色风格）」源文件中的 phone-eye SVG。保留原始矢量结构，替换 CSS 色变量后以 resvg-py 导出 1024 × 552 透明 PNG，Android 与 iOS 共用。仅作负荷等级的装饰，不参与采样或评分；空数据使用灰色版本。
