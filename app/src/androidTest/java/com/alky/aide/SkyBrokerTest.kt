package com.alky.aide

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Requires a pre-authorized Shizuku and a fresh, visible tools/skydive-demo Activity. */
class SkyBrokerTest {
    @Test fun exerciseDemoOnly(){
        val flags=InstrumentationRegistry.getArguments()
        assumeTrue(flags.getString("skyBroker")=="1")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val pkg="dev.aide.skytest"
        val uid=checkNotNull(flags.getString("demoUid")).toInt()
        runBlocking {
            withTimeout(10000){while(!DeviceAccess.brokerReady())delay(100)}
            DeviceAccess.broker(context){api->
                try {
                    assertEquals(pkg,api.skyForeground())
                    val key=api.skyWindow(pkg,uid)
                    fun read()=JSONObject(api.skyObserve(pkg,uid,key))
                    var frame=read()
                    assertTrue("Ready" in frame.getString("controls"))
                    if(flags.getString("expectLive")=="1")assertTrue(frame.getBoolean("live"))
                    fun act(op:Int,x:Int=0,y:Int=0,endX:Int=0,endY:Int=0,text:String=""){
                        api.skyAct(frame.getString("frame"),op,x,y,endX,endY,text)
                        frame=read()
                    }
                    fun tap(label:String){
                        val line=frame.getString("controls").lines().single {it.substringAfter("] ").equals(label,true)}
                        val (l,t,r,b)=line.substringAfter("[").substringBefore("]").split(",").map(String::toInt)
                        act(1,(l+r)/2,(t+b)/2)
                    }
                    repeat(6){
                        val start=SystemClock.elapsedRealtime()
                        tap("Count")
                        assertTrue("Count = "+(it+1) in frame.getString("controls"))
                        android.util.Log.i("SkyQA","broker ms="+(SystemClock.elapsedRealtime()-start))
                    }
                    tap("[input]")
                    act(3,text="AIDE42")
                    tap("Apply")
                    assertTrue("Text = AIDE42" in frame.getString("controls"))
                    act(2,220,650,220,380)
                    delay(1200)
                    frame=read()
                    assertTrue("Scroll = " in frame.getString("controls"))
                    act(4)
                    assertTrue("Back received" in frame.getString("controls"))
                    api.skyInterrupt()
                    assertTrue(runCatching {tap("Count")}.isFailure)
                    frame=read()
                    assertTrue("Back received" in frame.getString("controls"))
                    val refused=runCatching {tap("Secure")}.exceptionOrNull()
                    assertTrue(refused.toString(),refused?.message?.contains("非安全全屏")==true)
                }finally {api.skyCancel()}
            }
        }
    }
}
