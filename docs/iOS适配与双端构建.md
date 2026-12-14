# iOS 与双端构建

先按[项目入口](../README.md)确认目标版本。SwiftUI 与安卓共用 [KMP 引擎](../shared/SHARED.md)。iOS 源码在 [iosApp/Sources](../iosApp/Sources/)，工程规格在 [project.yml](../iosApp/project.yml)，依赖看 [Podfile](../iosApp/Podfile)。修改规格后重新生成工程，不手改生成的 Xcode 工程。

## Windows

```powershell
python scripts/ios/check_project.py
.\gradlew.bat -p shared :model:jvmTest :domain:jvmTest :screening:jvmTest :sync:jvmTest
```

静态检查核对平台边界、主题、模型与工程文件。Windows 可跑 JVM 和安卓回归，Swift 编译、链接和模拟器测试需要 macOS。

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
