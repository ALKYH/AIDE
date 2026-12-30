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
                modifier=Modifier.semantics {stateDescription=if(expanded)uiString(R.string.extra_schemepanel_expanded) else uiString(R.string.extra_schemepanel_collapsed)},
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
    if(plan.steps.isEmpty())SettingsInfo(uiString(R.string.extra_schemepanel_empty),uiString(R.string.extra_schemepanel_required),"info")
    plan.steps.forEachIndexed {i,step->SettingsInfo("${i+1}. "+step.title,step.command())}
    if(plan.outputs.isNotEmpty())SettingsInfo(uiString(R.string.extra_schemepanel_outputs),plan.outputs.joinToString("\n"),"files")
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
                            val detail=if(plan.steps.isEmpty())uiString(R.string.extra_schemepanel_required) else buildString {
                                append(uiString(R.string.extra_schemepanel_steps, plan.steps.size))
                                if(plan.outputs.isNotEmpty())append(uiString(R.string.extra_schemepanel_count, plan.outputs.size))
                            }
                            SettingsInfo(uiString(R.string.extra_schemepanel_preview),detail,"tools")
                        }
                        SchemeData.Steps->SchemeCommandList(plan)
                        SchemeData.Log->SettingsInfo(uiString(R.string.extra_schemepanel_result),uiString(R.string.extra_schemepanel_chat),"term")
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
            SchemeAction.Outputs->uiString(R.string.extra_schemepanel_outputs)
            SchemeAction.Run->uiString(R.string.extra_schemepanel_review)
            else->uiString(R.string.extra_schemepanel_details)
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
        },confirmButton={WorkbenchButton(close){Text(uiString(R.string.extra_schemepanel_close))}})
    }
}

@Composable private fun SchemeExpectedFiles(plan:ToolchainScheme){
    SettingsInfo(uiString(R.string.extra_schemepanel_outputs),plan.outputs.joinToString("\n").ifBlank {uiString(R.string.extra_schemepanel_none)},"files")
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
            if(plan.steps.isEmpty())append(uiString(R.string.extra_schemepanel_select))
            if(plan.outputs.isNotEmpty())append(uiString(R.string.extra_schemepanel_expected)+plan.outputs.joinToString("\n"))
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
                        files==prefs.getString("scheme.files.$id",null) && index in names.indices){uiString(R.string.extra_schemepanel_changed)}
                    require(uri.scheme=="content"){uiString(R.string.extra_schemepanel_document)}
                    ws.schemeResults(source).resolve(index.toString()).inputStream().use {input->
                        requireNotNull(ws.context.contentResolver.openOutputStream(uri,"wt")).use {out->input.copyTo(out)}
                    }
                }
                message=uiString(R.string.extra_schemepanel_exported)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.localizedMessage ?: uiString(R.string.extra_schemepanel_failure)}
            finally{index=-1}
        }
    }
    names.forEachIndexed {i,name->
        if(running || index>=0){
            SettingsInfo(name,if(running)uiString(R.string.extra_schemepanel_wait) else uiString(R.string.extra_schemepanel_exporting),"file")
        }else SettingsLink("file",name,uiString(R.string.extra_schemepanel_export)){
            if(prefs.getString("scheme.active",null)==id || index>=0)return@SettingsLink
            source=artifact
            index=i
            message=""
            try{export.launch(name.substringAfterLast('/'))}
            catch(e:Exception){index=-1;message=uiString(R.string.extra_schemepanel_picker)}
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
    WorkspaceDialog(close,uiString(R.string.extra_schemepanel_title),text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            SettingsInfo(scheme.name,scheme.engine.title+" · "+scheme.id,"tools")
            if(running && scheme.engine==SchemeEngine.Termux){
                SettingsAction(uiString(R.string.extra_schemepanel_stop),uiString(R.string.extra_schemepanel_receipt)){release=job}
            }
            if(shortcuts.isNotEmpty()){
                val labels=listOf(uiString(R.string.extra_schemepanel_defaults))+shortcuts.mapIndexed {i,b->(i+1).toString()+" · "+b.title}
                SettingsChoice(uiString(R.string.extra_schemepanel_scope),labels,labels[shortcut]){shortcut=labels.indexOf(it)}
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
            Text(if(scheme.engine==SchemeEngine.Termux)uiString(R.string.extra_schemepanel_termux)
                else uiString(R.string.extra_schemepanel_python),style=workspaceMeta())
            SchemeReview(plan)
            if(error.isNotEmpty())SettingsInfo(uiString(R.string.extra_schemepanel_unavailable),error,"warning")
            if(log.isNotBlank()){
                Text(if(running)uiString(R.string.extra_schemepanel_busy) else uiString(R.string.extra_schemepanel_last),style=workspaceBody())
                SelectionContainer {Text(log,style=workspaceMeta().copy(fontFamily=FontFamily.Monospace))}
            }
            if(scheme.engine==SchemeEngine.Termux)ChatSchemeResults(ws,scheme.id,running)
        }
    },confirmButton={
        WorkbenchButton({
            val current=runCatching {schemeCatalog(prefs.getString("scheme.catalog","[]").orEmpty()).find {it.id==scheme.id}}.getOrNull()
            if(current!=scheme)error=uiString(R.string.extra_schemepanel_stale)
            else if(enabled && !prefs.contains("scheme.job") && plan.steps.isNotEmpty()){
                if(controls.isNotEmpty() && button?.steps==null)
                    prefs.edit().putString(scheme.optionsKey,values.toString()).apply()
                run(plan)
            }
        },enabled=enabled && !running && plan.steps.isNotEmpty()){Text(uiString(R.string.extra_schemepanel_run))}
    },dismissButton={WorkbenchButton(close){Text(uiString(R.string.extra_schemepanel_close))}})
    DialogRequest(release){pending->
        WorkspaceDialog({release=null},uiString(R.string.extra_schemepanel_ask),text={
            Text(uiString(R.string.extra_schemepanel_late))
        },confirmButton={WorkbenchButton({
            release=null
            if(running && pending==job)scope.launch(Dispatchers.IO){ws.endSchemeJob(pending,uiString(R.string.extra_schemepanel_stopped))}
        }){Text(uiString(R.string.extra_schemepanel_confirm))}},dismissButton={WorkbenchButton({release=null}){Text(uiString(R.string.extra_schemepanel_cancel))}})
    }
}

@Composable internal fun ChatSchemeImport(raw:String,prefs:SharedPreferences,close:()->Unit,
    saved:(ToolchainScheme)->Unit){
    val parsed=remember(raw,prefs){
        runCatching {preparePublication(prefs.getString("scheme.catalog","[]").orEmpty(),ToolchainScheme.parse(raw))}
    }
    val proposal=parsed.getOrNull()
    var error by remember(raw){mutableStateOf(parsed.exceptionOrNull()?.localizedMessage.orEmpty())}
    WorkspaceDialog(close,uiString(R.string.extra_schemepanel_import_scheme),text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            if(proposal!=null){
                val scheme=proposal.scheme
                SettingsInfo(scheme.name,scheme.engine.title+" · "+scheme.id,"tools")
                Text(uiString(R.string.extra_schemepanel_select_note),style=workspaceMeta())
                SchemeReview(scheme)
            }
            if(error.isNotEmpty())SettingsInfo(uiString(R.string.extra_schemepanel_import_fail),error,"warning")
        }
    },confirmButton={
        if(proposal!=null)WorkbenchButton({
            try{proposal.save(prefs);saved(proposal.scheme)}
            catch(e:Exception){error=e.localizedMessage ?: uiString(R.string.extra_schemepanel_save_fail)}
        }){Text(uiString(R.string.extra_schemepanel_save))}
    },dismissButton={WorkbenchButton(close){Text(uiString(R.string.extra_schemepanel_close))}})
}
