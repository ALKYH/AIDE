package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

val toolGroups=linkedMapOf("文件读取" to setOf("list_files","read_file","read_lines","search_source"),"文件修改" to setOf("write_file","replace_at"),
    pythonGroup to setOf(pythonTool),"Git 检查" to setOf("git_status","git_diff"),"产物检查" to setOf("list_artifacts"),
    "沙箱观察" to setOf("sandbox_inspect","sandbox_frame"),"沙箱交互" to setOf("sandbox_tap","sandbox_type","sandbox_swipe","sandbox_back"),
    "沙箱会话" to setOf("sandbox_open","sandbox_close","sandbox_build"),
    "构建" to setOf("build_apk","gradle_build","inspect_release","run_project_tests","read_test_results"),"安装" to setOf("install_apk"))
data class StudioSkill(val command:String,val name:String,val prompt:String,val icon:String,val tools:Set<String>,val instruction:String)
private val scaffoldTools=setOf("list_files","read_file","write_file","build_apk")
val studioSkills=listOf(
    StudioSkill("/sandbox-inspect","观察调试应用","查看沙箱","search",setOf("sandbox_inspect"),"读取当前沙箱的可见控件和位置。"),
    StudioSkill("/sandbox-frame","检查调试画面","沙箱截图","files",setOf("sandbox_frame"),"获取当前沙箱画面。"),
    StudioSkill("/test","项目测试","运行项目测试并读取结果","check",setOf("run_project_tests"),"使用仓库 Gradle Wrapper 运行单元测试，报告实际结果。"),
    StudioSkill("/test-results","上次测试结果","读取上次测试结果","book",setOf("read_test_results"),"读取当前项目已经保存的测试报告。"),
    StudioSkill("/kotlin-run","Kotlin 应用",kotlinRunPrompt,"code",setOf("create_run_kotlin"),"复用已有 Kotlin 入口或创建计数器，构建 Release 并按设备设置安装。"),
    StudioSkill("/counter","原生计数器","创建原生计数器并构建 APK","model",scaffoldTools,"先检查现有文件，再创建原生 Java 计数器并构建。"),
    StudioSkill("/todo","待办清单","创建待办清单并构建 APK","check",scaffoldTools,"检查项目中的网页，生成可添加和勾选事项的清单，再构建 APK。"),
    StudioSkill("/release-check","发布检查","查看发布配置","release",setOf("inspect_release"),"读取发布配置与最近的构建结果，用中文报告版本和构建状态。"))

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ColumnScope.ChatPage(transcript:String,input:String,edit:(String)->Unit,send:()->Unit,busy:Boolean,building:Boolean,
    model:String,models:List<String>,chooseModel:(String)->Unit,modelForm:@Composable ()->Unit,
    showTools:Boolean,installer:(()->Unit)?,contextPath:String="",clearContext:()->Unit={},
    mode:AgentMode,chooseMode:(AgentMode)->Unit,goal:String,continueGoal:()->Unit,finishGoal:()->Unit,stop:(()->Unit)?) {
    var sheet by rememberSaveable {mutableStateOf("技能")}
    var sheetOpen by rememberSaveable {mutableStateOf(false)}
    val skill=studioSkills.firstOrNull {it.command==input.trim()}
    if(mode==AgentMode.GOAL && goal.isNotEmpty()){
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text(goal,Modifier.weight(1f),maxLines=2,style=MaterialTheme.typography.bodyMedium)
            WorkbenchButton(continueGoal,enabled=!busy){Text("继续")}
            WorkbenchButton(finishGoal,enabled=!busy){Text("完成")}
        }
    }
    if(transcript.isBlank()) Column(Modifier.fillMaxWidth().weight(1f),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
        Surface(shape=RoundedCornerShape(19.dp),color=MaterialTheme.colorScheme.primaryContainer){Box(Modifier.size(54.dp),contentAlignment=Alignment.Center){Glyph("chat",28,tint=MaterialTheme.colorScheme.onPrimaryContainer)}}
        Spacer(Modifier.height(18.dp));Text("今天想做什么？",style=MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(16.dp));WorkbenchButton({edit(kotlinRunPrompt)},emphasis=WorkbenchEmphasis.Secondary){Glyph("code",16);Spacer(Modifier.width(8.dp));Text(kotlinRunPrompt)}
    } else Conversation(transcript,showTools,modifier=Modifier.weight(1f).fillMaxWidth())
    if(installer!=null)WorkbenchButton(installer){Glyph("release",16);Text("  再次安装")}
    if(building || busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    AidePanel(Modifier.fillMaxWidth()){
        Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=6.dp)){
            if(contextPath.isNotEmpty())InputChip(true,clearContext,{Text(contextPath.substringAfterLast('/'),maxLines=1)},
                leadingIcon={Glyph("file",14)},trailingIcon={Text("×")},modifier=Modifier.semantics {contentDescription="移除文件上下文 "+contextPath})
            if(skill!=null)InputChip(true,{edit("")},{Text(skill.name+"  ×")},leadingIcon={Glyph("skill",14)})
            BasicTextField(input,edit,Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=10.dp).semantics {contentDescription="消息"},
                maxLines=5,textStyle=MaterialTheme.typography.bodyLarge.copy(color=MaterialTheme.colorScheme.onSurface),
                cursorBrush=SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox={inner->Box{if(input.isEmpty())Text("发送消息",color=MaterialTheme.colorScheme.onSurfaceVariant);inner()}})
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){
                    var modelMenu by remember {mutableStateOf(false)}
                    WorkbenchButton({modelMenu=true},enabled=!busy){
                        Text(model,Modifier.weight(1f,fill=false),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Glyph("down",14)
                    }
                    WorkbenchMenu(modelMenu,{modelMenu=false},models.map {name->
                        WorkbenchChoice(name,selected=name==model){chooseModel(name)}
                    }+WorkbenchChoice("管理模型"){sheet="模型服务";sheetOpen=true})
                }
                Box{
                    var modeMenu by remember {mutableStateOf(false)}
                    WorkbenchButton({modeMenu=true},enabled=!busy){Text(mode.title);Glyph("down",14)}
                    WorkbenchMenu(modeMenu,{modeMenu=false},AgentMode.entries.map {option->
                        WorkbenchChoice(option.title,selected=option==mode){chooseMode(option)}
                    })
                }
                WorkbenchIcon("skill","技能",!busy){sheet="技能";sheetOpen=true}
                if(stop!=null)WorkbenchButton(stop){Text("停止")}
                else WorkbenchIcon("send","发送",input.isNotBlank() && !busy,prominent=true,click=send)
            }
        }
    }
    top.yukonga.miuix.kmp.window.WindowBottomSheet(show=sheetOpen,title=sheet,
        onDismissRequest={sheetOpen=false},insideMargin=androidx.compose.ui.unit.DpSize(WorkbenchGutter,WorkbenchGap)){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(bottom=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            if(sheet=="模型服务")MiuixPanelStyle {modelForm()}
            else studioSkills.forEach {item->MenuRow(item.icon,item.name,item.command){edit(item.command);sheetOpen=false}}
        }
    }
}
