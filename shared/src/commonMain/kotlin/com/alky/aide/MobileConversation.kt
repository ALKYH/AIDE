package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
internal fun ColumnScope.MobileConversation(chat: MobileChat, doc: Document?, scope: CoroutineScope) {
    var sheet by remember { mutableStateOf("") }
    var remove by remember { mutableIntStateOf(-1) }
    val thread = chat.thread
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val focus = LocalFocusManager.current
    val tasks = chat.info?.tasks.orEmpty()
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
    WorkbenchToolbar({
        Text(chat.info?.name ?: "本地命令", maxLines = 1, overflow = TextOverflow.Ellipsis, style = styles.subtitle)
    }) {
        Action("历史", !chat.active) { sheet = "最近对话" }
        Action("新对话", !chat.active) { chat.newThread() }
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
    LaunchedEffect(turns.size, thread.title) { follow = true; if (turns.isNotEmpty()) state.scrollToItem(turns.lastIndex) }
    LaunchedEffect(last?.answer, last?.receipts?.size, chat.live?.name, follow) {
        if (follow && turns.isNotEmpty() && !state.isScrollInProgress) {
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
            Text("今天想做什么？", style = styles.title2)
            Spacer(Modifier.height(14.dp))
            if (chat.info == null) {
                Text("在 Git 页连接远程工作区后即可使用模型", color = colors.onBackgroundVariant, style = styles.footnote1)
                Action("查看文件信息") { chat.draft("/file") }
            } else {
                Action("查看 Git 变更") { chat.draft("/git") }
                for (task in tasks.take(2)) Action("运行 $task") { chat.draft("/run $task") }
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
                turn.receipts.forEachIndexed { i, receipt -> key(i, receipt.name) { ToolReceipt(receipt, false) } }
                if (running) chat.live?.let { ToolReceipt(it, true) }
                if (turn.answer.isNotBlank()) {
                    Text("AIDE", color = colors.primary, style = styles.footnote1)
                    SelectionContainer { ReplyText(turn.answer) }
                } else if (running && chat.live == null) Text("处理中…", style = styles.body2, color = colors.primary)
                if (!chat.active) {
                    if (turn.error.isNotEmpty()) Text(turn.error, style = styles.body2, color = colors.onBackgroundVariant)
                    turn.edits.forEach { edit ->
                        ToolReceipt(Receipt("已修改 · ${edit.path}", editDiff(edit)), false)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Action("从此轮分支") { chat.newThread(index) }
                        Action(if (turn.edits.isEmpty()) "撤回对话" else "撤销修改") { chat.undo(scope, index) }
                        if (turn.error.isNotBlank()) Action("重试") {
                            chat.draft(turn.question)
                            chat.attach(turn.reference)
                            submit()
                        }
                    }
                }
            }
        }
    }
    if (chat.queued.isNotEmpty()) Text("待补充 · ${chat.queued}", maxLines = 1, style = styles.footnote1)
    if (chat.notice.isNotEmpty()) Text(chat.notice, Modifier.clickable { chat.notice = "" }, style = styles.body2)
    thread.reference?.let { ref ->
        Action("${ref.label.substringAfterLast('/')}  ×") { chat.attach(null) }
    }
    val draft = thread.draft
    val suggestions = commands.filter { it.first.startsWith(draft, true) && it.first != draft }
    if (draft.startsWith("/") && suggestions.isNotEmpty()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            suggestions.forEach { (command, title) -> Action(title) { chat.draft(command) } }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Action("＋", !chat.active) { sheet = "上下文与操作" }
        TextField(draft, chat::draft, Modifier.weight(1f), label = if (chat.active) "补充要求" else "发送消息",
            maxLines = 4, useLabelAsPlaceholder = true, insideMargin = DpSize(12.dp, 10.dp))
        if (chat.active) Action("停止") { chat.stop() }
        if (!chat.active || draft.isNotBlank()) Action(if (chat.active) "补充" else "发送",
            draft.isNotBlank() && chat.queued.isEmpty(), true, ::submit)
    }
    if (chat.info != null) Text(chat.book.model.ifBlank { "未配置模型" } + "  ▾",
        Modifier.clickable(enabled = !chat.active) { sheet = "模型服务" }.padding(6.dp),
        color = colors.onBackgroundVariant, style = styles.footnote1)
    WindowBottomSheet(show = sheet.isNotEmpty(), title = sheet, onDismissRequest = { sheet = ""; remove = -1 }) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 370.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (sheet) {
                "最近对话" -> {
                    item { Action("新对话") { chat.newThread(); sheet = "" } }
                    itemsIndexed(chat.book.threads) { i, entry ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable { chat.select(i); sheet = ""; remove = -1 }.padding(10.dp)) {
                                Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (i == 0) "当前对话" else "${entry.turns.size} 轮", style = styles.footnote1)
                            }
                            Action(if (remove == i) "确认删除" else "删除") {
                                if (remove == i) { chat.removeThread(i); remove = -1 } else remove = i
                            }
                        }
                    }
                }
                "模型服务" -> {
                    if (chat.info?.models.isNullOrEmpty()) item { Text("服务端未配置模型") }
                    items(chat.info?.models.orEmpty()) { model ->
                        Action(model, primary = chat.book.model == model) { chat.model(model); sheet = "" }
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
    val dark = isSystemInDarkTheme()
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
