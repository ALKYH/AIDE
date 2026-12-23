package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

val toolGroups=linkedMapOf("文件读取" to setOf("list_files","read_file","read_lines","search_source"),"文件修改" to setOf("write_file","replace_at"),
    "文档与媒体" to WorkspaceAssets.tools,
    pythonGroup to setOf(pythonTool),"Git 检查" to setOf("git_status","git_diff"),"产物检查" to setOf("list_artifacts",inspectApkTool),
    "沙箱观察" to setOf("sandbox_inspect","sandbox_frame"),"沙箱交互" to setOf("sandbox_tap","sandbox_type","sandbox_swipe","sandbox_back"),
    "沙箱会话" to setOf("sandbox_open","sandbox_close","sandbox_build"),
    "构建" to setOf("build_apk","gradle_build","inspect_release","run_project_tests","read_test_results"),"安装" to setOf("install_apk"),"手机操作" to setOf(phoneTool))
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
    var sheetOpen by rememberSaveable {mutableStateOf(false)}
    val c=LocalChatControls.current
    val skill=studioSkills.firstOrNull {it.command==input.trim()}
    var actionsOpen by rememberSaveable {mutableStateOf(false)}
    if(c!=null)ChatProgress(c,main=true)
    if(mode==AgentMode.GOAL && goal.isNotEmpty()){
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text(goal,Modifier.weight(1f),maxLines=2,style=MaterialTheme.typography.bodyMedium)
            WorkbenchButton(continueGoal,enabled=!busy){Text("继续")}
            WorkbenchButton(finishGoal,enabled=!busy){Text("完成")}
        }
    }
    val asking=c?.question!=null && c.openQuestion!=null
    val inputEvents=rememberChatInputEvents()
    var folded by rememberSaveable(LocalTimeline.current?.data?.thread,asking,transcript.isBlank()){mutableStateOf(false)}
    val signal=when{
        c!=null && c.signal!=ChatSignal.Idle->c.signal
        busy || building -> ChatSignal.Running
        else -> ChatSignal.Idle
    }
    ChatStack(transcript.isNotBlank() && !asking,history={area,inset,scene->
        if(transcript.isBlank())Column(area.padding(bottom=inset).verticalScroll(rememberScrollState()),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
            val colors=MaterialTheme.colorScheme
            Spacer(Modifier.height(WorkbenchGap))
            Box(Modifier.size(52.dp).background(colors.primaryContainer,RoundedCornerShape(20.dp)),
                contentAlignment=Alignment.Center){Glyph("skill",26,tint=colors.onPrimaryContainer)}
            Spacer(Modifier.height(18.dp))
            Text("今天想做什么？",style=chatTitle())
            Spacer(Modifier.height(20.dp))
            Column(Modifier.widthIn(max=360.dp).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                fun pick(prompt:String){edit(prompt)}
                WorkbenchButton({pick(kotlinRunPrompt)},Modifier.fillMaxWidth(),emphasis=WorkbenchEmphasis.Secondary){
                    Glyph("code",18);Spacer(Modifier.width(WorkbenchGap));Text(kotlinRunPrompt,style=chatBody(),maxLines=2)
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    WorkbenchButton({pick("查看发布配置")},Modifier.weight(1f),emphasis=WorkbenchEmphasis.Secondary){
                        Glyph("release",16);Spacer(Modifier.width(6.dp));Text("检查发布",style=chatLabel())
                    }
                    if(c?.allowsQuestions==true)WorkbenchButton({pick("/clarify ")},Modifier.weight(1f),emphasis=WorkbenchEmphasis.Secondary){
                        Glyph("chat",16);Spacer(Modifier.width(6.dp));Text("澄清需求",style=chatLabel())
                    }else WorkbenchButton({pick("/test")},Modifier.weight(1f),emphasis=WorkbenchEmphasis.Secondary){
                        Glyph("check",16);Spacer(Modifier.width(6.dp));Text("项目测试",style=chatLabel())
                    }
                }
            }
            Spacer(Modifier.height(WorkbenchGap))
        } else Conversation(transcript,showTools,modifier=area,bottomInset=inset,scene=scene,inputEvents=inputEvents,onFold={folded=it})
    }) {layer,origin->
        if(c?.question!=null && c.openQuestion!=null){
            key(c.question){QuestionDock(c.question,c.openQuestion,stop)}
        }else{
            if(installer!=null)WorkbenchButton(installer){Glyph("release",16);Text("  再次安装")}
            PromptDock { ComposerSurface(signal,layer,origin,folded=folded){
                val draft=rememberSpeechDraft(input,{folded=false;if(it!=input)inputEvents.tryEmit(Unit);edit(it)})
                FoldingComposer(folded,input,{folded=false},extras={
                    if(contextPath.isNotEmpty())ChatChip("file",contextPath.substringAfterLast('/'),"移除文件上下文 "+contextPath,clearContext)
                    if(c!=null)ChatAttachments(c)
                    if(!busy && c!=null)ChatActionSuggestions(c,input,edit,168.dp)
                    if(skill!=null)ChatChip(skill.icon,skill.name,"移除"+skill.name){edit("")}
                    if(c?.reviewable==true && input.substringBefore('\n').substringBefore(' ')=="/review")
                        Text("可另起一行填写审查重点",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                },field={modifier->
                    ChatDraftField(draft,"消息",if(c?.steer!=null)"补充本轮要求" else if(busy)"准备下一条消息" else "发送消息",
                        5,modifier.onFocusChanged {if(it.isFocused)inputEvents.tryEmit(Unit)},folded)
                },tools={
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(2.dp)){
                        ExecutionAccessPicker()
                        if(c!=null)ActionIcon("plus","添加上下文与操作",!busy){actionsOpen=true}
                        androidx.compose.animation.AnimatedVisibility(!busy || input.isBlank()){
                            Box{
                                var modelMenu by remember {mutableStateOf(false)}
                                ActionIcon("model","模型，当前"+model,!busy){modelMenu=true}
                                WorkbenchMenu(modelMenu,{modelMenu=false},models.map {name->
                                    WorkbenchChoice(name,selected=name==model){chooseModel(name)}
                                }+ WorkbenchChoice("管理模型"){sheetOpen=true})
                            }
                        }
                        if(c!=null)androidx.compose.animation.AnimatedVisibility(!busy || input.isBlank()){EffortPicker(c,!busy,compact=true)}
                        Box{
                            var modeMenu by remember {mutableStateOf(false)}
                            val icon=when(mode){AgentMode.EXECUTE->"play";AgentMode.PLAN->"book";AgentMode.GOAL->"skill"}
                            ActionIcon(icon,"对话模式，当前"+mode.title,!busy){modeMenu=true}
                            WorkbenchMenu(modeMenu,{modeMenu=false},AgentMode.entries.map {option->
                                WorkbenchChoice(option.title,selected=option==mode){chooseMode(option)}
                            })
                        }
                    }
                    SpeechButton(draft,LocalTimeline.current?.data?.thread)
                    Spacer(Modifier.width(5.dp))
                },submit={
                    ChatSubmitActions(input,busy,c?.steer,stop,"发送",send)
                })
            }}
        }
    }
    if(c!=null)ChatActionSheet(actionsOpen,c,input,edit){actionsOpen=false}
    ModelSheet(sheetOpen,{sheetOpen=false},modelForm)
}

@Composable internal fun ModelSheet(open:Boolean,close:()->Unit,modelForm:@Composable ()->Unit){
    top.yukonga.miuix.kmp.window.WindowBottomSheet(show=open,title="模型服务",
        onDismissRequest=close,insideMargin=androidx.compose.ui.unit.DpSize(WorkbenchGutter,WorkbenchGap)){
        Column(Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            MiuixPanelStyle {modelForm()}
        }
    }
}
