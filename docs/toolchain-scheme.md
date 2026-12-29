# 在对话中使用工具链方案

在 Android 项目模式下打开「对话」。发 `/release-check` 查看工具链状态，`/build` 请求运行当前项目的构建。需要编排多个提示词或定时运行时，使用底栏「工作流」。

## 生成和使用

1. 选择支持工具调用的在线模型，切换到执行模式，输入 `/scheme`。描述项目语言、运行环境、构建命令和预期产物。需要补充信息时，可点建议选项或直接输入答案。
2. 需求明确后，助手通过 `publish_toolchain_scheme` 单独提交方案。核对实际步骤、参数和输出路径，再决定是否发布。发布会保存并选用当前项目的方案，不会执行命令。
3. 另发 `/build` 执行。根据权限检查确认请求，在对话工具卡中查看结果。Android 项目的 Kotlin 创建、构建和安装可直接使用 `/kotlin-run`。已有 Gradle 仓库可用 `/test` 运行单元测试。

## Go 命令行示例

> 给当前项目生成一个 Termux 方案，先运行 Go 单元测试，通过后编译项目根目录的命令行程序，产物名为 cli。列出将执行的命令并提交方案供我检查。

示例要求 Termux 已安装 Go 和 unzip，项目根目录包含可编译的 main 包。下列 JSON 展示步骤和产物的结构。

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

[Scheme v1 JSON Schema](../app/src/main/assets/toolchains/v1.schema.json) · [含可选 ui 字段的 Go 示例](go-mobile.aide-toolchain.json)

## 导入已有方案

Android 应用可通过 `ACTION_VIEW` 打开 `aide://toolchain/import?spec=<URL 编码的 JSON>`。在 Kotlin 中可用 `Uri.Builder().scheme("aide").authority("toolchain").path("/import").appendQueryParameter("spec", json).build()` 生成链接。先打开目标源码项目，检查对话中出现的导入请求，保存后再用 `/build` 请求执行。

## 方案预览

可选的 `ui` 字段描述审查时使用的 Miuix 卡片。可用 `toggle` 和 `choice` 检查不同选项下的步骤组合，使用 `steps`、`outputs` 查看命令和预期产物。预览中的运行按钮只展示命令。查看方案时切换的选项只用于检查，执行前以实际请求为准。

## 执行和产物

- Termux 步骤共享同一份临时项目副本。每个 `args` 元素是一个独立参数。构建命令以 Termux 的权限运行，包管理器使用 Termux 里的工具和网络配置。需要在 Termux 启用 `allow-external-apps=true` 并授予 AIDE 命令权限。
- 项目快照跳过 Git 元数据、符号链接，以及名为 `.gradle`、`node_modules`、`build`、`target`、`__pycache__` 的目录。ZIP 传输不保留可执行位，仓库内的脚本可通过解释器调用，例如 `["bash", "build.sh"]`。
- 步骤按声明顺序执行。任何一步失败都会结束任务。声明的产物必须是项目副本中的相对文件路径。成功后，AIDE 按方案取回这些文件。
- Python 方案每步读取一个选定的项目脚本，遵循已有 Python 工具权限。各次解释器调用使用项目沙箱的虚拟文件系统，能否跨步骤保存文件取决于沙箱持久化设置。
- 每个文档上限 32 KiB，每个项目最多 24 个自定义方案。每个方案最多 16 步、16 个输出文件。单次 Termux 项目快照与回收产物的大小上限各为 128 MiB。
