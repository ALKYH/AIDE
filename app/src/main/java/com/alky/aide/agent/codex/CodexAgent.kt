package com.alky.aide

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

internal enum class ModelEngine(val title: String) { Native("AIDE Native"), Codex("Codex Rust") }

internal fun codexBaseUrl(value: String): String {
    val uri = URI(chatEndpoint(value))
    require(uri.rawQuery == null) { "Codex 需要不带查询参数的 Responses 服务地址" }
    return "https://" + uri.rawAuthority + uri.rawPath.removeSuffix("/chat/completions").removeSuffix("/responses")
}

private fun obj(vararg fields: Pair<String, Any>) = JSONObject().apply {
    fields.forEach { (key, value) -> put(key, value) }
}

internal fun codexToolDefinitions(allowed: Set<String>, session: CodexSession): JSONArray {
    val tools = agentToolDefinitions(allowed)
    val dynamic = JSONArray()
    for (i in 0 until tools.length()) {
        val f = tools.getJSONObject(i).getJSONObject("function")
        dynamic.put(obj("type" to "function", "name" to f.getString("name"),
            "description" to f.getString("description"), "inputSchema" to f.getJSONObject("parameters")))
    }
    if(session.skydive)SkyTool.entries.filter {it.wire in allowed}.forEach {dynamic.put(it.definition())}
    if(allowed !is ProjectedTools && session.interactions && session.persistent && session.operation==CodexOperation.Chat){
        for(name in listOf(askUserTool,codexPlanTool)){
            val f=interactionDefinition(name)
            dynamic.put(obj("type" to "function","name" to name,
                "description" to f.getString("description"),"inputSchema" to f.getJSONObject("parameters")))
        }
    }
    return dynamic
}

internal fun codexPythonScope(allowed: Set<String>): String? {
    if (allowed.none { it == pythonTool || it in pythonActions }) return null
    val guide=(allowed as? ProjectedTools)?.instructions(pythonFileGuide) ?: pythonFileGuide
    return "Codex's read-only filesystem is separate from AIDE's isolated Python service. " +
        guide + " " +
        "Registration tests use a disposable copy without project files. For requested Python operations use the available AIDE tools and their approval flow. " +
        "Report success or denial from their actual receipts. This grants no host filesystem access."
}

internal fun resumedPythonGuide(allowed:Set<String>):String {
    val text=buildString {
        append("AIDE Python runtime. The Codex shell remains read-only. ")
        if(pythonTool in allowed)append("Approved run_python calls can publish changes to scoped workspace files. ")
        if(registerPythonTool in allowed)append("For requested project tool registration use aide_register_python_tool and verify the receipt. ")
        if(callPythonTool in allowed)append("Use aide_call_python_tool for actual execution. Registration samples are isolated tests.")
    }
    return (allowed as? ProjectedTools)?.instructions(text) ?: text
}

internal class CodexAgent(
    context: Context, private val endpoint: String, private val model: String, private val key: String
) : TurnEngine {
    private val app = context.applicationContext
    private val socket = ParcelFileDescriptor.createSocketPair()
    internal var recorder:RequestRecorder?=null
    @Volatile private var transport:CodexRequestTransport?=null
    // Count the AIDE ↔ engine stream independently from provider statistics.
    @Volatile private var pulses:TokenPulse?=null
    private val reader = FileInputStream(socket[0].fileDescriptor).countReply {pulses}.bufferedReader()
    private val writer = FileOutputStream(socket[0].fileDescriptor).countRequest {pulses}.bufferedWriter()
    private val binder = CompletableDeferred<IBinder>()
    internal var phoneWorker=false
    private val closed = AtomicBoolean()
    private var bound = false
    @Volatile private var peer:IBinder?=null
    private val rpc = CodexRpc(reader, writer, codexWorkDir(app).absolutePath, model)
    val threadId get() = rpc.threadId
    val turnId get() = rpc.turnId
    fun configure(session: CodexSession) {
        pulses=session.pulses
        rpc.session = session
        rpc.cwd = codexWorkDir(app,session.projectKey).absolutePath
    }
    fun onTurnOpened(observer:(String,String)->Unit) {
        check(!bound)
        rpc.session=rpc.session.copy(onTurnOpened=observer)
    }

    suspend fun steer(text: String) = rpc.control("turn/steer", text)
    suspend fun interrupt() = rpc.interrupt()
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) { binder.complete(service) }
        override fun onServiceDisconnected(name: ComponentName) { disconnected() }
        override fun onBindingDied(name: ComponentName) { disconnected() }
        override fun onNullBinding(name: ComponentName) { disconnected() }
        private fun disconnected() {
            binder.completeExceptionally(IllegalStateException("Codex 引擎已断开"))
            shutdownSocket()
        }
    }

    private fun shutdownSocket() {
        runCatching { Os.shutdown(socket[0].fileDescriptor, OsConstants.SHUT_RDWR) }
    }

    // One native server accepts one socket. Let its old process exit before
    // binding the next turn. Never retry a possibly delivered model request.
    internal suspend fun finishTurn(){
        val old=peer
        val stopped=CompletableDeferred<Unit>()
        val listener=IBinder.DeathRecipient {stopped.complete(Unit)}
        val attached=old!=null && runCatching { old.linkToDeath(listener,0) }.isSuccess
        try {
            close()
            if(attached)kotlinx.coroutines.withTimeoutOrNull(1200){stopped.await()}
        }finally{
            if(attached)runCatching {old.unlinkToDeath(listener,0)}
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        transport?.close()
        rpc.endControls()
        shutdownSocket()
        socket.forEach { runCatching { it.close() } }
        if (bound) app.unbindService(connection)
    }

    private fun providerUrl():String {
        // The debug-only companion runs on the developer's own machine via adb reverse.
        if(endpoint==skyLocalEndpoint && rpc.session.skydive && key.isEmpty() &&
            app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0)return endpoint
        return codexBaseUrl(endpoint)
    }
    private suspend fun connect() {
        CodexRuntime.prepare(app).await()
        val service=if(rpc.session.skydive || phoneWorker)PhoneCodexService::class.java else CodexService::class.java
        bound = app.bindService(Intent(app,service), connection, Context.BIND_AUTO_CREATE)
        check(bound) { "无法启动 Codex 引擎" }
        val remote = withTimeout(15000) { binder.await() }
        peer=remote
        val provider=providerUrl()
        val relay=if(provider.startsWith("https://")) CodexRequestTransport(provider,key,recorder) else null
        transport=relay
        if(closed.get()){relay?.close();error("会话已关闭")}
        Messenger(remote).send(Message.obtain(null, 1).apply {
            data = Bundle().apply {
                putParcelable("socket", socket[1]); putString("key", relay?.capability ?: key); putString("baseUrl", relay?.url ?: provider)
                putString("projectKey",rpc.session.projectKey)
                putBoolean("goals",rpc.session.goal!=null || rpc.session.mutation!=null)
            }
        })
        socket[1].close()
    }

    override suspend fun next(history: JSONArray, allowed: Set<String>, onText: ((String) -> Unit)?): JSONObject {
        if (!bound) connect()
        // A long answer with real output is still alive. Idle sockets and
        // heartbeats must time out without replaying turn/start.
        return withModelProgress { progress ->
            coroutineScope {
                val scope = this
                suspendCancellableCoroutine { wait ->
                    wait.invokeOnCancellation { shutdownSocket() }
                    scope.launch(Dispatchers.IO) {
                        wait.resumeWith(runCatching { rpc.step(history, allowed, onText ?: {},progress) })
                    }
                }
            }
        }
    }
}

internal class CodexRpc(
    private val reader: java.io.BufferedReader, private val writer: java.io.BufferedWriter,
    var cwd: String, private val model: String
) {
    private var seq = 0
    @Volatile private var thread = ""
    @Volatile private var turn = ""
    val threadId get() = thread
    val turnId get() = turn
    var session = CodexSession()
    private var goals:CodexGoals?=null
    private val controlIds = java.util.concurrent.atomic.AtomicInteger()
    private val controls = java.util.concurrent.ConcurrentHashMap<Int, CompletableDeferred<Unit>>()

    suspend fun interrupt(){
        val run=session.goal
        run?.pause()
        if(run?.native==true)kotlinx.coroutines.withTimeoutOrNull(600){
            try{control("thread/goal/set",null)}catch(_:IllegalStateException){}
        }
        control("turn/interrupt",null)
    }

    suspend fun control(method: String, text: String?) {
        val active = turn
        check(active.isNotEmpty()) { "本轮尚未开始或已结束" }
        val id = controlIds.decrementAndGet()
        val reply = CompletableDeferred<Unit>()
        controls[id] = reply
        try {
            val args = obj("threadId" to thread)
            if (text != null) {
                args.put("expectedTurnId", active)
                args.put("input", JSONArray().put(obj("type" to "text", "text" to text)))
            } else if(method=="thread/goal/set")args.put("origin","user").put("status","paused")
            else args.put("turnId", active)
            kotlinx.coroutines.withContext(Dispatchers.IO) { send(obj("id" to id, "method" to method, "params" to args)) }
            withTimeout(5000) { reply.await() }
            if(text!=null)session.pulses?.up(text)
        } finally { controls.remove(id) }
    }

    fun endControls() {
        controls.values.forEach { it.completeExceptionally(IllegalStateException("本轮连接已结束")) }
    }
    private var pendingTool: Pair<Any, String>? = null
    private val receivedCalls=hashSetOf<String>()
    private var returnedFinal = false
    private val queued = ArrayDeque<JSONObject>()
    @Synchronized private fun send(message: JSONObject) {
        writer.write(message.toString())
        writer.newLine()
        writer.flush()
    }

    private fun read(): JSONObject {
        while (true) {
            val m = JSONObject(reader.readLine() ?: error("Codex 引擎已退出"))
            if (m.optString("method") == "aide/startFailed") error(m.getJSONObject("params").getString("reason"))
            val id = m.optInt("id", 0)
            if (m.has("method") || id >= 0) return m
            val reply = controls.remove(id) ?: continue
            val error = m.optJSONObject("error")
            if (error != null) reply.completeExceptionally(IllegalStateException(error.optString("message")))
            else reply.complete(Unit)
        }
    }

    private fun request(method: String, params: JSONObject): JSONObject {
        val id = ++seq
        send(obj("id" to id, "method" to method, "params" to params))
        while (true) {
            val message = read()
            if (!message.has("method") && message.optInt("id", -1) == id) {
                message.optJSONObject("error")?.let { throw CodexRpcFailure(it.optInt("code"),it.optString("message",method)) }
                return message.getJSONObject("result")
            }
            if(message.has("id") && message.has("method") && message.optString("method")!="item/tool/call"){
                send(obj("id" to message.get("id"),"error" to obj("code" to -32601,"message" to "Unavailable in AIDE")))
            }else queued.addLast(message)
        }
    }

    private fun start(history: JSONArray, allowed: Set<String>) {
        request("initialize", obj("clientInfo" to obj("name" to "aide", "version" to "1"),
            "capabilities" to obj("experimentalApi" to true)))
        send(obj("method" to "initialized"))
        session.mutation?.let {
            require(session.goal==null && !session.skydive && allowed.isEmpty())
            it.apply(::request)
            return
        }
        if(session.goal!=null)require(session.persistent && !session.skydive && session.operation==CodexOperation.Chat &&
            goalCheckpointTool in allowed){"目标模式需要已授权的持久对话"}
        if(session.skydive)require(!session.persistent && session.previous.isEmpty() &&
            session.operation==CodexOperation.Chat && SkyTool.Observe.wire in allowed &&
            allowed.all {name->SkyTool.entries.any {it.wire==name}}){"phone-use 需要独立的临时回合"}
        val checkpoint=session.checkpoint
        if(checkpoint!=null)require(session.operation==CodexOperation.Chat && session.goal==null &&
            session.persistent && !session.skydive && session.previous==checkpoint.thread)
        val dynamic = codexToolDefinitions(allowed, session)
        val instructions = mutableListOf<String>()
        val input = JSONArray()
        codexPythonScope(allowed)?.let { pythonScope ->
            instructions.add(pythonScope)
            // Resuming an older thread may retain its original developer message.
            if (session.previous.isNotEmpty() && session.operation == CodexOperation.Chat)
                input.put(obj("type" to "text", "text" to resumedPythonGuide(allowed)))
        }
        for (i in 0 until history.length()) {
            val m = history.getJSONObject(i)
            val parts=m.optJSONArray("content")
            if (parts==null) {
                val text=m.getString("content")
                if(m.getString("role")=="system")instructions.add(text)
                else input.put(obj("type" to "text","text" to text))
            } else for(j in 0 until parts.length()){
                val part=parts.getJSONObject(j)
                when(part.getString("type")){
                    "text" -> input.put(obj("type" to "text","text" to part.getString("text")))
                    "image_url" -> input.put(obj("type" to "image","url" to part.getJSONObject("image_url").getString("url")))
                    else -> error("Codex 不支持此附件类型")
                }
            }
        }
        val options = obj("model" to model, "modelProvider" to "aide", "cwd" to cwd,
            "sandbox" to "read-only", "approvalPolicy" to "never", "developerInstructions" to instructions.joinToString("\n"))
        val method = when {
            session.operation == CodexOperation.Fork -> {
                options.put("threadId", session.previous).put("lastTurnId", session.argument).put("excludeTurns", true)
                "thread/fork"
            }
            session.operation != CodexOperation.Review && session.previous.isNotEmpty() -> {
                options.put("threadId", session.previous).put("excludeTurns", true)
                "thread/resume"
            }
            else -> {
                options.put("ephemeral", !session.persistent).put("environments", JSONArray()).put("dynamicTools", dynamic)
                "thread/start"
            }
        }
        // A missing rollout may be replaced before any turn/start is sent. Do
        // not fall back on transport errors, authentication, or a live turn.
        var restored=checkpoint!=null
        val response=try {
            request(method,options)
        }catch(error:CodexRpcFailure){
            if(checkpoint==null || method!="thread/resume" || !error.missingThread)throw error
            restored=false
            options.remove("threadId")
            options.remove("excludeTurns")
            options.put("ephemeral",false).put("environments",JSONArray()).put("dynamicTools",dynamic)
            session.onStatus("原线程已失效，使用本地断点")
            request("thread/start",options)
        }
        val remote=response.getJSONObject("thread")
        thread=remote.getString("id")
        if(restored){
            check(thread==checkpoint?.thread && remote.optJSONObject("status")?.optString("type")!="active"){
                "无法确认原 Codex 线程处于空闲状态"
            }
        }
        when (session.operation) {
            CodexOperation.Fork -> return
            CodexOperation.Compact -> {
                require(session.previous.isNotBlank() && thread==session.previous){"无法确认要压缩的对话"}
                session.onStatus("正在压缩上下文")
                request("thread/compact/start", obj("threadId" to thread))
                return
            }
            CodexOperation.Review -> {
                turn = request("review/start", obj("threadId" to thread, "target" to
                    obj("type" to "custom", "instructions" to session.argument))).getJSONObject("turn").getString("id")
                session.pulses?.up(session.argument)
            }
            CodexOperation.Chat -> {
                val params=obj("threadId" to thread, "input" to input)
                session.effort?.let {params.put("effort",it)}
                if(session.summary!=null)params.put("summary","auto")
                turn = request("turn/start", params).getJSONObject("turn").getString("id")
                check(turn.isNotBlank() && (!restored || turn!=checkpoint?.turn)){"Codex 未创建新的执行轮次"}
                session.onTurnOpened(thread,turn)
                session.pulses?.request(history)
                // Activating an idle goal can start a turn. Attach it only after the user's
                // turn exists. A disabled r1 server still handles the same request just once.
                session.goal?.let {run->
                    val bridge=CodexGoals(run,thread,::request)
                    if(bridge.activate()){
                        goals=bridge
                        queued.removeAll {it.optString("method").startsWith("thread/goal/")}
                    } else {
                        run.compatibility()
                        session.onStatus("执行中")
                    }
                }
            }
        }
        session.onStatus("执行中")
    }

    private fun resolveTool(history: JSONArray) {
        val (id, callId) = pendingTool ?: return
        val items = JSONArray()
        val index=(history.length()-1 downTo 0).firstOrNull {i ->
            val m=history.getJSONObject(i)
            m.optString("role")=="tool" && m.optString("tool_call_id")==callId
        } ?: error("缺少当前工具的执行回执")
        val receipt=history.getJSONObject(index)
        val success=receipt.getBoolean("aideToolSucceeded")
        items.put(obj("type" to "inputText","text" to receipt.getString("content")))
        if(session.skydive){
            receipt.remove("aideControlsOnly")
            val jpeg=receipt.remove("aideSkyJpeg") as? String
            if(success && jpeg!=null)items.put(obj("type" to "inputImage","imageUrl" to "data:image/jpeg;base64,$jpeg"))
        }else if(success)for(i in index+1 until history.length()){
            val m=history.getJSONObject(i)
            if(m.optString("role")!="user")break
            val content=m.optJSONArray("content") ?: break
            for(j in 0 until content.length())content.optJSONObject(j)?.optJSONObject("image_url")?.let {
                items.put(obj("type" to "inputImage","imageUrl" to it.getString("url")))
            }
        }
        goals?.stopIfNeeded()
        send(obj("id" to id, "result" to obj("contentItems" to items, "success" to success)))
        session.pulses?.up(receipt.getString("content"))
        pendingTool = null
    }

    private fun publishPlan(plan: JSONArray) {
        session.onPlan(taskSteps(plan,strict=false))
    }

    fun step(history: JSONArray, allowed: Set<String>, onText: (String) -> Unit) =
        step(history,allowed,onText,{})

    fun step(history: JSONArray, allowed: Set<String>, onText: (String) -> Unit, progress:()->Unit): JSONObject {
        if (thread.isEmpty()) start(history, allowed)
        else if (returnedFinal) {
            val correction = history.getJSONObject(history.length()-1)
            check(session.operation==CodexOperation.Chat && session.goal==null && pendingTool==null &&
                correction.optString("role")=="user" && correction.optString("content").startsWith("[AIDE 验收] "))
            returnedFinal = false
            val params=obj("threadId" to thread,"input" to JSONArray().put(obj("type" to "text",
                "text" to correction.getString("content"))))
            session.effort?.let {params.put("effort",it)}
            if(session.summary!=null)params.put("summary","auto")
            val next=request("turn/start",params).getJSONObject("turn").getString("id")
            check(next.isNotBlank() && next!=turn){"Codex 未创建新的核验轮次"}
            turn=next
            session.onTurnOpened(thread,turn)
            session.pulses?.up(correction.getString("content"))
            progress()
        } else resolveTool(history)
        if (session.operation == CodexOperation.Fork || session.mutation!=null) return msg("assistant", "")
        val text = StringBuilder()
        var publishedAt = 0L
        var lastPublished = ""
        fun publish(force: Boolean = false) {
            val now = System.nanoTime()
            if (!force && publishedAt != 0L && now - publishedAt < 120_000_000L) return
            val next = text.toString()
            if (next != lastPublished) { onText(next); lastPublished = next; publishedAt = now }
        }
        var compacted=false
        var awaitingContinuation=false
        var reviewResult:String?=null
        val commentary=mutableSetOf<String>()
        var currentItem = ""
        var itemStart = 0
        fun selectItem(id: String) {
            if (id == currentItem) return
            if (text.isNotEmpty()) text.append("\n\n")
            itemStart = text.length
            currentItem = id
        }
        while (true) {
            val m = queued.removeFirstOrNull() ?: read()
            val p = m.optJSONObject("params")
            if(p==null){
                if(m.has("id") && m.has("method"))send(obj("id" to m.get("id"),"error" to obj("code" to -32602,"message" to "Invalid params")))
                continue
            }
            if(p.optString("threadId")==thread && !m.has("id")){
                when(m.optString("method")){
                    "thread/goal/updated" -> {
                        p.optJSONObject("goal")?.let {goals?.observe(it)}
                        if(awaitingContinuation && session.goal?.active==false)return msg("assistant",text.toString())
                        continue
                    }
                    "thread/goal/cleared" -> {
                        goals?.onClear()
                        if(awaitingContinuation)return msg("assistant",text.toString())
                        continue
                    }
                    "turn/started" -> if(awaitingContinuation || (session.operation==CodexOperation.Compact && turn.isEmpty())){
                        val id=p.getJSONObject("turn").getString("id")
                        if(awaitingContinuation && id==turn)continue
                        turn=id
                        awaitingContinuation=false
                        currentItem=""
                        progress()
                    }
                    "thread/compacted" -> if(turn.isNotBlank() && (p.isNull("turnId") || p.optString("turnId")==turn)){
                        compacted=true
                        continue
                    }
                }
            }
            val ours = p.optString("threadId") == thread && p.optString("turnId", turn) == turn &&
                (!session.skydive || !m.has("id") || (p.optString("turnId")==turn &&
                    p.optString("callId").isNotBlank() && p.optJSONObject("arguments")!=null))
            if(ours && p.optString("delta").isNotBlank())when(m.optString("method")){
                "item/agentMessage/delta","item/reasoning/summaryTextDelta","item/reasoning/textDelta" -> progress()
            }
            when {
                m.has("id") -> {
                    val name = p.optString("tool")
                    val interaction = name in setOf(askUserTool,codexPlanTool) &&
                        session.interactions && session.persistent && session.operation == CodexOperation.Chat
                    if (ours && !awaitingContinuation && session.operation!=CodexOperation.Compact &&
                        m.optString("method") == "item/tool/call" && (name in allowed || interaction || allowed is ProjectedTools && allowed.acceptsWire(name))) {
                        val call = p.opt("callId") as? String
                        if(call.isNullOrBlank() || call.length>512 || p.optString("turnId")!=turn ||
                            p.optJSONObject("arguments")==null || !p.isNull("namespace") || !receivedCalls.add(call)){
                            send(obj("id" to m.get("id"),"error" to obj("code" to -32602,"message" to "Invalid or duplicate AIDE tool call")))
                            continue
                        }
                        if(allowed is ProjectedTools){
                            try{
                                allowed.resolve(name,p.getJSONObject("arguments"),call)
                            }catch(_:IllegalArgumentException){
                                send(obj("id" to m.get("id"),"error" to obj("code" to -32602,"message" to "Invalid or unavailable AIDE action")))
                                continue
                            }
                        }
                        publish(true)
                        pendingTool = m.get("id") to call
                        val arguments=p.getJSONObject("arguments").toString()
                        session.pulses?.down(name)
                        session.pulses?.down(arguments)
                        return msg("assistant", text.toString()).put("tool_calls", JSONArray().put(
                            obj("id" to call, "type" to "function", "function" to
                                obj("name" to name, "arguments" to arguments))))
                    }
                    send(obj("id" to m.get("id"), "error" to obj("code" to -32601, "message" to "Unavailable in AIDE")))
                }
                !ours -> continue
                awaitingContinuation -> continue
                m.optString("method") == "turn/plan/updated" -> {
                    val plan = p.optJSONArray("plan") ?: continue
                    publishPlan(plan)
                }
                m.optString("method") == "thread/tokenUsage/updated" -> {
                    val usage = p.optJSONObject("tokenUsage") ?: continue
                    codexUsage(usage)?.let(session.onUsage)
                }
                m.optString("method") == "item/reasoning/summaryTextDelta" -> {
                    val delta=p.opt("delta") as? String ?: continue
                    session.pulses?.down(delta)
                    session.summary?.append(p.optString("itemId"),p.optInt("summaryIndex",0),delta)
                }
                m.optString("method")=="item/started" && session.summary!=null -> {
                    val item=p.optJSONObject("item") ?: continue
                    if(item.optString("type")=="agentMessage" && item.optString("phase")=="commentary")
                        commentary.add(item.getString("id"))
                }
                m.optString("method") == "item/agentMessage/delta" -> {
                    if(reviewResult!=null)continue
                    val id=p.getString("itemId")
                    val delta=p.getString("delta")
                    session.pulses?.down(delta)
                    if(session.summary!=null && (id in commentary || p.optString("phase")=="commentary")){
                        commentary.add(id)
                        session.summary?.append("progress:"+id,0,delta)
                        continue
                    }
                    selectItem(id)
                    text.append(delta)
                    publish()
                }
                m.optString("method") == "item/completed" -> {
                    val item = p.getJSONObject("item")
                    if (item.optString("type")=="contextCompaction")compacted=true
                    if (item.optString("type")=="reasoning")session.summary?.codexCompleted(item)
                    if (item.optString("type") == "agentMessage") {
                        if(reviewResult!=null)continue
                        val id=item.getString("id")
                        val finalText=item.getString("text")
                        if(session.summary!=null && (commentary.remove(id) || item.optString("phase")=="commentary")){
                            // Older engines may only label the phase on completion.
                            if(currentItem==id){
                                text.setLength(itemStart)
                                if(text.endsWith("\n\n"))text.setLength(text.length-2)
                                currentItem=""
                                publish(true)
                            }
                            session.summary?.append("progress:"+id,0,finalText,complete=true)
                            continue
                        }
                        selectItem(id)
                        session.pulses?.down(finalText,text.length-itemStart)
                        text.replace(itemStart, text.length, finalText)
                        publish(true)
                    } else if (item.optString("type") == "exitedReviewMode") {
                        reviewResult=item.optString("review").takeIf {it.isNotBlank()}
                        reviewResult?.let {session.pulses?.down(it,text.length);text.clear();text.append(it);publish(true)}
                    }
                }
                m.optString("method") == "turn/completed" -> {
                    val result = p.getJSONObject("turn")
                    if (result.getString("id") != turn) continue
                    check(result.getString("status") == "completed") {
                        result.optJSONObject("error")?.optString("message") ?: "Codex 回合已中止"
                    }
                    publish(true)
                    if(session.operation==CodexOperation.Compact)check(compacted){"引擎未确认上下文压缩"}
                    if(goals==null && session.goal?.continueAfterReply()==true){
                        // Only an explicitly unsupported engine may use app-managed continuation.
                        // It requires a new, approved checkpoint. A native goal owns its own turns.
                        val continuation=JSONArray().put(obj("type" to "text","text" to
                            "请按已验证的进度继续推进目标，遇到阻塞时记录原因并停止。"))
                        val params=obj("threadId" to thread,"input" to continuation)
                        session.effort?.let {params.put("effort",it)}
                        turn=request("turn/start",params).getJSONObject("turn").getString("id")
                        currentItem=""
                        progress()
                        continue
                    }
                    if(goals?.continueNative()==true){
                        awaitingContinuation=true
                        progress()
                        continue
                    }
                    returnedFinal = true
                    return msg("assistant", if (session.operation == CodexOperation.Compact) "上下文已压缩" else text.toString())
                }
            }
        }
    }

}

/** Transport cleanup must never mask a delivered answer or replay a tool. */
internal suspend fun TurnEngine?.finishExchange() {
    if(this==null)return
    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable+Dispatchers.IO) {
        try {if(this@finishExchange is CodexAgent)finishTurn() else close()}
        catch(e:Exception){android.util.Log.w("AideModel","Closing transport: "+e.javaClass.simpleName)}
    }
}
