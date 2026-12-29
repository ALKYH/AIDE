package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal const val offlineModel = "本地助手"

internal fun android.content.SharedPreferences.saveModelService(
    url:String, id:String, choices:String, engine:ModelEngine
) {
    edit().putString("url",url).putString("model",id).putString("modelList",choices)
        .putString("chatModel",id).putString("modelEngine",engine.name).apply()
}

internal fun android.content.SharedPreferences.clearModelService() {
    edit().putString("url","").putString("model","").putString("modelList","")
        .putString("chatModel",offlineModel).remove("modelEngine").apply()
}

internal class ModelSession : ViewModel() {
    private var sessionEndpoint = ""
    private var sessionKey = ""

    private fun vault(context: Context) =
        EncryptedConnection(context, "model-connection", "aide-model-api-key")

    fun saved(context: Context, address: String) = address.isNotEmpty() && vault(context).name == address

    fun key(context: Context, address: String): String {
        if (address == sessionEndpoint) return sessionKey
        val store = vault(context)
        return if (address.isNotEmpty() && store.name == address) store.read() else ""
    }

    fun update(context: Context, address: String, key: String, persist: Boolean) {
        val store = vault(context)
        if (persist && key.isNotEmpty()) store.save(address, key) else store.clear()
        sessionEndpoint = address
        sessionKey = key
    }
}

@Composable
internal fun ModelSettings(endpoint: String, defaultModel: String, alternatives: String, selected: String,
    savedEngine: ModelEngine, session: ModelSession, onLocal: () -> Unit, onClear: () -> Unit,
    guideEngine: ModelEngine? = null, onSave: (String, String, String, ModelEngine) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs=context.getSharedPreferences("studio",Context.MODE_PRIVATE)
    var suggest by pref(prefs,"chatSuggestions","开")
    var remote by remember { mutableStateOf(guideEngine != null || selected != offlineModel) }
    var address by remember { mutableStateOf(endpoint) }
    var model by remember { mutableStateOf(defaultModel) }
    var otherModels by remember { mutableStateOf(alternatives) }
    var token by remember { mutableStateOf(session.key(context, endpoint)) }
    var persist by remember { mutableStateOf(session.saved(context, endpoint)) }
    var feedback by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var discovered by remember { mutableStateOf<List<String>?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val bundled = remember(context) { codexPackaged(context) }
    val pack = remember(context) { CodexRuntime.downloadPack(context) }
    val offline = remember(context) { CodexRuntime.offlinePack(context) }
    val hasCodex = bundled || pack != null || offline != null
    val download by CodexRuntime.status.collectAsState()
    var engine by remember(savedEngine, endpoint) {
        mutableStateOf(guideEngine ?: if (endpoint.isBlank() && bundled) ModelEngine.Codex else savedEngine)
    }
    var importing by remember { mutableStateOf<Job?>(null) }
    val checking = remote && engine == ModelEngine.Codex && !bundled && hasCodex
    val installed by produceState<CodexPack?>(null, context, checking, download?.busy, importing) {
        if (checking && download?.busy != true && importing == null)
            value = CodexRuntime.installedPack(context)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && checking && offline != null && !busy) {
            busy = true
            feedback = ""
            importing = scope.launch {
                try {
                    CodexRuntime.importArchive(context, uri)
                    feedback = "离线引擎已就绪，下次启动 Codex 时生效"
                } catch (e: CancellationException) {
                    feedback = "已取消导入"
                    throw e
                } catch (e: Exception) {
                    feedback = e.localizedMessage ?: "导入失败，原有引擎已保留"
                } finally {
                    importing = null
                    busy = false
                }
            }
        }
    }

    fun serviceUrl() = if(engine == ModelEngine.Codex) codexBaseUrl(address) else chatEndpoint(address)

    val normalized=remember(address,engine){runCatching {serviceUrl()}.getOrDefault("")}
    val target=model.trim()
    val capabilities by pref(prefs,"modelCapabilities."+chatDigest(normalized),"{}")
    val options=remember(capabilities,target){effortOptions(capabilities,target)}
    val key=remember(normalized,target){effortKey(normalized,target)}
    val savedEffort by pref(prefs,key,"")
    var draftEffort by remember(key,savedEffort){mutableStateOf(savedEffort)}
    val selectedEffort=draftEffort.takeIf {it in options}

    fun online(list: Boolean) {
        val url = runCatching { serviceUrl() }.getOrElse { feedback = it.message.orEmpty(); return }
        val client = Agent(if(engine==ModelEngine.Codex) "$url/chat/completions" else url, model.trim(), token.trim())
        busy = true
        feedback = ""
        scope.launch {
            try {
                if (list) {
                    val ids = withContext(Dispatchers.IO) { client.listModels { capabilities ->
                        context.getSharedPreferences("studio",android.content.Context.MODE_PRIVATE).edit()
                            .putString("modelWindows."+chatDigest(url),client.windows.toString())
                            .putString("modelCapabilities."+chatDigest(url),capabilities.toString()).apply()
                    } }
                    if (ids.isEmpty()) feedback = "服务返回了空列表，可手动填写模型 ID" else discovered = ids
                } else {
                    val probe:TurnEngine = if(engine == ModelEngine.Codex)
                        CodexAgent(context,url,model.trim(),token.trim()).apply {configure(CodexSession(effort=selectedEffort))}
                    else client.apply {reasoningEffort=selectedEffort}
                    probe.use {
                        it.next(JSONArray().put(msg("user", "Reply OK.")), emptySet())
                    }
                    feedback = "连接成功 · " + client.model
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { feedback = e.localizedMessage ?: "请求失败" }
            finally { busy = false }
        }
    }

    if (guideEngine == null) SettingsSection("服务提供方"){
        top.yukonga.miuix.kmp.preference.RadioButtonPreference(title=offlineModel,selected=!remote,
            summary="离线处理项目文件、构建和安装指令",enabled=!busy,onClick={remote=false;feedback=""})
        top.yukonga.miuix.kmp.preference.RadioButtonPreference(title="远程模型",selected=remote,
            enabled=!busy,onClick={remote=true;feedback=""})
    }
    PanelExpansion(remote){Column(verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
        if (guideEngine == null || guideEngine == ModelEngine.Codex && !bundled) SettingsSection("对话引擎"){
            if (guideEngine == null) ModelEngine.entries.forEach { option ->
                top.yukonga.miuix.kmp.preference.RadioButtonPreference(
                    title=option.title,selected=engine==option,enabled=!busy && (option!=ModelEngine.Codex || hasCodex),
                    summary=when(option) {
                        ModelEngine.Native -> "Chat Completions · AIDE 内置引擎"
                        ModelEngine.Codex -> when {
                            bundled -> "Responses · 内置 Rust 引擎"
                            installed != null -> "Responses · Rust 引擎已安装"
                            pack == null && offline != null -> "Responses · 需导入离线引擎"
                            pack == null -> "尚无适配当前架构的引擎包"
                            else -> "Responses · 按需下载 ${pack.archive.size / (1024 * 1024)} MiB"
                        }
                    },onClick={
                        engine=option;feedback=""
                        // Offer the offline path before initiating a default download.
                        if(option==ModelEngine.Codex && !bundled && offline==null) CodexRuntime.prepare(context)
                    })
            }
            if(engine==ModelEngine.Codex && !bundled && hasCodex) {
                val current = download
                val ready = installed
                val detail = when {
                    current?.busy==true && current.total>0 ->
                        "${current.label} · ${current.received / 1048576} / ${current.total / 1048576} MiB"
                    current?.busy==true -> current.label
                    ready != null && ready == offline -> "原生目标已就绪 · ${ready.tag}"
                    ready != null -> "已安装 · ${ready.tag}"
                    pack == null -> "请选择与本机架构匹配的离线包"
                    else -> current?.label ?: "首次使用时自动下载"
                }
                SettingsInfo("引擎状态", detail)
                if(ready==null && pack!=null && current?.busy!=true)
                    SettingsAction("下载引擎",enabled=!busy){CodexRuntime.prepare(context)}
                if(importing!=null) SettingsAction("取消导入"){importing?.cancel()}
                else if(offline!=null && ready!=offline) SettingsAction("导入离线引擎",
                    "支持原生目标 · ${offline.archive.name} · ${offline.archive.size / 1048576} MiB",
                    enabled=!busy && current?.busy!=true){
                    runCatching { picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream")) }
                        .onFailure {feedback="无法打开系统文件选择器"}
                }
            }
        }
        SettingsSection("服务连接"){
            SettingsForm {
                AideInput(address,{
                    if(it!=address){token="";address=it;feedback=""}
                },enabled=!busy,label="HTTPS 服务地址")
                Text(if(engine==ModelEngine.Codex) "支持 /v1 或完整的 Responses 地址" else "支持 /v1 或完整的 Chat Completions 地址",style=MaterialTheme.typography.bodySmall)
                top.yukonga.miuix.kmp.basic.TextField(token,{token=it;feedback=""},Modifier.fillMaxWidth(),
                    enabled=!busy,singleLine=true,label="API 密钥（可选）",visualTransformation=PasswordVisualTransformation(),
                    keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Password))
            }
            ToggleRow(if(guideEngine!=null)"加密保存密钥" else "在此设备加密保存密钥",persist,enabled=!busy){persist=it}
        }
        if (guideEngine == null) SettingsSection("输入联想"){
            ToggleRow("使用当前模型联想",suggest=="开",enabled=!busy){suggest=if(it)"开" else "关"}
            SettingsInfo("灰字预览","停顿输入或任务完成时，会将未发送的短草稿和最近一轮的请求、回复片段发给模型服务，可能产生费用。点右侧按钮填入。")
        }
        SettingsSection("模型"){
            SettingsForm {
                AideInput(model,{model=it;feedback=""},enabled=!busy,label="默认模型 ID")
                if (guideEngine == null) AideInput(otherModels,{otherModels=it;feedback=""},enabled=!busy,label="快捷切换的模型（每行一个）",maxLines=8)
            }
            val levels=listOf("")+options
            if (guideEngine == null || options.isNotEmpty() && normalized.isNotBlank() && target.isNotBlank()) top.yukonga.miuix.kmp.preference.WindowDropdownPreference(
                title="推理强度",items=levels.map(::effortLabel),
                selectedIndex=levels.indexOf(selectedEffort.orEmpty()),
                enabled=!busy && normalized.isNotBlank() && options.isNotEmpty(),
                summary=when {
                    normalized.isBlank() || target.isBlank()->"填写服务地址和模型后可选"
                    options.isEmpty()->"当前模型未提供可选档位"
                    advertisedEfforts(capabilities,target)==null->"未声明支持的档位，默认由服务决定"
                    else->"只应用于此模型的对话"
                },onSelectedIndexChange={draftEffort=levels[it];feedback=""})
            val ready = !busy && address.isNotBlank()
            if (guideEngine == null) {
                SettingsAction("获取模型列表",enabled=ready){online(true)}
                SettingsAction("测试连接",enabled=ready && model.isNotBlank()){online(false)}
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp).padding(bottom=12.dp),
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    WorkbenchButton({online(true)},Modifier.weight(1f),enabled=ready) { Text("获取模型") }
                    WorkbenchButton({online(false)},Modifier.weight(1f),enabled=ready && model.isNotBlank()) { Text("测试连接") }
                }
            }
        }
    }}
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (feedback.isNotBlank()) SettingsCard {SettingsInfo("配置状态",feedback)}
    WorkbenchButton({
        try {
            if (remote) {
                val url = serviceUrl()
                val id = model.trim()
                require(id.isNotEmpty() && id != offlineModel) { "请输入远程模型 ID" }
                val choices = otherModels.lines().map(String::trim).filter { it.isNotEmpty() && it != offlineModel }
                    .distinct().joinToString("\n")
                session.update(context, url, token.trim(), persist)
                prefs.edit().putString(effortKey(url,id),selectedEffort.orEmpty()).apply()
                onSave(url, id, choices, engine)
                if(engine==ModelEngine.Codex && !bundled) CodexRuntime.prepare(context)
                address = url
            } else onLocal()
            feedback = if (remote) "已保存，当前使用 " + model.trim() else "已使用本地助手"
        } catch (e: Exception) { feedback = e.localizedMessage ?: "保存失败" }
    }, modifier=if (guideEngine == null) Modifier else Modifier.fillMaxWidth(), enabled = !busy,
        emphasis=WorkbenchEmphasis.Primary) { Text(if (guideEngine == null) "保存模型配置" else "保存并使用") }
    if (guideEngine == null && endpoint.isNotEmpty()) SettingsCard {
        SettingsAction("移除远程配置",enabled=!busy){confirmClear=true}
    }
    DialogWhen(confirmClear){WorkspaceDialog(onDismissRequest = { confirmClear = false },
        title="移除远程配置？",
        text = { Text("将清除服务地址、模型列表和设备上的密钥，并切回本地助手。") },
        confirmButton = { WorkbenchButton({
            session.update(context, "", "", false)
            onClear()
            address = ""; model = ""; otherModels = ""; token = ""; persist = false
            remote = false; confirmClear = false; feedback = "已移除远程配置"
        }) { Text("移除") } },
        dismissButton = { WorkbenchButton({ confirmClear = false }) { Text("取消") } })}
    DialogRequest(discovered){ ids ->
        var filter by remember { mutableStateOf("") }
        WorkspaceDialog(onDismissRequest = { discovered = null }, title="选择模型",
            text = {
                Column {
                    Field(filter, { filter = it }, "搜索模型 ID")
                    val matches = ids.filter { it.contains(filter, ignoreCase = true) }
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        if (matches.isEmpty()) item { Text("没有匹配的模型", Modifier.padding(12.dp)) }
                        items(matches, key = { it }) { id ->
                            top.yukonga.miuix.kmp.preference.RadioButtonPreference(title=id,selected=id==model,
                                onClick={model=id;feedback="";discovered=null})
                        }
                    }
                }
            }, confirmButton = { WorkbenchButton({ discovered = null }) { Text("关闭") } })
    }
}
