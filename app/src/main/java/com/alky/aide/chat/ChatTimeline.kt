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

private val searchHit=Regex("""^[^\n]+:\d+:\d+  """)

// Derive once from the actual receipt, before the persisted detail is capped.
// Never count a partial listing as the total number of files on the device.
internal fun readReceiptSummary(name:String,arguments:String,output:String):String? {
    val prefix=when(name){
        "list_files"->""
        "list_root","read_lines"->"path · "
        "search_source"->"query · "
        else->return null
    }
    if(!arguments.startsWith(prefix))return null
    val target=if(prefix.isEmpty())"" else " · "+arguments.substringBefore('\n').removePrefix(prefix)
    if(name=="search_source" && !searchHit.containsMatchIn(output))return null
    if(name=="read_lines" && output.isNotEmpty() && !output.first().isDigit())return null
    if(name=="list_root" && (output.length>=16000 || output.endsWith("…（仅显示前 48 KiB）")))return "部分目录条目$target"
    if(name=="read_lines" && output.length>=32000)return "部分行内容$target"
    if(name=="list_files" && (output.length>=32000 || output.endsWith("\n…")))return "已列出部分文件"
    var count=0
    var start=0
    while(start<output.length){
        val end=output.indexOf('\n',start)
        if(end!=start)count++
        if(end<0)break
        start=end+1
    }
    return when(name){
        "list_files"->"已列出 $count 个文件"
        "list_root"->"$count 项$target"
        "read_lines"->"$count 行$target"
        else->"返回 $count 处匹配$target"
    }
}

// A one-project handoff. Never reuse a live ChatTimeline: it also owns
// approvals, pending tool arrivals, undo state and animation state.
internal class TranscriptSnapshot(
    private val owner:SharedPreferences,private val thread:String,private val text:String,
    val rows:ConversationRows,val groups:TimelineGroups,val rail:RailSnapshot?,val footprints:ReplyFootprints
) {
    fun matches(store:SharedPreferences)=store===owner &&
        thread==store.getString("chatThread","first") && text===store.getString("chat",null)
}

internal class ChatTimeline(val prefs:SharedPreferences, private val fixedThread:String?=null,
    snapshot:TranscriptSnapshot?=null){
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
    val rows:ConversationRows
    val groups:TimelineGroups
    val footprints:ReplyFootprints
    var rail:RailSnapshot?=null
    init {
        val cached=snapshot?.takeIf {fixedThread==null && it.matches(prefs)}
        rows=cached?.rows ?: ConversationRows()
        groups=cached?.groups ?: TimelineGroups()
        rail=cached?.rail
        footprints=cached?.footprints ?: ReplyFootprints()
    }
    fun snapshot():TranscriptSnapshot?{
        val text=prefs.getString("chat",null) ?: return null
        val parsed=rows.snapshot(text) ?: return null
        return TranscriptSnapshot(prefs,thread,text,parsed,groups.snapshot(),rail,footprints.snapshot())
    }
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
        optLong("start"),optBoolean("familyBatch"),has("prelude"),optString("state"))
    // A background worker or a different timeline can finish the call while
    // this deck is off screen. Terminal records never transition back to running.
    fun refreshToolState(id:String):String {
        val cached=toolKind(id)
        if(cached.state!="running")return cached.state
        val state=tool(id).optString("state")
        if(state!=cached.state)kinds[id]=cached.copy(state=state)
        return state
    }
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
    fun finishCall(id:String,state:String,detail:String,tail:String="",schemeId:String?=null,flowId:String?=null){
        ToolRegistry.finish(id,state)
        val record=tool(id)
        if(record.optString("state")!="running")return
        if(flowId!=null && state=="ok")record.put("flowId",flowId)
        if(schemeId!=null && state=="ok")record.put("schemeId",schemeId)
        val output=if(record.optString("name")==phoneTool)record.phoneOutput(detail) else detail
        val brief=if(state=="ok")readReceiptSummary(record.optString("name"),record.optString("arguments"),output) else null
        val summary=brief ?: output.lineSequence().firstOrNull {it.isNotBlank()}.orEmpty().take(180)
        if(tail.isNotEmpty())record.put("tail",tail.takeLast(8000))
        record.put("state",state).put("detail",output.take(6000)).put("summary",summary).put("end",System.currentTimeMillis())
        kinds[id]?.let {kinds[id]=it.copy(state=state)}
        prefs.edit {putString("call.$id",record.toString())}
    }
    fun interruptOrphans(){
        val saved=prefs.all
        val delegated=saved.filterKeys {it.startsWith("gradleCard.")}.values.toSet()+PhoneOverlayCall.activeCard
        for((key,value) in saved){
            if(!key.startsWith("call.") || value !is String || "running" !in value)continue
            val id=key.removePrefix("call.")
            if(id !in delegated)finishCall(id,"stopped","上一次执行已中断")
        }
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
