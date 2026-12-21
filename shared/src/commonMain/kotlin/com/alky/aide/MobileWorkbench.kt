package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal interface ConversationArchive {
    suspend fun load(id: String): ChatBook
    suspend fun save(id: String, book: ChatBook)
}

private data class Session(val remote: RemoteProject, val info: ServiceInfo, val address: String)
private enum class Page(val title: String) { Files("文件"), Editor("编辑器"), Git("Git"), Chat("对话") }

@Composable
internal fun MobileWorkbench(
    files: ProjectFiles, archive: ConversationArchive, connect: (String, String) -> RemoteProject, initialPage: String
) {
    val dark = isSystemInDarkTheme()
    AideMiuixTheme(
        dark, if (dark) Color(0xff70e1b4) else Color(0xff006c50),
        if (dark) Color(0xff003827) else Color.White,
        if (dark) Color(0xff13483b) else Color(0xffcef5e6),
        if (dark) Color(0xffcef5e6) else Color(0xff003827)
    ) {
        var session by remember { mutableStateOf<Session?>(null) }
        var address by remember { mutableStateOf("") }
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
                    }, connect = connect, initialPage = initialPage)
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
    connect: (String, String) -> RemoteProject, initialPage: String
) {
    var page by remember { mutableStateOf(if (session == null) Page.Editor else Page.Files) }
    var names by remember { mutableStateOf(emptyList<String>()) }
    var name by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<Document?>(null) }
    val drafts = remember { mutableStateMapOf<String, Document>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tasksOpen by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf(address) }
    var token by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles

    fun switch(to: Page) {
        focus.clearFocus()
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
                if (active == null) switch(Page.Files)
            } finally {
                busy = false
            }
        }
    }

    suspend fun open(path: String) {
        val draft = drafts[path] ?: Document(path, withContext(Dispatchers.Default) { files.read(path) })
        active?.takeIf { !it.dirty }?.let { drafts.remove(it.name) }
        drafts[path] = draft
        active = draft
        switch(Page.Editor)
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
                open(names.firstOrNull { it == "Main.kt" } ?: names.first())
                page = Page.entries.firstOrNull { it.name == initialPage } ?: Page.Editor
            }
        }
    }

    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding()
        .padding(horizontal = WorkbenchGutter), verticalArrangement = Arrangement.spacedBy(WorkbenchGap)) {
        val doc = active
        if (page != Page.Chat) WorkbenchToolbar(leading = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = colors.primary)) { append("A") }
                    append("IDE")
                }, fontWeight = FontWeight.Bold, style = styles.title2)
                Spacer(Modifier.width(12.dp))
                Text(if (page == Page.Files || page == Page.Git) session?.info?.name ?: "本机项目" else doc?.name.orEmpty(),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = styles.body1)
            }
        }, actions = {
            if (session?.info?.tasks?.isNotEmpty() == true && page in listOf(Page.Editor, Page.Files)) {
                Action("运行", available && !dirty) { tasksOpen = true }
            }
            if (doc != null && page == Page.Editor) {
                Action(if (doc.dirty) "保存" else "已保存", doc.dirty && available, primary = true) {
                    launchFileAction { doc.save(files) }
                }
            } else if (page == Page.Files) {
                Action("刷新", available) {
                    launchFileAction { refresh() }
                }
            } else if (page == Page.Git && session != null) {
                Action("断开", available && !dirty) {
                    launchFileAction { persist(chat.book); switchSession(null) }
                }
            }
        })
        error?.let {
            Text(it, Modifier.fillMaxWidth().clickable { error = null }.padding(6.dp),
                color = if (dark) Color(0xffffb4aa) else Color(0xffb3261e), style = styles.body2)
        }
        when {
            page == Page.Git && session == null -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(WorkbenchGap)) {
                    Text("连接远程工作区", style = styles.title2)
                    Text("在同一仓库编辑文件、管理 Git 和运行任务。本机文件不会自动上传。",
                        style = styles.body2, color = colors.onBackgroundVariant)
                    TextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = "HTTPS 服务地址", singleLine = true)
                    TextField(token, { token = it }, Modifier.fillMaxWidth(), label = "连接令牌 · 仅本次会话",
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), singleLine = true)
                    if (dirty) Text("请先保存本机文件", style = styles.body2)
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
            }
            page == Page.Git && session != null -> MobileGit(session.remote, !available, dirty, ::launchFileAction,
                ::refresh) { path -> launchFileAction { open(path) } }
            page == Page.Chat -> MobileConversation(chat, doc, scope)
            page == Page.Files -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(name, { name = it }, Modifier.weight(1f), label = "文件名", singleLine = true)
                    Action("新建", available && (if (session == null) validFilename(name) else name.split("/").all(::validFilename)) && name !in names, primary = true) {
                        val filename = name
                        launchFileAction {
                            withContext(Dispatchers.Default) { files.save(filename, "", null) }
                            names = (names + filename).sorted()
                            name = ""
                            open(filename)
                        }
                    }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items((names + drafts.keys).distinct(), key = { it }) { file ->
                        Card(Modifier.fillMaxWidth().clickable(enabled = !busy) {
                            launchFileAction { open(file) }
                        }, insideMargin = PaddingValues(16.dp)) {
                            Text(file, color = if (file == doc?.name) colors.primary else colors.onSurface,
                                style = styles.main)
                            if (drafts[file]?.dirty == true) Text("未保存", style = styles.footnote1)
                        }
                    }
                }
            }
            doc == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(if (busy) "正在打开项目…" else "请在文件页打开一个文件")
            }
            page == Page.Editor -> key(doc) {
                EditorPanel(doc, dark) { from, until ->
                    val selected = doc.text.substring(from, until).take(12000)
                    if (session == null) chat.draft("/find " + selected.substringBefore('\n').take(256))
                    else chat.attach(Reference(attachmentLabel(doc.name, doc.text, from, until, true), selected))
                    switch(Page.Chat)
                }
            }
        }
        if (tasksOpen) top.yukonga.miuix.kmp.window.WindowBottomSheet(
            show = true, title = "运行远程任务", onDismissRequest = { tasksOpen = false }
        ) {
            LazyColumn(Modifier.heightIn(max = 320.dp).navigationBarsPadding()) {
                items(session?.info?.tasks.orEmpty()) { task ->
                    Action("运行 · $task", available && !dirty) {
                        tasksOpen = false
                        switch(Page.Chat)
                        chat.runTask(scope, task)
                    }
                }
            }
        }
        ApprovalSheet(chat.review)
        QuestionSheet(chat.question)
        TabRow(Page.entries.map { it.title }, page.ordinal, { switch(Page.entries[it]) },
            modifier = Modifier.padding(bottom = 8.dp))
    }
}

@Composable
private fun ColumnScope.EditorPanel(doc: Document, dark: Boolean, search: (Int, Int) -> Unit) {
    var query by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    var jump by remember { mutableStateOf<SourceIssue?>(null) }
    var index by remember { mutableIntStateOf(0) }
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    if (showSearch) {
        val hits = remember(query, doc.text) { findInText(doc.name, doc.text, query, 1000) }
        val current = index.coerceAtMost((hits.size - 1).coerceAtLeast(0))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(query, { query = it; index = 0 }, Modifier.weight(1f), label = "查找", singleLine = true)
            TextField(replacement, { replacement = it }, Modifier.weight(1f), label = "替换为", singleLine = true)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (hits.isEmpty()) "无匹配" else "${current + 1} / ${hits.size}",
                Modifier.weight(1f), style = styles.footnote1)
            Action("定位", hits.isNotEmpty()) { jump = hits[current] }
            Action("下一处", hits.size > 1) { index = (current + 1) % hits.size; jump = hits[index] }
            Action("替换", hits.isNotEmpty()) {
                val hit = hits[current]
                doc.edit(replaceAt(doc.text, hit.line, hit.column, query, replacement, true))
                jump = hit
            }
        }
    }
    CodePane(doc.name, doc.text, doc::edit, 14, 4, dark, colors.primary,
        styles.body2.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp,
            lineHeight = 21.sp, color = colors.onSurface),
        jump, { jump = null }, {}, frame = { content ->
            Card(Modifier.weight(1f).fillMaxWidth()) { content() }
        }) { position, selection, indent ->
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(position, style = styles.footnote2, color = colors.onBackgroundVariant)
            Action("撤销", doc.history.canUndo(doc.text)) { doc.undo() }
            Action("重做", doc.history.canRedo(doc.text)) { doc.redo() }
            Action(if (showSearch) "收起" else "查找") { showSearch = !showSearch }
            Action("缩进", click = indent)
            if (!selection.collapsed) Action("引用选区") { search(selection.min, selection.max) }
        }
    }
}
