package com.alky.aide

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextOverflow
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

private data class ConversationRow(val offset:Int,val role:String,val body:String,val undoOffset:Int?)

@Composable fun Conversation(transcript:String,showTools:Boolean=true,recent:Boolean=false,modifier:Modifier=Modifier) {
    val actions=LocalTimeline.current
    val touch=LocalTouch.current
    val rows=remember(transcript,recent){
        val messages=chatLines(transcript)
        val first=if(recent)messages.indexOfLast {it.text.startsWith("你 · ")}.coerceAtLeast(0) else 0
        var turn:Int?=null
        (first until messages.size).map {index->
            val (offset,message)=messages[index]
            val role=message.substringBefore(" · ")
            if(role=="你")turn=offset
            val lastInTurn=index==messages.lastIndex || messages[index+1].text.startsWith("你 · ")
            ConversationRow(offset,role,message.substringAfter(" · ",message),if(lastInTurn)turn else null)
        }.asReversed()
    }
    val thread=actions?.data?.thread
    val list=rememberLazyListState()
    LaunchedEffect(transcript,thread){if(rows.isNotEmpty())list.scrollToItem(0)}
    LazyColumn(modifier,state=list,reverseLayout=true,verticalArrangement=Arrangement.Top){
        items(rows,key={it.offset},contentType={it.role}){row->
            val (offset,role,body,undoOffset)=row
            Column {
                when(role) {
                    "你" -> Row(Modifier.fillMaxWidth().padding(start=38.dp,top=12.dp,bottom=8.dp),horizontalArrangement=Arrangement.End){
                        Surface(shape=RoundedCornerShape(19.dp,19.dp,5.dp,19.dp),color=MaterialTheme.colorScheme.secondaryContainer){
                            SelectionContainer {Text(body,Modifier.padding(horizontal=14.dp,vertical=10.dp))}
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
                        AssistantReply(body,offset)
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
    val log=record.optString("log")
    val progress by produceState("",running,expanded,log){
        if(!running || !expanded || log.isEmpty())return@produceState
        while(true){
            value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                runCatching {java.io.RandomAccessFile(log,"r").use {reader->
                    val n=minOf(reader.length(),4096).toInt();reader.seek(reader.length()-n)
                    ByteArray(n).also(reader::readFully).toString(Charsets.UTF_8).trim().lines().takeLast(5).joinToString("\n")
                }}.getOrDefault("")
            }
            delay(900)
        }
    }
    val flash=remember(id){Animatable(0f)}
    LaunchedEffect(state){
        if(running)expanded=true
        else if(System.currentTimeMillis()-record.optLong("end") in 0..1200){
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
                SelectionContainer {Text(if(pending)actions.proposal else if(running && progress.isNotBlank()) progress else detail,
                    Modifier.fillMaxWidth().heightIn(min=if(running)48.dp else 0.dp,max=144.dp).verticalScroll(rememberScrollState()).padding(vertical=6.dp),
                    style=MaterialTheme.typography.bodySmall)}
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
