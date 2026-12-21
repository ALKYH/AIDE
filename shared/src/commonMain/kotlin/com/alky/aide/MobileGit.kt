package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class MobilePatch(val name: String, val text: String, val editable: Boolean)

private data class Confirmation(val action: String, val value: String, val title: String)

@Composable
internal fun ColumnScope.MobileGit(
    project: RemoteProject, busy: Boolean, dirty: Boolean,
    run: (suspend () -> Unit) -> Unit, refreshFiles: suspend () -> Unit,
    patch: MobilePatch?, changePatch: (MobilePatch?) -> Unit, back: () -> Unit, open: (String) -> Unit,
) {
    val pages = gitPages.keys.toList()
    var tab by remember { mutableIntStateOf(pages.indexOf("变更")) }
    var view by remember { mutableStateOf<GitView?>(null) }
    var prompt by remember { mutableStateOf<Confirmation?>(null) }
    var input by remember(tab) { mutableStateOf("") }
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val allowed = !busy && !dirty
    fun load() = run { view = project.git() }
    var requested by remember(project) { mutableStateOf(false) }
    LaunchedEffect(project, busy, patch) {
        if (!requested && !busy && patch == null) {
            requested = true
            load()
        }
    }

    fun apply(action: String, value: String) {
        prompt = null
        run {
            view = project.git(action, value)
            input = ""
            if (action in listOf("switch", "branch", "pull", "apply", "stash")) refreshFiles()
        }
    }
    if (patch != null) {
        WorkbenchToolbar({
            Text(patch.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }) {
            if (patch.editable) MobileIcon("code", "编辑", !busy) { open(patch.name) }
            MobileIcon("back", "返回") { changePatch(null) }
        }
        PatchPanel(patch.text)
        return
    }
    WorkbenchToolbar({
        Text(view?.branch ?: "Git", style = styles.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }) {
        MobileIcon("refresh", "刷新", !busy) { load() }
        MobileIcon("close", "返回工作区", click = back)
    }
    if (dirty) Text("请先保存编辑，再操作 Git", color = colors.primary, style = styles.footnote1)
    TabRow(pages, tab, { tab = it; prompt = null })
    val repo = view ?: return
    val confirm = prompt
    if (confirm != null) {
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
            Text(confirm.title, style = styles.subtitle)
            Text(confirm.value, style = styles.body2, maxLines = 4)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("取消") { prompt = null }
                Action("确认", allowed, true) { apply(confirm.action, confirm.value) }
            }
        }
    }
    val scroll = rememberScrollState()
    val lanes = repo.commits.maxOfOrNull { maxOf(it.before.size, it.after.size) } ?: 1
    val label = pages[tab]
    key(tab) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 56.dp)) {
            if (label in listOf("变更", "分支", "储藏") && confirm == null) item {
                val (action, field, button) = when (label) {
                    "变更" -> Triple("commit", "提交说明", "提交")
                    "分支" -> Triple("branch", "分支名", "新建")
                    else -> Triple("stash", "储藏说明", "储藏")
                }
                Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(input, { input = it }, Modifier.weight(1f), label = field, singleLine = true)
                    Action(button, allowed && input.isNotBlank() &&
                        (action != "commit" || repo.changes.any { it.index != null }), true) {
                        prompt = Confirmation(action, input.trim(), if (action == "branch") "创建并切换分支" else button)
                    }
                }
            }
            when (label) {
                "变更" -> for (staged in listOf(true, false)) {
                    val rows = repo.changes.filter { (if (staged) it.index else it.worktree) != null }
                    val layer = if (staged) "暂存区" else "工作区"
                    item { Text("$layer · ${rows.size}", Modifier.padding(vertical = 10.dp), style = styles.footnote1, color = colors.primary) }
                    items(rows, key = { layer + it.path }) { row ->
                        val state = (if (staged) row.index else row.worktree).orEmpty()
                        val old = if (staged) row.indexFrom else row.worktreeFrom
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(gitLetter(state), Modifier.width(25.dp), color = colors.primary, fontFamily = FontFamily.Monospace)
                            Column(Modifier.weight(1f).clickable(enabled = !busy) {
                                run {
                                    changePatch(MobilePatch(row.path, project.diff(row.path, staged), state != "删除"))
                                }
                            }.padding(vertical = 4.dp)) {
                                Text(row.path, style = styles.body1, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(old?.let { "原路径 · $it" } ?: state, style = styles.footnote1, color = colors.onBackgroundVariant)
                            }
                            Action(if (staged) "取消暂存" else "暂存", allowed && confirm == null) {
                                apply(if (staged) "unstage" else "stage", row.path)
                            }
                        }
                    }
                }
                "提交图" -> {
                    if (repo.commits.isEmpty()) item { Text("尚无提交") }
                    items(repo.commits, key = { it.id }) { node ->
                        Row(Modifier.fillMaxWidth().height(64.dp).clickable(enabled = !busy) {
                            run { changePatch(MobilePatch(node.title, project.diff(commit = node.id), false)) }
                        }, verticalAlignment = Alignment.CenterVertically) {
                            CommitLanes(node, lanes, scroll, listOf(colors.primary, Color(0xffbf8732),
                                Color(0xff9473c3), colors.onBackgroundVariant), colors.background)
                            Column(Modifier.weight(1f)) {
                                Text(node.title, style = styles.main, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(node.id.take(7), node.author, node.refs.joinToString()).joinToString("  "),
                                    style = styles.footnote1, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                "分支" -> items(repo.branches) { branch ->
                    WorkbenchToolbar({ Text(branch, maxLines = 2) }) {
                        if (branch == repo.branch) Text("当前", color = colors.primary)
                        else Action("切换", allowed) { prompt = Confirmation("switch", branch, "切换分支") }
                    }
                }
                "远程" -> {
                    if (repo.remotes.isEmpty()) item { Text("请在服务端为项目配置远程仓库") }
                    items(repo.remotes) { origin ->
                        WorkbenchToolbar({ Text(origin.name, maxLines = 1) }) {
                            listOf("fetch" to "获取", "pull" to "拉取", "push" to "推送").forEach { (op, title) ->
                                Action(title, allowed) { prompt = Confirmation(op, origin.name, "$title · ${repo.branch}") }
                            }
                        }
                    }
                }
                "储藏" -> {
                    if (repo.stashes.isEmpty()) item { Text("暂无储藏") }
                    items(repo.stashes) { stash ->
                        WorkbenchToolbar({ Text(stash.title, maxLines = 2) }) {
                            Action("应用", allowed) { prompt = Confirmation("apply", stash.id, "应用并保留储藏") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.PatchPanel(patch: String) {
    val lines = remember(patch) { diffLines(patch) }
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 56.dp)) {
        items(lines) { line ->
            val ink = when (line.sign) {
                '+' -> if (dark) Color(0xff91e5ad) else Color(0xff136c3c)
                '-' -> if (dark) Color(0xffffb4aa) else Color(0xffaf2929)
                '@' -> colors.primary
                else -> colors.onSurface
            }
            SelectionContainer {
                Text((line.new ?: line.old)?.toString()?.padStart(4).orEmpty() + " " + line.sign + line.text,
                    Modifier.fillMaxWidth().background(ink.copy(alpha = if (line.sign == ' ') 0f else .1f)).padding(3.dp),
                    color = ink, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            }
        }
    }
}

@Composable
internal fun ColumnScope.GitPreview(repo: GitView?, enabled: Boolean, show: (String, Boolean, Boolean) -> Unit) {
    val c = MiuixTheme.colorScheme
    if (repo == null) {
        Text("读取仓库中…", Modifier.padding(16.dp), color = c.onBackgroundVariant)
        return
    }
    Text("${repo.branch} · ${repo.changes.size} 项变更", Modifier.padding(10.dp), maxLines = 1,
        overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.body2)
    LazyColumn(Modifier.weight(1f)) {
        if (repo.changes.isEmpty()) item { Text("工作区干净", Modifier.padding(12.dp), color = c.onBackgroundVariant) }
        for (staged in listOf(false, true)) {
            items(repo.changes.filter { (if (staged) it.index else it.worktree) != null }) { row ->
                val status = (if (staged) row.index else row.worktree).orEmpty()
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(enabled = enabled) {
                    show(row.path, staged, status == "删除")
                }, verticalAlignment = Alignment.CenterVertically) {
                    Text(gitLetter(status), Modifier.width(26.dp), color = c.primary, fontFamily = FontFamily.Monospace)
                    Text(row.path, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (staged) "已暂存" else status, style = MiuixTheme.textStyles.footnote1, color = c.onBackgroundVariant)
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.FileBrowser(index: DirectoryIndex, expanded: Set<String>, expand: (Set<String>) -> Unit,
    current: String?, dirty: (String) -> Boolean, enabled: Boolean, open: (String) -> Unit,
    refresh: () -> Unit, create: () -> Unit, back: (() -> Unit)?) {
    val colors = MiuixTheme.colorScheme
    val visible = remember(index, expanded) { index.visible(expanded) }
    WorkbenchToolbar({
        Text("项目文件", style = MiuixTheme.textStyles.subtitle)
    }) {
        MobileIcon("plus", "新建文件", enabled, click = create)
        MobileIcon("refresh", "刷新", enabled, click = refresh)
        if (back != null) MobileIcon("close", "返回编辑器", click = back)
    }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 56.dp)) {
        if (visible.isEmpty()) item { Text("暂无文件", color = colors.onBackgroundVariant) }
        items(visible, key = { it }) { file ->
            val folder = file in index.folders
            val selected = file == current
            val ink = if (selected) colors.primary else colors.onSurface
            Row(Modifier.fillMaxWidth().background(if (selected) colors.primary.copy(.08f) else Color.Transparent,
                androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                .clickable(enabled = enabled) {
                    if (folder) expand(if (file in expanded) expanded - file else expanded + file) else open(file)
                }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TreeGuides(file, index, colors.onSurface)
                StudioGlyph(if (!folder) "file" else if (file in expanded) "down" else "files", 18, tint = ink)
                Text(file.substringAfterLast('/'), Modifier.weight(1f), color = ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.body1)
                if (dirty(file)) Text("未保存", color = colors.primary, style = MiuixTheme.textStyles.footnote1)
                if (selected) StudioGlyph("check", 16, tint = ink)
                Spacer(Modifier.width(4.dp))
            }
        }
    }
}
