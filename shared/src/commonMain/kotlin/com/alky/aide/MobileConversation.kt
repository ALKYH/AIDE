package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CoroutineScope
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowBottomSheet

@Composable
internal fun ColumnScope.MobileConversation(chat: MobileChat, doc: Document?, scope: CoroutineScope,
    connect: () -> Unit, modelSettings: () -> Unit, compact: Boolean = false) {
    var sheet by remember { mutableStateOf("") }
    val thread = chat.thread
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val focus = LocalFocusManager.current
    val tasks = chat.info?.tasks.orEmpty()
    val task = chat.book.task.takeIf { it in tasks } ?: tasks.firstOrNull().orEmpty()
    val commands = buildList {
        add("/file" to "当前文件信息")
        add("/find " to "查找文件内容")
        if (chat.info != null) add("/git" to "查看 Git 变更")
        tasks.forEach { add("/run $it" to "运行任务 · $it") }
    }
    fun submit() {
        focus.clearFocus()
        if (chat.active) chat.supplement() else chat.send(scope, doc)
    }
    val state = rememberLazyListState()
    val turns = thread.turns
    val last = turns.lastOrNull()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.canScrollForward }.collect { (moving, more) ->
            if (moving) follow = !more
            if (!more) follow = true
        }
    }
    LaunchedEffect(turns.size, turns.firstOrNull()?.question, chat.options.follow) {
        follow = chat.options.follow
        if (follow && turns.isNotEmpty()) state.scrollToItem(turns.lastIndex)
    }
    LaunchedEffect(last?.answer, last?.receipts?.size, chat.live?.name, follow) {
        if (chat.options.follow && follow && turns.isNotEmpty() && !state.isScrollInProgress) {
            withFrameNanos { }
            val layout = state.layoutInfo
            val bottom = layout.visibleItemsInfo.lastOrNull { it.index == turns.lastIndex }
            if (bottom == null) state.scrollToItem(turns.lastIndex)
            else {
                val overflow = bottom.offset + bottom.size - layout.viewportEndOffset
                if (overflow > 0) state.scroll { scrollBy(overflow.toFloat()) }
            }
        }
    }
    if (turns.isEmpty()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (!compact) {
                Box(Modifier.size(58.dp).background(colors.tertiaryContainer, RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center) { StudioGlyph("skill", 30, tint = colors.onTertiaryContainer) }
                Spacer(Modifier.height(18.dp))
                Text("今天想做什么？", fontSize = 28.sp, lineHeight = 36.sp)
                Spacer(Modifier.height(20.dp))
            }
            Column(Modifier.widthIn(max = 360.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(WorkbenchGap)) {
                if (!compact) {
                    if (chat.selected.isBlank()) Prompt("model", "配置模型服务", Modifier.fillMaxWidth(), modelSettings)
                    else if (doc != null) Prompt("code", "解释当前文件", Modifier.fillMaxWidth()) {
                        chat.attach(Reference(doc.name, doc.text.take(12000)))
                        if (thread.draft.isBlank()) chat.draft("请解释这个文件的作用和主要逻辑。")
                    }
                    if (chat.info == null) Prompt("cloud", "连接远程工作区", Modifier.fillMaxWidth(), connect)
                    else if (tasks.isNotEmpty()) Prompt("play", "运行 · $task", Modifier.fillMaxWidth()) {
                        chat.draft("/run $task")
                    } else Prompt("graph", "查看 Git 变更", Modifier.fillMaxWidth()) { chat.draft("/git") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WorkbenchGap)) {
                    Prompt("file", "文件信息", Modifier.weight(1f)) { chat.draft("/file") }
                    if (chat.info != null && tasks.isNotEmpty()) Prompt("graph", "Git 变更", Modifier.weight(1f)) { chat.draft("/git") }
                    else Prompt("search", "查找内容", Modifier.weight(1f)) { chat.draft("/find ") }
                }
            }
        }
    } else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        itemsIndexed(turns) { index, turn ->
            val running = index == turns.lastIndex && chat.active
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (turn.undone) {
                    Text("已撤销 · " + turn.question.take(48), color = colors.onBackgroundVariant, style = styles.footnote1)
                    return@Column
                }
                Column(Modifier.align(Alignment.End).widthIn(max = 320.dp)
                    .background(colors.tertiaryContainer, RoundedCornerShape(20.dp,20.dp,6.dp,20.dp)).padding(14.dp,10.dp)) {
                    turn.reference?.let { Text(it.label, style = styles.footnote1, color = colors.onTertiaryContainer) }
                    SelectionContainer { Text(turn.question, color = colors.onTertiaryContainer, style = styles.body1) }
                }
                turn.supplements.forEach { Text("补充 · $it", style = styles.body2, color = colors.primary) }
                if (turn.steps.isNotEmpty()) {
                    val steps = remember(turn.steps) { planSteps(turn.steps) }
                    var expanded by remember { mutableStateOf(false) }
                    Card(Modifier.fillMaxWidth().clickable { expanded = !expanded }, insideMargin = PaddingValues(12.dp)) {
                        Text("任务清单 · ${steps.count { it.status == PlanStatus.Done }}/${steps.size}", color = colors.primary)
                        for (step in steps) if (expanded || step.status == PlanStatus.Active) {
                            Text("${step.status.label} · ${step.text}", style = styles.body2)
                        }
                    }
                }
                turn.receipts.forEachIndexed { i, receipt ->
                    if (chat.options.receipts || receipt.failed) key(i, receipt.name) { ToolReceipt(receipt, false) }
                }
                if (running) chat.live?.let { ToolReceipt(it, true) }
                if (turn.answer.isNotBlank()) {
                    Text(turn.model.ifBlank { "AIDE" }, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.primary, style = styles.footnote1)
                    SelectionContainer { if (chat.options.markdown) ReplyText(turn.answer) else Text(turn.answer) }
                } else if (running && chat.live == null) Text("处理中…", style = styles.body2, color = colors.primary)
                if (!chat.active) {
                    if (turn.error.isNotEmpty()) Text(turn.error, style = styles.body2, color = colors.onBackgroundVariant)
                    turn.edits.forEach { edit ->
                        ToolReceipt(Receipt("已修改 · ${edit.path}", editDiff(edit)), false)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Action("从此轮分支") { chat.newThread(index) }
                        Action(if (turn.edits.isEmpty()) "撤回对话" else "撤销修改") { chat.undo(scope, index) }
                        if (turn.error.isNotBlank()) {
                            Action("重试") { focus.clearFocus(); chat.retry(scope, doc, turn) }
                            if (turn.model.isNotBlank()) Action("检查模型") { modelSettings() }
                        }
                    }
                }
            }
        }
    }
    if (chat.queued.isNotEmpty()) Text("待补充 · ${chat.queued}", maxLines = 1, style = styles.footnote1)
    if (chat.notice.isNotEmpty()) Text(chat.notice, Modifier.clickable { chat.notice = "" }, style = styles.body2)
    val draft = thread.draft
    val suggestions = commands.filter { it.first.startsWith(draft, true) && it.first != draft }
    if (chat.active) top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth())
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
        thread.reference?.let { ref ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StudioGlyph("file", 16)
                Text(ref.label.substringAfterLast('/'), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                MobileIcon("close", "移除引用") { chat.attach(null) }
            }
        }
        if (draft.startsWith("/") && suggestions.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                suggestions.forEach { (command, title) -> Action(title) { chat.draft(command) } }
            }
        }
        BasicTextField(draft, chat::draft, Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp)
            .semantics { contentDescription = "消息" }, maxLines = if (compact) 2 else 5,
            textStyle = styles.body1.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            decorationBox = { inner ->
                Box {
                    if (draft.isEmpty()) Text(if (chat.active) "补充本轮要求" else "发送消息",
                        color = colors.onBackgroundVariant, style = styles.body1)
                    inner()
                }
            })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!chat.active) MobileIcon("plus", "添加上下文与操作") { sheet = "上下文与操作" }
            Row(Modifier.weight(1f).clickable(enabled = !chat.active) {
                if (chat.selected.isEmpty()) modelSettings() else sheet = "模型服务"
            }.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(chat.selected.ifBlank { "本地命令" }, Modifier.weight(1f, fill = false).padding(start = 6.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.primary, style = styles.body2)
                StudioGlyph("down", 14, tint = colors.primary)
            }
            if (chat.active) MobileIcon("stop", "停止", click = chat::stop)
            if (!chat.active || draft.isNotBlank()) MobileIcon(if (chat.active) "steer" else "send",
                if (chat.active) "补充" else "发送", draft.isNotBlank() && chat.queued.isEmpty(), true, ::submit)
        }
    }
    WindowBottomSheet(show = sheet.isNotEmpty(), title = sheet, onDismissRequest = { sheet = "" }) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 370.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (sheet) {
                "模型服务" -> {
                    item { StudioLink("settings", "管理模型服务") { sheet = ""; modelSettings() } }
                    items(chat.models) { model ->
                        Action(model, primary = chat.selected == model) { chat.model(model); sheet = "" }
                    }
                }
                "上下文与操作" -> {
                    if (doc != null) item {
                        Action("引用当前文件 · " + doc.name.substringAfterLast('/')) {
                            chat.attach(Reference(doc.name, doc.text.take(12000)))
                            sheet = ""
                        }
                    }
                    items(commands) { (command, title) ->
                        Action(title) { chat.draft(command); sheet = "" }
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuestionSheet(prompt: Clarification?) {
    if (prompt == null) return
    var answer by remember(prompt) { mutableStateOf("") }
    WindowBottomSheet(show = true, title = "回答问题", onDismissRequest = { prompt.response.complete("") }) {
        Column(Modifier.navigationBarsPadding().imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(prompt.question, Modifier.heightIn(max = 140.dp).verticalScroll(rememberScrollState()))
            TextField(answer, { answer = it.take(4000) }, Modifier.fillMaxWidth(), label = "回答", maxLines = 4)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("跳过") { prompt.response.complete("") }
                Action("发送", answer.isNotBlank(), true) { prompt.response.complete(answer) }
            }
        }
    }
}

@Composable
internal fun ApprovalSheet(review: Review?) {
    WindowBottomSheet(show = review != null, title = review?.title ?: "工具确认",
        onDismissRequest = { review?.decision?.complete(false) }) {
        if (review != null) Column(Modifier.navigationBarsPadding()) {
            SelectionContainer {
                Text(review.detail, Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("拒绝") { review.decision.complete(false) }
                Action("仅允许这一次", primary = true) { review.decision.complete(true) }
            }
        }
    }
}

@Composable
private fun ToolReceipt(item: Receipt, running: Boolean) {
    var expanded by remember(item) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val colors = MiuixTheme.colorScheme
    LaunchedEffect(running, scroll.maxValue) { if (running) scroll.scrollTo(scroll.maxValue) }
    Card(Modifier.fillMaxWidth().clickable(enabled = !running) { expanded = !expanded },
        insideMargin = PaddingValues(12.dp)) {
        Text(item.name + if (running) " · 执行中" else if (expanded) "  ▴" else "  ▾",
            style = MiuixTheme.textStyles.body2, color = if (item.failed) Color(0xffce5555) else colors.primary)
        if (running || expanded) {
            SelectionContainer {
                Text(item.text, Modifier.fillMaxWidth().heightIn(min = if (running) 124.dp else 0.dp, max = 176.dp)
                    .verticalScroll(scroll), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            }
        } else Text(item.text.trim().lineSequence().lastOrNull().orEmpty(), maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = colors.onBackgroundVariant, style = MiuixTheme.textStyles.footnote1)
    }
}

private fun editDiff(edit: FileEdit): String {
    val left = edit.before.lines()
    val right = edit.after.lines()
    val common = minOf(left.size, right.size)
    val start = (0 until common).firstOrNull { left[it] != right[it] } ?: common
    var end = 0
    while (end < common - start && left[left.lastIndex - end] == right[right.lastIndex - end]) end++
    return (left.subList(start, left.size - end).map { "- $it" } +
        right.subList(start, right.size - end).map { "+ $it" }).joinToString("\n")
}

@Composable
private fun ReplyText(source: String) {
    val theme = MiuixTheme.colorScheme
    val dark = theme.background.luminance() < .5f
    val rich = remember(source, dark) {
        buildAnnotatedString {
            var code = false
            source.lines().forEachIndexed { index, line ->
                if (line.startsWith("```")) {
                    code = !code
                    return@forEachIndexed
                }
                if (index > 0 && length > 0) append('\n')
                when {
                    code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp,
                        background = theme.onSurface.copy(alpha = .06f))) { append(highlight(AnnotatedString(line), dark).text) }
                    line.startsWith("#") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 19.sp)) {
                        append(line.trimStart('#', ' '))
                    }
                    else -> {
                        var cursor = 0
                        for (m in inline.findAll(line)) {
                            append(line.substring(cursor, m.range.first))
                            if (m.value.startsWith("`")) withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = theme.primary)) {
                                append(m.value.trim('`'))
                            } else withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(m.value.trim('*')) }
                            cursor = m.range.last + 1
                        }
                        append(line.substring(cursor))
                    }
                }
            }
        }
    }
    Text(rich, style = MiuixTheme.textStyles.body1)
}

private val inline = Regex("""`[^`]+`|\*\*[^*]+\*\*""")

@Composable
private fun Prompt(icon: String, title: String, modifier: Modifier, click: () -> Unit) {
    Button(click, modifier, minHeight = 48.dp, colors = ButtonDefaults.buttonColors(),
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
        StudioGlyph(icon, 18)
        Spacer(Modifier.width(WorkbenchGap))
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.body2)
    }
}

@Composable
internal fun ColumnScope.HistoryList(chat: MobileChat, close: () -> Unit) {
    var remove by remember { mutableIntStateOf(-1) }
    WorkbenchToolbar({ Text("最近对话", style = MiuixTheme.textStyles.subtitle) }) {
        MobileIcon("plus", "新对话", !chat.active) { chat.newThread(); close() }
    }
    LazyColumn(Modifier.weight(1f)) {
        itemsIndexed(chat.book.threads) { i, entry ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable(enabled = !chat.active) { chat.select(i); close() }.padding(10.dp)) {
                    Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (i == 0) "当前对话" else "${entry.turns.size} 轮",
                        style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onBackgroundVariant)
                }
                Action(if (remove == i) "确认删除" else "删除", !chat.active) {
                    if (remove == i) { chat.removeThread(i); remove = -1 } else remove = i
                }
            }
        }
    }
}
