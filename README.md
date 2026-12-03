<div align="center">

# AIDE

在 Android 手机上编辑 Kotlin、管理 Git 仓库，用 Gradle 构建并安装自己的应用。

![Android API 29+](https://img.shields.io/badge/Android-API%2029%2B-226949?style=flat-square&logo=android&logoColor=white)
![Kotlin Compose Plugin 2.3.21](https://img.shields.io/badge/Kotlin%20Compose-2.3.21-6945AF?style=flat-square&logo=kotlin&logoColor=white)
![Miuix 0.9.4](https://img.shields.io/badge/Miuix-0.9.4-275987?style=flat-square)
[![Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-465362?style=flat-square)](LICENSE)

[下载正式版 APK](https://github.com/ALKYH/AIDE/releases/latest) · [手机上手](#手机上手) · [从源码构建](#从源码构建) · [GitHub 工程实操](docs/github-gradle.md) · [设备增强](docs/device-capabilities.md)

</div>

## 工作区一览

<table>
<tr>
<td align="center" width="50%"><img src="docs/images/workspace.png" width="275" alt="窄屏工作区，顶部是文件夹、当前项目和终端，底部是编辑工具与导航"></td>
<td align="center" width="50%"><img src="docs/images/history.png" width="275" alt="对话页从顶栏展开的半屏历史列表，勾号标出当前会话"></td>
</tr>
<tr><td align="center">工作区 · 项目名居中，终端随手可开</td><td align="center">对话历史 · 按项目切换会话</td></tr>
</table>

| 想做的事 | 从哪里开始 |
| --- | --- |
| 改一行 Kotlin，再看改动 | 在工作区顶栏打开目录，选文件编辑。切到 Git 查看变更，点文件即可在编辑器里阅读红绿 diff。 |
| 在手机上维护仓库 | Git 面板提供提交图、工作区变更、分支、远程与 stash。点提交看详情，长按或打开条目菜单执行操作。 |
| 从源码得到可安装的 APK | 在发布页选 Debug、Release 或自定义 Gradle 任务。构建结束后查看应用 ID 和签名状态，选择签名、安装或导出。 |
| 追查构建失败 | 在发布页查看 Gradle 输出，点可识别的报错位置跳到源码。顶栏的 Bash 按钮可展开 Termux 浮窗。 |
| 修改自己的 APK | 从项目入口导入文件或已安装应用，在工作区编辑资源与 Smali，再回编译、签名和安装。 |
| 让助手执行开发步骤 | 从工作区浮窗带入当前上下文，或进入对话页。工具调用会显示执行结果，每轮的撤销使用独立快照，项目 Git 历史可单独维护。 |

## 手机上手

1. 在 Android 10（API 29）或更高版本的设备上安装 AIDE。下节给出了构建和安装调试包的命令。
2. 按首次启动引导选择工作区并配置 Termux。编译 Kotlin 工程时，允许 AIDE 向 Termux 发送命令，按提示安装 JDK、Android SDK 并接受 SDK 许可。首次构建需要联网获取项目使用的 Wrapper 与依赖。
3. 点顶栏项目名新建项目，或在 GitHub 入口粘贴仓库地址。打开后从左侧文件夹选择源码，编辑、保存，在发布页选择构建任务。标准模式会拉起 Android 安装确认页。
4. 也可以打开对话，输入 **「创建并运行一个 Kotlin 应用」**。在工具链就绪后，AIDE 可以连贯完成项目创建、Gradle 构建、查找 APK、签名和请求安装。模型服务可在设置中配置，本地助手也能执行内置工作流。

**设备权限按场景选择。** 编辑、Git 和标准安装流程可在普通设备上使用。授权 Shizuku 或 Root 后，可启用快速安装、启动应用以及读取项目运行日志。工作区路径、工具下载与清理、模型配置都在设置中管理。[设备能力与回退行为](docs/device-capabilities.md)

## 助手的 Python 环境

在「设置 → 开发环境 → Python 沙箱」运行自检，然后在本地助手中输入 `/python print(sum(range(10)))`。配置模型后，助手可以在执行模式调用 `run_python` 计算、整理 JSON、处理二进制数据，或使用 `ulab.numpy` 做数值分析。

每次调用都在 Android System WebView 提供的隔离进程中启动 MicroPython。当前目录为 `/work`。启用文件保留后，可以把可复用的纯 Python 模块写入 `/work/lib`，在后续调用中直接导入。`/tmp` 和解释器变量会随运行结束释放。项目环境变量可用 `os.getenv("MODE")` 读取。

设置中可以导入或导出指定文件、调整 Python 堆和超时、查看占用，以及清理当前或全部项目的数据。虚拟文件和环境变量统一存放在应用私有目录，所有项目的已保存数据合计上限为 4 MiB。脚本访问的路径均属于虚拟文件系统。需要 CPython 原生扩展、pip 或完整 Gradle 工具链的工作流仍通过独立的 Termux 入口运行。

## 从源码构建

使用仓库自带的 Gradle Wrapper。此版本配置了 Gradle 9.7.1、Android Gradle Plugin 9.5.3、编译平台 API 37.2 和目标 API 37。本地验证环境使用 JDK 25 与 Android SDK Build Tools 37.0.0。用 Android Studio 打开仓库根目录，或设置好 `JAVA_HOME`、`ANDROID_HOME` 后运行以下命令。

```sh
git clone https://github.com/ALKYH/AIDE.git
cd AIDE
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/AIDE-debug.apk
```

Windows PowerShell 使用 `.\gradlew.bat` 代替 `./gradlew`。安装 SDK 后也可在本地 `local.properties` 指定 `sdk.dir`。Gradle 会从 `:preview` 的源码生成用于打包作品的运行时，再将其装入 AIDE。

## 界面与手势

顶栏项目入口在工作区、对话、发布和设置之间保持居中。窄屏下，构建快捷操作收进菜单。液态玻璃模式的底栏支持轻点或横向拖动，透镜会跟随手指拉伸，让经过边缘的文字和图标发生折射，抬手后吸附到对应页面。设置中的「个性化」可切换材质、配色、标签与触感。

<p align="center"><img src="docs/images/dock-drag.png" width="560" alt="底栏拖拽连续三帧，透镜从工作区滑过发布与对话，最后停在设置"></p>

## 源码导航

| 目录 | 内容 |
| --- | --- |
| [app](app) | AIDE 主应用、系统入口、资源和单元测试。 |
| [workspace](app/src/main/java/com/alky/aide/workspace) · [git](app/src/main/java/com/alky/aide/git) | 文件树、编辑器、项目选择与仓库操作。 |
| [pipeline](app/src/main/java/com/alky/aide/pipeline) · [device](app/src/main/java/com/alky/aide/device) · [apk](app/src/main/java/com/alky/aide/apk) | 项目构建与产物、Termux 与设备服务、APK 工程。 |
| [chat](app/src/main/java/com/alky/aide/chat) · [design](app/src/main/java/com/alky/aide/design) · [settings](app/src/main/java/com/alky/aide/settings) | 对话与助手、共享组件和动效、首次引导与设置。 |
| [preview](preview) · [assets](app/src/main/assets) | 可从源码构建的预览应用、项目模板、设备端脚本与工具清单。 |
| [docs](docs) | 手机工作流、验证记录与界面实拍。 |

## 参与开发与许可

修改界面前可先阅读 [界面开发约定](AGENTS.md)。提交修复时，请附最短复现步骤、Android 版本和相关构建任务。日志与截图中请移除账号、令牌、仓库凭据及本机路径。

AIDE 原创代码使用 **Apache License 2.0**。第三方依赖和工具遵循各自的许可证。[许可证全文](LICENSE) · [署名与第三方说明](NOTICE)
