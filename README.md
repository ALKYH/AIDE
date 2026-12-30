<div align="center">

# AIDE

**在手机上处理文件、编写代码，把重复任务交给工作流。**

[![Android 10+ 精简版](https://img.shields.io/badge/Android_10%2B-3.5.4_精简版-247449?style=flat-square&logo=android&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v3.5.4/AIDE-v3.5.4-lite.apk)
[![Android 10+ 全扩展版](https://img.shields.io/badge/Android_10%2B-3.5.4_全扩展版-215b66?style=flat-square&logo=android&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v3.5.4/AIDE-v3.5.4-full.apk)
[![iOS 16+ 下载需重签的 IPA](https://img.shields.io/badge/iOS_16%2B-3.5.2_IPA_需重签-343941?style=flat-square&logo=apple&logoColor=white)](https://github.com/ALKYH/AIDE/releases/download/v3.5.2/AIDE-v3.5.2-ios-arm64-resign.ipa)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-6745B9?style=flat-square&logo=kotlin&logoColor=white)](https://github.com/ALKYH/AIDE/tree/port/ios-kmp/shared)
![Miuix](https://img.shields.io/badge/UI-Miuix-35628a?style=flat-square)
[![Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-526077?style=flat-square)](LICENSE)

[下载安装](#install) · [离线试用](#quickstart) · [对话](#assistant) · [文件与 Git](#workspace) · [全局模式](#global) · [Python](#python-tools) · [自动化](#android-工作流) · [构建](#build) · [phone-use](#phone-use) · [iOS](#iphone) · [编译源码](#source)

</div>

## 3.5.4 有什么新变化

- 点击对话左上角 **AIDE** 进入 Zen 模式，收起导航、项目切换和时间线。再次点击或使用系统返回退出。Token 流默认开启，保留已保存的开关，Zen 模式下暂停显示。
- 一轮回复下方的 **⋯** 可以复制原始 Markdown，查看含工具调用和等待时间的本轮用时。历史列表显示距上次互动的时间，新建、分支和压缩收进当前线程菜单。
- 全局工作区左上角支持点按或横拖切换文件与变更监控。点已选中的文件图标或向下拖动可以打开目录。
- 引导页提供组件入口。默认执行权限在设置中修改，对话内的临时选择随线程切换重置。完全访问仍需单独确认。
- 允许助手维护技能后，Native 和 Codex 能从已验证的重复任务中提炼方法。长期偏好由「设置 → 上下文 → 记忆」控制，持久记忆默认关闭。
- 「设置 → 关于 → 应用更新」可手动检查 GitHub 正式版，或在应用使用期间每天、每周自动检查。可关闭或限制为非计费网络。下载由用户发起，校验摘要和签名后交给系统安装。

Android 提供两个通用 APK。两版使用相同的包名、版本号、代码和发布签名，可以相互覆盖安装，无需先卸载。切换到精简版不会自动清除已部署的扩展。

| 版本 | 适合谁 | 扩展获取方式 |
| --- | --- | --- |
| [精简版](https://github.com/ALKYH/AIDE/releases/download/v3.5.4/AIDE-v3.5.4-lite.apk) | 想节省空间、主要使用 Native 的用户 | Codex、CPython 和离线语音按需下载 |
| [全扩展版](https://github.com/ALKYH/AIDE/releases/download/v3.5.4/AIDE-v3.5.4-full.apk) | 希望提前备好组件、网络不稳定的用户 | 随包提供 Codex、CPython、Vosk 引擎与普通话模型。首次使用对应入口从本地部署 |

两个 APK 均适配 ARM64、ARMv7、x86_64 和 x86。Codex 运行库仅支持 ARM64，CPython 支持 ARM64 和 x86_64，安装组件时需要系统确认。离线语音支持全部四种架构。模型对话仍需配置可用的模型服务。外部 Termux、Android SDK 和 Gradle 依赖按项目另行准备。

- [工具协议](docs/tool-families.md) 将原有 45 个工具归入最多 12 个模型入口，按当前权限和运行环境筛选。审批与调用记录仍按具体操作区分。
- 修复 Termux 冷启动时构建、测试和包查询失败的问题。沙箱会等待画中画布局稳定，修复输入框失焦和坐标越界。已有沙箱需重新构建。
- [Android CI](.github/workflows/android.yml) 运行单元测试并构建通用基础包。正式 APK 在维护者本机签名。[发布校验](.github/workflows/release.yml) 核对两版签名、版本、ABI、程序内容和扩展摘要。

### 3.5 系列功能

在 Android 上，可以从相册、浏览器或文件管理器分享材料给 AIDE，在对话里生成一份报告，再把整理步骤保存为工作流。想知道哪一步写入了报告，打开「任务记录」搜索报告路径即可。

Native、Codex 和后台工作流共用工具定义与审批规则。执行前检查工具、运行环境和文件授权，保存前核对原件版本。每个工作流、对话轮次和工具调用都有对应记录，可以从一次写入追溯到发起它的对话。

| Android 入口 | 可以做什么 |
| --- | --- |
| [设置 → 任务记录](docs/architecture.md) | 按路径、工作流名或工具 ID 搜索。查看对话轮次和工具的关联，暂停、停止或撤销符合条件的写入。 |
| [设置 → 运行环境](docs/runtime.md) | 检查 Python、Codex、终端和设备服务，或连接自己的开发主机。 |
| [设置 → 工具与扩展 → 工具目录](docs/runtime.md#python-工具包) | 查看工具参数、运行依赖和权限，导入、测试或回退项目工具包。 |
| [工作流 → 触发](docs/automation.md) | 让流程按时间、分享、文件、Git、对话、设备或外部事件执行。 |
| [设置 → 语言](docs/i18n.md) | 选择跟随系统、简体中文或 English。已有对话、项目文件和提示词保留原文。 |

上述更新适用于 Android。iOS 3.5.2 仍是开发预览，提供本机编辑、模型对话和远程工作区。[查看 iPhone 的使用条件](#iphone)

<a id="install"></a>
## 安装与升级

- **Android 10 及以上**　下载 [精简版](https://github.com/ALKYH/AIDE/releases/download/v3.5.4/AIDE-v3.5.4-lite.apk) 或 [全扩展版](https://github.com/ALKYH/AIDE/releases/download/v3.5.4/AIDE-v3.5.4-full.apk)（3.5.4，构建号 24）。无需选择 CPU 架构。
- **iPhone，iOS 16 及以上**　下载 [ARM64 IPA](https://github.com/ALKYH/AIDE/releases/download/v3.5.2/AIDE-v3.5.2-ios-arm64-resign.ipa)（构建号 14）。**安装前必须用自己的 Apple 开发签名和匹配的描述文件重签**，也可在 Xcode 中直接运行。[iOS 安装指南](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/iosApp/README.md)
- **校验下载**　[Android 发布说明](https://github.com/ALKYH/AIDE/releases/tag/v3.5.4) · [Android SHA-256](https://github.com/ALKYH/AIDE/releases/download/v3.5.4/SHA256SUMS.txt) · [Termux Bash 对应源码](https://github.com/ALKYH/AIDE/releases/download/v3.5.4/AIDE-Termux-Bash-5.3.20-sources.zip) · [iOS 3.5.2 重签前核验](https://github.com/ALKYH/AIDE/releases/download/v3.5.2/SHA256SUMS.txt)。

> [!WARNING]
> **覆盖升级前，核对已安装应用和新 APK 的签名证书。** 早期下载的 2.0.1 至 2.2.0 若使用 `8e9f6a17…cbc36abd` 证书，无法直接覆盖安装。卸载前请备份项目、配置、对话和重要文件。卸载会清除应用数据，设备密钥库中的项目签名密钥可能无法恢复。仍依赖原密钥时请保留原安装。

<details>
<summary>核验 AIDE 自身的 Android 发布证书</summary>

使用 Android SDK Build Tools 中的 `apksigner` 查看证书。

```sh
apksigner verify --print-certs AIDE-v3.5.4-lite.apk
```

发布证书 SHA-256 为 `f1a61ee8bab571e1e9d4c60dd77e181d21fd9f2a00d42ae52a9aaaed941cba0f`。这个值用于比对签名身份。校验 APK 文件本身时，请对照发布页里的 `SHA256SUMS.txt`。

</details>

<a id="quickstart"></a>
<a id="hello"></a>
## 先试一次离线任务 · Android

首次启动选「稍后设置」，保留本地助手。Hello World 自带 `tasks.md`，无需模型密钥、Root 或外部工具链。升级时沿用已有项目。

1. 在「对话」发送 `/hello`。助手会读取清单，写入并回读 `report.md`。如出现审批，先核对路径和内容。
2. 在「工作区」修改 `tasks.md` 的勾选状态并保存。再次发送 `/hello`，新报告会另存为 `report-2.md`，首份报告保留。
3. 打开「设置 → 任务记录」，搜索 `report.md`，查看对应的执行步骤和文件变更。

也可以点顶栏项目名，新建「通用」项目。发送 `写入 notes.txt：周末买咖啡`，再发送「读取 notes.txt」检查结果。要改网页、编译 Kotlin 或克隆仓库，可直接跳到[构建与调试](#build)。

<a id="assistant"></a>
## 模型、对话与权限 · Android

在「设置 → 模型服务」选择后端并保存。需要工具调用时，服务和模型都要支持对应接口。

| 后端 | 适合的任务 | 运行条件 |
| --- | --- | --- |
| 本地助手 | 已支持的离线指令、读写文件、运行 Python 和项目任务 | 无需模型密钥。编译仍需对应工具链。 |
| AIDE Native | 自由对话、资料整理、编程和多步工具调用 | 兼容 Chat Completions 的服务。 |
| Codex Rust | 执行中补充要求、审查差异、续接会话和创建分支 | ARM64 Android 与兼容 Responses 的服务。引擎在本机运行，推理由配置的模型服务提供。 |

全扩展版首次使用 Codex 时按[离线清单](app/src/main/assets/codex-goals.json)部署 r2 引擎。精简版首次使用时按需下载，原站失败后尝试镜像。也可导入匹配的离线 ZIP。应用会根据[内置清单](app/src/main/assets/codex-engines.json)校验引擎。[引擎发行包](https://github.com/ALKYH/AIDE/releases/tag/codex-engine-ae78265f-r1)

> [!IMPORTANT]
> 在线输入联想可能在发送前将短草稿与近期对话片段交给模型。可在「设置 → 模型服务 → 输入联想」关闭。点灰字会清除建议并进入输入，点右侧回车图标才会填入。编辑器的行内补全另有开关。

### 发起和跟进任务

- **引用资料**　点输入框「＋」选择文件、选区或附件，输入 `/` 搜索操作。点模型图标调整推理强度。空草稿时长按输入按钮可听写，识别后手动发送。
- **选择模式**　可先用计划模式讨论，再切到执行。发送 `/goal 核对运行步骤，执行测试并列出失败项` 可设定验收条件和可选 Token 预算。遇到阻塞、重复进度或预算耗尽会暂停，正在处理的请求可能超过预算。
- **补充或排队**　支持补充的 Codex 轮次可点「补充」。输入新消息后长按发送键，拖到队列中的插入光标再松手。点已有消息编辑，长按排序，左滑删除。队列仅在本次应用进程内保留。
- **查看结果**　工具开始执行时出现卡片，点开查看参数和输出。合并组超过 5 项时自动收起，保留最新一项。点回复末尾的文件查看本轮红绿差异。
- **整理长对话**　在当前线程的菜单中选择压缩，或发送 `/compact`。绑定的 Codex 会话优先调用原生压缩，Native 在线摘要可能产生费用。压缩保留本机原消息。

### 哪些操作要确认

「设置 → 助手权限」控制工具是否开放。「工具安全审查」可限制工具、路径和命令。普通非敏感读取在默认规则下免确认。敏感文件、逐次审批和禁止规则单独生效。

| 执行权限 | 行为 |
| --- | --- |
| 限制访问 | 修改、构建和其他需授权的操作先询问。 |
| 自动审批 | 通过本机规则检查的操作可直接执行，无法判断时请求确认。 |
| 完全访问 | 会话内已启用的工具免审批，仍受禁用规则和系统权限约束。开启前请核对目录与工具范围。 |

<a id="skills-memory"></a>
### 上下文、技能和记忆

- **请求内容**　在「设置 → 上下文」按段检查当前对话最后一次请求的系统提示、工具、技能、记忆、历史和附件。请求缓存可能含私密数据，可关闭「保留最后请求」并清除缓存。服务端未返回的内部上下文不可见。
- **用量**　把对话右侧滚动条向左拉开，查看整段对话和单轮 Token 分布。缓存命中计入输入，推理计入输出。缺少用量回执时，Native 仅估算文本和工具定义。
- **技能**　导入 [SKILL.md 示例](docs/examples/weekly-notes/SKILL.md)，核对后启用。发送 `/weekly-notes 整理这些会议记录`，或在执行模式请助手维护技能。导入技能不会安装脚本或授予系统权限。
- **记忆**　默认关闭。启用后在不同项目间共享，已启用的内容可随请求发送给当前模型。自动整理可独立开关。请勿存入密钥和密码。删除本机记录无法撤回已发送的内容。

<a id="workspace"></a>
## 项目、编辑器与 Git

顶栏右侧图标可切换「项目 / 全局」。维护仓库用项目模式，整理分散在不同目录的材料用全局模式。两边各自保留对话、草稿和工作流。

| 入口 | 操作 |
| --- | --- |
| 文件 / Git | 点工作区左上角查看目录树或变更列表，向下展开完整页面。长按条目或点「⋯」操作。 |
| 编辑器 | 查找替换、跳行、撤销和重做。选中代码让助手解释、修改或重构，在编辑器内逐段接受或拒绝差异。右下角可打开半屏助手。 |
| 行内补全 | 「⋯ → 行内补全」默认关闭。启用后会向在线模型发送文件名和光标附近代码。右滑接受，左滑忽略。多行建议可逐行接受。 |
| Git 变更 | 点文件直接看差异，按文件暂存或取消暂存。提交前在「设置 → 开发环境 → Git 身份」填写提交人。 |
| 提交图、分支与远程 | 点提交看详情，长按创建分支或标签。可管理远程、合并、推送与储藏。拉取仅支持快进。Codex 可用 `/review --staged` 审查暂存内容。 |

<a id="global"></a>
## 全局模式与变更监控

全局模式没有固定项目目录。可在文件页浏览、筛选、收藏、复制、移动和重命名，或通过系统选择器授权文件夹。设置中的 Shizuku / Root 目录提权提供单独的只读浏览入口。

1. 在「工作区 → 变更监控」点监控文件旁的「＋」，跨目录勾选纪要和待办。添加只记录位置，不发送正文。
2. 选择要加入对话的文件，或从「＋ → 从工作区选择」加入草稿。工作区助手按当前目录和明确引用的文件限定范围，普通对话不会自动继承浏览位置。
3. 让助手根据纪要补充待办。回到变更页，按文件、对话或时间线核对写入，查看逐行归属或尝试撤销。

**如何撤销**　在「设置 → 任务记录」按工具、对话轮次或整次工作流查看可撤销项。项目模式使用独立于仓库分支和暂存区的私有快照，全局模式记录经 AIDE 文件接口核验的主动修改。发现外部冲突时会停止覆盖。终端命令、Git 提交、安装应用及第三方服务操作不随文件恢复。[任务与文件边界](docs/architecture.md) · [全局工作区](docs/incremental-workspace.md)

### 分享和附件

从其他应用分享文件、图片、文字或链接到 AIDE。选「添加到当前对话」只会放入草稿。也可选择匹配的工作流，确认后把附件交给首张提示词卡片。外来文本和网址在工作流中作为 `share.txt` 传入。GitHub 仓库链接仍走仓库导入入口。

「＋ → 添加附件」使用系统选择器，每条消息最多 4 个文件，合计 8 MiB。临时引用的文件夹只允许列出、搜索和读取。通过在线模型处理附件时，先核对需要发送的内容。

<a id="python-tools"></a>
## Python 与项目工具

主应用自带 MicroPython 和 ulab。要使用标准库、动态路径或处理 Excel、PDF、HTML，可在「设置 → Python 沙箱 → 扩展管理」安装 [CPython 3.13.16-3](https://github.com/ALKYH/AIDE/releases/tag/python-3.13.16-3)，按需添加共享库。组件需与主应用同签名，支持 ARM64 和 x86_64，无需 Termux 或 Root。安装后选择「自动」或「CPython」并执行自检。[安装与更新](python-runtime/README.md)

在本地助手发送 `/python import sys; print(sys.version)` 查看解释器。装好 CPython 后，向草稿添加文件，试试下面这条多行消息。它只读取附件名和大小，生成新清单，不覆盖已有文件。

~~~text
/python from pathlib import Path
files = sorted(p for p in Path("/input").iterdir() if p.is_file())
if not files:
    raise ValueError("请先添加附件")
with Path("/output/files.txt").open("x", encoding="utf-8") as out:
    for p in files:
        print(p.name, p.stat().st_size, file=out)
print("已生成清单", len(files))
~~~

| 沙箱路径 | 用途 |
| --- | --- |
| `/work` | 当前目录。普通项目使用项目相对路径，全局模式只暴露本轮授权的范围。 |
| `/input` | 本轮外部附件副本。修改副本不会写回原件。 |
| `/output` 与 `/home` | 普通项目的 `output` 目录与项目独立数据目录。 |
| `/packages` 与 `/tmp` | 项目模块与本次脚本的临时文件。 |

CPython v3 支持 `pathlib`、`open`、`shutil` 和二进制文件。脚本成功后仍需经过审批和源版本核对，以工具回执中的写入结果为准。每次执行的工作区读取、写入各限 32 MiB，全局单文件上限 8 MiB。旧版 CPython 和 MicroPython 使用预挂载通道，可用 `# aide-files` 声明动态输入。[路径、示例和限额](docs/python-files.md)

**把脚本变成工具**　在 Native 或 Codex 的执行模式中说「创建一个可复用的翻倍工具，用 21 验证结果」。助手提交源码和参数样例，审批并试运行后可在当前项目调用。在「设置 → 工具与扩展」检查源码、启停工具或导入 ZIP。安装外部源码前先检查脚本和测试数据，依赖清单不会自动安装软件包。[工具包格式与版本管理](docs/runtime.md#python-工具包)

## Android 工作流

> 把刚才的周报整理过程做成工作流。缺材料时列出问题，材料齐全时整理草稿并复核两遍。

在线执行模式可调用 `create_workflow`，把流程保存并关联到当前对话。检查工具回执中的「查看工作流」，确认后点「运行」。生成步骤本身不会启动任务或打开后台触发。

- **手动编排**　工作流页右下角「＋」添加卡片或条件。条件可按模型判断、上一条回复的文字匹配或循环次数组织，支持嵌套。拖动手柄排序，点「⋯」跨组移动。循环可设 1 至 50 次。
- **管理与追踪**　点名称切换或新建。也可用「AI 生成」预览编排后保存，在「⋯」中导入或编辑 DSL。独立创建的流程使用专属对话，同一对话也可关联多个流程。运行时查看卡片进度，点已执行的卡片进入对话。「⋯ → 执行记录与撤销」查看任务和文件变更。
- **触发方式**　可选手动、每天、工作日、每周、间隔 15 至 1440 分钟或五栏 Cron。也支持分享、对话结果、设备事件、显式 Intent 和本机前台 Webhook。普通项目还可监听文件、目录和 Git 变更，用 `{{file}}` 引用监控路径。
- **修改计划**　一个流程保留一种触发方式。修改编排或切换关联对话后需重新启用。复制流程会分配新对话，不复制定时计划。删除流程会取消计划，原消息仍在历史里。

<details>
<summary>工作流 DSL 示例与变量</summary>

复制下面的 JSON 到「工作流 → ⋯ → 导入 DSL」。先根据对话内容整理材料，再让模型判断是否缺少信息。条件只接受明确的 YES / NO 或是 / 否，无法判断时停止，避免选错分支。

```json
{
  "version": 1,
  "name": "周报复核",
  "steps": [
    { "kind": "prompt", "title": "整理", "prompt": "把已有材料按完成、风险、计划整理成周报草稿，标出缺项。" },
    {
      "kind": "condition",
      "rule": "model",
      "prompt": "草稿中是否有需要补充的事实？",
      "yes": [{ "kind": "prompt", "prompt": "仅列出需要我补充的问题。" }],
      "no": [{
        "kind": "loop",
        "repeat": 2,
        "yes": [{ "kind": "prompt", "prompt": "复核第 {{index}} 轮，检查事实和遗漏，返回完整周报。" }]
      }]
    }
  ]
}
```

用 `{{last}}` 引用最近一次普通提示词的回答，路由判断不会覆盖它。`{{index}}` 是当前最内层循环轮次，`{{round}}` 是本次运行将要发送的消息序号，两者均从 1 开始。将 `rule` 改为 `contains` 或 `notContains`，用 `match` 替换判断提示词，即可在本地按文字匹配分支。时间表需单独在应用内开启。

</details>

### 后台运行与审批

「设置 → 后台运行」管理通知、任务浮窗、电池优化和后台队列。在线自动化需要先保存模型凭据。定时任务复用工具开关、文件范围和审批规则，需要确认时从通知返回。临时授权在失效后不会自动恢复。普通队列的后台续发仅适用于已启动的在线对话中的纯文本消息。

暂停在下一个检查点生效。停止后，已经交给外部进程的操作仍可能完成。系统省电、网络和调度限制可能推迟或合并事件。进程中断后先检查记录，AIDE 不会自动重放已开始的工具调用。

[全部触发器与示例](docs/automation.md) · [工作流验收记录](docs/workflow-live-e2e.md)

<a id="build"></a>
## 构建、终端与调试 · Android

构建指令在项目对话中执行，工作流页用来编排任务。先选项目，再按需要配置环境。

| 场景 | 操作 |
| --- | --- |
| 网页或 Android 布局 | 新建网页项目，编辑并保存 `index.html`，发送 `/preview index.html`。也可指定 Android 布局 XML。静态预览不运行脚本或项目代码。 |
| 轻量打包 | 网页或 `Preview.java` 项目发送 `/build`。打包前检查资源目录，避免把私密文件带入 APK。 |
| Kotlin | 先在「设置 → 开发环境 → Termux」配置外部 Termux、JDK、SDK 和命令权限。新建 Kotlin 项目，发送 `/kotlin-run` 构建、签名并申请安装。标准模式需在系统安装器确认。 |
| GitHub 仓库 | 点项目名 →「克隆 Git 仓库」，输入 HTTPS 地址或 `owner/repo`。用 `/gradle` 选择工程和任务，`/test` 运行测试，`/test-results` 读取报告。 |
| 检查产物 | `/release-check` 查配置和最近结果，`/artifacts` 查找、导出或安装当前项目 APK。 |
| 自定义工具链 | `/scheme` 让在线模型设计方案。批准发布后只保存并选用配置，另发 `/build` 执行。 |
| APK 工作区 | 对自己拥有或获授权的应用，点项目名选择已安装应用或 APK。按需部署 JADX 和 Apktool，编辑资源与 Smali，再回编译、签名和安装。分包应用需提供独立 APK。 |

处理文档和媒体时，开启「文档与媒体」工具组，可以创建 DOCX、XLSX、PDF，或处理图片和视频片段。[任务示例与权限边界](docs/android-agent-acceptance.md)

**选择终端**　内置 Termux Bash 适合单条命令。完整 Gradle、JDK 和软件包由外部 Termux 管理。只运行可信构建脚本。使用远程主机时，在「设置 → 运行环境 → 远程工作区」连接自己的 HTTPS 服务，选择主机预设任务。交互式终端需独立授权，Android 使用行式控制台，远端文件不会自动同步到手机。

[仓库配置](docs/github-gradle.md) · [工具链方案](docs/toolchain-scheme.md) · [Go 示例](docs/go-mobile.aide-toolchain.json) · [内置 Bash](docs/termux-bash.md) · [远程工作区](docs/runtime.md#连接远程工作区) · [安装与设备权限](docs/device-capabilities.md)

<a id="skydive"></a>
<a id="phone-use"></a>
## phone-use · Android 实验功能

在「设置 → phone-use」检查屏幕和权限。Native 和 Codex 可在对话里调用 `operate_phone`。发送「打开时钟」即可试用。展开工具卡片查看进度，需审批时可选择操作屏幕。子任务被打断后，主助手可根据工具结果继续处理原请求。

- **主屏**　优先读取可访问的控件。允许操作后可点击、输入、滚动和切换应用。已有可用的画面读取能力时可减少系统共享请求。部分自绘或受保护界面仍可能无法读取。
- **虚拟屏**　需要 Android 14 及以上、AIDE 无障碍服务和 Shizuku 或 Root，并要求设备支持独立焦点。可从工具卡片预览、放大浮窗和接管。副屏启动失败时不会自动改在主屏操作。两屏共享账号与应用数据。

> [!WARNING]
> 操作中的控件文字、位置和按需读取的画面可能发送给模型。避开密码、支付和私密信息。可从任务通知或浮窗停止操作。

[手机操作指南](docs/skydive-device.md) · [调试应用接入](docs/skydive-android.md) · [延迟记录](docs/skydive-speed.md)

<a id="iphone"></a>
## 在 iPhone 上工作 · 开发预览

iOS 3.5.2 支持本机文本编辑、直连模型和远程工作区。IPA 供自行重签，安装条件见[安装与升级](#install)。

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

[iOS 源码与安装](https://github.com/ALKYH/AIDE/tree/port/ios-kmp/iosApp) · [模拟器工作流](https://github.com/ALKYH/AIDE/actions/workflows/ios.yml?query=branch%3Aport%2Fios-kmp) · [IPA 打包工作流](https://github.com/ALKYH/AIDE/actions/workflows/ipa.yml)

<a id="settings"></a>
## Android 设置与空间管理

| 入口 | 用途 |
| --- | --- |
| 个性化 | 液态玻璃、MD3 和经典 MD，主题、取色、触感与 Token 流。 |
| 工作区目录 | 调整新项目的默认位置。已有项目可单独迁移，外部目录可能需要额外授权。 |
| 开发环境 → 设置引导 | 重新配置外观、模型、权限和开发环境。 |
| 开发环境 → 工具链下载 | 检查组件、下载和更新。 |
| 环境空间清理 | 按项清理缓存和下载。卸载前单独处理外部 Termux 的缓存。自选公共目录、导出文件和独立安装的应用可能保留。 |

<a id="source"></a>
## 从源码构建

| 源码 | 适用场景 |
| --- | --- |
| [main](https://github.com/ALKYH/AIDE/tree/main) · [v3.5.4](https://github.com/ALKYH/AIDE/tree/v3.5.4) | Android 主工程，包含 [engine-core](engine-core)，应用入口为 [Studio.kt](app/src/main/java/com/alky/aide/Studio.kt) |
| [port/ios-kmp](https://github.com/ALKYH/AIDE/tree/port/ios-kmp) | Android、KMP 共享层、SwiftUI 宿主和远程主机。按 [iOS 构建指南](https://github.com/ALKYH/AIDE/blob/port/ios-kmp/iosApp/README.md) 准备 macOS 与 Xcode。 |

### 编译 Android 客户端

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

Android 的[模型工具协议与验证记录](docs/tool-families.md)列出了工具分组、授权边界和兼容开关。

- **报告问题**　请附平台、系统版本、AIDE 版本、工程类型、操作步骤和预期结果。涉及构建时附上任务名和首条错误，提交前删去密钥、令牌与私有仓库凭据。
- **界面与性能**　[开发约定](AGENTS.md) · [界面性能记录](docs/ui-performance-audit.md) · [Codex 性能分析](docs/codex-android-performance.md) · [对话验收记录](docs/codex-chat-acceptance.md)
- **许可**　AIDE 原创代码采用 [Apache License 2.0](LICENSE)。署名及第三方组件见 [NOTICE](NOTICE)。随包提供的 Bash 遵循其[独立许可](app/src/main/assets/third-party/bash/COPYING)。
