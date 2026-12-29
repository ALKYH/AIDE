package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.window.WindowBottomSheet

private enum class ContextPage(val title:String){
    Home("上下文与操作"),Tools("工具"),Files("项目文件"),Commits("审查指定提交")
}
private enum class Picker { File, Folder, Workspace }
private fun ChatControls.open(target:Picker){
    when(target){
        Picker.File->pickDevice()
        Picker.Folder->pickFolder()
        Picker.Workspace->selectWorkspace?.invoke()
    }
}
private data class Entry(val icon:String,val title:String,val detail:String,val open:()->Unit)

@Composable internal fun ChatActionSheet(show:Boolean,c:ChatControls,draft:String,edit:(String)->Unit,
    sessionActions:Boolean=false,close:()->Unit){
    val thread=LocalTimeline.current?.data?.thread
    var pending by remember(thread){mutableStateOf<Picker?>(null)}
    var page by remember(thread){mutableStateOf(ContextPage.Home)}
    val touch=LocalTouch.current
    fun go(next:ContextPage){
        touch?.play(if(next==ContextPage.Home)TouchCue.Close else TouchCue.Open)
        page=next
    }
    WindowBottomSheet(show=show,title=page.title,
        startAction=if(page==ContextPage.Home)null else ({
            ActionIcon("back","返回上下文与操作"){go(ContextPage.Home)}
        }),onDismissRequest=close,onDismissFinished={
            // Detach the sheet window before opening either picker.
            val target=pending
            pending=null
            page=ContextPage.Home
            if(target!=null)c.open(target)
        },insideMargin=DpSize(16.dp,WorkbenchGap)){
        MiuixPanelStyle {
            val height=LocalConfiguration.current.screenHeightDp.dp
            Box(Modifier.fillMaxWidth().navigationBarsPadding().heightIn(max=height*.52f)){
                ContextActions(c,page,::go,"",{command->
                    val keep=draft.isNotBlank() && !draft.trimStart().startsWith("/") &&
                        (command in setOf("/clarify","/phone-use","/device") || command.startsWith("/review") || c.skills.any {it.custom && it.command==command})
                    edit(if(keep)command+"\n"+draft else command)
                },close,sheet=true,sessionActions=sessionActions,picker={pending=it})
            }
        }
    }
}

@Composable internal fun ChatActionSuggestions(c:ChatControls,input:String,edit:(String)->Unit,maxHeight:Dp,
    sessionActions:Boolean=false){
    val show=input.startsWith("/") && input.none(Char::isWhitespace) &&
        c.skills.none {it.command==input} && input !in listOf("/compact","/goal","/review","/clarify","/device","/phone-use","/skydive")
    var last by remember {mutableStateOf("")}
    if(show)SideEffect {last=input.drop(1)}
    PanelExpansion(show){
        var page by remember {mutableStateOf(ContextPage.Home)}
        Box(Modifier.heightIn(max=maxHeight).animateContentSize(panelSpring())){
            ContextActions(c,page,{page=it},if(show)input.drop(1) else last,edit,{},sheet=false,
                sessionActions=sessionActions,consume={edit("")},picker={c.open(it)})
        }
    }
}

@Composable private fun ContextGroup(sheet:Boolean,title:String?=null,content:@Composable ColumnScope.()->Unit){
    if(!sheet){Column(content=content);return}
    val colors=MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth()){
        if(title!=null)SmallTitle(title,modifier=Modifier.semantics {heading()},
            insideMargin=PaddingValues(start=14.dp,top=6.dp,bottom=6.dp))
        Card(modifier=Modifier.fillMaxWidth(),cornerRadius=20.dp,
            colors=CardDefaults.defaultColors(color=lerp(colors.surfaceContainer,colors.onSurface,.045f)),content=content)
    }
}

@Composable private fun ContextRow(icon:String,title:String,detail:String="",command:String="",more:Boolean=false,
    click:()->Unit){
    val colors=MiuixTheme.colorScheme
    val touch=LocalTouch.current
    BasicComponent(modifier=Modifier.fillMaxWidth().heightIn(min=50.dp),role=Role.Button,
        insideMargin=PaddingValues(horizontal=14.dp,vertical=9.dp),
        onClick={if(!more)touch?.play(TouchCue.Detent);click()},
        startAction={Box(Modifier.padding(end=12.dp)){Glyph(icon,20,tint=colors.onSurface)}},
        endActions={
            if(command.isNotEmpty())Text(command,
                Modifier.padding(start=6.dp).background(colors.onSurface.copy(alpha=.055f),RoundedCornerShape(8.dp))
                    .padding(horizontal=7.dp,vertical=3.dp),
                style=chatLabel().copy(fontFamily=FontFamily.Monospace,fontSize=11.sp),
                maxLines=1,color=colors.onSurfaceVariantSummary)
            if(more)Glyph("right",15,tint=colors.onSurfaceVariantSummary)
        }){
        Column{
            Text(title,style=chatBody().copy(fontWeight=FontWeight.Medium),color=colors.onSurface,
                maxLines=2,overflow=TextOverflow.Ellipsis)
            if(detail.isNotEmpty())Text(detail,style=chatLabel(),color=colors.onSurfaceVariantSummary,
                maxLines=1,overflow=TextOverflow.MiddleEllipsis)
        }
    }
}

// One row of sources. On very small windows or with accessibility text sizes,
// switch to one full-width target per entry instead of clipping the labels.
@Composable private fun Sources(entries:List<Entry>){
    val colors=MiuixTheme.colorScheme
    val scale=LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val slot=(maxWidth-WorkbenchGap*(entries.size-1))/entries.size
        if(slot<77.dp*scale){
            ContextGroup(true){entries.forEach {ContextRow(it.icon,it.title,it.detail,more=true,click=it.open)}}
        }else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max),horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            entries.forEach {entry->
                Card(Modifier.weight(1f).fillMaxHeight().semantics(mergeDescendants=true){role=Role.Button},
                    cornerRadius=20.dp,pressFeedbackType=PressFeedbackType.Sink,
                    colors=CardDefaults.defaultColors(color=lerp(colors.surfaceContainer,colors.primary,.085f)),onClick=entry.open){
                    Column(Modifier.fillMaxWidth().padding(horizontal=3.dp,vertical=12.dp),
                        horizontalAlignment=Alignment.CenterHorizontally){
                        Glyph(entry.icon,24,tint=colors.primary)
                        Spacer(Modifier.height(6.dp))
                        Text(entry.title,style=chatBody().copy(fontWeight=FontWeight.SemiBold),
                            color=colors.onSurface,maxLines=1)
                        Text(entry.detail,style=chatLabel().copy(fontSize=11.sp,letterSpacing=0.sp),
                            color=colors.onSurfaceVariantSummary,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable private fun Modifier.actionScroll(scroll:androidx.compose.foundation.ScrollState,sheet:Boolean):Modifier{
    if(!sheet)return verticalScroll(scroll)
    val surface=MiuixTheme.colorScheme.surfaceContainer
    return drawWithCache {
        val fade=Brush.verticalGradient(listOf(surface.copy(alpha=0f),surface),
            startY=(size.height-22.dp.toPx()).coerceAtLeast(0f),endY=size.height)
        onDrawWithContent {
            drawContent()
            if(scroll.canScrollForward)drawRect(fade)
        }
    }.verticalScroll(scroll)
}

private fun StudioSkill.actionTitle()=if(command=="/kotlin-run")"Kotlin 构建并运行" else name
private fun StudioSkill.actionIcon()=if(command=="/kotlin-run")"play" else icon

@Composable private fun ContextActions(c:ChatControls,page:ContextPage,go:(ContextPage)->Unit,query:String,
    edit:(String)->Unit,close:()->Unit,sheet:Boolean,sessionActions:Boolean,consume:()->Unit={},picker:(Picker)->Unit){
    val homeScroll=rememberScrollState()
    val touch=LocalTouch.current
    fun matches(vararg names:String)=query.isBlank() || names.any {it.contains(query,true)}
    fun choose(command:String){close();edit(command)}
    fun pick(kind:Picker){touch?.play(TouchCue.Open);consume();picker(kind);close()}
    val guide=c.schemeGuide!=null
    val compact=c.compact?.takeIf {sessionActions && !guide}
    val compress=rememberCompactAction(compact){consume();close()}
    val shortcutIds=if(c.sample)setOf("/overview","/hello") else setOf("/overview","/preview","/build","/test")
    PanelSwap(page,Modifier.fillMaxWidth(),direction={_,next->if(next==ContextPage.Home)-1 else 1}){shown->
        if(shown==ContextPage.Files || shown==ContextPage.Commits){
            ContextResults(c,shown,sheet,{go(ContextPage.Home)}){id->
                if(shown==ContextPage.Files){c.attach(id);consume();close()}else choose("/review "+id)
            }
        }else Column(Modifier.fillMaxWidth()
            .actionScroll(if(shown==ContextPage.Home)homeScroll else rememberScrollState(),sheet)
            .padding(bottom=if(sheet)8.dp else 0.dp),verticalArrangement=Arrangement.spacedBy(if(sheet)WorkbenchGap else 0.dp)){
            if(shown==ContextPage.Tools){
                ContextGroup(true){
                    ContextRow("device","手机操作","打开应用并跨应用执行任务",more=true){close();c.command("/device")}
                    if(c.codex)ContextRow("code","调试应用","观察或操作已连接的调试应用"){choose("/phone-use")}
                }
                if(c.skills.any {it.custom})ContextGroup(true,"自定义技能"){
                    c.skills.filter {it.custom}.forEach {item->
                        ContextRow(item.icon,item.name,item.prompt){choose(item.command)}
                    }
                }
                if(c.skills.any {!it.custom})ContextGroup(true,if(c.global)"可用工具" else "项目工具"){
                    c.skills.filterNot {it.custom}.forEach {item->
                        ContextRow(item.actionIcon(),item.actionTitle(),command=item.command){choose(item.command)}
                    }
                }
            }else{
                val sources=buildList {
                    val used=c.deviceFiles.size
                    add(Entry("clip","添加附件",if(used==0)"最多 4 个 · 8 MiB" else "已选 $used / $maxChatFiles"){pick(Picker.File)})
                    if(c.global)add(Entry("files",if(c.folder==null)"添加文件夹" else "更换文件夹","本轮只读"){pick(Picker.Folder)})
                    else add(Entry("files","项目文件","搜索与引用"){go(ContextPage.Files)})
                    if(!guide)add(Entry("tools","工具",if(c.global)"手机操作" else "手机与开发"){go(ContextPage.Tools)})
                }
                if(sheet)Sources(sources)
                else sources.forEachIndexed {index,item->
                    val action=when(index){0->matches("添加附件 设备文件 图片 PDF","上传 attach")
                        1->matches(item.title,"@",if(c.global)"folder" else "files")
                        else->false}
                    ActionMatch(action,item.icon,item.title,item.detail,more=true,click=item.open)
                }
                if(c.selectWorkspace!=null || c.currentPath.isNotBlank() || c.selection!=null)ContextGroup(sheet){
                    if(c.selectWorkspace!=null)ActionMatch(matches("从工作区选择","workspace","@"),"files","从工作区选择",
                        "跨目录选择多个文本文件",more=true){pick(Picker.Workspace)}
                    val name=c.currentPath.substringAfterLast('/')
                    ActionMatch(c.selection!=null && matches("编辑器选区","@"),"code","编辑器选区",name){
                        c.selection?.invoke();consume();close()
                    }
                    ActionMatch(c.currentPath.isNotBlank() && matches("当前文件","@"),"file","当前文件",name){
                        c.attach(c.currentPath);consume();close()
                    }
                }
                if(!guide){
                    val shortcuts=if(sheet)c.skills.filter {it.command in shortcutIds} else c.skills
                    if(c.viewScheme!=null || shortcuts.isNotEmpty())ContextGroup(sheet,"常用操作"){
                        if(c.viewScheme!=null)ActionMatch(matches("生成工具链方案","/scheme"),"tiles","生成工具链方案",more=true){
                            consume();close();c.command("/scheme")
                        }
                        if(!sheet && c.viewScheme!=null){
                            if(c.repository)ActionMatch(matches("Gradle 任务","/gradle"),"settings","Gradle 任务",command="/gradle"){
                                consume();close();c.command("/gradle")
                            }
                            ActionMatch(matches("查看构建产物","/artifacts"),"file","查看构建产物",command="/artifacts"){
                                consume();close();c.command("/artifacts")
                            }
                        }
                        shortcuts.forEach {item->
                            ActionMatch(matches(item.actionTitle(),item.command,item.name,item.prompt),item.actionIcon(),
                                item.actionTitle(),detail=if(item.custom)item.prompt else "",command=if(item.custom)"" else item.command){choose(item.command)}
                        }
                    }
                    ContextGroup(sheet,if(c.reviewable)"对话与审查" else "对话"){
                        if(!sheet){
                            ActionMatch(matches("手机操作","/device"),"device","手机操作",command="/device"){
                                close();c.command("/device")
                            }
                            if(c.codex)ActionMatch(matches("Android 调试","/phone-use"),"device","调试应用",command="/phone-use"){choose("/phone-use")}
                        }
                        if(c.allowsQuestions)ActionMatch(matches("澄清需求","/clarify"),"chat","澄清需求",command="/clarify"){choose("/clarify")}
                        ActionMatch(matches("对话状态","/status"),"info","对话状态",command="/status"){consume();close();c.command("/status")}
                        ActionMatch(matches("只读计划","/plan"),"book","只读计划",command="/plan"){consume();close();c.command("/plan")}
                        if(sessionActions && c.goals!=null)ActionMatch(matches("目标模式","/goal"),"skill","目标模式",
                            "设定目标、预算与完成条件",command="/goal"){consume();close();c.command("/goal")}
                        if(compact!=null)ActionMatch(matches("压缩上下文","/compact"),"compact","压缩上下文",
                            "保留对话原文",command="/compact",click=compress)
                        if(c.reviewable){
                            ActionMatch(matches("审查未提交修改","/review"),"diff","审查未提交修改",command="/review"){choose("/review")}
                            ActionMatch(matches("仅审查暂存区","/review --staged"),"diff","仅审查暂存区"){choose("/review --staged")}
                            ActionMatch(matches("仅审查未暂存修改","/review --unstaged"),"diff","仅审查未暂存修改"){choose("/review --unstaged")}
                            ActionMatch(matches("审查指定提交","/review"),"graph","审查指定提交",more=true){go(ContextPage.Commits)}
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ActionMatch(visible:Boolean,icon:String,title:String,detail:String="",command:String="",
    more:Boolean=false,click:()->Unit){
    AnimatedVisibility(visible,enter=expandVertically(tween(175),Alignment.Top)+fadeIn(tween(135)),
        exit=shrinkVertically(tween(145),Alignment.Top)+fadeOut(tween(95))){
        Box(if(visible)Modifier else Modifier.blockExitingPanel()){
            ContextRow(icon,title,detail,command,more,click)
        }
    }
}

@Composable private fun ContextResults(c:ChatControls,page:ContextPage,sheet:Boolean,back:()->Unit,choose:(String)->Unit){
    val files=page==ContextPage.Files
    var filter by remember(page){mutableStateOf("")}
    var error by remember(page){mutableStateOf("")}
    val entries by produceState<List<Pair<String,String>>?>(null,page){
        try {
            value=withContext(Dispatchers.IO){
                (if(files)c.files().map {it to it}
                else c.commits().map {it.id to (it.id.take(8)+" · "+it.title)}).distinctBy {it.first}
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){error=e.message ?: "无法读取项目"}
    }
    val results=remember(entries,filter){entries.orEmpty().filter {it.second.contains(filter,true)}}
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
        Row(verticalAlignment=Alignment.CenterVertically){
            if(!sheet)ActionIcon("back","返回上下文与操作",onClick=back)
            Box(Modifier.weight(1f)){Field(filter,{filter=it},"搜索"+page.title)}
        }
        ContextGroup(sheet){
            if(results.isEmpty()){
                val message=when{
                    error.isNotEmpty()->error
                    entries==null->"正在读取…"
                    filter.isNotBlank()->"没有匹配的结果"
                    files->"没有可引用的项目文件"
                    else->"没有可审查的提交"
                }
                Text(message,Modifier.padding(16.dp),style=chatBody(),color=MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }else{
                val state=androidx.compose.foundation.lazy.rememberLazyListState()
                LaunchedEffect(filter){state.scrollToItem(0)}
                LazyColumn(Modifier.fillMaxWidth().animateContentSize(panelSpring()),state=state){
                    items(results,key={it.first}){(id,title)->
                        Box(Modifier.animateItem()){
                            ContextRow(if(files)"file" else "graph",title){choose(id)}
                        }
                    }
                }
            }
        }
    }
}
