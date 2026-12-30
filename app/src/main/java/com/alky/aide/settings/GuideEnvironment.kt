package com.alky.aide

import android.content.Context
import android.os.Bundle
import java.util.UUID

internal fun Workspace.guideCommand(install:Boolean,sdk:String){
    require(sdk in setOf("36","37.2"))
    val store=context.getSharedPreferences("first-run",Context.MODE_PRIVATE)
    val id=UUID.randomUUID().toString()
    synchronized(store){
        val state=store.getString("envState","")
        val timeout=if(state=="installing")30*60_000L else 20_000L
        if(state in setOf("checking","installing") && System.currentTimeMillis()-store.getLong("envStart",0) in 0 until timeout)return
        store.edit().putString("envJob",id).putString("envSdk",sdk).remove("envDetails").putLong("envStart",System.currentTimeMillis())
            .putString("envState",if(install)"installing" else "checking").remove("envInfo").commit()
    }
    try{
        val script=if(install)setupToolchainScript(sdk,id) else
            "set -- '$sdk'\n"+context.assets.open("probe-termux.sh").bufferedReader().use {it.readLines().joinToString("\n")}
        dispatchTermux(id,script,install,if(install)uiString(R.string.pref_set_up_build_tools) else uiString(R.string.pref_check_build_tools),callbackHost="setup-guide")
    }catch(e:Exception){
        synchronized(store){if(store.getString("envJob",null)==id)store.edit().remove("envJob")
            .putString("envState","blocked").putString("envInfo",e.localizedMessage).commit()}
    }
}

internal fun finishGuideCommand(context:Context,id:String,result:Bundle?){
    val store=context.getSharedPreferences("first-run",Context.MODE_PRIVATE)
    synchronized(store){
        if(id!=store.getString("envJob",null))return
        val installing=store.getString("envState","")=="installing"
        val marker=result?.getString("stdout").orEmpty().lineSequence().lastOrNull {it.startsWith("AIDE_ENV=")}
        val ok=result?.getInt("exitCode",-1)==0 && result.getString("errmsg").isNullOrBlank()
        val missing=marker?.substringAfter('=')?.trim().orEmpty()
        val state=when {
            !ok->"blocked"
            installing->"verify"
            marker==null->"blocked"
            missing.isEmpty()->"ready"
            else->"missing"
        }
        val info=if(state=="missing")missing else if(state=="blocked")
            listOf(result?.getString("errmsg"),result?.getString("stderr")).filterNot {it.isNullOrBlank()}.joinToString("\n").takeLast(320) else ""
        val details=result?.getString("stdout").orEmpty().lineSequence().filter {it.startsWith("AIDE_TOOL ")}
            .take(12).joinToString("\n"){it.removePrefix("AIDE_TOOL ").take(300)}
        store.edit().putString("envDetails",details).putString("envState",state).putString("envInfo",info).remove("envJob").commit()
    }
}


internal suspend fun expireGuideRequest(store:android.content.SharedPreferences,id:String,state:String){
    if(state !in setOf("checking","installing"))return
    val timeout=if(state=="checking")20_000L else 30*60_000L
    kotlinx.coroutines.delay((store.getLong("envStart",0)+timeout-System.currentTimeMillis()).coerceIn(0,timeout))
    synchronized(store){
        if(store.getString("envJob",null)==id)store.edit().remove("envJob").putString("envState","blocked")
            .putString("envInfo",uiString(R.string.pref_termux_timed_out_try_again)).apply()
    }
}
