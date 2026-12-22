# phone-use · Android 手机操作延迟

## 默认直连与屏幕共享

Android 17（API 37）x86_64 模拟器，用 [PhoneFlowTest](../app/src/androidTest/java/com/alky/aide/PhoneFlowTest.kt) 在相同对话中交替打开时钟和文件，各四轮。两组都用无障碍通道。计时从点击发送到核验前台后写入对话，不含输入草稿和两轮间隔。这组操作在本机完成，不包含在线推理。

| 模式 | 完成 | 首次请求 | 其余 7 次中位数 | 后续范围 |
| --- | --- | ---: | ---: | ---: |
| 默认读取控件 | 8/8 | 1341 ms | 1170 ms | 863–1305 ms |
| 开启共享 | 8/8 | 6757 ms，含手动确认 | 1642 ms | 1124–1991 ms |

首次请求含服务启动，手动确认时间不可复现。后续请求中位数在这组样本里降低约 29%。两组撤销访问权限后都结束会话。另一次无障碍测试每轮追加「打开 Sky Test，点击 Count」，共完成 12/12 条指令，实际计数从 0 变为 4。直连期间检查系统 MediaProjection 状态为空。使用本地 HTTPS 模拟模型跑通三次工具点击和最终核验，5 次请求都检查了没有图片。该用例模拟工具转交，人工确认了每次点击。

[SkyBridgeBenchmark](../app/src/androidTest/java/com/alky/aide/SkyBridgeBenchmark.kt) 在同一模拟器的 UID 0 测试进程中调用生产设备桥。实时控件连接和逐次导出控件树各完成 6 次计数点击，含事前检查、执行、等待和复查的中位耗时分别为 266 ms 和 4240 ms。两组均拒绝重放旧凭据、打断后继续操作及读取安全窗口。这个基准不含对话、Root 授权管理器、Shizuku 进程连接或模型推理。只有 su 的设备使用较慢的逐次导出路径，有条件时优先选择无障碍或已授权的实时控件通道。

这些数据是小样本回归记录，不能推算特定实体机的延迟和可靠性。

## phone-use 与 OpenAI 桌面版 Skydive 的区别

[OpenAI 对 Skydive 的技术说明](https://openai.com/index/meet-skydive/)介绍了桌面版 ChatGPT，并在 12 月 18 日补充了 Windows 支持。模型能在动作执行期间持续接收画面，还能直接接收语音 token。服务端推理和设备端控制都做了实时优化。在本机的 [Codex 开源版本 ae78265f08](https://github.com/openai/codex/tree/ae78265f08) 中能看到 Computer Use 配置和工具调度代码，未找到同名的完整 Skydive 实现。公开资料无法确定其具体帧率、编码器和内部传输协议。

| 环节 | AIDE Android |
| --- | --- |
| 输入 | 文字、本地语音起始打断和听写。暂停后的草稿由用户确认。 |
| 画面 | 默认直接读取控件和坐标，不创建屏幕共享。手动开启共享后，MediaProjection 在本机获取画面。按需遮挡悬浮窗、系统边缘和键盘，发送 480 × 800 JPEG、控件和一次性帧 ID。不会连续上传视频或麦克风音频。 |
| 推理 | 可选 [Realtime WebSocket](https://developers.openai.com/api/docs/guides/voice-websockets?voice-api=realtime) 复用同一任务的连接，按[独立响应和图像输入](https://developers.openai.com/api/docs/guides/realtime-conversations)传入最新画面。Native 使用 Chat Completions。Codex Rust 通过临时 App Server 线程的动态工具与 Responses 通信。首条请求附带控件与可选图片。单步工具一次执行一个动作，多步规划则允许模型给出一段受约束的语义步骤。设备逐步读取新画面并核验，计划结束或无法继续时再发送当前画面。 |
| 执行 | 无障碍、已授权的 Shizuku 或 Root 通道在每步之前复查前台、UID、窗口边界、控件摘要、敏感区域和帧时效。拒绝过期和重复的操作，不自动重放结果不明的动作。 |

## 对照与取舍

[官方技术说明](https://openai.com/index/meet-skydive/)披露了实时视频和语音输入，以及推理栈和设备控制端的共同优化。没有公开能证明桌面版采用本文的 JSON 计划协议。Android 的优化重点是减少等待远端模型的次数。开启共享后，画面变化由本地亮度采样通知执行器，小范围文字变化通过超时后重读控件兜底。查询结果出现前不会把每个加载画面都上传。每次实际输入仍检查最新窗口与控件树，拒绝重复使用旧帧。复杂页面和不支持的动作仍会回到单步模型控制。

## 实时路径复测方法

[SkySessionTest](../app/src/androidTest/java/com/alky/aide/SkySessionTest.kt) 在 Android 17 x86_64 模拟器上启动真实 Studio、前台服务、MediaProjection、悬浮窗、Shizuku 和 Sky Test。计时从收到系统共享授权回调开始，包含启动目标应用、控件读取、图片遮挡与压缩、请求、点击、复查和回执。不包括用户选择应用和确认授权的时间。

在专用模拟器上安装 debug、androidTest 和演示 APK，先授权 Shizuku 和悬浮窗。每轮关闭演示应用、重置计数。用下面的命令分别传入 http、live 和 local。按系统提示同意共享整个模拟器屏幕。结束后核实演示应用显示 Count = 3，查看 SkyQA 和 SkyTiming 日志。等待窗口切换完成再检查结果，避免外部 UI 自动化与服务同时连接。

~~~sh
adb shell am force-stop dev.aide.skytest
adb shell am instrument -w -e class com.alky.aide.SkySessionTest -e skySession live com.alky.aide.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s SkyQA:I SkyTiming:D
~~~

测试服务在设备回环地址使用临时 TLS 证书，每次等待 120 ms，检查只有一张 JPEG 并根据控件文本确定坐标。http 使用已有 Chat Completions 路径，live 使用 Realtime WSS，local 不访问模型。图像识别精度、公网模型推理、实体机性能不在此测试范围内。

同一调试 APK 上完成 3 组交错测试，共 9 次。模型和本地路径均使用「点击 Count 3 次」，每轮都在演示应用核对计数。每个任务都重新启动应用和采集服务。

| 路径 | 三次用时（ms） | 中位数（ms） | 每轮模型请求 | 单次模型请求含前台检查的中位数（ms） |
| --- | --- | ---: | ---: | ---: |
| Chat Completions | 4029、3883、3918 | 3918 | 4 | 267.5 |
| Realtime | 3844、3199、3845 | 3844 | 4，复用一条连接 | 166.5 |
| 本地快捷点击 | 3158、3200、3708 | 3200 | 0 | — |

模型请求阶段中位数降低约 38%，整个任务中位数只缩短约 2%，小样本波动大，无法据此认定实时连接稳定改善端到端时延。本地快捷点击在这组测试中缩短约 18%。模拟器重启后最先跑的两轮本地点击分别耗时 4900 和 4830 ms，单列为启动样本。启动、控件树和系统输入的开销依然明显。复测期间曾在投屏结束后立即启动外部 uiautomator dump 时触发系统看门狗等待，重启模拟器后改为等待窗口过渡结束，用截图核对计数。

- refresh 在首个回复等待 4 秒时滚动列表，触发大面积背景变化。检测器以 40 × 64 亮度网格采样，间隔至少 90 ms。旧响应失效后再次复查，滑动惯性导致一次动作前摘要不匹配，再次观察后完成，实测共 6 次请求、3 次点击。只有能确认还没下发输入时才会重试。
- interrupt 使用已授权录音的测试机，在调试应用缓存放置经过校验的 asr-model.zip 和 16 kHz 单声道 PCM16 文件 asr-test.pcm。实时节奏回放合成普通话「暂停操作，请等待」，使用本机 Vosk 解码。初版等待首个识别片段用了 1,156 ms。改为连续 3 个 20 ms 音频窗口的能量和过零率判断后，从开始播放到检测到语音用时 313 ms，同轮首个文字片段在 1,063 ms 到达。此处包含样本开头的静音，不包含冷加载模型和实际麦克风延迟。测试保留延迟返回的模型动作，确认中断后不会继续请求。

## 设备桥优化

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

## 流式规划与跨应用对照

在 Android 17 模拟器上使用 Shizuku、原生 Chat Completions 和真实在线模型。每次先停止三个应用，再从 AIDE 对话发出同一条自然语言请求。只在开始时确认应用范围和屏幕共享。测试文件和相册为本地构造的数据。

1. 在 Fossify File Manager 1.6.5 点击 Search，输入 atlas，读取完整文件名 `atlas-37.txt`。
2. 切换到 Fossify Gallery 1.14.3，从相册列表读取 `nebula-58`。
3. 在 Fossify Calendar 1.12.2 翻到下个月。核对画面显示 January 2027，回到对话检查两项名称、编号之和 95 与月份。

同一调试 APK 下，保持上游 SSE 请求不变，只切换本地是否等整份计划收齐。以下时间均为毫秒。以进入手机任务、首次读屏前的 `task-start` 为起点，不计用户授权和起始应用拉起。首步取首次 `dispatch-1`，表示交给设备桥进行复查和点击的时刻。收齐取 `plan-response-end`，本地结束取 `local-plan` 的日志时间。总计取 `verified` 的单调时钟耗时，包含独立模型复核和最后一次设备读屏。

| 模型 | 模式 | 首步 | 计划收齐 | 本地结束 | 总计 |
| --- | --- | ---: | ---: | ---: | ---: |
| gemini-3.5-flash-lite | 整包 | 2223 | 2199 | 6013 | 9113 |
| gemini-3.5-flash-lite | 流式 | 1815 | 1973 | 5440 | 8365 |
| gpt-6-luna | 整包 | 4624 | 4600 | 8126 | 19145 |
| gpt-6-luna | 流式 | 4713 | 5645 | 8469 | 20906 |

四次均完成五个设备动作，每次三次模型请求。流式两次分别提前 158 和 932 毫秒交给设备桥。后者在计划结束前 464 毫秒已经下发搜索词。两组总时长分别减少 748 毫秒和增加 1761 毫秒。后者两次结果判断与复核共用时 12118 毫秒，整包组为 10663 毫秒。每个组合只有一轮最终版实测，服务首包、生成速度、应用启动和复核耗时都有波动，不能据此推断稳定加速比例或实体机 P95。

复测时，调试版的 studio 偏好 `phone.streamPlan` 设为 `off` 可切至整包，默认 `on`。发布版始终优先流式，在「设置 → phone-use → 执行偏好」关闭「多步规划」可退回单步操作。规划只提交当前帧标识、按钮标签、任务及相关包名。首个完整的安全步骤可以先执行，搜索输入须等待配对的结果检查，尾行须等待完整响应。执行中断时丢弃剩余计划，已发生的操作不会撤销。无障碍通道、Realtime 与 Codex 后端未纳入本组测试。

## 无障碍直连与网页实测

在 Android 17 x86_64 模拟器中使用真实的 gemini-3.5-flash-lite，关闭屏幕共享。每轮从 AIDE 对话点击发送开始，到同一会话写入已核验结果为止。首步计到第一次向设备桥下发点击，包含拉起应用、读屏以及需要时的模型降级。开始测试前已配置授权、浏览器和测试数据。实时优先使用 gpt-realtime-2.1，服务的 WebSocket 升级实际返回 HTTP 404，沿用原服务切换到对话模型。降级阶段与初次读屏重叠。

| 任务 | 首步 | 总用时 | 核对方式 |
| --- | ---: | ---: | --- |
| Chrome 149 公开网页 | 2786 ms | 12584 ms | 核对 4 次链接跳转、作者资料和最终标签页 |
| Chrome 149 中文展讯页 | 2492 ms | 9231 ms | 核对 5 个设备动作、两张详情页、编号与差价 |

公开页从 [Quotes to Scrape](https://quotes.toscrape.com/) 首页开始。对话输入“打开 Chrome，在当前网页点击「choices」，查看这个标签唯一的作者，点击「(about)」，记住出生日期和出生地，点击「Quotes to Scrape」返回首页，再点击「abilities」，最后报告当前标签、作者英文名、出生年月日和英文出生地。只浏览。”此前只查答案关键词会把停留在首页的三次点击误判为完成。修复后另行核对浏览器确实显示 Viewing tag: abilities。

中文展讯页在仓库根目录运行 `python -m http.server 18743 --bind 127.0.0.1 --directory tools/skydive-demo/web`，再运行 `adb reverse tcp:18743 tcp:18743`。在测试设备浏览器打开 `http://127.0.0.1:18743/`，使用[网页操作说明](skydive-device.md)里的指令。结果延迟 1400 ms 加载，预期 D71 为 36 元，W28 为 49 元，相差 13 元。实测键盘收起导致一次点击前校验过期，重新取得目标后只执行了一次返回。测试结束执行 `adb reverse --remove tcp:18743` 并停止本地服务。

跨应用另用上面的三款 Fossify 应用做两批交替测试，每批六轮，轮间重启三个目标应用。首批实时优先三次总用时为 10897、9746、11326 ms，直连为 10079、10047、11637 ms。加入键盘稳定检查后，第二批实时优先为 10456、10870、12980 ms，直连为 11098、12123、30074 ms。12 轮均得到正确结果，其中 11 轮无人工步骤，最后一组的 30074 ms 包含一次手动确认。该轮流式计划中途结束，单步补救时未匹配带 Go to 前缀的导航按钮，之后已统一别名判断。开启系统共享另测一轮，真实截图随普通视觉请求提交，含逐步确认用时 57343 ms。

以上是开发过程中的小样本。两条网页路径各报告修复后一次完整验证，不能据此推断线上成功率或 P95。未测成功建立实时连接后的中途断流，未在实体机复测。

## 复测与排查

使用无私人信息的专用模拟器，安装 tools/skydive-demo、AIDE 调试版与测试 APK。启动 Shizuku 并授权 AIDE。每轮先重新打开 Sky Test，使计数器回到 Ready。运行 SkyBrokerTest 时提供测试参数 skyBroker=1、demoUid=演示应用实际 UID，验证快速路径时再传 expectLive=1。结果见 SkyQA 日志。直接对比设备桥时，SkyBridgeBenchmark 的参数依次为演示应用 UID 和 dump 或 live。

调试版 SkyTiming 日志分别记录控件读取、截图与焦点复查、模型与前台检查、动作与等待的毫秒数。若主要时间花在模型阶段，应继续比较同一任务的服务端首包、工具参数返回时间和请求次数。持续传输视频和音频还需要支持实时输入的模型服务，以及单独的共享范围说明和停止控制。
