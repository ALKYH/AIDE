package com.alky.aide

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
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
    ActionIcon("mic","语音输入",onClick=rememberSpeechLauncher(draft,owner))
}

@Composable internal fun rememberSpeechLauncher(draft:SpeechDraft,owner:Any?):()->Unit{
    val keyboard=LocalSoftwareKeyboardController.current
    var open by remember(owner,draft.field.text,draft.field.selection){mutableStateOf(false)}
    if(open)SpeechDialog({open=false}){spoken->
        val next=insertSpeech(draft.field,spoken,draft.limit)
        if(next!=null){
            open=false
            draft.change(next)
        }
        next!=null
    }
    return {keyboard?.hide();open=true}
}

internal fun hasMicrophonePermission(context:Context)=
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED

@Composable private fun SpeechDialog(dismiss:()->Unit,accept:(String)->Boolean){
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val model=LocalSpeechModel
    val options=remember(model.revision){SpeechOptions(context)}
    val system=options.system
    var engine by remember {mutableStateOf(options.preferred)}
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
    fun choose(source:SpeechEngine){
        engine=source
        start()
    }
    LaunchedEffect(Unit){if(engine!=null && engine!=SpeechEngine.System)start()}

    val attempt=session
    val phase=attempt?.let {key(it){it.phases.collectAsState().value}}
    val preview=attempt?.let {key(it){it.previews.collectAsState().value}}.orEmpty()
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
            attempt.start(context,engine ?: return@LaunchedEffect)
        }
        LaunchedEffect(attempt,phase){
            when(phase){
                SpeechPhase.Starting,SpeechPhase.Finishing -> {
                    delay(if(phase==SpeechPhase.Starting && engine!=SpeechEngine.Vosk)5_000 else 12_000)
                    attempt.timeout()
                }
                SpeechPhase.Listening -> {delay(45_000);attempt.finish()}
                else -> Unit
            }
        }
    }

    val failed=attempt!=null && phase==SpeechPhase.Failed
    val status=when {
        engine==null -> when{
            options.installed -> "本地模型已就绪。"
            options.mode==SpeechMode.Offline -> "请先部署本地普通话模型。"
            else -> "未找到可用的语音服务，可部署本地普通话模型。"
        }
        denied -> "麦克风权限未开启。允许 AIDE 使用麦克风后，请重新启动语音输入。"
        requesting -> "等待麦克风权限…"
        failed -> attempt.error
        phase==SpeechPhase.Listening -> "请说话，停顿后自动结束。"
        phase==SpeechPhase.Finishing -> "正在识别…"
        phase==SpeechPhase.Starting || engine!=SpeechEngine.System -> "正在准备麦克风…"
        else -> "系统语音服务可能联网处理音频。识别结果只会填入草稿。"
    }
    WorkspaceDialog(::cancel,"语音输入",text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            engine?.let {Text("普通话 · "+it.title,
                style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)}
            Text(status,Modifier.semantics {liveRegion=LiveRegionMode.Polite})
            if(attempt?.active==true){
                top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth())
                if(preview.isNotBlank())Text(preview,style=MaterialTheme.typography.bodyLarge)
            }
            if(!denied && !requesting && (failed || phase==null)){
                if(failed && preview.isNotBlank()){
                    Text(preview,style=MaterialTheme.typography.bodyLarge)
                    WorkbenchButton({latestAccept(preview)}){Text("将临时结果填入草稿")}
                }
                if(!options.installed){
                    if(model.notice.isNotEmpty())Text(model.notice)
                    SpeechDeployment()
                }else if(engine!=SpeechEngine.Vosk){
                    WorkbenchButton({choose(SpeechEngine.Vosk)}){Text("用本地识别")}
                }
                if(engine==SpeechEngine.System && options.device)
                    WorkbenchButton({choose(SpeechEngine.Device)}){Text("重试设备端识别")}
                if(failed && engine!=SpeechEngine.System && system)
                    Text("也可以改用系统识别，语音服务可能联网处理音频。",
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    },confirmButton={
        when {
            denied -> WorkbenchButton(::settings){Text("去设置")}
            failed && engine!=SpeechEngine.System && system -> WorkbenchButton({choose(SpeechEngine.System)}){Text("用系统识别")}
            failed -> WorkbenchButton(::start){Text("重试")}
            attempt!=null && phase==SpeechPhase.Listening -> WorkbenchButton(attempt::finish){Text("说完了")}
            phase==null && engine==SpeechEngine.System -> WorkbenchButton(::start,enabled=!requesting){Text("开始听写")}
        }
    },dismissButton={
        WorkbenchButton(::cancel){Text("取消")}
        if(!denied && !requesting && failed && engine!=SpeechEngine.System && system)
            WorkbenchButton(::start){Text("重试")}
    })
}
