package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.delay

internal fun conversationAge(last:Long,now:Long):String {
    if(last<=0L)return ""
    val minutes=(now-last).coerceAtLeast(0L)/60_000
    return when {
        minutes<1->uiString(R.string.aide_now)
        minutes<60->uiString(R.string.aide_mins,minutes)
        minutes<1440->uiString(R.string.aide_hours,minutes/60)
        else->uiString(R.string.aide_days,minutes/1440)
    }
}

@Composable internal fun ChatHistory(prefs:SharedPreferences,transcript:String,dismiss:()->Unit,
    forkTurns:List<Pair<String,String>>,fork:(String)->Unit,compact:(()->Unit)?=null,
    clearArchive:(()->Unit)?=null,change:(String)->Unit){
    val current=prefs.getString("chatThread","first") ?: "first"
    var revision by remember(prefs){mutableIntStateOf(0)}
    DisposableEffect(prefs){
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,key->
            if(key==null || key.startsWith("thread.") || key.startsWith("seen.") || key.startsWith("workflow.name."))revision++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    val now by produceState(System.currentTimeMillis()){
        while(true){ delay(30_000);value=System.currentTimeMillis() }
    }
    val recent=remember(prefs,current,transcript,revision){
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
        // Opening a conversation must not change its last message time.
        edit.apply()
        change(latest);dismiss()
    }
    var choosingTurn by remember(current){mutableStateOf(false)}
    val history=rememberLazyListState()
    val compress=rememberCompactAction(compact,dismiss)
    PanelSwap(choosingTurn,Modifier.fillMaxSize(),direction={_,forking->if(forking)1 else -1},fixedSize=true){forking->
        Column(Modifier.fillMaxSize()){
            if(forking)WorkspacePanelHeader(uiString(R.string.chat_fork_point),null){
                ActionIcon("back",uiString(R.string.chat_recent_back)){choosingTurn=false}
            } else WorkspacePanelHeader(uiString(R.string.chat_recent),null){
                ActionIcon("plus",uiString(R.string.chat_start)){select(UUID.randomUUID().toString(),"")}
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f),state=if(forking)rememberLazyListState() else history){
                if(forking){
                    items(forkTurns,key={it.first}){(id,question)->
                        Box(Modifier.animateItem()){ChatActionRow("graph",question){dismiss();fork(id)}}
                    }
                    return@LazyColumn
                }

                items(recent,key={it.key}){(id,body)->
                    val flowName=prefs.getString("workflow.name.$id",null)
                    val metadata=remember(body){
                        val title=body.lineSequence().firstOrNull {it.startsWith("你 · ")}?.removePrefix("你 · ")?.take(50)
                        val preview=body.lineSequence().lastOrNull {it.startsWith("你 · ") || it.startsWith("助手 · ")}
                            ?.substringAfter(" · ")?.trim()?.take(70)
                        title to preview
                    }
                    val title=flowName ?: metadata.first ?: uiString(R.string.aide_empty_chat)
                    val last=metadata.second?.takeUnless {it==title}
                    val summary=listOfNotNull(uiString(R.string.chat_current).takeIf {id==current},
                        uiString(R.string.chat_workflow).takeIf {flowName!=null},last).joinToString(" · ").ifEmpty {null}
                    val age=conversationAge(prefs.getLong("seen.$id",0L),now)
                    Box(Modifier.fillMaxWidth().animateItem()){
                        top.yukonga.miuix.kmp.basic.BasicComponent(title=title,summary=summary,onClick={select(id,body)},
                            startAction={Box(Modifier.padding(end=10.dp)){Glyph(if(flowName==null)"chat" else "workflow",18)}},
                            endActions={
                                if(age.isNotEmpty())Text(age,style=MaterialTheme.typography.labelSmall,
                                    color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
                                if(id==current && (forkTurns.isNotEmpty() || compact!=null))Box {
                                    var options by remember(id){mutableStateOf(false)}
                                    ActionIcon("more",uiString(R.string.aide_thread_options)){options=true}
                                    WorkbenchMenu(options,{options=false},buildList {
                                        if(forkTurns.isNotEmpty())add(WorkbenchChoice(uiString(R.string.chat_fork)){choosingTurn=true})
                                        if(compact!=null)add(WorkbenchChoice(uiString(R.string.chat_compact)){compress()})
                                    },alignEnd=true)
                                }
                            })
                    }
                }
                if(clearArchive!=null)item {MenuRow("history",uiString(R.string.chat_clear_archive),uiString(R.string.chat_project_only)){dismiss();clearArchive()}}
            }
        }
    }
}
