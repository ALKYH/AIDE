package com.alky.aide

import com.alky.aide.engine.FlowKind
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import androidx.compose.material3.Text

@Composable internal fun FlowSourceDialog(initial:FlowSpec?,ai:Boolean,model:String,generate:suspend (String)->String,
    dismiss:()->Unit,modelSettings:()->Unit,accept:(FlowSpec)->Unit){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val editing=initial!=null
    var input by remember {mutableStateOf(if(initial==null)"" else JSONObject(FlowDsl.encode(initial)).toString(2))}
    var idea by remember {mutableStateOf("")}
    var error by remember {mutableStateOf("")}
    var job by remember {mutableStateOf<Job?>(null)}
    var preview by remember {mutableStateOf<FlowSpec?>(null)}
    val offline=ai && model==offlineModel
    val close={job?.cancel();dismiss()}
    fun checkSource(){
        try{
            val value=FlowDsl.parse(input)
            if(preview==null && !editing)preview=value else accept(value)
        }catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_invalid_workflow)}
    }
    WorkspaceDialog(close,when{ai->uiString(R.string.work_generate_workflow_with_ai);editing->uiString(R.string.work_workflow_dsl);else->uiString(R.string.work_import_dsl)},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(offline)Text(uiString(R.string.work_choose_an_online_model_in_chat),style=workspaceBody())
            else if(ai && input.isEmpty() && preview==null){
                Text(uiString(R.string.work_describe_the_goal_and_branches)+model+uiString(R.string.work_will_generate_editable_cards),style=workspaceBody())
                AideInput(idea,{if(it.length<=5000)idea=it},label=uiString(R.string.work_workflow_request),maxLines=6,enabled=job==null)
                if(job!=null)Text(uiString(R.string.work_generating_and_checking),style=workspaceMeta())
            }else{
                val parsed=preview
                if(parsed!=null){
                    Text(parsed.name,style=workspaceTitle())
                    Text(uiString(R.string.work_save_as_a_new_workflow_run),style=workspaceMeta())
                    fun synopsis(nodes:List<FlowNode>,pad:String=""):String=buildString {
                        for((i,node) in nodes.withIndex()){
                            appendLine(pad+(i+1)+" · "+node.title.ifBlank {node.kind.name})
                            if(node.prompt.isNotBlank())appendLine(pad+node.prompt)
                            when(node.kind){
                                FlowKind.Loop -> appendLine(pad+uiString(R.string.work_loop_repeat, node.repeat))
                                FlowKind.Condition -> {
                                    if(node.rule!="model")appendLine(pad+(if(node.rule=="contains")uiString(R.string.work_contains_prefix) else uiString(R.string.work_excludes_prefix))+node.match)
                                    appendLine(pad+uiString(R.string.work_branch_then))
                                }
                                else -> Unit
                            }
                            if(node.yes.isNotEmpty())append(synopsis(node.yes,pad+"    "))
                            if(node.no.isNotEmpty()){appendLine(pad+uiString(R.string.work_branch_else));append(synopsis(node.no,pad+"    "))}
                        }
                    }
                    Text(remember(parsed){synopsis(parsed.steps).trimEnd()},style=workspaceBody())
                    WorkbenchButton({preview=null}){Text(uiString(R.string.work_edit_dsl))}
                }else{
                    Text(uiString(R.string.work_json_v1_all_branches_are_checked),style=workspaceMeta())
                    AideInput(input,{input=it;error=""},label=uiString(R.string.work_workflow_json),maxLines=12)
                    if(input.isNotBlank())WorkbenchButton({
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AIDE workflow",input))
                    }){Glyph("copy",16);Text(uiString(R.string.work_copy_dsl))}
                }
            }
            if(error.isNotEmpty())Text(error,style=workspaceBody(),color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={
        when {
            offline -> WorkbenchButton(modelSettings){Text(uiString(R.string.work_open_chat))}
            ai && input.isEmpty() -> WorkbenchButton({
                error=""
                job=scope.launch {
                    try{
                        val source=generate(idea.trim())
                        val parsed=withContext(Dispatchers.Default){runCatching {FlowDsl.parse(source)}}
                        input=source
                        preview=parsed.getOrThrow()
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_generation_failed)}
                    finally{job=null}
                }
            },enabled=idea.isNotBlank() && job==null){Text(uiString(R.string.work_generate))}
            else -> WorkbenchButton(::checkSource,enabled=input.isNotBlank()){
                Text(if(editing || preview!=null)uiString(R.string.work_save) else uiString(R.string.work_preview))
            }
        }
    },dismissButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
}
