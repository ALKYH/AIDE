# 在手机上打开、构建和测试 GitHub 工程

以下步骤适用于当前 Android 源码版。请只运行可信项目，先在「设置 → 开发环境 → Termux」配好 JDK、Android SDK、共享存储访问和命令权限。首次执行可能需要联网下载 Gradle 和项目依赖。

1. 在「项目」模式点顶栏的项目名，选择「克隆 Git 仓库」，输入 HTTPS 地址或 `owner/repo`，按需指定分支。也可以从「设置 → 开发环境 → GitHub」开始。需要获取后续提交时，打开工作区的「Git → 远程」。拉取时保持工作区干净，AIDE 仅做快进合并。
2. 保存文件，切到「对话」的执行模式。发送 `/test` 运行 Gradle 单元测试。确认任务后，AIDE 把工作区快照交给 Termux，使用仓库的 Gradle Wrapper 运行测试。展开工具回执查看从 JUnit XML 提取的用例统计和失败信息。重启后仍可以发送 `/test-results` 读取上次结果。
3. 多模块仓库可先发送 `/gradle` 选择工程根目录和任务。输入 `/build` 发起构建，在对话中核对工具请求和完成回执。构建出错时，按日志中的路径和行号回到编辑器，保存修改后重新运行。发送 `/artifacts` 可选择、签名、导出或安装 APK。使用其他工具链的项目可以通过 `/scheme` 设计并保存自己的步骤。[工具链方案](toolchain-scheme.md)

## 既往验证记录

以下是对仓库、Gradle 和安装流程的历史验证数据。测试覆盖 Android Gradle 项目的 JVM 单元测试，未覆盖仪器化测试。当前版本的入口以上方步骤为准。

在 Android 17 模拟器上使用 AIDE 标准模式，Gradle 进程以 Termux 的应用身份运行。验证分支为 Google Tip Time 的 `test_solution`。[上游提交](https://github.com/google-developer-training/basic-android-kotlin-compose-training-tip-calculator/tree/b2150cad3a76567c9a925328efbd776657e754db)

| 操作 | 观察结果 |
| --- | --- |
| 从 GitHub 面板克隆、打开并拉取 | 当前分支为 `test_solution`，HEAD 为 `b2150cad3a`。41 个受 Git 跟踪的文件逐一比对，内容、可执行位均与上游一致。 |
| 构建并安装 | 原仓库的 Gradle 8.2、AGP 8.1.2 和 compileSdk 34 完成 `assembleDebug`。首次构建耗时 5 分 29 秒，依赖已缓存后一次干净工作区构建耗时 42 秒。通过系统安装器安装后打开 Tip Time，界面显示账单金额、百分比和计算结果。 |
| 点击真实编译错误 | 临时修改工作副本中的函数调用，Kotlin 编译器报告 `MainActivity.kt:86:15`。点击后编辑器显示 `Ln 86   Col 15`。 |
| 在对话运行失败用例 | 临时把断言期望值从 2 改为 3。对话报告 1 项失败，并显示 `TipCalculatorTests.calculateTip_20PercentNoRoundup` 的期望值和实际值。 |
| 恢复上游源码并从对话重跑 | 同一用例通过，失败 0 项、跳过 0 项。再次比对全部 41 个文件，工作区已恢复上游内容。 |
| 重启 AIDE 后读取上次结果 | 对话中的 `read_test_results` 返回同一用例名称和计数，Gradle 任务 ID 保持不变。 |
