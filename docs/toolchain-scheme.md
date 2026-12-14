# 构建工具链方案

打开「产出 → 构建 → 工具链」选择当前项目的工具链。Android 提供已有的 Gradle、仓库任务、签名和安装面板。其他方案显示实际执行的步骤、参数、预期产物和上一次执行结果。选择会随项目保留，工作区的「构建项目」也使用当前方案。

| 内置工具链 | 执行位置 | 默认动作 |
|---|---|---|
| Android | AIDE / Termux Gradle | 沿用项目当前的构建配置模板和分发流程 |
| Python 脚本 | 应用内 MicroPython 沙箱 | 运行项目中的 `main.py`。沙箱内文件、环境及限额由「设置 → Python 沙箱」管理 |
| Node.js | Termux | 依次执行 `npm ci` 和 `npm run build`，适用于有锁文件和 build 脚本的项目 |
| Rust / Cargo | Termux | 依次执行 `cargo test` 和 `cargo build --release` |

## 生成和复用

选择「AI 生成方案」，描述项目语言、构建命令和需要保留的产物。AIDE 将需求和格式约定交给已配置的在线模型，通过当前选择的 Native 或 Codex 引擎获取草案。生成请求的工具列表为空。预览显示具体命令、参数与输出文件，可以编辑 JSON，再保存到当前项目。「运行方案」单独启动任务。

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

## 执行和产物

- Termux 步骤共享同一份临时项目副本。每个 `args` 元素是一个独立参数。构建命令以 Termux 的权限运行，包管理器使用 Termux 里的工具和网络配置。需要在 Termux 启用 `allow-external-apps=true` 并授予 AIDE 命令权限。
- 项目快照跳过 Git 元数据、符号链接，以及名为 `.gradle`、`node_modules`、`build`、`target`、`__pycache__` 的目录。ZIP 传输不保留可执行位，仓库内的脚本可通过解释器调用，例如 `["bash", "build.sh"]`。
- 步骤按声明顺序执行。任何一步失败都会结束任务。声明的产物必须是项目副本中的相对文件路径；成功后 AIDE 把它们取回到本项目，可在「上次成功产物」逐个导出。内置 Node.js 和 Rust 方案兼容不同工程的输出布局，复制后填写项目实际的 `outputs` 即可保留产物。
- MicroPython 每步读取一个选定的项目脚本，遵循已有 Python 工具权限。各次解释器调用使用项目沙箱的虚拟文件系统，能否跨步骤保存文件取决于沙箱持久化设置。
- 每个文档上限 32 KiB，每个项目最多 24 个自定义方案。每个方案最多 16 步、16 个输出文件。单次 Termux 项目快照与回收产物的大小上限各为 128 MiB。
