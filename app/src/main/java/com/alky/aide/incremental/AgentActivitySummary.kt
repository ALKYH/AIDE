package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class ActivityCall(val label:String,val state:String)
private data class ActivityReport(val turn:String,val total:Int,val running:Int,val failed:Int,
    val stopped:Int,val recent:List<ActivityCall>)

private const val callMarker="\n\n工具 · @"

// The transcript supplies order and ownership. Receipts are never evidence of a file change.
private class ActivityReader(private val prefs:SharedPreferences){
    private var owner=""
    private var transcript:java.lang.ref.WeakReference<String>?=null
    private var offset=-1
    private val ids=mutableListOf<String>()
    private val finished=mutableMapOf<String,ActivityCall>()

    // Phone progress can update the same receipt many times without appending
    // a chat line. Reuse the current turn's IDs without retaining the transcript.
    private fun index(chat:String){
        if(transcript?.get()===chat)return
        transcript=java.lang.ref.WeakReference(chat)
        ids.clear()
        val last=chat.lastIndexOf("\n\n你 · ")
        offset=if(last>=0)last+2 else if(chat.startsWith("你 · "))0 else -1
        if(offset<0)return
        var marker=chat.indexOf(callMarker,offset)
        while(marker>=0){
            val start=marker+callMarker.length
            val end=start+36 // ChatTimeline.startCall uses a UUID.
            if(end<=chat.length && (end==chat.length || chat.startsWith("\n\n",end)))
                ids.add(chat.substring(start,end))
            marker=chat.indexOf(callMarker,start)
        }
    }

    fun read(liveTurn:String?):ActivityReport?{
        val thread=prefs.getString("chatThread","first") ?: "first"
        index(prefs.getString("chat",null) ?: return null)
        if(ids.isEmpty())return null
        val turn=prefs.getString("turn.$thread.$offset",null) ?: return null
        if(liveTurn!=null && turn!=liveTurn)return null
        if(owner!=turn){finished.clear();owner=turn}
        var total=0
        var running=0
        var failed=0
        var stopped=0
        val recent=mutableListOf<ActivityCall>()
        for(id in ids){
            val call=finished[id] ?: readCall(id,turn) ?: continue
            total++
            if(call.state=="running")running++ else {
                finished[id]=call
                if(call.state=="failed")failed++ else if(call.state!="ok")stopped++
            }
            if(recent.size==4)recent.removeAt(0)
            recent.add(call)
        }
        return if(total==0)null else ActivityReport(turn,total,running,failed,stopped,recent.asReversed())
    }

    private fun readCall(id:String,turn:String):ActivityCall?{
        val raw=prefs.getString("call.$id",null) ?: return null
        val record=runCatching {JSONObject(raw)}.getOrNull() ?: return null
        if(record.optString("turn")!=turn)return null
        val name=record.optString("name")
        val title=reviewTool(name)?.title?.let {chatLabel(it)} ?: workLabel("工具调用")
        // The path, if present, is always the first field in toolArguments. Never show
        // queries, terminal output, phone progress or free-form prompts here.
        val file=when(name){
            "read_file","read_lines","write_file","replace_at","inspect_asset","create_document"->
                record.optString("arguments").substringBefore('\n').takeIf {it.startsWith("path · ")}
                    ?.substringAfter("path · ")?.substringAfterLast('/')?.substringAfterLast('\\')
                    ?.takeIf {it.isNotBlank() && '?' !in it && '#' !in it}
            else->null
        }
        return ActivityCall(if(file==null)title else "$title · $file",record.optString("state"))
    }
}

@Composable internal fun AgentActivitySummary(journal:DeviceJournal,liveTurn:String?,divider:Boolean=false){
    val prefs=journal.files.ws.preferences
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val active=LocalPanelActive.current
    val report by produceState<ActivityReport?>(null,prefs,liveTurn,lifecycle,active){
        if(!active)return@produceState
        val changes=Channel<Unit>(Channel.CONFLATED)
        val reader=ActivityReader(prefs)
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,key->
            if(key==null || key=="chatThread" || key=="chat" || key.startsWith("turn.") || key.startsWith("call."))
                changes.trySend(Unit)
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
            prefs.registerOnSharedPreferenceChangeListener(listener)
            try {
                changes.trySend(Unit)
                for(signal in changes){
                    value=withContext(Dispatchers.Default){reader.read(liveTurn)}
                    delay(100) // Coalesce parallel calls and phone progress. No idle polling.
                }
            }finally {
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
            }
        }
    }
    ChatSlot(report){activity->
        var open by remember(activity.turn){mutableStateOf(false)}
        val touch=LocalTouch.current
        val colors=MiuixTheme.colorScheme
        val angle=animateFloatAsState(if(open)180f else 0f,panelSpring(),label="工具活动")
        val summary=listOfNotNull(
            activity.running.takeIf {it>0}?.let {uiString(R.string.work_running, it)},
            activity.failed.takeIf {it>0}?.let {uiString(R.string.work_failed, it)},
            activity.stopped.takeIf {it>0}?.let {uiString(R.string.work_stopped, it)}
        ).joinToString(" · ").ifEmpty {uiString(R.string.work_completed)}
        Column(Modifier.fillMaxWidth()){
            if(divider)androidx.compose.material3.HorizontalDivider(Modifier.padding(start=50.dp,end=16.dp),
                color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.38f))
            BasicComponent(
                modifier=Modifier.semantics {stateDescription=if(open)uiString(R.string.work_expanded) else uiString(R.string.work_collapsed_state)},
                insideMargin=PaddingValues(start=12.dp,end=16.dp,top=9.dp,bottom=9.dp),
                startAction={WorkspaceIcon("tools",Modifier.padding(end=10.dp),compact=true)},
                endActions={Box(Modifier.padding(start=8.dp).graphicsLayer {rotationZ=angle.value}){
                    Glyph("down",16,tint=colors.onSurfaceVariantSummary)
                }},
                onClick={open=!open;touch?.play(if(open)TouchCue.Open else TouchCue.Close)}
            ){
                Column(Modifier.fillMaxWidth()){
                    Text(uiString(R.string.work_tool_call_count, activity.total),style=workspaceBody(),color=colors.onSurface,maxLines=1)
                    Text(summary,style=workspaceMeta(),color=when {
                        activity.failed>0->MaterialTheme.colorScheme.error
                        activity.running>0->colors.primary
                        else->colors.onSurfaceVariantSummary
                    },maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            PanelExpansion(open){
                Column(Modifier.padding(start=50.dp,end=16.dp,bottom=8.dp)){
                    if(activity.total>activity.recent.size)
                        Text(uiString(R.string.work_last_4_calls),style=workspaceMeta(),color=colors.onSurfaceVariantSummary)
                    activity.recent.forEach {call->
                        Row(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(call.label,Modifier.weight(1f),style=workspaceMeta(),color=colors.onSurface,
                                maxLines=1,overflow=TextOverflow.Ellipsis)
                            val status=when(call.state){
                                "running"->uiString(R.string.work_running_state)
                                "ok"->uiString(R.string.work_completed)
                                "failed"->uiString(R.string.work_failed_state)
                                else->uiString(R.string.work_stopped_state)
                            }
                            WorkspaceBadge(status,tint=when(call.state){
                                "running"->colors.primary
                                "failed"->MaterialTheme.colorScheme.error
                                else->colors.onSurfaceVariantSummary
                            })
                        }
                    }
                }
            }
        }
    }
}
