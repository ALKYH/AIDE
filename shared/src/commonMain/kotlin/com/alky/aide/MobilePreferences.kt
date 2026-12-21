package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Serializable
internal data class MobilePreferences(
    val theme: String = "跟随系统",
    val labels: Boolean = true,
    val numbers: Boolean = true,
    val font: Int = 14,
    val indent: Int = 4,
    val nativeGlass: Boolean = true,
    val launch: String = "Chat",
    val direct: DirectProfile = DirectProfile(),
    val workspaceAddress: String = "",
    val rememberWorkspace: Boolean = false,
)

@Composable
internal fun PreferencePage(title: String, back: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val bar = MiuixScrollBehavior()
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = title, color = Color.Transparent, scrollBehavior = bar, defaultWindowInsetsPadding = false,
            navigationIcon = { if (back != null) MobileIcon("back", "返回", click = back) })
        Column(Modifier.fillMaxWidth().weight(1f).nestedScroll(bar.nestedScrollConnection)
            .verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(WorkbenchGap), content = content)
    }
}

@Composable
internal fun SettingsIndexMobile(
    page: String, go: (String) -> Unit, prefs: MobilePreferences, update: (MobilePreferences) -> Unit,
    chat: MobileChat, directory: () -> Unit, history: () -> Unit, conversation: () -> Unit, connect: @Composable () -> Unit
) {
    val info = chat.info
    val model = chat.selected
    PreferencePage(page.ifEmpty { "设置" }, if (page.isEmpty()) null else ({ go("") })) {
        when (page) {
            "" -> {
                StudioSection("界面与交互") {
                    StudioLink("sun", "个性化", "主题与导航栏") { go("个性化") }
                    StudioLink("code", "编辑器") { go("编辑器") }
                }
                StudioSection("项目与构建") {
                    StudioLink("files", "工作区目录", info?.name ?: "本机 · Documents/AIDE", open = directory)
                    StudioLink("tiles", "开发环境", "远程工作区、Git 与构建任务") { go("开发环境") }
                }
                StudioSection("对话与助手") {
                    StudioLink("model", "模型服务", model.ifEmpty { "本地命令" }) { go("模型服务") }
                    StudioLink("chat", "对话偏好", "项目指令、上下文、生成与阅读") { go("对话偏好") }
                    StudioLink("settings", "助手权限与数据", "工具授权、草稿与历史清理") { go("助手权限与数据") }
                    StudioLink("history", "对话历史", enabled = !chat.active, open = history)
                }
                StudioSection("应用信息") { StudioLink("info", "关于") { go("关于") } }
            }
            "个性化" -> StudioSection("外观") {
                val modes = listOf("跟随系统", "浅色", "深色")
                WindowDropdownPreference(items = modes, title = "主题", selectedIndex = modes.indexOf(prefs.theme),
                    onSelectedIndexChange = { update(prefs.copy(theme = modes[it])) })
                val pages = mapOf("Chat" to "对话", "Editor" to "工作区", "Output" to "构建", "Settings" to "设置")
                PreferenceChoice("启动页面", pages.keys.toList(), prefs.launch, label = { pages.getValue(it) }) {
                    update(prefs.copy(launch = it))
                }
                SwitchPreference(prefs.nativeGlass, { update(prefs.copy(nativeGlass = it)) }, "原生玻璃底栏")
                SwitchPreference(prefs.labels, { update(prefs.copy(labels = it)) }, "底栏文字")
            }
            "编辑器" -> StudioSection("代码编辑") {
                val sizes = listOf(12, 14, 16, 18, 20)
                val indents = listOf(2, 4, 8)
                WindowDropdownPreference(items = sizes.map { "$it sp" }, title = "字体大小", selectedIndex = sizes.indexOf(prefs.font),
                    onSelectedIndexChange = { update(prefs.copy(font = sizes[it])) })
                WindowDropdownPreference(items = indents.map { "$it 空格" }, title = "缩进", selectedIndex = indents.indexOf(prefs.indent),
                    onSelectedIndexChange = { update(prefs.copy(indent = indents[it])) })
                SwitchPreference(prefs.numbers, { update(prefs.copy(numbers = it)) }, "行号")
            }
            "开发环境" -> connect()
            "模型服务" -> ModelPage(chat, prefs.direct, { update(prefs.copy(direct = it)) },
                { go("开发环境") }, conversation)
            "对话偏好" -> ConversationPreferences(chat, false)
            "助手权限与数据" -> ConversationPreferences(chat, true)
            "关于" -> StudioSection("AIDE") {
                BasicComponent(title = "AIDE for iOS", summary = "开发预览 · Kotlin Multiplatform")
                BasicComponent(title = "开源许可", summary = "Apache License 2.0")
            }
        }
    }
}

internal fun MobileChat.lastOutput(): Receipt? = live ?: thread.turns.asReversed()
    .firstOrNull { it.receipts.isNotEmpty() }?.receipts?.last()

@Composable
internal fun LogView(receipt: Receipt?, running: Boolean) {
    val scroll = rememberScrollState()
    val c = MiuixTheme.colorScheme
    LaunchedEffect(receipt?.text) { scroll.scrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(receipt?.name ?: "暂无执行记录", color = if (receipt?.failed == true) Color(0xffcb5454) else c.primary,
            style = MiuixTheme.textStyles.subtitle)
        SelectionContainer {
            Text(receipt?.text?.ifBlank { if (running) "执行中…" else "无输出" } ?: "运行任务后可在这里查看当前对话的工具输出。",
                Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(scroll),
                fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
internal fun OutputPage(chat: MobileChat, task: String, choose: (String) -> Unit,
    enabled: Boolean, dirty: Boolean, run: () -> Unit, settings: () -> Unit, conversation: () -> Unit) {
    val tasks = chat.info?.tasks.orEmpty()
    PreferencePage("构建与发布") {
        Card(Modifier.fillMaxWidth()) {
            if (tasks.isEmpty()) StudioLink("cloud", if (chat.info == null) "连接远程工作区" else "开发环境",
                if (chat.info == null) "连接开发主机后选择构建任务" else "主机尚未配置任务", open = settings)
            else WindowDropdownPreference(items = tasks, title = "远程任务", selectedIndex = tasks.indexOf(task),
                enabled = !chat.active, onSelectedIndexChange = { choose(tasks[it]) })
        }
        if (tasks.isNotEmpty()) StudioSection("执行步骤") {
            BasicComponent(title = task, summary = if (dirty) "请先保存工作区中的修改" else "在 ${chat.info?.name} 所在主机执行")
            Box(Modifier.padding(start = 16.dp, bottom = 14.dp)) {
                Action("运行方案", enabled && !dirty, true, run)
            }
        }
        StudioSection("运行结果") {
            LogView(chat.lastOutput(), chat.live != null)
            if (chat.active) BasicComponent(title = "停止当前轮次", onClick = chat::stop)
            StudioLink("chat", "查看完整对话", open = conversation)
        }
    }
}
