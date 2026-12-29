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
    return transcript.split(messageSeparator).map { line->ChatLine(offset,
        if('\u2063' in line)line.replace(storedRole,"\n\n") else line).also {offset+=line.length+2} }
}
// Keep a compact preview for the tool inspector. Never retain source, patch bodies,
// arbitrary credentials, Python programs or dictated input as call arguments.
internal fun toolArguments(arguments:JSONObject):String{
    val fields=listOf("path","start","count","line","column","query","app","x","y","endX","endY","duration")
    return fields.filter {arguments.has(it) && !arguments.isNull(it)}.joinToString("\n"){key->
        "$key · "+arguments.optString(key).replace('\n',' ').take(240)
    }
}

internal class ChatTimeline(val prefs:SharedPreferences, private val fixedThread:String?=null){
    val changeRevision=androidx.compose.runtime.mutableIntStateOf(0)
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
    val usageEpoch=androidx.compose.runtime.mutableIntStateOf(0)
    fun saveUsage(turn:String,usage:TurnUsage){
        prefs.edit {putString("tokens.$turn",usage.encode())}
        usageEpoch.intValue++
    }
    fun readUsage(thread:String,offset:Int):TurnUsage? {
        val id=prefs.getString("turn.$thread.$offset",null) ?: return null
        return TurnUsage.decode(prefs.getString("tokens.$id",null))
    }
    val rows=ConversationRows()
    val groups=TimelineGroups()
    val sendMotion=SendMotion()
    val thinking=androidx.compose.runtime.mutableStateOf<TurnSummary?>(null)
    fun finishSummary(summary:TurnSummary){
        val value=summary.flush()
        if(value.isNotBlank())prefs.edit {
            putString("summary."+summary.turn,value)
            val parts=summary.parts.value
            if(parts.any {it.progress})putString("summaryParts."+summary.turn,encodeParts(parts))
        }
        if(thinking.value===summary)thinking.value=null
    }
    private val undoneThisSession=androidx.compose.runtime.mutableStateMapOf<String,Unit>()

    fun isUndone(id:String)=id in undoneThisSession || prefs.getBoolean("undone.$id",false)

    fun markUndone(id:String){
        // The raw transcript is retained on undo, so a text hash alone is not enough.
        clearCompression(id)
        undoneThisSession[id]=Unit
    }
    val thread:String get()=fixedThread ?: prefs.getString("chatThread","first") ?: "first"
    fun turnKey(offset:Int)="turn.$thread.$offset"
    fun openTurn(offset:Int,id:String){prefs.edit(commit=true){putString(turnKey(offset),id)}}
    private fun tool(id:String)=runCatching {JSONObject(prefs.getString("call.$id","{}")!!)}.getOrDefault(JSONObject())
    fun attachLog(id:String,file:java.io.File){
        val record=tool(id)
        if(record.optString("state")=="running")prefs.edit {putString("call.$id",record.put("log",file.path).toString())}
    }
    private val kinds=mutableMapOf<String,ToolKind>()
    fun toolKind(id:String):ToolKind=kinds.getOrPut(id){tool(id).kind()}
    private fun JSONObject.kind()=ToolKind(optString("turn"),toolFamily(optString("name")),optString("batch"),
        optLong("start"),optBoolean("familyBatch"),has("prelude"))
    fun prelude(id:String):List<SummaryPart> = if(toolKind(id).hasPrelude)
        decodeParts(tool(id).optString("prelude")) else emptyList()
    fun preludeTime(id:String):Long=arrivals[id]?.created ?: 0L
    // A single call may be reparented into a batch on its first frame.
    // Carry its progress across compositions, never replay persisted history.
    class Arrival(val created:Long=System.nanoTime(),var progress:Float=0f)
    private val arrivals=linkedMapOf<String,Arrival>()
    fun arrival(id:String):Arrival?=arrivals[id]?.takeIf {
        it.progress<1f && System.nanoTime()-it.created<12_000_000_000L
    }
    fun seen(id:String)=arrivals[id]?.let {it.progress>0f} ?: true
    fun startCall(name:String,arguments:JSONObject,turn:String,batch:String?=null,familyBatch:Boolean=false):String{
        val id=UUID.randomUUID().toString()
        if(arrivals.size>=64)arrivals.remove(arrivals.keys.first())
        arrivals[id]=Arrival()
        val prompt=if(name==askUserTool)arguments.optString("question").trim().take(500) else ""
        val detail=if(name==phoneTool)phoneToolArguments(arguments) else prompt.ifEmpty {toolArguments(arguments)}
        val record=JSONObject().put("name",name).put("turn",turn).put("state","running")
            .put("start",System.currentTimeMillis()).put("arguments",detail)
            .put("detail",detail.ifBlank {if(name==phoneTool)phonePreparing else "正在执行 $name"})
        thinking.value?.takeIf {it.turn==turn}?.takePrelude()?.takeIf {it.isNotEmpty()}?.let {
            record.put("prelude",encodeParts(it))
        }
        if(prompt.isNotBlank())record.put("prompt",prompt)
        if(batch!=null)record.put("batch",batch)
        if(familyBatch)record.put("familyBatch",true)
        kinds[id]=record.kind()
        prefs.edit {putString("call.$id",record.toString())}
        return id
    }
    fun phoneProgress(id:String,progress:String){
        val record=tool(id)
        if(record.appendPhoneProgress(progress))prefs.edit {putString("call.$id",record.toString())}
    }
    fun finishCall(id:String,state:String,detail:String,tail:String="",schemeId:String?=null){
        val record=tool(id)
        if(record.optString("state")!="running")return
        if(schemeId!=null && state=="ok")record.put("schemeId",schemeId)
        val output=if(record.optString("name")==phoneTool)record.phoneOutput(detail) else detail
        val summary=if(record.optString("name")=="list_files" && state=="ok")"已列出 "+output.lineSequence().count {it.isNotBlank()}+" 个文件"
            else output.lineSequence().firstOrNull {it.isNotBlank()}.orEmpty().take(180)
        if(tail.isNotEmpty())record.put("tail",tail.takeLast(8000))
        record.put("state",state).put("detail",output.take(6000)).put("summary",summary).put("end",System.currentTimeMillis())
        prefs.edit {putString("call.$id",record.toString())}
    }
    fun interruptOrphans(){
        val saved=prefs.all
        val delegated=saved.filterKeys {it.startsWith("gradleCard.")}.values.toSet()+PhoneOverlayCall.activeCard
        saved.keys.filter {it.startsWith("call.") && it.removePrefix("call.") !in delegated}.forEach {key->finishCall(key.removePrefix("call."),"stopped","上一次执行已中断")}
    }
    // Direct device calls used to append a second, identical assistant message.
    // Never suppress a parent's own follow-up or infer duplication from the title.
    fun phoneEcho(id:String,body:String):Boolean {
        if(toolKind(id).family!=toolFamily(phoneTool))return false
        val record=tool(id)
        return record.optString("name")==phoneTool && record.optString("detail")=="助手 · "+body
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
    // The unmodified projection remains the Codex binding fingerprint. Model-only
    // summaries must not change the identity of an existing remote thread.
    fun history(transcript:String, limit:Int=12000):String =
        historyParts(transcript,limit).joinToString("") {it.text}

    @Volatile internal var compressionProof:HistoryProof?=null
    internal fun historyParts(transcript:String,limit:Int,from:Int=0,source:ConversationRows=rows,
        owner:String=thread):List<HistoryPart> {
        // At the newest end of each turn undoOffset identifies its owner.
        // Stop before reading tool JSON for turns outside the context window.
        val chunks=ArrayList<HistoryPart>()
        var remaining=limit.coerceIn(1,48000)
        var withdrawn=false
        for(row in source.read(transcript,false)){
            if(row.offset<from)break
            row.undoOffset?.let {offset->
                val id=prefs.getString("turn.$owner.$offset",null)
                withdrawn=id!=null && prefs.getBoolean("undone.$id",false)
            }
            if(withdrawn){
                if(row.role=="你")withdrawn=false
                continue
            }
            val line=when{
                row.role=="工具" && row.body.startsWith("已补充 · ")->"用户补充 · "+row.body.removePrefix("已补充 · ")
                row.role=="工具" && row.body.startsWith('@')->{
                    val record=tool(row.body.drop(1))
                    "工具 · "+record.optString("name")+" · "+record.optString("detail").take(400)
                }
                row.offset==0 && !transcript.startsWith(row.role+" · ")->row.body
                else->row.role+" · "+row.body
            }
            chunks.add(HistoryPart(row.offset,row.role,line.takeLast(remaining-1)+"\n"))
            remaining-=chunks.last().text.length
            if(remaining==0)break
        }
        return chunks.asReversed()
    }
}
internal data class TimelineActions(val data:ChatTimeline,val busy:Boolean,val undo:(String)->Unit,
    val pendingCall:String?,val proposal:String,val decide:(Boolean)->Unit,
    val changes:suspend (String)->List<TurnChange>,val viewChange:(String,String)->Unit,val fork:((String)->Unit)?,
    val locate:(ReviewLocation)->Unit)
internal val LocalTimeline=compositionLocalOf<TimelineActions?> {null}
