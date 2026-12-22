<div align="center">

# AIDE

**在 Android 和 iPhone 上写代码、查看差异，与编程助手一起完成项目。**

Android 可在手机上构建和安装应用。iOS 预览版支持本机编辑、直连模型和远程开发，Git、构建任务与交互式终端由你自己的开发主机提供。

[![下载 Android APK](https://img.shields.io/badge/Android_APK-2.3.0-267645?style=flat-square&logo=android&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v2.3.0/AIDE-v2.3.0-release.apk)
[![下载 iOS IPA · 需要重签](https://img.shields.io/badge/iOS_IPA-2.3.0_需重签-343941?style=flat-square&logo=apple&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v2.3.0/AIDE-v2.3.0-ios-arm64-resign.ipa)
![KMP](https://img.shields.io/badge/Kotlin-Multiplatform-6549a5?style=flat-square&logo=kotlin&logoColor=white)
![Miuix](https://img.shields.io/badge/UI-Miuix-35628a?style=flat-square)
[![Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-526077?style=flat-square)](LICENSE)

[下载与校验](https://github.com/ALKYH/AIDE/releases/tag/v2.3.0) · [iOS 安装和源码编译](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/iosApp/README.md) · [远程开发主机](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/remote/README.md) · [工具链方案](docs/toolchain-scheme.md) · [从 GitHub 到 APK](docs/github-gradle.md)

</div>

## 选择安装包

| 平台 | 安装方式 | 在哪里运行项目 |
| --- | --- | --- |
| Android 10+ | 下载 Release 中的 `AIDE-v2.3.0-release.apk`，确认签名后安装 | 手机本地工具链或 Termux |
| iPhone · iOS 16+ | 下载 ARM64 预览版 `AIDE-v2.3.0-ios-arm64-resign.ipa`，用自己的 Apple 开发签名和匹配的描述文件重签后安装 | 连接个人开发主机执行任务 |
| Apple Silicon Mac | 下载 [最近成功的模拟器构建](https://github.com/ALKYH/AIDE/actions/workflows/ios.yml?query=branch%3Aport%2Fios-kmp+is%3Asuccess) 的 `AIDE-iOS-Simulator`，解压后把 AIDE.app 拖入模拟器 | 可直连本机运行的开发服务 |

> [!WARNING]
> **Android 覆盖安装前请检查证书。** 当前 Release 中的 APK 均使用 v1.2.0 和 v2.0.0 的证书。此前下载的 v2.0.1 至 v2.2.0 若使用 `8e9f6a17…cbc36abd` 证书，无法直接覆盖安装。请先导出项目、配置、对话和重要文件并验证备份。卸载会清除应用数据，设备密钥库中的密钥可能无法恢复。仍依赖旧密钥时请保留原安装。

<details>
<summary>核对 Android 签名和安装包完整性</summary>

在 Android SDK Build Tools 中运行 `apksigner verify --print-certs AIDE-v2.3.0-release.apk`。当前发布证书的 SHA-256 为 `f1a61ee8bab571e1e9d4c60dd77e181d21fd9f2a00d42ae52a9aaaed941cba0f`。各版本文件的 SHA-256 见对应 Release 的校验文件或说明。iOS 包请在重签前校验。

</details>

## iOS 2.3.0 开发预览

对话新增折叠输入框、状态流光、可展开的工具回执和文件差异。可在对话偏好中开启本地通知。切到后台时向系统申请额外执行时间，系统仍可能暂停长任务。

<p align="center">
  <img src="docs/images/ios-220-editor.png" width="30%" alt="iOS 本机 Kotlin 编辑器">
  <img src="docs/images/ios-220-chat.png" width="30%" alt="iOS 对话与模型配置入口">
  <img src="docs/images/ios-220-permissions.png" width="30%" alt="iOS 文件工具权限和草稿设置">
</p>

- **先在本机写代码。** 首次打开会创建 `Main.kt`。在「文件」中交换文本，用编辑器查找、替换和保存，选中代码后可直接在工作区助手里提问。iOS 26 上的底栏与终端采用原生 Liquid Glass，早期系统使用磨砂材质。
- **直接与模型对话。** 点「配置模型服务」，填写兼容 Chat Completions 的地址，获取模型列表或手填模型 ID。测试连接并保存后即可发问。支持流式回复、补充、停止、历史分支和按轮撤销。文件读写、Git 和任务调用需要逐次批准。
- **连接已有仓库。** 在「设置 → 开发环境」连接自己的主机，查看提交图、暂存和提交、切换分支、拉取与推送。在「产出」运行主机配置的任务。独立授权后，顶栏终端可交互操作远程 Bash。构建产物保留在主机上。

iOS 端源码位于 [port/ios-kmp](https://github.com/ALKYH/AIDE/tree/port/ios-kmp)。[共享层和模拟器测试](https://github.com/ALKYH/AIDE/actions/workflows/ios.yml?query=branch%3Aport%2Fios-kmp) · [真机 IPA 构建](https://github.com/ALKYH/AIDE/actions/workflows/ipa.yml?query=branch%3Aios-v2.3.0)

## Android 2.3.0

<div align="center">

<a href="https://github.com/ALKYH/AIDE/raw/refs/heads/main/docs/media/aide-intro.mp4?download=1">
  <img src="docs/images/aide-intro.jpg" width="800" alt="下载 AIDE 产品介绍视频，从打开 GitHub 仓库到在手机上构建和安装 APK">
</a>

[下载产品介绍视频（MP4，20.6 MiB）](https://github.com/ALKYH/AIDE/raw/refs/heads/main/docs/media/aide-intro.mp4?download=1) · 64 秒 · 1080p · 60 fps

<sub>从 Git 差异、代码选区到助手对话和 APK 构建，片中部分功能仍在开发中。</sub>

</div>

### 2.3.0 新功能

- **长任务与后台提醒**　在线助手执行期间可从通知栏返回对话或停止本轮。任务结束、需要确认或构建完成时，后台通知只显示状态。可在「设置 → 对话偏好」管理提醒。
- **发送队列**　长按发送键并拖到插入位置，松手排队。点按编辑，长按重排，左滑删除。离开插入区域松手可取消。
- **流式对话**　追加正文前先测量 Markdown 表格，减少重排跳动。输入框随滚动折叠，流光提示本轮状态，发送键外环显示上下文用量。工具卡支持原地展开，文件统计可查看增删行。
- **长回复**　在线模型的持续有效输出可刷新等待时间。服务端截断时保留已收到的文字，不执行残缺的工具调用。

### 2.2.2 功能

- **独立启动 Skydive**　从桌面打开，授权后直接在悬浮窗输入任务，无需打开项目。可在本地打开应用或点击名称唯一的按钮。[使用与授权说明](docs/skydive-device.md)
- **长任务与实时交互**　执行过程中保留目标和进度，结束前重新读取画面核对结果。证据不足时暂停并说明原因。可选用实时模型连接和本地语音打断。
- **对话阅读体验**　工具卡原地展开，在卡内滚动查看输出。消息、输入框和 Markdown 使用统一的间距与圆角，代码块、引用和表格适配明暗主题。

### Android 基础功能

- **工具详情与终端**　点右上角终端图标查看当前工具、运行时间、参数摘要和日志。切换到「终端命令」可在项目目录里运行手动命令。在「管理环境」下载或导入[内置 Termux Bash](docs/termux-bash.md)。支持 ARM64 和 x86_64。完整包管理、JDK、Gradle 和独立工具链继续使用外部 Termux。
- **工具安全审查**　在「设置 → 工具安全审查」选择敏感操作审批、逐次审批或只读模式。可为单个工具设置禁止或每次询问，并限制敏感文件、路径和命令片段。可选「仅允许这次」或「本对话内始终允许」。对话授权仅适用于同一工具，可在此页撤销，切换项目、对话或模型后失效。敏感文件与逐次审批规则仍需单独确认，关闭弹窗视为拒绝。审查记录只保留时间、工具和决定。命令片段匹配不能隔离脚本，执行前仍要核对命令及权限。
- **对话**　工具输出在卡片内自动跟随，点按可展开至视口高度的三分之二。在线助手可提出选择题，点选、编辑或跳过均可。多步骤任务支持按轮保存和展开清单。支持工具调用的模型可以使用 `/clarify` 发起需求澄清。
- **手机操作与语音**　悬浮窗收起时只显示一个可拖动图标，展开后显示当前输出和三个操作入口。可在「设置 → 语音识别」部署普通话离线模型。

<p align="center">
  <img src="docs/images/v220-details.png" width="30%" alt="当前工具的运行时间与输出">
  <img src="docs/images/v220-review.png" width="30%" alt="工具安全审查规则和日志">
  <img src="docs/images/v220-approve.png" width="30%" alt="内置终端命令的单次审批">
</p>

## 在 Android 上从一个项目开始

1. 在 Android 10 或更高版本安装 AIDE。首次引导的「生成你的工具链」可以离线选择现有方案，也可以填写构建需求，用配置好的模型生成并预览方案。保存方案不会执行命令。JADX 和 Apktool 仅在需要时从设置中下载。
2. 点顶栏的项目名，新建项目、打开最近项目，或输入 GitHub 仓库地址。进入「工作区」，从文件树打开源码。切至 Git 面板即可查看工作区变更，点文件在编辑器中对照红绿 diff。
3. 打开「产出」，从左上角切换到「构建」，选择项目使用的工具链。Android 工程可运行 Gradle 任务、查看日志和 APK，再签名、导出或请求安装。Node.js、Rust 等项目则按方案中列出的命令运行并取回声明的产物。

在对话列表里用手指下滑时，输入框收成一行，上滑或点文字即可展开。任务结束后可点联想文字旁的 × 忽略本次建议。每轮末尾显示私有快照统计的新增、删除行数，展开可查看各文件明细。短按发送键直接发送，长按会展开提示词队列。草稿会从输入框飞出，变成单行气泡。按住拖到队列里，看到光标后松手即可插入。移出队列松手，气泡会回到输入框并保留草稿。执行中也可以排队，补充和停止仍作用于当前轮次。用队列摘要右侧的按钮暂停或继续。点开摘要，轻点气泡可编辑，长按上下拖动可调整顺序，向左滑过删除阈值再松手可移除。编辑时仅在原输入框位置显示所选请求，保存或取消后恢复队列与草稿。原输入框为空时也可取回原请求。队列按项目和对话分开，仅在当前应用进程内保留。切换对话、停止或任务失败后，先前的队列会暂停。附件在实际发送时仍需按原规则审批。

使用远程模型时，对话和工作区助手在输入停顿后显示灰色续写，任务完成后也会建议下一条消息。点灰字、按 Tab 或右方向键采纳，仍需手动发送。联想默认开启，会将未发送的短草稿和最近一轮的请求、回复片段发给当前模型服务，可能产生费用。可在「模型服务 → 输入联想」关闭。本地助手不发起联想请求。工具卡片用勾和叉表示完成与失败，展开可查看工具原名、参数和输出。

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
| 跟踪长任务 | 工具卡固定高度，内部滚动显示输出，完成后显示摘要。Codex 运行中可以补充要求或停止当前轮次。 |
| 审查和续接工作 | 在支持的 Codex 会话中，可以审查工作区或指定提交、从某轮对话分支、压缩上下文。在历史面板返回最近对话。 |

**普通话语音输入。** 在对话、工作区助手、Codex 追问或手机操作的任务框点麦克风，按提示授权。停顿或点「说完了」结束听写，点「取消」可放弃。识别结果会插入光标位置或替换选中文字，请核对后手动发送或启动任务。AIDE 不保存录音，也不把音频发给对话模型。

**离线听写。** 在「设置 → 语音识别」点「下载并部署」，或从文件选择器导入原版 [vosk-model-small-cn-0.22.zip](https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip)（[Apache 2.0](https://alphacephei.com/vosk/models)）。下载约 42 MB，部署需预留 120 MB，校验及加载成功后占用约 65 MB。可以在本页试说或移除模型。自动模式优先使用已部署的 Vosk，其次尝试 Android 设备端识别。选择「仅本地」可禁用系统服务。选择「系统服务」后开始听写前会提示可能联网。系统服务启动失败时也可从听写弹窗直接部署。

**Skydive 手机操作（实验功能）。** 对话执行模式点「＋ → 工具 → 手机操作」，也可输入 `/device` 和任务。执行模式下，模型可以调用 `operate_phone` 发起明确的手机任务，在启动面板确认后执行。支持 AIDE Native 的 Chat Completions 和 Codex Rust 的 Responses 接口。可以先点「测试 API」，或打开「只观察」。授权 Shizuku、悬浮窗和本次屏幕共享后，默认跟随前台应用自动执行，切换应用和普通动作均不再逐步询问。也能指定一个窗口。任务可以留空。点悬浮图标可查看当前输出，下方提供输入、返回 AIDE、语音三个入口。点标题收起，长按图标或标题停止。返回 AIDE 会结束共享。语音可选，听写结束即发出任务。仅限无敏感信息的测试环境。[准备与验证](docs/skydive-device.md)

从 Android 桌面直接打开 **Skydive**，可以空任务启动悬浮窗，独立于项目和对话。长任务支持分段继续、临时断线自动恢复和完成前读屏核验。Android 的手机操作支持本地快捷点击、可选的 Realtime 视觉连接，以及本机 Vosk 语音打断。例如在测试应用中发送 `/device 点击 Count 3 次`。点击对话工具卡即可在原位展开至聊天视口的 2/3，在卡内滚动查看参数与输出，再点标题收起。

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
- **终端与设备**。点顶栏终端图标打开可拖动的 Miuix 工具浮窗。标准安装走 Android 系统确认；授权 Shizuku 或 Root 后可使用快速安装及项目日志等设备能力。[设备支持说明](docs/device-capabilities.md)
- **APK 工程**。从 APK 文件或已安装应用导入项目，编辑资源与 Smali，再回编译、签名、安装和运行。JADX、Apktool 等下载组件在设置中维护。
- **个性化**。界面采用 Miuix 组件，提供液态玻璃、MD3 和经典 MD 风格，以及动态取色、强调色、触感与图标说明等开关。[界面性能实测](docs/ui-performance-audit.md)

## 从源码构建 Android 版

默认构建生成按需下载 Codex 的 APK。构建机还需提供 Python 3.11+ 的 `python` 命令。首次构建将获取并校验 Termux 的 Bash 入口程序，缓存位于 Gradle 用户目录的 `aide-termux`。项目使用 Gradle Wrapper 9.7.1、AGP 9.5.3、Android SDK 37.2 和 Build Tools 37.0.0，已在 JDK 25 下验证。设置 `ANDROID_HOME`，或在本地 `local.properties` 中指定 `sdk.dir`。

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

界面改动遵循项目的 Miuix [开发约定](AGENTS.md)。反馈问题时请附系统版本、安装包来源、项目类型和复现步骤，并从日志中移除密钥与私有仓库凭据。

AIDE 原创代码采用 **Apache License 2.0**，附带署名和第三方组件说明。[LICENSE](LICENSE) · [NOTICE](NOTICE)
