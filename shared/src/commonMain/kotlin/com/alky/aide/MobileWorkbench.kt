package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.CircleShape
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.window.WindowBottomSheet
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal interface ConversationArchive {
    suspend fun load(id: String): ChatBook
    suspend fun save(id: String, book: ChatBook)
}

private data class Session(val remote: RemoteProject, val info: ServiceInfo, val address: String)

@Composable
internal fun MobileWorkbench(
    files: ProjectFiles, archive: ConversationArchive, connect: (String, String) -> RemoteProject, initialPage: String,
    initialPreferences: MobilePreferences, fixture: RemoteProject? = null, savePreferences: (MobilePreferences) -> Unit
) {
    var prefs by remember { mutableStateOf(initialPreferences) }
    val dark = when (prefs.theme) {
        "深色" -> true
        "浅色" -> false
        else -> isSystemInDarkTheme()
    }
    AideMiuixTheme(
        dark, if (dark) Color(0xff8bd7b5) else Color(0xff14674f),
        if (dark) Color(0xff003827) else Color.White,
        if (dark) Color(0xff21533f) else Color(0xffceefdf),
        if (dark) Color(0xffceefdf) else Color(0xff113e2e),
        secondaryText = if (dark) Color(0xffbdccc2) else Color(0xff51635b)
    ) {
        var session by remember { mutableStateOf<Session?>(null) }
        var address by remember { mutableStateOf("") }
        LaunchedEffect(fixture) {
            if (fixture != null) session = Session(fixture, fixture.info(), "http://127.0.0.1:18765")
        }
        key(session) {
            val id = session?.let { it.address + "\n" + it.info.project } ?: "local"
            var book by remember { mutableStateOf<ChatBook?>(null) }
            var loadError by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(id) {
                try { book = archive.load(id) }
                catch (e: Exception) { loadError = e.message ?: "无法读取历史记录" }
            }
            val data = book
            if (data != null) {
                ProjectScreen(session?.remote ?: files, dark, session, address, data,
                    persist = { if (loadError == null) archive.save(id, it) }, switchSession = { next ->
                        if (next != null) address = next.address
                        session = next
                    }, connect = connect, initialPage = initialPage, prefs = prefs,
                    update = { prefs = it; savePreferences(it) })
            } else if (loadError != null) {
                Column(Modifier.safeDrawingPadding().padding(24.dp)) {
                    Text("历史记录读取失败 · $loadError")
                    Action("返回本机", session != null) { session = null }
                    Action("以临时会话打开") { book = ChatBook() }
                }
            }
        }
    }
}

@Composable
private fun ProjectScreen(
    files: ProjectFiles, dark: Boolean, session: Session?, address: String, initial: ChatBook,
    persist: suspend (ChatBook) -> Unit, switchSession: (Session?) -> Unit,
    connect: (String, String) -> RemoteProject, initialPage: String,
    prefs: MobilePreferences, update: (MobilePreferences) -> Unit
) {
    val start = if (session != null) Page.Files else Page.entries.find { it.name == initialPage } ?: Page.Chat
    var page by remember { mutableStateOf(start) }
    var workspace by remember { mutableStateOf(start.takeIf { it.tab == 1 } ?: Page.Editor) }
    var git by remember { mutableStateOf(start == Page.Git) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    val surfaces = LocalMobileSurfaces.current
    var terminalOpen by remember { mutableStateOf(initialPage == "Terminal" && session != null) }
    var sheet by remember { mutableStateOf("") }
    var settings by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    var task by remember { mutableStateOf(session?.info?.tasks?.firstOrNull().orEmpty()) }
    var preview by remember { mutableStateOf<GitView?>(null) }
    var diff by remember { mutableStateOf<MobilePatch?>(null) }
    var assistant by remember { mutableStateOf(false) }
    var names by remember { mutableStateOf(emptyList<String>()) }
    var name by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<Document?>(null) }
    val drafts = remember { mutableStateMapOf<String, Document>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var endpoint by remember { mutableStateOf(address) }
    var token by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles

    fun switch(to: Page) {
        focus.clearFocus()
        panel = null
        sheet = ""
        assistant = false
        if (to.tab == 1) {
            workspace = to
            if (to != Page.Editor) git = to == Page.Git
        }
        page = to
    }

    fun launchFileAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                error = e.message ?: "文件操作失败"
                if (active == null && page == Page.Editor) switch(Page.Files)
            } finally {
                busy = false
            }
        }
    }

    suspend fun open(path: String, navigate: Boolean = true) {
        val draft = drafts[path] ?: Document(path, withContext(Dispatchers.Default) { files.read(path) })
        active?.takeIf { !it.dirty }?.let { drafts.remove(it.name) }
        drafts[path] = draft
        active = draft
        if (navigate) { diff = null; showSearch = false; switch(Page.Editor) }
    }

    suspend fun refresh() {
        val paths = withContext(Dispatchers.Default) { files.list() }
        val doc = active
        names = paths
        if (doc != null && !doc.dirty) {
            val next = if (doc.name in paths) withContext(Dispatchers.Default) { files.read(doc.name) } else null
            if (!doc.dirty && active === doc && next != doc.text) {
                drafts.remove(doc.name)
                active = next?.let { Document(doc.name, it).also { current -> drafts[doc.name] = current } }
            }
        }
    }

    val chat = remember {
        MobileChat(session?.remote, session?.info, initial, { drafts[it]?.dirty == true }, ::refresh)
    }
    val dirty = drafts.values.any { it.dirty }
    val available = !busy && !chat.active
    LaunchedEffect(chat) {
        snapshotFlow { chat.book }.conflate().collect { book ->
            try { persist(book) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "历史记录保存失败" }
            delay(350)
        }
    }

    LaunchedEffect(files) {
        launchFileAction {
            if (session != null) {
                refresh()
            } else {
                names = withContext(Dispatchers.Default) {
                    files.list().ifEmpty {
                        files.save("Main.kt", "fun main() {\n    println(\"Hello, AIDE!\")\n}\n", null)
                        listOf("Main.kt")
                    }
                }
                open(names.firstOrNull { it == "Main.kt" } ?: names.first(), navigate = false)
            }
        }
    }

    val doc = active
    val title = session?.info?.name ?: "我的项目"
    val tasks = session?.info?.tasks.orEmpty()
    val known = remember(names) { names.toSet() }
    val extra = drafts.keys.filterNot { it in known }
    val fileList = remember(known, extra) { indexDirectory(known + extra) }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(doc?.name) { doc?.let { expanded = expanded + directoryParents(it.name) } }
    fun settingsPage(next: String) { settings = next; switch(Page.Settings) }
    fun showPanel(target: Panel) {
        focus.clearFocus()
        assistant = false
        panel = if (panel == target) null else target
    }
    fun showSheet(next: String) {
        focus.clearFocus()
        panel = null
        assistant = false
        sheet = next
    }
    fun expand() { diff = null; switch(if (git) Page.Git else Page.Files) }
    fun chooseFile(path: String) { launchFileAction { open(path) } }
    fun refreshFiles() = launchFileAction { refresh() }
    fun runTask() {
        if (!available || dirty || task !in tasks) return
        chat.runTask(scope, task)
    }
    val connection: @Composable () -> Unit = {
        StudioSection("远程工作区") {
            if (session != null) {
                BasicComponent(title = title, summary = session.address)
                BasicComponent(title = "交互式 Shell", summary = if (session.info.terminal)
                    "主机已启用 · 从右上角终端连接" else "主机未启用 · 需要独立的 AIDE_SHELL_TOKEN")
                BasicComponent(title = "断开并返回本机", enabled = available && !dirty, onClick = {
                    launchFileAction { persist(chat.book); switchSession(null) }
                })
            } else Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("在同一仓库编辑文件、管理 Git 和运行任务。本机文件不会自动上传。",
                    style = styles.body2, color = colors.onBackgroundVariant)
                val fields = TextFieldDefaults.textFieldColors(labelColor = colors.onBackgroundVariant)
                TextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = "HTTPS 服务地址", colors = fields, singleLine = true)
                TextField(token, { token = it }, Modifier.fillMaxWidth(), label = "连接令牌 · 仅本次会话", colors = fields,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), singleLine = true)
                Action("连接", available && !dirty && endpoint.isNotBlank() && token.isNotEmpty(), true) {
                    focus.clearFocus()
                    val url = endpoint
                    val secret = token
                    launchFileAction {
                        val project = connect(url, secret)
                        val info = project.info()
                        persist(chat.book)
                        token = ""
                        switchSession(Session(project, info, bridgeAddress(url)))
                    }
                }
            }
            if (dirty) BasicComponent(title = "请先保存工作区中的修改")
        }
    }
    val browser: @Composable ColumnScope.(Boolean) -> Unit = { compact ->
        FileBrowser(fileList, expanded, { expanded = it }, doc?.name, { drafts[it]?.dirty == true },
            !busy, ::chooseFile, ::refreshFiles, { showSheet("新建文件") },
            if (!compact && doc != null) ({ switch(Page.Editor) }) else null)
    }
    val openDirectory = panel == Panel.Directory && git
    LaunchedEffect(openDirectory, session, available) {
        if (openDirectory && session != null && available) {
            try { preview = session.remote.git() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message; panel = null }
        }
    }
    val paper = if (dark) Color(0xff111814) else Color(0xfff9faf7)
    val wash = Brush.verticalGradient(listOf(lerp(paper, colors.tertiaryContainer, .22f), paper),
        endY = with(LocalDensity.current) { 210.dp.toPx() })
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > WindowInsets.navigationBars.getBottom(LocalDensity.current)
    Column(Modifier.fillMaxSize().background(wash).safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        StudioProjectBar(page.tab, panel != null, leading = { spacious ->
            when (page.tab) {
                0 -> Box(Modifier.padding(start = 10.dp)) { MobileWordmark() }
                1 -> {
                    MobileIcon(if (git) "graph" else "files", "文件与 Git") { showPanel(Panel.Directory) }
                    if (spacious) MobileIcon("play", "构建项目") { switch(Page.Output) }
                }
                2 -> MobileIcon("release", "选择远程任务") {
                    if (tasks.isEmpty()) settingsPage("开发环境") else showSheet("远程任务")
                }
            }
        }, trailing = {
            if (page == Page.Chat) MobileIcon("history", "对话历史", !chat.active) { showPanel(Panel.History) }
            if (page.tab == 1) Box {
                var menu by remember { mutableStateOf(false) }
                MobileIcon("more", "工作区操作") { focus.clearFocus(); panel = null; menu = true }
                WorkbenchMenu(menu, { menu = false }, buildList {
                    add(WorkbenchChoice("项目文件") { switch(Page.Files) })
                    add(WorkbenchChoice("Git") { diff = null; switch(Page.Git) })
                    add(WorkbenchChoice("构建项目") { switch(Page.Output) })
                    if (doc != null) {
                        add(WorkbenchChoice("查找与替换") { switch(Page.Editor); showSearch = true })
                        add(WorkbenchChoice(if (doc.dirty) "保存更改" else "已保存", enabled = doc.dirty && available) {
                            launchFileAction { doc.save(files) }
                        })
                    }
                }, alignEnd = true)
            }
        }, terminal = {
            Box(contentAlignment = Alignment.Center) {
                Spacer(Modifier.size(35.dp).background(colors.primary.copy(.09f),
                    androidx.compose.foundation.shape.RoundedCornerShape(13.dp)))
                MobileIcon("term", "工具详情与终端") {
                    if (surfaces == null) showSheet("终端输出")
                    else { focus.clearFocus(); panel = null; assistant = false; terminalOpen = !terminalOpen }
                }
                if (chat.active) Spacer(Modifier.align(Alignment.TopEnd).padding(6.dp).size(9.dp)
                    .background(colors.primary, CircleShape))
            }
        }) { ProjectTitle(title, panel == Panel.Projects) { showPanel(Panel.Projects) } }

        Box(Modifier.fillMaxWidth().weight(1f)) {
            Column(Modifier.fillMaxSize().semantics { if (panel != null) hideFromAccessibility() }) {
                error?.let {
                    Text(it, Modifier.fillMaxWidth().clickable { error = null }.padding(horizontal = 16.dp, vertical = 6.dp),
                        maxLines = 4, color = if (dark) Color(0xffffb4aa) else Color(0xffb3261e), style = styles.body2)
                }
                Box(Modifier.weight(1f)) {
                    PageEntrance(if (page == Page.Settings) settings else page) {
                        Column(Modifier.fillMaxSize().padding(
                            horizontal = if (page.tab < 2) WorkbenchGutter else 0.dp,
                            vertical = 0.dp).padding(bottom = if (page.tab < 2) WorkbenchGap else 0.dp),
                            verticalArrangement = Arrangement.spacedBy(WorkbenchGap)) {
                            when (page) {
                                Page.Chat -> MobileConversation(chat, doc, scope, { settingsPage("开发环境") })
                                Page.Settings -> SettingsIndexMobile(settings, { settings = it }, prefs, update,
                                    chat, { switch(Page.Files) }, { switch(Page.Chat); showPanel(Panel.History) }, connection)
                                Page.Output -> OutputPage(chat, task, { task = it }, available, dirty,
                                    ::runTask, { settingsPage("开发环境") }, { switch(Page.Chat) })
                                Page.Files -> browser(false)
                                Page.Git -> if (session == null) {
                                    WorkbenchToolbar({ Text("Git", style = styles.subtitle) }) {
                                        MobileIcon("close", "返回工作区") { switch(if (doc == null) Page.Files else Page.Editor) }
                                    }
                                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
                                        .padding(bottom = 56.dp)) { connection() }
                                } else MobileGit(session.remote, !available, dirty, ::launchFileAction,
                                    ::refresh, diff, { diff = it }, { switch(if (doc == null) Page.Files else Page.Editor) }, ::chooseFile)
                                Page.Editor -> if (doc == null) {
                                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        Action(if (busy) "正在打开项目…" else "选择项目文件", !busy) { switch(Page.Files) }
                                    }
                                } else key(doc) {
                                    EditorPanel(doc, dark, prefs, available, showSearch, { showSearch = false },
                                        { launchFileAction { doc.save(files) } }) { from, until ->
                                        val selected = doc.text.substring(from, until).take(12000)
                                        if (session == null) chat.draft("/find " + selected.substringBefore('\n').take(256))
                                        else chat.attach(Reference(attachmentLabel(doc.name, doc.text, from, until, true), selected))
                                        focus.clearFocus()
                                        assistant = true
                                    }
                                }
                            }
                        }
                    }
                    if (page.tab == 1) Box(Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 8.dp)
                        .shadow(4.dp, CircleShape)) {
                        MobileIcon("chat", "工作区助手", filled = true) { focus.clearFocus(); assistant = true }
                    }
                }
                if (!keyboard) Box(Modifier.align(Alignment.CenterHorizontally)) {
                    MobileDock(page.tab, prefs.labels) {
                        when (it) {
                            0 -> switch(Page.Chat)
                            1 -> switch(workspace)
                            2 -> switch(Page.Output)
                            3 -> settingsPage("")
                        }
                    }
                }
            }
            HeaderOverlay(panel, { panel = null }, ::expand) { shown ->
                when (shown) {
                    Panel.Projects -> {
                        WorkbenchToolbar({ Text("我的项目", style = styles.subtitle) }) {
                            MobileIcon("settings", "开发环境") { settingsPage("开发环境") }
                        }
                        BasicComponent(title = title, summary = session?.address ?: "本机 · Documents/AIDE",
                            endActions = { StudioGlyph("check", 18, tint = colors.primary) },
                            onClick = { switch(Page.Files) })
                        StudioLink("cloud", if (session == null) "连接远程工作区" else "管理远程工作区") { settingsPage("开发环境") }
                    }
                    Panel.History -> HistoryList(chat) { panel = null }
                    Panel.Directory -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TabRow(listOf("文件", "Git"), if (git) 1 else 0, { git = it == 1 }, Modifier.weight(1f))
                            MobileIcon("expand", "展开工作区", click = ::expand)
                        }
                        if (!git) browser(true)
                        else if (session == null) StudioLink("cloud", "连接远程工作区", "查看仓库变更与提交", open = ::expand)
                        else GitPreview(preview, available) { path, staged, deleted ->
                            launchFileAction {
                                diff = MobilePatch(path, session.remote.diff(path, staged), !deleted)
                                switch(Page.Git)
                            }
                        }
                    }
                }
            }
        }
    }
    WindowBottomSheet(show = assistant, title = "工作区助手", onDismissRequest = { assistant = false }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().fillMaxHeight(.58f),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(doc?.name ?: title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                MobileIcon("expand", "完整对话") { switch(Page.Chat) }
            }
            MobileConversation(chat, doc, scope, { settingsPage("开发环境") }, compact = true)
        }
    }
    WindowBottomSheet(show = sheet.isNotEmpty(), title = sheet, onDismissRequest = { sheet = "" }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (sheet) {
                "新建文件" -> {
                    TextField(name, { name = it }, Modifier.fillMaxWidth(), label = "文件名", singleLine = true)
                    Action("新建", available && (if (session == null) validFilename(name) else name.split("/").all(::validFilename))
                        && name !in fileList.paths, primary = true) {
                        val filename = name
                        sheet = ""
                        launchFileAction {
                            withContext(Dispatchers.Default) { files.save(filename, "", null) }
                            names = (names + filename).sorted()
                            name = ""
                            open(filename)
                        }
                    }
                }
                "终端输出" -> {
                    LogView(chat.lastOutput(), chat.live != null)
                    if (chat.active) Action("停止当前轮次") { chat.stop() }
                    StudioLink("play", "构建与发布") { switch(Page.Output) }
                }
                "远程任务" -> tasks.forEach { entry -> BasicComponent(title = entry, onClick = { task = entry; sheet = "" }) }
            }
        }
    }
    if (terminalOpen && surfaces != null) {
        surfaces.Terminal(session?.remote, chat, title, dark, {
            terminalOpen = false
            if (session != null && !busy && !chat.active) refreshFiles()
        }, { terminalOpen = false; settingsPage("开发环境") }, { terminalOpen = false; switch(Page.Output) })
    }
    ApprovalSheet(chat.review)
    QuestionSheet(chat.question)
}
