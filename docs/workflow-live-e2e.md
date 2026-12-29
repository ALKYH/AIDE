# 工作流与后台运行验收

测试使用两台 Android 17 隔离模拟器，项目为新建的 Hello World。模型由本机 OpenCode 提供，两个引擎均选择 `gpt-5.6-luna`。只给模型开放项目文件读取，启用自动审批，禁用记忆、技能维护及输入联想。全程只读取合成示例，不提交用户项目或真实设备数据。

## 验证内容

1. 在工作流页从 AI 生成入口提交自然语言要求，校验 DSL，检查预览并保存。确认新对话为空且未开启定时。
2. 按「运行」，要求模型实际调用 `list_files`。验证工具卡原始回执包含 `README.md`，审批记录为 Auto，首轮回复与回执相符。
3. 单独提交模型判断，命中真分支后进入两层各两次的循环。检查渲染后的提示词顺序为 `CHECK-3-1`、`CHECK-4-2`、`CHECK-5-1`、`CHECK-6-2`，另一分支没有执行。点击运行结果回到专属对话。
4. 重启测试进程，不创建 Studio 页面。注册一小时的持久计划，用 Android 的 `cmd jobscheduler run -f` 提前投递一次，完整重跑同一工作流。验证没有 Activity、保留之前的消息、产生新工具回执、保存六个不同轮次及用量、系统登记了下一次触发。Codex 还检查六个远端轮次映射。

## 复现

这会消耗模型额度。准备两个新建的、仅供测试使用的 AVD，安装调试包与测试包，解锁后保持可联网。脚本检查序列号、AVD 名称和空白应用目录，结束时清除两个测试应用的数据。请勿使用已有项目的设备。

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5582 install -t app/build/outputs/apk/debug/AIDE-debug.apk
adb -s emulator-5582 install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5584 install -t --abi arm64-v8a app/build/outputs/apk/debug/AIDE-debug.apk
adb -s emulator-5584 install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
python tools/live-agent-e2e.py --workflow --engine Native --serial emulator-5582 --disposable-avd AideFlowNative --provider PROVIDER --model MODEL
python tools/live-agent-e2e.py --workflow --engine Codex --serial emulator-5584 --disposable-avd AideFlowCodex --provider PROVIDER --model MODEL
```

替换 AVD 名称、序列号、OpenCode 的 provider 名称和模型 ID。Codex 要求 ARM64 或支持 ARM64 转译的系统镜像，首次使用需要下载引擎。脚本从本机配置读取 HTTPS 地址与凭据，使用标准输入交给测试应用，禁止把密钥放入命令行、DSL 或日志。

## 后台专项检查

- `FlowApprovalTest` 在限制访问模式取消一笔审批，再从通知目标进入另一笔审批。确认前不写文件、旧确认不能影响新请求，点击「仅允许这次」后核对写入及审计。继续从后台设置跳转工作流。
- `TaskOverlayTest` 实际拖动、隐藏和点击浮窗，检查返回目标、手动任务和定时任务的通知、停止与清理。需要模拟器授权通知与悬浮窗。
- `BackgroundQueueTest` 使用本地 HTTPS 固定响应控制时序，第一条执行时将第二条排队并按 Home，核验同一前台服务接续、完成及两轮停止动作隔离。
- `FlowToolsTest` 检查写入、回滚、冲突、拒绝、路径范围以及发布工具链与运行工具链的边界。
- `FlowClockTest` 使用另一套空白数据，先传 `-e clockProbe arm` 注册即将到点的每日离线任务并退出。等待系统自行调度，不调用强制触发命令。观察到新的成功报告和下一次登记后再传 `-e clockProbe verify` 检查回执并清理。

## 实测结果

以下为一次完整通过的记录，单位为秒。生成时间从点击生成到预览可见。手动与定时列均为六轮执行总耗时，含工具与模型等待。两台模拟器架构、转译和负载不同，不能据此判断引擎在真机上的速度。

| 引擎 | 生成预览 | 手动 | 定时提前投递 | 每次运行的核验结果 |
|---|---:|---:|---:|---|
| Native · x86_64 | 7.35 | 14.75 | 13.18 | 1 次实际文件列表调用、1 次自动审批、6 轮用量 |
| Codex · ARM64 转译 | 21.57 | 114.80 | 85.68 | 同上，另有 6 个 Codex 轮次映射 |

一次 Codex 复测在第 5 轮超时，重新从生成开始后通过。服务端与模拟器的等待时间有波动。已改为在连续 130 秒没有有效输出时超时，保留停止入口，不自动重放工具。修改后再次单独运行 Codex 定时阶段耗时 82.02 秒，六轮全部通过。

另通过 458 项 JVM 测试。设备测试覆盖通知与浮窗、后台纯文本队列、审批、执行与撤销、工具策略、调度重建及对话回归。测试包与应用源码已通过 KMP 仓库的 Android 端编译。

### 无测试进程的自然触发

在 Android 17 x86_64 上另外登记了一条每日离线任务。首次版本在到点 6 分钟后仍未获系统投递，系统日志显示正在合并唤醒。将每日和工作日规则的调度宽限从 5 分钟调整到 45 秒，间隔任务保留 5 分钟。重新登记后确认应用进程已退出，设备本地时间 15:22 到点，20.087 秒后系统启动工作流。读取示例目录、回复及下一次登记均通过。这是一次模拟器观测，系统仍可能延后，不能承诺准点或长期常驻。

定时服务和前台服务各自受 Android 的 [系统调度约束](https://developer.android.com/reference/android/app/job/JobInfo.Builder)、[前台服务后台启动限制](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) 和 [执行时限](https://developer.android.com/develop/background-work/services/fgs/timeout) 约束。用户主动停止的任务不会在后台擅自恢复。本次未在小米实体机上测锁屏、厂商清理、Root、Shizuku 或真实安装。
