# feature:mine · 我的

入口由 `MineViewModel` 汇总成员资料、记录和账户状态，`MineScreen` 收集 `StateFlow<MineUiState>`，`MineContent` 渲染个人卡及健康档案、数据与隐私、通用三个分组。个人卡上半部编辑资料，账号行进入账户页。

## 页面与数据

| 入口 | 修改位置与约束 |
|---|---|
| 账户与登录 | `AccountScreen` 和冷启动的 `WelcomeScreen` 复用 `SignInForm`。登录引导可跳过。注销云端账号需再次确认，本机记录保留。账户页不提供服务器地址输入。 |
| 档案列表 | `SubjectsScreen` 打开 `SubjectEditRoute(id)`，传入 `null` 新建成员。本人不可删除。长期资料由共享 `SubjectProfiles` 定义分组、条件题与校验，测前问题见 `PreTestCheck`。 |
| 测试记录 | `RecordsViewModel` 收集 `ScreeningRecordRepository.localRecords`。共享 `LocalRecordCatalog` 依据当时保存的内容展示报告，禁止按现行规则重算历史结论。可导出文字报告和原始 JSON。 |
| 斜视诊断视频 | `RecordsScreen` 通过 `DiagnosticVideoLibrary` 回看已有录制，可按会话导出原视频、拼接视频和逐帧数据。 |
| 云端同步 | `CloudSyncViewModel` 区分未配置、未登录与已登录。同步、监护人确认、研究用途及 AI 解读、综合建议、对话分别处理。调整授权或导出前核对[共享契约](../../shared/SHARED.md)和[服务端说明](../../backend/server/SERVER.md)。 |
| 权限与通知 | `PermissionsScreen` 跳转系统设置，在 `ON_RESUME` 重新读取相机、麦克风、通知、精确闹钟和用屏统计权限。 |

## 接线与验证

`navigation/MineNavigation.kt` 提供 `mineScreen`、`mineSubScreens`、`subjectEditScreen` 和对应的 `navigateTo…` 扩展。用眼报告、系统设置及自测补全资料由[应用导航宿主](../../app/APP.md)接线。模块直接依赖 `core:designsystem`、`core:ui`、`core:data`，禁止直接依赖其他 feature。

在仓库根目录运行 `./gradlew.bat :feature:mine:testDebugUnitTest`。截图仅写入 `feature/mine/build/reports/ui/`，不会更新[历史图册](../../docs/archive/ui/界面截图-2026-10-23/安卓/)。
