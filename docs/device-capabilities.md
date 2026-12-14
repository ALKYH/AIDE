# AIDE 设备增强能力

在「设置 → 开发环境 → 设备增强」选择运行方式。初次安装使用「标准」。选择增强模式后，快速安装、安装后启动、项目运行日志可以分别开关。

| 开发环节 | 普通模式 | 授权后增加的能力 |
| --- | --- | --- |
| 编辑、Git、对话、构建 | 编辑器、仓库和模型照常工作。Gradle 使用原有 Termux 工具链。 | 这些环节继续使用原来的权限。 |
| 签名和分发 | Android Keystore 签名；系统安装器展示确认页。 | AIDE 将所选项目的签名 APK 作为输入流交给当前 Android 用户的包管理器安装。适用于对话的 Kotlin 运行指令及构建页的安装按钮。 |
| 启动 | 在系统安装结果页点「打开」。 | 快速安装成功后，AIDE 在前台时可自动打开应用的 Launcher Activity。无启动入口时会报告安装成功。 |
| 调试 | 构建页可看 Gradle 构建日志。 | 在「产出 → 构建 → 签名与分发」点「查看项目运行日志」。AIDE 核对构建产物与已安装应用的包名和签名，用该应用的独立 UID 筛选 main、crash 缓冲区，显示最近最多 120 行。 |

## 授权和失效

- **Shizuku**　先在管理器启动服务，再在 AIDE 点「请求授权」。设置里显示服务实际使用的 ADB 身份（UID 2000）或 Root 身份（UID 0）。ADB 启动的服务在设备重启后需要重新启动。[官方启动说明](https://shizuku.rikka.app/guide/setup/)
- **Root**　可以使用设备已有的 su 管理器，也可以复用已授权、实际以 UID 0 运行的 Shizuku 或 Sui。点「检测 Root 授权」会显示检测结果。设备上的 su 文件存在，并不代表普通应用已获授权。[Shizuku 与 Sui 开发指南](https://github.com/RikkaApps/Shizuku-API)
- **回退**　服务缺失、断开、被拒绝或系统拒绝快速安装时，AIDE 回到系统安装器并给出原因。日志读取失败只影响本次查看。切回「标准」后，安装恢复系统流程；可随时在对应管理器里撤销授权。

## 实现依据

Android 的包管理命令支持指定安装用户和 APK 字节数。AIDE 通过只读文件描述符或标准输入传递应用私有目录内的产物，保留系统的签名、版本和设备策略检查。[Android 包管理命令](https://developer.android.com/tools/adb#pm)

Shizuku 推荐使用 UserService 承载需要 shell 或 root 身份的代码。AIDE 的接口提供安装、项目日志和身份检测；模型工具及项目 Gradle 脚本继续在原有边界内运行。[Shizuku UserService](https://github.com/RikkaApps/Shizuku-API#userservice)

Logcat 支持按缓冲区和 UID 过滤。日志只在本地弹窗展示，可手动刷新。读取前核对已安装应用的签名，拒绝共享 UID，以免混入其他应用的日志。[Android Logcat](https://developer.android.com/tools/logcat)

## 模拟器验证

在装有 Termux 的 Android 17 模拟器上，从对话发送「创建并运行一个 Kotlin 应用」，验证了以下行为。

- 标准模式下，Gradle 在手机端完成 release 构建。AIDE 自动选取产物并签名，拉起系统安装器。点「更新」「打开」后，计数器可以正常加一。
- Shizuku 以 ADB 身份（UID 2000）运行时，同一句指令完成构建、签名、安装并打开应用。构建页能读到该项目实际产生的运行日志。
- Root 模式通过以 UID 0 启动的 Shizuku 验证了安装、自动启动和项目日志。关闭自动启动后，安装完成时 AIDE 保持在前台。
- 停止 Shizuku 服务后，设置显示「未连接」，再次安装会打开系统安装器。本次设备未配置 Magisk，独立 su 管理器的授权成功路径尚未实测。
