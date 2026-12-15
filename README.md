<div align="center">

# AIDE

**Android 手机上的多工具链 IDE，带可选的编程助手。**

在同一个工作区里读代码、看 Git 差异、运行项目，把构建产物交给系统安装器。需要助手时，可以把正在编辑的几行代码连同文件名和行号带进对话。

[![下载 AIDE 2.1.1](https://img.shields.io/badge/下载_APK-2.1.1-267645?style=flat-square&logo=android&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v2.1.1/AIDE-v2.1.1-release.apk)
![Android 10+](https://img.shields.io/badge/Android-10%2B-365d46?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-Compose-6549a5?style=flat-square&logo=kotlin&logoColor=white)
![Miuix](https://img.shields.io/badge/UI-Miuix-35628a?style=flat-square)
[![Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-526077?style=flat-square)](LICENSE)

**2.1.1 更新包（versionCode 8）沿用正式签名，支持从首版 2.1.1、2.1.0 或 2.0.1 覆盖升级。** 从 2.0.0 迁移时，请先将项目、未提交的修改、所需配置和对话另存到应用目录以外，并核对备份。原签名版本无法直接覆盖安装。卸载旧版会删除应用数据及应用专属目录，设备密钥库中的签名密钥也可能丢失。仍依赖旧密钥的用户请暂时保留旧版。

[2.1.1 更新说明与校验文件](https://github.com/ALKYH/AIDE/releases/tag/v2.1.1) · [工具链方案示例](docs/toolchain-scheme.md) · [从 GitHub 到 APK](docs/github-gradle.md)

<a href="https://github.com/ALKYH/AIDE/raw/refs/heads/main/docs/media/aide-intro.mp4?download=1">
  <img src="docs/images/aide-intro.jpg" width="800" alt="下载 AIDE 产品介绍视频，从打开 GitHub 仓库到在手机上构建和安装 APK">
</a>

[下载产品介绍视频（MP4，20.6 MiB）](https://github.com/ALKYH/AIDE/raw/refs/heads/main/docs/media/aide-intro.mp4?download=1) · 64 秒 · 1080p · 60 fps

<sub>从 Git 差异、代码选区到助手对话和 APK 构建，片中部分功能仍在开发中。</sub>

</div>

## 从一个项目开始

1. 在 Android 10 或更高版本安装 AIDE。首次引导中选择工作区目录；运行和安装应用时，再按提示启用所需权限。
2. 点顶栏的项目名，新建项目、打开最近项目，或输入 GitHub 仓库地址。进入「工作区」，从文件树打开源码。切至 Git 面板即可查看工作区变更，点文件在编辑器中对照红绿 diff。
3. 打开「产出」，从左上角切换到「构建」，选择项目使用的工具链。Android 工程可运行 Gradle 任务、查看日志和 APK，再签名、导出或请求安装。Node.js、Rust 等项目则按方案中列出的命令运行并取回声明的产物。

要先看界面，在「产出」左上角选择「预览」，按文件名或路径搜索 HTML 或 Android 布局 XML。也可以在编辑器的「工作区操作」中点「预览当前文件」。预览工具栏可刷新内容、收起底栏或进入全屏。按返回键退出全屏，从「预览操作」可以回到工作区编辑。

在「工作区操作 → 分屏预览」或「产出 → 预览 → 预览操作 → 分屏编辑」中可以边写边看。拖动分隔条调整两边大小，暂停输入约 320 毫秒后刷新预览。分屏预览直接使用编辑缓冲区，保存仍按编辑器原有规则执行。XML 暂时不完整时保留上一帧并显示提示。

- HTML 离线加载项目内的样式、图片和脚本。修改 HTML 会重新载入页面，脚本状态会重置。
- XML 使用原生控件预览常见布局，可切换深浅色。支持 ConstraintLayout、include、样式继承、部分主题属性、values-night、图片、简单 shape 和 vector。自定义控件会尝试从同一源码集内的同名 Kotlin 或 Java 文件推断父类及引用的布局，也可用 `tools:layout` 提供布局。未识别的控件保留占位或子视图。预览不会执行项目代码，自绘控件、动态主题与运行时逻辑请构建后验证。

编辑器、Git 面板和构建页都可以手动使用。第一次在手机上编译 Android 工程时，按开发环境引导配置 Termux、JDK 和 Android SDK，预留下载 Gradle Wrapper 与项目依赖的时间。[手机构建指南](docs/github-gradle.md)

## 2.0 的两个新入口

<table>
<tr>
<td width="50%" align="center"><img src="docs/images/chat-actions-v2.png" width="270" alt="AIDE 2.0 对话中的上下文与操作菜单，列出当前文件、项目测试和 Kotlin 构建"></td>
<td width="50%" align="center"><img src="docs/images/toolchain-v2.png" width="270" alt="AIDE 2.0 发布页中的 Rust 和 Cargo 工具链，依次展示测试和构建命令"></td>
</tr>
<tr><td align="center"><b>对话 → ＋</b><br>选择要引用的源码，或运行项目操作</td><td align="center"><b>产出 → 构建 → 工具链</b><br>选择方案，检查实际执行的命令</td></tr>
</table>

### 把编辑器里的问题带进对话

选中代码后点「问助手」，在工作区半屏浮窗直接提问。文件和行号显示为可移除的附件。打开完整对话时，草稿、附件和执行状态会一同保留。输入 `/` 可以搜索同一组操作。

| 场景 | 在 AIDE 中怎么做 |
| --- | --- |
| 创建并运行 Kotlin 示例 | 输入「创建并运行一个 Kotlin 应用」。工具链就绪后，按回执跟踪创建工程、构建、查找 APK、签名和请求安装。 |
| 查看助手改了什么 | 点消息下方的「已修改」查看本轮文件差异。撤销依据 AIDE 的项目私有快照，项目自己的 Git 提交历史单独管理。 |
| 跟踪长任务 | 工具卡显示命令和日志，输出达到上限后在卡片内滚动，完成后收起为摘要。Codex 运行中可以补充要求或停止当前轮次。 |
| 审查和续接工作 | 在支持的 Codex 会话中，可以审查工作区或指定提交、从某轮对话分支、压缩上下文。在历史面板返回最近对话。 |

**普通话语音输入。** 在对话、工作区助手、Codex 追问或手机操作的任务框点麦克风，按提示授权。停顿或点「说完了」结束听写，点「取消」可放弃。识别结果会插入光标位置或替换选中文字，请核对后手动发送或启动任务。AIDE 优先尝试设备端识别。改用系统语音服务前会提示确认，该服务可能联网处理语音。AIDE 不保存音频，也不把音频发给对话模型。识别能力取决于手机的语音服务和中文语音包。

**Skydive 手机操作（实验功能）。** 对话执行模式点「添加上下文与操作 → 操作手机应用」，也可输入 `/device` 和任务。支持 AIDE Native 的 Chat Completions 和 Codex Rust 的 Responses 接口。可以先点「测试 API」，或打开「只观察」。授权 Shizuku、悬浮窗和本次屏幕共享后，默认跟随前台应用自动执行，切换应用和普通动作均不再逐步询问。也能指定一个窗口。任务可以留空，随后点悬浮窗上的「打字」输入指令。语音可选，听写结束即发出任务。可随时停止。仅限无敏感信息的测试环境。[准备与验证](docs/skydive-device.md)

**Skydive 调试插件。** 在「设置 → 助手权限」连接项目沙箱或主动接入的 Android Debug 应用。可先在本机预览，再用 Codex 执行模式输入 /skydive 和任务。每个输入动作都需确认，应用只获取所选窗口的画面。[接入与验证](docs/skydive-android.md)

**选择助手。** 本地助手可运行内置工作流。在「设置 → 模型服务」配置远程服务后，可选择内置的 **AIDE Native**（Chat Completions），或 **Codex Rust**（Responses）。模型密钥、推理能力与服务地址在应用内配置。[对话入口验收记录](docs/codex-chat-acceptance.md)

**按需安装 Codex。** 当前发行的 Rust 引擎支持 ARM64。选择它或首次使用已保存的 Codex 配置时，AIDE 优先从 GitHub 下载，失败后尝试镜像。下载约 87.5 MiB，安装后约占 214.2 MiB。应用按内置清单校验文件，再在独立服务进程中加载，后续对话复用本地副本。[引擎发行包](https://github.com/ALKYH/AIDE/releases/tag/codex-engine-ae78265f-r1) · [兼容清单](app/src/main/assets/codex-engines.json)

### 为项目定义构建方式

| 内置入口 | 执行方式 |
| --- | --- |
| Android | Gradle 构建配置、任务、诊断、APK 签名与安装。 |
| Python 脚本 | 在应用内 MicroPython 沙箱运行项目脚本。设置中可管理虚拟文件、环境变量、内存与超时。 |
| Node.js | 在已安装 Node.js、npm 和 unzip 的 Termux 中依次运行 `npm ci`、`npm run build`。 |
| Rust / Cargo | 在已安装 Rust、Cargo 和 unzip 的 Termux 中依次运行 `cargo test`、`cargo build --release`。 |

每个项目保存自己的工具链选择，编辑器的构建按钮也使用该方案。自定义方案用 Scheme v1 声明引擎、命令参数和产物相对路径，可导入、导出并随仓库分享。在「AI 生成方案」中描述需求，例如「测试这个 Go 项目，把命令行程序编译为 cli」，即可预览并编辑草案。保存后点「运行方案」开始执行。[格式、示例与运行条件](docs/toolchain-scheme.md) · [JSON Schema](app/src/main/assets/toolchains/v1.schema.json)

## 工作区里的其他工具

- **版本管理**。查看提交图、跟踪状态和重命名；点击提交查看详情，从菜单管理分支、远程与 stash。
- **终端与设备**。点顶栏 Bash 图标打开可拖动的半透明 Termux 浮窗。标准安装走 Android 系统确认；授权 Shizuku 或 Root 后可使用快速安装及项目日志等设备能力。[设备支持说明](docs/device-capabilities.md)
- **APK 工程**。从 APK 文件或已安装应用导入项目，编辑资源与 Smali，再回编译、签名、安装和运行。JADX、Apktool 等下载组件在设置中维护。
- **个性化**。界面采用 Miuix 组件，提供液态玻璃、MD3 和经典 MD 风格，以及动态取色、强调色、触感与图标说明等开关。[界面性能实测](docs/ui-performance-audit.md)

## 从源码构建

默认构建生成按需下载 Codex 的轻量 APK。项目使用 Gradle Wrapper 9.7.1、AGP 9.5.3、Android SDK 37.2 和 Build Tools 37.0.0，已在 JDK 25 下验证。设置 `ANDROID_HOME`，或在本地 `local.properties` 中指定 `sdk.dir`。

```sh
git clone https://github.com/ALKYH/AIDE.git
cd AIDE
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/AIDE-debug.apk
```

Windows 使用 `.\gradlew.bat`。手机上的项目构建与这里编译 AIDE 本身使用各自的环境。

<details>
<summary>构建内置 Codex 的离线分发包</summary>

准备 NDK 28.2.13676358、Rust 1.99.1、Python 3.11 或以上版本，以及 CMake、Git、Perl 和 Make。Windows 还需 Visual C++ 构建工具，并将 `AIDE_MSYS2` 指向已安装 Make 和 Perl 的 MSYS2 根目录。

```sh
rustup target add --toolchain 1.99.1 aarch64-linux-android
./gradlew :app:assembleDebug -PwithCodex=true -PcodexAbis=arm64-v8a
```

Rust 构建脚本使用锁定的上游版本。已有 Codex 仓库可通过 `-PcodexSource=/path/to/codex` 复用。维护者可用 `native/package_codex.py` 生成分架构 ZIP 和 APK 信任的清单。[原生引擎源码与构建脚本](native)

</details>

## 贡献与许可

界面改动遵循项目的 Miuix [开发约定](AGENTS.md)。反馈问题时请附 Android 版本、项目类型和复现步骤，并从日志中移除密钥与私有仓库凭据。

AIDE 原创代码采用 **Apache License 2.0**，附带署名和第三方组件说明。[LICENSE](LICENSE) · [NOTICE](NOTICE)
