# iOS 与双端构建

先按[项目入口](../README.md)确认目标版本。SwiftUI 与安卓共用 [KMP 引擎](../shared/SHARED.md)。iOS 源码在 [iosApp/Sources](../iosApp/Sources/)，工程规格在 [project.yml](../iosApp/project.yml)，依赖看 [Podfile](../iosApp/Podfile)。修改规格后重新生成工程，不手改生成的 Xcode 工程。

## Windows

```powershell
python scripts/ios/check_project.py
.\gradlew.bat -p shared :model:jvmTest :domain:jvmTest :screening:jvmTest :sync:jvmTest
```

静态检查核对平台边界、主题、模型与工程文件。Windows 可跑 JVM 和安卓回归，Swift 编译、链接和模拟器测试需要 macOS。

## 游戏版云编译与交付

仅用于 `feat/gamified-screenings`。进入游戏工作树，先运行 `git status -sb` 和上面的本地检查。拿到用户的提交推送授权后，按任务范围提交，执行 `git push origin HEAD:refs/heads/feat/gamified-screenings`。核对 `git rev-parse HEAD` 和 `git ls-remote origin refs/heads/feat/gamified-screenings` 的完整 SHA。

1. 找到该 SHA 的 [双端回归与 iOS 编译](../.github/workflows/verify-dual-platform.yml)。Android、共享 JVM 和 ARM Mac 同时启动。Mac 先构建并上传 `ios-unsigned-ipa-game`，再跑 iOS 共享算法、模拟器和页面回归。首次看见 IPA 即可下载，向用户注明回归状态，继续跟进所有检查。打包、上传或回归任一失败都要报告，不把有包等同于全部通过。
2. [游戏版 iOS 排队监测](../.github/workflows/game-ios-queue.yml)仅监听游戏版 push。使用内置令牌读取检查记录、启动备用打包并请求单项重跑。排队约 3 分钟仍无步骤启动时，自动派发 [Intel 备用流程](../.github/workflows/game-ipa-intel.yml)，传入 `expected_sha`。已有同提交在跑或成功的备用任务时不重复派发。ARM 如果稍后拿到机器，两台 Mac 可能并行。Intel 仅生成真机包，模拟器验证仍看 ARM。
3. 若 ARM 没执行过步骤且检查注释明确显示容量不足或未分配 runner，监测会在主流程结束后仅重跑一次 iOS 任务。代码错误、依赖错误、测试失败、人工取消或已有新提交均不盲重试。监测最多等 26 分钟。重跑不会再次触发监测。改 iOS 任务名时同步 [监测脚本](../scripts/ios/watch_game_ios.py) 的 `IOS_JOB`，用 `python -B scripts/ios/test_watch_game_ios.py` 验证。
4. 监测超时、权限不足或手动运行主流程时，先按 SHA 查已有任务和制品。确需补包时手动派发 Intel 工作流，指定游戏版分支及完整 SHA。检查日志后再决定是否只重跑失败的 iOS 任务。无需空提交，也不要把密钥写入仓库。
5. 从先成功的同 SHA 任务下载 IPA。核对工作流 `head_sha`、制品摘要（若提供）、ZIP 完整性、`Payload/EyeProject.app/Info.plist` 的 `com.zkyjss.eyeproject.ios.game`、`iPhoneOS` 和主程序 arm64。IPA 未签名。Android 优先使用本地 `:app:assembleDebug` 的 APK，核对 `com.zkyjss.eyeproject.game`、签名和上一版证书。按短 SHA 放入本树 `build/deliveries/EyeProject-Game-<短SHA>/`，记录取包来源和所有回归结果。

有 GitHub CLI 时可在 PowerShell 中按以下方式查找和下载。没有 CLI 时可用 GitHub 连接器或已认证的 REST API，检查同样的字段。备用流程与主流程的制品同名，下载前先核对运行 ID。

```powershell
$sha = git rev-parse HEAD
gh run list --commit $sha --json databaseId,workflowName,headSha,status,conclusion
# 将本次产生 IPA 的运行 ID 填入 $runId。主流程仍在运行时也可查询已上传的制品。
gh api "repos/{owner}/{repo}/actions/runs/$runId/artifacts" --jq '.artifacts[] | [.name,.digest,.expired]'
gh run download $runId --name ios-unsigned-ipa-game --dir "build/ipa-$runId"
# 仅在自动备用未启动且确需补包时执行下一条命令
gh workflow run game-ipa-intel.yml --ref feat/gamified-screenings -f expected_sha=$sha
```

## macOS 与 CI

使用 [verify-dual-platform.yml](../.github/workflows/verify-dual-platform.yml) 中的工具链。在已安装 JDK、Xcode、iPhone 模拟器、Ruby、Bundler 和 XcodeGen 的 Mac 上从仓库根执行。

```bash
chmod +x gradlew scripts/ios/*.sh
./gradlew -p shared :domain:iosSimulatorArm64Test :screening:iosSimulatorArm64Test
./scripts/ios/verify.sh
```

[verify.sh](../scripts/ios/verify.sh) 运行静态检查、生成工程、安装 Pods，并在 ARM64 模拟器上测试 Release 配置。结果在 `iosApp/build/*.xcresult`。需要页面截图时看[截图工作流](../.github/workflows/capture-ios-pages.yml)。前摄、测距、映光、中文语音及真机手势还需设备验证。

## 打包

- [双端工作流](../.github/workflows/verify-dual-platform.yml)支持手动触发，自动触发分支以目标树的 `on` 为准。正常版制品名为 `ios-unsigned-ipa`，游戏版为 `ios-unsigned-ipa-game`。
- [unsigned-ipa.sh](../scripts/ios/unsigned-ipa.sh) 生成未签名真机包，输出到 `iosApp/build/unsigned/`。先核对 `PRODUCT_BUNDLE_IDENTIFIER`，安装前需要签名。
- 签名打包看 [package-ios.yml](../.github/workflows/package-ios.yml)、[archive.sh](../scripts/ios/archive.sh) 与[导出选项示例](../scripts/ios/ExportOptions.example.plist)。签名材料、密钥与本机配置留在仓库外或忽略路径。
- 独立研究 App 有各自的工程与工作流。主应用的构建结果不能替代研究 App 的验收。

[早期适配与真机反馈](archive/engineering/iOS适配过程.md)保留当时的构建环境和问题记录。
