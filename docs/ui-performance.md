# Android 界面性能测试

在专用的 Android 12 及以上模拟器上运行。测试使用本地合成的对话，要求默认项目处于选中状态且对话为空。它会临时跳过首次引导，写入 48 轮消息，并在测试结束时清掉这些消息。请使用独立的空白模拟器，避免影响日常数据。

## 构建与采样

在仓库根目录运行以下 PowerShell 命令。将 $serial 设为测试模拟器的序列号。Gradle 初始化脚本仅对本次构建生效，使用发布版的渲染配置和调试签名。测试不会调用远程模型。

~~~powershell
$serial = 'emulator-5582'
.\gradlew.bat -I tools/ui-performance.gradle :app:assembleBenchmark :app:assembleBenchmarkAndroidTest
adb -s $serial install -r app/build/outputs/apk/benchmark/AIDE-benchmark.apk
adb -s $serial install -r app/build/outputs/apk/androidTest/benchmark/app-benchmark-androidTest.apk
adb -s $serial shell cmd package compile -m speed -f com.alky.aide
adb -s $serial shell cmd package compile -m speed -f com.alky.aide.test
adb -s $serial shell am instrument -w -e frameProbe yes -e passes 2 -e class com.alky.aide.UiFrameBenchmark com.alky.aide.test/androidx.test.runner.AndroidJUnitRunner | Set-Content -Encoding utf8 frames.log
python tools/ui-frame-report.py frames.log
~~~

先确认日志末尾测试通过。预热一轮后，在相同分辨率、刷新率、GPU 后端和主机负载下重复采集。比较两个版本时交替测试顺序，保留每轮原始日志。汇总脚本可接收同一版本的多份日志。额外的 `-e capture yes` 仅供单独核对界面，计时时避免截图。

## 读数

- `app` 通过 Activity 分发触摸事件，在实际首页往返滚动、切换四个页面、拖动底栏。每次点击记录松手前 1 帧到松手后 250 毫秒内的最大主线程工作时长，取多次点击的中位数。
- `effects` 在固定行高的列表中分别移除动态模糊、边缘过渡、玻璃底栏和输入框背景采样，再关闭全部效果。各组使用相同视口和手势。这个对照用于定位渲染成本。
- `tools` 在对话中插入三条并行工具记录，触发展开、结果闪光和折叠。可用 `-e scenes app` 等参数单独选取场景。
- 超长对话加测使用 `-e turns 1500 -e scenes app,append,index`，重复操作与 `app` 相同，另以 180 毫秒间隔追加 18 条记录。`app`end 窗口包括两次追加之间的静止时间，不能把这些间隔算成卡顿。`INDEX` 行按微秒依次记录轮数、首次解析耗时和 24 次独立追加的解析耗时。它在计帧结束后执行。
- 首次键盘用空白、无快照的模拟器冷启动验证。带物理键盘的模拟器先开启系统的“显示虚拟键盘”，在 AOSP 模拟器上运行 `python tools/ui-wait-ime.py $serial` 确认输入法进程已收到配置。该脚本只读，不会预先打开键盘。随后在没有唤起过键盘的情况下单独运行 `AgentInteractionUiTest#sendingDismissesImeAndSlidesDockBack`。再运行 `ChatMotionUiTest#manuallyDismissedImeStaysHiddenWithDraftFocused` 确认主动收起后不会重弹。不要用第二次打开代替冷启动。
- P50、P95 和 P99 取自窗口的 FrameMetrics.TOTAL_DURATION。miss% 按每帧各自的 DEADLINE 统计。系统排队深度会变化，因此不能用总时长的倒数估算 FPS。
- UI95 为输入、动画、测量布局和绘制耗时之和的第 95 百分位。cmd95 和 GPU95 分别为渲染命令提交和 GPU 耗时的第 95 百分位。它们可能并行发生。lost 是未能收集到的回调数。
- `gap>25ms` 统计同一轮场景内相邻帧的预期垂直同步起点间隔超过 25 毫秒的次数和总间隔数。这个阈值适合 60 Hz 下的辅助对比，可能包含静止时段，不能直接当作丢帧数。比较连续性时应同时检查系统超时率和主线程峰值。

## 单独排查缓冲区等待

先安装并预热上面的 benchmark 包。在同一台空白模拟器上运行以下命令，末尾的数字为轮数。使用新的文件名前缀可保留之前的样本。

~~~powershell
python tools/ui-buffer-probe.py $serial samples/old 2
python tools/ui-frame-report.py samples/old.log
~~~

脚本仅重置测试应用的 gfxinfo 计数器，在独立诊断轮次中采集首页相同的手势。每 1.25 秒读取该应用的 framestats 环形缓冲区，保存测试日志和同名 CSV。汇总脚本按预期垂直同步时间对齐两者。采样本身会产生开销，诊断轮次与正式轮次分开统计。

- matched 表示匹配帧数与测试帧数，少量未匹配帧可能源自环形缓冲区覆盖或窗口关闭。
- late95 表示输入处理开始前的延迟。rtWait95 为 SyncStart 减去 SyncQueued，反映绘制同步请求在渲染线程开始处理前的等待。
- swap95 取自 FrameMetrics 的 SWAP_BUFFERS_DURATION。deq95 和 q95 分别为申请可用缓冲区与提交缓冲区的 P95。deq>8ms 统计前者超过 8 毫秒的帧占比。时间均以毫秒计。
- 在模拟器上，GPU_DURATION、缓冲区等待及渲染线程工作可能重叠。分别分析它们与相邻帧的关系，切勿把分位数相加或等同于 GPU 硬件忙碌时间。
- 每版安装后先以相同操作预热。用旧版、新版、新版、旧版或相反的顺序交叉测试。避免与编译、截屏及其他模拟器同时运行。
