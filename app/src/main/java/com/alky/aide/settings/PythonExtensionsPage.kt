package com.alky.aide

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val pythonExtensionsPage = "扩展管理"
private data class BundleState(val item: PythonBundle, val present: Boolean, val installed: Boolean, val enabled: Boolean)

@Composable internal fun PythonExtensionsPage(settings: SharedPreferences, project: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember(ctx, project) { AgentPython(ctx, project) }
    val library = remember(ctx) { PythonExtensions(ctx) }
    val engineChoice by pref(settings, "pythonEngine", "自动")
    var installedVersion by remember { mutableStateOf<String?>(null) }
    val installed = installedVersion != null
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var toolReceipt by remember(project) { mutableStateOf("") }
    var bundles by remember { mutableStateOf(emptyList<BundleState>()) }
    var modules by remember(project) { mutableStateOf(emptyList<String>()) }
    var actions by remember(project) { mutableStateOf(emptyList<PythonAction>()) }
    var uninstall by remember(project) { mutableStateOf<String?>(null) }
    var removePack by remember { mutableStateOf<PythonBundle?>(null) }
    var editing by remember(project) { mutableStateOf<PythonAction?>(null) }
    var creating by remember(project) { mutableStateOf(false) }
    var deleting by remember(project) { mutableStateOf<PythonAction?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var revision by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(revision, project) {
        try {
            val status = withContext(Dispatchers.IO) {
                val present = runCatching { CPython.installedVersion(ctx) }
                // While upgrading, the system installer may still need the staged APK.
                if (present.getOrNull() == CPython.version) PythonInstaller.clear(ctx)
                present to library.catalog.map { BundleState(it, library.present(it), library.installed(it), library.enabled(it)) }
            }
            installedVersion = status.first.getOrNull()
            status.first.exceptionOrNull()?.let { notice = it.localizedMessage.orEmpty() }
            bundles = status.second
            val data = engine.storage { PythonModules.names(it.libraries()) to it.tools() }
            modules = data.first
            actions = data.second
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice = e.localizedMessage.orEmpty() }
    }
    fun task(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try { notice = action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.localizedMessage ?: uiString(R.string.pref_action_failed) }
            finally { busy = false; revision++ }
        }
    }

    var pending by remember { mutableStateOf<Uri?>(null) }
    fun install(uri: Uri) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pending?.let { uri ->
            pending = null
            if (ctx.packageManager.canRequestPackageInstalls()) task { install(uri); "" }
            else notice = uiString(R.string.pref_allow_aide_to_install_apps_and)
        }
    }
    fun prepare(local: Uri?) = task {
        val operation=when {
            local!=null -> RuntimeOperation.Import
            installed -> RuntimeOperation.Update
            else -> RuntimeOperation.Install
        }
        val uri = checkNotNull(RuntimeRegistry.manage(ctx,RuntimeKind.CPYTHON,operation,local).installer)
        if (ctx.packageManager.canRequestPackageInstalls()) install(uri)
        else {
            pending = uri
            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)))
        }
        ""
    }
    val apk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { uri -> prepare(uri) } }
    SettingsSection(uiString(R.string.pref_runtime_component)) {
        SettingsInfo(if (installed) "CPython $installedVersion" else uiString(R.string.pref_built_in_micropython),
            when {
                !installed && engineChoice == "CPython" -> uiString(R.string.pref_install_cpython_to_run_scripts)
                installed && engineChoice == "MicroPython" -> uiString(R.string.pref_micropython_is_selected_go_back_to)
                installed -> uiString(R.string.pref_signature_and_isolation_verified) + PythonInstaller.abi
                else -> uiString(R.string.pref_optional_cpython_3_13_supports_the)
            })
        if (installed) {
            SettingsAction(uiString(R.string.pref_manage_component), uiString(R.string.pref_view_storage_or_uninstall_in_system), !busy) {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + CPython.pkg)))
            }
        }
        if (installedVersion != CPython.version) {
            val local=remember(ctx){ctx.includesExtensions()}
            val label = if (installed) uiString(R.string.pref_update_to_cpython, CPython.version)
                else uiString(if(local)R.string.aide_install_python else R.string.pref_download_and_install_cpython)
            SettingsAction(label, uiString(if(local)R.string.aide_local_installer else R.string.pref_about_9_mib_github_and_mirrors), !busy && PythonInstaller.abi != null) { prepare(null) }
            SettingsAction(if (installed) uiString(R.string.pref_update_from_local_apk) else uiString(R.string.pref_install_from_local_apk),
                uiString(R.string.pref_choose_a_apk_signed_like_aide, CPython.version), !busy) { apk.launch(arrayOf("*/*")) }
        }
        if (busy || notice.isNotBlank()) SettingsInfo(if (busy) uiString(R.string.pref_working) else uiString(R.string.pref_result), if (busy) uiString(R.string.pref_keep_this_page_open) else notice)
    }
    SettingsSection(uiString(R.string.pref_cpython_libraries)) {
        SettingsInfo(uiString(R.string.pref_shared_across_projects), uiString(R.string.pref_download_and_verify_dependencies_available_across))
        for ((bundle, present, ready, on) in bundles) {
            val detail = bundle.description + " · " + (bundle.size / 1024) + " KiB"
            if (ready) SettingsSwitch(prefLabel(bundle.title), on, !busy, detail) { enabled ->
                task { withContext(Dispatchers.IO) { library.toggle(bundle, enabled) }; "" }
            } else {
                val verb = if (present) uiString(R.string.pref_update) else uiString(R.string.pref_install)
                SettingsAction("$verb · " + prefLabel(bundle.title), detail, !busy && installed) {
                    task {
                        withContext(Dispatchers.IO) { library.install(bundle) }
                        uiString(R.string.pref_installed_476) + prefLabel(bundle.title)
                    }
                }
            }
            if (present) SettingsAction(uiString(R.string.pref_remove_477) + bundle.id, enabled = !busy) { removePack = bundle }
        }
    }
    DialogRequest(removePack) { bundle ->
        WorkspaceDialog(onDismissRequest = { removePack = null }, title = uiString(R.string.pref_remove_named_item, prefLabel(bundle.title)),
            text = { Text(uiString(R.string.pref_remove_this_extension_and_its_dependencies)) },
            confirmButton = { WorkbenchButton({
                removePack = null
                task { withContext(Dispatchers.IO) { library.remove(bundle) }; uiString(R.string.pref_removed) + prefLabel(bundle.title) }
            }) { Text(uiString(R.string.pref_remove)) } }, dismissButton = { WorkbenchButton({ removePack = null }) { Text(uiString(R.string.pref_cancel)) } })
    }
    PythonToolPackages(project,revision){revision++}
    SettingsSection(uiString(R.string.pref_project_tools)) {
        SettingsLink("code", uiString(R.string.pref_create_tool), uiString(R.string.pref_the_assistant_can_register_tools_each), !busy) { creating = true }
        if (toolReceipt.isNotBlank()) SettingsInfo(uiString(R.string.pref_test_result), toolReceipt)
        for (action in actions) {
            SettingsSwitch(action.name, action.enabled, !busy, action.description) { enabled ->
                task { engine.storage { it.replace(action, action.copy(enabled = enabled)) }; "" }
            }
            SettingsLink("file", uiString(R.string.pref_view_and_edit), uiString(R.string.pref_source_test_inputs_and_removal), !busy) { editing = action }
        }
    }
    DialogWhen(creating || editing != null) {
        PythonToolEditor(project, engine, editing, { creating = false; editing = null },
            { action -> editing = null; deleting = action },
            { result -> toolReceipt = result; revision++; creating = false; editing = null })
    }
    DialogRequest(deleting) { action ->
        WorkspaceDialog(onDismissRequest = { deleting = null }, title = uiString(R.string.pref_remove_named_item, action.name),
            text = { Text(uiString(R.string.pref_delete_the_source_version_history_and)) },
            confirmButton = { WorkbenchButton({
                deleting = null
                task { engine.storage { it.replace(action, null) }; toolReceipt = ""; uiString(R.string.pref_removed) + action.name }
            }) { Text(uiString(R.string.pref_remove)) } }, dismissButton = { WorkbenchButton({ deleting = null }) { Text(uiString(R.string.pref_cancel)) } })
    }
    val addLibrary=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)task {
            val data=withContext(Dispatchers.IO){
                val resolver=ctx.contentResolver
                val name=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {cursor->
                    if(cursor.moveToFirst())cursor.getString(0) else null
                } ?: error(uiString(R.string.pref_missing_file_name))
                requireNotNull(resolver.openInputStream(uri)).use {PythonModules.parse(name,it)}
            }
            engine.storage {it.install(data)}
            uiString(R.string.pref_installed_476)+PythonModules.names(data).joinToString()
        }
    }
    SettingsSection(uiString(R.string.pref_project_modules)){
        if (!installed || engineChoice == "MicroPython") SettingsAction(uiString(R.string.pref_install_lightweight_data_tools),uiString(R.string.pref_csv_and_statistics_for_micropython_built),
            engineChoice!="CPython" && !busy && ("csv" !in modules || "statistics" !in modules)){task {engine.installDataTools()}}
        SettingsAction(uiString(R.string.pref_install_from_file),uiString(R.string.pref_source_py_zip_or_pure_python),!busy){
            addLibrary.launch(arrayOf("*/*"))
        }
        SettingsInfo(uiString(R.string.pref_scope),uiString(R.string.pref_for_this_project_only_up_to))
        modules.forEach {name->
            SettingsAction(name,uiString(R.string.pref_import_tap_to_remove, name),!busy){uninstall=name}
        }
    }
    DialogRequest(uninstall){name->WorkspaceDialog(onDismissRequest={uninstall=null},title=uiString(R.string.pref_remove_496, name),
        text={Text(uiString(R.string.pref_this_project_can_no_longer_import))},
        confirmButton={WorkbenchButton({uninstall=null;task {engine.storage {it.remove(name)};uiString(R.string.pref_removed_498, name)}}){Text(uiString(R.string.pref_remove))}},
        dismissButton={WorkbenchButton({uninstall=null}){Text(uiString(R.string.pref_cancel))}})}
}

@Composable private fun PythonToolEditor(
    project: String, engine: AgentPython, old: PythonAction?, dismiss: () -> Unit, remove: (PythonAction) -> Unit, saved: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val gate = LocalReviewGate.current ?: remember(ctx) { ToolReviewGate(ctx.getSharedPreferences("studio",0)) }
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var description by remember { mutableStateOf(old?.description.orEmpty()) }
    var source by remember { mutableStateOf(old?.source ?: "def run(args):\n    return args['n'] * 2") }
    var sample by remember { mutableStateOf(old?.sample ?: """{"n": 21}""") }
    var error by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    WorkspaceDialog(onDismissRequest = dismiss, title = old?.name ?: uiString(R.string.pref_create_python_tool), text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (old == null) AideInput(name, { name = it.take(48) }, label = uiString(R.string.pref_tool_name), hint = "double_value")
            AideInput(description, { description = it.take(300) }, label = uiString(R.string.pref_description_and_parameters), hint = uiString(R.string.pref_double_n), maxLines = 3)
            AideInput(source, { source = it }, label = uiString(R.string.pref_python_source), hint = "def run(args)", maxLines = 10)
            AideInput(sample, { sample = it.take(2048) }, label = uiString(R.string.pref_test_input_json), hint = "{}", maxLines = 4)
            if (error.isNotEmpty()) Text(error.takeLast(420))
            if (old != null) WorkbenchButton({ remove(old) }, enabled = !running) { Text(uiString(R.string.pref_remove_tool)) }
        }
    }, confirmButton = {
        WorkbenchButton({
            running = true
            scope.launch {
                try {
                    val next = PythonAction(name.trim(), description.trim(), source, sample, old?.enabled ?: true)
                    val code = next.program(sample)
                    val request = JSONObject().put("code",code).put("name",next.name)
                        .put("action",if(old==null)"create" else "update").put("description",next.description)
                    fun checkPolicy() {
                        engine.checkActionAllowed(registerPythonTool)
                        check(gate.permitted(pythonTool,request) && gate.permitted(registerPythonTool,request)) {
                            uiString(R.string.pref_review_rules_block_tool_changes)
                        }
                    }
                    val original=engine.storage {files->
                        checkPolicy()
                        files.versions().find {it.current.action.name==next.name}.also {
                            check(it?.current?.action==old){uiString(R.string.pref_tool_already_exists_or_has_changed)}
                        }
                    }
                    val result = RuntimeRegistry.manual(ctx,project,pythonTool,uiString(R.string.pref_test_python_tool)){
                        engine.run(code,dryRun=true,isolated=original?.current?.permissions?.contains("file.read")==false)
                    }
                    engine.storage {files->
                        checkPolicy()
                        check(files.versions().find {it.current.action.name==next.name}==original){uiString(R.string.pref_tool_changed_review_it_again)}
                        files.replace(old,next)
                    }
                    saved(uiString(R.string.pref_saved_510) + next.name + " · " + result.take(180))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.localizedMessage ?: uiString(R.string.pref_test_failed) }
                finally { running = false }
            }
        }, enabled = !running && name.isNotBlank() && description.isNotBlank()) { Text(if (running) uiString(R.string.pref_testing) else uiString(R.string.pref_test_and_save)) }
    }, dismissButton = { WorkbenchButton(dismiss) { Text(uiString(R.string.pref_cancel)) } })
}
