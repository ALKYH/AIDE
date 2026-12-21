# AIDE for iOS · 开发预览

从 [v2.2.0](https://github.com/ALKYH/AIDE/releases/tag/v2.2.0) 分出的移植分支。Android 仍使用原来的 Studio 入口。iOS 由 SwiftUI 承载 Compose Multiplatform 页面。

## 在 Apple Silicon Mac 上试用

1. 从 [AIDE iOS 工作流](https://github.com/ALKYH/AIDE/actions/workflows/ios.yml?query=branch%3Aport%2Fios-kmp) 的成功运行下载 `AIDE-iOS-Simulator`。展开其中的 `AIDE-simulator.zip`，把 `AIDE.app` 拖到已启动的 iPhone 模拟器。
2. 首次启动会在应用的 `Documents/AIDE` 建立 `Main.kt`。通过「文件」新建或切换文件，编辑后点「保存」。切换页面会保留未保存的草稿，退出应用前请手动保存。
3. 编辑器底部提供撤销、重做、缩进、查找和单次替换。选区可带到对话中查找。对话在本地响应 `/file` 和 `/find 关键词`，只处理当前文件，记录只在本次会话保留。
4. 可用系统「文件」交换工作区顶层的 UTF-8 文本文件。单个文件上限为 256 KiB。磁盘内容发生变化时保存会报错，请先将编辑内容复制到新文件。

模拟器包不能安装到实体 iPhone。此阶段未接入 Git、网络模型、Codex、终端、构建发布和 Android 专属工具链。

## 从源码编译

从仓库根目录执行，使用 Apple Silicon、Xcode、JDK 25 和 XcodeGen。Gradle 通过 `-PiosOnly` 跳过 Android 应用和预览工程，无需下载 Android 的 Bash 资源。

```sh
brew install xcodegen
./gradlew -PiosOnly :shared:linkDebugFrameworkIosSimulatorArm64 :shared:iosSimulatorArm64Test
xcodegen generate --spec iosApp/project.yml
xcodebuild -project iosApp/AIDE.xcodeproj -scheme AIDE -configuration Debug \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath build/apple \
  ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build
```

也可以打开生成的 Xcode 工程运行。变更 Kotlin 代码后先重新链接对应 framework。真机调试需要 `:shared:linkDebugFrameworkIosArm64` 和 Xcode 的开发者签名配置。请只在临时模拟器运行 CI 的 `smoke.sh`，脚本会改写测试应用中的示例文件。

## 共享边界

| 位置 | 责任 |
| --- | --- |
| [commonMain](../shared/src/commonMain/kotlin/com/alky/aide) | Miuix 主题和工具栏、编辑器输入与高亮、选区、定位、历史、查找替换、对话分轮、任务进度及文件接口 |
| [iosMain](../shared/src/iosMain/kotlin/com/alky/aide) | 工作区、文件和对话页面组合，沙箱文件适配，Compose 视图控制器 |
| [Android](../app/src/main/java/com/alky/aide) | 现有导航、设置和工具链，平台行号绘制和编辑器操作，Android 会话存储与执行 |
| [SwiftUI](AIDE/AIDEApp.swift) | 应用生命周期和系统文档目录 |

Android 回归命令为 `./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`。共用测试同时在 Android 主机和 iOS 模拟器执行。
