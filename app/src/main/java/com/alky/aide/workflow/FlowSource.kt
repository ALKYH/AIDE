package com.alky.aide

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
        }catch(e:Exception){error=e.localizedMessage ?: "工作流格式有误"}
    }
    WorkspaceDialog(close,when{ai->"AI 生成工作流";editing->"工作流 DSL";else->"导入 DSL"},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(offline)Text("请先在对话框里选择在线模型。生成时只发送你的需求，不会运行卡片。",style=workspaceBody())
            else if(ai && input.isEmpty() && preview==null){
                Text("描述目标和分支规则，由 "+model+" 生成可编辑的卡片。",style=workspaceBody())
                AideInput(idea,{if(it.length<=5000)idea=it},label="工作流需求",maxLines=6,enabled=job==null)
                if(job!=null)Text("正在生成并校验…",style=workspaceMeta())
            }else{
                val parsed=preview
                if(parsed!=null){
                    Text(parsed.name,style=workspaceTitle())
                    Text("确认后保存到新工作流，手动启动才会执行。",style=workspaceMeta())
                    fun synopsis(nodes:List<FlowNode>,pad:String=""):String=buildString {
                        for((i,node) in nodes.withIndex()){
                            appendLine(pad+(i+1)+" · "+node.title.ifBlank {node.kind.name})
                            if(node.prompt.isNotBlank())appendLine(pad+node.prompt)
                            when(node.kind){
                                FlowKind.Loop -> appendLine(pad+"循环 "+node.repeat+" 次")
                                FlowKind.Condition -> {
                                    if(node.rule!="model")appendLine(pad+(if(node.rule=="contains")"包含 " else "不包含 ")+node.match)
                                    appendLine(pad+"满足条件")
                                }
                                else -> Unit
                            }
                            if(node.yes.isNotEmpty())append(synopsis(node.yes,pad+"    "))
                            if(node.no.isNotEmpty()){appendLine(pad+"否则");append(synopsis(node.no,pad+"    "))}
                        }
                    }
                    Text(remember(parsed){synopsis(parsed.steps).trimEnd()},style=workspaceBody())
                    WorkbenchButton({preview=null}){Text("编辑 DSL")}
                }else{
                    Text("版本 1 · JSON 格式，保存前会校验所有分支。",style=workspaceMeta())
                    AideInput(input,{input=it;error=""},label="工作流 JSON",maxLines=12)
                    if(input.isNotBlank())WorkbenchButton({
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AIDE workflow",input))
                    }){Glyph("copy",16);Text("  复制 DSL")}
                }
            }
            if(error.isNotEmpty())Text(error,style=workspaceBody(),color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={
        when {
            offline -> WorkbenchButton(modelSettings){Text("前往对话")}
            ai && input.isEmpty() -> WorkbenchButton({
                error=""
                job=scope.launch {
                    try{
                        val source=generate(idea.trim())
                        val parsed=withContext(Dispatchers.Default){runCatching {FlowDsl.parse(source)}}
                        input=source
                        preview=parsed.getOrThrow()
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){error=e.localizedMessage ?: "生成失败"}
                    finally{job=null}
                }
            },enabled=idea.isNotBlank() && job==null){Text("生成")}
            else -> WorkbenchButton(::checkSource,enabled=input.isNotBlank()){
                Text(if(editing || preview!=null)"保存" else "预览")
            }
        }
    },dismissButton={WorkbenchButton(close){Text("取消")}})
}
