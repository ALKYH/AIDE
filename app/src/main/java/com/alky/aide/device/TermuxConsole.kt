package com.alky.aide

import android.content.SharedPreferences
import android.os.Bundle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val consoleLimit=12_000

// Package transactions and commands still in flight from older builds
// share the same callback host.
internal fun finishTerminalCommand(prefs:SharedPreferences,id:String,result:Bundle?){
    if(TermuxPackages.finish(id,result))return
    val output=listOf("stdout","stderr","errmsg").mapNotNull {result?.getString(it)?.trimEnd()?.takeIf(String::isNotEmpty)}
        .joinToString("\n").takeLast(consoleLimit)
    val exit=result?.takeIf {it.containsKey("exitCode")}?.getInt("exitCode")
    val status=if(exit==null)"未收到退出码" else "退出码 $exit"
    synchronized(prefs){
        if(prefs.getString("terminalPending",null)==id)prefs.edit().remove("terminalPending")
            .putString("terminalOutput",listOf(status,output).filter(String::isNotBlank).joinToString("\n")).apply()
    }
}

@Composable internal fun GradleTaskLog(ws:Workspace,job:String,summary:String,running:Boolean){
    if(!running && !summary.contains('\n'))return
    TaskLog("构建日志",job,summary,running){
        if(running && job.isNotBlank())ws.context.externalMediaDirs.firstOrNull()?.let {
            File(it,"build-results/"+UUID.fromString(job)+".log")
        }else null
    }
}

/** Only an expanded, visible task owns a reader. Reuse chat's selectable,
 * scroll-following view instead of launching an interactive shell. */
@Composable internal fun TaskLog(label:String,job:String,summary:String,running:Boolean,file:()->File?){
    var expanded by remember(job){mutableStateOf(false)}
    val angle=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="任务日志箭头")
    WorkbenchButton({expanded=!expanded}){
        Text(if(expanded)"收起"+label else label)
        Spacer(Modifier.width(5.dp))
        Box(Modifier.graphicsLayer {rotationZ=angle.value}){Glyph("down",14)}
    }
    PanelExpansion(expanded){
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        val active=LocalPanelActive.current && expanded
        val log by rememberUpdatedState(file)
        val tail by produceState("",job,running,active,lifecycle){
            if(!active)return@produceState
            value=""
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
                do {
                    value=withContext(Dispatchers.IO){
                        try{log()?.let {readLogTail(it,consoleLimit)}.orEmpty()}
                        catch(e:java.io.IOException){e.localizedMessage.orEmpty()}
                        catch(e:SecurityException){e.localizedMessage.orEmpty()}
                        catch(e:IllegalStateException){e.localizedMessage.orEmpty()}
                        catch(_:IllegalArgumentException){"任务日志标识无效"}
                    }
                    if(running)delay(1800)
                }while(running)
            }
        }
        val details=remember(summary,tail){
            listOf(summary,tail).filter(String::isNotBlank).distinct().joinToString("\n\n").ifBlank {"等待任务输出…"}
        }
        FollowingLog(details,Modifier.fillMaxWidth().heightIn(max=180.dp).padding(horizontal=8.dp))
    }
}
