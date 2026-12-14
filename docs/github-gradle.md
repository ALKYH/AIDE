# 在手机上打开、构建和测试 GitHub 工程

1. 在 **设置 → 开发环境 → GitHub** 填写仓库地址。需要指定分支时填写分支名，点 **克隆并打开 Gradle 工程**。AIDE 新建独立工作区，保留 Git 历史、源码、资源、构建脚本和 Wrapper。后续可在 GitHub 面板拉取更新，也可以打开工作区目录，选择 **Git → 远程**，点远程仓库旁的拉取按钮。更新要求工作区干净，使用快进合并。
2. 在 **产出 → 构建** 选择 **Debug** 或 **Release**；选择 **自定义** 可填写 `:app:assembleDebug` 等模块任务。设置按钮还可以切换工程目录和配置测试任务。AIDE 将当前工作区的快照交给 Termux，在其私有目录运行上游 Wrapper，完成后列出 Gradle 生成的 APK。产物卡显示应用 ID、版本和签名状态。Gradle 生成的未签名 Release APK 可点 **签名 APK** 使用本机 AIDE 密钥，原件会保留。签名验证通过后可选择 **安装 APK**，或点 **导出 APK** 将文件保存到指定位置。
3. 编译失败时，构建页会将可解析的 Kotlin、Java 等源码位置列为按钮。点错误即可打开对应文件、滚动到报错行并定位光标。
4. 在 **对话** 输入「运行项目测试并读取结果」或选择 **技能 → 项目测试**。确认后，AIDE 执行构建页配置的测试任务，默认是 `testDebugUnitTest`。完成后，对话显示从 Gradle 的 JUnit XML 读取的用例数、通过数、失败数、跳过数和失败原因。输入「读取上次测试结果」可在重启后查看已保存的结果。

手机需要可用的 Termux 工具链、共享存储访问权限及 AIDE 的 Termux 命令权限。首次执行可能需要联网下载仓库指定的 Gradle、Android SDK 和依赖。当前验证覆盖 Android Gradle 项目的 JVM 单元测试，设备端 instrumentation 测试未验证。

## 端到端验证

在 Android 17 模拟器上使用 AIDE 标准模式，Gradle 进程以 Termux 的应用身份运行。验证分支为 Google Tip Time 的 `test_solution`。[上游提交](https://github.com/google-developer-training/basic-android-kotlin-compose-training-tip-calculator/tree/b2150cad3a76567c9a925328efbd776657e754db)

| 操作 | 观察结果 |
| --- | --- |
| 从 GitHub 面板克隆、打开并拉取 | 当前分支为 `test_solution`，HEAD 为 `b2150cad3a`。41 个受 Git 跟踪的文件逐一比对，内容、可执行位均与上游一致。 |
| 在构建页构建并安装 | 原仓库的 Gradle 8.2、AGP 8.1.2 和 compileSdk 34 完成 `assembleDebug`。首次构建耗时 5 分 29 秒，依赖已缓存后一次干净工作区构建耗时 42 秒。通过系统安装器安装后打开 Tip Time，界面显示账单金额、百分比和计算结果。 |
| 点击真实编译错误 | 临时修改工作副本中的函数调用，Kotlin 编译器报告 `MainActivity.kt:86:15`。点击后编辑器显示 `Ln 86   Col 15`。 |
| 在对话运行失败用例 | 临时把断言期望值从 2 改为 3。对话报告 1 项失败，并显示 `TipCalculatorTests.calculateTip_20PercentNoRoundup` 的期望值和实际值。 |
| 恢复上游源码并从对话重跑 | 同一用例通过，失败 0 项、跳过 0 项。再次比对全部 41 个文件，工作区已恢复上游内容。 |
| 重启 AIDE 后读取上次结果 | 对话中的 `read_test_results` 返回同一用例名称和计数，Gradle 任务 ID 保持不变。 |
