package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.clickable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.channels.BufferOverflow

internal data class ConversationRow(val offset:Int,val role:String,val body:String,val undoOffset:Int?)

// Owned by the current project's timeline. Switching panels can reuse the same immutable rows.
internal class ConversationRows {
    private var previous:String?=null
    private var all:List<ConversationRow> = emptyList()
    private var recent:List<ConversationRow> = emptyList()

    fun read(transcript:String,onlyRecent:Boolean):List<ConversationRow>{
        if(previous!=transcript){
            val messages=chatLines(transcript)
            var turn:Int?=null
            val ordered=messages.mapIndexed {index,(offset,message)->
                val role=message.substringBefore(" · ")
                if(role=="你")turn=offset
                val end=index==messages.lastIndex || messages[index+1].text.startsWith("你 · ")
                ConversationRow(offset,role,message.substringAfter(" · ",message),if(end)turn else null)
            }
            all=ordered.asReversed()
            val lastUser=all.indexOfFirst {it.role=="你"}
            recent=if(lastUser<0)all else all.subList(0,lastUser+1)
            previous=transcript
        }
        return if(onlyRecent)recent else all
    }
}

@Composable internal fun LineCounts(added:Int,deleted:Int){
    val dark=MaterialTheme.colorScheme.surface.luminance()<.5f
    val style=chatLabel().copy(fontFamily=FontFamily.Monospace,fontWeight=FontWeight.SemiBold)
    Row(Modifier.padding(horizontal=6.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Text("+$added",style=style,maxLines=1,softWrap=false,color=if(dark)Color(0xff78dda2) else Color(0xff14764b))
        Text("-$deleted",style=style,maxLines=1,softWrap=false,color=if(dark)Color(0xffff9993) else Color(0xffb53338))
    }
}

@Composable internal fun rememberChatInputEvents()=remember {
    MutableSharedFlow<Unit>(extraBufferCapacity=1,onBufferOverflow=BufferOverflow.DROP_OLDEST)
}

private val phoneGuide=Regex("点击|点按|轻触|打开应用|滑动|长按|手机上|操作步骤|tap |swipe ",RegexOption.IGNORE_CASE)
internal fun skyGuidedTask(goal:String,guide:String):String {
    val request="请在手机上直接执行并核验此目标："+goal.take(800)
    return (request+"\n仅供定位的参考说明（不增加任务范围）："+guide).take(1200)
}

@Composable fun Conversation(transcript:String,showTools:Boolean=true,recent:Boolean=false,modifier:Modifier=Modifier,
    bottomInset:Dp=0.dp,scene:GraphicsLayer?=null,inputEvents:Flow<Unit>?=null,onFold:((Boolean)->Unit)?=null) {
    val phone=LocalChatControls.current
    val actions=LocalTimeline.current
    val touch=LocalTouch.current
    val cache=actions?.data?.rows ?: remember {ConversationRows()}
    val rows=remember(cache,transcript,recent){cache.read(transcript,recent)}
    val thread=actions?.data?.thread
    var toolDetails by rememberSaveable(thread){mutableStateOf<String?>(null)}
    var viewportPx by remember {mutableIntStateOf(0)}
    val available=(viewportPx-with(LocalDensity.current){bottomInset.roundToPx()}).coerceAtLeast(0)
    val viewport=with(LocalDensity.current){available.toDp()}
    fun toggleTool(id:String){toolDetails=if(toolDetails==id)null else id}
    val marker=LocalReplyReveal.current
    val stream=marker?.takeIf {it.live && it.thread==thread && it.offset>=transcript.length}
    val draft=stream?.partial?.collectAsState()
    val hasDraft by remember(draft){derivedStateOf {!draft?.value.isNullOrEmpty()}}
    val visibleRows=remember(rows,stream,hasDraft){
        val ordered=rows.asReversed()
        if(stream==null || !hasDraft)ordered else ordered+ConversationRow(stream.offset,"助手","",null)
    }
    val lastItem=visibleRows.lastIndex
    val currentUser=remember(visibleRows){visibleRows.lastOrNull {it.role=="你"}?.offset}
    val list=rememberLazyListState(initialFirstVisibleItemIndex=lastItem.coerceAtLeast(0))
    // Reveal the growing card on the same frames as the height change. Waiting
    // for the final size hides the entire transition for the last visible row.
    val detailsIndex=remember(visibleRows,toolDetails){
        if(toolDetails==null)-1 else visibleRows.indexOfFirst {it.role=="工具" && it.body=="@$toolDetails"}
    }
    LaunchedEffect(toolDetails,detailsIndex,available){
        if(detailsIndex<0 || available==0)return@LaunchedEffect
        val goal=available*2/3
        snapshotFlow {list.layoutInfo}.first {layout->
            val row=layout.visibleItemsInfo.firstOrNull {it.index==detailsIndex}
            if(row==null || list.isScrollInProgress)true else {
                val overflow=row.offset+row.size-layout.viewportEndOffset+layout.afterContentPadding
                if(overflow>0){
                    withFrameNanos { }
                    val latest=list.layoutInfo
                    val current=latest.visibleItemsInfo.firstOrNull {it.index==detailsIndex} ?: return@first true
                    val delta=current.offset+current.size-latest.viewportEndOffset+latest.afterContentPadding
                    if(delta>0 && !list.isScrollInProgress)list.dispatchRawDelta(delta.toFloat())
                }
                row.size>=goal
            }
        }
    }
    val renderer=rememberChatMarkdown()
    var follow by rememberSaveable(thread){mutableStateOf(true)}
    LaunchedEffect(list,thread){
        var wasMoving=false
        snapshotFlow {list.isScrollInProgress to list.canScrollForward}.collect {(moving,canAdvance)->
            // Moving the list to expose details isn't a request to stop following.
            if(!canAdvance || (toolDetails==null && (moving || wasMoving)))follow=!canAdvance
            wasMoving=moving
        }
    }
    val tailIndex by rememberUpdatedState(lastItem)
    LaunchedEffect(list,thread,inputEvents){
        inputEvents?.collect {
            val target=tailIndex
            if(target<0)return@collect
            val detached=!follow || toolDetails!=null || list.isScrollInProgress
            toolDetails=null
            if(detached){
                // A child scroll may be cancelled by a new finger drag. Keep
                // listening for the next edit without restarting on each key.
                kotlinx.coroutines.coroutineScope {
                    launch {
                        list.animateScrollToItem(target)
                        follow=true
                    }
                }
            }else follow=true
        }
    }
    // Track the moving text edge, not the changing height of the Markdown
    // document. One frame loop absorbs bursts, including the final undo row.
    val replyTail by rememberUpdatedState(marker!=null && visibleRows.lastOrNull()?.offset==marker.offset)
    LaunchedEffect(list,thread){
        fun following()=toolDetails==null && follow && !list.isScrollInProgress
        snapshotFlow {if(following())list.layoutInfo else null}.collect {layout->
            val last=layout?.visibleItemsInfo?.lastOrNull() ?: return@collect
            val index=layout.totalItemsCount-1
            if(last.index<index && !replyTail){
                list.requestScrollToItem(index)
                return@collect
            }
            fun overflow():Int{
                val info=list.layoutInfo
                val tail=info.visibleItemsInfo.lastOrNull() ?: return 0
                if(info.totalItemsCount!=index+1)return 0
                if(tail.index<index && replyTail)return info.viewportSize.height.coerceAtLeast(1)
                if(tail.index!=index)return 0
                return tail.offset+tail.size-info.viewportEndOffset+info.afterContentPadding
            }
            if(!replyTail){
                // snapshotFlow can resume inside LazyColumn measurement. Never force
                // another measure there. Re-read the viewport on the next frame.
                if(overflow()<=0)return@collect
                withFrameNanos { }
                if(!following() || replyTail)return@collect
                val distance=overflow()
                if(distance>0)list.dispatchRawDelta(distance.toFloat())
            }else if(overflow()>0){
                var previous=0L
                while(following() && replyTail && overflow()>0){
                    val now=withFrameNanos {it}
                    if(!following())break
                    val distance=overflow()
                    if(distance<=0)break
                    val elapsed=if(previous==0L)16f else ((now-previous)/1_000_000f).coerceIn(1f,48f)
                    previous=now
                    // A tall table or image may arrive in a single measure pass.
                    val cap=list.layoutInfo.viewportSize.height*(elapsed/320f).coerceAtMost(.09f)
                    val advance=if(distance<=3)distance.toFloat() else
                        maxOf(1f,minOf(cap,distance*(1f-kotlin.math.exp(-elapsed/85f))))
                    if(list.dispatchRawDelta(advance)<=0f)break
                }
            }
        }
    }
    Box(modifier){
        val message: @Composable (ConversationRow) -> Unit = { row ->
            val (offset,role,body,undoOffset)=row
            Column {
                when(role) {
                    "你" -> {
                        Row(Modifier.fillMaxWidth().padding(start=32.dp,top=12.dp,bottom=9.dp),horizontalArrangement=Arrangement.End){
                            Surface(shape=RoundedCornerShape(21.dp,21.dp,12.dp,21.dp),color=MaterialTheme.colorScheme.primaryContainer.copy(alpha=.55f)){
                                Box(Modifier.padding(horizontal=16.dp,vertical=11.dp)){AssistantReply(body,renderer,compact=true)}
                            }
                        }
                        if(actions!=null && (!actions.busy || currentUser!=offset)){
                            val turn=actions.data.prefs.getString(actions.data.turnKey(offset),null)
                            if(turn!=null)key(turn){
                                val plan=remember(turn){actions.data.readPlan(turn)}
                                if(plan.isNotEmpty())ChatPlan(plan,live=false)
                            }
                        }
                    }
                    "工具" -> if(body.startsWith("@") && actions!=null) {
                        val id=body.drop(1)
                        key(id){
                            val record=toolRecord(actions.data,id)
                            val state=record.optString("state")
                            when(record.optString("name")){
                                askUserTool -> if(state!="running")QuestionReceipt(record.optString("prompt"),record.optString("detail"))
                                planTool,codexPlanTool -> if(showTools && state!="ok" && state!="running")
                                    ToolActivityCard(id,actions.data,record,false,toolDetails==id,viewport){toggleTool(id)}
                                else -> if(showTools || actions.pendingCall==id)
                                    ToolActivityCard(id,actions.data,record,actions.pendingCall==id,toolDetails==id,viewport){toggleTool(id)}
                            }
                        }
                    } else if(showTools) {
                        val legacyId="legacy-$offset"
                        val expanded=toolDetails==legacyId
                        Column(Modifier.fillMaxWidth().clickable {touch?.play(if(expanded)TouchCue.Close else TouchCue.Open);toggleTool(legacyId)}.padding(vertical=6.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically){Glyph("term",15);Text("  "+body.substringBefore(" · "),style=MaterialTheme.typography.labelMedium);Glyph(if(expanded)"down" else "right",14)}
                            if(expanded)FollowingLog(body.substringAfter(" · "),Modifier.height((viewport*2/3-32.dp).coerceAtLeast(32.dp)),followInitially=false)
                        }
                    }
                    else -> Column(Modifier.fillMaxWidth().padding(horizontal=2.dp,vertical=10.dp)){
                        Row(Modifier.padding(bottom=7.dp),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            Glyph("chat",14,tint=MaterialTheme.colorScheme.primary)
                            Text("AIDE",style=chatLabel().copy(fontWeight=FontWeight.Bold,letterSpacing=.85.sp),
                                color=MaterialTheme.colorScheme.primary)
                        }
                        val content=when {
                            stream?.offset==offset -> draft?.value.orEmpty()
                            role=="助手" && body.startsWith("Skydive · ") -> "phone-use · "+body.removePrefix("Skydive · ")
                            else -> body
                        }
                        if(content.isNotEmpty())AssistantReply(ResearchFiles.display(content),renderer,marker?.takeIf {it.offset==offset},streaming=stream?.offset==offset)
                        ResearchFiles.id(content)?.let {noteId->
                            val ctx=androidx.compose.ui.platform.LocalContext.current
                            MenuRow("file","打开资料笔记","离线阅读 · 查看来源 · 导出"){ResearchFiles.open(ctx,noteId)}
                        }
                        if(phone!=null && actions?.busy==false && stream==null && rows.firstOrNull()?.offset==offset &&
                            role=="助手" && !content.startsWith("phone-use · ") && phoneGuide.containsMatchIn(content)){
                            val goal=rows.firstOrNull {it.role=="你"}?.body.orEmpty()
                            if(goal.isNotBlank())MenuRow("device","交给 phone-use 执行"){
                                phone.command("/device "+skyGuidedTask(goal,content))
                            }
                        }
                    }
                }
                val id=if(actions!=null && undoOffset!=null)actions.data.prefs.getString(actions.data.turnKey(undoOffset),null) else null
                if(actions!=null && id!=null && !(actions.busy && undoOffset==currentUser)){
                    if(actions.data.prefs.getBoolean("review.$id",false))
                        remember(body){reviewLocations(body)}.forEach {loc->
                            MenuRow("file",loc.path+" · "+loc.line){actions.locate(loc)}
                        }
                    val undone=actions.data.isUndone(id)
                    val pendingJob by pref(actions.data.prefs,"pendingTurn.$id","")
                    // Opening the assistant must not require a healthy snapshot
                    // repository. A deleted or unreadable object affects this turn only.
                    var retry by remember(thread,id){mutableIntStateOf(0)}
                    var unavailable by remember(thread,id){mutableStateOf(false)}
                    val changed by produceState<List<TurnChange>>(emptyList(),thread,id,actions.busy,undone,retry){
                        if(!actions.busy){
                            try {
                                value=actions.changes(id)
                                unavailable=false
                            }catch(e:kotlinx.coroutines.CancellationException){throw e}
                            catch(e:Exception){
                                android.util.Log.w("AIDE","Turn snapshot unavailable: "+e.javaClass.simpleName)
                                unavailable=true
                                value=emptyList()
                            }
                        }
                    }
                    var expanded by rememberSaveable(id){mutableStateOf(false)}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f)){
                            if(unavailable)Text("本轮快照不可用",style=chatLabel(),color=MaterialTheme.colorScheme.onSurfaceVariant)
                            else androidx.compose.animation.AnimatedVisibility(changed.isNotEmpty(),enter=fadeIn(tween(190))+slideInVertically(tween(215)){it/6},
                                exit=fadeOut(tween(130))){
                                val totals=remember(changed){changed.sumOf {it.added} to changed.sumOf {it.deleted}}
                                val angle=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="变更详情")
                                WorkbenchButton({expanded=!expanded}){
                                    Glyph("diff",16);Spacer(Modifier.width(6.dp))
                                    Text("已修改 "+changed.size+" 个文件",Modifier.weight(1f,fill=false),style=chatLabel())
                                    LineCounts(totals.first,totals.second)
                                    Box(Modifier.graphicsLayer {rotationZ=angle.value}){Glyph("down",14)}
                                }
                            }
                        }
                        if(!undone && !actions.busy && actions.fork!=null && actions.data.prefs.contains("codex.turn.$id"))Box{
                            var menu by remember {mutableStateOf(false)}
                            ActionIcon("more","本轮更多操作"){menu=true}
                            WorkbenchMenu(menu,{menu=false},listOf(WorkbenchChoice("从此轮分支"){actions.fork.invoke(id)}),alignEnd=true)
                        }
                        if(undone)Text("本轮已撤销",style=top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.footnote1,
                            color=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        else if(unavailable)ActionIcon("refresh","重试读取快照",!actions.busy){retry++}
                        else ActionIcon("undo","撤销本轮",!actions.busy && pendingJob.isBlank()){actions.undo(id)}
                    }
                    PanelExpansion(expanded && changed.isNotEmpty()){
                        Column(Modifier.fillMaxWidth()){
                            changed.forEach {file->
                                ChatActionRow("file",file.path,opensPage=true,change=file){actions.viewChange(id,file.path)}
                            }
                        }
                    }
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize().onSizeChanged {viewportPx=it.height}
            .observeComposerScroll(list,onFold).chatBackdrop(scene).conversationEdges(list,recent),
            state=list,contentPadding=PaddingValues(bottom=bottomInset)) {
            items(visibleRows.size, key={visibleRows[it].offset}, contentType={visibleRows[it].role}) { i ->
                message(visibleRows[i])
            }
        }
    val detailsOffscreen by remember(list,detailsIndex){
        derivedStateOf {detailsIndex>=0 && list.layoutInfo.visibleItemsInfo.none {it.index==detailsIndex}}
    }
    AnimatedVisibility((!follow && toolDetails==null) || detailsOffscreen,
        modifier=Modifier.align(Alignment.BottomEnd).padding(bottom=bottomInset).padding(6.dp),
        enter=fadeIn(tween(145))+scaleIn(panelSpring(),.8f)+slideInVertically(panelSpring()){it/4},
        exit=fadeOut(tween(125))+scaleOut(tween(155),.85f)){
        Surface(shape=androidx.compose.foundation.shape.CircleShape,
            color=MaterialTheme.colorScheme.surfaceContainerHigh,shadowElevation=3.dp){
            ActionIcon("down","回到底部"){toolDetails=null;follow=true}
        }
    }
    }
}

fun reviewChange(path: String, before: String?, after: String): String {
    if (before==null) return "新建 $path\n\n$after"
    val old = before.lines()
    val new = after.lines()
    val prefix = old.zip(new).takeWhile { it.first==it.second }.size
    if (prefix==old.size && prefix==new.size) return "$path\n\n内容相同"
    val suffix = old.drop(prefix).asReversed().zip(new.drop(prefix).asReversed()).takeWhile { it.first==it.second }.size
    return buildString {
        appendLine("$path · 第 ${prefix+1} 行")
        appendLine()
        old.subList(prefix,old.size-suffix).forEach { appendLine("− $it") }
        new.subList(prefix,new.size-suffix).forEach { appendLine("+ $it") }
    }
}
