# 游戏版自测场景与演示素材

Android 与 iOS 直接打包同一份 `res/drawable-nodpi`。两张原创背景由 imagegen 生成，角色、视标与提示由原生画布分层绘制。

- `game_sprout_lake.jpg` 用于小芽浇水、移近法与结果页。湖岸位于原画高度约 72% 处。两端的 `GameLandscape` 会按场景调整岸线，清爽模式保留原生浅色背景。
- `game_moon_forest.jpg` 用于萤火虫教学和休息演示。正式斜视暗室保持黑底，不叠加插画。

## 爱科人物分镜

保留九张原有人物 PNG，供照片演示组件使用。

- `open / blink / left / right`：原有透明人物，自然注视、闭眼、自行遮左/右眼。
- `side_far / side_near`：侧面展示本人遮左眼、手持手机从远到近，供单眼移近法使用。
- `lighting_open / lighting_left / lighting_right`：手机固定在支架上，本人自行遮眼或移开遮盖，协助者仅在手机旁打光。
- 旧 `helper_*` 协助者遮眼图片已从资源中移除；测前选择谁协助均不会切回该场景。
- 左右以被测者自身为准；禁止镜像图片或标识。人物、手机、手势均等比适配，不裁切。

新增五张由内置 image_gen 以用户 2026-11-11 提供的形象为参考生成，身份参考保存在 `reference/eyecho-v2.png`，不打包到应用。动作提示词及来源整理见 [prompts-v2.json](prompts-v2.json)；原始生成记录保留在 [prompts.json](prompts.json)，其中已废弃的 helper 场景不再使用。
新增场景为统一浅灰摄影底，原有人物保留透明通道。应用的演示区域深浅主题均使用浅灰底及深色文字。

iOS 通过 `EyechoGuideImages` 显式按 PNG 路径解码并缓存，保持已修复的真机兼容方式。回归检查实际 SwiftUI 人物渲染，避免只检查文件存在。

交替遮盖教学为右眼 2 秒、双眼 2 秒、左眼 2 秒、双眼 2 秒，再左右各 1 秒交替两轮，动作由本人完成。游戏版动画入口见 Android 的 `EyechoGuideStage.kt` 和 iOS 的 `TestGuideView.swift`。

所有测试的问号均显示当前环节的演示与文字；查看期间会话时钟、题目等待与相机采样暂停，关闭后继续。系统减弱动态效果时保留关键帧和全部步骤文字。
