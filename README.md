<div align="center">

# AIDE

**手机上的通用助手和开发工作区。可以整理资料、处理文件、分析数据，也能编辑代码、管理 Git 和构建应用。**

在 Android 上跨目录处理文件、核对助手的每次修改，或从克隆仓库一路做到签名安装。在 iPhone 上编辑本机文件，或连接自己的开发主机运行项目。

[![Android 10+ 下载 APK](https://img.shields.io/badge/Android_10%2B-3.2.0_APK-247449?style=flat-square&logo=android&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v3.2.0/AIDE-v3.2.0-release.apk)
[![iOS 16+ 下载需重签的 IPA](https://img.shields.io/badge/iOS_16%2B-3.2.0_IPA_需重签-343941?style=flat-square&logo=apple&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v3.2.0/AIDE-v3.2.0-ios-arm64-resign.ipa)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-6745B9?style=flat-square&logo=kotlin&logoColor=white)](https://github.com/ALKYH/AIDE/tree/port/ios-kmp/shared)
![Miuix](https://img.shields.io/badge/UI-Miuix-35628a?style=flat-square)
[![Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-526077?style=flat-square)](LICENSE)

[安装与校验](#install) · [Android 上手](#quickstart) · [全局工作区](#global) · [项目与 Git](#workspace) · [构建与调试](#build) · [助手与队列](#assistant) · [phone-use](#phone-use) · [iOS](#iphone) · [环境管理](#settings) · [编译源码](#source)

</div>

<a href="https://github.com/ALKYH/AIDE/raw/refs/heads/main/docs/media/aide-intro.mp4?download=1">
  <img src="docs/images/aide-intro.jpg" width="100%" alt="AIDE 演示视频封面，点击下载从 GitHub 仓库到 APK 的开发流程">
</a>

<p align="center"><a href="https://github.com/ALKYH/AIDE/raw/refs/heads/main/docs/media/aide-intro.mp4?download=1">下载 64 秒演示视频</a> · MP4 · 1080p · 20.6 MiB · 部分画面来自早期版本</p>

## 3.2.0 · 看清助手用了哪些上下文

在 Android 打开「设置 → 上下文 → 最后请求」，可以按段查看当前对话最近一次发给模型的内容，核对工具、历史消息、附件和缓存用量。沿对话右边缘向左拖动能看整段对话的用量，选中某一轮可查看单轮统计。

对话框将执行模式和权限放在同一个菜单，模型和推理强度放在另一个菜单。输入框为空时长按右侧按钮听写，有草稿时长按发送键拖动排队。工作区改用可折叠的项目文件树，phone-use 在当前对话中以工具卡片显示进度。


Android 的 Native 和 Codex 助手可以维护[技能与持久记忆](#skills-memory)，也可以在当前项目中创建并测试可复用的 [Python 工具](#python-tools)。在「设置 → Python 沙箱 → 扩展管理」按需安装 [CPython 3.13 组件](https://github.com/ALKYH/AIDE/releases/tag/python-3.13.16-2)，或继续使用内置 MicroPython。iOS 为同步版本的开发预览，以上能力目前仅在 Android 提供。

点 Android 顶栏右侧图标切换「项目 / 全局」，切换时会短暂显示模式名称。维护一个仓库时选**项目**，保留 Git、预览和构建。资料散在多个目录时选**全局**，把常用文件放进[监控文件](#global)，每次只选需要的内容加入对话。第一次打开也可以用[离线清单示例](#hello)试试助手。

| 想做什么 | Android | iPhone 开发预览 |
| --- | --- | --- |
| 跨目录选取文件、追踪助手写入 | 全局工作区，支持授权目录、变更监控和按次撤销 | 暂未提供 Android 全局模式 |
| 写代码、查找替换、引用选区 | 本机工作区，可选存储目录 | 本机文本文件或远程工作树 |
| 查看差异、提交、切换分支 | 在手机上操作 Git 仓库 | 连接开发主机，使用主机的 Git 身份 |
| 执行命令和构建 | 内置 Bash、轻量打包、MicroPython、可选 CPython 或外部 Termux | 运行主机预设任务，单独授权后可用交互式 Bash |
| 与模型对话 | 本地工作流、Chat Completions 或 Codex Responses | 直连 Chat Completions，或使用主机提供的模型 |
| 处理 APK、操作手机界面 | APK 分析与回编译、phone-use 手机操作 | 暂未提供 |

**本地助手、编辑、预览和手动构建无需模型密钥。** 自由对话和多步规划需要连接模型服务。编译 Kotlin 项目时再配置 Gradle 环境。

<a id="install"></a>
## 安装与升级

- **Android 10 及以上**　安装 [签名 APK](https://github.com/ALKYH/AIDE/releases/download/v3.2.0/AIDE-v3.2.0-release.apk)（构建号 16）。普通设备可用，安装自己构建的应用时按系统提示确认。
- **iPhone，iOS 16 及以上**　下载 [ARM64 IPA](https://github.com/ALKYH/AIDE/releases/download/v3.2.0/AIDE-v3.2.0-ios-arm64-resign.ipa)（构建号 8）。**安装前必须用自己的 Apple 开发签名和匹配的描述文件重签**，也可在 Xcode 中直接运行。[iOS 安装指南](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/iosApp/README.md)
- **校验下载**　[3.2.0 发布说明](https://github.com/ALKYH/AIDE/releases/tag/v3.2.0) · [SHA256SUMS.txt](https://github.com/ALKYH/AIDE/releases/download/v3.2.0/SHA256SUMS.txt) · [Termux Bash 对应源码](https://github.com/ALKYH/AIDE/releases/download/v3.2.0/AIDE-Termux-Bash-5.3.20-sources.zip)。请在重签 IPA 前核对文件摘要。

> [!WARNING]
> **旧版用户请先核对签名。** 覆盖升级前，请核对已安装应用和新 APK 的签名证书。早期下载的 2.0.1 至 2.2.0 若使用 `8e9f6a17…cbc36abd` 证书，无法直接覆盖安装。卸载前请备份项目、配置、对话和重要文件。卸载会清除应用数据，设备密钥库中的项目签名密钥可能无法恢复。仍依赖原密钥时请保留原安装。

<details>
<summary>核验 AIDE 自身的 Android 发布证书</summary>

使用 Android SDK Build Tools 中的 `apksigner` 查看证书。

```sh
apksigner verify --print-certs AIDE-v3.2.0-release.apk
```

发布证书 SHA-256 为 `f1a61ee8bab571e1e9d4c60dd77e181d21fd9f2a00d42ae52a9aaaed941cba0f`。这个值用于比对签名身份。校验 APK 文件本身时，请对照发布页里的 `SHA256SUMS.txt`。

</details>

<a id="quickstart"></a>
## 在 Android 上跑通第一个项目

在「项目」模式点顶栏中央的项目名打开项目列表。可以切换最近项目、新建项目、克隆 Git 仓库，或从 APK 开始分析。

<a id="hello"></a>
### Hello World · 用一份清单试用助手

Android 首次启动时，可以依次设置个性化、模型服务、助手偏好、工作区权限和运行工具。主题和开关即时生效，在线连接需点「保存并使用」。中途关闭会保留当前步骤，选择「稍后设置」可直接进入 Hello World。升级用户继续使用原项目，示例不会覆盖已有文件。

默认使用本地助手。接入在线模型、开启持久记忆、安装扩展和授予系统权限均为可选。新项目的默认存储位置不改变已有项目。可在「设置 → 开发环境 → 设置引导」重新调整。

1. 首次打开选择「稍后设置」，保留本地助手和执行模式。打开「对话」，点「统计 tasks.md 的进度，生成并核对 report.md」再发送，也可以输入 `/hello`。
2. 助手列出文件、读取清单、写报告并回读核对。若出现授权弹窗，检查文件名和内容。示例有四项任务，两项已完成。
3. 在工作区修改 `tasks.md` 的勾选状态并保存。再次运行时，助手将结果保存到 `report-2.md`，原报告仍可查看。

「新建项目 → 通用」会打开空白工作区。发送「写入 notes.txt：周末买咖啡」可以保存笔记，发送「读取 notes.txt」可以核对内容。需要构建时，在「产出」选择工具链，或用 `/scheme` 让在线助手设计方案。

### 路线一 · 不装工具链，先改一个网页

1. 选择「新建项目 → 网页」，在「工作区」打开 `index.html`，修改标题并保存。
2. 在「工作区操作 → 分屏预览」查看效果。拖动分隔条调整比例，继续编辑时预览会在停顿后刷新。
3. 进入「产出 → 构建」，选择轻量打包，点「构建 APK」。也可启用 `Preview.java` 原生入口。轻量打包仅适用于这两类入口。

### 路线二 · 在手机上编译 Kotlin

1. 在「设置 → 开发环境 → Termux」配置外部 Termux、JDK 和 Android SDK，按提示授予命令与存储权限。首次构建需要下载 Gradle 和项目依赖。
2. 选择「新建项目 → Kotlin」。在「产出 → 构建」选择 Android 工具链，检查包名、版本和构建配置，运行 Debug 或 Release 构建。
3. 在产物列表核对应用 ID 和签名状态，按需安装或导出。使用标准安装时，最后一步由系统安装器确认。

也可以在执行模式选择「＋ → 工具 → Kotlin 构建并运行」或输入 `/kotlin-run`。本地助手还支持 **创建并运行一个 Kotlin 应用** 这条完整指令。在线模型会自行理解自然语言请求。允许文件、构建和安装工具后，AIDE 会复用现有入口或创建计数器示例，跟踪 Gradle 构建、定位 APK、签名并请求安装。这个内置流程可用本地助手执行。

### 路线三 · 拉取已有 GitHub 工程

1. 点项目名 →「克隆 Git 仓库」，填入 HTTPS 地址或 GitHub 的 `owner/repo`，可指定分支，点「克隆并打开」。也可从「设置 → 开发环境 → GitHub」进入。
2. 修改源码后，在「产出 → 构建」选择工程目录和任务。多模块项目可填写 `:app:assembleDebug` 等自定义任务。想先跑单元测试，可在对话中输入 `/test`。
3. AIDE 把工作区快照交给 Termux，在其私有目录运行仓库的 Gradle Wrapper。失败时点可识别的编译错误跳回源码行。成功后可对未签名的 Release APK 点「签名 APK」，保留原件并安装或导出签名副本。

仅运行你信任的构建脚本。详见[从 GitHub 拉取到构建、测试和安装的实测记录](docs/github-gradle.md)。

<a id="global"></a>
## 全局工作区与变更监控 · Android

点按或横拖顶栏右侧的「项目 / 全局」切换。两种模式分别保留工作区、对话和草稿。全局模式没有固定项目目录，切换时项目名收起，从「产出」切入会回到工作区。任务执行期间暂时无法切换。

### 把分散的文件交给助手

假设会议纪要在「文档」，待办清单在「下载」。选择支持工具调用的在线模型，切到执行模式，让助手对照两份文件补充待办，再检查它具体改了哪几行。

1. **选文件。** 在「工作区」浏览设备存储或点「授权文件夹」添加常用位置。点顶栏「变更监控」，在「监控文件」旁点「＋」，跨目录勾选两份文件。手动添加只保存位置，不会发送正文。
2. **加入对话。** 点卡片右侧的对话图标，勾选需要的文本文件，确认后回到对话草稿。列表默认不勾选，已有附件会保留。检查附件和要求，再发送“对照会议纪要，把遗漏的行动项补进待办清单，保留已有勾选状态”。读取和写入仍受助手权限及工具审查规则限制。
3. **核对结果。** 回到「工作区 → 变更监控」。展开「本轮工具」查看调用状态，在下方点写入记录查看红绿差异。执行中只显示本轮写入，结束后显示当前对话最近一次有写入的轮次。手动修改和其他对话的写入单独归档。

**「监控文件」属于当前全局工作区，跨对话保留。** 助手通过 AIDE 写入并核验的文件会自动收录。通过工作区重命名或移动文件时，集合会更新对应路径。展开卡片可以打开文件，点行尾的 × 只移出集合，原文件和变更历史都保留。集合中的文件不会全部自动加入下一轮对话。

### 文件入口与授权范围

| 入口 | 本轮助手能访问什么 |
| --- | --- |
| 对话「＋ → 从工作区选择」 | 跨目录多选文本文件，有监控文件时可在「设备文件 / 监控文件」间切换。确认后所选文件加入草稿，工具的访问范围可包含这些文件，不会连带授权同目录的其他文件。 |
| 对话「＋ → 添加附件」 | 通过系统选择器添加设备附件，每条消息最多 4 个，合计不超过 8 MiB。需要使用在线模型。 |
| 对话「＋ → 添加文件夹」 | 通过系统选择器临时引用目录，本轮文件工具只读，可列出、搜索和读取。此操作不会把目录加入长期授权列表。 |
| 工作区右下角助手 | 在目标目录内发起请求。文件工具按发送或排队时的目录及明确引用的文件限定范围。设备首页和整个存储卷根目录不会成为工具的工作目录。 |

普通对话不会继承工作区当前浏览的目录。发送工作区文本附件时，AIDE 会检查内容是否发生变化。每份附件默认在初始请求中引用最多 12,000 个字符，后续读取仍受权限限制。

文件页可筛选、收藏、新建、复制、移动和重命名。需要手动查看系统目录时，可在「设置 → 工作区目录 → 目录提权」选择 Shizuku 或 Root。这个只读浏览入口的授权与助手权限、应用安装方式相互独立。

### 撤销和留存

在变更页切换「按文件 / 按对话 / 时间线」查看净变更和操作历史。点行末菜单查看逐行归属或撤销一次修改。撤销记录仍能追溯。遇到外部修改冲突时，AIDE 会暂停覆盖，编辑器可保留草稿或放弃并重载。

全局模式按需访问目录，仅记录经 AIDE 文件接口核验的写入。外部应用、终端命令及 Root 操作产生的变动不会自动归属。文本编辑上限 2 MiB，单文件历史上限 8 MiB。历史正文保存在应用私有空间，可从项目变更菜单清理。清理后原文件仍保留，但无法再根据这些记录查看差异或撤销。[实现与边界](docs/incremental-workspace.md)

<a id="workspace"></a>
## 项目工作区与 Git · Android

| 入口 | 用法 |
| --- | --- |
| 工作区左上角 | 切换「文件 / Git」。半屏查看文件树或变更列表，下拉展开完整页面。文件树用引导线标出层级，长按或点行末菜单操作文件。 |
| Git 变更 | 查看跟踪状态和增删、重命名等标识。点变更文件，直接在下方编辑器看红绿差异。可按文件暂存、取消暂存并提交。 |
| 提交图 | 点提交查看详情。长按或点「⋯」可在该提交创建标签、创建分支，或创建后立即切换。 |
| 分支、远程与储藏 | 可切换或合并分支、获取远程更新、拉取和推送。拉取前先提交或储藏本地修改，拉取仅支持快进合并。 |
| 编辑器 | 查找、替换、撤销、重做，选中代码后点「问助手」。在「设置 → 编辑器」调整字号、行号和缩进，在「设置 → 开发环境 → Git 身份」填写提交人。 |
| 行内补全（Android） | 默认关闭。在编辑器「⋯ → 行内补全」选单行或多行。输入时，文件名和光标附近的代码会发送给当前在线模型。灰字出现后，在建议行或下方操作条右滑接受、左滑忽略。多行建议可点「一行」逐行接受。外接键盘用 Tab 接受、Esc 忽略。 |
| 右下角助手 | 在半屏浮窗讨论当前文件和选区，切到完整对话仍保留草稿、附件和任务状态。 |
| 产出 → 预览 | 搜索 HTML 或 Android 布局 XML，刷新、全屏或分屏编辑。预览可读取尚未保存的缓冲区，离开前记得保存源码。 |

<details>
<summary>HTML 与 Android XML 预览能还原哪些内容？</summary>

HTML 可离线加载项目中的样式、图片和脚本。修改后会重新载入页面，脚本状态会重置。

XML 支持常见原生控件、ConstraintLayout、include、样式继承、部分主题属性、深浅色资源、简单 shape 和 vector。自定义控件会尝试从同一源码集推断父类或布局，也可提供 `tools:layout`。XML 暂时不完整时保留上一帧。布局预览不会运行项目代码，自绘控件和运行时逻辑需构建验证。

</details>

<a id="build"></a>
## 构建、终端与调试

在「产出 → 构建」顶部选择工具链。选择按项目保存，工作区的运行入口也会使用当前方案。

| 工具链 | 在哪里执行 | 默认行为与前提 |
| --- | --- | --- |
| Android | AIDE 或外部 Termux | 轻量打包或 Gradle 构建，查看日志、签名、安装和导出 APK |
| Python 脚本 | Python 沙箱 | 执行 `main.py`。使用设置中选定的解释器、虚拟文件、环境变量和超时。 |
| Node.js | 外部 Termux | 需要 Node.js、npm、unzip、锁文件和 build 脚本，依次运行 `npm ci` 和 `npm run build` |
| Rust / Cargo | 外部 Termux | 需要 Rust、Cargo 和 unzip，依次运行 `cargo test` 和 `cargo build --release` |

**自定义工具链**　选择「AI 生成方案」进入对话，点「开始引导」或直接描述页面和命令。例如“测试 Go 项目，把调试和精简构建做成分段选择器，允许关闭预检，并排放仅测试与构建，输出 `out/cli`，日志默认折叠”。按对话中的问题补充要求，确认方案的命令和产物。发布后会在当前项目选用方案，点运行按钮才会执行。

**调整已有面板**　在非 Android 工具链右侧点「⋯ → AI 设计面板」，只调整原生 Miuix 控件和布局。命令和输出路径沿用原方案，内置方案会另存副本。可导出 `.aide-toolchain.json` 分享给其他项目。[面板与执行规则](docs/toolchain-scheme.md) · [可导入的 Go 示例](docs/go-mobile.aide-toolchain.json) · [JSON Schema](app/src/main/assets/toolchains/v1.schema.json)

<details>
<summary>查看对话操作菜单和 Rust 工具链示例</summary>

<p align="center">
  <img src="docs/images/chat-actions-v2.png" width="36%" alt="对话中的上下文、项目测试与 Kotlin 构建操作">
  <img src="docs/images/toolchain-v2.png" width="36%" alt="Rust 工具链的测试与构建命令">
</p>

</details>

<a id="python-tools"></a>

### 给项目安装 Python 扩展

进入「设置 → Python 沙箱 → 扩展管理」。主 APK 自带 MicroPython 与 ulab。在 Android 上可另装同签名的 [CPython 3.13 组件](python-runtime/README.md)，无需 Termux 或 Root。自动模式优先使用已安装的组件，卸载后恢复内置解释器。脚本失败不会换引擎重跑。

- **设备共享库**　按需安装 Excel、PDF 或 HTML 扩展，包含依赖。可随时停用或移除，下一次运行生效。
- **项目工具**　在 Native 或 Codex 对话里说「创建一个可复用的翻倍工具，然后算出 21 的两倍」。助手提交源码和样例，按审批规则试运行，通过后可在同一轮调用。打开「查看与编辑」可检查代码、修改参数、重新测试或移除。工具只在所属项目内可见。
- **项目模块**　用系统选择器安装 UTF-8 `.py`、源码 ZIP 或纯 Python wheel。模块放在压缩包顶层，包目录需有 `__init__.py`。每个项目最多 128 个源码文件，共 256 KiB。仅装有 MicroPython 时，可点「安装轻量数据工具」获取 `csv` 和 `statistics`。

在本地助手中输入 `/python import sys; print(sys.version)` 可检查当前解释器。项目模块挂载到 `/packages`，能读取虚拟目录和项目环境变量，请只安装可信代码。`/work` 可跨次保存，`/tmp` 每次释放。清理项目环境会删除该项目的工具、模块、虚拟文件和环境变量。共享库和独立组件需在扩展管理中另行移除。

### 该用哪个终端？

- **只看执行结果**　在对应任务卡片展开运行日志，或在对话里点工具调用查看回执。
- **在项目里跑一条命令**　切到「终端命令 → 管理环境」部署[内置 Termux Bash](docs/termux-bash.md)。支持 ARM64 和 x86_64，以 AIDE 的权限执行。每次使用独立进程，单次限时 90 秒，最多显示前 64 KiB 合并输出。
- **安装软件包或编译工程**　使用外部 Termux 管理 JDK、Gradle、Node.js 或 Rust 等依赖。仅部署内置 Bash 无法完成这些配置。

### 安装、运行日志与 APK 工作区

**标准模式**使用系统安装器。需要快速安装、安装后启动或项目日志时，进入「设置 → 开发环境 → 设备增强」，按需授权 Shizuku 或 Root，再分别开启功能。AIDE 在前台时可启动已安装应用。在「产出 → 构建 → 签名与分发」查看项目运行日志，按已验证应用的 UID 筛选最近最多 120 行 `main` 和 `crash` 日志。[设备能力与权限](docs/device-capabilities.md)

**APK 工作区**　处理自己拥有或获授权的应用时，从项目列表选「分析已安装应用」或「选择 APK 文件」。按需部署 JADX、Apktool，查看代码与资源，编辑资源和 Smali，回编译后签名、安装并运行。分包应用需先提供独立 APK 才能编辑回编译。重签后的应用若与已安装应用签名不同，不能直接覆盖安装。

<a id="assistant"></a>
## Android 助手与对话队列

开启工具记录后，调用开始时会出现中性的工具卡片。执行成功或失败时，卡片背景会分别闪绿或闪红一次，然后收起为摘要。点开卡片可在原处滚动查看输出。

先在「设置 → 模型服务」决定由谁处理请求。点输入框的「＋」引用当前文件、选区或附件，输入 `/` 搜索可用操作。可按任务选择计划、执行或目标模式。

**Android 对话**　点输入框的模型图标可按模型设置「推理强度」。选「默认」时由服务决定。模型返回的思考摘要和进度按发生顺序显示在对应的工具或答复之前。三行预览结束后自动折叠，点按可以展开。沿对话右边缘拖动可定位发言，向左拉开可查看 Token 用量分布。个性化里的「对话 Token 流 → 流量与速度」可调节背景粒子数量，左端按估算 Token，右端按实际读写的正文 bit 数。Codex 统计应用与引擎之间的读写，大流量会合并显示。上行亮点表示预估未命中缓存的输入，命中部分和下行输出保持原亮度。先参考当前对话同一模型的上次缓存报告，本次数据返回后校正仍在移动的亮点。没有可用数据时保持原样。

| 方式 | 适合的任务 | 需要准备 |
| --- | --- | --- |
| 本地助手 | 读写文本、汇总任务进度、执行离线命令和内置工作流 | 无需模型密钥，构建仍需相应工具链 |
| AIDE Native | 流式对话、资料整理、数据分析、编程和调用工具 | 兼容 Chat Completions 的服务。使用工具时，模型也需支持工具调用。 |
| Codex Rust | 在执行中补充要求、审查变更、续接会话、分支或压缩上下文 | 兼容 Responses 的服务和 ARM64 Android 设备。引擎按需下载并校验，在独立进程中加载。 |

Codex 首次使用优先从 GitHub 下载，失败后尝试镜像。当前引擎下载约 87.5 MiB，安装后约占 214 MiB。引擎在手机上运行，推理使用你配置的模型服务。[发行包](https://github.com/ALKYH/AIDE/releases/tag/codex-engine-ae78265f-r1) · [校验清单](app/src/main/assets/codex-engines.json)

> [!IMPORTANT]
> **输入联想也会请求模型。** 在线模型默认开启联想，输入停顿或任务完成后，可能将尚未发送的短草稿和最近一轮的请求、回复片段发送给当前模型服务，可能产生费用。处理私有代码前，可在「设置 → 模型服务 → 输入联想」关闭。点灰色建议文字会清除建议并唤起输入法，已输入的草稿会保留。点建议右侧的回车图标、按 Tab 或右方向键才会填入建议，仍需手动发送。本地助手不会发送联想请求。

<a id="skills-memory"></a>

### 自定义技能与持久记忆（Android）

Android 的 **设置 → 上下文** 会按当前工作区、对话模式和授权，预览普通新对话的提示词前缀。点条形图或下方对应行可查看系统提示词、工具参数、技能和记忆。个人指令保存在本机，保存后随普通在线对话发送，所有项目共用。请勿填写敏感信息。

图中各项为本地估算，涵盖 AIDE 组装的规则、工具定义、技能简介和已启用的记忆。技能正文按需读取。估算不包含本轮输入、历史、附件和引擎内部追加的内容。使用本地助手时只预览在线配置。历史摘录设置控制随请求附带的近期记录长度，Codex 恢复已有会话时使用存档。

切换到 **设置 → 上下文 → 最后请求** 可查看当前对话最近一次实际发给模型服务的请求。系统提示词、工具、技能、记忆、历史消息和附件可分别展开，原始 JSON 保留请求参数和消息顺序。历史消息含本次输入与工具回执。一次任务可能触发多次请求，面板只显示最后一次。切换账号、引擎或设置不会重写已发送的内容。

- **用量和缓存**　优先显示本次服务回执。输入包含缓存命中，输出包含推理。未报告的缓存数据以横线表示。纯文本各段按输入量和文本比重估算。含二进制附件时只估算文字，不根据 Base64 长度推算图像用量。
- **存储与隐私**　默认按项目和对话在本机加密缓存最后一份请求正文，不记录 HTTP 请求头。请求可能含文件、记忆和工具回执等敏感内容。可单独清除，或关闭「保留最后请求」并清除所有缓存。单条上限 32 MiB，总预算 80 MiB，系统清理缓存后不可恢复。
- **引擎差异**　Native 记录发出的 Chat Completions 正文。开启记录时，Codex 通过应用内临时回环连接将 Rust 组装的 Responses 请求转交给已配置的 HTTPS 服务。服务端未下发的内部上下文无法查看。

AIDE Native 和 Codex Rust 使用同一个本机技能库和记忆库。需要支持工具调用的在线模型。在 **设置 → 上下文 → 技能** 导入和维护技能，在 **设置 → 上下文 → 记忆** 编辑长期偏好。两个入口各自保存条目、开关和自动维护权限。可以先试用[周报整理示例 SKILL.md](docs/examples/weekly-notes/SKILL.md)。

- **使用技能**　新建技能或通过系统文件选择器导入单个 `SKILL.md`。文件头需含 `name` 和 `description`，下方 Markdown 正文写具体步骤。导入后先核对指令再启用。AIDE 仅读取这三项，不安装脚本或授予设备权限。
- **指定或自动选用**　从「＋ → 工具 → 自定义技能」选择，或发送 `/weekly-notes 整理这些会议记录`，也支持 `$weekly-notes`。普通请求只提供已启用技能的名称和简介，模型可按需读取正文。
- **交给助手维护**　如「把这套周报整理流程保存为 weekly-notes 技能」。助手可创建、读取、更新或删除技能，修改已有技能前先读取。维护操作遵循工具审批设置，计划模式不写入。
- **跨对话记忆**　持久记忆默认关闭。开启后，已启用的记忆会随对话发给当前模型，在不同项目中共享。开启自动整理后，告诉助手「记住，以后周报末尾用三行总结」。模型可提议保存或纠正偏好，能直接对应原话的单条偏好可自动写入，其他修改和遗忘遵循审批设置。可单独关闭自动整理，继续使用已有记忆。
- **数据范围**　技能和记忆保存在应用私有目录，不随项目提交或导出。关闭功能会保留本机记录。删除记录不会撤回已发送的信息，也不会删除原对话。请勿保存密码、密钥或个人敏感信息。

### 常用操作

| 想做什么 | 操作 |
| --- | --- |
| 查看工作区 | `/overview` 列出文件概况。用 `/hello` 汇总根目录的 Markdown 清单 `tasks.md`。 |
| 从选区提问 | 选中代码可直接解释、修改或重构，在编辑器里按段接受或拒绝红绿差异。点「问助手」可把带文件名和行号的选区发到浮窗。 |
| 先澄清需求 | 输入 `/clarify` 并描述需求，支持提问工具的模型可以给出选项，也可自行填写答案。 |
| 运行测试 | `/test` 运行仓库配置的 Gradle 单元测试，`/test-results` 查看上次保存的结果。 |
| 核对构建 | `/release-check` 查看发布配置和最近结果，`/kotlin-run` 运行 Kotlin 应用流程。 |
| 审查差异 | 在支持审查的 Codex 会话输入 `/review`、`/review --staged` 或 `/review --unstaged`，也可从菜单指定提交。 |
| 继续之前的工作 | 点顶栏历史图标切换对话。在可恢复的 Codex 会话中，可从某轮分支，或用 `/compact` 压缩上下文。 |

<details>
<summary>查看 Android 工具详情、审查规则与授权弹窗示例</summary>

<p align="center">
  <img src="docs/images/v220-details.png" width="30%" alt="当前工具的运行时间与输出">
  <img src="docs/images/v220-review.png" width="30%" alt="工具安全审查规则和日志">
  <img src="docs/images/v220-approve.png" width="30%" alt="内置终端命令的单次审批">
</p>

</details>

### 补充当前任务，还是安排下一轮？

- **补充**　在支持补充的 Codex 轮次中输入新要求，点「补充」交给当前轮。如果本轮刚好结束，文字会保留在草稿中。停止按钮仍可用。
- **排队**　输入文字后长按发送键，拖动提示词气泡到队列，看到插入光标后松手。移出队列再松手会保留草稿。点已有气泡编辑，长按拖动排序，左滑删除。队列摘要可暂停或继续。
- **切换与恢复**　队列按项目和对话隔离，仅在当前应用进程内保留。切换对话、停止或失败后队列暂停。下一轮在应用回到前台且空闲时发送，附件仍按权限规则审批。`/device` 需要本人确认，不能排队。

### 查看执行结果与撤销

工具卡跟随输出滚动，完成或失败后闪光并折叠为摘要。点卡片可原地展开到对话视口的三分之二，在卡内查看参数和日志。下滑对话列表可将输入框收成一行，上滑或点文字展开。发送键外环提示上下文用量，可在「设置 → 上下文」配置窗口容量。

在 Android 对话右侧点按滚动条或向左拖开，可以查看整段对话的用量热力图。顶部默认汇总有记录的轮次，窗口占用只看最近一次请求。点图上的节点或在展开的图表上纵向拖动，可查看某一轮的全部请求，包括工具返回后继续生成的用量。再点同一节点、点轮次标题或滑动正文可回到总览。

输入包含缓存命中，输出包含推理。色条将这两项拆开显示，合计不会重复计算。命中率按服务实际报告的命中数除以对应的输入量计算，只有部分请求上报时会标注「部分」。缺少依据时显示「—」。Native 缺少用量回执时按文本和工具定义估算，以「约」标注，图片等二进制内容的消耗不计入估算。

每轮末尾的「已修改」按文件显示新增和删除行数，点文件查看本轮红绿差异。**项目模式的对话撤销使用 AIDE 私有快照，仓库提交由 Git 面板管理。** 全局模式根据本轮的文件变更记录撤销。 撤销代码前先检查后续手动编辑。安装应用、推送远程仓库等外部操作需要单独处理。

<details>
<summary>权限、后台通知与长回复</summary>

- 「助手权限」决定本轮可用的工具。「工具安全审查」可选择只读、敏感操作审批或逐次审批，并限制单个工具、文件路径和命令片段。执行脚本前仍需核对内容。
- 允许复用授权时可选「本对话内始终允许」。授权仅适用于同一工具，切换项目、对话或模型后失效，也能在审查页撤销。敏感文件和逐次审批规则仍需单独确认。
- 在线对话运行时，Android 前台服务提供返回与停止入口。后台完成、失败、等待授权或回答、构建结束时可收到提醒。到「设置 → 对话偏好」管理通知。系统电池策略仍可能中断任务，强制停止后不会自动重放工具。
- 持续收到有效正文或工具参数时，Native 流式请求会刷新等待时间。若模型服务达到输出上限，已收到的文字会保留，残缺的工具调用不会执行。长任务可能增加用量，可随时停止。

</details>

### 在手机上完成开发与资料处理

Android 原生对话的执行模式可以根据编译报错修改源码、重新构建并检查自有 APK 的清单、签名和 DEX 类名。打开「文档与媒体」工具组后，可在工作区新建 DOCX、XLSX、PDF，处理图片、视频封面与 MP4 片段。外部 Termux 的包管理有独立开关，默认关闭。

在自动审批下，文件修改可以按工具和文件路径授权，轻量构建可以在当前对话内重复授权。可从「工具安全审查」单独撤销。轻量产物完成签名后自动核验，进入「构建 → 签名与分发 → 构建校验」可复制 APK 文件的 SHA-256。

[查看可直接使用的任务示例、权限边界和 Android 模拟器验收记录](docs/android-agent-acceptance.md)

<details>
<summary>普通话听写与离线语音模型</summary>

在对话页清空草稿后长按右侧按钮，或在工作区助手点麦克风，识别结果会插入光标位置或替换选区。核对后手动发送。phone-use 的语音任务在听写结束时直接发出。

「设置 → 语音识别」可下载、试用或移除 Vosk，也可导入原版 [vosk-model-small-cn-0.22.zip](https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip)。下载约 42 MB，部署时建议预留 120 MB。选择「仅本地」可禁用系统服务。使用系统语音服务可能联网。

</details>

<a id="skydive"></a>
<a id="phone-use"></a>
## phone-use 手机操作 · Android 实验功能

| 场景 | 入口与授权 |
| --- | --- |
| 操作手机上的应用 | 在「设置 → phone-use」选择访问权限、准备无障碍、Shizuku 或 Root 通道，并允许悬浮窗。然后在对话中直接说「打开时钟」，也可以从桌面启动 **phone-use** 或使用 `/device`。 |
| 测试自己的调试应用 | 在「设置 → 助手权限」连接项目沙箱或主动接入的 Debug 应用，再通过 Codex 执行模式输入 `/phone-use`。只读取选定窗口，输入动作逐次确认。 |

Native 和 Codex 共用 `operate_phone` 工具。对话、快捷指令和悬浮窗中的手机任务都用同一套工具卡片显示进度和结果。展开浮窗可查看本轮请求与最新回复的本地摘要，继续输入会在当前对话开启新一轮。主助手可以把手机上的步骤交给 phone-use，拿到核验结果后接着处理同一轮的其他要求。子任务可引用当前对话的近期可见文字和用户补充。点按与滑动按前台应用和键盘的实际边界定位，浮窗会避让操作路径。

默认读取前台控件，不申请录屏。允许操作后，在执行模式直接发送「打开时钟」或「打开应用名，点击按钮名」。本机可以核验应用和匹配唯一按钮。模型任务会发送控件文字及位置。Android 14 及以上可在「设置 → phone-use」单独开启「窗口视觉兜底」，按需向模型发送当前应用的遮罩截图。也可开启「共享屏幕画面」，每次新会话由 Android 确认。支持原生长列表查找、画布读数、日期与时间选择、下拉选项核验和多字段草稿回读。开启「自动标记画布」后，可按明确指令在绘图工具中给唯一空心图形的中心标点，其他无控件点击仍需确认，详见[手机操作指南](docs/skydive-device.md)。只读任务可用「仅观察」。同一对话可连续发指令和切换应用，长任务每 30 分钟确认是否继续，空闲 4 分钟后结束。

> [!WARNING]
> 切换应用后的控件也可能发送给模型，开启共享后还会发送截图。无障碍通道对未经本地核验的模型动作保留确认。请避开密码、支付和私密信息。长按浮标或面板标题，或点通知中的「停止」，可以结束执行与共享。

[手机操作配置与验证](docs/skydive-device.md) · [调试应用接入](docs/skydive-android.md) · [延迟测试](docs/skydive-speed.md)

<a id="iphone"></a>
## 在 iPhone 上工作 · 开发预览

iOS 3.2.0 支持本机文本编辑、直连模型和远程工作区。上文的 Android 全局工作区、监控文件集合和目录提权入口暂未移植到 iOS。

<p align="center">
  <img src="docs/images/ios-230-chat.png" width="30%" alt="iPhone 对话首页，可配置模型服务或连接远程工作区">
  <img src="docs/images/ios-220-editor.png" width="30%" alt="iPhone 本机 Kotlin 文件编辑器">
  <img src="docs/images/ios-220-permissions.png" width="30%" alt="iPhone 文件工具授权和草稿管理">
</p>

1. **先在本机编辑。** 首次启动会在 `Documents/AIDE` 建立 `Main.kt`。通过系统「文件」交换顶层 UTF-8 文本文件，单文件上限 256 KiB。支持查找、替换、保存、撤销和选区提问。`/file` 查看文件信息，`/find 关键词` 查找内容。
2. **直接连接模型。** 在「设置 → 模型服务 → 直连模型」填写 HTTPS 地址、密钥和模型 ID，测试后保存。密钥默认仅本次运行有效，可选择存入钥匙串。支持流式回复、补充、重试、历史分支和按轮撤销。文件、Git 和任务工具逐次确认。
3. **需要 Git 或构建时连接主机。** 在自己的开发机启动[远程工作区服务](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/remote/README.md)，在「设置 → 开发环境」填写地址和令牌。远程工作区直接操作主机工作树，本机文件不会自动上传。用 `/git` 查看变更，用 `/run 任务名` 执行预设任务。产物留在主机，命令造成的修改通过 Git 处理。
4. **打开交互式终端。** 在主机单独开启终端授权并配置终端令牌。顶栏终端通过 SwiftTerm 连接远程 Bash PTY，支持方向键、Tab、Esc 和 Ctrl+C。切到工具详情会保留会话，关闭终端窗口会结束会话。

iOS 26 的底栏和终端使用原生 Liquid Glass，早期系统使用磨砂材质。在对话偏好中可开启本地通知。应用退到后台时会申请额外执行时间，长任务仍可能被系统暂停。

[iOS 源码与安装](https://github.com/ALKYH/AIDE/tree/ios-v3.2.0/iosApp) · [模拟器工作流](https://github.com/ALKYH/AIDE/actions/workflows/ios.yml?query=branch%3Aport%2Fios-kmp) · [IPA 打包工作流](https://github.com/ALKYH/AIDE/actions/workflows/ipa.yml)

<a id="settings"></a>
## Android 设置与空间管理

| 入口 | 可以调整什么 |
| --- | --- |
| 设置 → 个性化 | 在液态玻璃、MD3 和经典 MD 风格间切换，调整主题、动态取色、强调色、触感、预测性返回和图标说明。 |
| 设置 → 工作区目录 | 选择应用专属外部目录、私有目录或自选目录。自选路径可能需要额外文件访问权限。修改默认位置后，已有项目可点「将当前项目迁至默认位置」。 |
| 设置 → 开发环境 → 设置引导 | 重新调整外观、模型、技能、记忆、权限和工作区。可按需安装 Python 扩展、配置 Termux 或生成工具链。 |
| 设置 → 开发环境 → 工具链下载 | 查看可下载组件、检查更新和清理已下载文件。 |
| 设置 → 开发环境 → 环境空间清理 | 分项查看和清理环境占用。要释放 Termux 下载缓存，请在卸载 AIDE 前操作。独立 Termux 的主目录和软件包、自选公共工作区、导出文件及已安装的应用可能继续保留。 |

<a id="source"></a>
## 从源码构建

| 源码 | 适用场景 |
| --- | --- |
| [main](https://github.com/ALKYH/AIDE/tree/main) · [v3.2.0](https://github.com/ALKYH/AIDE/tree/v3.2.0) | Android 独立工程，入口为 [Studio.kt](app/src/main/java/com/alky/aide/Studio.kt) |
| [port/ios-kmp](https://github.com/ALKYH/AIDE/tree/port/ios-kmp) · [ios-v3.2.0](https://github.com/ALKYH/AIDE/tree/ios-v3.2.0) | Android、KMP 共享层、SwiftUI 宿主和远程主机。按 [iOS 构建指南](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/iosApp/README.md) 准备 macOS 与 Xcode。 |

### 编译 Android 客户端

准备 JDK 25、Python 3.11+（可执行命令为 `python`）、Android SDK 37.2 和 Build Tools 37.0.0。设置 `ANDROID_HOME` 或在 `local.properties` 中填写 `sdk.dir`。工程使用 Gradle Wrapper 9.7.1 和 AGP 9.5.3。首次构建会获取并校验 Termux Bash 入口程序，缓存位于 Gradle 用户目录的 `aide-termux`。

```sh
git clone https://github.com/ALKYH/AIDE.git
cd AIDE
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/AIDE-debug.apk
```

Windows 使用 `.\gradlew.bat`。调试包通常与正式包签名不同，建议在单独的测试设备或模拟器上安装。

<details>
<summary>构建内置 Codex 的离线分发包</summary>

准备 NDK 28.2.13676358、Rust 1.99.1、Python 3.11 或以上版本，以及 CMake、Git、Perl 和 Make。Windows 还需 Visual C++ 构建工具，并将 `AIDE_MSYS2` 指向已安装 Make 和 Perl 的 MSYS2 根目录。

```sh
rustup target add --toolchain 1.99.1 aarch64-linux-android
./gradlew :app:assembleDebug -PwithCodex=true -PcodexAbis=arm64-v8a
```

Rust 构建脚本使用锁定的上游版本。已有 Codex 仓库可通过 `-PcodexSource=/path/to/codex` 复用。维护者可用 `native/package_codex.py` 生成分架构 ZIP 和 APK 信任的清单。[原生引擎源码与构建脚本](native)

</details>

## 参与开发

- **报告问题**　请附平台、系统版本、AIDE 版本、工程类型、操作步骤和预期结果。涉及构建时附上任务名和首条错误，提交前删去密钥、令牌与私有仓库凭据。
- **界面与性能**　[开发约定](AGENTS.md) · [界面性能记录](docs/ui-performance-audit.md) · [Codex 性能分析](docs/codex-android-performance.md) · [对话验收记录](docs/codex-chat-acceptance.md)
- **许可**　AIDE 原创代码采用 [Apache License 2.0](LICENSE)。署名及第三方组件见 [NOTICE](NOTICE)。随包提供的 Bash 遵循其[独立许可](app/src/main/assets/third-party/bash/COPYING)。
