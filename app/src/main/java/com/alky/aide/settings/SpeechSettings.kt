package com.alky.aide

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

@Composable internal fun SpeechSettings(){
    val ctx=LocalContext.current
    val model=LocalSpeechModel
    var mode by remember {mutableStateOf(model.mode(ctx))}
    val options=remember(model.revision,mode){SpeechOptions(ctx)}
    var confirm by remember {mutableStateOf(false)}
    SettingsSection("语音输入"){
        SettingsChoice("识别方式",SpeechMode.entries.map {it.title},mode.title,when(mode){
            SpeechMode.Auto -> "优先使用已部署的本地模型，其次尝试 Android 设备端服务。"
            SpeechMode.Offline -> "只使用 AIDE 本地模型，音频不离开设备。"
            SpeechMode.System -> "使用系统语音服务，听写时可能联网。"
        }){label->
            mode=SpeechMode.entries.first {it.title==label}
            model.select(ctx,mode)
        }
        SettingsInfo("当前引擎",options.preferred?.title ?: if(mode==SpeechMode.System)"系统服务不可用" else "等待部署本地模型","mic")
    }
    SettingsSection("本地语音识别 · ASR"){
        val info=when {
            options.installed -> "已部署 · 占用约 65 MB"
            else -> "下载约 42 MB · 请预留 120 MB 空间"
        }
        SettingsInfo("普通话 · Vosk 0.22",listOf(info,model.notice).filter(String::isNotBlank).joinToString("\n"))
        if(!options.installed || model.progress!=null)SpeechDeployment()
        else {
            if(mode==SpeechMode.System)SettingsAction("启用本地识别"){
                mode=SpeechMode.Offline
                model.select(ctx,mode)
            }
            SettingsAction("移除本地模型"){confirm=true}
        }
    }
    SettingsSection("试用"){
        var text by remember {mutableStateOf("")}
        SettingsForm {SpeechInput(text,{text=it},Modifier.fillMaxWidth(),hint="点麦克风试说一句",maxLines=4)}
        SettingsInfo("仅在本页预览","试说内容不会发送到对话。聊天、工作区和手机悬浮窗共用以上识别设置。")
    }
    if(confirm)WorkspaceDialog({confirm=false},"移除本地模型？",text={
        Text("移除后需要重新部署才能使用本地识别。「仅本地」模式不会改用系统识别。")
    },confirmButton={WorkbenchButton({confirm=false;model.remove(ctx)}){Text("移除")}},
        dismissButton={WorkbenchButton({confirm=false}){Text("取消")}})
}

@Composable internal fun SpeechDeployment(){
    val ctx=LocalContext.current
    val model=LocalSpeechModel
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)model.deploy(ctx,uri)
    }
    val progress=model.progress
    if(progress!=null){
        SettingsForm {LinearProgressIndicator(Modifier.fillMaxWidth())}
        SettingsAction(progress,"点按取消",enabled=progress!="正在移除…"){model.cancel()}
    }else{
        SettingsAction("下载并部署","Vosk 普通话 · 约 42 MB · Apache 2.0"){model.deploy(ctx)}
        SettingsAction("从 ZIP 导入",model.name+".zip"){picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}
    }
}
