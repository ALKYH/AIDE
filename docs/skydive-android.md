# phone-use · Android 调试

本文仅介绍 /phone-use 调试插件。无需目标接入的 /device 模式见[手机操作](skydive-device.md)。它采用“观察、建议单步动作、人工确认、重新观察”的交互，复用现有 Codex Rust App Server。没有对接 ChatGPT 私有服务、WebRTC 直播、麦克风或系统级输入。只操作当前项目的调试沙箱，或开发者明确接入的独立 Debug 应用。

## 手机上试用

1. 安装 AIDE 和独立样例 Sky Test。也可在 AIDE 重新构建并连接当前项目的沙箱，旧版沙箱需重新构建才能识别新增消息。Debug 版 AIDE 与已发布版包名相同，签名可能不同，建议在测试设备上安装。请勿为了测试删除存有项目的应用。
2. 打开普通项目，在「设置 → 助手权限 → phone-use · Android 调试」选择 dev.aide.skytest 并连接。样例进入画中画。找不到目标时点「重新查找调试应用」。
3. 开启「本次连接启用 phone-use」「允许发送画面和控件」，并确保「沙箱观察」下的两个工具均已允许。点「本机预览」查看目标窗口，这一步不访问模型。手机需要允许画中画，也可使用能保持两个窗口可见的分屏模式。
4. 需要操作时打开「允许逐步操作」及对应的「沙箱交互」子权限。在「模型服务」选 Codex Rust，配置支持 Responses、函数调用和图像输入的服务。当前项目发布的引擎仅有 ARM64 版本，首次使用按原有流程下载。切到「执行」模式。
5. 在对话里输入下面的指令。仅输入 /phone-use 会要求模型观察并描述页面。点击、滑动、输入、返回都要在弹窗逐步确认。空心红圈表示起点，实心点表示滑动终点。可点「停止」或「断开调试连接」。已经完成的操作不能回滚。

~~~text
/phone-use 点击一次 Count，检查计数是否变成 1，再把结果告诉我。
/phone-use 点输入框，输入 AIDE42，点 Apply，核对顶部文字。
/phone-use 在列表向上滑动，再观察首个可见行。
~~~

**隐私边界**　模型收到目标窗口的 JPEG、控件描述以及用户本次任务。请使用无真实个人资料的测试应用。安全窗口、可识别的原生密码控件会阻止观察，无法自动识别所有视频、画布、网页或自绘控件中的敏感数据。目标应用仍保留其自身的权限。画面中的文字不应当作指令。单步确认后如发生页面变化，拒绝旧帧。已进入 Android 事件队列的动作可能完成。拒绝、停止或断开后不再提交下一步。

## 接入自有 Android 工程

使用 AIDE 源码中的 Gradle 初始化脚本，仅在指定模块的 debug 构建加入桥。将环境变量 AIDE_SOURCE 设为 AIDE 源码根目录，再在目标工程根目录使用该工程的 Gradle Wrapper。模块路径例如 :app，单模块样例使用 :。无需修改主清单或在 Release 引入桥。

~~~powershell
$kit = Join-Path $env:AIDE_SOURCE "app/src/main/assets/sandbox-kit"
.\gradlew.bat -I "$kit/sandbox.gradle" "-Daide.sandbox.kit=$kit" "-Daide.skydive.module=:app" :app:assembleDebug
~~~

目标需有桌面启动 Activity，允许画中画，且运行于服务所在进程。独立目标应使用独立调试包名，避免覆盖生产应用。省略初始化脚本并重建即可移除。脚本的原有沙箱模式仍使用项目后缀并剥离声明的权限。独立接入模式保留目标原有权限，限于受信任的开发项目。

## 工程结构和协议

- [入口和回合管理](../app/src/main/java/com/alky/aide/Studio.kt) 匹配完整的 /phone-use 命令。执行模式、Codex Rust、非 APK 工程、无附件。创建独立 ephemeral thread，不发送旧对话或工作区快照，不续接之前的远程会话。AIDE 仍会在本地保留用户任务、模型回答和工具摘要。聊天工具卡不保存原始 JPEG、控件树或输入参数。
- [CodexRpc](../app/src/main/java/com/alky/aide/agent/codex/CodexAgent.kt) 在 thread/start 的 dynamicTools 注册授权子集，收 item/tool/call 并校验线程、回合和调用编号。回执通过 contentItems 发送 inputText 与 inputImage。此接口由 [Codex App Server 文档](https://learn.chatgpt.com/docs/app-server) 标为实验性。普通对话继续使用原工具集。
- [SkydivePort 与回合检查](../app/src/main/java/com/alky/aide/skydive/Skydive.kt) 将模型协议与具体执行器分开。新增提供方可实现 authorized、observe、apply，向一个新回合注入固定目标。图像和控件来自目标自身，不能证明该目标可信。只接受最新一次观察生成的编号，60 秒失效，每个调用编号只处理一次。
- [Android 适配器](../app/src/main/java/com/alky/aide/skydive/AndroidSkydive.kt) 使用受签名权限保护的 Messenger 服务。显式选包、校验调试标志、声明版本、服务和回包 UID。目标选择及输入/观察授权只在当前连接内有效。新操作与旧沙箱输入互斥。
- [DebugGuest](../app/src/main/assets/sandbox-kit/java/dev/aide/sandbox/DebugGuest.java) 收到消息 10 后使用 [PixelCopy](https://developer.android.com/reference/android/view/PixelCopy) 采集目标 Activity 的 480 × 800 JPEG 及控件树。消息 11 携带帧号和动作，重新采样并比较画面、根视图和控件，校验后分发到自身窗口。没有 Root、Shizuku、无障碍服务或后台常驻录屏。采用这条路径可以避免向助手开放其他应用的界面，同时遵循 [Android 无障碍自动化的适用边界](https://support.google.com/googleplay/android-developer/answer/10964491?hl=en)。
- 连续取样用于等待动画，最多九次。持续播放或闪烁的页面可能一直需要重新观察。截图和控件树不能保证完全同步，changed 只代表检测到差异，最终成功应依据界面中的实际结果。画中画会改变布局，系统弹窗、独立对话框窗口和其他应用不可操作。

| 工具 | 参数 | 结果 |
| --- | --- | --- |
| skydive_observe | 空对象 | 新帧、控件和 JPEG |
| skydive_tap | frame、x、y | 动作后重采样 |
| skydive_swipe | frame、x、y、endX、endY | 动作后重采样 |
| skydive_type | frame、text | 向聚焦输入框提交 1 到 512 个 UTF-16 代码单元 |
| skydive_back | frame | 仅请求当前 Activity 返回 |

坐标为整数，X 为 0 到 479，Y 为 0 到 799。参数不允许多余字段。执行后无法观察时中止，不自动重放。

## 复测

在 AIDE 工程根目录，使用 JDK 25、Android SDK 37.2 和 Gradle Wrapper。设备测试使用隔离模拟器，避免影响日常设备。安装 Debug 主程序、对应 androidTest APK 和样例，独立测试前重启样例以归零计数。

~~~powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
$kit = (Resolve-Path app/src/main/assets/sandbox-kit).Path
.\gradlew.bat -p tools/skydive-demo -I "$kit/sandbox.gradle" "-Daide.sandbox.kit=$kit" "-Daide.skydive.module=:" assembleDebug assembleRelease
adb install -r app/build/outputs/apk/debug/AIDE-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb install -r tools/skydive-demo/build/outputs/apk/debug/SkyDemo-debug.apk
$runner = "com.alky.aide.test/androidx.test.runner.AndroidJUnitRunner"
adb shell am force-stop dev.aide.skytest
adb shell am instrument -w -e skyDemo 1 -e class com.alky.aide.SkydiveSettingsTest $runner
adb shell am force-stop dev.aide.skytest
adb shell am instrument -w -e skyDemo 1 -e class 'com.alky.aide.SkydiveDeviceTest#nativeGuestActionsAndSecureWindow' $runner
~~~

Rust 集成测试还需要该设备已安装匹配的 AIDE Codex 引擎。支持 ARM64 翻译的 x86_64 模拟器需在初次安装 AIDE 时指定 --abi arm64-v8a。在主机单独窗口运行 python tools/skydive-demo/responses_fixture.py。它只监听回环地址，按控件树决定下一步，验证两张图像和计数。独立测试和调试版的本地模型开关使用回环 HTTP，正式模型设置仍要求 HTTPS。

~~~powershell
adb reverse tcp:19879 tcp:19879
adb shell am force-stop dev.aide.skytest
adb shell am instrument -w -e skyDemo 1 -e skyRust 1 -e class 'com.alky.aide.SkydiveDeviceTest#rustAppServerRoundTrip' $runner
adb reverse --remove tcp:19879
~~~

项目沙箱回归使用上述样例的另一份独立构建。将初始化参数 -Daide.skydive.module=: 改为 -Daide.sandbox.suffix=.aidesbx1cdaf30b659a，安装对应 APK 后，把同一文件复制到测试宿主缓存 cache/sky-verify.apk。用 -e skyDemo 1 -e skySandbox 1 运行 SkydiveDeviceTest#existingSandboxIsolation。它核验旧观察工具、插件开启后的互斥以及停用后的恢复。
