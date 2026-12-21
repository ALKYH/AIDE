# AIDE 远程工作区

服务面向单人、单个可信 Git 工作树。iOS 客户端通过 HTTPS 操作这个工作树，Git 使用主机已有身份和凭据。客户端不会自动同步整个手机目录。服务端的模型、Git 和构建权限各自配置。

## 启动

在隔离的开发机、容器或虚拟机内准备 Python 3.10+、Git 2.30+ 和项目本身的构建工具。以下命令从 AIDE 源码根目录执行。请将配置文件放到目标仓库之外。

```sh
cp remote/config.example.json remote/config.json
export AIDE_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
python3 remote/bridge.py /absolute/path/to/checkout remote/config.json
```

服务只监听 `127.0.0.1:8765`，可通过 `--port` 改端口。将客户端的令牌设为当前 shell 里的 `AIDE_TOKEN` 值。模拟器和服务端在同一台 Mac 时，可直接在「Git」页连接 `http://127.0.0.1:8765`。跨机器时使用受信任的 HTTPS 反向代理，把服务地址下的 `/v1/*` 转发到该回环监听地址，保留 Authorization 和 Content-Length。客户端只对本机地址允许 HTTP。

每个仓库使用不同的 `project` 值。更换服务对应的工作树也应更换此值，以免带入旧项目的会话。先配置好 Git 的 user.name 和 user.email。可用已有克隆，或先在主机执行 `git clone`。远端 fetch、pull 和 push 使用服务器上已有的远程名称及非交互式凭据。服务不接收用户输入的远程 URL、密钥和 Git 命令行。

## 可选的交互式终端

默认关闭。仅限本人使用的隔离开发主机，要求 POSIX 伪终端和 `/bin/bash`，例如 macOS 或 Linux。Windows 主机可在 Linux 虚拟机中运行服务。请在启动服务前额外设置一个与工作区令牌不同的随机令牌。

```sh
export AIDE_SHELL_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
python3 remote/bridge.py /absolute/path/to/checkout remote/config.json
```

手机先用 `AIDE_TOKEN` 连接工作区，再点右上角终端图标，切到「终端命令」，用 `AIDE_SHELL_TOKEN` 开启一次会话。主机重启后重新连接工作区以更新能力列表。要关闭此能力，在启动环境中移除 `AIDE_SHELL_TOKEN` 并重启服务。反向代理应禁用请求体日志，保留原有认证头，并允许 8 秒以上的读取等待。仅通过本机回环或受信任的 HTTPS 通道访问。

**此功能给予主机账户的完整交互权限，工作目录不构成沙箱。** 使用独立的低权限开发账户或隔离容器，不要使用 root。Bash 从仓库根目录启动，不读取登录文件，默认不保存历史。终端字节流不会写入 AIDE 对话或发给模型，模型工具也不能直接操作终端。Shell 可更改工作区之外的文件，后台任务可能在断开后继续。只在理解命令影响时执行。

一个服务同时允许一个终端。切换工具详情可保留会话，关闭浮窗或进入后台会请求结束会话。服务对失联 60 秒或无输入 30 分钟的终端自动挂断。断线后新建会话，不会自动重放命令。编辑器的未保存草稿仍需手动保存，Shell 变更受文件冲突检查保护。

## 模型和工具

示例配置只提供 Git 和任务。启用模型时添加完整的 Chat Completions 地址、该服务支持的模型 ID，并通过服务器环境变量 `AIDE_MODEL_KEY` 提供密钥。示例如下。

```json
{
  "project": "mobile-editor",
  "endpoint": "https://your-model-host.example/v1/chat/completions",
  "models": ["your-model-id"],
  "tools": true,
  "tasks": {
    "test": ["./gradlew", "--no-daemon", "test"],
    "build": ["./gradlew", "--no-daemon", "assembleDebug"]
  },
  "timeout": 300
}
```

服务支持 SSE 文本增量、普通 JSON 回复及 function tool_calls。iOS「对话偏好」控制本次请求的流式模式、温度、输出上限与上下文。「助手权限与数据」只可缩小主机提供的工具范围。更改主机配置后重启服务，在手机「开发环境」刷新主机配置。若只需要本机文件对话，也可按 [iOS 说明](../iosApp/README.md)直连模型。模型不支持工具时把 `tools` 设为 `false`。模型可申请读取、列出、创建和精确替换文件，查看 Git 状态和差异，运行现有任务，更新清单或向用户提问。客户端对读写、Git 和执行逐次确认。工具输出和明确引用的代码会发给模型，授权前请检查敏感内容。停止会取消客户端轮次，主机上的模型请求可能等到下一个流事件或超时才释放。

## 运行边界

- 任务和助手只执行配置中列明的参数数组。手动开启的交互终端有独立授权。任务运行于目标仓库，会执行仓库中的脚本和依赖。**任务白名单不能隔离恶意构建脚本**。只连接可信仓库，使用专用低权限账户，不要把服务、令牌或生产密钥放进该工作树。
- 令牌持有人可读写项目、提交、推送和执行配置的任务。手机上的模型确认用来限制助手，无法代替服务器隔离。不要在公网直连回环服务，也不要把令牌写入仓库、URL 或日志。
- 任务一次执行一个，输出上限为 128000 字符。POSIX 主机取消时结束任务进程组。构建生成的文件保留在主机上。对话撤销只回退助手通过文件工具写入且仍匹配快照的文件，无法撤销脚本副作用、提交或推送。
- 编辑器支持不超过 256 KiB 的 UTF-8 文件。文件列表来自 Git 跟踪文件和未忽略的新文件，跳过符号链接、Git 元数据和 .env 系列路径。保存时核对旧内容，避免覆盖外部变更。持久化会话可能包含源码、工具输出及撤销快照，保存在应用私有目录。不要将敏感输出或凭据粘贴到对话。

## 验证

测试主机还需安装 JDK 17 或更高版本。`python3 remote/test_bridge.py -v` 创建临时工作树和本机裸仓库，测试认证、越界路径、并发编辑保护、暂存和推送、储藏、流式模型协议、远程 Java 源码编译运行及任务成功、失败与取消。

运行 `python3 remote/fixture.py` 后，可在另一个终端执行 `./gradlew -PiosOnly -PbridgeTest :shared:iosSimulatorArm64Test`。集成测试使用独立的一次性仓库和固定的本机测试令牌。每次重新测试前重启 fixture。模型回复由协议测试服务产生，不需要真实密钥。测试服务只适合隔离的开发环境。
