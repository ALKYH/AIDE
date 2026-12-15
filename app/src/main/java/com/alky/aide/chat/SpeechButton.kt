package com.alky.aide

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable internal fun SpeechButton(draft:SpeechDraft,owner:Any?){
    val keyboard=LocalSoftwareKeyboardController.current
    var preferSystem by remember(owner){mutableStateOf(false)}
    var open by remember(owner,draft.field.text,draft.field.selection){mutableStateOf(false)}
    ActionIcon("mic","语音输入"){keyboard?.hide();open=true}
    if(open)SpeechDialog(preferSystem,{preferSystem=it},{open=false}){spoken->
        val next=insertSpeech(draft.field,spoken,draft.limit)
        if(next!=null){
            open=false
            draft.change(next)
        }
        next!=null
    }
}

internal fun hasMicrophonePermission(context:Context)=
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED

@Composable private fun SpeechDialog(preferSystem:Boolean,selectSystem:(Boolean)->Unit,dismiss:()->Unit,accept:(String)->Boolean){
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val device=remember {Build.VERSION.SDK_INT>=31 && runCatching {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }.getOrDefault(false)}
    val system=remember {runCatching {SpeechRecognizer.isRecognitionAvailable(context)}.getOrDefault(false)}
    var local by remember {mutableStateOf(device && !(system && preferSystem))}
    var session by remember {mutableStateOf<SpeechSession?>(null)}
    var denied by remember {mutableStateOf(false)}
    var requesting by remember {mutableStateOf(false)}
    val latestAccept by rememberUpdatedState(accept)
    fun begin(){session=SpeechSession {latestAccept(it)}}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        if(requesting){
            requesting=false
            if(granted)begin() else denied=true
        }
    }
    fun start(){
        if(hasMicrophonePermission(context))begin()
        else {
            requesting=true
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun cancel(){requesting=false;session?.close();dismiss()}
    fun settings(){
        cancel()
        val intent=Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,("package:"+context.packageName).toUri())
        runCatching {context.startActivity(intent)}
    }
    fun choose(onDevice:Boolean){
        local=onDevice
        selectSystem(!onDevice)
        start()
    }
    LaunchedEffect(Unit){if(local)start()}

    val attempt=session
    if(attempt!=null){
        DisposableEffect(attempt,lifecycle){
            val observer=LifecycleEventObserver {_,event->
                if(event==Lifecycle.Event.ON_PAUSE && attempt.active)cancel()
            }
            lifecycle.addObserver(observer)
            onDispose {lifecycle.removeObserver(observer);attempt.close()}
        }
        LaunchedEffect(attempt){
            lifecycle.currentStateFlow.first {it==Lifecycle.State.RESUMED}
            attempt.start(context,local)
        }
        LaunchedEffect(attempt,attempt.phase){
            when(attempt.phase){
                SpeechPhase.Starting,SpeechPhase.Finishing -> {
                    delay(if(attempt.phase==SpeechPhase.Starting)5_000 else 12_000)
                    attempt.timeout()
                }
                SpeechPhase.Listening -> {delay(45_000);attempt.finish()}
                else -> Unit
            }
        }
    }

    val phase=attempt?.phase
    val failed=phase==SpeechPhase.Failed
    val status=when {
        !device && !system -> "未找到语音识别服务，请在系统中安装或启用语音输入服务。"
        denied -> "麦克风权限未开启。允许 AIDE 使用麦克风后，再点语音输入。"
        requesting -> "等待麦克风权限…"
        failed -> attempt.error
        phase==SpeechPhase.Listening -> "请说话，停顿后自动结束。"
        phase==SpeechPhase.Finishing -> "正在识别…"
        phase==SpeechPhase.Starting || local -> "正在准备麦克风…"
        else -> "系统语音服务可能联网处理音频。识别结果只会填入草稿。"
    }
    WorkspaceDialog(::cancel,"语音输入",text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(device || system)Text(if(local)"普通话 · 设备端识别" else "普通话 · 系统识别",
                style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
            Text(status,Modifier.semantics {liveRegion=LiveRegionMode.Polite})
            if(attempt?.active==true){
                top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth())
                if(attempt.preview.isNotBlank())Text(attempt.preview,style=MaterialTheme.typography.bodyLarge)
            }
            if(failed && local && system)Text("也可以改用系统识别，语音服务可能联网处理音频。",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    },confirmButton={
        when {
            denied -> WorkbenchButton(::settings){Text("去设置")}
            failed && local && system -> WorkbenchButton({choose(false)}){Text("用系统识别")}
            failed -> WorkbenchButton(::start){Text("重试")}
            phase==SpeechPhase.Listening -> WorkbenchButton(attempt::finish){Text("说完了")}
            phase==null && system && !local -> WorkbenchButton(::start,enabled=!requesting){Text("开始听写")}
        }
    },dismissButton={
        WorkbenchButton(::cancel){Text("取消")}
        if(!denied && !requesting){
            if(failed && local && system)WorkbenchButton(::start){Text("重试")}
            if(device && !local && (failed || phase==null))WorkbenchButton({choose(true)}){Text("用设备识别")}
        }
    })
}
