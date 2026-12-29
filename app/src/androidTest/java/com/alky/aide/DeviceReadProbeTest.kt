package com.alky.aide

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in on an isolated emulator with an already authorized Shizuku/Sui or su. */
class DeviceReadProbeTest {
    @Test fun traverseWhileAnotherBrokerIsBusy(){
        val probe=InstrumentationRegistry.getArguments().getString("deviceReadProbe")
        assumeTrue(Build.HARDWARE=="ranchu" && probe in listOf("1","su"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val settings=context.getSharedPreferences("studio",0)
        val previous=settings.getString(directoryModeKey,null)
        runBlocking {
            if(probe=="1"){
                if(InstrumentationRegistry.getArguments().getString("requestBroker")=="1"){
                    withTimeout(5000){while(!rikka.shizuku.Shizuku.pingBinder())delay(100)}
                    if(!DeviceAccess.brokerReady()){
                        InstrumentationRegistry.getInstrumentation().runOnMainSync {
                            rikka.shizuku.Shizuku.requestPermission(4271)
                        }
                    }
                }
                withTimeout(45_000){while(!DeviceAccess.brokerReady())delay(100)}
            }else check(!DeviceAccess.rootBroker()){"su probe requires no root broker"}
            val mode=if(probe=="su" || DeviceAccess.rootBroker())DeviceMode.ROOT else DeviceMode.SHIZUKU
            val started=SystemClock.elapsedRealtime()
            try {
                settings.edit().putString(directoryModeKey,mode.name).commit()
                val agent=ToolReviewGate(settings)
                if(mode==DeviceMode.ROOT){
                    assertTrue(DeviceAccess.verifyRoot(context).contains("UID 0"))
                    agent.select(ExecutionAccess.Full,verified=true)
                }
                suspend fun read(index:Int){
                    val path=if(index%2==0)"/system" else "/system/bin"
                    val result=if(mode==DeviceMode.ROOT && index%3==0)
                        DeviceAccess.listRoot(context,path,agent)
                    else DeviceAccess.listDirectory(context,path,mode)
                    val expected=if(index%2==0)"bin" else "sh"
                    assertTrue(result.lineSequence().any {it.trimEnd('/')==expected})
                }
                repeat(16){
                    read(it)
                    if(it==5 && InstrumentationRegistry.getArguments().getString("interruptReader")=="1"){
                        Log.i("AideReadProbe","reader ready for disconnect")
                        delay(2500)
                    }
                }
                coroutineScope {(0..3).map {async {read(it)}}.awaitAll()}
                if(probe=="1"){
                    DeviceAccess.broker(context,mode==DeviceMode.ROOT){service->
                        // Reads must not queue behind an active phone-use session.
                        mode.checkDirectoryUid(service.identity())
                        withTimeout(8_000){read(20)}
                    }
                    read(21)
                }
                settings.edit().putString(directoryModeKey,DeviceMode.STANDARD.name).commit()
                val denied=runCatching {DeviceAccess.listDirectory(context,"/system",mode)}
                assertTrue(denied.exceptionOrNull() is IllegalStateException)
                Log.i("AideReadProbe","mode=$mode reads="+(if(probe=="1")22 else 20)+
                    " elapsedMs="+(SystemClock.elapsedRealtime()-started))
            }finally{
                settings.edit().putString(directoryModeKey,previous).commit()
            }
        }
    }
}
