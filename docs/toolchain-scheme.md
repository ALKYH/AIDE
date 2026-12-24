# 构建工具链方案

打开「产出 → 构建 → 工具链」选择当前项目的工具链。Android 提供已有的 Gradle、仓库任务、签名和安装面板。其他方案显示实际执行的步骤、参数、预期产物和上一次执行结果。选择会随项目保留，工作区的「构建项目」也使用当前方案。

| 内置工具链 | 执行位置 | 默认动作 |
|---|---|---|
| Android | AIDE / Termux Gradle | 沿用项目当前的构建配置模板和分发流程 |
| Python 脚本 | 应用内 MicroPython 沙箱 | 运行项目中的 `main.py`。沙箱内文件、环境及限额由「设置 → Python 沙箱」管理 |
| Node.js | Termux | 依次执行 `npm ci` 和 `npm run build`，适用于有锁文件和 build 脚本的项目 |
| Rust / Cargo | Termux | 依次执行 `cargo test` 和 `cargo build --release` |

## 生成和复用

选择「AI 生成方案」进入对话，选择支持工具调用的在线模型和执行模式。点「开始引导」或直接描述项目语言、构建命令、产物和面板布局。需要补充信息时可选择建议答案，也可以自己填写。点「退出方案引导」可随时回到普通对话。

需求明确后，助手通过 `publish_toolchain_scheme` 单独提交方案。AIDE 检查步骤、参数、路径和界面配置，按工具权限处理发布请求。发布会在当前项目保存并选用方案，不会自动执行命令。回到产出页确认选项，点运行按钮才会开始构建。

也可以选择「新建方案」或「导入方案文件」。内置方案可以复制为独立 ID 后编辑。自定义方案支持编辑、导出和删除。导出的 `.aide-toolchain.json` 可以提交到仓库，其他项目通过系统文件选择器导入。[Scheme v1 JSON Schema](../app/src/main/assets/toolchains/v1.schema.json)

下面的 Go 示例要求 Termux 已安装 Go 和 unzip，项目根目录包含可编译的 main 包。

```json
{
  "scheme": "aide://schemas/toolchain/v1",
  "id": "go-cli",
  "name": "Go 命令行工具",
  "engine": "termux",
  "steps": [
    {"name": "测试", "args": ["go", "test", "./..."]},
    {"name": "编译", "args": ["go", "build", "-o", "cli", "."]}
  ],
  "outputs": ["cli"]
}
```

外部应用也可构造 `aide://toolchain/import?spec=<URL 编码的 JSON>`，用 Android 的 `ACTION_VIEW` 打开预览。例如在 Kotlin 中使用 `Uri.Builder().scheme("aide").authority("toolchain").path("/import").appendQueryParameter("spec", json).build()`。导入会校验版本、字段、路径和尺寸；保存后仍需在构建页点运行。

## 用 Miuix 设计面板

在「产出 → 构建 → 工具链 → AI 生成方案」输入一段需求，例如

> 使用 Go 测试和构建命令行项目，产物为 out/cli。主卡片用强调色，构建模式用调试和精简两个分段，测试做成开关。仅测试和构建两个按钮并排放。下面列出运行记录与产物，步骤详情默认折叠。

可以直接[下载并导入此示例](go-mobile.aide-toolchain.json)。方案预览可试用控件，点运行类按钮只显示将执行的命令。保存后启用方案里的默认选项。实际选择按项目和方案 ID 保存在本机，导出方案保留声明的默认值。工作区的运行键使用同一套选择。

选择已有的非 Android 工具链，点选择栏右侧「⋯ → AI 设计面板」可以只改界面。除设计需求外，应用将方案名、引擎、步骤名和产物数量交给当前模型，命令参数和产物路径留在本地。模型只能返回 `ui` 字段。内置工具链另存副本。菜单始终提供查看全部命令、执行结果、编辑和导出等功能。

### Scheme v1 的可选 `ui` 字段

旧方案省略 `ui`，使用标准面板。内置 Android 面板保留原有签名和安装流程。所有组件由 AIDE 在本机使用 Miuix Compose 渲染，继承明暗主题、强调色、字号及触感设置。方案不能注入脚本、网页、任意类名或自定义可执行事件。

- `spacing` 支持 `compact`、`regular`（默认）、`airy`。`cards` 按顺序排列，每张卡有 `title` 和 `items`。`style` 可选 `group`（分组）、`card`（内标题）、`accent`（主题强调）、`fold`（默认折叠）。
- 最多 8 张卡，每张 1 至 8 个组件，总计最多 32 个组件。步骤与产物的编号从 1 开始。字段和枚举见 [JSON Schema](../app/src/main/assets/toolchains/v1.schema.json)。

| `items[].type` | 作用 |
|---|---|
| `status`、`steps`、`log`、`outputs` | 当前选项及运行状态、按选项解析的命令、可展开的日志、可导出的上次成功产物。每种最多出现一次。 |
| `info` | `title`、`summary` 和可选的 `icon`。 |
| `toggle` | `title` 和 `step` 绑定一个可选步骤，`checked` 默认开启。 |
| `choice` | `title`、`steps` 提供 2 至 6 个步骤单选，名称取步骤名。`selected` 是默认步骤编号。`style` 可选 `tabs` 或 `menu`，分段放不下时会显示为下拉选择。 |
| `actions` | `buttons` 按钮组，`layout` 可选 `row`（最多 2 个）或 `stack`（最多 4 个）。横排空间不足时自动换为纵排。 |

每个步骤最多绑定一个选择控件。至少一个步骤默认启用。按钮包括 `title`、`action`，可选 `icon` 和 `style`（`primary`、`secondary`、`quiet`）。

- 面板必须有一个不带 `steps` 和 `outputs` 的 `run` 按钮，按当前选择依序执行并收集全部声明产物。若不同构建模式输出不同文件，可以统一输出路径，或为每种模式提供专用快捷操作。
- 快捷 `run` 按钮可用 `steps` 指定固定步骤，例如 `[1, 2]`。按原顺序列出所有依赖步骤，开关和单选不影响快捷操作。指定了步骤时默认不收集产物，可用 `outputs` 指定文件编号。无产物的快捷测试会保留上次构建文件。
- 其余 `action` 支持 `details`、`log`、`outputs`、`reset`、`edit`、`export`，分别查看全部命令、日志、产物，恢复控件默认选项，编辑 JSON 或导出方案。运行类按钮会在执行前列出实际命令和输出文件。

## 执行和产物

- Termux 步骤共享同一份临时项目副本。每个 `args` 元素是一个独立参数。构建命令以 Termux 的权限运行，包管理器使用 Termux 里的工具和网络配置。需要在 Termux 启用 `allow-external-apps=true` 并授予 AIDE 命令权限。
- 项目快照跳过 Git 元数据、符号链接，以及名为 `.gradle`、`node_modules`、`build`、`target`、`__pycache__` 的目录。ZIP 传输不保留可执行位，仓库内的脚本可通过解释器调用，例如 `["bash", "build.sh"]`。
- 步骤按声明顺序执行。任何一步失败都会结束任务。声明的产物必须是项目副本中的相对文件路径；成功后 AIDE 把它们取回到本项目，可在「上次成功产物」逐个导出。内置 Node.js 和 Rust 方案兼容不同工程的输出布局，复制后填写项目实际的 `outputs` 即可保留产物。
- MicroPython 每步读取一个选定的项目脚本，遵循已有 Python 工具权限。各次解释器调用使用项目沙箱的虚拟文件系统，能否跨步骤保存文件取决于沙箱持久化设置。
- 每个文档上限 32 KiB，每个项目最多 24 个自定义方案。每个方案最多 16 步、16 个输出文件。单次 Termux 项目快照与回收产物的大小上限各为 128 MiB。
