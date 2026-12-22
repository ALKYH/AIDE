package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowBottomSheet

@Composable internal fun FormBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp, 12.dp),
        verticalArrangement = Arrangement.spacedBy(WorkbenchGap), content = content)
}

@Composable internal fun SecretField(value: String, label: String, enabled: Boolean, edit: (String) -> Unit) {
    TextField(value, edit, Modifier.fillMaxWidth(), enabled = enabled, label = label, singleLine = true,
        colors = TextFieldDefaults.textFieldColors(labelColor = MiuixTheme.colorScheme.onBackgroundVariant),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        visualTransformation = PasswordVisualTransformation())
}

@Composable internal fun <T> PreferenceChoice(title: String, values: List<T>, selected: T,
    enabled: Boolean = true, label: (T) -> String = { it.toString() }, choose: (T) -> Unit) {
    WindowDropdownPreference(title = title, items = values.map(label), enabled = enabled,
        selectedIndex = values.indexOf(selected).coerceAtLeast(0), onSelectedIndexChange = { choose(values[it]) })
}

internal suspend fun testDirect(service: MobileServices, config: DirectProfile, key: String, options: ChatOptions) {
    val prompt = listOf(params("role" to "user", "content" to "Reply OK."))
    val payload = chatRequest(config.model, prompt, options.copy(instruction = ""), emptySet(), emptyList(), true)
    val result = service.http.reply(config, key, payload) {}
    require(result.value("text").isNotBlank()) { "模型未返回文本" }
}

@Composable
internal fun ModelPage(chat: MobileChat, saved: DirectProfile, persist: (DirectProfile) -> Unit,
    environment: () -> Unit, conversation: () -> Unit) {
    val service = checkNotNull(LocalServices.current)
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(if (chat.book.source == "auto" && chat.info == null) "direct" else chat.source) }
    var url by remember { mutableStateOf(saved.endpoint) }
    val savedKey = remember(saved) { service.secret("model", saved.endpoint, saved.rememberKey) }
    var key by remember { mutableStateOf(savedKey) }
    var rememberKey by remember { mutableStateOf(saved.rememberKey) }
    var model by remember { mutableStateOf(saved.model) }
    var others by remember { mutableStateOf(saved.alternatives.joinToString("\n")) }
    var timeout by remember { mutableIntStateOf(saved.timeout) }
    var hostModel by remember { mutableStateOf(chat.book.model) }
    var feedback by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Job?>(null) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var query by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val enabled = !chat.active && progress == null
    val hosts = chat.info?.models.orEmpty()

    fun config(): DirectProfile {
        val endpoint = modelEndpoint(url)
        require(model.isNotBlank() && model.trim().length <= 256) { "请输入有效的模型 ID" }
        val alternatives = others.lines().map { it.trim() }.filter { it.isNotEmpty() && it != model.trim() }.distinct()
        require(alternatives.size <= 64 && alternatives.all { it.length <= 256 }) { "快捷模型最多 64 个，每个 ID 最多 256 字符" }
        return DirectProfile(endpoint, model.trim(), alternatives, rememberKey && key.isNotBlank(), key.isNotBlank(), timeout)
    }

    fun run(operation: suspend () -> String) {
        focus.clearFocus()
        feedback = ""
        progress = scope.launch(start = CoroutineStart.LAZY) {
            try { feedback = operation() }
            catch (e: CancellationException) { feedback = "已取消"; throw e }
            catch (e: Exception) { feedback = e.message?.take(220) ?: "请求失败，请检查网络或配置" }
            finally { progress = null }
        }
        progress?.start()
    }

    StudioSection("服务提供方") {
        listOf("local" to "本地命令", "direct" to "直连模型", "host" to "开发主机").forEach { (source, title) ->
            RadioButtonPreference(title = title, selected = mode == source, enabled = enabled,
                summary = when (source) {
                    "direct" -> "在手机上调用兼容 Chat Completions 的服务"
                    "host" -> chat.info?.name ?: "通过远程工作区调用主机模型"
                    else -> "离线查看文件信息、查找内容"
                }, onClick = { mode = source; feedback = ""; confirm = false })
        }
    }
    if (mode == "direct") {
        StudioSection("服务连接") {
            FormBody {
                TextField(url, {
                    if (url != it) { key = ""; feedback = ""; url = it; models = emptyList() }
                }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, label = "HTTPS 服务地址",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
                Text("可填 /v1 基址或完整的 /chat/completions 地址。更改地址后请重新输入密钥。",
                    style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onBackgroundVariant)
                SecretField(key, "API 密钥（可选）", enabled) { key = it; feedback = "" }
                if (saved.needsKey && key.isBlank() && url == saved.endpoint) {
                    Text("未填写密钥。保存后将按无密钥服务调用。", style = MiuixTheme.textStyles.footnote1)
                }
            }
            SwitchPreference(rememberKey, { rememberKey = it }, "保存在本机钥匙串", enabled = enabled,
                summary = "关掉并保存后，密钥仅保留到本次应用退出")
            PreferenceChoice("请求超时", listOf(30, 60, 120, 180, 300), timeout, enabled, { "$it 秒" }) { timeout = it }
        }
        StudioSection("模型") {
            FormBody {
                TextField(model, { model = it; feedback = "" }, Modifier.fillMaxWidth(),
                    enabled = enabled, label = "默认模型 ID", singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                TextField(others, { others = it }, Modifier.fillMaxWidth(), label = "快捷模型 ID · 每行一个", keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    enabled = enabled, maxLines = 4)
            }
            BasicComponent(title = "获取模型列表", enabled = enabled && url.isNotBlank(), onClick = {
                run {
                    query = ""
                    models = service.http.models(modelEndpoint(url), key.trim())
                    "已获取 ${models.size} 个模型"
                }
            })
        }
    } else if (mode == "host") {
        StudioSection("远程工作区") {
            if (hosts.isEmpty()) StudioLink("cloud", if (chat.info == null) "连接开发主机" else "主机未配置模型",
                "也可选择直连模型", enabled, environment)
            else PreferenceChoice("主机模型", hosts, hostModel, enabled) { hostModel = it; feedback = "" }
        }
    }
    val ready = when (mode) {
        "local" -> true
        "host" -> hostModel in hosts
        else -> url.isNotBlank() && model.isNotBlank()
    }
    StudioSection("应用到当前项目") {
        if (mode != "local") BasicComponent(title = "测试连接", summary = "发送一条简短请求，不附带文件、工具或历史",
            enabled = enabled && ready, onClick = {
                run {
                    if (mode == "direct") testDirect(service, config(), key.trim(), chat.options)
                    else chat.testHost(hostModel)
                    "连接成功 · " + if (mode == "direct") model else hostModel
                }
            })
        if (progress != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            BasicComponent(title = "取消请求", onClick = { progress?.cancel() })
        }
        if (chat.active) BasicComponent(title = "对话执行中，结束后可修改模型")
        if (feedback.isNotBlank()) BasicComponent(title = "配置状态", summary = feedback)
        FormBody {
            Action("保存并返回对话", enabled && ready, true) {
                run {
                    if (mode == "direct") {
                        val next = config()
                        service.set("model", next.endpoint, key.trim(), next.rememberKey, saved.rememberKey)
                        persist(next)
                        chat.use(mode, next)
                    } else {
                        chat.use(mode)
                        if (mode == "host") chat.model(hostModel)
                    }
                    conversation()
                    "已保存"
                }
            }
        }
        if (saved.endpoint.isNotBlank()) {
            BasicComponent(title = if (confirm) "确认移除直连配置和密钥" else "移除直连配置", enabled = enabled, onClick = {
                if (!confirm) confirm = true
                else run {
                    service.set("model", "", "", false, saved.rememberKey)
                    persist(DirectProfile())
                    if (chat.source == "direct") chat.use("local", DirectProfile())
                    url = ""; model = ""; key = ""; others = ""; rememberKey = false; confirm = false
                    mode = chat.source
                    "已移除"
                }
            })
        }
    }
    WindowBottomSheet(show = models.isNotEmpty(), title = "选择模型", onDismissRequest = { models = emptyList() }) {
        Column(Modifier.navigationBarsPadding().imePadding()) {
            TextField(query, { query = it }, Modifier.fillMaxWidth(), label = "搜索模型", singleLine = true)
            LazyColumn(Modifier.heightIn(max = 350.dp)) {
                items(models.filter { it.contains(query, true) }, key = { it }) { name ->
                    BasicComponent(title = name, onClick = {
                        if (model.isNotBlank() && model != name) others = (others.lines() + model)
                            .map { it.trim() }.filter { it.isNotEmpty() && it != name }.distinct().joinToString("\n")
                        model = name
                        models = emptyList()
                    })
                }
            }
        }
    }
}

@Composable
internal fun ConversationPreferences(chat: MobileChat, permissions: Boolean) {
    val config = chat.options
    val enabled = !chat.active
    if (!enabled) BasicComponent(title = "对话执行中，结束后可修改")
    if (permissions) {
        StudioSection("模型工具") {
            val blocked = chat.hostRestrictsTools
            SwitchPreference(config.tools && !blocked, { chat.configure(config.copy(tools = it)) }, "允许工具调用",
                enabled = enabled && !blocked, summary = if (blocked) "开发主机已关闭模型工具"
                    else "读写文件、查看 Git 和运行任务仍需逐次确认。终端仅供手动使用。")
            val editable = enabled && config.tools && !blocked
            SwitchPreference(config.read, { chat.configure(config.copy(read = it)) }, "读取文件与目录", enabled = editable)
            SwitchPreference(config.write, { chat.configure(config.copy(write = it)) }, "新建与精确修改", enabled = editable)
            if (chat.info != null) {
                SwitchPreference(config.git, { chat.configure(config.copy(git = it)) }, "查看 Git 状态和差异", enabled = editable)
                if (chat.info.tasks.isNotEmpty()) SwitchPreference(config.tasks,
                    { chat.configure(config.copy(tasks = it)) }, "运行已配置任务", enabled = editable)
            }
        }
        StudioSection("上下文与存储") {
            SwitchPreference(config.drafts, { chat.configure(config.copy(drafts = it)) }, "保存草稿和待发送引用",
                enabled = enabled, summary = "已发送的消息、引用和工具回执保存在本机项目历史中")
            var confirm by remember { mutableStateOf(false) }
            BasicComponent(title = if (confirm) "确认清空本项目对话" else "清空本项目对话",
                summary = if (confirm) "包括草稿、回执和撤销记录。项目文件不会改变。" else "仅影响本机上的当前项目",
                enabled = enabled, onClick = { if (confirm) { chat.clearHistory(); confirm = false } else confirm = true })
            if (confirm) BasicComponent(title = "取消", onClick = { confirm = false })
        }
    } else {
        chat.services?.let { services ->
            StudioSection("后台运行") {
                BasicComponent(title = "任务与确认通知", summary = "允许在后台完成、失败或等待确认时提醒。后台运行时间由系统决定。",
                    onClick = { services.taskState("settings") })
            }
        }
        StudioSection("上下文") {
            PreferenceChoice("历史轮数", listOf(0, 4, 8, 16, 32), config.context, enabled,
                { if (it == 0) "仅当前消息" else "$it 轮" }) { chat.configure(config.copy(context = it)) }
            BasicComponent(title = "工具调用不限轮数", summary = "长任务可能增加模型用量，可随时停止。")
            FormBody {
                TextField(config.instruction, { chat.configure(config.copy(instruction = it.take(4000))) },
                    Modifier.fillMaxWidth(), enabled = enabled, label = "项目指令", maxLines = 6)
                Text("发送给当前模型。历史仅包含同一服务的成功轮次。", style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onBackgroundVariant)
            }
        }
        StudioSection("生成参数") {
            SwitchPreference(config.stream, { chat.configure(config.copy(stream = it)) }, "流式回复", enabled = enabled)
            PreferenceChoice("温度", listOf(null, 0.0, 0.2, 0.5, 0.7, 1.0), config.temperature, enabled,
                { it?.toString() ?: "服务默认" }) { chat.configure(config.copy(temperature = it)) }
            PreferenceChoice("输出上限", listOf(null, 512, 1024, 2048, 4096, 8192, 16384), config.maxTokens, enabled,
                { it?.toString() ?: "服务默认" }) { chat.configure(config.copy(maxTokens = it)) }
        }
        StudioSection("阅读") {
            SwitchPreference(config.follow, { chat.configure(config.copy(follow = it)) }, "自动跟随输出", enabled = enabled)
            SwitchPreference(config.markdown, { chat.configure(config.copy(markdown = it)) }, "Markdown 排版", enabled = enabled)
            SwitchPreference(config.receipts, { chat.configure(config.copy(receipts = it)) }, "显示成功工具回执",
                enabled = enabled, summary = "失败信息和文件修改始终显示")
        }
    }
}
