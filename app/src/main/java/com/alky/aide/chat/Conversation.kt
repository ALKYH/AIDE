package com.alky.aide

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextOverflow
import androidx.activity.compose.LocalActivity
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import org.json.JSONObject
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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

@Composable fun Conversation(transcript:String,showTools:Boolean=true,recent:Boolean=false,modifier:Modifier=Modifier) {
    val actions=LocalTimeline.current
    val touch=LocalTouch.current
    val cache=actions?.data?.rows ?: remember {ConversationRows()}
    val rows=remember(cache,transcript,recent){cache.read(transcript,recent)}
    val thread=actions?.data?.thread
    val marker=LocalReplyReveal.current
    val stream=marker?.takeIf {it.live && it.thread==thread && it.offset>=transcript.length}
    val draft=stream?.partial?.collectAsState()
    val hasDraft by remember(draft){derivedStateOf {!draft?.value.isNullOrEmpty()}}
    val visibleRows=remember(rows,stream,hasDraft){
        val ordered=rows.asReversed()
        if(stream==null || !hasDraft)ordered else ordered+ConversationRow(stream.offset,"助手","",null)
    }
    val list=rememberLazyListState(initialFirstVisibleItemIndex=visibleRows.lastIndex.coerceAtLeast(0))
    val renderer=rememberChatMarkdown()
    var follow by rememberSaveable(thread){mutableStateOf(true)}
    LaunchedEffect(list,thread){
        var wasMoving=false
        snapshotFlow {list.isScrollInProgress to list.canScrollForward}.collect {(moving,canAdvance)->
            if(moving || wasMoving)follow=!canAdvance
            wasMoving=moving
        }
    }
    // Anchor history from the top. A growing last reply cannot move a paragraph being read.
    // Follow actual measured text, including tables and asynchronous image layout.
    LaunchedEffect(list,thread){
        snapshotFlow {
            val layout=list.layoutInfo
            val last=layout.visibleItemsInfo.lastOrNull()
            val index=layout.totalItemsCount-1
            if(!follow || list.isScrollInProgress || last==null || index<0) null
            else index to if(last.index<index)null else
                (last.offset+last.size-layout.viewportEndOffset).coerceAtLeast(0)
        }.collect {target->
            if(target!=null){
                val (index,distance)=target
                if(distance==null)list.requestScrollToItem(index)
                else if(distance>0)list.dispatchRawDelta(distance.toFloat())
            }
        }
    }
    Box(modifier){
    LazyColumn(Modifier.fillMaxSize(),state=list){
        items(visibleRows,key={it.offset},contentType={it.role}){row->
            val (offset,role,body,undoOffset)=row
            Column {
                when(role) {
                    "你" -> Row(Modifier.fillMaxWidth().padding(start=38.dp,top=12.dp,bottom=8.dp),horizontalArrangement=Arrangement.End){
                        Surface(shape=RoundedCornerShape(19.dp,19.dp,5.dp,19.dp),color=MaterialTheme.colorScheme.secondaryContainer){
                            Box(Modifier.padding(horizontal=14.dp,vertical=10.dp)){AssistantReply(body,renderer)}
                        }
                    }
                    "工具" -> if(body.startsWith("@") && actions!=null) {
                        if(showTools || actions.pendingCall==body.drop(1))key(body){ToolActivityCard(body.drop(1),actions)}
                    } else if(showTools) {
                        var expanded by rememberSaveable(body){mutableStateOf(false)}
                        Column(Modifier.fillMaxWidth().clickable {touch?.play(if(expanded)TouchCue.Close else TouchCue.Open);expanded=!expanded}.padding(vertical=6.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically){Glyph("term",15);Text("  "+body.substringBefore(" · "),style=MaterialTheme.typography.labelMedium);Glyph(if(expanded)"down" else "right",14)}
                            if(expanded)SelectionContainer {Text(body.substringAfter(" · "),style=MaterialTheme.typography.bodySmall)}
                        }
                    }
                    else -> Column(Modifier.fillMaxWidth().padding(vertical=10.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){Glyph("chat",16,tint=MaterialTheme.colorScheme.primary);Text("  AIDE",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)}
                        val content=if(stream?.offset==offset)draft?.value.orEmpty() else body
                        if(content.isNotEmpty())AssistantReply(content,renderer,marker?.takeIf {it.offset==offset})
                    }
                }
                val id=if(actions!=null && undoOffset!=null)actions.data.prefs.getString(actions.data.turnKey(undoOffset),null) else null
                if(actions!=null && id!=null){
                    val undone=actions.data.prefs.getBoolean("undone.$id",false)
                    val pendingJob by pref(actions.data.prefs,"pendingTurn.$id","")
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                        TextButton({actions.undo(id)},enabled=!undone && !actions.busy && pendingJob.isBlank()){Text(if(undone)"本轮已撤销" else "撤销本轮")}
                    }
                }
            }
        }
    }
    if(!follow)Box(Modifier.align(Alignment.BottomEnd).padding(6.dp)){
        WorkbenchButton({follow=true},emphasis=WorkbenchEmphasis.Secondary){
            Glyph("down",15);Text("回到最新")
        }
    }
    }
}

@Composable private fun ToolActivityCard(id:String,actions:TimelineActions){
    val touch=LocalTouch.current
    val raw by pref(actions.data.prefs,"call.$id","{}")
    val record=remember(raw){JSONObject(raw)}
    val state=record.optString("state")
    val delivery by pref(actions.data.prefs,"delivery.$id","")
    val detail=listOf(record.optString("detail"),delivery).filter {it.isNotBlank()}.joinToString("\n")
    val running=state=="running"
    val pending=actions.pendingCall==id
    var expanded by rememberSaveable(id){mutableStateOf(running)}
    var observedRunning by remember(id){mutableStateOf(running)}
    val log=record.optString("log")
    val lifecycle=(LocalActivity.current as ComponentActivity).lifecycle
    val progress by produceState("",running,expanded,log,lifecycle){
        if(!expanded || log.isEmpty() || (!running && record.optString("tail").isNotEmpty()))return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
            do{
                val tail=withContext(Dispatchers.IO){
                    runCatching {readLogTail(java.io.File(log),24*1024)}.getOrDefault("")
                }
                if(running || tail.isNotEmpty())value=tail
                if(running)delay(450)
            }while(running)
        }
    }
    val flash=remember(id){Animatable(0f)}
    LaunchedEffect(state){
        if(running){expanded=true;observedRunning=true}
        else if(observedRunning || System.currentTimeMillis()-record.optLong("end") in 0..750){
            observedRunning=false
            expanded=true
            flash.animateTo(.20f,tween(150));flash.animateTo(0f,tween(340));expanded=false
        }
    }
    val label=when(state){"running"->if(pending)"待确认" else "执行中";"ok"->"完成";"failed"->"失败";else->"已停止"}
    val colors=MaterialTheme.colorScheme
    val accent=when(state){"ok"->Color(0xff429b69);"failed"->colors.error;else->colors.outline}
    Surface(Modifier.fillMaxWidth().padding(vertical=4.dp),shape=RoundedCornerShape(16.dp),
        color=lerp(colors.surfaceContainerLow,accent,flash.value)) {
        Column(Modifier.animateContentSize(panelSpring()).padding(horizontal=12.dp,vertical=6.dp)){
            Row(Modifier.fillMaxWidth().clickable {touch?.play(if(expanded)TouchCue.Close else TouchCue.Open);expanded=!expanded}.heightIn(min=42.dp),verticalAlignment=Alignment.CenterVertically){
                Glyph("term",17);Text(record.optString("name"),Modifier.weight(1f).padding(start=8.dp),style=MaterialTheme.typography.labelLarge)
                Text(label,style=MaterialTheme.typography.labelSmall);Glyph(if(expanded)"down" else "right",16)
            }
            if(expanded || pending){
                if(running)LinearProgressIndicator(Modifier.fillMaxWidth())
                val output=if(pending)actions.proposal else listOf(detail,if(running)progress else record.optString("tail").ifEmpty {progress}).filter {it.isNotBlank()}.distinct().joinToString("\n")
                val maxHeight=(androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp*.23f).coerceIn(96f,196f).dp
                key(pending){FollowingLog(output,Modifier.fillMaxWidth().heightIn(max=maxHeight),followInitially=running && !pending)}
                if(pending)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                    WorkbenchButton({actions.decide(false)},emphasis=WorkbenchEmphasis.Secondary){Text("拒绝")};WorkbenchButton({actions.decide(true)},emphasis=WorkbenchEmphasis.Primary){Text("确认")}
                }
            }else Text(record.optString("summary",detail.lineSequence().firstOrNull {it.isNotBlank()}.orEmpty()),maxLines=1,overflow=TextOverflow.Ellipsis,
                style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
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
