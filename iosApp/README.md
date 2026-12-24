# AIDE for iOS · 开发预览

从 [v2.2.0](https://github.com/ALKYH/AIDE/releases/tag/v2.2.0) 分出的移植分支。Android 仍使用原来的 Studio 入口。iOS 由 SwiftUI 承载 Compose Multiplatform 页面。

## 在 iPhone 上试用

从 [v2.3.6 Release](https://github.com/ALKYH/AIDE/releases/tag/v2.3.6) 下载 `AIDE-v2.3.6-ios-arm64-resign.ipa` 和 `SHA256SUMS.txt`。先核对 SHA-256，再用自己的 Apple 开发签名和适配设备的描述文件重签安装。此包面向 iOS 16 或更新系统，使用 `iphoneos` SDK 生成，包内只有完整性签名，没有随附 Apple 分发证书或描述文件。直接在 Safari 下载不能完成安装。

也可用自己的开发团队在 Xcode 中从源码运行。请按下文编译真机 framework，选择设备和自己的 Team，必要时改为团队可用的 Bundle ID。应用标识改变会影响原有数据与钥匙串访问，迁移前先备份项目。

## 在 Apple Silicon Mac 上试用

1. 从 [AIDE iOS 工作流](https://github.com/ALKYH/AIDE/actions/workflows/ios.yml?query=branch%3Aport%2Fios-kmp) 的成功运行下载 `AIDE-iOS-Simulator`。展开其中的 `AIDE-simulator.zip`，把 `AIDE.app` 拖到已启动的 iPhone 模拟器。
2. 首次启动会在应用的 `Documents/AIDE` 建立 `Main.kt`。默认打开「对话」。底栏依次为「工作区、产出、对话、设置」。在工作区点左上角文件夹打开目录半屏，下拉手柄或点展开进入完整文件页。点「＋」新建文件，编辑后点底部保存图标。切换页面会保留未保存的草稿，退出应用前请手动保存。
3. 编辑器底部提供撤销、重做、保存和缩进，顶栏「…」可查找与替换。右下角打开工作区助手，展开后和完整对话共享草稿、选区引用和执行记录。点顶栏历史图标可切换对话，引用最多 12000 个字符。本机命令有 `/file` 和 `/find 关键词`。
4. 可用系统「文件」交换工作区顶层的 UTF-8 文本文件。单个文件上限为 256 KiB。磁盘内容发生变化时保存会报错，请先将编辑内容复制到新文件。

## 不连开发主机也能对话

1. 在对话首页点「配置模型服务」，或进「设置 → 模型服务 → 直连模型」。填写兼容 Chat Completions 的 HTTPS 地址和 API 密钥。可以填域名、含版本的基址（如 `https://example.org/v1`）或完整路径。仅本机测试允许 HTTP。
2. 点「获取模型列表」搜索和选择，也能手填默认模型 ID 和每行一个的快捷模型。点「测试连接」会发送一条简短请求，可能按服务商标准计费。测试不发送项目指令、历史、工具或文件。点「保存并返回对话」，在输入框底部切换模型。
3. 密钥默认仅在本次运行中有效，可主动选择存入设备钥匙串。更改地址会清空输入中的密钥。重启后如果需要重新输入，消息会留在草稿里。移除直连配置会同时移除对应密钥。直连配置由本机各项目共用，启用方式和快捷模型选择按项目保存。换地址后，其他项目需确认新配置。
4. 在「对话偏好」设置项目指令、历史轮数、温度、输出上限和流式回复。服务不支持某些参数时选择「服务默认」，不支持工具时在「助手权限与数据」关闭工具调用。Markdown、跟随滚动和回执显示仅影响阅读。
5. 引用文件会把代码发送给当前模型。工具可逐项禁用，文件、Git 和任务调用还需逐次批准。历史按项目保存在本机，包含已发送的引用、回执和撤销快照。关闭草稿保存只影响未发送的内容。清空项目对话不会还原磁盘文件。

## 后台与通知

在「设置 → 对话偏好 → 任务与确认通知」允许提醒。等待操作授权、需要回答问题、任务完成或失败时，应用可在后台发送本地通知。通知只显示状态，点按后回到 AIDE 查看内容。

切到后台时，AIDE 会向 iOS 申请额外执行时间，并在本轮结束时先保存对话。后台时间由系统决定，长任务仍可能暂停。回到应用后先检查最后一条回执，再决定是否重试，避免重复执行已经生效的操作。

## 使用远程工作区

1. 按照[服务端说明](../remote/README.md)启动个人开发服务。打开「设置 → 开发环境」或「工作区 → … → Git」，填写 HTTPS 地址和连接令牌，点「连接」。本机文件不会主动上传，令牌默认仅本次连接使用。可以选择保存在钥匙串中，断开后可点「忘记连接信息」删除。
2. 在「文件」页打开远程文件并编辑、保存。打开「Git」查看变更，点文件查看红绿差异，按文件暂存或取消暂存。提交图、分支、远程和储藏与 Android 共享数据模型及提交线绘制。拉取仅允许快进合并。
3. 在「对话」底部选择服务端可用的模型，用「＋」引入文件，或在编辑器中选中代码后引用。可查看历史、从指定轮次分支、补充、停止、重试、批准或拒绝工具。默认发送同一服务最近 16 个有效轮次。历史按服务地址和项目 ID 分开保存，重新连接相同项目即可恢复。模型可更新任务清单、提出澄清问题和申请工具调用。连续工具调用没有固定轮数上限，长任务可能增加模型用量，可随时停止。
4. 在「产出」选择远程任务并运行，顶栏终端按钮可查看最近一次工具的输出。也可用 `/run 任务名`，或用 `/git` 查看变更。工具输出会保留在对话中。只有助手的文件工具修改支持条件撤销，命令产生的修改需通过 Git 处理。

## 原生玻璃和终端

iOS 26 及以上使用 UIKit 的 `UIGlassEffect` 绘制底栏、选中透镜和终端窗口。早期系统使用系统磨砂材质，开启「降低透明度」时采用实色。导航拖动、文字和图标继续使用共享组件。

点顶栏右侧的终端图标可查看「工具详情」。在开发主机[开启独立终端授权](../remote/README.md#可选的交互式终端)后，切换到「终端命令」并输入终端令牌。输入由 SwiftTerm 转发到主机的真实 Bash PTY。横滑快捷键栏可找到方向键、Tab、Esc、Ctrl+C、Ctrl+D 等。点 Ctrl 后再按字母可发送组合键，也可使用硬件键盘。拖动标题栏移动浮窗，右上角可全屏或关闭，点击下方电源图标可断开。切换到「工具详情」不会断开，关闭窗口会结束会话。

「设置 → 个性化」可调整主题、启动页面、原生玻璃底栏和底栏文字。「设置 → 编辑器」可调整字号、行号、缩进。显示偏好保存在设备上。

模拟器包不能安装到实体 iPhone。Git 和远程任务需要连接开发服务。本机目录没有内置 Git、Codex、Shell 或 Android 工具链。当前任务由主机执行，产物留在主机。

## 从源码编译

使用 Apple Silicon、Xcode 26、JDK 25 和 XcodeGen。从 `port/ios-kmp` 分支的仓库根目录执行。Gradle 通过 `-PiosOnly` 跳过 Android 应用和预览工程，无需下载 Android 的 Bash 资源。

```sh
brew install xcodegen
./gradlew -PiosOnly :shared:linkDebugFrameworkIosSimulatorArm64 :shared:iosSimulatorArm64Test
xcodegen generate --spec iosApp/project.yml
xcodebuild -project iosApp/AIDE.xcodeproj -scheme AIDE -configuration Debug \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath build/apple \
  ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build
```

也可以打开生成的 Xcode 工程运行。变更 Kotlin 代码后先重新链接对应 framework。真机调试需要 `:shared:linkDebugFrameworkIosArm64` 和 Xcode 的开发者签名配置。CI 的 `smoke.sh` 会创建并清理临时模拟器，核对两次启动时的编辑器画面，并分别打开 Git 连接页和对话首页。截图位于工作流的 `AIDE-iOS-Screens`。

## 生成真机 IPA

在 Mac 上执行 `bash iosApp/package-ipa.sh`。脚本构建 Release 版 Kotlin/Native framework 和 SwiftUI 应用，验证 ARM64、平台、版本、可执行权限与代码签名，输出到 `build/ipa/`。脚本不读取个人证书。重签后文件校验值会改变。

从 2.2.0 开始，发布新版本时同步修改 `iosApp/project.yml` 中的版本和构建号，在 iOS 源码提交上推送与版本一致的 `ios-vX.Y.Z` 标签。[IPA 工作流](../.github/workflows/ipa.yml) 会生成 `AIDE-iOS-Device` 产物。维护者核对后将 IPA 附加到对应的 `vX.Y.Z` Release，并把 SHA-256 加入该版本的校验清单。Android 和 iOS 的源码提交可能不同，以 Release 内的链接为准。

## 共享边界

| 位置 | 责任 |
| --- | --- |
| [commonMain](../shared/src/commonMain/kotlin/com/alky/aide) | Miuix 主题和工具栏、编辑器输入与高亮、选区、定位、历史、查找替换、对话分轮、任务进度、共享工作区 UI、Git 图、差异、会话控制与远程协议 |
| [iosMain](../shared/src/iosMain/kotlin/com/alky/aide) | Darwin HTTP 传输、私有会话存储、沙箱文件适配、Compose 视图控制器 |
| [Android](../app/src/main/java/com/alky/aide) | 现有导航、设置和工具链，平台行号绘制和编辑器操作，Android 会话存储与执行 |
| [SwiftUI](AIDE/AIDEApp.swift) 与 [UIKit](AIDE/StudioWidgets.swift) | 应用生命周期、系统文档目录、玻璃效果、钥匙串、后台执行和本地通知 |

Android 回归命令为 `./gradlew :shared:testAndroidHostTest :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`。共用测试同时在 Android 主机和 iOS 模拟器执行。
