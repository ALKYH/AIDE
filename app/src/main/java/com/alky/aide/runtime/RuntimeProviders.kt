package com.alky.aide

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.javascriptengine.JavaScriptSandbox
import java.io.File

private fun Context.settings()=getSharedPreferences("studio",Context.MODE_PRIVATE)

private fun ready(detail:String,size:Long=0)=RuntimeStatus(RuntimeHealth.Ready,detail,size)
private fun configure(detail:String)=RuntimeStatus(RuntimeHealth.Configuration,detail)
private fun missing(detail:String)=RuntimeStatus(RuntimeHealth.NotInstalled,detail)
private fun unsupported(detail:String)=RuntimeStatus(RuntimeHealth.Unsupported,detail)
private val downloadable=setOf(RuntimeOperation.Install,RuntimeOperation.Import,RuntimeOperation.Remove)

private object CodexProvider:RuntimeProvider(RuntimeKind.CODEX,downloadable+RuntimeOperation.Update) {
    override suspend fun inspect(app:Context,project:String):RuntimeStatus {
        if(codexPackaged(app))return ready(uiString(R.string.pref_built_in_engine))
        // The actual load always verifies the signed catalog. Inventory never downloads a pack.
        val pack=CodexRuntime.installedPack(app)
        return when {
            pack!=null->ready(pack.tag,pack.libraries.sumOf {it.size})
            CodexRuntime.downloadPack(app)!=null->missing(uiString(R.string.pref_download_or_import_an_offline_package))
            CodexRuntime.offlinePack(app)!=null->missing(uiString(R.string.pref_manual_import_available))
            else->unsupported(uiString(R.string.pref_no_engine_for_this_architecture))
        }
    }
    override suspend fun manage(app:Context,operation:RuntimeOperation,source:Uri?):RuntimeResult {
        when(operation){
            RuntimeOperation.Remove->{
                CodexRuntime.removeDownloaded(app)
                return RuntimeResult(uiString(R.string.pref_engine_removed_models_and_conversations_kept))
            }
            RuntimeOperation.Import->CodexRuntime.importArchive(app,checkNotNull(source))
            RuntimeOperation.Install->CodexRuntime.prepare(app).await()
            RuntimeOperation.Update->CodexRuntime.update(app)
        }
        return RuntimeResult(uiString(R.string.pref_engine_ready))
    }
}

private object PythonComponentProvider:RuntimeProvider(RuntimeKind.CPYTHON,
    setOf(RuntimeOperation.Install,RuntimeOperation.Import,RuntimeOperation.Update)){
    override suspend fun inspect(app:Context,project:String):RuntimeStatus{
        val version=CPython.installedVersion(app)
            ?:return if(PythonInstaller.abi==null)unsupported(uiString(R.string.pref_no_compatible_component)) else missing(uiString(R.string.pref_optional_detected_after_installation))
        val wheels=PythonExtensions(app)
        val enabled=wheels.catalog.count {wheels.enabled(it)}
        val bytes=wheels.catalog.filter(wheels::installed).sumOf {it.size}
        val status=if(version==CPython.version)"" else uiString(R.string.pref_update_available)
        return ready(uiString(R.string.pref_shared_libraries, version, status, enabled),bytes)
    }
    override suspend fun manage(app:Context,operation:RuntimeOperation,source:Uri?):RuntimeResult{
        val local=if(operation==RuntimeOperation.Import)checkNotNull(source) else null
        return RuntimeResult(installer=PythonInstaller.prepare(app,local))
    }
}

private object BashProvider:RuntimeProvider(RuntimeKind.BASH,downloadable){
    override suspend fun inspect(app:Context,project:String):RuntimeStatus{
        val pack=TermuxRuntime.pack(app)
        if(pack==null || !TermuxRuntime.supported(app))return unsupported(uiString(R.string.pref_no_compatible_bash_runtime))
        return if(TermuxRuntime.installed(app))ready(pack.version,pack.libraries.values.sumOf {it.size})
            else missing(uiString(R.string.pref_install_a_project_terminal_on_demand))
    }
    override suspend fun manage(app:Context,operation:RuntimeOperation,source:Uri?):RuntimeResult{
        if(operation==RuntimeOperation.Remove){
            TermuxRuntime.remove(app).join()
            check(!TermuxRuntime.installed(app)){uiString(R.string.pref_runtime_in_use_try_again_later)}
            return RuntimeResult(uiString(R.string.pref_bash_runtime_removed))
        }
        val local=if(operation==RuntimeOperation.Import)checkNotNull(source) else null
        TermuxRuntime.prepare(app,local).await()
        return RuntimeResult(uiString(R.string.pref_built_in_bash_ready))
    }
}

private class BuiltIn(kind:RuntimeKind,val inspect:(Context,String)->RuntimeStatus):RuntimeProvider(kind){
    override suspend fun inspect(app:Context,project:String):RuntimeStatus=inspect.invoke(app,project)
}

internal fun runtimeProviders():List<RuntimeProvider> = listOf(
    CodexProvider,PythonComponentProvider,BashProvider,
    BuiltIn(RuntimeKind.NATIVE){app,_->
        val model=app.settings().getString("chatModel",offlineModel)
        ready(if(model==offlineModel)uiString(R.string.pref_local_assistant) else "Chat Completions")
    },
    BuiltIn(RuntimeKind.MICRO){app,project->
        if(JavaScriptSandbox.isSupported()){
            val store=PythonFiles(File(app.noBackupFilesDir,"agent-python"),project)
            ready(uiString(R.string.pref_built_in_isolated_webview),store.projectBytes())
        }else unsupported(uiString(R.string.pref_update_android_system_webview))
    },
    BuiltIn(RuntimeKind.EXTERNAL){app,_->
        val installed=try{app.packageManager.getPackageInfo("com.termux",0).versionName}
            catch(_:PackageManager.NameNotFoundException){null}
        when {
            installed==null->missing(uiString(R.string.pref_full_termux_required))
            app.checkSelfPermission(termuxPermission)!=PackageManager.PERMISSION_GRANTED->configure(uiString(R.string.pref_command_execution_permission_required))
            app.settings().getString("execution.packages","off")!="on"->configure(uiString(R.string.pref_external_package_management_is_off))
            else->ready("Termux "+installed+" · "+TermuxPackages.supportedNames.size+uiString(R.string.pref_optional_tools))
        }
    },
    BuiltIn(RuntimeKind.GRADLE){app,_->
        val guide=app.getSharedPreferences("first-run",0)
        val installed=try{app.packageManager.getPackageInfo("com.termux",0).versionName}
            catch(_:PackageManager.NameNotFoundException){null}
        when{
            installed==null->missing(uiString(R.string.pref_full_termux_required))
            app.checkSelfPermission(termuxPermission)!=PackageManager.PERMISSION_GRANTED->configure(uiString(R.string.pref_termux_access_required))
            guide.getString("envState",null)=="ready"->ready(uiString(R.string.pref_last_check_sdk)+guide.getString("envSdk","")+" · Termux "+installed)
            else->configure("Termux "+installed+uiString(R.string.pref_check_build_tools_1083))
        }
    },
    BuiltIn(RuntimeKind.PHONE){app,_->
        val prefs=app.settings()
        val broker=runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)
        val virtual=prefs.getString(phoneDisplayKey,"主屏")=="虚拟屏"
        when {
            prefs.phoneAccess()==phoneOff->configure(uiString(R.string.pref_control_is_off))
            broker->ready(if(virtual)uiString(R.string.pref_virtual_display_device_service) else uiString(R.string.pref_main_display_device_service))
            virtual->configure(uiString(R.string.pref_virtual_display_requires_device_service))
            SkyAccessibility.connected!=null->ready(uiString(R.string.pref_main_display_accessibility))
            else->configure(uiString(R.string.pref_check_device_access))
        }
    },
    BuiltIn(RuntimeKind.SYSTEM){_,_->ready("Android "+android.os.Build.VERSION.RELEASE+" · API "+android.os.Build.VERSION.SDK_INT)},
    BuiltIn(RuntimeKind.REMOTE){app,project->
        val address=app.getSharedPreferences(projectPrefs(project),0).getString("remote.bridge","").orEmpty()
        configure(if(address.isEmpty())uiString(R.string.pref_not_configured_connect_manually) else uiString(R.string.pref_address_saved_tap_to_connect))
    }
)
