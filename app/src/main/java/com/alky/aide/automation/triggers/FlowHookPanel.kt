package com.alky.aide

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun hookExample(method:String,secret:String):String {
    require(secret.matches(Regex("[a-f0-9]{64}")))
    if(method=="webhook")return """
        import hmac, time, uuid, http.client
        event = str(int(time.time())) + ":" + uuid.uuid4().hex
        sig = hmac.digest(b"$secret", event.encode("ascii"), "sha256").hex()
        conn = http.client.HTTPConnection("127.0.0.1", $flowWebhookPort, timeout=4)
        conn.request("POST", "/trigger", body=b"", headers={
            "X-AIDE-Event": event, "X-AIDE-Signature": sig
        })
        print(conn.getresponse().status)
        conn.close()
    """.trimIndent()
    return "am broadcast --user current -a $triggerAction -n com.alky.aide/.WorkflowSignalReceiver "+
        "--es token $secret --es event \"$(cat /proc/sys/kernel/random/uuid)\""
}

@Composable internal fun FlowHookPanel(shelf:FlowShelf,flow:SavedFlow){
    val app=LocalContext.current
    val scope=rememberCoroutineScope()
    val active by webhookReady.collectAsState()
    val web=flow.schedule.event=="webhook"
    var confirm by remember(flow.id){mutableStateOf(false)}
    var status by remember(flow.id){mutableStateOf("")}
    Text(if(web)uiString(R.string.work_local_post_127_0_0_1, flowWebhookPort)+(if(active)uiString(R.string.work_listening) else uiString(R.string.work_check_the_port))
        else uiString(R.string.work_explicit_broadcasts_only, triggerAction),style=workspaceBody())
    Text(uiString(R.string.work_deduplicates_the_last_64_event_ids),style=workspaceMeta())
    if(!confirm)SettingsAction(if(web)uiString(R.string.work_copy_python_example) else uiString(R.string.work_copy_android_shell_example),
        status.ifBlank {uiString(R.string.work_includes_a_key_confirm_before_copying)}){confirm=true}
    PanelExpansion(confirm){
        Column {
            Text(uiString(R.string.work_the_clipboard_will_contain_a_key),style=workspaceBody())
            WorkbenchButton({
                confirm=false
                scope.launch {
                    val key=withContext(Dispatchers.IO){FlowAlarms.secret(app,shelf.project,flow.id)}
                    status=runCatching {
                        val item=ClipData.newPlainText(uiString(R.string.work_aide_workflow),hookExample(flow.schedule.event,key))
                        item.description.extras=PersistableBundle().apply {putBoolean("android.content.extra.IS_SENSITIVE",true)}
                        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(item)
                        uiString(R.string.work_copied_keep_the_key_private)
                    }.getOrDefault(uiString(R.string.work_could_not_copy_save_the_trigger))
                }
            }){Text(uiString(R.string.work_confirm_copy))}
        }
    }
}
