package com.alky.aide

import com.alky.aide.engine.TaskStage

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal val LocalReviewGate=staticCompositionLocalOf<ToolReviewGate?> {null}

@Composable internal fun ReviewHost(ws:Workspace,content:@Composable ()->Unit){
    val gate=remember(ws){ToolReviewGate(ws.context.getSharedPreferences("studio",android.content.Context.MODE_PRIVATE))}
    CompositionLocalProvider(LocalReviewGate provides gate){
        Box(Modifier.fillMaxSize()){
            content()
            ToolReviewDialog(gate)
        }
    }
}

internal enum class ReviewOutcome(val label:String){
    Auto("自动审批"), Full("完全访问"), Allowed("规则允许"), Approved("单次允许"), Conversation("对话内允许"), Blocked("规则拦截"), Rejected("手动拒绝"), Cancelled("已取消")
}

internal data class ReviewEntry(val timestamp:Long,val id:String,val outcome:ReviewOutcome){
    companion object {
        const val key="toolReview.audit.v1"
        const val limit=60
        fun entries(raw:String):List<ReviewEntry> = runCatching {
            val row=JSONArray(raw)
            List(minOf(row.length(),limit)){i->
                val item=row.getJSONArray(i)
                ReviewEntry(item.getLong(0),item.getString(1),ReviewOutcome.valueOf(item.getString(2)))
            }
        }.getOrDefault(emptyList())

        // No arguments, project names, paths, generated output or unrecognised tool names in storage.
        fun prepend(previous:String,name:String,outcome:ReviewOutcome):String {
            val known=reviewTool(name)?.id ?: "unknown"
            val next=JSONArray().put(JSONArray().put(System.currentTimeMillis()).put(known).put(outcome.name))
            entries(previous).take(limit-1).forEach {
                next.put(JSONArray().put(it.timestamp).put(it.id).put(it.outcome.name))
            }
            return next.toString()
        }
    }
}

// A fresh object belongs to one open conversation and permission configuration.
// No grants are serialized or shared with a manual terminal or device session.
internal class ConversationGrants {
    private val allowed=mutableStateMapOf<GrantScope,ToolReviewPolicy>()
    var revision=0
        private set
    var active=true
        private set
    val scopes get()=allowed.keys.sortedWith(compareBy(GrantScope::tool,GrantScope::path))
    fun revoke(scope:GrantScope){if(allowed.remove(scope)!=null)revision++}
    fun contains(scope:GrantScope,policy:ToolReviewPolicy)=active && allowed[scope]==policy
    fun remember(scope:GrantScope,policy:ToolReviewPolicy){if(active)allowed[scope]=policy}
    fun clear(){revision++;allowed.clear()}
    fun close(){active=false;clear()}
}
// Permission decisions are still made per call. Reuse needs the same policy,
// conversation, access mode, tool and (for automatic code edits) exact path.
internal data class GrantScope(val tool:String,val access:ExecutionAccess,val path:String?=null){
    val title get()=reviewTool(tool)?.title ?: tool
    val summary get()=when{
        path!=null->visibleArgument(path)
        tool=="build_apk"->"仅限当前项目的轻量构建和签名"
        else->"限本对话内此工具"
    }
    val explanation get()=when{
        path!=null->"持续授权只对当前工具和文件「"+visibleArgument(path)+"」生效。"
        tool=="build_apk"->"持续授权允许反复构建并签名当前项目，不含安装和 Gradle 脚本。"
        else->"对话授权仅限此工具，后续参数可能不同。"
    }
    companion object {
        fun forCall(name:String,args:JSONObject,access:ExecutionAccess):GrantScope? {
            if(access!=ExecutionAccess.Auto || name !in setOf("write_file","replace_at"))return GrantScope(name,access)
            val path=args.opt("path") as? String ?: return null
            if(path.isBlank() || path.any {Character.getType(it)==Character.FORMAT.toInt()})return null
            return GrantScope(name,access,path)
        }
    }
}

internal val LocalConversationGrants=staticCompositionLocalOf<ConversationGrants?> {null}

internal enum class ReviewChoice { Reject, Once, Conversation }
internal class ToolReviewPrompt(
    val tool:ReviewTool,val project:String,val reason:String,val preview:String,val scope:GrantScope?,val scheme:ToolchainScheme?=null
){
    var phoneScreen by mutableStateOf(PhoneScreen.Virtual)
    val canRemember get()=scope!=null
    val answer=CompletableDeferred<ReviewChoice>()
}

private fun visibleArgument(value:String)=buildString {
    for(c in value)when{
        c=='\n' || c=='\t' -> append(c)
        c.isISOControl() || Character.getType(c)==Character.FORMAT.toInt() ->
            append("\\u"+c.code.toString(16).padStart(4,'0'))
        else -> append(c)
    }
}

internal fun reviewPreview(args:JSONObject,details:String):String {
    val parts=mutableListOf<String>()
    args.keys().asSequence().sorted().forEach {key->
        // For writes the precomputed line diff is more informative than duplicating the entire file.
        if(details.isNotBlank() && key in setOf("before","after","content","spec"))return@forEach
        val value=when(key.lowercase()){
            "token","api_key","apikey","password","secret","authorization" -> "••••"
            else -> args.optString(key)
        }
        if(value.isNotBlank())parts.add("$key\n$value")
    }
    if(details.isNotBlank())parts.add(details)
    return visibleArgument(parts.joinToString("\n\n"))
}

internal class ToolReviewGate(val settings:SharedPreferences){
    private val requests=Mutex()
    private val fallback get()=if(settings.getBoolean("execution.auto",false) && policy().mode==ReviewMode.Standard)ExecutionAccess.Auto else ExecutionAccess.Restricted
    var defaultAccess by mutableStateOf(fallback)
        private set
    var access by mutableStateOf(defaultAccess)
        private set
    var rootVerified by mutableStateOf(false)
        private set
    var revision by mutableIntStateOf(0)
        private set
    fun select(next:ExecutionAccess,verified:Boolean=false){
        if(next!=ExecutionAccess.Restricted){
            val rules=policy()
            check(!rules.invalid && rules.mode==ReviewMode.Standard){"请先切回敏感操作审批规则集"}
        }
        pending?.answer?.complete(ReviewChoice.Reject)
        revision++
        rootVerified=next==ExecutionAccess.Full && verified
        access=next
    }
    fun setDefault(next:ExecutionAccess){
        require(next!=ExecutionAccess.Full)
        select(next)
        defaultAccess=next
        settings.edit().putBoolean("execution.auto",next==ExecutionAccess.Auto).apply()
    }
    fun restoreDefault(){
        val next=fallback
        defaultAccess=next
        if(access!=next)select(next)
    }
    fun leaveFull(){
        if(access==ExecutionAccess.Full)select(ExecutionAccess.Restricted)
    }
    private fun decision(name:String,args:JSONObject)=policy().evaluate(name,args,access=access,rootVerified=rootVerified)
    var pending by mutableStateOf<ToolReviewPrompt?>(null)
        private set

    internal fun policy()=ToolReviewPolicy.decode(settings.getString(ToolReviewPolicy.key,"").orEmpty())
    private fun log(name:String,outcome:ReviewOutcome)=synchronized(ReviewEntry){
        val updated=ReviewEntry.prepend(settings.getString(ReviewEntry.key,"").orEmpty(),name,outcome)
        settings.edit().putString(ReviewEntry.key,updated).apply()
    }

    // Implicit context (e.g. a workspace snapshot) cannot stand in for per-call consent.
    fun canUseImplicitly(name:String,args:JSONObject)=decision(name,args).effect==ReviewEffect.Allow

    // A preflight for callers which provide their own confirmation UI. This does not grant consent.
    fun permitted(name:String,args:JSONObject):Boolean {
        val allowed=decision(name,args).effect!=ReviewEffect.Block
        if(!allowed)log(name,ReviewOutcome.Blocked)
        return allowed
    }

    // The per-session sharing prompt authorises ordinary actions only. More restrictive rules win.
    fun deviceAllowed(name:String,args:JSONObject):Boolean {
        val allowed=name.startsWith("skydive_") && policy().evaluate(name,args,deviceSession=true).effect!=ReviewEffect.Block
        if(!allowed)log(name,ReviewOutcome.Blocked)
        return allowed
    }

    suspend fun allow(name:String,args:JSONObject,details:String="",project:String="",
        grants:ConversationGrants?=null,scheme:ToolchainScheme?=null,exactScope:Boolean=false,automaticMemory:Boolean=false,phoneRoute:PhoneRoute?=null,waiting:(Boolean)->Unit={}):Boolean =
        withContext(Dispatchers.Main.immediate){
            requests.withLock {
                ensureActive()
                if(grants?.active==false)return@withLock false
                val initial=policy()
                val version=revision
                val gate=ExecutionPolicy(initial,access,rootVerified,grants,exactScope)
                val result=gate.review(name,args,automaticMemory)
                when(result.effect){
                    ReviewEffect.Block -> {
                        log(name,ReviewOutcome.Blocked)
                        false
                    }
                    ReviewEffect.Allow -> {
                        log(name,gate.permittedOutcome)
                        true
                    }
                    ReviewEffect.Ask -> {
                        val scope=gate.scope(name,args,result)
                        val grantRevision=grants?.revision
                        if(scope!=null && grants?.contains(scope,initial)==true){
                            log(name,ReviewOutcome.Conversation)
                            return@withLock true
                        }
                        val snapshot=args.toString()
                        val prompt=ToolReviewPrompt(checkNotNull(reviewTool(name)),visibleArgument(project),
                            result.reason,reviewPreview(args,details),scope,scheme)
                        if(name==phoneTool)prompt.phoneScreen=PhoneScreen.preference(settings.getString(phoneDisplayKey,"主屏"))
                        pending=prompt
                        var outcome=ReviewOutcome.Cancelled
                        try {
                            waiting(true)
                            val accepted=waitingForUser(TaskStage.WaitingApproval){prompt.answer.await()}
                            ensureActive()
                            outcome=when{
                                accepted==ReviewChoice.Reject -> ReviewOutcome.Rejected
                                revision!=version || args.toString()!=snapshot || policy()!=initial || grants?.active==false -> ReviewOutcome.Blocked
                                accepted==ReviewChoice.Once -> ReviewOutcome.Approved
                                scope==null || grants==null || grants.revision!=grantRevision -> ReviewOutcome.Blocked
                                else -> {
                                    grants.remember(scope,initial)
                                    ReviewOutcome.Conversation
                                }
                            }
                            if(name==phoneTool && outcome==ReviewOutcome.Approved)phoneRoute?.approve(prompt.phoneScreen)
                            outcome==ReviewOutcome.Approved || outcome==ReviewOutcome.Conversation
                        }finally{
                            waiting(false)
                            pending=null
                            prompt.answer.cancel()
                            log(name,outcome)
                        }
                    }
                }
            }
        }
}

@Composable internal fun ToolReviewDialog(gate:ToolReviewGate){
    DisposableEffect(gate){onDispose {gate.pending?.answer?.complete(ReviewChoice.Reject)}}
    DialogRequest(gate.pending){prompt->
        key(prompt){
            WorkspaceDialog(onDismissRequest={prompt.answer.complete(ReviewChoice.Reject)},title=uiString(R.string.chat_review),text={
                val colors=MaterialTheme.colorScheme
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        Box(Modifier.background(colors.primaryContainer,RoundedCornerShape(14.dp)).padding(12.dp)){
                            Glyph("lock",22,tint=colors.onPrimaryContainer)
                        }
                        Column(Modifier.weight(1f)){
                            Text(chatLabel(prompt.tool.title),style=MaterialTheme.typography.titleMedium)
                            Text(prompt.tool.id,color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                        }
                    }
                    if(prompt.project.isNotBlank())Text(uiString(R.string.chat_project, prompt.project),style=MaterialTheme.typography.bodyMedium)
                    val uncertain="自动审批无法确定本次操作的影响，请核对后决定。\n"
                    val reason=if(prompt.reason.startsWith(uncertain))
                        uiString(R.string.chat_review_unclear, chatLabel(prompt.reason.removePrefix(uncertain)))
                    else chatLabel(prompt.reason)
                    Text(reason,style=MaterialTheme.typography.bodyMedium)
                    if(prompt.tool.id==phoneTool){
                        Text(uiString(R.string.chat_display),style=MaterialTheme.typography.labelLarge)
                        PreferenceRail(screenOptions,prompt.phoneScreen.label){value->
                            if(prompt.answer.isActive)prompt.phoneScreen=PhoneScreen.preference(value)
                        }
                        PanelSwap(prompt.phoneScreen){screen->
                            Text(if(screen==PhoneScreen.Virtual)uiString(R.string.chat_display_virtual)
                                else uiString(R.string.chat_display_main),
                                style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                        }
                    }
                    prompt.scope?.let {scope->
                        val explanation=if(scope.path!=null)uiString(R.string.chat_review_path, visibleArgument(scope.path))
                            else chatLabel(scope.explanation)
                        Text(uiString(R.string.chat_review_scope, explanation),
                            style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                    }
                    if(prompt.preview.isNotBlank()){
                        Text(prompt.preview,Modifier.fillMaxWidth().background(colors.surfaceContainer,RoundedCornerShape(16.dp))
                            .padding(14.dp),fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
                    }
                    prompt.scheme?.let {scheme->
                        Text(uiString(R.string.chat_preview_note),style=MaterialTheme.typography.labelLarge)
                        SchemePanelPreview(scheme)
                    }
                    if(!prompt.canRemember)Text(uiString(R.string.chat_review_once_note),
                        style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                }
            },confirmButton={
                Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(prompt.canRemember)WorkbenchButton({prompt.answer.complete(ReviewChoice.Conversation)},
                        Modifier.fillMaxWidth(),emphasis=WorkbenchEmphasis.Secondary){Text(uiString(R.string.chat_allow_session))}
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        WorkbenchButton({prompt.answer.complete(ReviewChoice.Reject)},Modifier.weight(1f),
                            emphasis=WorkbenchEmphasis.Secondary){Text(uiString(R.string.chat_reject))}
                        WorkbenchButton({prompt.answer.complete(ReviewChoice.Once)},Modifier.weight(1f)){Text(uiString(R.string.chat_allow_once))}
                    }
                }
            })
        }
    }
}
