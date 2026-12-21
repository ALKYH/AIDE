package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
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
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class Page(val title: String) { Files("文件"), Editor("编辑器"), Chat("对话") }

@Composable
internal fun MobileWorkbench(files: ProjectFiles) {
    val dark = isSystemInDarkTheme()
    AideMiuixTheme(
        dark, if (dark) Color(0xff70e1b4) else Color(0xff006c50),
        if (dark) Color(0xff003827) else Color.White,
        if (dark) Color(0xff13483b) else Color(0xffcef5e6),
        if (dark) Color(0xffcef5e6) else Color(0xff003827)
    ) {
        ProjectScreen(files, dark)
    }
}

@Composable
private fun ProjectScreen(files: ProjectFiles, dark: Boolean) {
    var page by remember { mutableStateOf(Page.Editor) }
    var names by remember { mutableStateOf(emptyList<String>()) }
    var name by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<Document?>(null) }
    val drafts = remember { mutableStateMapOf<String, Document>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var transcript by remember { mutableStateOf("") }
    var command by remember { mutableStateOf("") }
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

    LaunchedEffect(files) {
        launchFileAction {
            names = withContext(Dispatchers.Default) {
                files.list().ifEmpty {
                    files.save("Main.kt", "fun main() {\n    println(\"Hello, AIDE!\")\n}\n", null)
                    listOf("Main.kt")
                }
            }
            open(names.firstOrNull { it == "Main.kt" } ?: names.first())
        }
    }

    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding()
        .padding(horizontal = WorkbenchGutter), verticalArrangement = Arrangement.spacedBy(WorkbenchGap)) {
        val doc = active
        WorkbenchToolbar(leading = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = colors.primary)) { append("A") }
                    append("IDE")
                }, fontWeight = FontWeight.Bold, style = styles.title2)
                Spacer(Modifier.width(12.dp))
                Text(if (page == Page.Files) "本机项目" else doc?.name.orEmpty(),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = styles.body1)
            }
        }, actions = {
            if (doc != null && page == Page.Editor) {
                Action(if (doc.dirty) "保存" else "已保存", doc.dirty && !busy, primary = true) {
                    launchFileAction { doc.save(files) }
                }
            } else if (page == Page.Files) {
                Action("刷新", !busy) {
                    launchFileAction { names = withContext(Dispatchers.Default) { files.list() } }
                }
            }
        })
        error?.let {
            Text(it, Modifier.fillMaxWidth().clickable { error = null }.padding(6.dp),
                color = if (dark) Color(0xffffb4aa) else Color(0xffb3261e), style = styles.body2)
        }
        when {
            page == Page.Files -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(name, { name = it }, Modifier.weight(1f), label = "文件名", singleLine = true)
                    Action("新建", !busy && validFilename(name) && name !in names, primary = true) {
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
                EditorPanel(doc, dark) { query ->
                    command = "/find " + query.take(128)
                    switch(Page.Chat)
                }
            }
            else -> {
                val rows = remember { ConversationRows() }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(rows.read(transcript, false), key = { it.offset }) { row ->
                        val user = row.role == "你"
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
                            Card(Modifier.fillMaxWidth(if (user) .8f else .95f), insideMargin = PaddingValues(14.dp)) {
                                Text(if (user) "你" else "AIDE · 本地", color = colors.primary, style = styles.footnote1)
                                SelectionContainer { Text(row.body, style = styles.body1) }
                            }
                        }
                    }
                }
                Text("本地命令 · 未连接模型", color = colors.onBackgroundVariant, style = styles.footnote1)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action("文件信息") { command = "/file" }
                    Action("查找") { command = "/find " }
                    Action("清空", transcript.isNotEmpty()) { transcript = "" }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(command, { command = it.take(512) }, Modifier.weight(1f), label = "输入命令", singleLine = true)
                    Action("发送", command.isNotBlank(), primary = true) {
                        val text = command.trim()
                        val reply = localReply(doc, text)
                        val turn = "你 · " + encodeChatLine(text) + "\n\n助手 · " + encodeChatLine(reply)
                        transcript = if (transcript.isEmpty()) turn else transcript + "\n\n" + turn
                        command = ""
                    }
                }
            }
        }
        TabRow(Page.entries.map { it.title }, page.ordinal, { switch(Page.entries[it]) },
            modifier = Modifier.padding(bottom = 8.dp))
    }
}

@Composable
private fun ColumnScope.EditorPanel(doc: Document, dark: Boolean, search: (String) -> Unit) {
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
            if (!selection.collapsed) Action("引用选区") { search(doc.text.substring(selection.min, selection.max)) }
        }
    }
}

@Composable
private fun Action(text: String, enabled: Boolean = true, primary: Boolean = false, click: () -> Unit) {
    TextButton(text, click, enabled = enabled, minHeight = 44.dp, minWidth = 48.dp,
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
        colors = if (primary) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors())
}
