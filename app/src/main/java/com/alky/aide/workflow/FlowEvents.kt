package com.alky.aide

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier

internal const val quickFlowAction="com.alky.aide.OPEN_WORKFLOW"

internal fun pinFlow(context:Context,project:String,flow:SavedFlow) {
    val manager=context.getSystemService(ShortcutManager::class.java)
    check(manager!=null && manager.isRequestPinShortcutSupported){uiString(R.string.work_launcher_does_not_support_pinned_shortcuts)}
    val key=project+"/"+flow.id
    val info=ShortcutInfo.Builder(context,"flow."+flow.id)
        .setShortLabel(flow.spec.name)
        .setIcon(Icon.createWithResource(context,context.applicationInfo.icon))
        .setIntent(Intent(context,Studio::class.java).setAction(quickFlowAction).putExtra("workflow",key))
        .build()
    check(manager.requestPinShortcut(info,null)){uiString(R.string.work_shortcut_not_accepted)}
}

internal fun validFlowKey(project:String,id:String)=runCatching {
    (project=="default" || java.util.UUID.fromString(project).toString()==project) &&
        java.util.UUID.fromString(id).toString()==id
}.getOrDefault(false)

internal data class ShareChoice(val files:List<DeviceChatFile>,val flows:List<SavedFlow>,val text:String="")

internal fun FlowSchedule.acceptsFiles(files:List<DeviceChatFile>)=
    kind=="share" && files.isNotEmpty() && (event.isEmpty() || event=="files" ||
        event=="image" && files.all {it.mime.startsWith("image/")})

internal fun FlowSchedule.acceptsText(text:String)=kind=="share" && text.isNotBlank() &&
    (event=="text" || event=="url" && runCatching {
        val uri=java.net.URI(text.trim())
        uri.scheme.lowercase() in setOf("http","https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false))

// Text sent from a third-party activity remains attachment data. In particular
// it cannot become a local slash command, workflow DSL or executable Python.
internal suspend fun <T> withSharedText(context:Context,text:String,action:suspend (List<DeviceChatFile>)->T):T {
    val file=java.io.File(context.cacheDir,"shared-text/"+java.util.UUID.randomUUID()+".txt")
    try {
        val input=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
            check(text.length in 1..16000)
            val parent=checkNotNull(file.parentFile)
            check(parent.isDirectory || parent.mkdirs())
            parent.listFiles()?.filter {it.lastModified()<System.currentTimeMillis()-86400000L}?.forEach {it.delete()}
            file.writeText(text)
            val uri=androidx.core.content.FileProvider.getUriForFile(context,context.packageName+".releases",file)
            DeviceChatFile(uri.toString(),"share.txt","text/plain")
        }
        return action(listOf(input))
    }finally{
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable+kotlinx.coroutines.Dispatchers.IO){file.delete()}
    }
}

@Composable internal fun ShareFlowDialog(choice:ShareChoice,ready:Boolean,model:String,
    close:()->Unit,select:(SavedFlow?)->Unit){
    WorkspaceDialog(close,uiString(R.string.work_shared_items),text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            Text(choice.text.take(180).ifEmpty {choice.files.joinToString("、"){it.name}},style=workspaceBody())
            SettingsAction(uiString(R.string.work_add_to_current_chat),uiString(R.string.work_keep_draft_and_send_later),ready){select(null)}
            Text(uiString(R.string.work_choosing_a_workflow_runs_it_now)+model,style=workspaceMeta())
            choice.flows.forEach {flow->
                SettingsAction(uiString(R.string.work_run_prefix)+flow.spec.name,flow.spec.steps.firstOrNull()?.prompt?.take(110).orEmpty(),ready){select(flow)}
            }
        }
    },confirmButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
}
