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
    SettingsSection(uiString(R.string.pref_voice_input)){
        SettingsChoice(uiString(R.string.pref_recognition_method),SpeechMode.entries.map {it.title},mode.title,when(mode){
            SpeechMode.Auto -> uiString(R.string.pref_prefer_the_local_model_then_android)
            SpeechMode.Offline -> uiString(R.string.pref_local_model_only_audio_stays_on)
            SpeechMode.System -> uiString(R.string.pref_system_speech_services_may_use_the)
        },optionLabel=::prefLabel){label->
            mode=SpeechMode.entries.first {it.title==label}
            model.select(ctx,mode)
        }
        SettingsInfo(uiString(R.string.pref_current_engine),options.preferred?.title?.let(::prefLabel) ?: if(mode==SpeechMode.System)uiString(R.string.pref_system_service_unavailable) else uiString(R.string.pref_local_model_not_installed),"mic")
    }
    SettingsSection(uiString(R.string.pref_on_device_speech_asr)){
        val info=when {
            options.installed -> uiString(R.string.speech_ready_size)
            model.hasModel(ctx) -> uiString(R.string.speech_runtime_missing)
            VoskRuntime.installed(ctx) -> uiString(R.string.pref_42_mb_download_120_mb_free)
            else -> uiString(R.string.speech_total_size)
        }
        SettingsInfo(uiString(R.string.pref_mandarin_vosk_0_22),listOf(info,model.notice).filter(String::isNotBlank).joinToString("\n"))
        if(!options.installed || model.progress!=null)SpeechDeployment()
        if(model.progress==null && (model.hasModel(ctx) || VoskRuntime.installed(ctx))){
            if(options.installed && mode==SpeechMode.System)SettingsAction(uiString(R.string.pref_enable_local_recognition)){
                mode=SpeechMode.Offline
                model.select(ctx,mode)
            }
            SettingsAction(uiString(R.string.pref_remove_local_model)){confirm=true}
        }
    }
    SettingsSection(uiString(R.string.pref_try_it)){
        var text by remember {mutableStateOf("")}
        SettingsForm {SpeechInput(text,{text=it},Modifier.fillMaxWidth(),hint=uiString(R.string.pref_tap_the_microphone_and_speak),maxLines=4)}
        SettingsInfo(uiString(R.string.pref_preview_only),uiString(R.string.pref_this_test_stays_out_of_chat))
    }
    if(confirm)WorkspaceDialog({confirm=false},uiString(R.string.pref_remove_local_model_619),text={
        Text(uiString(R.string.pref_reinstall_to_use_local_recognition_again))
    },confirmButton={WorkbenchButton({confirm=false;model.remove(ctx)}){Text(uiString(R.string.pref_remove))}},
        dismissButton={WorkbenchButton({confirm=false}){Text(uiString(R.string.pref_cancel))}})
}

@Composable internal fun SpeechDeployment(){
    val ctx=LocalContext.current
    val model=LocalSpeechModel
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)model.deploy(ctx,uri)
    }
    val enginePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)model.importEngine(ctx,uri)
    }
    val progress=model.progress
    if(progress!=null){
        SettingsForm {LinearProgressIndicator(Modifier.fillMaxWidth())}
        SettingsAction(progress,uiString(R.string.pref_tap_to_cancel),enabled=progress!="正在移除…"){model.cancel()}
    }else{
        val hasEngine=VoskRuntime.installed(ctx)
        val hasModel=model.hasModel(ctx)
        val download=when {
            hasModel -> R.string.speech_runtime_missing
            hasEngine -> R.string.pref_vosk_mandarin_about_42_mb_apache
            else -> R.string.speech_total_size
        }
        val local=remember(ctx){ctx.includesExtensions()}
        SettingsAction(uiString(if(local)R.string.aide_deploy else R.string.pref_download_and_install),
            uiString(if(local)R.string.aide_offline_speech else download)){model.deploy(ctx)}
        if(!hasEngine)SettingsAction(uiString(R.string.speech_import_engine),VoskRuntime.archive){
            enginePicker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))
        }
        if(!hasModel)SettingsAction(uiString(R.string.pref_import_from_zip),model.name+".zip"){picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}
    }
}
