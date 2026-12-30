# AIDE 全局增量工作区 · Android

## 当前源码实现

点按或横拖各页顶栏右侧的「项目 / 全局」。首次切换将创建独立的对话和变更记录，以后恢复上次的工作区。全局没有固定的项目文件夹，项目名入口随切换收起。产出只在支持构建的项目中显示。全局切换前会保存私有草稿，切回时恢复文本和原始基线，明确保存时继续检查冲突。项目模式沿用原有的保存逻辑。执行任务期间不切换工作区。

| 切换项目模式 | 设备文件 | 操作时间线 | 保存冲突 |
| --- | --- | --- | --- |
| <img src="images/global-switch.png" width="208" alt="切换项目模式"> | <img src="images/global-roots.png" width="208" alt="设备文件"> | <img src="images/global-history.png" width="208" alt="操作时间线"> | <img src="images/global-conflict.png" width="208" alt="保存冲突"> |

截图来自隔离的 Android 17 模拟器。时间线中的两个操作来自同一次真实写入与撤销，净变更为零。最后一张展示编辑器已有草稿时文件又被其他操作更新的情况。

| 范围 | 当前行为 |
| --- | --- |
| 文件 | 设备首页列出本机共享存储、存储卷和授权目录。只枚举当前目录。目录选择沿用 [DocumentsUI](https://source.android.com/docs/core/ota/modular-system/documentsui) 和 [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files)。按项目持久保存授权，同一授权最后一个项目解除时再归还系统。 |
| 访问 | 有共享存储权限时才直接访问存储卷。授权树用 [DocumentsContract](https://developer.android.com/reference/android/provider/DocumentsContract.Document) 逐级解析不透明的文档 ID。只读、虚拟、未就绪或不支持安全替换的文档限制修改。拒绝越界路径、符号链接、硬链接文件及受保护的目录。 |
| 变更监控 | 全局工作区顶栏打开「变更监控」。监控文件集合随该工作区保存，跨对话可用。可手动加入，也会收录经校验的助手写入。点文件查看内容，移出只解除监控，不删除原文件。助手再次写入该文件后可以重新收录。 |
| 对话引用 | 在监控文件卡片点对话图标，或用「＋ → 从工作区选择 → 监控文件」勾选要加入草稿的文本。确认后仍可逐项移除。加入集合不会发送文件。普通全局对话不继承浏览位置，显式选择文件时，文件工具只能访问本轮选中的路径，不能推断父目录或同目录的其他文件。 |
| 其他入口 | 「＋」仍可通过系统选择器添加附件。文件夹附件只在本轮读取，不申请持久权限，不自动上传整棵目录。要在某目录创建文件，可在该目录从工作区助手发起任务。设备首页和存储卷根目录均不回退到隐藏目录。 |
| 操作记录 | 执行中显示本轮工具状态和已核验的写入，空闲时可回看本对话最近一次写入。点文件看当次差异，更多菜单提供详情、逐行归属与撤销。读取、失败尝试和手动操作不计入助手写入。 |
| 目录提权 | 设置 → 工作区目录 → 目录提权。Shizuku 的 ADB 模式与 Root 身份分别核验。工作区手动只读浏览不会修改安装方式、助手授权或对话范围。 |
| 存储 | SQLite WAL 保存在应用的 noBackupFilesDir。写入前持久记录前后内容，按项目压缩、去重、分块保存。发布后复读校验才计入变更。仅恢复有疑问的记录，明确核对后才能将未确认写入算入项目。清除历史只清本项目日志和正文，文件保留。 |
| 并发 | 进程内串行发布，应用进程之间用文件锁。工具读取后保留摘要，发布前再次核对预期内容。原生路径固定父目录并在同目录暂存，SAF 依提供方能力保存和恢复旧文档。跨位置移动先核对目标再删除原件，部分完成时提示核查两处。 |
| 归属与撤销 | 按文件折算净变更，时间线保留逆操作。按对话、轮次和工具记录，手动另列。逐行跟踪与选择性撤销复用 JGit。整轮先预检，发布时逐项复查。后续改动交叠、重复行有歧义、其他项目改动或原件不符时保留现场。 |

**边界**　文本限 2 MiB，逐行处理另限 10 万行，单文件历史限 8 MiB。文件夹仅支持创建和删除可安全删除的空目录。按需访问不会扫描整台设备。外部应用、命令行、Root 和其他未走写入通道的修改无法自动归属。应用锁无法约束其他应用，跨提供方没有统一原子事务。不同授权别名指向同一文件时，以实际内容核验为准，外部写入再恢复到相同字节的过程可能无法识别。项目历史包含原文，清除后无法再撤销。

**验证入口**　Android 仪器测试位于 `app/src/androidTest/java/com/alky/aide/incremental`。MonitoredFilesTest 覆盖集合持久化、重命名和撤销。WorkspaceSelectionUiTest 通过 selectionProbe=yes 在隔离模拟器验证文件注入、移出及越界写入拦截。DeviceJournalTest 覆盖竞争、恢复、归属和撤销，DeviceFilesTest 和 DeviceTurnTest 覆盖路径、文件提供方、助手范围和文档输出。DevicePanelsUiTest 通过 probeShared=yes 验证临时目录的文件操作。DeviceAgentUiTest 用本机 HTTPS 服务模拟模型返回，在实际共享目录测试审批中途外部改写、重新读取、再写入和撤销，仅在全新测试模拟器开启共享访问和 `deviceAgentProbe=yes` 后运行。DeviceProjectUiTest 仅在全新可丢弃的模拟器上启用 `deviceProbe=yes`。共享目录及真实系统选择器测试需独立测试设备、已授予共享目录权限以及 `probeShared=yes` 和 `probeDocumentsUi=yes`。

---

## 早期选型记录与原型

以下保留原型测量和后续设想。原型截图、限制和规划仅对应当时的验证版本，当前功能以上表为准。

## 1. 手机端体验

以「夜读方案」为例。第一段对话让助手写入配色，第二段对话调大字号，用户最后手动改了页边距。三个文件分散在文档、下载和应用私有目录。项目页保留发生过的五次操作，摘要按三个文件去重。用户撤销配色时，字号和页边距应继续保留。

| [文件视图](images/incremental-files.png) | [项目变更](images/incremental-changes.png) | [逐行归属](images/incremental-blame.png) |
| --- | --- | --- |
| <img src="images/incremental-files.png" width="238" alt="设备位置和最近修改"> | <img src="images/incremental-changes.png" width="238" alt="按对话组织变更"> | <img src="images/incremental-blame.png" width="238" alt="当前归属和历史差异"> |

截图来自隔离模拟器中运行的 Miuix 测试界面。三个入口使用临时目录，示例对话和操作来源由测试注入。测试可以打开当前目录、点选历史记录和撤销最近的手动编辑。底栏和文件夹模式为示意，完整设备导航、真实模型调用、按行跳转和全局撤销仍需产品接入。

### 开关、目录和返回

- 顶栏项目名旁保留一个小标识。点项目名展开原有半屏项目选择器，在当前项目下放「文件夹 / 项目增量」单选控件。旧项目仍以文件夹打开。首次增量项目可从第一句目标自动命名，用户可改名、归档或切回原工程。只切视图，不搬文件、不补扫历史、不初始化仓库。
- 保存两套编辑器和导航状态。未保存的文本留在原文档草稿中，切换不会代为发布。执行中的任务始终使用启动时的项目、对话、目标和授权，切屏不会将后续写入记到另一个项目。忙碌时原项目显示执行标识。
- 文件半屏优先列当前目录、最近触及的文件和收藏位置。下拉进入全屏后保留当前行、展开面包屑，显示类型、大小、时间、只读或待授权状态。设备首页聚合内部共享存储、可移除卷、已授权目录、AIDE 工作目录和可选的系统只读入口。长按显示适用操作。空目录、无权限、存储卡拔出分别提示。
- 返回顺序为筛选 → 上一级目录 → 设备首页 → 编辑器。按目录记住滚动位置。默认只在当前目录筛选，另提供「本项目已改文件」。搜索整个授权位置必须主动触发，可停止，结果不自动归档。目录按需加载，超大目录分批出首屏，后台补排序，切换时取消旧查询。

### Git 页和助手

- 「Git」半屏首屏展示本项目净变更和需处理的冲突。展开后按最近对话分组，可切换「按文件 / 按对话 / 时间线」。组内按轮次、并行工具批次和调用细分。手动修改独立成组。A、M、D、R 对应新建、修改、删除、移动或重命名，另用状态表示外部改动、已撤销、仅有记录、权限失效。
- 点记录在原编辑器打开**当次**红绿差异。上半区显示**当前版本**的逐行归属。点行可回到对话和工具回执，点删除行可同时查到原始作者和删除者。重复保存合并成一条可展开摘要，底层操作和时间不丢。没有已确认修改的对话不占变更列表。
- 对话末尾使用「修改 3 个文件 · 2 个位置」一类摘要，按实际数量显示。提供查看、撤销本轮、保留为检查点。只有缺少授权、无法可靠撤销或遇到冲突时才要求额外选择。一个项目跨越若干已有 Git 仓库时，另设「关联仓库」，按仓库查看真实暂存区。导出补丁或提交时明确选择文件和仓库，绝不自动暂存已有脏改动。
- 撤销、归档、清除历史要区分。归档只收起项目，清理只删除私有记录，撤销才会改动文件。删除对话后可保留匿名来源和可撤销内容，清理界面应显示可回收空间和将失去的撤销范围。一个项目无权读取另一个项目的对话或私有快照。

## 2. 技术决策

| 决策 | 采用 | 原因与边界 |
| --- | --- | --- |
| 项目模型 | 独立项目 ID、多个会话、按操作关联文件 | 同一项目可以跨卷和跨仓库。文件夹路径只用来定位或指定构建目录。 |
| 文件访问 | 本地文件、SAF 文档、特权服务三个适配器 | 分别查询当前目录、读取版本、判断权限、按预期版本写入。文档 URI 不强转绝对路径。 |
| 变更记录 | 应用私有 SQLite，开启 WAL，按文件和项目建索引 | 复用平台 SQLite，无额外数据库运行库。单写队列处理短事务，正文与列表分开。正式版需迁移测试，可在已有 KSP/Room 统一后再换访问层。[Android SQLite](https://developer.android.com/reference/android/database/sqlite/SQLiteDatabase) |
| 文本和归属 | 复用项目已锁定的 JGit 5.13.5，使用 HistogramDiff 与三方合并 | 只比较被写入的文档，不建立设备级 Git 仓库。独立算法可直接处理内存中的行序列。[差异算法](https://archive.eclipse.org/jgit/site/5.13.0.202109080827-r/apidocs/org/eclipse/jgit/diff/HistogramDiff.html) · [三方合并](https://archive.eclipse.org/jgit/site/5.13.0.202109080827-r/apidocs/org/eclipse/jgit/merge/MergeAlgorithm.html) |
| 内容留存 | 仅在首次主动修改时保存基线，后续保存可逆差异、必要的检查点和内容摘要 | 生产方案把文本和大对象放入私有内容库，按项目去重和限额。测试用 SQLite 保存小文本前后像，便于验证。 |
| 外部变化 | 打开、写入、撤销和用户刷新时复核相关文件，必要时只观察当前目录 | Android FileObserver 仅用于刷新。inotify 不提供修改者，监听目录不递归且会丢事件，不足以做归属证据。[FileObserver](https://developer.android.com/reference/android/os/FileObserver) · [inotify 限制](https://man7.org/linux/man-pages/man7/inotify.7.html) |

**排除的方案。** 把设备根目录作为 Git 工作树会牵连状态扫描、忽略规则、权限和敏感文件。稀疏检出解决的是现有仓库的工作树范围，仍依赖仓库已有的路径模型，无法说明多个独立目录中的写入来自哪段对话。[Git sparse-checkout](https://git-scm.com/docs/git-sparse-checkout) 每轮各建私有引用适合今天的单轮撤销，但缺少跨对话同一文档的连续历史。系统级监听和定时扫描也会把下载、缓存、构建和其他应用的写入混进来。

## 3. 能访问到哪里

| 位置 | 浏览与修改策略 | 归属能力 |
| --- | --- | --- |
| AIDE 自有可编辑文件 | 按允许的业务目录提供入口，排除密钥、历史库、模型配置等内部数据 | 受控写入精确到调用 |
| Documents、Download、SD 卡、USB | 用 [StorageManager](https://developer.android.com/reference/android/os/storage/StorageManager) 获取卷及挂载状态。按现有文件权限或授权文档访问，不默认请求扩大权限 | 由写入入口确认，保存前再次校验卷和文件 |
| SAF 授权文件或目录 | 保留系统授予的 URI 权限，按提供方的读写、创建、重命名等能力显示操作。重新授权后重新定位 | 可读写且可回读时支持校验。无法保证覆盖语义时优先另存副本或只读 |
| Root / Shizuku | 保留现有根目录只读浏览。按实际 UID、挂载和逐次访问结果判断范围。系统分区、设备节点、虚拟文件系统和应用敏感目录不默认开放写入 | 只有以后通过独立、可校验的文件服务写入的目标才可归属 |
| 终端、Gradle、应用自动化 | 记录命令和运行回执。支持显式声明少量输出，优先在任务临时目录预览，再由 AIDE 写回 | 能确认的是写回动作。普通 Shell 和第三方应用在后台产生的任意副作用不作逐文件保证 |

Android 11 起，目录选择器不能授予内部卷根、部分 SD 卡根、Download 根和受限应用目录。移动或删除文档可能导致持久授权失效。即使有所有文件访问权限，也不能据此读取其他应用的私有数据。[SAF 文件与目录授权](https://developer.android.com/training/data-storage/shared/documents-files) · [所有文件访问权限](https://developer.android.com/training/data-storage/manage-all-files)

SAF 的重命名可能返回新的文档 ID，写入模式也依赖提供方。应保存返回的新 URI 并回读校验，不能假设所有提供方都支持原子替换。[DocumentsContract](https://developer.android.com/reference/android/provider/DocumentsContract#renameDocument(android.content.ContentResolver,%20android.net.Uri,%20java.lang.String)) · [ContentResolver](https://developer.android.com/reference/android/content/ContentResolver)

Root 仍受 SELinux 等条件约束。若通过 Play 分发，已有的 MANAGE_EXTERNAL_STORAGE 声明也需满足用途和审核条件，因此 SAF 路线必须独立可用。[Android SELinux](https://source.android.com/docs/security/features/selinux) · [Play 权限政策](https://support.google.com/googleplay/android-developer/answer/10467955)

## 4. AIDE 现有代码需要改哪里

| 现有路径 | 已核实的行为 | 增量模式的处理 |
| --- | --- | --- |
| [Workspace.kt](../app/src/main/java/com/alky/aide/workspace/Workspace.kt) 和 [WorkspaceStorage.kt](../app/src/main/java/com/alky/aide/workspace/WorkspaceStorage.kt) | 单一 checkout、项目内相对路径约束、递归枚举，部分新项目会自动生成网页文件。自选目录会转换成本地 File | 保留原有边界。另设项目会话和文档访问层，通过可选的构建目录连接旧工程。任何时候都不能给 Workspace.root 传入设备根 |
| [WorkspaceDirectory.kt](../app/src/main/java/com/alky/aide/workspace/WorkspaceDirectory.kt) 和 [WorkspaceFilesPage.kt](../app/src/main/java/com/alky/aide/feature/workspace/WorkspaceFilesPage.kt) | 前者建立完整目录索引，后者已有单层目录列表、返回动画和操作入口 | 复用后者的交互，改用按目录加载。半屏和整页共用同一页数据，按文档 ID 保持动画身份 |
| [Studio.kt](../app/src/main/java/com/alky/aide/Studio.kt) 和 [ChatTimeline.kt](../app/src/main/java/com/alky/aide/chat/ChatTimeline.kt) | 已有 thread、turn、工具卡片 ID。write_file、replace_at、部分 Kotlin 生成经快照写入。编辑器 flushEditor 和新建有直接写路径 | 派发工具时绑定不可变来源。自动刷盘仍归原始手动编辑，不能因 AI 请求触发保存而把它算给 AI。接受行内建议时区分 AI 提议与用户采纳 |
| [TurnSnapshots.kt](../app/src/main/java/com/alky/aide/filesystem/journal/TurnSnapshots.kt) | 私有裸仓按轮记录 before/after，现有 write 先提交快照再调用 save。若 save 失败，可能留下未落盘的候选记录 | 旧数据继续走原读取与撤销逻辑，不猜测历史跨轮顺序。增量模式由统一写入结果生成对话摘要和 Git 列表，避免双写两套快照 |
| [WorkspaceFileActions.kt](../app/src/main/java/com/alky/aide/workspace/WorkspaceFileActions.kt) 和 [WorkspaceAssets.kt](../app/src/main/java/com/alky/aide/media/WorkspaceAssets.kt) | 有直接移动、复制、删除和媒体发布路径 | 接入同一写入层，按结果记录创建、删除、移动和产物。编辑器草稿、自动缓存和临时文件不计入 |
| [ProjectGit.kt](../app/src/main/java/com/alky/aide/git/ProjectGit.kt) 和 [WorkspaceDiffEditor.kt](../app/src/main/java/com/alky/aide/workspace/WorkspaceDiffEditor.kt) | 真实仓库或 history.git 都绑定工作树。差异页已有对话和 Git 两种来源 | 增加按事件 ID 的差异来源。项目变更页查本地索引。只在进入真实仓库后运行 git status |
| [DeviceAccess.kt](../app/src/main/java/com/alky/aide/device/DeviceAccess.kt)、[RootBrowser.kt](../app/src/main/java/com/alky/aide/device/RootBrowser.kt) | 目前特权目录入口通过固定命令取只读名称列表 | 改成带类型、大小、权限和分页的结构化返回。目录列表不能直接作为文件写入能力 |
| [ToolReviewGate.kt](../app/src/main/java/com/alky/aide/core/permissions/ToolReviewGate.kt)、[AgentWorkflow.kt](../app/src/main/java/com/alky/aide/chat/AgentWorkflow.kt)、[TermuxRuntime.kt](../app/src/main/java/com/alky/aide/runtime/termux/TermuxRuntime.kt) | 模型当前按项目路径调用工具，终端有独立进程和工作目录 | 增量模式由 AIDE 分配文档句柄，按项目、工具、已授权位置与操作类型审查。旧的同名路径授权不可跨位置复用。终端回执只提供执行信息，[Termux RUN_COMMAND](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent) 不提供完整写入清单 |

### 最小数据模型

- **项目**保存 projectId、模式、显示名、可选构建目录、归档状态。每次运行冻结项目、threadId、turnId、batchId、callId 与执行来源。重试使用稳定请求 ID，不能只凭工具名、对话标题或当前选中标签推断来源。
- **文档**使用稳定内部 ID，另存位置版本。普通文件记录设备用户、卷、规范化路径和身份提示。SAF 按 authority、文档 ID 和授权记录定位。跨目录同名不合并，同一路径删除后重建产生新版本。确认的移动延续原身份，复制创建新身份并附来源。外部改名不凭相似度自动合并。多路径或多提供方无法可靠判断同一文件时，提示重新确认。
- **操作**按设备本地递增序号排序，包含项目、会话、轮次、调用、来源、操作类型、文档、旧新位置、前后版本、状态和可选逆操作 ID。移动的两端属于同一动作。多文件操作都有组 ID。跨项目只共享冲突检测所需的文件头信息，展示对方来源时默认显示「其他项目」，不泄露文件内容。
- **内容与索引**分离。首屏按 projectId + state + seq 倒序分页，只读路径、状态、行数和来源。进入细节才按文档版本读取前后像。正式版在私有非备份目录存放内容，按项目隔离，敏感内容另作保护。原文、凭据和路径不写入遥测。清理时优先释放无引用内容，对待恢复事务和用户保留的检查点不自动裁剪。

### 写入、崩溃恢复和撤销

1. 用户只浏览目录或读取文件时，不复制内容、不生成基线。助手默认只获得用户主动引用或该项目允许的文件信息。新位置由用户选取或按既有审批机制确认，无需手工维护跟踪列表。模式切换不改变授权级别。
2. 主动改动先验证权限、文件类型、预期版本和空间。按文档 ID 串行化，同一移动操作按固定顺序锁住两端。拒绝目录穿越、未核实的符号链接和特殊设备。可写目录涉及其他进程时还需基于文件描述符的检查，单次 canonicalPath 比较无法消除检查和写入之间的竞争。
3. 先落盘恢复材料及 pending 记录，再进行目标文件更新。普通文件优先在同目录临时写、同步并替换，保留可支持的元数据。重新校验实际结果后才标记 applied。只有成功且确实变化的操作进入项目统计。失败、取消、相同内容和仅生成的建议都不算修改。[SQLite 原子提交](https://www.sqlite.org/atomiccommit.html) 的保证只覆盖数据库事务，[AtomicFile](https://developer.android.com/reference/android/util/AtomicFile) 也不提供并发互斥。
4. 重启只检查未结束操作。文件与旧版相同记为未应用，与新版相同记为结果一致待核实，两者都不相同标为冲突。授权丢失先标记不可访问。不要把文件缺失与权限不足一律视为删除。跨卷移动按复制、校验、删除分步记录，任一步中断都能说清哪边保留了文件。
5. 撤销生成新的反向记录，保留原时间线。整轮撤销先预检全部目标，再按依赖倒序执行，过程中重新校验。跨卷、跨提供方无法承诺一次性全成全败，必须有逐文件进度和中断续做。删除目录默认仅支持空目录，整树移动可记录路径前缀变化，不为它遍历和复制整棵树。
6. 旧操作撤销以该操作完成后的版本为基线、当前内容为本地、操作前的版本为目标做三方合并。逐步检查后续历史，若相同行被改过又改回，也要提示冲突。对二进制、大文件、重复行歧义、外部改写或缺失基线，降级为预览差异、保留当前文件或另存副本。不得向真实文件写入冲突标记。

### 逐行归属的可信度

复用 [Git blame 的最后修改语义](https://git-scm.com/docs/git-blame)，来源细化到本项目的具体操作。用相邻版本的行差异传递未改行的来源，新行和替换行关联写入事件。删除行留在历史差异里。已确认的撤销恢复旧行归属，时间线另记撤销者。文件在两次受控写入之间发生变化时，只把差异段标为外部或未知，不能把整份文件归给下一次保存的助手。

现有行的「谁最后改过」、当次的「谁提议、谁采纳」和仓库的「哪位提交者」分别展示。Git 提交只有在对应内容可验证时才作为额外参考。复制、格式化、重复段落和无日志的外部修改可能无法精确还原作者，界面明确显示未知。文本优先沿用当前 2 MiB 以内的 UTF-8 编辑范围，二进制默认显示文件级操作和大小，是否可恢复取决于是否保留原始内容。

## 5. 原型验收

[记录、归属与撤销测试](../app/src/androidTest/java/com/alky/aide/incremental/IncrementalWorkspaceProbe.kt) · [Miuix 交互原型](../app/src/androidTest/java/com/alky/aide/incremental/IncrementalWorkspacePreviewTest.kt)

Android 17 / API 37 隔离模拟器，原生 Kotlin、Android SQLite WAL 和项目现有 JGit。使用随机创建的临时目录，没有把设备挂为仓库。最终 7 项存储测试和 1 项界面测试全部通过，另复跑两轮存储测试。涉及共享存储的用例仅在隔离模拟器上临时启用已有的所有文件访问权限，之后恢复默认，检查公共测试目录已移除。

| 实验 | 结果和证据 |
| --- | --- |
| 公共 Documents、Download 和应用私有目录各一个 Main.kt | 每处新建、修改、逐行核验、撤销。三个独立目标、九条成功记录。普通测试另覆盖无特殊权限的应用专属外部目录 |
| 两段对话、一次手动编辑、一次外部改写、另一项目继续编辑 | 重开数据库后仍保留正确的逐行标签。查询项目 A 时未计入项目 B 的事件。仅浏览和原样保存不生成变更 |
| 选择性撤销 | 后续在开头插行、末尾手改时，仅还原中间的早先操作。重叠修改和改回原文的已知重叠均拦截。检测到外部变更时不覆盖 |
| 中断恢复 | 模拟落盘前、落盘后和落盘后被外部改写三种断点，重开数据库并重复恢复。三种结果分别标记，原文件不被额外改写 |
| 原生交互 | 切到增量，浏览目录，点 Git 历史中的首次配色与最近手改，两个 diff 正确区分。点撤销恢复页边距并重新核验其余行 |
| 主动修改范围 | 同一测试空间另放 1,000 个无关文件。记录器的目标读取集合只有一个路径，代码不遍历工作区。该计数不包含数据库自身、测试数据生成及清理，也不代表系统调用总数 |

### 耗时与迭代

每轮在应用专属外部存储连续改一个约 3.9 KB、301 行的测试文件 32 次。列表查询交替读取完整前后像和仅取摘要，先预热一对，再各测 12 次，取排序后的第 6 个值。归属为单次按需重算。单位均为毫秒。

| 轮次 | 写入 P50 | 写入 P95 | 完整列表热查询 | 摘要热查询 | 逐行重算 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1 | 3.148 | 7.178 | 0.788 | 0.171 | 16.738 |
| 2 | 3.115 | 7.456 | 0.737 | 0.167 | 16.632 |
| 3 | 2.845 | 7.021 | 0.761 | 0.175 | 17.146 |

摘要列表增加覆盖索引后无需反复装载正文。重放时跳过前一版与下一次写入前完全相同的内容。三方合并产生的公共片段使用基线坐标，需映射回当前行号，不能直接当成当前行。本轮针对插行导致的归属偏移加入了回归测试。

这些数据用于判断线程和存储设计，不能预测整页首帧、真实手机、大型仓库或 SAF 云端性能。正式版采用工作线程计算差异，按文档版本缓存行区间，只保留可见文件的小型缓存。建议每累计约 32 次变更或差异总量接近原文大小就生成检查点，后续按设备实测调整。项目列表使用游标翻页，避免一进入页面就重放历史。

### 复测与未覆盖项

普通仪器测试无需新增权限。以下命令在 Windows 仓库根目录执行，Gradle 仅连接隔离模拟器时运行。

~~~powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.alky.aide.IncrementalWorkspaceProbe,com.alky.aide.IncrementalWorkspacePreviewTest"
~~~

公共目录测试默认跳过。仅在已授权的独立测试设备加上参数 `-Pandroid.testInstrumentationRunnerArguments.probeShared=yes`。截屏加 `-Pandroid.testInstrumentationRunnerArguments.probePreview=yes`。使用 `adb logcat -d -s WorkspaceProbe:I` 查看耗时。测试代码只接受预先创建的测试根和单层文件名，不是可直接用于设备的通用文件服务。

尚未覆盖真实模型调用、任意深度目录、SAF 提供方、Root 写入、外置卡热插拔、并发进程竞争、真实断电、加密内容库及超长历史。原型限定小于等于 64 KiB 的测试文本。早期操作的选择性撤销限同项目、连续、无重复行且以 LF 结尾的测试文本，遇到歧义停止。模拟中断是人为截断保存步骤并重开数据库，未测试系统强杀或磁盘故障。

## 6. 推荐上线顺序

1. **先接正常用户的最短路径。** 保留旧文件夹模式，增加独立增量项目和模式切换。优先 AIDE 自有目录、用户选取的文档及已获权限的共享目录。接入原生和 Codex 的受控文本写入、手动保存、项目变更页和安全的最新操作撤销。验证切换项目、授权失效、低空间、中断恢复和现有工程构建互不影响。
2. **再补全分散修改。** 加入移动、删除、复制、媒体产物、关联 Git 仓库、归属跳转和逐段撤销。用真实手机验证大目录首屏、移动存储、并行调用、重复行、二进制和长历史。真实仓库的 reset、checkout、stash 等批量操作单独展示，不把受影响的全部文件归给当前对话。
3. **最后扩展命令与特权位置。** 为可控工具链引入暂存输出和明确的写回清单。无法确认的命令副作用只显示执行记录。特权目录先完成可读性和元数据验证，只有能保证权限、文件属性、校验和失败保护的目标再开放写入。以「有证据的改动能找到，没把握的改动不冒认，任何自动撤销不覆盖已知冲突」作为上线验收标准。
