package com.alky.aide

import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import kotlin.system.exitProcess

/** Shell-only regression probe. The test APK can operate only the repository's disposable counter. */
object SkyBridgeBenchmark {
    @JvmStatic
    @Suppress("DEPRECATION")
    fun main(args:Array<String>) {
        if (Looper.getMainLooper()==null) Looper.prepareMainLooper()
        val bridge=SkyDeviceBridge(args.getOrNull(1)!="dump")
        val pkg="dev.aide.skytest"
        val uid=args[0].toInt()
        val caller=2000
        try {
            check(bridge.foreground(caller)==pkg)
            val window=bridge.window(pkg,uid,caller)
            fun observe()=JSONObject(bridge.observe(pkg,uid,window,caller))
            fun now()=SystemClock.elapsedRealtime()
            fun point(f:JSONObject,label:String):Pair<Int,Int>{
                val line=f.getString("controls").lines().single {it.startsWith("button [") && it.substringAfter("] ").equals(label,true)}
                val (x,y,r,b)=line.substringAfter("[").substringBefore("]").split(",").map(String::toInt)
                return (x+r)/2 to (y+b)/2
            }
            fun tap(f:JSONObject,label:String){
                val (x,y)=point(f,label)
                bridge.act(f.getString("frame"),1,x,y,0,0,"",caller)
            }
            val start=now()
            var frame=observe()
            check("Ready" in frame.getString("controls"))
            println("initialMs="+(now()-start)+" live="+bridge.liveConnected)
            if(args.getOrNull(1)=="live")check(bridge.liveConnected)
            repeat(6){index->
                val old=frame
                val t=now()
                tap(old,"Count")
                val reading=now()
                frame=observe()
                val end=now()
                check("Count = "+(index+1) in frame.getString("controls"))
                check(runCatching {tap(old,"Count")}.isFailure)
                println("step=$index actAndSettle=${reading-t} observe=${end-reading} total=${end-t}")
            }
            bridge.interrupt()
            check(!bridge.liveConnected)
            check(runCatching {tap(frame,"Count")}.isFailure)
            tap(observe(),"Secure")
            Thread.sleep(250)
            val failure=runCatching {observe()}.exceptionOrNull()
            check(failure?.message?.contains("非安全全屏")==true){ "Secure check: $failure" }
            println("PASS counter, replay, interrupt, secure")
        } catch(t:Throwable) {
            t.printStackTrace()
            bridge.cancel()
            exitProcess(1)
        }
        bridge.cancel()
        exitProcess(0)
    }
}
