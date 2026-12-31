<div align="center">

# AIDE

**手机上的 AI 工作台**

整理文档、修改代码、自动生成周报。<br>
在对话里交代任务，在工作区逐项核对改动。

[![Android 10+ 精简版](https://img.shields.io/badge/Android_10%2B-精简版_8.5_MiB-247449?style=flat-square&logo=android&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v3.7.0/AIDE-v3.7.0-lite.apk)
[![Android 10+ 全扩展版](https://img.shields.io/badge/Android_10%2B-全扩展版_167.9_MiB-215b66?style=flat-square&logo=android&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v3.7.0/AIDE-v3.7.0-full.apk)
[![iOS 16+ 开发预览](https://img.shields.io/badge/iOS_16%2B-开发预览_需重签-343941?style=flat-square&logo=apple&logoColor=white)](#iphone)
[![Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-526077?style=flat-square)](LICENSE)

[下载安装](#install) · [演示视频](#video) · [离线试用](#quickstart) · [连接模型](#assistant) · [文件与代码](#workspace) · [工作流](#automation) · [权限与隐私](#privacy) · [开发者](#source)

</div>

> 把这几份会议记录合成一份待办清单。相同事项只留一条，标明负责人和截止日期。缺信息的地方写「待确认」。保存成 `待办.md`，保留原件。

在 Android 文件管理器里把记录分享给 AIDE，选「添加到当前对话」。连接模型后，发送上面这段话。

助手处理资料时，你可以展开工具卡片看进度。完成后，点回复末尾的文件名检查写入的内容。每周都要做这件事？把这段对话[变成工作流](#automation)。

<p align="center">
  <img src="docs/images/android-355-guide.png" width="30%" alt="AIDE 首次引导中的主题和强调色设置">
  <img src="docs/images/android-355-report.png" width="30%" alt="对话内生成的出行清单进度报告和已修改文件入口">
  <img src="docs/images/android-355-workflow.png" width="30%" alt="工作区速览工作流的两张卡片均已执行完成">
</p>
<p align="center"><sub>Android 3.5.5 · 选择外观、生成第一份报告、查看工作流结果</sub></p>

<a id="video"></a>
<p align="center">
  <a href="https://github.com/ALKYH/AIDE/raw/refs/heads/main/docs/media/aide-intro.mp4?download=1">
    <img src="docs/images/aide-intro.jpg" width="800" alt="下载 AIDE 原版演示视频，了解如何在手机上从 GitHub 仓库构建 APK">
  </a>
</p>
<p align="center">
  <a href="https://github.com/ALKYH/AIDE/raw/refs/heads/main/docs/media/aide-intro.mp4?download=1"><b>下载原版演示视频</b></a> · 64 秒 · 1080p · 60 fps · MP4 · 20.6 MiB<br>
  <sub>视频记录了早期版本从 GitHub 仓库到 APK 的操作流程。新版已将构建入口移到<a href="#build">项目对话</a>。</sub>
</p>

<a id="install"></a>
## 先选一个版本

**第一次用，推荐 Android 精简版。** 两个版本都能编辑文件、管理 Git、使用本地助手和连接在线模型。区别在于扩展什么时候下载。

| Android 3.7.0 · Android 10 及以上 | 如何选择 |
| --- | --- |
| **[下载精简版 APK](https://github.com/ALKYH/AIDE/releases/download/v3.7.0/AIDE-v3.7.0-lite.apk)** · 8.5 MiB | 先试用，需要时再下载 Codex、CPython 或离线语音。 |
| **[下载全扩展版 APK](https://github.com/ALKYH/AIDE/releases/download/v3.7.0/AIDE-v3.7.0-full.apk)** · 167.9 MiB | 一次备好上述组件和普通话语音模型，首次用到时从安装包部署。 |

两版可相互覆盖安装，切回精简版会保留已部署的扩展。**全扩展版不含大语言模型**，使用 Native 或 Codex 仍需连接模型服务。只想试试文件处理，可以先离线体验。

[Android 发布说明](https://github.com/ALKYH/AIDE/releases/tag/v3.7.0) · [文件校验值](https://github.com/ALKYH/AIDE/releases/download/v3.7.0/SHA256SUMS.txt) · [iPhone 安装条件](#iphone)

<details>
<summary>设备兼容性、升级和签名核验</summary>

- 两个通用 APK 都支持 ARM64、ARMv7、x86_64 和 x86。Codex 需要 ARM64，CPython 支持 ARM64 和 x86_64，离线语音支持这四种架构。安装 CPython 时需要在系统安装器确认。
- 在「设置 → 关于 → 应用更新」手动检查，或选择每天、每周检查正式版。可限制为非计费网络。下载后，AIDE 会核验摘要和签名，再交给系统安装。
- **旧版用户请勿直接卸载。** 部分 2.0.1 至 2.2.0 安装包的签名为 `8e9f6a17…cbc36abd`，无法直接覆盖。卸载会清除应用数据，设备密钥库中的项目签名密钥可能无法恢复。请先备份项目、对话和配置。仍需原密钥时请保留原安装。

使用 Android SDK Build Tools 检查发布证书。

```sh
apksigner verify --print-certs AIDE-v3.7.0-lite.apk
```

发布证书 SHA-256 为 `f1a61ee8bab571e1e9d4c60dd77e181d21fd9f2a00d42ae52a9aaaed941cba0f`。核对安装包文件本身时，请使用发布页的 `SHA256SUMS.txt`。

</details>

<a id="quickstart"></a>
<a id="hello"></a>
## 第一次打开，试着生成一份报告

首次引导选「稍后设置」，保留**本地助手**。新安装的 Android 版会打开 Hello World 示例项目，里面有一份周末出行清单。这个例子无需模型密钥、Root 或额外工具。

1. 在「对话」发送 `/hello`。助手读取 `tasks.md`，统计进度，写入并回读 `report.md`。出现审批时先核对文件名和内容。
2. 点回复中的 `report.md`，核对完成比例和待办事项。
3. 到「工作区」打开 `tasks.md`，把「整理路线」前的 `[ ]` 改为 `[x]`，保存后再发一次 `/hello`。

| 第一次生成的 `report.md` | 第二次生成的 `report-2.md` |
| --- | --- |
| **已完成 2 / 4 项（50%）** | **已完成 3 / 4 项（75%）** |
| 待完成 · 整理路线、查看天气 | 待完成 · 查看天气 |

第一份报告仍在。想看它是怎么生成的，去「设置 → 任务记录」搜索 `report.md`。升级用户会保留原项目，也可以在项目根目录新建带有 Markdown 勾选项的 `tasks.md` 再试。

<p align="center">
  <img src="docs/images/android-355-approval.png" width="30%" alt="写入 report.md 前核对文件路径和完整内容">
  <img src="docs/images/android-355-receipt.png" width="30%" alt="展开工具卡片查看文件读取参数与报告原文">
  <img src="docs/images/android-355-file-diff.png" width="30%" alt="工作区内逐行高亮 report.md 新增的七行内容">
</p>
<p align="center"><sub>先核对写入内容，再展开回读结果，最后查看文件差异</sub></p>

<a id="assistant"></a>
## 连接你常用的模型

在「设置 → 模型服务」选在线引擎，填写服务地址、模型 ID 和密钥，测试连接后保存。需要助手读写文件、运行脚本时，请确认模型和服务都支持工具调用。

| 选择 | 适合做什么 | 需要准备 |
| --- | --- | --- |
| 本地助手 | 离线执行 `/hello`、`/python` 等已有指令 | 无需密钥，部分指令需要相应工具 |
| AIDE Native | 用自然语言整理资料、修改代码、分步调用工具 | 兼容 Chat Completions 的模型服务 |
| Codex Rust | 在任务中途补充要求、审查代码差异、从已有轮次分支 | ARM64 设备、Codex 引擎和兼容 Responses 的模型服务 |

**Codex 原生目标模式** · 从 3.7.0 起，精简版首次安装 Codex 时下载与全扩展版相同的 r2 引擎。已安装的 r1 仍可用。若想使用原生目标续跑，在「设置 → 模型服务」选择 Codex 并点「更新」。更新会先校验新引擎，再清理旧运行库，保留会话和项目。

在「模型服务」里可以设置**模型请求重试次数**。默认最多重试 5 次，间隔从 0.5 秒逐次翻倍到 8 秒。设为 0 可关闭。遇到限流时会参考服务端要求的等待时间。取消、鉴权失败或回复已经开始后不会自动重发，也不会自动重跑 Python 脚本。

点顶栏的历史图标，再点「最近对话」右上角的「＋」即可新建对话。当前线程的「⋯」保留可用的分支和压缩操作。

先用**计划模式**确认步骤，准备好再切到**执行模式**。输入框的「＋」可以引用文件、编辑器选区或附件，输入 `/` 可以搜索操作。下面的自然语言示例适用于已连接模型的 Android 版。

<p align="center">
  <img src="docs/images/android-355-actions.png" width="30%" alt="输入框加号菜单里的附件、项目文件与工作区选择入口">
  <img src="docs/images/android-355-tools.png" width="30%" alt="深色模式下的工具菜单，含预览、构建项目和 Kotlin 构建并运行">
  <img src="docs/images/android-355-history.png" width="30%" alt="最近对话列表中的工作流、报告对话和右上角新建按钮">
</p>
<p align="center"><sub>从「＋」引用材料或选择工具，在「最近对话」继续上次的任务</sub></p>

<a id="workspace"></a>
## 选好这次要处理的文件

顶栏右侧可以切换**全局**和**项目**。两种模式各自保留对话、草稿和工作流。

<a id="global"></a>
### 整理散落在手机里的资料

> 对照上周的待办和今天的会议纪要，只更新有明确进展的条目。两份记录说法不一致的地方，列出来让我确认。

- **只用一次** · 从其他应用分享材料，或点「＋ → 添加附件」。每条消息最多 4 个文件。常规上传合计 8 MiB。选「添加到当前对话」会先放进草稿，确认后再发送。
- **经常一起用** · 切到全局模式，在「工作区 → 变更监控」点监控文件旁的「＋」，跨目录勾选文件。加入监控只记录位置。需要引用时，再选择文件加入对话。
- **想知道谁改了哪一行** · 按文件、对话或时间线查看变更，打开差异和逐行归属。全局模式只记录经 AIDE 文件接口核验的修改，不会扫描整台手机的改动。

[了解全局工作区和变更监控](docs/incremental-workspace.md)

**分析较大的文件** · 选择 APK 后，AIDE 会把它暂存在应用私有缓存。开启文件读取和产物检查后，本地静态检查一次最多处理 512 MiB，不把整个 APK 编码发给模型。需要编写脚本时，CPython 文件桥接 v3 可按需读取合计不超过 32 MiB 的附件。文件名、检查结果和工具返回的内容仍可能发送给模型。

### 在手机上改代码，逐段决定是否接受

> 解释选中函数为什么会重复请求。给出最小修改，保留现有接口，再运行相关测试，列出仍未验证的情况。

切到项目模式，点顶栏项目名新建项目，或选择「克隆 Git 仓库」并输入 HTTPS 地址或 `owner/repo`。

1. 在目录树打开文件，选中代码点「问助手」。右下角的半屏助手可以边看代码边交流。
2. 在编辑器内查看红绿差异，逐段接受或拒绝。需要行内补全时，在「⋯ → 行内补全」开启，右滑接受，左滑忽略。
3. 在 Git 变更里按文件暂存，检查后再提交。点提交图中的记录查看详情，长按管理分支或标签。也可以管理远程、合并分支和储藏修改。

<p align="center">
  <img src="docs/images/android-355-directory.png" width="30%" alt="深色项目目录面板中展示三个 Markdown 文件与 Git 入口">
  <img src="docs/images/android-355-editor.png" width="30%" alt="工作区内打开 Hello World 项目说明文件">
  <img src="docs/images/android-355-assistant.png" width="30%" alt="工作区半屏助手保留当前文件和刚才生成的报告">
</p>
<p align="center"><sub>打开项目目录，编辑文件，随时唤起半屏助手</sub></p>

<a id="build"></a>
<details>
<summary>运行项目、构建 APK 和连接开发主机</summary>

在项目对话里发送命令。运行外部项目的脚本前，请先检查仓库内容。

| 任务 | 入口 |
| --- | --- |
| 预览网页 | 保存后发送 `/preview index.html`。静态预览不执行脚本。 |
| 运行 Kotlin 应用 | 在「设置 → 开发环境 → Termux」配置外部 Termux、JDK、SDK 和命令权限，再用 `/kotlin-run` 构建、签名并申请安装。 |
| 构建和测试仓库 | `/gradle` 选择任务，`/test` 运行测试，`/test-results` 查看报告。 |
| 检查和导出产物 | `/release-check` 检查配置和最近结果，`/artifacts` 查找、导出或安装 APK。 |
| 自定义工具链 | 用 `/scheme` 让助手设计方案。核对并保存后，再发 `/build` 执行。 |
| 修改已有 APK | 对自己拥有或获授权的应用，导入独立 APK，按需部署 JADX 和 Apktool，编辑资源或 Smali，再回编译和签名。 |

全扩展版也需要另行准备外部 Termux 和项目依赖。如果已有开发主机，可从「设置 → 运行环境 → 远程工作区」连接自己的 HTTPS 服务。远端文件不会自动同步到手机，终端需要单独授权。

[GitHub 与 Gradle](docs/github-gradle.md) · [工具链方案](docs/toolchain-scheme.md) · [内置 Bash](docs/termux-bash.md) · [远程工作区](docs/runtime.md) · [设备权限](docs/device-capabilities.md)

</details>

<a id="resume"></a>
## 长任务中断后，接着做

> 把几个月的订单分批汇总，先保存为 monthly.csv，再根据这份文件生成 report.md。每一批先核对数量，已经处理的月份不要重复导入。

在普通在线对话中，Native 和 Codex 会记录工具回执和实际写入情况。任务很长时，AIDE 会收短较早的输出，保留当前目标、近期工具调用和用户补充。可以中途补充要求，也可以在「设置 → 任务记录」暂停。

1. 如果应用被系统终止，回到同一项目，在「设置 → 任务记录」打开中断的对话，点**从断点继续**。
2. 核对未收到结果的操作，点**恢复到草稿**。按需重新选择附件，在草稿末尾补充要求，确认后再发送。
3. 助手会使用当前模型和权限检查已有结果。对发送、安装或其他外部操作，先核对实际状态。不同参数可能产生相同效果，自动去重无法覆盖所有情况。

明确指定输出文件时，AIDE 会检查是否收到写入回执。对明确要求检查的 APK，能核对应用名、桌面入口和独立服务标签等信息。缺少证据会提示助手复核，仍未通过时保留为未完成。静态检查不能代替安装和运行测试。

[查看恢复范围和验证记录](docs/long-task-recovery.md)

<a id="automation"></a>
<a id="android-工作流"></a>
## 把一次对话变成每周的工作流

> 把刚才整理会议记录的步骤做成工作流。先合并重复事项，再检查负责人和截止日期。缺信息就列出问题，信息齐全就生成周报草稿，最后对照原文复核一次。

在整理纪要的对话里，用执行模式发送这段话，点工具卡片里的「查看工作流」。**新流程默认不会自动运行。**

1. **检查步骤。** 每张任务卡片是一条提示词。拖动调整顺序，点右下角「＋」添加卡片或条件。条件可按文字匹配或模型判断分支，也能嵌套循环。
2. **手动跑一遍。** 点「运行」看每张卡片的进度。点已执行的卡片回到关联对话，查看输入、工具结果和最终输出。
3. **选一种触发方式。** 点「触发」，选每周五处理指定的项目文件，或在从其他应用分享纪要时手动选择这个工作流。普通项目还支持文件和 Git 变更触发。

<p align="center">
  <img src="docs/images/android-355-triggers.png" width="35%" alt="选择手动、定时、分享、文件、对话、Git、设备或外部触发">
  <img src="docs/images/android-355-schedule.png" width="35%" alt="定时面板中选择每天上午九点并预览下一次执行时间">
</p>
<p align="center"><sub>每个流程单独设置触发方式，保存前可预览下次运行时间</sub></p>

工作流在卡片边界保存进度。点**从断点继续**可沿用已判定的分支和循环位置。若某一步尚未收到回执，先核对实际结果，再选择重新请求该步或补录结果。只有确定要重新执行全部卡片时才选**从头运行**。

在线后台任务需要已保存的模型凭据，并沿用工具权限和审批规则。如需确认，可从通知返回。系统省电和网络状况可能推迟运行。修改步骤或更换关联对话后，需要重新开启触发。

[查看触发器、定时规则和后台限制](docs/automation.md) · [工作流测试记录](docs/workflow-live-e2e.md)

<a id="skills-memory"></a>
### 哪些经验值得留下？

| 想复用什么 | 用什么 | 示例 |
| --- | --- | --- |
| 个人偏好 | **记忆** | “我的周报用中文写，先列风险。” 开启后可跨项目使用，也可以编辑或删除。 |
| 一套做事方法 | **技能** | 导入并启用 [周报技能](docs/examples/weekly-notes/SKILL.md)，发送 `/weekly-notes 整理这些会议记录`。也可允许助手维护技能。 |
| 可重复验证的计算 | **Python 工具** | 请助手创建订单合计工具，用两行样例试算。检查源码和结果后，保存为当前项目的工具。 |
| 有顺序和条件的多步任务 | **工作流** | 每周运行一次，遇到缺项先提问，资料齐全再出稿。 |

<a id="python-tools"></a>
<details>
<summary>处理 Excel、PDF 或 HTML，怎样配置 Python？</summary>

小脚本可用内置 MicroPython。需要更多标准库或读取表格时，打开「设置 → Python 沙箱 → 扩展管理」，安装同签名的 CPython，按需启用 openpyxl、pypdf 或 Beautiful Soup。回到 Python 沙箱，选择「自动」或「CPython」，运行隔离环境自检。无需 Termux 或 Root。

把文件作为附件加入对话，在开启 Python 权限的执行模式试试这条请求。

> 用 Python 核对附件里的订单表，按「数量 × 单价」重算每行小计。把金额不一致和缺字段的行另存为 `核对结果.xlsx`，再读回来核对行数。不要改原表。

脚本可以从 `/input` 读取本轮附件副本。项目文件按授权范围访问，保存时仍会检查文件版本。自建工具可在「设置 → 工具与扩展」检查源码、测试、启停或导入。只安装你信任的脚本。

[安装 CPython](python-runtime/README.md) · [文件路径和限额](docs/python-files.md) · [项目工具包](docs/runtime.md#python-工具包) · [真实模型测试记录](docs/agent-live-e2e.md)

</details>

<a id="skydive"></a>
<a id="phone-use"></a>
<details>
<summary>需要跨应用操作？试试 Android 实验功能 phone-use</summary>

在「设置 → phone-use」检查无障碍服务和屏幕权限。连接 Native 或 Codex 后，先试一句「打开时钟，查看当前有哪些闹钟，不做修改」。可以从对话工具卡片查看进度，从通知或浮窗停止任务。

- **主屏**可以读取可访问控件、点击、输入和滚动。自绘界面或受保护页面可能无法读取。
- **虚拟屏**需要 Android 14 及以上、AIDE 无障碍服务、Shizuku 或 Root，以及支持独立焦点的设备。可从卡片预览和接管。启动失败时不会自动转到主屏。

两块屏幕共享账号和应用数据。模型可能收到控件文字、位置和按需获取的画面，请避开密码、支付和私密页面。

[手机操作和设备限制](docs/skydive-device.md)

</details>

<a id="settings"></a>
<a id="privacy"></a>
## 权限、隐私与撤销

**先选工作范围，再决定审批方式。** 「设置 → 工具与扩展 → 工具授权」决定哪些工具可用，「工具安全审查」进一步限制路径和命令。第一次处理重要文件，建议选「限制访问」，先用副本试跑。

<p align="center">
  <img src="docs/images/android-355-grants.png" width="35%" alt="工具授权页面按文件读取、文件修改、Python 沙箱和 Git 检查等分组">
  <img src="docs/images/android-355-review.png" width="35%" alt="工具安全审查中的默认执行权限、外部 Termux 和内置 Bash 开关">
</p>
<p align="center"><sub>在「工具授权」选择可用工具，在「工具安全审查」决定何时询问</sub></p>

| 你关心的问题 | 在哪里看 |
| --- | --- |
| 助手能直接改文件吗？ | 「限制访问」会在修改等操作前询问。「自动审批」按本机规则判断，拿不准时询问。「完全访问」会跳过当前会话中已启用工具的审批，仍受禁止规则和系统权限约束。 |
| 模型拿到了什么？ | 「设置 → 上下文」可按段查看当前对话最后一次保留的请求。缓存可能包含隐私，可关闭「保留最后请求」并清除缓存。记忆默认关闭，启用的记忆可能随请求发送。 |
| 能撤销哪些改动？ | 「设置 → 任务记录」按路径、对话轮次或工作流查找可撤销的文件写入。项目快照独立于 Git。发现外部修改冲突时停止覆盖。恢复文件不能撤回 Git 提交、应用安装或外部服务上的操作。 |

> [!IMPORTANT]
> **输入内容也可能在点发送之前交给模型。** 在线输入联想可能发送草稿和近期对话片段，编辑器行内补全可能发送文件名和光标附近的代码。处理保密资料前，请分别检查「设置 → 模型服务 → 输入联想」和编辑器「⋯ → 行内补全」。

[任务记录与撤销范围](docs/architecture.md) · [工具和审批边界](docs/tool-families.md)

<details>
<summary>对话里还有哪些顺手的操作？</summary>

- **专注阅读** · 点左上角 AIDE 进入 Zen 模式，再点一次或使用系统返回退出。点回复下方「⋯」复制原始 Markdown 或查看本轮用时。
- **临时补充要求** · 支持补充的 Codex 轮次可以直接点「补充」。想留到下一轮，长按发送键并拖到队列插入位置。队列只在当前应用进程内保留。
- **管理长任务** · 用 `/goal` 说明验收条件，用 `/compact` 压缩上下文。向左拉开对话右侧滚动条，查看整段对话和单轮用量。模型未返回用量时，部分数值为估算。
- **调整外观** · 「设置 → 个性化」可切换液态玻璃、MD3 和经典 MD，调整配色、触感与 Token 流。「设置 → 语言」支持简体中文、English 和跟随系统。

</details>

<details>
<summary>查看深色模式下的液态玻璃底栏拖动过程</summary>

<p align="center">
  <img src="docs/images/android-355-dock-1.png" width="30%" alt="手指从对话图标向左拖动，底栏玻璃透镜开始拉伸">
  <img src="docs/images/android-355-dock-2.png" width="30%" alt="玻璃透镜移动到工作流图标上方">
  <img src="docs/images/android-355-dock-3.png" width="30%" alt="玻璃透镜继续向左滑到工作区图标附近">
</p>
<p align="center"><sub>同一次拖动中的三帧 · 从对话滑过工作流，移向工作区</sub></p>

</details>

<a id="iphone"></a>
## iPhone 开发预览

**[下载 iOS 3.5.2 ARM64 IPA](https://github.com/ALKYH/AIDE/releases/download/v3.5.2/AIDE-v3.5.2-ios-arm64-resign.ipa)** · iOS 16 及以上。安装前必须使用自己的 Apple 开发证书和匹配的描述文件重新签名，也可以通过 Xcode 运行。

iPhone 版可以编辑本机文本、选中代码提问、直接连接模型。需要 Git、构建或交互式终端时，请连接自己的开发主机。远程操作针对主机工作树，本机文件不会自动上传，构建产物留在主机。上文的 Android 扩展、工作流和手机操作不适用于此预览版。

[iOS 安装指南](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/iosApp/README.md) · [重签前校验](https://github.com/ALKYH/AIDE/releases/download/v3.5.2/SHA256SUMS.txt) · [远程工作区服务](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/remote/README.md)

<p align="center">
  <img src="docs/images/ios-352-chat.png" width="30%" alt="iPhone 对话首页的模型服务和远程工作区入口">
  <img src="docs/images/ios-352-editor.png" width="30%" alt="iPhone 编辑器中打开的 Main.kt 示例">
  <img src="docs/images/ios-352-permissions.png" width="30%" alt="iPhone 助手权限与数据页面中的工具授权和草稿管理">
</p>
<p align="center"><sub>iOS 3.5.2 · <a href="https://github.com/ALKYH/AIDE/actions/runs/52728980350">iPhone 模拟器截图</a> · 对话、代码编辑和工具授权</sub></p>

<a id="source"></a>
## 开发与反馈

遇到问题，可以[提交 Issue](https://github.com/ALKYH/AIDE/issues/new)。请附上设备、系统和 AIDE 版本、使用的引擎、操作步骤、预期结果和实际表现。构建问题请附任务名和第一条错误。分享截图或日志前，请遮住密钥、私人对话和仓库凭据。

<details>
<summary>从源码构建 Android 客户端</summary>

| 源码 | 适用场景 |
| --- | --- |
| [main](https://github.com/ALKYH/AIDE/tree/main) · [v3.7.0](https://github.com/ALKYH/AIDE/tree/v3.7.0) | Android 主工程，包含 [engine-core](engine-core)，应用入口为 [Studio.kt](app/src/main/java/com/alky/aide/Studio.kt) |
| [port/ios-kmp](https://github.com/ALKYH/AIDE/tree/port/ios-kmp) | Android、KMP 共享层、SwiftUI 宿主和远程主机。按 [iOS 构建指南](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/iosApp/README.md) 准备 macOS 与 Xcode。 |

准备 JDK 25、Python 3.11+（可执行命令为 `python`）、Android SDK 37.2 和 Build Tools 37.0.0。设置 `ANDROID_HOME` 或在 `local.properties` 中填写 `sdk.dir`。工程使用 Gradle Wrapper 9.7.1 和 AGP 9.5.3。首次构建会获取并校验 Termux Bash 入口程序，缓存位于 Gradle 用户目录的 `aide-termux`。

```sh
git clone https://github.com/ALKYH/AIDE.git
cd AIDE
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/AIDE-debug.apk

# 构建通用精简版并检查 DEX 与原生库
./gradlew :app:assembleRelease
python native/verify_release.py
```

全扩展版在签名前用 `python native/offline_assets.py app/build/outputs/apk/release/AIDE-release.apk components/ full-unsigned.apk` 添加离线组件。文件名和固定摘要见 [打包脚本](native/offline_assets.py)。组件来源为 [Codex r2 和 Vosk](https://github.com/ALKYH/AIDE/releases/tag/v3.5.2)、[CPython](https://github.com/ALKYH/AIDE/releases/tag/python-3.13.16-3) 与 [普通话模型](https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip)。将 CPython 的 APK 按脚本要求改名为 `python-3.13.16-3-架构.apk`。最后用 zipalign 对齐再签名。

使用 `python native/package_vosk.py vosk-android-0.3.75.aar out` 可从 [Vosk 官方 AAR](https://repo.maven.apache.org/maven2/com/alphacephei/vosk-android/0.3.75/vosk-android-0.3.75.aar) 生成四份离线语音引擎 ZIP。脚本会校验 AAR，客户端会在加载前校验设备对应的原生库。

Windows 使用 `.\gradlew.bat`。调试包通常与正式包签名不同，建议在单独的测试设备或模拟器上安装。

</details>

<details>
<summary>从源码构建内置 Codex 的调试包</summary>

准备 NDK 28.2.13676358、Rust 1.99.1、Python 3.11 或以上版本，以及 CMake、Git、Perl 和 Make。Windows 还需 Visual C++ 构建工具，并将 `AIDE_MSYS2` 指向已安装 Make 和 Perl 的 MSYS2 根目录。

```sh
rustup target add --toolchain 1.99.1 aarch64-linux-android
./gradlew :app:assembleDebug -PwithCodex=true -PcodexAbis=arm64-v8a
```

Rust 构建脚本使用锁定的上游版本。已有 Codex 仓库可通过 `-PcodexSource=/path/to/codex` 复用。维护者可用 `native/package_codex.py` 生成分架构 ZIP 和 APK 信任的清单。[原生引擎源码与构建脚本](native)

</details>

[开发约定](AGENTS.md) · [Android CI](.github/workflows/android.yml) · [发布校验](.github/workflows/release.yml) · [界面性能](docs/ui-performance-audit.md) · [Codex 性能](docs/codex-android-performance.md)

由 [ALKYH](https://github.com/ALKYH) 和 AIDE 贡献者开发。原创代码采用 [Apache License 2.0](LICENSE)。第三方组件和署名见 [NOTICE](NOTICE)。随包分发的 Bash 遵循[独立许可](app/src/main/assets/third-party/bash/COPYING)，可下载[对应源码](https://github.com/ALKYH/AIDE/releases/download/v3.7.0/AIDE-Termux-Bash-5.3.20-sources.zip)。
