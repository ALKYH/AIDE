package com.alky.aide

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

internal fun schemeCatalog(raw:String):List<ToolchainScheme>{
    val list=JSONArray(raw)
    return builtinSchemes+(0 until list.length()).map {ToolchainScheme.parse(list.getString(it))}
}

internal suspend fun generateScheme(model:TurnEngine,schema:String,prompt:String):ToolchainScheme{
    val history=JSONArray().put(msg("system","为 AIDE 生成一个可保存的工具链方案，只输出符合下列 JSON Schema 的 JSON。"+
        "使用新的唯一 id 和名称。选择 termux 时 args 是程序和各个参数，步骤共享同一项目快照，outputs 为最终要导出的相对文件名。"+
        "选择 micropython 时每步仅传一个项目 .py 文件，outputs 为空。android 是内置面板，不能创建副本。\n"+schema))
        .put(msg("user",prompt))
    val answer=model.next(history,emptySet()).getString("content").trim()
    val json=if(answer.startsWith("```") && answer.endsWith("```"))
        answer.substringAfter('\n').removeSuffix("```").trim() else answer
    return ToolchainScheme.parse(json)
}

@Composable internal fun ToolchainPage(ws:Workspace,locked:Boolean,selected:String,choose:(String)->Unit,
    run:(ToolchainScheme)->Unit,incoming:String?,consumeIncoming:()->Unit,generate:suspend (String)->ToolchainScheme,modelForm:@Composable ()->Unit,
    generatorRequested:Boolean,consumeGenerator:()->Unit,
    android:@Composable (@Composable ()->Unit)->Unit){
    val prefs=ws.preferences
    val catalog by pref(prefs,"scheme.catalog","[]")
    val schemes=remember(catalog){schemeCatalog(catalog)}
    val current=schemes.firstOrNull {it.id==selected} ?: builtinSchemes.first()
    val job by pref(prefs,"scheme.job","")
    val active by pref(prefs,"scheme.active","")
    val pending=job.isNotEmpty()
    val enabled=!locked && !pending
    val scope=rememberCoroutineScope()
    var page by rememberSaveable(ws.projectId){mutableStateOf("")}
    var original by rememberSaveable(ws.projectId){mutableStateOf("")}
    var draft by rememberSaveable(ws.projectId){mutableStateOf("")}
    var prompt by rememberSaveable(ws.projectId){mutableStateOf("")}
    var error by rememberSaveable(ws.projectId){mutableStateOf("")}
    var generating by remember {mutableStateOf(false)}
    var generation by remember {mutableStateOf<kotlinx.coroutines.Job?>(null)}
    var exportJob by rememberSaveable {mutableStateOf("")}
    var exportIndex by rememberSaveable {mutableIntStateOf(-1)}
    var exportJson by rememberSaveable {mutableStateOf("")}
    fun leaveEditor(){generation?.cancel();page="";error=""}
    fun editor(raw:String,id:String="",target:String="编辑方案"){
        draft=raw;original=id;page=target;error="";prompt=""
    }
    var modelOpen by rememberSaveable {mutableStateOf(false)}
    LaunchedEffect(incoming,enabled,page,generatorRequested){
        if(incoming!=null && enabled && page.isEmpty()){
            editor(incoming,target="方案预览")
            consumeIncoming()
        }else if(generatorRequested && enabled && page.isEmpty()){
            editor("",target="AI 生成方案")
            consumeGenerator()
        }
    }
    val importFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch{
            try{
                val raw=withContext(Dispatchers.IO){requireNotNull(ws.context.contentResolver.openInputStream(uri)).use {input->
                    val bytes=java.io.ByteArrayOutputStream()
                    val buffer=ByteArray(4096)
                    while(true){val n=input.read(buffer);if(n<0)break;require(bytes.size()+n<=32768){"方案超过 32 KiB"};bytes.write(buffer,0,n)}
                    bytes.toString("UTF-8")
                }}
                editor(ToolchainScheme.parse(raw).json(),target="方案预览")
            }catch(e:CancellationException){throw e}catch(e:Exception){error="导入失败："+e.localizedMessage}
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null)scope.launch{
            try{
                withContext(Dispatchers.IO){requireNotNull(ws.context.contentResolver.openOutputStream(uri,"wt")).use {out->
                    if(exportIndex<0)out.write(exportJson.toByteArray())
                    else File(ws.schemeResults(exportJob),exportIndex.toString()).inputStream().use {it.copyTo(out)}
                }}
                error="已导出"
            }catch(e:CancellationException){throw e}catch(e:Exception){error="导出失败："+e.localizedMessage}
        }
    }
    fun save(){
        try{
            check(enabled){"任务执行期间无法保存方案"}
            val scheme=ToolchainScheme.parse(draft)
            require(scheme.engine!=SchemeEngine.Android && builtinSchemes.none {it.id==scheme.id}){"请为自定义方案使用独立 ID 和引擎"}
            require(original.isEmpty() || original==scheme.id){"编辑已有方案时请保留原 ID"}
            require(schemes.none {it.id!=original && (it.id==scheme.id || it.name==scheme.name)}){"方案 ID 或名称已存在"}
            val custom=schemes.drop(builtinSchemes.size).filter {it.id!=original}+scheme
            require(custom.size<=24){"每个项目最多保存 24 个自定义方案"}
            prefs.edit().putString("scheme.catalog",JSONArray(custom.map {it.json()}).toString())
                .putString("scheme.selection",scheme.id).apply()
            page="";error=""
        }catch(e:Exception){error=e.localizedMessage ?: "方案无效"}
    }
    if(page.isNotEmpty()){
        BackHandler(enabled=!modelOpen,onBack=::leaveEditor)
        ModelSheet(modelOpen,{modelOpen=false},modelForm)
        SettingsPageLayout(page,::leaveEditor){
            if(page=="AI 生成方案")SettingsSection("构建需求"){
                if(prompt.isBlank())SettingsLink("skill","填入示例","Node.js · 测试、构建并导出文件"){
                    prompt="用 Termux 执行 npm ci、npm test 和 npm run build，导出 dist/index.html。"
                }
                SettingsForm{
                    AideInput(prompt,{prompt=it.take(4000)},label="描述语言、步骤和期望产物",maxLines=4,enabled=!generating)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        WorkbenchButton({modelOpen=true},Modifier.weight(1f),enabled=!generating,
                            emphasis=WorkbenchEmphasis.Secondary){Text("模型设置")}
                        WorkbenchButton({
                            generating=true
                            error=""
                            generation=scope.launch{
                                try{val proposal=generate(prompt);draft=proposal.json();page="方案预览"}
                                catch(e:CancellationException){throw e}catch(e:Exception){error=e.localizedMessage.orEmpty()}
                                finally{generating=false}
                            }
                        },Modifier.weight(1f),enabled=!generating && prompt.isNotBlank(),
                            emphasis=WorkbenchEmphasis.Primary){Text(if(generating)"正在生成…" else "生成草案")}
                    }
                }
            }else if(page=="方案预览"){
                val proposed=remember(draft){ToolchainScheme.parse(draft)}
                SettingsSection(proposed.name){
                    SettingsInfo(proposed.engine.title,proposed.id)
                    proposed.steps.forEachIndexed {i,step->SettingsInfo("${i+1}. "+step.title,step.command())}
                    if(proposed.outputs.isNotEmpty())SettingsInfo("预期产物",proposed.outputs.joinToString("\n"))
                    SettingsForm{
                        WorkbenchButton(::save,enabled=enabled,emphasis=WorkbenchEmphasis.Primary){Text("保存方案")}
                        WorkbenchButton({page="编辑方案";error=""}){Text("编辑 JSON")}
                    }
                }
            }else SettingsSection("Scheme v1"){SettingsForm{
                AideInput(draft,{draft=it.take(32768)},label="方案 JSON",maxLines=18)
                WorkbenchButton(::save,enabled=enabled,emphasis=WorkbenchEmphasis.Primary){Text("校验并保存")}
            }}
            if(error.isNotEmpty())SettingsInfo("提示",error)
        }
        return
    }
    val picker:@Composable ()->Unit={
        SettingsCard {
            val names=schemes.map {it.name+" · "+it.id}
            val commands=listOf("AI 生成方案…","新建方案…","导入方案文件…")
            SettingsChoice("工具链",names+commands,current.name+" · "+current.id,enabled=enabled){value->
                error=""
                when(value){
                    commands[0]->editor("",target="AI 生成方案")
                    commands[1]->editor(current.takeUnless {it.engine==SchemeEngine.Android}?.copy(id="my-build",name="我的构建")?.json()
                        ?: builtinSchemes[1].copy(id="my-python",name="我的 Python").json())
                    commands[2]->importFile.launch(arrayOf("application/json","text/*","application/octet-stream"))
                    else->choose(schemes[names.indexOf(value)].id)
                }
            }
        }
        if(error.isNotEmpty())SettingsInfo("提示",error)
    }
    if(current.engine==SchemeEngine.Android){android(picker);return}
    val log by pref(prefs,"scheme.log."+current.id,"")
    val artifact by pref(prefs,"scheme.artifact."+current.id,"")
    val files by pref(prefs,"scheme.files."+current.id,"[]")
    var forget by remember {mutableStateOf(false)}
    var removing by remember(current.id){mutableStateOf(false)}
    if(removing)WorkspaceDialog({removing=false},"删除工具链方案？",{Text("删除「"+current.name+"」的配置、执行记录和本地产物。")},
        {WorkbenchButton({
            removing=false
            if(enabled && current !in builtinSchemes){
                val remaining=schemes.drop(builtinSchemes.size).filter {it.id!=current.id}
                prefs.edit().putString("scheme.catalog",JSONArray(remaining.map {it.json()}).toString())
                    .putString("scheme.selection","android").remove("scheme.files."+current.id)
                    .remove("scheme.artifact."+current.id).remove("scheme.log."+current.id).apply()
                if(artifact.isNotBlank())scope.launch(Dispatchers.IO){ws.schemeResults(artifact).deleteRecursively()}
            }
        }){Text("删除")}}, {WorkbenchButton({removing=false}){Text("取消")}})
    if(forget)WorkspaceDialog({forget=false},"结束等待？",{Text("Termux 中已启动的进程可能继续运行。本次任务的迟到回执会被忽略。")},
        {WorkbenchButton({forget=false;val waiting=job;scope.launch(Dispatchers.IO){ws.endSchemeJob(waiting,"已结束等待")}}){Text("结束等待")}},
        {WorkbenchButton({forget=false}){Text("返回")}})
    SettingsPageLayout("构建",null,terminal=TerminalSource(current.name,log,running=pending && active==current.id)){
        picker()
        SettingsSection("执行步骤"){
            current.steps.forEachIndexed {i,step->SettingsInfo("${i+1}. "+step.title,step.command())}
            SettingsForm{
                Text(if(current.engine==SchemeEngine.Termux)"Termux · 在项目副本中运行。需要 "+(listOf("unzip")+current.steps.map {it.args.first()}).distinct().joinToString("、")+"。"
                    else "MicroPython · 运行项目入口，使用本项目的沙箱文件和环境。")
                if(current.outputs.isNotEmpty())Text("预期产物\n"+current.outputs.joinToString("\n"))
                WorkbenchButton({error="";run(current)},enabled=enabled,emphasis=WorkbenchEmphasis.Primary){Text("运行方案")}
                if(pending && !locked && current.engine==SchemeEngine.Termux && active==current.id)WorkbenchButton({forget=true}){Text("结束等待")}
            }
        }
        if(log.isNotBlank())SettingsSection("执行结果"){SettingsForm{SelectionContainer {Text(log)}}}
        if(artifact.isNotBlank() && files!="[]")SettingsSection("上次成功产物"){
            val names=remember(files){JSONArray(files)}
            for(i in 0 until names.length())SettingsAction(names.getString(i),"导出文件",enabled=!pending){
                exportIndex=i;exportJob=artifact;export.launch(names.getString(i).substringAfterLast('/'))
            }
        }
        SettingsSection("方案"){
            SettingsAction(if(current in builtinSchemes)"复制并编辑" else "编辑方案",enabled=enabled){
                if(current in builtinSchemes)editor(current.copy(id="my-"+current.id,name="我的 "+current.name).json())
                else editor(current.json(),current.id)
            }
            SettingsAction("导出 Scheme 文件"){exportIndex=-1;exportJson=current.json();export.launch(current.id+".aide-toolchain.json")}
            if(current !in builtinSchemes)SettingsAction("删除方案",enabled=enabled){removing=true}
        }
    }
}
