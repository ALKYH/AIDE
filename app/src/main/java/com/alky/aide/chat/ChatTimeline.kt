package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.runtime.compositionLocalOf
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal val messageSeparator=Regex("\n\n(?=(?:你|助手|工具) · )")
// Quote role-looking paragraphs inside Markdown without changing historical turn offsets.
private val quotedRole=Regex("\n\n(?=\u2063*(?:你|助手|工具) · )")
private val storedRole=Regex("\n\n\u2063(?=\u2063*(?:你|助手|工具) · )")
internal fun encodeChatLine(text:String)=text.replace(quotedRole,"\n\n\u2063")
internal data class ChatLine(val offset:Int,val text:String)
internal fun chatLines(transcript:String):List<ChatLine>{
    if(transcript.isEmpty())return emptyList()
    var offset=0
    return transcript.split(messageSeparator).map { line->ChatLine(offset,line.replace(storedRole,"\n\n")).also {offset+=line.length+2} }
}
// Keep a compact preview for the tool inspector. Never retain source, patch bodies,
// arbitrary credentials, Python programs or dictated input as call arguments.
internal fun toolArguments(arguments:JSONObject):String{
    val fields=listOf("path","start","count","line","column","query","app","x","y","endX","endY","duration")
    return fields.filter {arguments.has(it) && !arguments.isNull(it)}.joinToString("\n"){key->
        "$key · "+arguments.optString(key).replace('\n',' ').take(240)
    }
}

internal class ChatTimeline(val prefs:SharedPreferences){
    fun savePlan(turn:String,steps:List<String>){
        val key="plan.$turn"
        val plan=steps.map {it.trim().take(320)}.filter {it.isNotBlank()}.take(32)
        if(plan.isEmpty())prefs.edit {remove(key)}
        else {
            val value=JSONArray(plan).toString()
            if(prefs.getString(key,null)!=value)prefs.edit {putString(key,value)}
        }
    }
    fun readPlan(turn:String):List<String>{
        val raw=prefs.getString("plan.$turn",null) ?: return emptyList()
        return runCatching {
            val values=JSONArray(raw)
            List(minOf(values.length(),32)){values.getString(it)}
        }.getOrDefault(emptyList())
    }
    val rows=ConversationRows()
    private val undoneThisSession=androidx.compose.runtime.mutableStateMapOf<String,Unit>()

    fun isUndone(id:String)=id in undoneThisSession || prefs.getBoolean("undone.$id",false)

    fun markUndone(id:String){
        prefs.edit {putBoolean("undone.$id",true)}
        undoneThisSession[id]=Unit
    }
    val thread:String get()=prefs.getString("chatThread","first") ?: "first"
    fun turnKey(offset:Int)="turn.$thread.$offset"
    fun openTurn(offset:Int,id:String){prefs.edit(commit=true){putString(turnKey(offset),id)}}
    private fun tool(id:String)=runCatching {JSONObject(prefs.getString("call.$id","{}")!!)}.getOrDefault(JSONObject())
    fun attachLog(id:String,file:java.io.File){
        val record=tool(id)
        if(record.optString("state")=="running")prefs.edit {putString("call.$id",record.put("log",file.path).toString())}
    }
    fun startCall(name:String,arguments:JSONObject,turn:String):String{
        val id=UUID.randomUUID().toString()
        val prompt=if(name==askUserTool)arguments.optString("question").trim().take(500) else ""
        val detail=prompt.ifEmpty {toolArguments(arguments)}
        val record=JSONObject().put("name",name).put("turn",turn).put("state","running")
            .put("start",System.currentTimeMillis()).put("arguments",detail)
            .put("detail",detail.ifBlank {"正在执行 $name"})
        if(prompt.isNotBlank())record.put("prompt",prompt)
        prefs.edit {putString("call.$id",record.toString())}
        return id
    }
    fun phoneProgress(id:String,progress:String){
        val record=tool(id)
        if(record.optString("name")==phoneTool && record.optString("state")=="running")
            prefs.edit {putString("call.$id",record.put("detail",progress).toString())}
    }
    fun finishCall(id:String,state:String,detail:String,tail:String=""){
        val record=tool(id)
        if(record.optString("state")!="running")return
        val summary=if(record.optString("name")=="list_files" && state=="ok")"已列出 "+detail.lineSequence().count {it.isNotBlank()}+" 个文件"
            else detail.lineSequence().firstOrNull {it.isNotBlank()}.orEmpty().take(180)
        if(tail.isNotEmpty())record.put("tail",tail.takeLast(8000))
        record.put("state",state).put("detail",detail.take(6000)).put("summary",summary).put("end",System.currentTimeMillis())
        prefs.edit {putString("call.$id",record.toString())}
    }
    fun interruptOrphans(){
        val saved=prefs.all
        val delegated=saved.filterKeys {it.startsWith("gradleCard.")}.values.toSet()
        saved.keys.filter {it.startsWith("call.") && it.removePrefix("call.") !in delegated}.forEach {key->finishCall(key.removePrefix("call."),"stopped","上一次执行已中断")}
    }
    fun finishJob(job:String,ok:Boolean,detail:String,tail:String=""){
        val key="gradleCard.$job"
        val id=prefs.getString(key,null) ?: return
        finishCall(id,if(ok)"ok" else "failed",detail,tail)
        tool(id).optString("log").takeIf {it.endsWith("/build-results/$job.log")}?.let {java.io.File(it).delete()}
        prefs.edit {remove(key);remove("pendingTurn."+tool(id).optString("turn"))}
    }
    fun trackJob(job:String,id:String){
        prefs.edit(commit=true){putString("gradleCard.$job",id);putString("pendingTurn."+tool(id).optString("turn"),job)}
    }
    fun forkTranscript(prefix:String):String {
        var withdrawn=false
        return chatLines(prefix).mapNotNull {(offset,line)->
            if(line.startsWith("你 · ")){
                val id=prefs.getString(turnKey(offset),null)
                withdrawn=id!=null && prefs.getBoolean("undone.$id",false)
            }
            if(withdrawn)null else encodeChatLine(line)
        }.joinToString("\n\n")
    }
    fun history(transcript:String):String {
        var withdrawn=false
        return buildString {
            for((offset,line) in chatLines(transcript)){
                if(line.startsWith("你 · ")){
                    val id=prefs.getString(turnKey(offset),null)
                    withdrawn=id!=null && prefs.getBoolean("undone.$id",false)
                }
                if(withdrawn)continue
                if(line.startsWith("工具 · @")){
                    val record=tool(line.removePrefix("工具 · @"))
                    appendLine("工具 · "+record.optString("name")+" · "+record.optString("detail").take(400))
                } else appendLine(line)
            }
        }.takeLast(12000)
    }
}
internal data class TimelineActions(val data:ChatTimeline,val busy:Boolean,val undo:(String)->Unit,
    val pendingCall:String?,val proposal:String,val decide:(Boolean)->Unit,
    val changes:suspend (String)->List<TurnChange>,val viewChange:(String,String)->Unit,val fork:((String)->Unit)?,
    val locate:(ReviewLocation)->Unit)
internal val LocalTimeline=compositionLocalOf<TimelineActions?> {null}
