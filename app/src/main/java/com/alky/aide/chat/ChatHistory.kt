package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable internal fun ChatHistory(prefs:SharedPreferences,transcript:String,dismiss:()->Unit,
    forkTurns:List<Pair<String,String>>,fork:(String)->Unit,compact:(()->Unit)?=null,
    clearArchive:(()->Unit)?=null,change:(String)->Unit){
    val current=prefs.getString("chatThread","first") ?: "first"
    val recent=remember(prefs,current,transcript){
        val chats=prefs.all.filterKeys {it.startsWith("thread.")}.mapKeys {it.key.removePrefix("thread.")}.mapValues {it.value.toString()}.toMutableMap()
        chats[current]=transcript
        chats.entries.sortedWith(compareByDescending<Map.Entry<String,String>>{it.key==current}
            .thenByDescending {prefs.getLong("seen."+it.key,0)}.thenBy {it.key})
    }
    fun select(id:String,text:String){
        if(id==current){dismiss();return}
        // A timed reply can arrive while the picker is already open.
        val latest=prefs.getString("thread.$id",text) ?: text
        val edit=prefs.edit().putString("thread.$current",transcript).putString("thread.$id",latest)
            .putString("chatThread",id).putString("chat",latest)
        if(!prefs.contains("seen.$current"))edit.putLong("seen.$current",System.currentTimeMillis()-1)
        edit.putLong("seen.$id",System.currentTimeMillis()).apply()
        change(latest);dismiss()
    }
    var choosingTurn by remember(current){mutableStateOf(false)}
    val history=rememberLazyListState()
    val compress=rememberCompactAction(compact,dismiss)
    PanelSwap(choosingTurn,Modifier.fillMaxSize(),direction={_,forking->if(forking)1 else -1},fixedSize=true){forking->
        LazyColumn(Modifier.fillMaxSize(),state=if(forking)rememberLazyListState() else history){
            if(forking){
                item {WorkspacePanelHeader("选择分支起点",null){ActionIcon("back","返回最近对话"){choosingTurn=false}}}
                items(forkTurns,key={it.first}){(id,question)->
                    Box(Modifier.animateItem()){ChatActionRow("graph",question){dismiss();fork(id)}}
                }
                return@LazyColumn
            }
            item {WorkspacePanelHeader("最近对话",null){ActionIcon("plus","新对话"){select(UUID.randomUUID().toString(),"")}}}

            items(recent,key={it.key}){(id,body)->
                val flowName=prefs.getString("workflow.name.$id",null)
                val title=flowName ?: body.lineSequence().firstOrNull {it.startsWith("你 · ")}?.removePrefix("你 · ")?.take(50) ?: "新对话"
                val last=body.lineSequence().filter {it.startsWith("你 · ") || it.startsWith("助手 · ")}.lastOrNull()
                    ?.substringAfter(" · ")?.trim()?.take(70)?.takeUnless {it==title}
                val summary=listOfNotNull("当前对话".takeIf {id==current},"工作流".takeIf {flowName!=null},last).joinToString(" · ").ifEmpty {null}
                Column(Modifier.fillMaxWidth().animateItem()){
                    ChatSwap(title to summary){(heading,preview)->
                        top.yukonga.miuix.kmp.basic.BasicComponent(title=heading,summary=preview,onClick={select(id,body)},
                            startAction={Box(Modifier.padding(end=10.dp)){Glyph(if(flowName==null)"chat" else "workflow",18)}},
                            endActions={androidx.compose.animation.AnimatedVisibility(id==current){Glyph("check",18)}})
                    }
                    PanelExpansion(id==current && forkTurns.isNotEmpty()){
                        ChatActionRow("graph","从此轮分支","选择已完成的轮次",opensPage=true){choosingTurn=true}
                    }
                    ChatSlot(Unit.takeIf {compact!=null && id==current}){
                        ChatActionRow("compact","压缩上下文","保留当前对话的原始消息",click=compress)
                    }
                }
            }
            if(clearArchive!=null)item {MenuRow("history","清除引擎存档","仅当前项目"){dismiss();clearArchive()}}
        }
    }
}
