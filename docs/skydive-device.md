# Skydive 手机操作

在普通项目的「对话 → 执行」使用 `/device`。这条路径只绑定本次选定的前台窗口。普通第三方应用无需集成 SDK 或重新签名。项目沙箱和自己的调试工程仍可用 [/skydive](skydive-android.md)。

## 准备

- 使用没有真实账号或隐私资料的测试设备，竖屏，全屏，保持解锁，隐藏通知。应用切换、系统对话框、多窗口、键盘和部分厂商的系统界面都可能使会话停止。
- 打开「设置 → 模型服务」，选择「远程模型」。已有 Chat Completions 服务可用 AIDE Native，Responses 服务可用 Codex Rust，后者首次使用需要下载 ARM64 引擎。两条路径都需要支持函数调用和图片输入的模型。填写可信的 HTTPS 地址、模型 ID 和服务要求的 API 密钥，再保存配置。调试版未配置模型时也可使用下面的本机测试服务。
- 启动 Shizuku。可以由 ADB 或 Root 启动。也支持已提供 Shizuku 接口的 Sui。设备设置为 Root 时验证服务 UID 为 0。本功能只使用这个代理，没有调用独立 su 的路径。标准设备模式也可以在本次面板明确授权使用 Shizuku。
- 打开「助手权限」中「沙箱观察」的画面权限。按需开放「沙箱交互」下的点击、滑动、输入和返回权限。也可在启动面板打开「只观察」，本次会话只向模型提供观察工具。先断开已连接的调试沙箱。

## 使用

1. 在对话输入 `/device` 和任务，或用「添加上下文与操作 → 操作手机应用」。空任务可以在弹窗里补写。不附加文件。
2. 可先点「测试 API」。它会让模型调用一次观察工具，并把 AIDE 在内存生成的随机两位数字图片作为回执。只有读数匹配才显示通过。测试会使用模型额度，不截屏、不发送真实任务，不要求 Shizuku 授权。工具调用成功而读数错误时，检查视觉支持或改用更强的模型。
3. 按名称或包名搜索目标，核对包名、提供方和任务。首次需在 Shizuku 提示里授权 AIDE，并允许 AIDE 显示在其他应用上层。可以在系统设置和 Shizuku 管理器中收回授权。
4. 点击「共享并开始」或「共享并观察」，完成本次系统屏幕共享确认。AIDE 打开目标，显示状态栏和指针。指针从中心开始，定位后指向建议点击位置或滑动起点，取图和输入瞬间暂时隐藏。坐标显示在 480 × 800 模型画面内。
5. 确认时核对应用、控件名称、指针位置和输入内容。按钮重名或控件不可见时不要猜测。点悬浮栏文字可以上下换边。每次动作只允许一次确认，点「停止」会结束本轮并释放投屏。结束摘要在悬浮窗保留约 12 秒，AIDE 还在运行时也会收到一条临时状态。已送入系统的事件无法撤销。
6. 模型每次得到动作后的新观察。画面变化不等于任务成功，需比对可见结果。模型可能选错，尤其是小模型对自然语言的理解有偏差。不得用于敏感信息、账户操作、支付、对外发送或破坏性操作。

## API 对接

| 引擎 | 地址 | 工具与回执 |
| --- | --- | --- |
| AIDE Native | HTTPS 根地址、以 /v1 结尾的地址或完整 /chat/completions 路径 | 发送 tools[].function，要求单个 tool_calls 元素。回传对应 tool_call_id 的 tool 文本，紧接一条包含 image_url 的 user 消息。只发送最新图像。 |
| Codex Rust | HTTPS 根地址、/v1 或 /v1/responses | 使用原生 App Server 的 dynamicTools 和 item/tool/call，用 inputText、inputImage 返回结果，由引擎转换成 Responses 请求。 |

以点击为例，先调用 skydive_observe，参数为 {}。读取返回的 frame、controls 和图片，再调用 skydive_tap。参数形如 {"frame":"最近一次回执的编号","x":59,"y":432}，实际运行时必须采用当次返回的编号和坐标。图片坐标从左上角开始，x 为 0 到 479，y 为 0 到 799，系统边缘和可见键盘区域另行限制。每次工具调用使用新 ID，操作成功后新的回执已经包含画面。过期、并行或未开放的动作会被拒绝。模型服务不能自行启动屏幕共享或批准动作。

API 自检和手机操作回合分开，测试通过只证明该模型能完成一次工具调用和读图，不能保证它能规划或识别所有界面。收到 401 或 403 时核对密钥和模型权限。404 应核对引擎、路径和模型名。400 或 422 应检查服务是否兼容工具调用和多模态请求。协议参考 [函数调用](https://developers.openai.com/api/docs/guides/function-calling/) 和 [Codex App Server](https://developers.openai.com/codex/app-server/)。

## 本地真实模型测试

电脑准备完整 Qwen3.5-0.8B 权重和与本机匹配的 PyTorch、Pillow、Transformers。验证环境使用 Python 3.13、torch 2.10.0+cu130、transformers 5.5.4，显卡 GTX 1660 Ti。脚本仅从给出的本地目录读权重。CPU 会慢很多。安装包不含模型、Shizuku 或 Codex 原生引擎。

```powershell
python -u tools/skydive-demo/real_model.py "D:/models/Qwen3.5-0.8B"
```

保持服务运行，在另一个终端把 DEVICE 替换为测试设备的 adb 序列号。

```powershell
adb -s DEVICE reverse tcp:19879 tcp:19879
```

调试版选用本地助手并打开「本地 Qwen 测试」，仅对当前回合使用回环地址，不发 API Key。服务只监听电脑的 127.0.0.1，未做用户认证。仅在可信的专用调试设备和主机上使用。测试结束后按 Ctrl+C 关闭模型服务并执行 `adb -s DEVICE reverse --remove tcp:19879`。正式模型设置仍要求 HTTPS。

在 Fossify Calculator 初始值为 0 时发送以下任务并选择 `org.fossify.math`。

```text
/device Tap 7,Tap +,Tap 5,Tap =
```

适配器先请求观察，然后对每个逗号分隔的指令单独运行一次视觉模型，输入真实 JPEG 和当前候选标签。只把唯一匹配的标签转换成控件中心点，不推测缺失坐标。最后一次推理读取画面中的结果。仅支持 1 至 8 个点击步骤，复杂规划、滑动、文本、返回需要完整的 Responses 工具模型。此测试验证视觉推理、选键和多轮工具反馈，未验证从一个算式自动规划多步。

## 实现及限制

- `DeviceSkyLauncher` 收集任务及本次授权。非导出的 `SkyDeviceService` 管理前台服务、MediaProjection、通知停止入口、浮层和 4 分钟会话上限。会话绑定使用进程内一次性值，密钥不放在启动 Intent 中。
- `DevicePort` 实现 `SkydivePort`。按配置使用内置 Agent 或 CodexAgent，在独立临时回合中仅注册已获准的 skydive_observe、skydive_tap、skydive_swipe、skydive_type、skydive_back。最多 12 次工具调用，逐次处理。工具返回结构化文本和最新截图。不给模型提供项目、安装、日志或通用命令工具。
- `SkyDeviceBridge` 在原有 Shizuku UserService 中运行。固定的系统命令检查前台窗口、显示器、UID 和窗口属性。UIAutomator 获取控件树，发送前过滤普通输入框的文字。使用一次性票据，最长 60 秒，确认最长 45 秒。执行前复查控件树摘要和窗口身份。滑动固定为 360 毫秒，英文输入限 160 个普通 ASCII 字符，需聚焦普通原生输入框。
- 使用主屏的 MediaProjection 屏幕共享。模型收到任务、屏幕图像和控件摘要。状态栏、底部边缘、系统报告的可见键盘区域和悬浮栏区域在生成 JPEG 时遮挡。应用不把画面写入聊天存档。屏幕内通知、系统未报告的浮动键盘和其他覆盖层可能入图，普通输入框中的文字仍可能出现在像素中。模型服务自身的数据处理由该服务决定。
- 排除系统应用、自身、跨用户目标和部分敏感包。检测到安全窗口、原生密码控件或特定敏感提示时拒绝。包名和控件检测无法识别所有自绘、网页或敏感内容。前台检查与系统注入无法原子完成，检查后若恰好切换窗口，已发出的输入可能到达变化后的界面。单窗口模式下进入同应用另一个 Activity 也可能停止。
- 部分 ROM 不允许覆盖层、输入注入或具有不同的 dumpsys 输出。界面树不可读取会中止，测试时关闭占用 UIAutomator 的工具。Android 版本、厂商浮窗策略和 Root 路径需要分别验证。

## 独立的协议回归

从仓库根目录执行 `./gradlew -p tools/skydive-demo assembleDebug`，不要使用沙箱初始化脚本。将生成的普通 SkyDemo-debug.apk 安装在测试设备。先结束本地模型服务，使用同一回环转发启动 `python -B -u tools/skydive-demo/device_fixture.py`。通过调试版的本地服务开关，选择 Sky Test，发送 `/device DeviceQA`。这是预设的协议测试，不能计为模型成绩。

核对并逐次确认聚焦文本框、输入 AIDE42、Apply、必要时返回收起键盘、上滑、返回和 Secure。测试服务只识别样例控件，检查应用反馈。最后一步让样例开启安全窗口，预期本轮终止且没有新截图送达测试服务。下次试验前先退出样例。常规验证使用 `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease`。

接口资料见 [Shizuku UserService](https://github.com/RikkaApps/Shizuku-API)、[Android 屏幕共享](https://developer.android.com/media/grow/media-projection)、[Codex App Server](https://learn.chatgpt.com/docs/app-server) 及 [Qwen3.5-0.8B](https://huggingface.co/Qwen/Qwen3.5-0.8B)。
