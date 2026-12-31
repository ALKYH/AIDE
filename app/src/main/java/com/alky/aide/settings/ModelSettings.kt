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
    var retries by pref(prefs,ModelRetry.key,ModelRetry.defaultRetries.toString())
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
    val localCodex=remember(context){offline!=null && context.includesExtensions()}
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
                    RuntimeRegistry.manage(context,RuntimeKind.CODEX,RuntimeOperation.Import,uri)
                    feedback = uiString(R.string.pref_offline_engine_ready_for_the_next)
                } catch (e: CancellationException) {
                    feedback = uiString(R.string.pref_import_canceled)
                    throw e
                } catch (e: Exception) {
                    feedback = e.localizedMessage ?: uiString(R.string.pref_import_failed_previous_engine_kept)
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
                    if (ids.isEmpty()) feedback = uiString(R.string.pref_no_models_returned_enter_a_model) else discovered = ids
                } else {
                    val probe:TurnEngine = if(engine == ModelEngine.Codex)
                        CodexAgent(context,url,model.trim(),token.trim()).apply {configure(CodexSession(effort=selectedEffort))}
                    else client.apply {reasoningEffort=selectedEffort}
                    probe.use {
                        it.next(JSONArray().put(msg("user", "Reply OK.")), emptySet())
                    }
                    feedback = uiString(R.string.pref_connected) + client.model
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { feedback = e.localizedMessage ?: uiString(R.string.pref_request_failed) }
            finally { busy = false }
        }
    }

    if (guideEngine == null) SettingsSection(uiString(R.string.pref_provider)){
        top.yukonga.miuix.kmp.preference.RadioButtonPreference(title=prefLabel(offlineModel),selected=!remote,
            summary=uiString(R.string.pref_work_with_files_build_and_install),enabled=!busy,onClick={remote=false;feedback=""})
        top.yukonga.miuix.kmp.preference.RadioButtonPreference(title=uiString(R.string.pref_remote_model),selected=remote,
            enabled=!busy,onClick={remote=true;feedback=""})
    }
    PanelExpansion(remote){Column(verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
        if (guideEngine == null || guideEngine == ModelEngine.Codex && !bundled) SettingsSection(uiString(R.string.pref_chat_engine)){
            if (guideEngine == null) ModelEngine.entries.forEach { option ->
                top.yukonga.miuix.kmp.preference.RadioButtonPreference(
                    title=option.title,selected=engine==option,enabled=!busy && (option!=ModelEngine.Codex || hasCodex),
                    summary=when(option) {
                        ModelEngine.Native -> uiString(R.string.pref_chat_completions_built_in_287)
                        ModelEngine.Codex -> when {
                            bundled -> uiString(R.string.pref_responses_built_in_rust_engine)
                            installed != null -> uiString(R.string.pref_responses_rust_engine_installed)
                            localCodex -> uiString(R.string.aide_included_codex)
                            pack == null && offline != null -> uiString(R.string.pref_responses_import_an_offline_engine)
                            pack == null -> uiString(R.string.pref_no_engine_package_for_this_architecture)
                            else -> uiString(R.string.pref_responses_mib_on_demand, pack.archive.size / (1024 * 1024))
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
                    ready != null && ready == offline -> uiString(R.string.pref_native_goals_ready, ready.tag)
                    ready != null -> uiString(R.string.pref_installed, ready.tag)
                    pack == null -> uiString(R.string.pref_select_an_offline_package_for_this)
                    else -> current?.label ?: uiString(if(localCodex)R.string.aide_included_codex else R.string.pref_downloads_on_first_use)
                }
                SettingsInfo(uiString(R.string.pref_engine_status), detail)
                val upgrade=ready!=null && pack?.release!=null && ready!=pack
                if((ready==null || upgrade) && pack!=null && current?.busy!=true)
                    SettingsAction(uiString(when{
                        upgrade->R.string.pref_update
                        localCodex->R.string.aide_deploy
                        else->R.string.pref_download_engine
                    }),enabled=!busy){
                        scope.launch {
                            try{RuntimeRegistry.manage(context,RuntimeKind.CODEX,
                                if(upgrade)RuntimeOperation.Update else RuntimeOperation.Install)}
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){feedback=e.localizedMessage ?: uiString(R.string.pref_download_failed)}
                        }
                    }
                if(importing!=null) SettingsAction(uiString(R.string.pref_cancel_import)){importing?.cancel()}
                else if(offline!=null && ready!=offline) SettingsAction(uiString(R.string.pref_import_offline_engine),
                    uiString(R.string.pref_native_goals_mib, offline.archive.name, offline.archive.size / 1048576),
                    enabled=!busy && current?.busy!=true){
                    runCatching { picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream")) }
                        .onFailure {feedback=uiString(R.string.pref_cannot_open_the_system_file_picker)}
                }
            }
        }
        SettingsSection(uiString(R.string.pref_connection)){
            SettingsForm {
                AideInput(address,{
                    if(it!=address){token="";address=it;feedback=""}
                },enabled=!busy,label=uiString(R.string.pref_https_endpoint))
                Text(if(engine==ModelEngine.Codex) uiString(R.string.pref_use_v1_or_a_full_responses) else uiString(R.string.pref_use_v1_or_a_full_chat),style=MaterialTheme.typography.bodySmall)
                top.yukonga.miuix.kmp.basic.TextField(token,{token=it;feedback=""},Modifier.fillMaxWidth(),
                    enabled=!busy,singleLine=true,label=uiString(R.string.pref_api_key_optional),visualTransformation=PasswordVisualTransformation(),
                    keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Password))
            }
            ToggleRow(if(guideEngine!=null)uiString(R.string.pref_store_key_securely) else uiString(R.string.pref_encrypt_and_store_the_key_on),persist,enabled=!busy){persist=it}
        }
        SettingsCard {
            SettingsChoice(uiString(R.string.model_retries),ModelRetry.choices,ModelRetry.count(retries).toString(),
                uiString(R.string.model_retries_summary)){retries=it}
        }
        if (guideEngine == null) SettingsSection(uiString(R.string.pref_input_suggestions)){
            ToggleRow(uiString(R.string.pref_use_the_current_model_for_suggestions),suggest=="开",enabled=!busy){suggest=if(it)"开" else "关"}
            SettingsInfo(uiString(R.string.pref_inline_suggestions),uiString(R.string.pref_pausing_or_finishing_a_task_sends))
        }
        SettingsSection(uiString(R.string.pref_model)){
            SettingsForm {
                AideInput(model,{model=it;feedback=""},enabled=!busy,label=uiString(R.string.pref_default_model_id))
                if (guideEngine == null) AideInput(otherModels,{otherModels=it;feedback=""},enabled=!busy,label=uiString(R.string.pref_quick_switch_models_one_per_line),maxLines=8)
            }
            val levels=listOf("")+options
            if (guideEngine == null || options.isNotEmpty() && normalized.isNotBlank() && target.isNotBlank()) top.yukonga.miuix.kmp.preference.WindowDropdownPreference(
                title=uiString(R.string.pref_reasoning_effort),items=levels.map {chatLabel(effortLabel(it))},
                selectedIndex=levels.indexOf(selectedEffort.orEmpty()),
                enabled=!busy && normalized.isNotBlank() && options.isNotEmpty(),
                summary=when {
                    normalized.isBlank() || target.isBlank()->uiString(R.string.pref_enter_an_endpoint_and_model_first)
                    options.isEmpty()->uiString(R.string.pref_no_levels_available_for_this_model)
                    advertisedEfforts(capabilities,target)==null->uiString(R.string.pref_no_levels_declared_uses_provider_defaults)
                    else->uiString(R.string.pref_only_for_chats_using_this_model)
                },onSelectedIndexChange={draftEffort=levels[it];feedback=""})
            val ready = !busy && address.isNotBlank()
            if (guideEngine == null) {
                SettingsAction(uiString(R.string.pref_load_model_list),enabled=ready){online(true)}
                SettingsAction(uiString(R.string.pref_test_connection),enabled=ready && model.isNotBlank()){online(false)}
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp).padding(bottom=12.dp),
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    WorkbenchButton({online(true)},Modifier.weight(1f),enabled=ready) { Text(uiString(R.string.pref_load_models)) }
                    WorkbenchButton({online(false)},Modifier.weight(1f),enabled=ready && model.isNotBlank()) { Text(uiString(R.string.pref_test_connection)) }
                }
            }
        }
    }}
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (feedback.isNotBlank()) SettingsCard {SettingsInfo(uiString(R.string.pref_configuration),feedback)}
    WorkbenchButton({
        try {
            if (remote) {
                val url = serviceUrl()
                val id = model.trim()
                require(id.isNotEmpty() && id != offlineModel) { uiString(R.string.pref_enter_a_remote_model_id) }
                val choices = otherModels.lines().map(String::trim).filter { it.isNotEmpty() && it != offlineModel }
                    .distinct().joinToString("\n")
                session.update(context, url, token.trim(), persist)
                prefs.edit().putString(effortKey(url,id),selectedEffort.orEmpty()).apply()
                onSave(url, id, choices, engine)
                if(engine==ModelEngine.Codex && !bundled) CodexRuntime.prepare(context)
                address = url
            } else onLocal()
            feedback = if (remote) uiString(R.string.pref_saved_using) + model.trim() else uiString(R.string.pref_using_local_assistant)
        } catch (e: Exception) { feedback = e.localizedMessage ?: uiString(R.string.pref_save_failed) }
    }, modifier=if (guideEngine == null) Modifier else Modifier.fillMaxWidth(), enabled = !busy,
        emphasis=WorkbenchEmphasis.Primary) { Text(if (guideEngine == null) uiString(R.string.pref_save_model_settings) else uiString(R.string.pref_save_and_use)) }
    if (guideEngine == null && endpoint.isNotEmpty()) SettingsCard {
        SettingsAction(uiString(R.string.pref_remove_remote_settings),enabled=!busy){confirmClear=true}
    }
    DialogWhen(confirmClear){WorkspaceDialog(onDismissRequest = { confirmClear = false },
        title=uiString(R.string.pref_remove_remote_settings_331),
        text = { Text(uiString(R.string.pref_clear_the_endpoint_model_list_and)) },
        confirmButton = { WorkbenchButton({
            session.update(context, "", "", false)
            onClear()
            address = ""; model = ""; otherModels = ""; token = ""; persist = false
            remote = false; confirmClear = false; feedback = uiString(R.string.pref_remote_settings_removed)
        }) { Text(uiString(R.string.pref_remove)) } },
        dismissButton = { WorkbenchButton({ confirmClear = false }) { Text(uiString(R.string.pref_cancel)) } })}
    DialogRequest(discovered){ ids ->
        var filter by remember { mutableStateOf("") }
        WorkspaceDialog(onDismissRequest = { discovered = null }, title=uiString(R.string.pref_select_a_model),
            text = {
                Column {
                    Field(filter, { filter = it }, uiString(R.string.pref_search_model_ids))
                    val matches = ids.filter { it.contains(filter, ignoreCase = true) }
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        if (matches.isEmpty()) item { Text(uiString(R.string.pref_no_matching_models), Modifier.padding(12.dp)) }
                        items(matches, key = { it }) { id ->
                            top.yukonga.miuix.kmp.preference.RadioButtonPreference(title=id,selected=id==model,
                                onClick={model=id;feedback="";discovered=null})
                        }
                    }
                }
            }, confirmButton = { WorkbenchButton({ discovered = null }) { Text(uiString(R.string.pref_close)) } })
    }
}
