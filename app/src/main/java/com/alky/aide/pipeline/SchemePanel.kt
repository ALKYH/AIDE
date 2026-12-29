package com.alky.aide

import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable private fun SchemeGroup(card:SchemeCard,content:@Composable ColumnScope.()->Unit){
    when(card.style){
        "fold"->SettingsCard {
            var expanded by rememberSaveable(card.title){mutableStateOf(false)}
            BasicComponent(title=card.title,onClick={expanded=!expanded},role=Role.Button,
                modifier=Modifier.semantics {stateDescription=if(expanded)"已展开" else "已折叠"},
                endActions={Glyph(if(expanded)"up" else "down",18,tint=MiuixTheme.colorScheme.onSurfaceVariantSummary)})
            PanelExpansion(expanded){Column(Modifier.fillMaxWidth(),content=content)}
        }
        "accent"->{
            val theme=MiuixTheme.colorScheme
            val surface=theme.primary.copy(alpha=.085f).compositeOver(theme.surface)
            Card(Modifier.fillMaxWidth(),colors=CardDefaults.defaultColors(color=surface)){
                Text(card.title,Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=16.dp,bottom=6.dp)
                    .semantics {heading()},color=theme.primary,style=MiuixTheme.textStyles.subtitle)
                content()
            }
        }
        "card"->SettingsCard(card.title,content)
        else->SettingsSection(card.title,content)
    }
}

@Composable private fun SchemeCommandList(plan:ToolchainScheme){
    if(plan.steps.isEmpty())SettingsInfo("未选择步骤","请启用至少一个步骤","info")
    plan.steps.forEachIndexed {i,step->SettingsInfo("${i+1}. "+step.title,step.command())}
    if(plan.outputs.isNotEmpty())SettingsInfo("预期产物",plan.outputs.joinToString("\n"),"files")
}

@Composable private fun SchemeControls(item:SchemeActions,canUse:(SchemeButton)->Boolean,click:(SchemeButton)->Unit){
    @Composable fun button(entry:SchemeButton,modifier:Modifier){
        val emphasis=when(entry.style){
            "primary"->WorkbenchEmphasis.Primary
            "quiet"->WorkbenchEmphasis.Quiet
            else->WorkbenchEmphasis.Secondary
        }
        WorkbenchButton({click(entry)},modifier,enabled=canUse(entry),emphasis=emphasis){
            val ink=androidx.compose.material3.LocalContentColor.current
            entry.icon?.let {Glyph(it,18,tint=ink);Spacer(Modifier.width(6.dp))}
            Text(entry.title,color=ink,style=MiuixTheme.textStyles.button)
        }
    }
    SettingsForm {
        BoxWithConstraints(Modifier.fillMaxWidth()){
            val fontScale=LocalDensity.current.fontScale
            val width=maxWidth.value/item.buttons.size
            val fits=item.buttons.all {it.title.length*16*fontScale+44+(if(it.icon==null)0 else 24)<=width}
            if(item.layout=="row" && fits){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    item.buttons.forEach {button(it,Modifier.weight(1f))}
                }
            }else Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                item.buttons.forEach {button(it,Modifier.fillMaxWidth())}
            }
        }
    }
}

@Composable private fun SchemeChoiceRow(choice:SchemeChoice,scheme:ToolchainScheme,value:Int,select:(Int)->Unit){
    val names=choice.refs.map {scheme.steps[it-1].title}
    val selected=choice.refs.indexOf(value)
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val room=(maxWidth.value-32)/names.size
        val fontScale=LocalDensity.current.fontScale
        if(choice.style=="tabs" && names.all {it.length*16*fontScale+20<=room}){
            SettingsForm {
                Text(choice.title,style=MiuixTheme.textStyles.main,color=MiuixTheme.colorScheme.onSurface)
                TabRowWithContour(names,selected,onTabSelected={select(choice.refs[it])},
                    modifier=Modifier.fillMaxWidth(),height=42.dp)
            }
        }else SettingsChoice(choice.title,names,names[selected]){select(choice.refs[names.indexOf(it)])}
    }
}

private data class SchemeInspection(val action:SchemeAction,val plan:ToolchainScheme)

/** The chat approval can inspect alternative command sets but cannot run or persist them. */
@Composable internal fun SchemePanelPreview(scheme:ToolchainScheme){
    val ui=scheme.ui
    if(ui==null){
        SchemeCommandList(scheme)
        return
    }
    var options by remember(scheme){mutableStateOf("{}")}
    var inspection by remember(scheme){mutableStateOf<SchemeInspection?>(null)}
    val values=remember(options){schemeValues(options)}
    val plan=remember(scheme,options){scheme.resolveRun(values)}
    fun select(control:SchemeControl,index:Int){
        options=JSONObject(options).put(control.key,index).toString()
    }
    val gap=when(ui.spacing){"compact"->4.dp;"airy"->16.dp;else->WorkbenchGap}
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(gap)){
        ui.cards.forEach {card->
            SchemeGroup(card){
                card.items.forEach {item->
                    when(item){
                        SchemeData.Status->{
                            val detail=if(plan.steps.isEmpty())"请启用至少一个步骤" else buildString {
                                append("已选 ${plan.steps.size} 个步骤")
                                if(plan.outputs.isNotEmpty())append(" · ${plan.outputs.size} 个产物")
                            }
                            SettingsInfo("方案预览",detail,"tools")
                        }
                        SchemeData.Steps->SchemeCommandList(plan)
                        SchemeData.Log->SettingsInfo("执行结果","运行后可在对话中查看输出","term")
                        SchemeData.Outputs->SchemeExpectedFiles(plan)
                        is SchemeNote->SettingsInfo(item.title,item.summary,item.icon)
                        is SchemeToggle->SettingsSwitch(item.title,item.selected(values)!=0,true){
                            select(item,if(it)item.step else 0)
                        }
                        is SchemeChoice->SchemeChoiceRow(item,scheme,item.selected(values)){select(item,it)}
                        is SchemeActions->SchemeControls(item,{button->
                            when(button.action){
                                SchemeAction.Run->button.steps!=null || plan.steps.isNotEmpty()
                                SchemeAction.Reset->ui.controls.isNotEmpty()
                                SchemeAction.Edit,SchemeAction.Export,SchemeAction.Log->false
                                else->true
                            }
                        }){button->
                            when(button.action){
                                SchemeAction.Reset->options="{}"
                                SchemeAction.Run->inspection=SchemeInspection(button.action,scheme.resolveRun(values,button))
                                else->inspection=SchemeInspection(button.action,scheme)
                            }
                        }
                    }
                }
            }
        }
    }
    DialogRequest(inspection){request->
        val title=when(request.action){
            SchemeAction.Outputs->"预期产物"
            SchemeAction.Run->"运行预览"
            else->"方案详情"
        }
        val close={inspection=null}
        WorkspaceDialog(close,title,text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
                if(request.action==SchemeAction.Outputs)SchemeExpectedFiles(request.plan)
                else {
                    SettingsInfo(scheme.name,scheme.engine.title+" · "+scheme.id,"tools")
                    SelectionContainer {Column {SchemeCommandList(request.plan)}}
                }
            }
        },confirmButton={WorkbenchButton(close){Text("关闭")}})
    }
}

@Composable private fun SchemeExpectedFiles(plan:ToolchainScheme){
    SettingsInfo("预期产物",plan.outputs.joinToString("\n").ifBlank {"此方案未声明输出文件"},"files")
}

/** Render the resolved arguments directly, independent of any model-supplied card titles. */
@Composable private fun SchemeReview(plan:ToolchainScheme){
    val details=remember(plan){
        buildString {
            plan.steps.forEachIndexed {index,step->
                if(index>0)append("\n\n")
                appendLine((index+1).toString()+" · "+step.title)
                append(step.command())
            }
            if(plan.steps.isEmpty())append("请选择至少一个步骤")
            if(plan.outputs.isNotEmpty())append("\n\n预期产物\n"+plan.outputs.joinToString("\n"))
        }
    }
    SelectionContainer {
        Text(details,style=workspaceBody().copy(fontFamily=FontFamily.Monospace),
            color=MiuixTheme.colorScheme.onSurface)
    }
}

/** Only a human-initiated document picker can export a completed job from private storage. */
@Composable private fun ChatSchemeResults(ws:Workspace,id:String,running:Boolean){
    val prefs=ws.preferences
    val artifact by pref(prefs,"scheme.artifact.$id","")
    val files by pref(prefs,"scheme.files.$id","[]")
    val names=remember(artifact,files){
        if(artifact.isBlank())emptyList() else runCatching {
            val array=JSONArray(files)
            List(array.length()){array.getString(it)}
        }.getOrDefault(emptyList())
    }
    if(names.isEmpty())return
    val scope=rememberCoroutineScope()
    var source by rememberSaveable(ws.projectId,id){mutableStateOf("")}
    var index by rememberSaveable(ws.projectId,id){mutableIntStateOf(-1)}
    var message by remember(artifact){mutableStateOf("")}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri==null)index=-1
        else scope.launch {
            try{
                withContext(Dispatchers.IO){
                    check(source.isNotBlank() && source==prefs.getString("scheme.artifact.$id",null) &&
                        files==prefs.getString("scheme.files.$id",null) && index in names.indices){"产物已更新，请重新选择"}
                    require(uri.scheme=="content"){"请选择可写入的文档"}
                    ws.schemeResults(source).resolve(index.toString()).inputStream().use {input->
                        requireNotNull(ws.context.contentResolver.openOutputStream(uri,"wt")).use {out->input.copyTo(out)}
                    }
                }
                message="已导出"
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.localizedMessage ?: "导出失败"}
            finally{index=-1}
        }
    }
    names.forEachIndexed {i,name->
        if(running || index>=0){
            SettingsInfo(name,if(running)"上次成功产物 · 任务结束后可导出" else "上次成功产物 · 正在导出","file")
        }else SettingsLink("file",name,"上次成功产物 · 导出文件"){
            if(prefs.getString("scheme.active",null)==id || index>=0)return@SettingsLink
            source=artifact
            index=i
            message=""
            try{export.launch(name.substringAfterLast('/'))}
            catch(e:Exception){index=-1;message="无法打开文件选择器"}
        }
    }
    if(message.isNotBlank())Text(message,style=workspaceMeta())
}

@Composable internal fun ChatSchemeDialog(scheme:ToolchainScheme,ws:Workspace,enabled:Boolean,
    close:()->Unit,run:(ToolchainScheme)->Unit){
    val prefs=ws.preferences
    val log by pref(prefs,"scheme.log."+scheme.id,"")
    val active by pref(prefs,"scheme.active","")
    val job by pref(prefs,"scheme.job","")
    val running=active==scheme.id && job.isNotBlank()
    var release by remember(scheme,job){mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    var options by remember(scheme,prefs){mutableStateOf(prefs.getString(scheme.optionsKey,null).orEmpty())}
    var shortcut by remember(scheme){mutableIntStateOf(0)}
    val shortcuts=remember(scheme){
        scheme.ui?.cards.orEmpty().flatMap {it.items}.filterIsInstance<SchemeActions>()
            .flatMap {it.buttons}.filter {it.action==SchemeAction.Run && (it.steps!=null || it.outputs!=null)}
    }
    val values=remember(options){schemeValues(options)}
    val button=shortcuts.getOrNull(shortcut-1)
    val plan=remember(scheme,values,button){scheme.resolveRun(values,button)}
    val controls=scheme.ui?.controls.orEmpty()
    var error by remember(scheme){mutableStateOf("")}
    fun select(item:SchemeControl,index:Int){
        options=schemeValues(options).put(item.key,index).toString()
    }
    WorkspaceDialog(close,"工具链方案",text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            SettingsInfo(scheme.name,scheme.engine.title+" · "+scheme.id,"tools")
            if(running && scheme.engine==SchemeEngine.Termux){
                SettingsAction("结束等待","未收到 Termux 回执时可用"){release=job}
            }
            if(shortcuts.isNotEmpty()){
                val labels=listOf("默认步骤")+shortcuts.mapIndexed {i,b->(i+1).toString()+" · "+b.title}
                SettingsChoice("运行范围",labels,labels[shortcut]){shortcut=labels.indexOf(it)}
            }
            if(button?.steps==null && controls.isNotEmpty()){
                controls.forEach {item->
                    when(item){
                        is SchemeToggle->SettingsSwitch(item.title,item.selected(values)!=0){
                            select(item,if(it)item.step else 0)
                        }
                        is SchemeChoice->SchemeChoiceRow(item,scheme,item.selected(values)){select(item,it)}
                    }
                }
            }
            Text(if(scheme.engine==SchemeEngine.Termux)"将项目副本交给 Termux，使用其权限执行以下命令。"
                else "将在项目的 Python 沙箱中执行以下脚本。",style=workspaceMeta())
            SchemeReview(plan)
            if(error.isNotEmpty())SettingsInfo("无法运行",error,"warning")
            if(log.isNotBlank()){
                Text(if(running)"运行中" else "上次执行结果",style=workspaceBody())
                SelectionContainer {Text(log,style=workspaceMeta().copy(fontFamily=FontFamily.Monospace))}
            }
            if(scheme.engine==SchemeEngine.Termux)ChatSchemeResults(ws,scheme.id,running)
        }
    },confirmButton={
        WorkbenchButton({
            val current=runCatching {schemeCatalog(prefs.getString("scheme.catalog","[]").orEmpty()).find {it.id==scheme.id}}.getOrNull()
            if(current!=scheme)error="方案已变化，请关闭后重新查看"
            else if(enabled && !prefs.contains("scheme.job") && plan.steps.isNotEmpty()){
                if(controls.isNotEmpty() && button?.steps==null)
                    prefs.edit().putString(scheme.optionsKey,values.toString()).apply()
                run(plan)
            }
        },enabled=enabled && !running && plan.steps.isNotEmpty()){Text("运行")}
    },dismissButton={WorkbenchButton(close){Text("关闭")}})
    DialogRequest(release){pending->
        WorkspaceDialog({release=null},"结束等待？",text={
            Text("Termux 中已启动的进程可能继续运行。本次任务的迟到回执将被忽略。")
        },confirmButton={WorkbenchButton({
            release=null
            if(running && pending==job)scope.launch(Dispatchers.IO){ws.endSchemeJob(pending,"已结束等待")}
        }){Text("确认结束")}},dismissButton={WorkbenchButton({release=null}){Text("取消")}})
    }
}

@Composable internal fun ChatSchemeImport(raw:String,prefs:SharedPreferences,close:()->Unit,
    saved:(ToolchainScheme)->Unit){
    val parsed=remember(raw,prefs){
        runCatching {preparePublication(prefs.getString("scheme.catalog","[]").orEmpty(),ToolchainScheme.parse(raw))}
    }
    val proposal=parsed.getOrNull()
    var error by remember(raw){mutableStateOf(parsed.exceptionOrNull()?.localizedMessage.orEmpty())}
    WorkspaceDialog(close,"导入工具链方案",text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            if(proposal!=null){
                val scheme=proposal.scheme
                SettingsInfo(scheme.name,scheme.engine.title+" · "+scheme.id,"tools")
                Text("保存后会选用此方案，不会执行命令。请核对全部步骤和产物。",style=workspaceMeta())
                SchemeReview(scheme)
            }
            if(error.isNotEmpty())SettingsInfo("无法导入",error,"warning")
        }
    },confirmButton={
        if(proposal!=null)WorkbenchButton({
            try{proposal.save(prefs);saved(proposal.scheme)}
            catch(e:Exception){error=e.localizedMessage ?: "方案保存失败"}
        }){Text("保存并选用")}
    },dismissButton={WorkbenchButton(close){Text("关闭")}})
}
