# Android 模型工具协议

从 Android v3.5.3 开始使用分组协议。Android 前台对话和后台工作流共用同一个映射，离线快捷操作保留原执行器。

## 暴露与授权

每轮根据工作区、可用运行时、模式、技能、开关、依赖、会话和授权筛选操作。模型只看到仍有可用操作的分组。设置里的数量指本地开关和依赖状态，当前实际请求可在上下文页核对。没有整组放权的入口。管理技能和记忆各自仍须通过原来的规则。

| 模型函数 | action 和判别参数 | 原权限键数 |
| --- | --- | ---: |
| filesystem | list、list_root、read、read_lines、search、write、replace、preview | 8 |
| media | inspect、create、transform | 3 |
| python | execute、list、register、update、delete、call | 4 |
| shell | execute、packages | 2 |
| git | status、diff | 2 |
| build | compile 指定 engine 为 lightweight 或 gradle，另有 publish_scheme、inspect、test、test_results | 6 |
| artifact | list、inspect、install | 3 |
| sandbox | open、close、build、observe 指定 output 为 tree 或 frame、tap、type、swipe、back | 9 |
| operate_phone | 沿用 task、app | 1 |
| knowledge | skill_read、skill_create、skill_update、skill_delete、remember、update_memory、forget | 3 |
| create_workflow | 沿用 spec | 1 |
| interaction | ask、plan、checkpoint | 3 |

分组只改变模型调用的表示形式。比如 `filesystem` 使用以下参数。

```json
{"action":"read_lines","path":"src/Main.kt","start":"42","count":"20"}
```

- 映射和原参数定义分别在 [ToolFamilies.kt](../app/src/main/java/com/alky/aide/tools/registry/ToolFamilies.kt) 和 [ToolSchemas.kt](../app/src/main/java/com/alky/aide/tools/registry/ToolSchemas.kt)。注册工具的 input、sample 和工作流 spec 沿用序列化字符串。无需把每个 Python 子工具加入清单。
- 每批预检函数名、分支、字段、必填项和调用 ID。历史旧名称需通过当轮同一授权判断。审批、记录、分组卡片和撤销使用实际操作键，结果沿用原始调用 ID。预检失败整批不执行。文件存在性、状态竞争和最终权限仍由各执行器检查。运行中的批次不提供跨操作事务回滚。
- 工作流路由不下发工具。沙箱控件与截图分权，手机操作独立调用。模型无法传入显示器、Root 或审批选项。手机内部控制协议没有加入对话清单。
- 前缀由实际发送的函数定义生成。缓存只保存序列化定义，最多 32 组。Codex 的会话绑定包含协议版本、模式和权限范围。协议切换在下一轮生效，历史消息保留原文。

## 兼容与回退

在设置的工具目录中，展开某组可启用该组的旧版工具名。兼容性开关可整体切回旧协议，再关闭可恢复各组原先的偏好。回退后仍执行参数和权限检查。分组上限 12 仅适用于默认协议。

Native 和 Codex 默认使用扁平对象及本地判别校验。Native 收到明确拒绝函数定义的 HTTP 400 或 422 时，使用相同权限集合的严格单操作定义重试一次。这个分支不处理超时或已生成的响应。Codex 使用线程启动时的 dynamicTools，遇到供应商不兼容时可从工具目录切换，在下一轮重建绑定。

## 验证方法

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
.\gradlew.bat -PaideAbis=true :app:assembleRelease
python native/verify_release.py
```

真实模型探针只在全新的隔离模拟器上运行。安装调试包、测试包和匹配签名的 CPython 扩展后，用 `tools/live-agent-e2e.py --help` 查看参数。探针结束会清除测试应用数据。禁止在日常设备运行。使用本机已有配置，避免把密钥写入命令或日志。对照探针使用 `--execution --tool-version 1` 与 `--execution --tool-version 2`。Codex 还可指定清单内的离线引擎包。统计只记录阶段、数量和耗时。

## 对照结果

全开时，Native 序列化工具定义从 45 个、19,022 字节变为 12 个、10,655 字节，体积减少约 44.0%。两个保留原名的单操作定义不变，其余各组全开均缩小。局部授权只剩少量动作时，分组字段可能带来额外开销。

同一台 Android 17 隔离模拟器，同模型、同权限和任务模板，每次生成新的输入值。第一轮用 Python 读取数据、求和、写回并复核，第二轮撤回写入与 Python 权限，重建界面后要求列目录并回忆上轮结果，最后检查任务归属和撤销。下表中每格两个数字按轮次排列。

| 引擎 | 协议 | 请求工具字节 | 输入 token | 缓存命中 token | 首张工具卡出现 ms | 两轮总耗时 ms |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Native | 旧 | 7590 / 5040 | 1936 / 1476 | 1814 / 0 | 10626 / 4252 | 28419 |
| Native | 分组 | 4538 / 3586 | 1515 / 1307 | 0 / 0 | 9216 / 3892 | 28400 |
| Codex | 旧 | 7530 / 4974 | 2248 / 1591 | 2075 / 1538 | 20276 / 12261 | 50351 |
| Codex | 分组 | 4456 / 3502 | 1818 / 1419 | 1658 / 1362 | 16837 / 11637 | 47813 |

上表为每种组合各一次完成样本。每轮各出现一个预期操作，均有成功回执。输入与缓存计数取每轮最后一次已记录请求，不代表整轮累计费用。首卡耗时包含 UI 发送与模型等待。缓存、网络和转译负载均未固定，无法由单次结果推断稳定加速或错误率。早期 Codex 分组试跑曾出现一次无工具回执的文本回复，统一内置提示中的工具名后复测通过。

## 回归边界

- Android JVM 测试共 552 项，全部通过。R8 构建和 native/verify_release.py 校验通过，生成四个按 ABI 拆分的未签名 APK 及一个通用 APK。
- [ToolFamiliesTest](../app/src/test/java/com/alky/aide/ToolFamiliesTest.kt) 遍历 45 个原键的所有映射分支，比较解码结果和各审查模式的判定。另测撤权、编译器与截图判别参数、包白名单、越权字段、别名、批次预检、重复 ID 和严格兼容。样本覆盖路由与参数契约，执行器仍需检查项目和文件的实际状态。
- [AgentSelectionTest](../app/src/test/java/com/alky/aide/AgentSelectionTest.kt) 通过模拟 HTTP 检查回退边界。[CodexRpcTest](../app/src/test/java/com/alky/aide/CodexRpcTest.kt) 通过模拟 RPC 检查未授权写入、原调用 ID 回执和恢复会话的 Python 引导。
- 隔离模拟器通过 14 项界面和执行测试。KernelUiTest 覆盖目录、兼容开关及任务撤销。FlowToolsTest 覆盖 CPython 共享文件、二进制、快照、拒绝、并发修改和构建限制。FlowApprovalTest 检查取消和授权隔离。PhoneDisplayUiTest 检查切屏、接管与手势。FlowConversationTest 使用模拟的模型响应验证创建、编辑、条件路由、对话绑定和执行。
- 真实模型探针使用注册流程子集（参数 --registration）。创建独立记忆和技能后，重启测试进程，在原会话注册并运行 order_sum，核对审批、工具回执、变更归属、工作簿文件及独立回读的合计 69。Native 通过样本的创建和注册耗时为 18,347 与 41,961 ms，Codex 为 25,297 与 50,829 ms。部分初次技能提案被原规则拒绝，后续调用修正后保存成功。
- 失败记录包括 Native 独立回读 Excel 超时、Codex 注册失败，以及 Codex 两种协议各一次未调用工具。隔离模拟器使用 ARM 转译，测试把 Python 超时从默认 10 秒切到现有的 30 秒选项，并错开 R8 构建，未修改产品默认值。通过样本包含重试，不能证明长期成功率。最终补充的 Codex 续聊工具名提示由 JVM 测试覆盖。
- 上述模型样本与下方工具功能回归分开统计，未在实体机验证。

## 3.5.3 工具回归

Android 17 隔离模拟器上，按原权限键去重，45 项各自通过代表性用例。40 项由 [设备测试](../app/src/androidTest/java/com/alky/aide/ToolParityDeviceTest.kt) 解析后驱动实际执行器。其余 5 项通过 [计划、提问和预览](../app/src/androidTest/java/com/alky/aide/ToolParityChatTest.kt)、工作流对话、虚拟屏打开时钟验证。UI 测试采用固定响应或本地指令。结果不涵盖每个参数分支、真实模型逐项选工具或所有授权组合。

设备测试只在准备好依赖的专用空白模拟器上显式启用（参数 qa45=isolated）。Gradle 用例生成沙箱 APK，安装该测试 APK 后再运行 sandbox 用例。修复后，Termux 停止状态下的包查询、构建与项目测试通过，沙箱按钮、中文输入和滚动连续通过三轮。

## 真实模型工作流

使用 --workflow 生成清单巡检流程，包含一个目录检查、一个模型路由和两层各两次的循环。手动运行后退出界面，再由定时触发器运行。工作流保留用户提供的旧名称 list_files，用来验证原有流程在分组协议下仍能执行。每次运行核对 6 个对话轮次、6 条用量记录、1 次成功的目录读取与自动审批。后台另查无 Activity 参与、定时器重新安排。

| 引擎 | 生成结构验证 | 手动执行 | 定时执行 |
| --- | --- | ---: | ---: |
| Native | 通过 | 19.79 秒 | 12.82 秒 |
| Codex | 通过 | 77.88 秒 | 73.79 秒 |

时间取对应流程的 run_ms，未含模型生成流程、启动应用和等待触发的时间。每项仅有一次完整运行，不用于推算长期可靠性。
