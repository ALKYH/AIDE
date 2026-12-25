package com.alky.aide

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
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

@Composable internal fun SchemePanelPreview(scheme:ToolchainScheme){
    var options by remember(scheme){mutableStateOf("{}")}
    var sheet by remember(scheme){mutableStateOf<SchemeSheet?>(null)}
    SchemePanel(scheme,options,{options=it},preview=true){button->
        val plan=if(button.action==SchemeAction.Run)scheme.resolveRun(schemeValues(options),button) else scheme
        sheet=SchemeSheet(button.action,plan)
    }
    SchemeSheetDialog(sheet,{sheet=null})
}

@Composable internal fun ToolchainPage(ws:Workspace,locked:Boolean,selected:String,choose:(String)->Unit,
    run:(ToolchainScheme)->Unit,incoming:String?,consumeIncoming:()->Unit,design:(ToolchainScheme?)->Unit,
    generatorRequested:Boolean,consumeGenerator:()->Unit,
    android:@Composable (@Composable ()->Unit)->Unit){
    val prefs=ws.preferences
    val catalog by pref(prefs,"scheme.catalog","[]")
    val schemes=remember(catalog){schemeCatalog(catalog)}
    val bound=schemes.firstOrNull {it.id==selected}
    val current=bound ?: builtinSchemes.first()
    val job by pref(prefs,"scheme.job","")
    val active by pref(prefs,"scheme.active","")
    val pending=job.isNotEmpty()
    val enabled=!locked && !pending
    val scope=rememberCoroutineScope()
    var page by rememberSaveable(ws.projectId){mutableStateOf("")}
    var original by rememberSaveable(ws.projectId){mutableStateOf("")}
    var draft by rememberSaveable(ws.projectId){mutableStateOf("")}
    var error by rememberSaveable(ws.projectId){mutableStateOf("")}
    var exportJob by rememberSaveable {mutableStateOf("")}
    var exportIndex by rememberSaveable {mutableIntStateOf(-1)}
    var exportJson by rememberSaveable {mutableStateOf("")}
    fun leaveEditor(){page="";error=""}
    fun editor(raw:String,id:String="",target:String="编辑方案"){
        draft=raw;original=id;page=target;error=""
    }
    LaunchedEffect(incoming,enabled,page,generatorRequested){
        if(incoming!=null && enabled && page.isEmpty()){
            editor(incoming,target="方案预览")
            consumeIncoming()
        }else if(generatorRequested && enabled && page.isEmpty()){
            consumeGenerator()
            design(null)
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
            preparePublication(catalog,scheme,original).save(prefs)
            page="";error=""
        }catch(e:Exception){error=e.localizedMessage ?: "方案无效"}
    }
    if(page.isNotEmpty()){
        BackHandler(onBack=::leaveEditor)
        SettingsPageLayout(page,::leaveEditor){
            if(error.isNotEmpty())SettingsInfo("提示",error,"warning")
            if(page=="方案预览"){
                val proposed=remember(draft){ToolchainScheme.parse(draft)}
                SettingsCard {
                    SettingsInfo(proposed.name,proposed.engine.title+" · "+proposed.id+" · 预览不会执行命令","tiles")
                    SettingsForm {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                            WorkbenchButton({page="编辑方案";error=""},Modifier.weight(1f),emphasis=WorkbenchEmphasis.Secondary){Text("编辑 JSON")}
                            WorkbenchButton(::save,Modifier.weight(1f),enabled=enabled,emphasis=WorkbenchEmphasis.Primary){Text("保存方案")}
                        }
                    }
                }
                SchemePanelPreview(proposed)
                if(proposed.ui!=null)SettingsSection("全部命令与产物"){SchemeCommandList(proposed)}
            }else SettingsSection("Scheme v1"){SettingsForm{
                AideInput(draft,{draft=it.take(32768)},label="方案 JSON",maxLines=18)
                WorkbenchButton({
                    try{draft=ToolchainScheme.parse(draft).json();page="方案预览";error=""}
                    catch(e:Exception){error=e.localizedMessage ?: "方案无效"}
                },enabled=enabled,emphasis=WorkbenchEmphasis.Primary){Text("校验并预览")}
            }}
        }
        return
    }
    val picker:@Composable ()->Unit={
        val commands=listOf("AI 生成方案…","新建方案…","导入方案文件…")
        val names=remember(schemes){schemes.map {it.name}+unboundTitle}
        WindowDropdownPreference(items=names+commands,selectedIndex=if(bound==null)schemes.size else schemes.indexOf(current),
            title="工具链",summary=current.engine.title.takeIf {current.engine!=SchemeEngine.Android},enabled=enabled,
            onSelectedIndexChange={index->
                error=""
                when(index-names.size){
                    0->design(null)
                    1->editor(current.takeUnless {it.engine==SchemeEngine.Android}?.copy(id="my-build",name="我的构建")?.json()
                        ?: builtinSchemes[1].copy(id="my-python",name="我的 Python").json())
                    2->importFile.launch(arrayOf("application/json","text/*","application/octet-stream"))
                    else->choose(schemes.getOrNull(index)?.id ?: unboundScheme)
                }
            })
    }
    if(bound==null){
        MiuixPanelStyle {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp)
                .padding(bottom=LocalDockInset.current+16.dp),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                SettingsCard {picker()}
                if(error.isNotEmpty())SettingsInfo("提示",error)
                SettingsCard {
                    SettingsInfo("通用工作区","对话、文件处理和数据分析无需构建。要运行项目时，选择上方的工具链或让助手生成方案。","files")
                    SettingsLink("skill","生成工具链方案","在对话中确认步骤和产物",enabled=enabled){design(null)}
                }
            }
        }
        return
    }
    if(current.engine==SchemeEngine.Android){
        android {
            SettingsCard {picker()}
            if(error.isNotEmpty())SettingsInfo("提示",error)
        }
        return
    }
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
                    .putString("scheme.selection",unboundScheme).remove("scheme.files."+current.id)
                    .remove("scheme.artifact."+current.id).remove("scheme.log."+current.id).remove(current.optionsKey).apply()
                if(artifact.isNotBlank())scope.launch(Dispatchers.IO){ws.schemeResults(artifact).deleteRecursively()}
            }
        }){Text("删除")}}, {WorkbenchButton({removing=false}){Text("取消")}})
    if(forget)WorkspaceDialog({forget=false},"结束等待？",{Text("Termux 中已启动的进程可能继续运行。本次任务的迟到回执会被忽略。")},
        {WorkbenchButton({forget=false;val waiting=job;scope.launch(Dispatchers.IO){ws.endSchemeJob(waiting,"已结束等待")}}){Text("结束等待")}},
        {WorkbenchButton({forget=false}){Text("返回")}})
    var options by pref(prefs,current.optionsKey,"{}")
    var sheet by remember(current){mutableStateOf<SchemeSheet?>(null)}
    val names=remember(files,artifact){
        if(artifact.isBlank())emptyList() else JSONArray(files).let {array->List(array.length()){array.getString(it)}}
    }
    val builtIn=current in builtinSchemes
    val running=pending && active==current.id
    fun exportFile(index:Int){
        if(!pending && index in names.indices){
            exportIndex=index;exportJob=artifact;export.launch(names[index].substringAfterLast('/'))
        }
    }
    fun editScheme(){
        if(enabled)editor(current.editableCopy().json(),if(builtIn)"" else current.id)
    }
    fun exportScheme(){exportIndex=-1;exportJson=current.json();export.launch(current.id+".aide-toolchain.json")}
    fun activate(button:SchemeButton){
        error=""
        when(button.action){
            SchemeAction.Edit->editScheme()
            SchemeAction.Export->exportScheme()
            SchemeAction.Reset->options="{}"
            SchemeAction.Run->if(enabled){
                val plan=current.resolveRun(schemeValues(options),button)
                if(plan.steps.isEmpty())error="请启用至少一个步骤"
                else if(current.ui==null)run(plan)
                else sheet=SchemeSheet(SchemeAction.Run,plan)
            }
            else->sheet=SchemeSheet(button.action,current)
        }
    }
    SchemeSheetDialog(sheet,{sheet=null},enabled,log,names,::exportFile){if(enabled)run(it)}
    key(current.id){
        MiuixPanelStyle {
            Column(Modifier.fillMaxSize().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                SettingsCard {
                    Row(Modifier.fillMaxWidth().padding(end=4.dp),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f)){picker()}
                        var menu by remember {mutableStateOf(false)}
                        Box {
                            WorkbenchIcon("more","方案管理",true){menu=true}
                            WorkbenchMenu(menu,{menu=false},buildList {
                                add(WorkbenchChoice("全部命令"){sheet=SchemeSheet(SchemeAction.Details,current)})
                                add(WorkbenchChoice("执行结果"){sheet=SchemeSheet(SchemeAction.Log,current)})
                                if(names.isNotEmpty())add(WorkbenchChoice("上次成功产物"){sheet=SchemeSheet(SchemeAction.Outputs,current)})
                                add(WorkbenchChoice("AI 设计面板",enabled){design(current)})
                                add(WorkbenchChoice(if(builtIn)"复制并编辑" else "编辑方案",enabled){editScheme()})
                                add(WorkbenchChoice("导出 Scheme 文件"){exportScheme()})
                                if(!builtIn)add(WorkbenchChoice("删除方案",enabled){removing=true})
                            },alignEnd=true)
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(bottom=LocalDockInset.current+16.dp),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    if(error.isNotEmpty())SettingsInfo("提示",error)
                    if(running && !locked && current.engine==SchemeEngine.Termux)
                        SettingsCard {SettingsAction("结束等待","Termux 中的任务可能继续运行"){forget=true}}
                    SchemePanel(current,options,{options=it},enabled,running=running,log=log,files=names,export=::exportFile,action=::activate)
                }
            }
        }
    }
}
