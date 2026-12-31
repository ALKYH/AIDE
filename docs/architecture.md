# AIDE 的任务、工具、环境与文件

## 从界面找入口

| 场景 | 入口 | 可以核对的内容 |
| --- | --- | --- |
| 查看一轮对话中的工具行为 | 对话中的工具卡片 | 运行时的输出、执行结果与授权请求 |
| 从一个文件追溯修改 | 设置 → 任务记录 → 搜索路径 | 产生写入的工具、所属对话、关联工作流、写入量和执行阶段 |
| 管理已授权目录和文件 | 工作区、设置 → 工作区目录 | 项目根、全局目录及系统文档授权，另外保留 Git 与变更监控 |
| 排查解释器、模型、终端 | 设置 → 运行环境 | 检测结果、组件维护、软件包、外部终端和远程连接 |
| 查看可用能力 | 设置 → 工具与扩展 → 工具目录 | 参数、依赖工具、执行环境、开关及项目工具包 |
| 追踪自动化 | 工作流 → 触发、任务记录 | 触发条件、步骤状态、对话回执与整次运行的变更 |

任务记录按当前项目隔离。默认列出最近 250 条，并额外保留最近 40 个仍有断点的会话入口。搜索按文件路径、工作流名或工具 ID 在保留记录中匹配。每个项目最多保留约 5,000 条已结束的记录，不会为清理记录而停止正在运行的任务。工具对应的输入、输出仍在对话里。任务数据库位于应用私有的 noBackupFilesDir，保存标识、名称、阶段时间、文件路径、变更类别和字节计数。有断点的任务还保存对话位置、请求与操作摘要、工具状态和可用的 Codex 线程引用。文件名和工作流名也可能包含隐私。

## 一次操作如何经过四个中心

1. **任务与自动化**为一次工作流分配运行 ID，普通对话以轮次 ID 建立任务。工具卡片使用本地调用 ID 成为子任务。执行上下文携带项目、对话、轮次、工作流和后台标志。手动脚本可以独立建立任务。
2. **工具与能力**根据模型、工作模式、已启用工具和依赖收窄列表。Native 与 Codex 从同一份定义创建各自请求，Codex 的别名按原工具归类。前台和调度任务会复核参数、访问范围和当前审批规则。恢复等待中的工具还需检查用户是否已将它停用。
3. **运行环境**按工具 ID 和本机能力路由。安装、更新或移除组件时避免与同一环境的执行相冲突。运行环境只提供执行能力，不增加文件授权。参见[环境和工具包](runtime.md)。
4. **文件系统**处理路径边界、目录授权、版本核对、修改记录和发布。提交完成后向编辑器和任务记录发送变更事件。编辑器合并批量事件，跳过尚未保存的草稿。项目快照使用独立的 Git 引用，全局记录使用原有的增量日志，两者都保留操作归属。用户仓库的索引与分支由 Git 页面独立管理。

## 对话和工作流怎样共用执行逻辑

前台对话与定时工作流都通过 [TurnRuntime](../app/src/main/java/com/alky/aide/core/execution/TurnRuntime.kt) 进入 [AgentLoop](../app/src/main/java/com/alky/aide/core/execution/AgentLoop.kt)。工作台负责输入、编辑器、交互授权与画面更新。后台调度器负责触发、通知和等待确认。两者分别取得本次执行可用的权限，后台不会继承编辑器未保存的内容或临时文件授权。

1. 循环在每次请求前合入补充指令、裁剪旧回执并检查取消。整批解析成功后才依次执行工具，回传时保留模型给出的调用 ID。条件路由轮次禁止使用工具。
2. Native 收到格式错误的工具批次时可让模型纠正一次。已经执行的工具不会因纠正而自动重放。用户补充需求后，本批尚未开始的调用会收到未执行回执。
3. 文件读写、媒体、Python、自注册工具、终端和软件包共用 [WorkspaceActions](../app/src/main/java/com/alky/aide/core/execution/WorkspaceActions.kt)。每次操作在所属工作区内按实际参数审批，写入前复核变更。后台已审查的读取失败可交回模型处理，授权失败或结果不明的写操作会停止本次工作流。
4. [ToolResult](../app/src/main/java/com/alky/aide/core/execution/ToolResult.kt) 将成功、失败、拒绝和中断与展示文字分开。Shell 使用进程退出码。文件、脚本即使输出“用户已拒绝”，也不会改变执行状态。Native 保持标准消息字段，Codex 与本地助手接收显式成功标志。
5. 一轮可以由最终答复或直接调用结束。目标仍处于暂停、阻塞或预算耗尽状态时，任务记录标为中断，保留目标进度，不触发成功自动化。外部异步构建由后续回执更新工具卡片。

可在本机运行 `gradlew.bat :app:testDebugUnitTest --tests "*AgentLoopTest"` 验证循环和回执契约。模拟器上的 `FlowToolsTest`、`FlowApprovalTest`、`FlowScheduleJobTest` 和 `FlowConversationTest` 覆盖工作区和两种执行入口。

## 暂停、恢复与撤销

暂停会在下一次模型请求、工具调用或工作流卡片的安全检查点生效。已经发出的请求可以先结束。停止工具会取消所属轮次，已经提交到外部进程的操作仍可能完成。系统终止进程后，未结束的任务会标记为中断，保留已有日志。重新进入关联对话或工作流，确认已完成的操作后继续。应用不会自动重放带副作用的请求。

[TurnJournal](../app/src/main/java/com/alky/aide/core/execution/TurnCheckpoint.kt) 在模型请求、工具调用前和收到结果后写入断点。[TaskStore](../app/src/main/java/com/alky/aide/core/persistence/TaskStore.kt) 的 v3 迁移保留已有日志。断点通过任务与原对话行关联进度，使用摘要核对已提交动作。恢复草稿不会恢复附件授权或工具批准。点击发送后，新任务通过数据库事务接收前一任务的去重记录，沿父任务链定位历史改动，撤销依然只作用于所选记录。

[TurnProgress](../app/src/main/java/com/alky/aide/core/execution/TurnProgress.kt) 区分模型声明、工具回执和工作区已提交的文件事件。普通对话缺少明确交付物时最多再核对一轮。目标模式保留已有预算与检查点。工作流通过 [FlowPosition](../engine-core/src/commonMain/kotlin/com/alky/aide/engine/WorkflowProgram.kt) 和 [FlowJournal](../app/src/main/java/com/alky/aide/workflow/FlowBookmark.kt) 记录已走过的卡片与条件选择，恢复时先校验定义、项目位置、对话边界与上一步结果，再跳过已确认的步骤。详见[长任务和恢复测试](long-task-recovery.md)。

在任务详情里可以按工具、轮次或工作流尝试撤销。整组撤销需要完整的轮次记录，会按时间逆序核对中间版本。文件已被其他编辑器改动、目录出现新的子项或授权失效时会拒绝覆盖。打开的编辑器有未保存内容时须先处理草稿。清空项目历史后，原快照可能无法再恢复。外部 Shell、任意原生扩展、应用安装、Git 提交以及第三方服务的操作不在文件撤销范围内。

## 源码边界

| 位置 | 职责 |
| --- | --- |
| [engine-core](../engine-core/src/commonMain/kotlin/com/alky/aide/engine) | 无 Android 依赖的执行协议、权限依赖关系、工作流 JSON 解析、校验、变量、条件、循环和状态转换 |
| [core](../app/src/main/java/com/alky/aide/core) | 生命周期、作用域、审批、事件和 SQLite 持久化 |
| [filesystem](../app/src/main/java/com/alky/aide/filesystem) | 工作区句柄、文档提供方、变更记录与撤销 |
| [runtime](../app/src/main/java/com/alky/aide/runtime) | 运行环境注册、检测、调用、取消与维护 |
| [tools](../app/src/main/java/com/alky/aide/tools) | 工具定义、执行入口、文件能力、Python 工具及扩展包 |
| [automation](../app/src/main/java/com/alky/aide/automation) | 触发器、系统调度、工作流实例及后台适配 |
| [agent](../app/src/main/java/com/alky/aide/agent) | Native、Codex、上下文、技能与记忆 |
| [feature](../app/src/main/java/com/alky/aide/feature) | 页面、工作台状态和页面间导航 |

Android 独立工程直接编译 engine-core 的源码。KMP 工程由 shared 的 commonMain 和 commonTest 引用，Android 使用 shared 提供的同一套协议。旧的 Android 入口保留原包名，便于增量迁移。Activity 负责系统生命周期，Compose 工作台仍负责屏幕状态、设备交互、对话展示和部分执行编排。调度器、系统下载、手机操作与审批面板仍是 Android 实现。

## 平台边界

- CPython v3 按脚本实际路径按需读取，首次访问文件内容时建立有上限的本轮副本。成功后才申请发布修改。旧版组件和内置 MicroPython 保留预挂载通道。参见[文件路径与限额](python-files.md)。
- SAF 受文档提供方约束。Root 和 Shizuku 的目录浏览不能直接转为 Python 进程的任意文件授权。跨应用修改和进程被强制终止时无法提供整机事务。
- Android 可能因省电、待机和后台配额延迟投递。回环 Webhook 只在前台监听。每个工作流保留一种触发方式。参见[触发规则与测试](automation.md)。
