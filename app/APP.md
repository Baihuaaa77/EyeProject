# app · 安卓应用入口

应用层负责启动、页面导航、依赖装配与系统提醒。包名和构建变体以当前工作树的 [build.gradle.kts](build.gradle.kts) 为准。

## 启动与页面跳转

- `EyeProtectApplication` 初始化 Hilt，清理旧通知渠道，调用 `ScreeningRecordRepository.requestSync()`。是否补传由仓储根据配置、登录与授权状态判断。
- `MainActivity` 设置沉浸式系统栏和固定深色 `EyeProjectTheme`，在首页加载时覆盖冷启动动画。动画结束时，若已配置云端且尚未登录，则显示可跳过的 `WelcomeScreen`。前台停留时长由 `EyeCareRepository.addAppSeconds` 记录。
- `ui/EyeProjectNavHost.kt` 持有导航控制器，从 `HomeRoute` 进入。仅首页、服务、我的三个顶层页面显示 `core:ui` 的 `EyeNavigationDock`。切换时保留 `popUpTo`、`saveState`、`restoreState` 和 `launchSingleTop`。
- 跨模块跳转由宿主连接各 feature 的导航扩展和回调。例如四项自测通过 `onEditSubject` 打开[档案编辑页](../feature/mine/MINE.md)，保存后返回原测试。新增顶层页还要核对 `TopLevelDestination` 与底栏路由匹配。

## 提醒与系统组件

`di/AppModule` 将 `ReminderController` 绑定到 `ReminderControllerImpl`，由它调用 `reminder/EyeCareReminderScheduler`。偏好归 `core:data` 的 `ReminderPreferences`，通知绑定归 `core:notifications` 的 `NotifierModule`。

首次开启需具备精确闹钟能力。已开启的提醒在权限撤回后续排时可退回非精确闹钟。`EyeCareReminderReceiver` 负责通知与续排，`BootCompletedReceiver` 在开机或应用升级后恢复。权限、硬件条件与接收器注册见 [AndroidManifest.xml](src/main/AndroidManifest.xml)。

## 构建与验证

- Debug 额外支持 `x86_64` 模拟器，通过 `debugImplementation` 引入 `feature:testmodel`。核对 `src/debug` 与 `src/release` 下的 `DeveloperToolsNavigation.kt`，正式包不注册实验入口或路由。
- Release 仅配置 `arm64-v8a`，当前关闭构建优化。改动依赖或原生资产后，运行 `./gradlew.bat :app:assembleRelease` 和 `python scripts/android/check_release_package.py` 检查模型打包。
