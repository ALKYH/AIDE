package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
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

internal fun elapsedLabel(ms:Long):String {
    val seconds=ms/1000
    return when {
        seconds>=3600 -> uiString(R.string.aide_time_hours,seconds/3600,seconds/60%60,seconds%60)
        seconds>=60 -> uiString(R.string.aide_time_minutes,seconds/60,seconds%60)
        else -> uiString(R.string.aide_time_secs,"%.2f".format(ms.coerceAtMost(59999)/1000.0))
    }
}

internal data class ConversationRow(val offset:Int,val role:String,val body:String,val undoOffset:Int?)

// Owned by the current project's timeline. Switching panels can reuse the same immutable rows.
internal class ConversationRows {
    private var previous:String?=null
    private var all:List<ConversationRow> = emptyList()
    private var recent:List<ConversationRow> = emptyList()

    // Only the immutable lists are shared. A new append always allocates a
    // fresh list, so returning to a project cannot mutate its departing UI.
    fun snapshot(transcript:String):ConversationRows? {
        if(previous!==transcript || all.size<64)return null
        return ConversationRows().also {
            it.previous=previous
            it.all=all
            it.recent=recent
        }
    }

    fun read(transcript:String,onlyRecent:Boolean):List<ConversationRow>{
        if(previous!=transcript){
            // A complete record boundary is essential. Edits, replacements and
            // partial continuations must reparse, including quoted Markdown roles.
            val old=previous
            val base=if(!old.isNullOrEmpty() && transcript.length>old.length &&
                (transcript.startsWith("\n\n你 · ",old.length) ||
                 transcript.startsWith("\n\n助手 · ",old.length) ||
                 transcript.startsWith("\n\n工具 · ",old.length)) && transcript.startsWith(old)
            )old.length+2 else 0
            val messages=chatLines(transcript.substring(base))
            val ordered=ArrayList<ConversationRow>((if(base==0)0 else all.size)+messages.size)
            var turn:Int?=null
            if(base>0){
                // Keep the old snapshot immutable. Only the former tail can lose
                // its undo action when a tool or assistant extends its turn.
                ordered.addAll(all.asReversed())
                val tail=ordered.last()
                turn=tail.undoOffset
                if(turn!=null && !messages.first().text.startsWith("你 · "))
                    ordered[ordered.lastIndex]=tail.copy(undoOffset=null)
            }
            messages.forEachIndexed {index,(relative,message)->
                val offset=base+relative
                val role=message.substringBefore(" · ")
                if(role=="你")turn=offset
                val end=index==messages.lastIndex || messages[index+1].text.startsWith("你 · ")
                ordered.add(ConversationRow(offset,role,message.substringAfter(" · ",message),if(end)turn else null))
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

// Keep the reasoning viewport beside the latest tool even when the original
// user message is many screens away. The final answer owns the turn offset
// once committed, whereas a streaming reply still leaves it on the tool.
internal fun thoughtOwner(rows:List<ConversationRow>,index:Int):Int?{
    val row=rows.getOrNull(index) ?: return null
    if(row.role!="你" && row.role!="工具")return null
    var i=index
    while(true){
        rows[i].undoOffset?.let {return it}
        if(rows.getOrNull(++i)?.role!="助手")return null
    }
}

@Composable fun Conversation(transcript:String,showTools:Boolean=true,recent:Boolean=false,modifier:Modifier=Modifier,
    bottomInset:Dp=0.dp,scene:GraphicsLayer?=null,inputEvents:Flow<Unit>?=null,onFold:((Boolean)->Unit)?=null) {
    val phone=LocalChatControls.current
    // A live virtual screen can be waiting for approval or manual handover.
    // Keep its controls reachable even when completed traces are hidden.
    val liveScreen=if(!showTools)PhoneDisplayControl.session.collectAsState().value?.card else null
    val actions=LocalTimeline.current
    val touch=LocalTouch.current
    val cache=actions?.data?.rows ?: remember {ConversationRows()}
    val rows=remember(cache,transcript,recent){cache.read(transcript,recent)}
    val thread=actions?.data?.thread
    var toolDetails by rememberSaveable(thread){mutableStateOf<String?>(null)}
    var viewportPx by remember {mutableIntStateOf(0)}
    var columnPx by remember {mutableIntStateOf(0)}
    val available=(viewportPx-with(LocalDensity.current){bottomInset.roundToPx()}).coerceAtLeast(0)
    val viewport=with(LocalDensity.current){available.toDp()}
    fun toggleTool(id:String){toolDetails=if(toolDetails==id)null else id}
    val marker=LocalReplyReveal.current
    val stream=marker?.takeIf {it.live && it.thread==thread && it.offset>=transcript.length}
    // A completed turn can retain its reveal marker across tab changes. Do not
    // replay its typewriter or spend multiple viewports easing through old text.
    val restored=remember(thread){marker?.takeIf {it.offset<transcript.length || it.partial.value.isNotEmpty()}}
    val buffered=remember(thread){restored?.partial?.value?.length ?: 0}
    val draft=stream?.partial?.collectAsState()
    val hasDraft by remember(draft){derivedStateOf {!draft?.value.isNullOrEmpty()}}
    val grouped=remember(rows,actions?.data,showTools,recent){
        when {
            !showTools || actions==null -> GroupedTranscript(rows.asReversed(),emptyMap())
            recent -> groupTools(rows.asReversed(),actions.data::toolKind)
            else -> actions.data.groups.read(rows,actions.data::toolKind)
        }
    }
    val visibleRows=remember(grouped,stream,hasDraft){
        if(stream==null || !hasDraft)grouped.rows else grouped.rows+ConversationRow(stream.offset,"助手","",null)
    }
    val lastItem=visibleRows.lastIndex
    val currentUser=remember(visibleRows){visibleRows.lastOrNull {it.role=="你"}?.offset}
    // Use single-item prefetch. A distance-based window can schedule
    // several short tool rows and a Markdown view in the same frame.
    val list=rememberLazyListState(initialFirstVisibleItemIndex=lastItem.coerceAtLeast(0))
    val scrollMotion=rememberScrollMotion(list)
    val workspace=LocalWorkspaceMotion.current
    // Restoring the viewport after a project switch isn't a scroll. Sampling
    // it as a fling blurs the whole page again while the entrance is in flight.
    fun followBy(delta:Float):Float=list.dispatchRawDelta(delta).also {
        if(workspace?.locked!=true)scrollMotion?.follow(it)
    }
    val flow=LocalTokenFlow.current
    if(!recent && flow!=null)DisposableEffect(list,flow){
        val scrolling={list.isScrollInProgress}
        flow.scrolling=scrolling
        onDispose {if(flow.scrolling===scrolling)flow.scrolling=null}
    }
    // Reveal the growing card on the same frames as the height change. Waiting
    // for the final size hides the entire transition for the last visible row.
    val detailsIndex=remember(visibleRows,toolDetails){
        if(toolDetails==null)-1 else visibleRows.indexOfFirst {
            it.role=="工具" && (it.body=="@$toolDetails" || grouped.batches[it.offset]?.contains(toolDetails)==true) ||
                it.role=="助手" && toolDetails=="phone-history-"+it.offset
        }
    }
    LaunchedEffect(toolDetails,detailsIndex,available,scrollMotion){
        if(detailsIndex<0 || available==0 || visibleRows[detailsIndex].offset in grouped.batches)return@LaunchedEffect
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
                    if(delta>0 && !list.isScrollInProgress)followBy(delta.toFloat())
                }
                row.size>=goal
            }
        }
    }
    val renderer=rememberChatMarkdown()
    val documents=remember(renderer,thread){ReplyDocuments()}
    var follow by rememberSaveable(thread){mutableStateOf(true)}
    LaunchedEffect(list,thread){
        var wasMoving=false
        snapshotFlow {list.isScrollInProgress to list.canScrollForward}.collect {(moving,canAdvance)->
            // Moving the list to expose details isn't a request to stop following.
            // During async Markdown measurement a restored page can temporarily
            // fit the viewport. Only scrolling should reset a manual reading position.
            if(toolDetails==null && (moving || wasMoving))follow=!canAdvance
            wasMoving=moving
        }
    }
    val tailIndex by rememberUpdatedState(lastItem)
    LaunchedEffect(list,thread,inputEvents,scrollMotion){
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
                        val info=list.layoutInfo
                        val last=info.visibleItemsInfo.lastOrNull()
                        // Jump over distant history. Keep a short animated return
                        // when the destination is already on screen.
                        if(last==null || last.index<target){
                            list.scrollToItem(target)
                            if(last!=null)scrollMotion?.follow(info.viewportSize.height.toFloat())
                        }else {
                            val toEnd=last.offset+last.size-info.viewportEndOffset+info.afterContentPadding
                            if(toEnd>info.viewportSize.height){
                                val moved=list.scrollBy(toEnd.toFloat())
                                scrollMotion?.follow(moved)
                            }else if(toEnd>0)list.scroll {
                                var consumed=0f
                                animate(0f,toEnd.toFloat(),animationSpec=tween(165)){position,_->
                                    val moved=scrollBy(position-consumed)
                                    consumed+=moved
                                    scrollMotion?.follow(moved)
                                }
                            }
                        }
                        follow=true
                    }
                }
            }else follow=true
        }
    }
    // Track the moving text edge, not the changing height of the Markdown
    // document. One frame loop absorbs bursts, including the final undo row.
    val streamingPastRestore by remember(draft,buffered){derivedStateOf {(draft?.value?.length ?: 0)>buffered}}
    val replyTail by rememberUpdatedState(marker!=null && visibleRows.lastOrNull()?.offset==marker.offset &&
        (marker!==restored || streamingPastRestore))
    val appendedTool by rememberUpdatedState(visibleRows.lastOrNull()?.let {last->
        last.role=="工具" && last.body.startsWith('@') && actions?.data?.arrival(
            grouped.batches[last.offset]?.lastOrNull() ?: last.body.drop(1))!=null
    }==true)
    LaunchedEffect(list,thread,scrollMotion){
        fun following()=toolDetails==null && follow && !list.isScrollInProgress
        snapshotFlow {if(following())list.layoutInfo else null}.collect {layout->
            val last=layout?.visibleItemsInfo?.lastOrNull() ?: return@collect
            val index=layout.totalItemsCount-1
            if(last.index<index && !replyTail){
                list.requestScrollToItem(index)
                if(workspace?.locked!=true)scrollMotion?.follow(layout.viewportSize.height.toFloat())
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
            if(!replyTail && !appendedTool){
                // snapshotFlow can resume inside LazyColumn measurement. Never force
                // another measure there. Re-read the viewport on the next frame.
                if(overflow()<=0)return@collect
                withFrameNanos { }
                if(!following() || replyTail)return@collect
                val distance=overflow()
                if(distance>0)followBy(distance.toFloat())
            }else if(overflow()>0){
                var previous=0L
                while(following() && (replyTail || appendedTool) && overflow()>0){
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
                    if(followBy(advance)<=0f)break
                }
            }
        }
    }
    val useRail=!LocalChatZen.current && !recent && LocalPanelActive.current && visibleRows.isNotEmpty()
    val rail=remember(thread,useRail){RailMotion()}
    val density=LocalDensity.current
    val bounds=remember(columnPx,density,viewport){RailBounds(with(density){columnPx.toDp()},viewport)}
    Box(modifier){
        val message: @Composable (Int,Int?) -> Unit = { index,thought ->
            val row=visibleRows[index]
            val (offset,role,body,undoOffset)=row
            val legacyPhone=role=="助手" && body.legacyPhoneReply()
            val previous=visibleRows.getOrNull(index-1)
            val priorCall=if(previous?.role=="工具" && previous.body.startsWith('@'))
                grouped.batches[previous.offset]?.lastOrNull() ?: previous.body.drop(1) else null
            val echo=if(actions!=null && role=="助手" && priorCall!=null && body.isNotBlank())
                remember(actions.data,priorCall,body){actions.data.phoneEcho(priorCall,body)} else false
            Column {
                when(role) {
                    "你" -> {
                        Row(Modifier.fillMaxWidth().padding(start=32.dp,top=12.dp,bottom=9.dp),horizontalArrangement=Arrangement.End){
                            Surface(modifier=Modifier.bubbleArrival(offset),shape=RoundedCornerShape(21.dp,21.dp,12.dp,21.dp),color=MaterialTheme.colorScheme.primaryContainer.copy(alpha=.55f)){
                                val receipt=remember(thread,offset,body,actions?.data){
                                    if(actions!=null && thread!=null)AttachmentReceipt.read(actions.data.prefs,thread,offset,body) else null
                                }
                                if(receipt==null){
                                    Box(Modifier.padding(horizontal=16.dp,vertical=11.dp)){AssistantReply(body,renderer,compact=true,rail=rail,documents=documents,offset=offset)}
                                }else Column(Modifier.padding(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                                    receipt.files.forEach {file->AttachmentCard(file)}
                                    if(!receipt.onlyFiles)Box(Modifier.padding(horizontal=8.dp,vertical=3.dp)){
                                        AssistantReply(body.removeSuffix(receipt.suffix),renderer,compact=true,rail=rail,documents=documents,offset=offset)
                                    }
                                }
                            }
                        }
                        if(actions!=null){
                            val turn=if(!actions.busy || currentUser!=offset)
                                actions.data.prefs.getString(actions.data.turnKey(offset),null) else null
                            val plan=remember(actions.data,turn){turn?.let(actions.data::readPlan)?.takeIf {it.isNotEmpty()}}
                            ChatSlot(plan){lines->ChatPlan(lines,live=false)}
                        }
                    }
                    "工具" -> if(body.startsWith("@") && actions!=null) {
                        val id=body.drop(1)
                        val prelude=remember(actions.data,id){actions.data.prelude(id)}
                        if(prelude.isNotEmpty())key(id){
                            ThoughtParts(prelude,false,false,actions.data.preludeTime(id))
                        }
                        val batch=grouped.batches[offset]
                        if(batch!=null)ToolBatch(batch,actions.data,actions.pendingCall,toolDetails,viewport,bottomInset,::toggleTool)
                        else key(id){
                            val record=toolRecord(actions.data,id)
                            val state=record.optString("state")
                            when(record.optString("name")){
                                createFlowTool -> {
                                    ToolActivityCard(id,actions.data,record,actions.pendingCall==id,toolDetails==id,viewport){toggleTool(id)}
                                    val flows=phone?.workflows
                                    if(flows!=null)ChatSlot(record.optString("flowId").takeIf {state=="ok" && it.isNotEmpty()}){flowId->
                                        ChatFlowReceipt(flowId,flows)
                                    }
                                }
                                publishSchemeTool -> {
                                    ToolActivityCard(id,actions.data,record,actions.pendingCall==id,toolDetails==id,viewport){toggleTool(id)}
                                    ChatSlot(record.optString("schemeId").takeIf {state=="ok" && it.isNotEmpty() && phone?.viewScheme!=null}){schemeId->
                                        WorkbenchButton({phone?.viewScheme?.invoke(schemeId)},emphasis=WorkbenchEmphasis.Secondary){
                                            Glyph("tiles",16);Spacer(Modifier.width(6.dp));Text(uiString(R.string.chat_scheme_view))
                                        }
                                    }
                                }
                                askUserTool -> PanelExpansion(state!="running"){
                                    QuestionReceipt(record.optString("prompt"),record.optString("detail"))
                                }
                                else -> {
                                    PanelExpansion(showTools || actions.pendingCall==id || liveScreen==id){
                                        ToolActivityCard(id,actions.data,record,actions.pendingCall==id,toolDetails==id,viewport){toggleTool(id)}
                                    }
                                    // A direct call can be the entire answer. Hiding the trace
                                    // must not leave this turn showing only the user's question.
                                    if(!showTools && actions.pendingCall!=id && record.optString("name")==phoneTool){
                                        PanelExpansion(state!="running" && undoOffset!=null && !(hasDraft && offset==grouped.rows.lastOrNull()?.offset)){
                                            Text(record.optString("detail"),Modifier.padding(vertical=8.dp),style=chatBody())
                                        }
                                        PhoneNote(record.optString("noteId"))
                                    }
                                }
                            }
                        }
                    } else if(body.startsWith("已补充 · ")){
                        Row(Modifier.fillMaxWidth().padding(vertical=6.dp),horizontalArrangement=Arrangement.End){
                            Row(Modifier.widthIn(max=320.dp).background(MaterialTheme.colorScheme.secondaryContainer,
                                RoundedCornerShape(18.dp)).padding(horizontal=14.dp,vertical=10.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                Glyph("steer",16,tint=MaterialTheme.colorScheme.onSecondaryContainer)
                                Text(body.removePrefix("已补充 · "),style=chatBody(),color=MaterialTheme.colorScheme.onSecondaryContainer)
                            }
                        }
                    } else PanelExpansion(showTools) {
                        val legacyId="legacy-$offset"
                        val expanded=toolDetails==legacyId
                        Column(Modifier.fillMaxWidth().clickable {touch?.play(if(expanded)TouchCue.Close else TouchCue.Open);toggleTool(legacyId)}.padding(vertical=6.dp)){
                            val angle=animateFloatAsState(if(expanded)90f else 0f,panelSpring(),label="工具记录箭头")
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Glyph("term",15)
                                Text("  "+body.substringBefore(" · "),style=MaterialTheme.typography.labelMedium)
                                Box(Modifier.graphicsLayer {rotationZ=angle.value}){Glyph("right",14)}
                            }
                            PanelExpansion(expanded){
                                FollowingLog(body.substringAfter(" · "),Modifier.height((viewport*2/3-32.dp).coerceAtLeast(32.dp)),followInitially=false)
                            }
                        }
                    }
                    else -> if(echo && showTools)Unit
                    else if(legacyPhone && actions!=null && showTools){
                        val id="phone-history-$offset"
                        val record=remember(body){legacyPhoneRecord(body)}
                        ToolActivityCard(id,actions.data,record,false,toolDetails==id,viewport){toggleTool(id)}
                    }else Column(Modifier.fillMaxWidth().padding(horizontal=2.dp,vertical=10.dp)){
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
                        val display=if(legacyPhone)ResearchFiles.display(content).removePrefix("phone-use · ") else content
                        if(display.isNotEmpty())AssistantReply(display,renderer,marker?.takeIf {it.offset==offset},streaming=stream?.offset==offset,
                            resume=restored!=null && marker===restored && restored.offset==offset,rail=rail,documents=documents,offset=offset)
                        if(!echo)PhoneNote(ResearchFiles.id(content).orEmpty())
                        val guide=if(phone!=null && actions?.busy==false && stream==null && rows.firstOrNull()?.offset==offset &&
                            role=="助手" && !legacyPhone && priorCall?.let {actions.data.toolKind(it).family}!=toolFamily(phoneTool) &&
                            phoneGuide.containsMatchIn(content))
                            rows.firstOrNull {it.role=="你"}?.body?.takeIf {it.isNotBlank()} else null
                        ChatSlot(guide){goal->
                            MenuRow("device",uiString(R.string.chat_delegate)){phone?.command?.invoke("/device "+skyGuidedTask(goal,content))}
                        }
                    }
                }
                if(actions!=null && thought!=null)TurnThought(actions.data,thought)
                val turnId=if(actions!=null && undoOffset!=null && !(actions.busy && undoOffset==currentUser))
                    actions.data.prefs.getString(actions.data.turnKey(undoOffset),null) else null
                if(actions!=null)ChatSlot(turnId){id->
                    Column {
                        if(actions.data.prefs.getBoolean("review.$id",false))
                            remember(body){reviewLocations(body)}.forEach {loc->
                                MenuRow("file",loc.path+" · "+loc.line){actions.locate(loc)}
                            }
                        val undone=actions.data.isUndone(id)
                        val phoneKind=remember(actions.data,id,offset){grouped.phoneTurn(index,actions.data::toolKind)}
                        val phoneTurn=phoneKind!=PhoneTurnKind.None
                        val pendingJob by pref(actions.data.prefs,"pendingTurn.$id","")
                        // Opening the assistant must not require a healthy snapshot
                        // repository. A deleted or unreadable object affects this turn only.
                        var retry by remember(thread,id){mutableIntStateOf(0)}
                        var unavailable by remember(thread,id){mutableStateOf(false)}
                        val changed by produceState<List<TurnChange>>(emptyList(),thread,id,actions.busy,undone,retry,actions.data.changeRevision.intValue){
                            if(!actions.busy && phoneKind!=PhoneTurnKind.DeviceOnly){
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
                        HorizontalDivider(Modifier.padding(horizontal=2.dp).padding(top=5.dp,bottom=2.dp),
                            color=MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.13f))
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.weight(1f)){
                                PanelExpansion(unavailable){Text(uiString(R.string.chat_snapshot_missing),style=chatLabel(),color=MaterialTheme.colorScheme.onSurfaceVariant)}
                                ChatSlot(changed.takeIf {!unavailable && it.isNotEmpty()}){files->
                                    val totals=remember(files){files.sumOf {it.added} to files.sumOf {it.deleted}}
                                    val angle=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="变更详情")
                                    WorkbenchButton({expanded=!expanded}){
                                        Glyph("diff",16);Spacer(Modifier.width(6.dp))
                                        ChatSwap(files.size,Modifier.weight(1f,fill=false)){count->
                                            Text(uiString(R.string.chat_changed, count),style=chatLabel())
                                        }
                                        ChatSwap(totals){(plus,minus)->LineCounts(plus,minus)}
                                        Box(Modifier.graphicsLayer {rotationZ=angle.value}){Glyph("down",14)}
                                    }
                                }
                            }
                            Box {
                                val context=androidx.compose.ui.platform.LocalContext.current
                                var menu by remember(id){mutableStateOf(false)}
                                var duration by remember(id){mutableStateOf<Long?>(null)}
                                val canFork=!undone && !actions.busy && actions.fork!=null && actions.data.prefs.contains("codex.turn.$id")
                                ActionIcon("more",uiString(R.string.chat_turn_more)){menu=true}
                                if(menu && duration==null)LaunchedEffect(id){
                                    try {duration=TaskLedger.turnDuration(context.applicationContext,id)}
                                    catch(_:android.database.SQLException){ /* older conversations still support copy */ }
                                }
                                WorkbenchMenu(menu,{menu=false},buildList {
                                    if(role=="助手" && body.isNotBlank()){
                                        add(WorkbenchChoice(uiString(R.string.aide_copy_reply)){
                                            val reply=if(legacyPhone)ResearchFiles.display(body).removePrefix("phone-use · ") else body
                                            runCatching {copyWorkspaceText(context,"AIDE",reply)}.onFailure {
                                                android.widget.Toast.makeText(context,uiString(R.string.aide_copy_failed),android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        })
                                    }else add(WorkbenchChoice(uiString(R.string.aide_copy_reply),enabled=false){})
                                    if(canFork)add(WorkbenchChoice(uiString(R.string.chat_fork)){actions.fork?.invoke(id)})
                                },alignEnd=true,footer=duration?.let {uiString(R.string.aide_elapsed,elapsedLabel(it))})
                            }
                            ChatSwap(undone to unavailable,align=Alignment.CenterEnd){(reverted,failed)->
                                if(reverted)Text(if(phoneTurn)uiString(R.string.chat_undo_files_done) else uiString(R.string.chat_undo_done),style=top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.footnote1,
                                    color=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                else if(failed)ActionIcon("refresh",uiString(R.string.chat_snapshot_retry),!actions.busy){retry++}
                                else if(phoneTurn){
                                    if(changed.isNotEmpty())ActionIcon("undo",uiString(R.string.chat_undo_files),!actions.busy && pendingJob.isBlank()){actions.undo(id)}
                                }
                                else ActionIcon("undo",uiString(R.string.chat_undo),!actions.busy && pendingJob.isBlank()){actions.undo(id)}
                            }
                        }
                        ChatSlot(changed.takeIf {expanded && it.isNotEmpty()}){files->
                            Column(Modifier.fillMaxWidth().animateContentSize(panelSpring())){
                                files.forEach {file->key(file.path){
                                    ChatActionRow("file",file.path,opensPage=true,change=file){actions.viewChange(id,file.path)}
                                }}
                            }
                        }
                    }
                }
            }
        }
        Box(if(useRail)Modifier.fillMaxSize().railTransform(rail,bounds) else Modifier.fillMaxSize()){
        LazyColumn(Modifier.fillMaxSize().onSizeChanged {viewportPx=it.height;columnPx=it.width}
            .observeComposerScroll(list,onFold).chatBackdrop(null,list,scrollMotion).conversationEdges(list,recent,scene,rail),
            state=list,contentPadding=PaddingValues(bottom=bottomInset)) {
            items(visibleRows.size, key={visibleRows[it].offset}, contentType={visibleRows[it].role}) { i ->
                val row=visibleRows[i]
                // A growing Markdown row already tracks its own baseline. Fade the
                // row in once without a placement spring chasing every streamed line.
                val arrival=if(row.role=="助手" || row.body.startsWith("已补充 · "))Modifier.animateItem(fadeInSpec=tween(170),
                    placementSpec=null,fadeOutSpec=tween(135)) else Modifier
                Box(arrival){message(i,thoughtOwner(grouped.rows,i))}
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
            ActionIcon("down",uiString(R.string.chat_bottom)){toolDetails=null;follow=true}
        }
    }
        }
    if(useRail && available>0)key(thread){
        ChatRail(visibleRows,list,actions?.data,thread.orEmpty(),scene,bottomInset,phone?.usage,
            rail,bounds,scrollMotion,showTools){end->
            toolDetails=null
            follow=end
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
