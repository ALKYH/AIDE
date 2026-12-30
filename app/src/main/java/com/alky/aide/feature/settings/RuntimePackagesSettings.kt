package com.alky.aide

import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Only the packaged, fixed probes are selectable. A user click must not override
 * the project policy or system permission if it changes while the dialog is open. */
@Composable internal fun RuntimePackagesSettings(ws:Workspace,settings:SharedPreferences,go:(String)->Unit){
    val choices=remember {TermuxPackages.supportedNames.sorted()}
    var packageName by rememberSaveable {mutableStateOf("nodejs")}
    var request by remember {mutableStateOf<TermuxPackages.Request?>(null)}
    var result by remember {mutableStateOf("")}
    var pending by remember {mutableStateOf<kotlinx.coroutines.Job?>(null)}
    val busy=pending!=null
    val scope=rememberCoroutineScope()
    val gate=LocalReviewGate.current ?: remember(settings){ToolReviewGate(settings)}
    val access by pref(settings,"execution.packages","off")
    val groups by pref(settings,"toolGroups",toolGroups.keys.joinToString(","))
    val denied by pref(settings,"agentDeniedTools","")
    val allowed=termuxPackagesTool in configuredAgentTools(groups,denied,"off",access,false)
    var hasPermission by remember(ws){mutableStateOf(false)}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,ws){
        val observer=androidx.lifecycle.LifecycleEventObserver {_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)
                hasPermission=ws.context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED
        }
        lifecycle.addObserver(observer)
        onDispose {lifecycle.removeObserver(observer)}
    }
    SettingsSection(uiString(R.string.pref_external_termux)){
        if(!hasPermission)SettingsLink("term",uiString(R.string.pref_set_up_termux),uiString(R.string.pref_install_initialize_and_allow_commands)){go("Termux")}
        if(!allowed)SettingsLink("lock",prefLabel(reviewPage),uiString(R.string.pref_enable_external_termux_management_and_check)){go(reviewPage)}
        SettingsChoice(uiString(R.string.pref_choose_packages),choices,packageName,summary=uiString(R.string.pref_only_runs_in_full_termux_separate),enabled=!busy){
            packageName=it;result=""
        }
        val active=allowed && hasPermission && !busy
        SettingsAction(uiString(R.string.pref_check_versions),uiString(R.string.pref_check_installation_and_versions),active){
            request=TermuxPackages.Request(false,listOf(packageName))
        }
        SettingsAction(uiString(R.string.pref_install_missing_packages),uiString(R.string.pref_uses_termux_repositories_and_may_download),active){
            request=TermuxPackages.Request(true,listOf(packageName))
        }
    }
    if(busy || result.isNotEmpty())SettingsSection(uiString(R.string.pref_execution_result)){
        SettingsInfo(if(busy)uiString(R.string.pref_waiting_for_termux) else uiString(R.string.pref_package_manager),if(busy)uiString(R.string.pref_leaving_stops_the_wait_installation_may) else result)
        if(busy)SettingsAction(uiString(R.string.pref_stop_waiting)){pending?.cancel()}
    }
    DialogRequest(request){item->
        WorkspaceDialog({request=null},if(item.install)uiString(R.string.pref_install_packages) else uiString(R.string.pref_check_packages),
            text={Text(item.summary)},confirmButton={WorkbenchButton({
                request=null
                result=""
                val next=scope.launch(start=kotlinx.coroutines.CoroutineStart.LAZY) {
                    try{
                        val args=JSONObject().put("operation",if(item.install)"install" else "check")
                            .put("packages",item.packages.joinToString(" "))
                        val live=configuredAgentTools(settings.getString("toolGroups",toolGroups.keys.joinToString(",")).orEmpty(),
                            settings.getString("agentDeniedTools","").orEmpty(),"off",
                            settings.getString("execution.packages","off").orEmpty(),false)
                        check(termuxPackagesTool in live && gate.permitted(termuxPackagesTool,args)){uiString(R.string.pref_access_denied_check_review_rules)}
                        result=RuntimeRegistry.manual(ws.context,ws.projectId,termuxPackagesTool,
                            (if(item.install)uiString(R.string.pref_install) else uiString(R.string.pref_check))+uiString(R.string.pref_termux_packages_902)+item.packages.single()){
                            val receipt=withContext(Dispatchers.IO){ws.runTermuxPackages(item)}
                            // TermuxPackages.report has a fixed protocol prefix in all app locales.
                            check(!receipt.startsWith("失败：")){receipt}
                            receipt
                        }
                    }catch(e:CancellationException){
                        result=uiString(R.string.pref_stopped_waiting_termux_may_still_be)
                        throw e
                    }
                    catch(e:Exception){result=e.localizedMessage ?: uiString(R.string.pref_action_failed)}
                    finally{pending=null}
                }
                pending=next
                next.start()
            },enabled=!busy && allowed && hasPermission){Text(if(item.install)uiString(R.string.pref_install) else uiString(R.string.pref_check))}},
            dismissButton={WorkbenchButton({request=null}){Text(uiString(R.string.pref_cancel))}})
    }
}
