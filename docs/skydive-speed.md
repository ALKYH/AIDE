# Android 手机操作延迟

## 和桌面 Skydive 的区别

[OpenAI 对 Skydive 的技术说明](https://openai.com/index/meet-skydive/)描述的是 macOS 版 ChatGPT。模型能在动作执行期间持续接收画面，还能直接接收语音 token。服务端推理和设备端控制都做了实时优化。在本机的 [Codex 开源版本 ae78265f08](https://github.com/openai/codex/tree/ae78265f08) 中能看到 Computer Use 配置和工具调度代码，未找到同名的完整 Skydive 实现。公开资料无法确定其具体帧率、编码器和内部传输协议。

| 环节 | AIDE Android |
| --- | --- |
| 输入 | 文字或语音识别结果。新指令会中断旧任务。 |
| 画面 | MediaProjection 在本机获取画面。按需遮挡悬浮窗、系统边缘和键盘，发送 480 × 800 JPEG、控件和一次性帧 ID。不会连续上传视频或麦克风音频。 |
| 推理 | Native 使用 Chat Completions。Codex Rust 通过临时 App Server 线程的动态工具与 Responses 通信。首条请求附带画面，每次至多一个动作，操作后直接回传新画面。 |
| 执行 | 已授权的 Shizuku 服务在每步之前复查前台、UID、窗口边界、控件摘要、敏感区域和帧时效。拒绝过期和重复的操作，不自动重放结果不明的动作。 |

## 本次优化

- [设备桥](../app/src/main/java/com/alky/aide/skydive/SkyDeviceBridge.kt) 先排空命令输出，在后台线程等待子进程退出，由外层统一限时，减少短命令的轮询开销。
- [控件读取](../app/src/main/java/com/alky/aide/skydive/SkyLiveTree.kt) 在 Android 14+ 尝试复用本轮 UiAutomation 连接，限定目标包，不抑制现有无障碍服务。每次等待页面短暂稳定，再调用 [clearCache](https://developer.android.com/reference/android/app/UiAutomation#clearCache()) 读取新树。任务结束、中断和主动换应用时释放。连接入口属于非公开框架接口，厂商系统可能不支持。无法初始化时使用原来的 [uiautomator dump](https://android.googlesource.com/platform/frameworks/testing/+/refs/heads/main/uiautomator/cmds/uiautomator/src/com/android/commands/uiautomator/DumpCommand.java)。安全校验失败时停止。
- 点击和输入收到目标应用的内容变化事件后可以提前复查。事件只用于唤醒，结果仍需核对。没有事件时保留 175 ms 等待，滑动和返回也保留原等待时间。
- 手机任务的本地请求历史及时释放已消费的画面和控件文本。旧工具回执仅保留调用关系和变化标记。当前用于验证的帧仍保留到下一步。此操作不会删除已经发往模型服务的内容。
- 「优先响应速度」仅在模型声明支持低推理强度时显示，默认关闭。开启后，手机操作和 API 自检根据引擎使用 [Chat Completions 的 reasoning_effort](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) 或 [Codex turn/start 的 effort](https://developers.openai.com/codex/app-server/)，取值为 low。普通聊天保持原配置。复杂任务若出现误判，请关闭该选项。

## 测量范围与原始数据

Android 17 x86_64 模拟器，2 个虚拟 CPU、2 GiB RAM，1080 × 1920、480 dpi。目标为仓库的无网络权限 Sky Test。每轮启动新的演示 Activity，首次读树单独计时，再点六次 Count。每次都核对计数值并确认旧帧失效。原版为 ba2c2fb，计入当时由客户端执行的 175 ms 等待。新版由设备桥负责等待。

| 路径 | 首次读树 | 六次操作耗时，单位 ms | 中位数 |
| --- | ---: | --- | ---: |
| 旧版设备桥 | 2565 ms | 5056、5055、5053、5059、5055、5059 | 5055.5 ms |
| 新版强制兼容路径 | 2118 ms | 4272、4273、4199、4231、4224、4227 | 4229 ms |
| 新版快速路径 | 188 ms | 366、311、300、330、283、291 | 305.5 ms |
| 新版通过实际 Shizuku Binder | 单独验证 | 398、377、350、362、433、325 | 369.5 ms |

前三行通过 [SkyBridgeBenchmark](../app/src/androidTest/java/com/alky/aide/SkyBridgeBenchmark.kt) 在 shell 进程调用生产设备桥。计时包括动作前复核、输入、等待和新控件树读取。第四行使用安装后的应用和测试 APK，通过 [SkyBrokerTest](../app/src/androidTest/java/com/alky/aide/SkyBrokerTest.kt) 调用实际 Shizuku 服务，还验证了普通文本输入、滑动、返回、任务中断和受保护窗口拒绝。两类测试均不含投屏授权、JPEG 采集、网络、语音和模型推理。样本量较小，不据此推算端到端速度或实体机 P95。

## 复测与排查

使用无私人信息的专用模拟器，安装 tools/skydive-demo、AIDE 调试版与测试 APK。启动 Shizuku 并授权 AIDE。每轮先重新打开 Sky Test，使计数器回到 Ready。运行 SkyBrokerTest 时提供测试参数 skyBroker=1、demoUid=演示应用实际 UID，验证快速路径时再传 expectLive=1。结果见 SkyQA 日志。直接对比设备桥时，SkyBridgeBenchmark 的参数依次为演示应用 UID 和 dump 或 live。

调试版 SkyTiming 日志分别记录控件读取、截图与焦点复查、模型与前台检查、动作与等待的毫秒数。若主要时间花在模型阶段，应继续比较同一任务的服务端首包、工具参数返回时间和请求次数。持续传输视频和音频还需要支持实时输入的模型服务，以及单独的共享范围说明和停止控制。
