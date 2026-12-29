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
            catch (e: Exception) { notice = e.localizedMessage ?: "操作失败" }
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
            else notice = "允许 AIDE 安装应用后可重试"
        }
    }
    fun prepare(local: Uri?) = task {
        val uri = withContext(Dispatchers.IO) { PythonInstaller.prepare(ctx, local) }
        if (ctx.packageManager.canRequestPackageInstalls()) install(uri)
        else {
            pending = uri
            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)))
        }
        ""
    }
    val apk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { uri -> prepare(uri) } }
    SettingsSection("运行组件") {
        SettingsInfo(if (installed) "CPython $installedVersion" else "内置 MicroPython",
            when {
                !installed && engineChoice == "CPython" -> "当前指定 CPython，安装后可执行。"
                installed && engineChoice == "MicroPython" -> "当前仍使用 MicroPython，返回上级切换运行引擎。"
                installed -> "已通过签名与隔离检查 · " + PythonInstaller.abi
                else -> "选装 CPython 3.13，支持标准库和下方扩展。安装后自动识别。"
            })
        if (installed) {
            SettingsAction("管理组件", "在系统应用信息中查看占用或卸载", !busy) {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + CPython.pkg)))
            }
        }
        if (installedVersion != CPython.version) {
            val label = if (installed) "更新至 CPython ${CPython.version}" else "下载并安装 CPython"
            SettingsAction(label, "约 9 MiB · GitHub 与镜像 · 验证签名", !busy && PythonInstaller.abi != null) { prepare(null) }
            SettingsAction(if (installed) "从本地更新组件" else "从本地安装组件",
                "选择与 AIDE 签名一致的 ${CPython.version} APK", !busy) { apk.launch(arrayOf("*/*")) }
        }
        if (busy || notice.isNotBlank()) SettingsInfo(if (busy) "正在处理…" else "操作结果", if (busy) "请保持此页面打开" else notice)
    }
    SettingsSection("CPython 扩展库") {
        SettingsInfo("设备共享", "按需下载并校验依赖。启用后，所有项目的下一次 CPython 调用均可导入。")
        for ((bundle, present, ready, on) in bundles) {
            val detail = bundle.description + " · " + (bundle.size / 1024) + " KiB"
            if (ready) SettingsSwitch(bundle.title, on, !busy, detail) { enabled ->
                task { withContext(Dispatchers.IO) { library.toggle(bundle, enabled) }; "" }
            } else {
                val verb = if (present) "更新" else "安装"
                SettingsAction("$verb · " + bundle.title, detail, !busy && installed) {
                    task {
                        withContext(Dispatchers.IO) { library.install(bundle) }
                        "已安装 " + bundle.title
                    }
                }
            }
            if (present) SettingsAction("移除 " + bundle.id, enabled = !busy) { removePack = bundle }
        }
    }
    DialogRequest(removePack) { bundle ->
        WorkspaceDialog(onDismissRequest = { removePack = null }, title = "移除 " + bundle.title + "？",
            text = { Text("将删除此扩展和随附依赖，所有项目均受影响。") },
            confirmButton = { WorkbenchButton({
                removePack = null
                task { withContext(Dispatchers.IO) { library.remove(bundle) }; "已移除 " + bundle.title }
            }) { Text("移除") } }, dismissButton = { WorkbenchButton({ removePack = null }) { Text("取消") } })
    }
    SettingsSection("项目工具") {
        SettingsLink("code", "创建工具", "助手也可以注册工具。保存前使用空白虚拟目录试运行。", !busy) { creating = true }
        if (toolReceipt.isNotBlank()) SettingsInfo("测试结果", toolReceipt)
        for (action in actions) {
            SettingsSwitch(action.name, action.enabled, !busy, action.description) { enabled ->
                task { engine.storage { it.replace(action, action.copy(enabled = enabled)) }; "" }
            }
            SettingsLink("file", "查看与编辑", "源码、测试参数与移除", !busy) { editing = action }
        }
    }
    DialogWhen(creating || editing != null) {
        PythonToolEditor(engine, editing, { creating = false; editing = null },
            { action -> editing = null; deleting = action },
            { result -> toolReceipt = result; revision++; creating = false; editing = null })
    }
    DialogRequest(deleting) { action ->
        WorkspaceDialog(onDismissRequest = { deleting = null }, title = "移除 " + action.name + "？",
            text = { Text("将删除当前项目中保存的工具源码和示例参数。") },
            confirmButton = { WorkbenchButton({
                deleting = null
                task { engine.storage { it.replace(action, null) }; toolReceipt = ""; "已移除 " + action.name }
            }) { Text("移除") } }, dismissButton = { WorkbenchButton({ deleting = null }) { Text("取消") } })
    }
    val addLibrary=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)task {
            val data=withContext(Dispatchers.IO){
                val resolver=ctx.contentResolver
                val name=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {cursor->
                    if(cursor.moveToFirst())cursor.getString(0) else null
                } ?: error("文件没有名称")
                requireNotNull(resolver.openInputStream(uri)).use {PythonModules.parse(name,it)}
            }
            engine.storage {it.install(data)}
            "已安装 "+PythonModules.names(data).joinToString()
        }
    }
    SettingsSection("项目模块"){
        if (!installed || engineChoice == "MicroPython") SettingsAction("安装轻量数据工具","供 MicroPython 使用 · csv 和 statistics，CPython 已内置",
            engineChoice!="CPython" && !busy && ("csv" !in modules || "statistics" !in modules)){task {engine.installDataTools()}}
        SettingsAction("从文件安装","纯源码 .py、源码 ZIP 或纯 Python wheel",!busy){
            addLibrary.launch(arrayOf("*/*"))
        }
        SettingsInfo("使用范围","扩展仅在本项目的沙箱内导入，合计最多 256 KiB。请只安装可信源码，扩展运行时可以读取虚拟文件和项目环境变量。")
        modules.forEach {name->
            SettingsAction(name,"import $name  ·  点按移除",!busy){uninstall=name}
        }
    }
    DialogRequest(uninstall){name->WorkspaceDialog(onDismissRequest={uninstall=null},title="移除 $name？",
        text={Text("当前项目将无法再导入此扩展。虚拟工作目录不会改变。")},
        confirmButton={WorkbenchButton({uninstall=null;task {engine.storage {it.remove(name)};"已移除 $name"}}){Text("移除")}},
        dismissButton={WorkbenchButton({uninstall=null}){Text("取消")}})}
}

@Composable private fun PythonToolEditor(
    engine: AgentPython, old: PythonAction?, dismiss: () -> Unit, remove: (PythonAction) -> Unit, saved: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val gate = LocalReviewGate.current
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var description by remember { mutableStateOf(old?.description.orEmpty()) }
    var source by remember { mutableStateOf(old?.source ?: "def run(args):\n    return args['n'] * 2") }
    var sample by remember { mutableStateOf(old?.sample ?: """{"n": 21}""") }
    var error by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    WorkspaceDialog(onDismissRequest = dismiss, title = old?.name ?: "创建 Python 工具", text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (old == null) AideInput(name, { name = it.take(48) }, label = "工具名", hint = "double_value")
            AideInput(description, { description = it.take(300) }, label = "说明与参数", hint = "将 n 翻倍", maxLines = 3)
            AideInput(source, { source = it }, label = "Python 源码", hint = "def run(args)", maxLines = 10)
            AideInput(sample, { sample = it.take(2048) }, label = "测试参数 · JSON", hint = "{}", maxLines = 4)
            if (error.isNotEmpty()) Text(error.takeLast(420))
            if (old != null) WorkbenchButton({ remove(old) }, enabled = !running) { Text("移除工具") }
        }
    }, confirmButton = {
        WorkbenchButton({
            running = true
            scope.launch {
                try {
                    val next = PythonAction(name.trim(), description.trim(), source, sample, old?.enabled ?: true)
                    val code = next.program(sample)
                    check(gate?.permitted(pythonTool, JSONObject().put("code", code)) != false) { "脚本已被审批规则禁止" }
                    val result = engine.run(code, dryRun = true)
                    engine.storage { it.replace(old, next) }
                    saved("已保存 " + next.name + " · " + result.take(180))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.localizedMessage ?: "测试未通过" }
                finally { running = false }
            }
        }, enabled = !running && name.isNotBlank() && description.isNotBlank()) { Text(if (running) "测试中…" else "测试并保存") }
    }, dismissButton = { WorkbenchButton(dismiss) { Text("取消") } })
}
