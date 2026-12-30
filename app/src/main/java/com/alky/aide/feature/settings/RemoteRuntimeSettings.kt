package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

@Composable private fun BridgeKey(label:String,key:String,change:(String)->Unit){
    top.yukonga.miuix.kmp.basic.TextField(key,{change(it.take(2048))},Modifier.fillMaxWidth(),
        label=label,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
        singleLine=true,visualTransformation=PasswordVisualTransformation())
}

@Composable internal fun RemoteRuntimeSettings(ws:Workspace){
    key(ws.projectId){
        val prefs=ws.preferences
        val scope=rememberCoroutineScope()
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        var address by remember {mutableStateOf(prefs.getString("remote.bridge","").orEmpty())}
        var token by remember {mutableStateOf("")}
        var shellKey by remember {mutableStateOf("")}
        var client by remember {mutableStateOf<BridgeRuntime?>(null)}
        var project by remember {mutableStateOf<BridgeProject?>(null)}
        var job by remember {mutableStateOf<Job?>(null)}
        var confirm by remember {mutableStateOf<String?>(null)}
        var openShell by remember {mutableStateOf(false)}
        var terminal by remember {mutableStateOf<Channel<String>?>(null)}
        var command by remember {mutableStateOf("")}
        var result by remember {mutableStateOf("")}
        var note by remember {mutableStateOf("")}
        val busy=job!=null
        fun disconnect(){
            job?.cancel()
            openShell=false
            confirm=null
            token="";shellKey="";command="";result=""
            client=null;project=null;terminal=null
            note=""
        }
        DisposableEffect(lifecycle){
            val observer=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_STOP)disconnect()}
            lifecycle.addObserver(observer)
            onDispose{lifecycle.removeObserver(observer);disconnect()}
        }
        fun run(title:String,action:suspend ()->Unit){
            if(job!=null)return
            result=""
            note=title
            val pending=scope.launch(start=CoroutineStart.LAZY) {
                try{
                    RuntimeRegistry.manual(ws.context,ws.projectId,"remote_shell",title.substringBefore(" · "),action)
                }catch(e:CancellationException){
                    if(client!=null)note=uiString(R.string.pref_stop_requested_if_disconnected_check_the)
                    throw e
                }catch(e:Exception){
                    note=e.localizedMessage?.take(180) ?: uiString(R.string.pref_remote_operation_failed)
                }finally{
                    job=null
                }
            }
            job=pending
            pending.start()
        }
        val host=project
        val connection=client
        SettingsSection(uiString(R.string.pref_project_connection)){
            if(host==null || connection==null){
                SettingsInfo("AIDE Bridge",uiString(R.string.pref_use_trusted_https_only_only_the),"cloud")
                SettingsForm {
                    AideInput(address,{address=it.take(1024);token=""},Modifier.fillMaxWidth(),label=uiString(R.string.pref_endpoint),
                        hint="https://dev.example.com",enabled=!busy,keyboardType=KeyboardType.Uri)
                    BridgeKey(uiString(R.string.pref_workspace_token),token){token=it}
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        WorkbenchButton({
                            val url=address
                            val secret=token
                            run(uiString(R.string.pref_connecting)){
                                val bridge=BridgeRuntime(url,secret)
                                val info=bridge.connect()
                                currentCoroutineContext().ensureActive()
                                prefs.edit().putString("remote.bridge",bridgeAddress(url).toString()).apply()
                                client=bridge
                                project=info
                                token=""
                                note=uiString(R.string.pref_connected_850)
                            }
                        },enabled=!busy && token.isNotEmpty() && address.isNotBlank()){Text(uiString(R.string.pref_connect))}
                        if(prefs.contains("remote.bridge"))WorkbenchButton({
                            prefs.edit().remove("remote.bridge").apply()
                            address="";token=""
                        },enabled=!busy){Text(uiString(R.string.pref_clear_address))}
                    }
                }
            }else{
                SettingsInfo(host.name,host.id+" · "+bridgeAddress(address).host,"cloud")
                SettingsAction(uiString(R.string.pref_disconnect),uiString(R.string.pref_clear_session_token_and_terminal_output)){disconnect()}
            }
            if(note.isNotBlank())SettingsInfo(uiString(R.string.pref_status),note)
            if(busy)SettingsAction(if(terminal!=null)uiString(R.string.pref_close_terminal) else uiString(R.string.pref_stop)){job?.cancel()}
        }
        if(connection!=null && host!=null){
            SettingsSection(uiString(R.string.pref_host_tasks)){
                if(host.tasks.isEmpty())SettingsInfo(uiString(R.string.pref_no_tasks_configured),uiString(R.string.pref_add_tasks_on_the_host_then))
                host.tasks.forEach {name->SettingsAction(name,enabled=!busy){confirm=name}}
            }
            if(host.terminal && !busy)SettingsSection(uiString(R.string.pref_interactive_shell)){
                SettingsInfo(uiString(R.string.pref_trusted_hosts_only),uiString(R.string.pref_use_a_separate_aide_shell_token),"lock")
                SettingsForm {
                    BridgeKey(uiString(R.string.pref_shell_token),shellKey){shellKey=it}
                    WorkbenchButton({openShell=true},enabled=shellKey.isNotEmpty()){Text(uiString(R.string.pref_open_remote_terminal))}
                }
            }
            DialogRequest(confirm){name->WorkspaceDialog({confirm=null},uiString(R.string.pref_run_host_task),
                text={Text(uiString(R.string.pref_run_on)+host.name+uiString(R.string.pref_task)+name+uiString(R.string.pref_remote_files_may_change))},
                confirmButton={WorkbenchButton({
                    confirm=null
                    run(uiString(R.string.pref_running_869)+name){
                        connection.runTask(host,name){result=it}
                        note=uiString(R.string.pref_completed_870)+name
                    }
                },enabled=!busy){Text(uiString(R.string.pref_run))}},dismissButton={WorkbenchButton({confirm=null}){Text(uiString(R.string.pref_cancel))}})}
            DialogWhen(openShell){
                WorkspaceDialog({openShell=false},uiString(R.string.pref_allow_this_remote_shell_session),
                    text={Text(uiString(R.string.pref_connect_to)+bridgeAddress(address).host+uiString(R.string.pref_only_your_input_is_sent_leaving))},
                    confirmButton={WorkbenchButton({
                        openShell=false
                        val secret=shellKey
                        shellKey=""
                        run(uiString(R.string.pref_opening_terminal)){
                            val inputs=Channel<String>(8)
                            try{
                                connection.terminal(host,secret,inputs,{terminal=inputs;note=uiString(R.string.pref_connected_line_mode)}){result=it}
                                note=uiString(R.string.pref_terminal_closed)
                            }finally{
                                inputs.close()
                                command=""
                                terminal=null
                            }
                        }
                    },enabled=!busy){Text(uiString(R.string.pref_allow_once))}},
                    dismissButton={WorkbenchButton({openShell=false}){Text(uiString(R.string.pref_cancel))}})
            }
        }
        if(result.isNotBlank() || terminal!=null)SettingsSection(uiString(R.string.pref_remote_output)){
            val scroll=rememberScrollState()
            LaunchedEffect(result){scroll.scrollTo(scroll.maxValue)}
            SettingsForm{
                SelectionContainer{
                    Text(result,modifier=Modifier.fillMaxWidth().heightIn(min=72.dp,max=240.dp).verticalScroll(scroll),
                        style=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace))
                }
                terminal?.let {inputs->
                    AideInput(command,{command=it.take(4095).replace("\n"," ").replace("\r"," ")},
                        Modifier.fillMaxWidth(),label=uiString(R.string.pref_single_line_command))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        WorkbenchButton({if(inputs.trySend(command+"\n").isSuccess)command="" else note=uiString(R.string.pref_input_pending_retry_shortly)}){Text(uiString(R.string.pref_send))}
                        WorkbenchButton({if(!inputs.trySend("\u0003").isSuccess)note=uiString(R.string.pref_retry_shortly)}){Text("Ctrl+C")}
                        WorkbenchButton({job?.cancel()}){Text(uiString(R.string.pref_close))}
                    }
                }
            }
        }
    }
}
