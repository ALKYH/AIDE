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
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** No provider credentials or user project. Only the remote model replies are fixtures. */
class EngineGoalTest {
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val allowed=setOf(goalCheckpointTool)
    private val objective="Verify the sample total"
    private val arguments=JSONObject().put("progress","Checked 21 + 21 = 42").put("next","").put("status","complete")
    private val finalText="Verified total 42"
    private val memo="COMPACTED_TOTAL_42"

    private fun record(history:JSONArray,reply:JSONObject,run:GoalRun){
        val call=reply.getJSONArray("tool_calls").getJSONObject(0)
        val tool=call.getJSONObject("function")
        assertEquals(goalCheckpointTool,tool.getString("name"))
        val receipt=run.checkpoint(JSONObject(tool.getString("arguments")))
        history.put(reply).put(msg("tool",receipt).put("tool_call_id",call.getString("id")).put("aideToolSucceeded",true))
        assertEquals(GoalStatus.Complete,run.current.status)
        assertEquals(arguments.getString("progress"),run.current.progress)
        assertFalse(run.continueAfterReply())
    }

    @Test fun nativeSummaryAndGoal()=runBlocking {
        val name="test-goal-"+UUID.randomUUID()
        val prefs=app.getSharedPreferences(name,0)
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val client=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        try {
            MockWebServer().use {server->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
                server.start()
                val agent=Agent(server.url("/v1").toString(),"fixture","",connect={url->
                    (url.openConnection() as HttpsURLConnection).apply {sslSocketFactory=client.sslSocketFactory()}
                })
                fun reply(message:JSONObject){
                    val json=JSONObject().put("choices",JSONArray().put(JSONObject().put("message",message)))
                    server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(json.toString()))
                }
                fun payload():JSONObject {
                    val request=checkNotNull(server.takeRequest(5,TimeUnit.SECONDS))
                    assertEquals("/v1/chat/completions",request.path)
                    return JSONObject(request.body.readUtf8())
                }
                val timeline=ChatTimeline(prefs)
                val text="你 · "+objective+"\n\n助手 · "+"sample 21 ".repeat(100)
                prefs.edit().putString("chat",text).apply()
                reply(msg("assistant",memo))
                val result=timeline.compactHistory(text){messages->
                    agent.next(messages,emptySet(),null).getString("content")
                }
                assertTrue(result.message,result.online && result.changed && result.after<result.before)
                val summaryRequest=payload()
                assertFalse(summaryRequest.has("tools"))
                assertTrue(objective in summaryRequest.getJSONArray("messages").getJSONObject(1).getString("content"))
                val restored=ChatTimeline(prefs).modelHistory(text)
                val goals=ChatGoals(prefs,"first")
                val run=GoalRun(ChatGoal(objective=objective),goals::save)
                run.begin()
                val history=JSONArray().apply {
                    addChatRules(AgentMode.GOAL,objective,"",true,false,"")
                    put(msg("user","先前对话记录：\n"+restored))
                    put(msg("user","Check the sum"))
                }
                val tool=JSONObject().put("name",goalCheckpointTool).put("arguments",arguments.toString())
                val call=JSONObject().put("id","call_0").put("type","function").put("function",tool)
                reply(msg("assistant","").put("tool_calls",JSONArray().put(call)))
                record(history,agent.next(history,allowed,null),run)
                val request=payload()
                assertTrue(memo in request.getJSONArray("messages").toString())
                assertFalse("sample 21" in request.getJSONArray("messages").toString())
                assertTrue(goalCheckpointTool in request.getJSONArray("tools").toString())
                assertEquals(GoalStatus.Complete,ChatGoals(prefs,"first").current.status)
                assertTrue(ChatGoals(prefs,"other").current.objective.isBlank())
                assertEquals(text,prefs.getString("chat",null))
            }
        }finally{
            app.deleteSharedPreferences(name)
        }
    }

    private fun response(i:Int,answer:String?=null):MockResponse{
        val item=if(answer==null)JSONObject().put("id","fc_$i").put("type","function_call")
            .put("call_id","call_$i").put("name",goalCheckpointTool).put("arguments",arguments.toString())
        else JSONObject().put("id","msg_$i").put("type","message").put("role","assistant")
            .put("content",JSONArray().put(JSONObject().put("type","output_text").put("text",answer)))
        fun event(type:String,key:String,value:JSONObject)="event: $type\ndata: "+
            JSONObject().put("type",type).put(key,value)+"\n\n"
        val sse=event("response.created","response",JSONObject().put("id","resp_$i"))+
            event("response.output_item.done","item",item)+
            event("response.completed","response",JSONObject().put("id","resp_$i").put("status","completed"))
        return MockResponse().setHeader("Content-Type","text/event-stream").setBody(sse)
    }

    // Same private service, JNI and CodexRpc as production. Pass a disposable
    // loopback URL directly via Messenger, without altering the HTTPS client.
    private suspend fun <T> exchange(port:Int,session:CodexSession,methods:MutableList<String>?=null,
        block:(CodexRpc,BufferedReader,BufferedWriter)->T):T=coroutineScope {
        val pair=ParcelFileDescriptor.createSocketPair()
        val ready=CompletableDeferred<IBinder>()
        val stopped=CompletableDeferred<Unit>()
        val binding=object:ServiceConnection {
            override fun onServiceConnected(name:ComponentName?,service:IBinder){ready.complete(service)}
            override fun onServiceDisconnected(name:ComponentName?){stopped.complete(Unit)}
        }
        val watchdog=launch(Dispatchers.IO) {
            delay(65_000)
            runCatching { Os.shutdown(pair[0].fileDescriptor,OsConstants.SHUT_RDWR) }
        }
        val bound=app.bindService(Intent(app,CodexService::class.java),binding,Context.BIND_AUTO_CREATE)
        try{
            check(bound)
            val peer=withTimeout(15_000){ready.await()}
            peer.linkToDeath({stopped.complete(Unit)},0)
            Messenger(peer).send(Message.obtain(null,1).apply {
                data=Bundle().apply {
                    putParcelable("socket",pair[1])
                    putString("projectKey",session.projectKey)
                    putString("baseUrl","http://127.0.0.1:$port/v1")
                    putBoolean("goals",session.goal!=null || session.mutation!=null)
                }
            })
            pair[1].close()
            val reader=FileInputStream(pair[0].fileDescriptor).bufferedReader()
            val sink=FileOutputStream(pair[0].fileDescriptor).writer()
            val writer=if(methods==null)sink.buffered() else BufferedWriter(object:java.io.Writer(){
                // Observe exactly which RPC requests were sent, not the number
                // of model requests, which also includes tool receipt turns.
                private val line=StringBuilder()
                override fun write(cbuf:CharArray,off:Int,len:Int){
                    line.append(cbuf,off,len)
                    sink.write(cbuf,off,len)
                }
                override fun flush(){
                    sink.flush()
                    line.lineSequence().filter {it.isNotBlank()}.forEach {
                        JSONObject(it).optString("method").takeIf(String::isNotBlank)?.let(methods::add)
                    }
                    line.clear()
                }
                override fun close()=sink.close()
            })
            val rpc=CodexRpc(reader,writer,codexWorkDir(app,session.projectKey).absolutePath,"gpt-5.4")
            rpc.session=session
            block(rpc,reader,writer)
        }finally{
            watchdog.cancel()
            pair.forEach {runCatching {it.close()}}
            if(bound){
                app.unbindService(binding)
                withTimeoutOrNull(5_000){stopped.await()}
            }
        }
    }

    private fun readGoal(thread:String,reader:BufferedReader,writer:BufferedWriter):JSONObject {
        // Read back Rust's state independently of AIDE's local checkpoint.
        writer.write(JSONObject().put("id",98765).put("method","thread/goal/get")
            .put("params",JSONObject().put("threadId",thread)).toString())
        writer.newLine()
        writer.flush()
        while(true){
            val result=JSONObject(checkNotNull(reader.readLine()))
            if(result.optInt("id")!=98765)continue
            assertFalse(result.toString(),result.has("error"))
            return result.getJSONObject("result").getJSONObject("goal")
        }
    }

    /** Downloads only the published catalog package inside a fresh test variant. */
    @Test fun liteUpgradeFromPinnedLegacyPack()=runBlocking(Dispatchers.IO) {
        assumeTrue(disposableAgentDevice() && app.packageName.endsWith(".probe370") &&
            InstrumentationRegistry.getArguments().getString("engineUpgrade")=="yes")
        check(CodexRuntime.installedPack(app)==null)
        val current=checkNotNull(CodexRuntime.downloadPack(app))
        check(current==CodexRuntime.offlinePack(app) && current.release!=null)
        val old=CodexRuntime.catalogs(app).single {it!=current}
        val file=java.io.File(app.cacheDir,"pinned-legacy.zip")
        val root=java.io.File(app.noBackupFilesDir,"codex-runtime")
        check(old.archive.matches(file))
        try{
            old.installIn(root){zip->file.copyTo(zip)}
            check(CodexRuntime.installedPack(app)==old)
            CodexRuntime.prepare(app).await()
            check(CodexRuntime.installedPack(app)==old)
            RuntimeRegistry.manage(app,RuntimeKind.CODEX,RuntimeOperation.Update)
            check(CodexRuntime.installedPack(app)==current)
            check(!CodexRuntime.installed(app,old))
            check(CodexRuntime.installed(app,current))
            assertEquals(current.tag,RuntimeRegistry.inspect(app,"default",RuntimeKind.CODEX).detail)
        }finally{
            file.delete()
        }
        Unit
    }

    /** Opt in with -e goalRust 1 on a disposable emulator with the new Codex runtime installed. */
    @Test fun codexNativeGoalCompactAndResume()=runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("goalRust")=="1")
        check(codexPackaged(app) || CodexRuntime.pack(app)?.let {CodexRuntime.installed(app,it)}==true){
            "Install the test runtime before enabling goalRust"
        }
        CodexRuntime.prepare(app).await()
        val project=chatDigest("goal-test-"+UUID.randomUUID())
        val run=GoalRun(ChatGoal(objective=objective)){}
        run.begin()
        val session=CodexSession(persistent=true,projectKey=project,goal=run)
        try {
            MockWebServer().use {server->
                server.start(InetAddress.getByName("127.0.0.1"),0)
                server.enqueue(response(0))
                server.enqueue(response(1,finalText))
                server.enqueue(response(2,memo))
                server.enqueue(response(3,"RESUMED_42"))
                server.enqueue(MockResponse().setResponseCode(400))
                val id=exchange(server.port,session){rpc,reader,writer->
                    val history=JSONArray().apply {
                        addChatRules(AgentMode.GOAL,objective,"",true,true,"")
                        put(msg("user","Check the sum 21 + 21"))
                    }
                    val first=rpc.step(history,allowed){}
                    assertTrue("No native Codex goal",run.native)
                    assertEquals(rpc.threadId,run.current.nativeThread)
                    record(history,first,run)
                    val final=rpc.step(history,allowed){}
                    assertEquals(finalText,final.getString("content"))
                    val goal=readGoal(rpc.threadId,reader,writer)
                    assertEquals(objective,goal.getString("objective"))
                    assertEquals("complete",goal.getString("status"))
                    rpc.threadId
                }
                val resumed=CodexSession(previous=id,persistent=true,projectKey=project)
                exchange(server.port,resumed.copy(operation=CodexOperation.Compact)){rpc,_,_->
                    val answer=rpc.step(JSONArray(),emptySet()){}
                    assertEquals(id,rpc.threadId)
                    assertTrue(answer.getString("content").contains("压缩"))
                }
                exchange(server.port,resumed){rpc,_,_->
                    val history=JSONArray().put(msg("user","REOPEN_COMPACTED_HISTORY"))
                    assertEquals("RESUMED_42",rpc.step(history,allowed){}.getString("content"))
                    assertEquals(id,rpc.threadId)
                }
                assertEquals("Unexpected repeated turns",4,server.requestCount)
                val requests=List(4){checkNotNull(server.takeRequest(5,TimeUnit.SECONDS)).body.readUtf8()}
                assertTrue(goalCheckpointTool in requests[0])
                assertTrue("function_call_output" in requests[1])
                assertTrue(finalText in requests[2])
                assertTrue("The compacted summary was not restored",memo in requests[3])
            }
        }finally{
            deleteCodexArchive(checkNotNull(codexWorkDir(app,project).parentFile))
        }
    }

    /** The installer reads a content URI exactly as it would from DocumentsUI. */
    @Test fun importPinnedEngine()=runBlocking(Dispatchers.IO){
        assumeTrue(InstrumentationRegistry.getArguments().getString("goalArchive")=="1")
        check(android.os.Build.HARDWARE=="ranchu")
        val file=java.io.File(app.filesDir,"releases/goal-engine-test.zip")
        val pack=checkNotNull(CodexRuntime.offlinePack(app))
        check(file.isFile && file.length()==pack.archive.size)
        val uri=androidx.core.content.FileProvider.getUriForFile(app,app.packageName+".releases",file)
        CodexRuntime.importArchive(app,uri)
        assertEquals(pack.tag,CodexRuntime.installedPack(app)?.tag)
        assertTrue(file.delete())
    }

    @Test fun previousEngineFallsBackWithoutReplay()=runBlocking(Dispatchers.IO){
        assumeTrue(InstrumentationRegistry.getArguments().getString("goalLegacy")=="1")
        check(CodexRuntime.installedPack(app)?.tag=="codex-engine-ae78265f-r1")
        val project=chatDigest("goal-legacy-test-"+UUID.randomUUID())
        val run=GoalRun(ChatGoal(objective=objective)){}
        val calls=mutableListOf<String>()
        try{
            MockWebServer().use {server->
                server.start(InetAddress.getByName("127.0.0.1"),0)
                server.enqueue(response(0))
                server.enqueue(response(1,finalText))
                val session=CodexSession(persistent=true,projectKey=project,goal=run)
                exchange(server.port,session,calls){rpc,_,_->
                    val h=JSONArray().put(msg("user","Check 21 + 21 once"))
                    record(h,rpc.step(h,allowed){},run)
                    assertFalse(run.native)
                    assertEquals(finalText,rpc.step(h,allowed){}.getString("content"))
                }
                assertEquals(2,server.requestCount)
                assertEquals(1,calls.count {it=="turn/start"})
            }
        }finally{
            deleteCodexArchive(checkNotNull(codexWorkDir(app,project).parentFile))
        }
    }

    @Test fun codexGoalContinuation()=runBlocking(Dispatchers.IO){
        assumeTrue(InstrumentationRegistry.getArguments().getString("goalRust")=="1")
        check(codexPackaged(app) || CodexRuntime.pack(app)?.let {CodexRuntime.installed(app,it)}==true)
        CodexRuntime.prepare(app).await()
        val project=chatDigest("goal-continuation-"+UUID.randomUUID())
        val run=GoalRun(ChatGoal(objective=objective)){}
        run.begin()
        val firstText="Read both addends. Verification is still pending."
        val session=CodexSession(persistent=true,projectKey=project,goal=run)
        val calls=mutableListOf<String>()
        try{
            MockWebServer().use {server->
                server.start(InetAddress.getByName("127.0.0.1"),0)
                // Complete the first inference without a tool. Give Rust a moment
                // to attach the native objective to the in-flight user turn.
                server.enqueue(response(0,firstText).setBodyDelay(600,TimeUnit.MILLISECONDS))
                server.enqueue(response(1))
                server.enqueue(response(2,finalText))
                server.enqueue(MockResponse().setResponseCode(400))
                val completed=exchange(server.port,session,calls){rpc,reader,writer->
                    val history=JSONArray().apply {
                        addChatRules(AgentMode.GOAL,objective,"",true,true,"")
                        put(msg("user","Check 21 + 21 once"))
                    }
                    var initial=""
                    val checkpoint=rpc.step(history,allowed){text->
                        if(firstText in text && initial.isEmpty())initial=rpc.turnId
                    }
                    assertTrue("Native goal was not activated",run.native)
                    assertTrue("Missing first turn output",initial.isNotBlank())
                    assertTrue("Expected an autonomous second turn",rpc.turnId.isNotBlank() && initial!=rpc.turnId)
                    assertEquals("call_1",checkpoint.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
                    record(history,checkpoint,run)
                    assertEquals(finalText,rpc.step(history,allowed){}.getString("content"))
                    assertEquals("complete",readGoal(rpc.threadId,reader,writer).getString("status"))
                    run.current
                }
                assertEquals(calls.toString(),1,calls.count {it=="turn/start"})
                assertEquals(3,server.requestCount)
                val requests=List(3){checkNotNull(server.takeRequest(5,TimeUnit.SECONDS)).body.readUtf8()}
                assertTrue("Check 21 + 21 once" in requests[0])
                assertTrue(firstText in requests[1])
                assertTrue("function_call_output" in requests[2] && "call_1" in requests[2])

                val maintenance=CodexSession(projectKey=project,mutation=GoalMutation(completed,null))
                val offline=mutableListOf<String>()
                exchange(server.port,maintenance,offline){rpc,reader,writer->
                    rpc.step(JSONArray(),emptySet()){}
                    assertEquals(1,offline.count {it=="thread/goal/clear"})
                    writer.write(JSONObject().put("id",98766).put("method","thread/goal/get")
                        .put("params",JSONObject().put("threadId",completed.nativeThread)).toString())
                    writer.newLine()
                    writer.flush()
                    var answer:JSONObject
                    do {answer=JSONObject(checkNotNull(reader.readLine()))}while(answer.optInt("id")!=98766)
                    val result=answer.getJSONObject("result")
                    assertTrue(result.toString(),result.has("goal") && result.isNull("goal"))
                }
                assertFalse(offline.any {it in setOf("turn/start","thread/start","thread/resume")})
                assertEquals("Clearing a persisted goal must not start an inference",3,server.requestCount)
            }
        }finally{
            deleteCodexArchive(checkNotNull(codexWorkDir(app,project).parentFile))
        }
    }
}
