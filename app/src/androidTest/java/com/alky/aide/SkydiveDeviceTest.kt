package com.alky.aide

import android.content.*
import android.os.*
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Opt-in only: install the test APK from tools/skydive-demo and pass -e skyDemo 1.
class SkydiveDeviceTest {
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext
    private val foreground="dev.aide.skytest"
    private val flags=InstrumentationRegistry.getArguments()

    private fun exercise(sandbox:Boolean=false,block:suspend (SandboxSession,SkydiveTurn)->Unit) {
        assumeTrue(flags.getString("skyDemo")=="1")
        assertTrue("Demo missing",foreground in skydiveTargets(ctx))
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario->
            lateinit var session:SandboxSession
            val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
            scenario.onActivity {
                val ws=Workspace(it,"41696465-0000-4734-8461-000000001000")
                session=SandboxSession(ws,scope)
                if(sandbox){
                    ctx.cacheDir.resolve("sky-verify.apk").copyTo(ws.sandboxApk,overwrite=true)
                    session.connect()
                }else session.connect(foreground)
            }
            runBlocking {
                withContext(Dispatchers.Main) {
                    try {
                        repeat(100){if(!session.ready)delay(120)}
                        assertTrue(session.status,session.ready)
                        delay(850)
                        val all=toolGroups.values.flatten().toSet()
                        assertFalse(AndroidSkydive(session){all}.authorized(SkyTool.Observe))
                        if(sandbox)assertTrue(session.request(2).contains("Count"))
                        session.skydiveEnabled=true
                        session.allowInspect=true
                        assertFalse(AndroidSkydive(session){all}.authorized(SkyTool.Tap))
                        session.allowInput=true
                        val port=AndroidSkydive(session){all}
                        val turn=SkydiveTurn(port,SystemClock::elapsedRealtime)
                        assertEquals(5,turn.tools.size)
                        block(session,turn)
                        session.allowInput=false
                        assertFalse(port.authorized(SkyTool.Observe))
                        assertTrue(runCatching {turn.checkLive()}.isFailure)
                    } finally {
                        session.close()
                        scope.cancel()
                    }
                }
            }
        }
    }

    private fun tap(frame:SkyFrame,label:String):JSONObject {
        val line=frame.controls.lines().firstOrNull {it.substringAfter("] ")==label}
            ?: error("Missing "+label+" in "+frame.controls.take(400))
        val (l,t,r,b)=line.substringAfter("[").substringBefore("]").split(",").map(String::toInt)
        return JSONObject().put("frame",frame.id).put("x",(l+r)/2).put("y",(t+b)/2)
    }

    @Test fun nativeGuestActionsAndSecureWindow()=exercise { session,turn ->
        var n=0
        suspend fun act(tool:SkyTool,args:JSONObject=JSONObject()):SkyFrame {
            android.util.Log.i("SkyQA","step "+(n+1)+" "+tool)
            return try{turn.execute((++n).toString(),tool.wire,args){true}.frame}
            catch(e:Exception){error("step "+n+" "+tool+" "+e.message)}
        }
        val f=act(SkyTool.Observe)
        val point=tap(f,"Count")
        val after=act(SkyTool.Tap,point)
        assertTrue(after.controls.take(300),"Count = 1" in after.controls)
        assertTrue(after.jpeg!=f.jpeg)
        val replay=runCatching {session.request(11,Bundle().apply {
            putInt("op",3);putString("frame",f.id)
        },session.lease)}
        assertTrue(replay.exceptionOrNull()?.message.orEmpty().contains("失效"))
        val focus=act(SkyTool.Tap,tap(act(SkyTool.Observe),"输入框"))
        val typed=act(SkyTool.Type,JSONObject().put("frame",focus.id).put("text","AIDE42"))
        val sent=act(SkyTool.Tap,tap(typed,"Apply"))
        assertTrue(sent.controls.take(300),"Text = AIDE42" in sent.controls)
        val scrolled=act(SkyTool.Swipe,JSONObject().put("frame",sent.id)
            .put("x",220).put("y",680).put("endX",220).put("endY",380))
        assertTrue(scrolled.controls.take(300),"Scroll = " in scrolled.controls)
        delay(1400)
        val back=act(SkyTool.Back,JSONObject().put("frame",act(SkyTool.Observe).id))
        assertTrue(back.controls.take(300),"Back received" in back.controls)
        val secure=runCatching {act(SkyTool.Tap,tap(back,"Secure"))}.exceptionOrNull()
        assertTrue(secure.toString(),secure?.message.orEmpty().contains("无法复查"))
        assertTrue(runCatching {session.request(10,expectedLease=session.lease)}.isFailure)
    }

    @Test fun existingSandboxIsolation(){
        assumeTrue(flags.getString("skySandbox")=="1")
        exercise(true){session,turn->
            assertNull(session.externalPackage)
            assertTrue(runCatching {session.request(3)}.isFailure)
            val f=turn.execute("o","skydive_observe",JSONObject()){false}.frame
            val after=turn.execute("a","skydive_tap",tap(f,"Count")){true}
            assertTrue(after.frame.controls.take(300),"Count = 1" in after.frame.controls)
            session.skydiveEnabled=false
            assertFalse(session.allowInspect || session.allowInput)
            assertTrue(session.request(2).contains("Count = 1"))
        }
    }

    @Test fun rustAppServerRoundTrip() {
        assumeTrue(flags.getString("skyRust")=="1")
        exercise { _,turn ->
            withTimeout(100000) { withContext(Dispatchers.IO) { runRust(turn) } }
        }
    }

    // The test talks to the real private service over the production socket protocol. Only
    // the Responses endpoint is replaced, using adb reverse and non-sensitive demo data.
    private suspend fun runRust(turn:SkydiveTurn) {
        CodexRuntime.prepare(ctx).await()
        val pair=ParcelFileDescriptor.createSocketPair()
        val gate=CompletableDeferred<IBinder>()
        val bind=object:ServiceConnection {
            override fun onServiceConnected(name:ComponentName?,service:IBinder){gate.complete(service)}
            override fun onServiceDisconnected(name:ComponentName?){runCatching{pair[0].close()}}
        }
        check(ctx.bindService(Intent(ctx,CodexService::class.java),bind,Context.BIND_AUTO_CREATE))
        try {
            val key=chatDigest("skydive-demo")
            Messenger(withTimeout(15000){gate.await()}).send(Message.obtain(null,1).apply {
                data=Bundle().apply {
                    putParcelable("socket",pair[1]);putString("projectKey",key)
                    putString("baseUrl","http://127.0.0.1:19879/v1")
                }
            })
            pair[1].close()
            val rpc=CodexRpc(FileInputStream(pair[0].fileDescriptor).bufferedReader(),
                FileOutputStream(pair[0].fileDescriptor).bufferedWriter(),codexWorkDir(ctx,key).absolutePath,"gpt-5.4")
            rpc.session=CodexSession(projectKey=key,skydive=true)
            val history=JSONArray().put(msg("system",skyInstructions)).put(msg("user","Count once"))
            for(expected in listOf(SkyTool.Observe,SkyTool.Tap)){
                val reply=rpc.step(history,turn.tools){}
                val call=reply.getJSONArray("tool_calls").getJSONObject(0)
                val fn=call.getJSONObject("function")
                val id=call.getString("id")
                assertEquals(expected.wire,fn.getString("name"))
                val receipt=withContext(Dispatchers.Main){
                    turn.execute(id,expected.wire,JSONObject(fn.getString("arguments"))){true}
                }
                if(expected==SkyTool.Tap)assertTrue(receipt.frame.controls.take(300),"Count = 1" in receipt.frame.controls)
                history.put(reply).put(receipt.toolResult(id))
            }
            assertEquals("verified",rpc.step(history,turn.tools){}.getString("content"))
        }finally{
            pair.forEach {runCatching {it.close()}}
            ctx.unbindService(bind)
        }
    }
}
