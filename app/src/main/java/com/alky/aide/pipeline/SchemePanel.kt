package com.alky.aide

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
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

private fun ToolchainScheme.standardPanel(log:String,files:List<String>):SchemeUi {
    val description=if(engine==SchemeEngine.Termux)
        "在项目副本中运行，需要 "+(listOf("unzip")+steps.map {it.args.first()}).distinct().joinToString("、")
        else "使用当前项目的沙箱文件和环境"
    return SchemeUi(buildList {
        add(SchemeCard("执行步骤",listOf(SchemeNote(engine.title,description,"tools"),SchemeData.Steps,
            SchemeActions(listOf(SchemeButton("运行方案",SchemeAction.Run,"primary","play"))))))
        if(log.isNotBlank())add(SchemeCard("执行结果",listOf(SchemeData.Log)))
        if(files.isNotEmpty())add(SchemeCard("上次成功产物",listOf(SchemeData.Outputs)))
    })
}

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

@Composable internal fun SchemeCommandList(plan:ToolchainScheme){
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

@Composable private fun SchemeChoiceRow(choice:SchemeChoice,scheme:ToolchainScheme,value:Int,enabled:Boolean,select:(Int)->Unit){
    val names=choice.refs.map {scheme.steps[it-1].title}
    val selected=choice.refs.indexOf(value)
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val room=(maxWidth.value-32)/names.size
        val fontScale=LocalDensity.current.fontScale
        if(choice.style=="tabs" && names.all {it.length*16*fontScale+20<=room}){
            SettingsForm {
                Text(choice.title,style=MiuixTheme.textStyles.main,color=MiuixTheme.colorScheme.onSurface)
                TabRowWithContour(names,selected,onTabSelected={if(enabled)select(choice.refs[it])},
                    modifier=Modifier.fillMaxWidth().then(if(enabled)Modifier else Modifier.blockExitingPanel()),height=42.dp)
            }
        }else SettingsChoice(choice.title,names,names[selected],enabled=enabled){select(choice.refs[names.indexOf(it)])}
    }
}

@Composable private fun SchemeStatus(plan:ToolchainScheme,running:Boolean,log:String){
    val (title,icon)=when {
        running->"运行中" to "play"
        log.startsWith("运行成功")->"上次运行成功" to "check"
        log.startsWith("运行失败")->"上次运行失败" to "warning"
        log.isNotBlank()->"上次运行未完成" to "warning"
        else->"准备就绪" to "tools"
    }
    val detail=if(plan.steps.isEmpty())"请启用至少一个步骤" else buildString {
        append("已选 ${plan.steps.size} 个步骤")
        if(plan.outputs.isNotEmpty())append(" · ${plan.outputs.size} 个产物")
    }
    SettingsInfo(title,detail,icon)
    if(running)LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal=16.dp))
}

@Composable internal fun SchemeFiles(expected:List<String>,files:List<String>,enabled:Boolean,export:(Int)->Unit){
    if(files.isEmpty())SettingsInfo("暂无产物",expected.joinToString("\n").ifBlank {"此方案未声明输出文件"},"files")
    files.forEachIndexed {index,name->SettingsLink("file",name,"上次成功产物 · 导出文件",enabled){export(index)}}
}

/** Preview and saved schemes use the same renderer. The preview never receives an execution callback. */
@Composable internal fun SchemePanel(scheme:ToolchainScheme,options:String,change:(String)->Unit,
    enabled:Boolean=true,preview:Boolean=false,running:Boolean=false,log:String="",files:List<String> = emptyList(),
    export:(Int)->Unit={},action:(SchemeButton)->Unit){
    val ui=remember(scheme,log.isBlank(),files.isEmpty()){scheme.ui ?: scheme.standardPanel(log,files)}
    val values=remember(options){schemeValues(options)}
    val plan=remember(scheme,options){scheme.resolveRun(values)}
    fun select(control:SchemeControl,index:Int){
        if(enabled)change(schemeValues(options).put(control.key,index).toString())
    }
    val gap=when(ui.spacing){"compact"->4.dp;"airy"->16.dp;else->WorkbenchGap}
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(gap)){
        ui.cards.forEach {card->
            SchemeGroup(card){
                card.items.forEach {item->
                    when(item){
                        SchemeData.Status->SchemeStatus(plan,running,log)
                        SchemeData.Steps->SchemeCommandList(plan)
                        SchemeData.Log->if(log.isBlank())SettingsInfo("暂无记录","运行后在此查看输出","term")
                            else SettingsLink("term",if(running)"正在运行" else "查看完整日志",
                                log.takeLast(300).lines().takeLast(3).joinToString("\n")){
                                action(SchemeButton("执行结果",SchemeAction.Log,"quiet",null))
                            }
                        SchemeData.Outputs->SchemeFiles(plan.outputs,files,enabled && !preview,export)
                        is SchemeNote->SettingsInfo(item.title,item.summary,item.icon)
                        is SchemeToggle->SettingsSwitch(item.title,item.selected(values)!=0,enabled){
                            select(item,if(it)item.step else 0)
                        }
                        is SchemeChoice->SchemeChoiceRow(item,scheme,item.selected(values),enabled){select(item,it)}
                        is SchemeActions->SchemeControls(item,{button->
                            when(button.action){
                                SchemeAction.Run->enabled && (button.steps!=null || plan.steps.isNotEmpty())
                                SchemeAction.Reset->enabled && ui.controls.isNotEmpty()
                                SchemeAction.Edit,SchemeAction.Export->enabled && !preview
                                else->true
                            }
                        }){if(it.action==SchemeAction.Reset)change("{}") else action(it)}
                    }
                }
            }
        }
    }
}

internal data class SchemeSheet(val action:SchemeAction,val plan:ToolchainScheme)
@Composable internal fun SchemeSheetDialog(sheet:SchemeSheet?,dismiss:()->Unit,enabled:Boolean=true,
    log:String="",files:List<String> = emptyList(),export:(Int)->Unit={},run:((ToolchainScheme)->Unit)?=null){
    DialogRequest(sheet){request->
        val plan=request.plan
        val execute=request.action==SchemeAction.Run && run!=null
        val title=when(request.action){
            SchemeAction.Log->"执行结果"
            SchemeAction.Outputs->"上次成功产物"
            SchemeAction.Run->if(execute)"确认运行" else "运行预览"
            else->"方案详情"
        }
        WorkspaceDialog(dismiss,title,text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
                when(request.action){
                    SchemeAction.Log->SelectionContainer {
                        Text(log.ifBlank {"暂无执行记录"},style=MiuixTheme.textStyles.body2.copy(fontFamily=FontFamily.Monospace))
                    }
                    SchemeAction.Outputs->SchemeFiles(plan.outputs,files,enabled,export)
                    else->{
                        SettingsInfo(plan.name,plan.engine.title+" · "+plan.id,"tools")
                        SelectionContainer {Column {SchemeCommandList(plan)}}
                        if(execute && plan.engine==SchemeEngine.Termux)
                            Text("命令将在项目副本中以 Termux 权限执行。",style=MiuixTheme.textStyles.footnote1)
                    }
                }
            }
        },confirmButton={
            if(execute)WorkbenchButton({dismiss();run(plan)},enabled=enabled && plan.steps.isNotEmpty()){Text("运行")}
            else WorkbenchButton(dismiss){Text("关闭")}
        },dismissButton={if(execute)WorkbenchButton(dismiss){Text("取消")}})
    }
}
