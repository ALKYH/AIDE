package com.alky.aide

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import android.Manifest
import android.os.Build
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject
import rikka.shizuku.Shizuku

internal val screenOptions=listOf(RailOption("主屏","device"),RailOption("虚拟屏","tiles"))

internal fun phoneOverlayAllowed(context:Context)=runCatching {Settings.canDrawOverlays(context)}.getOrDefault(false)

internal fun openPhoneOverlaySettings(context:Context,launch:(Intent)->Unit):Boolean =
    listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,("package:"+context.packageName).toUri()),
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)).any {runCatching {launch(it)}.isSuccess}

@Composable internal fun PhoneSettings(settings:SharedPreferences,go:(String)->Unit,start:(()->Unit)?=null){
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val mode by pref(settings,"phone.access",phoneOff)
    val groups by pref(settings,"toolGroups",toolGroups.keys.joinToString(","))
    val denied by pref(settings,"agentDeniedTools","")
    val access=remember(mode,groups,denied){settings.phoneAccess()}
    var screen by pref(settings,phoneDisplayKey,"主屏")
    val virtual=screen=="虚拟屏"
    var canvasClick by pref(settings,"phone.canvasClick","off")
    var windowVision by pref(settings,"phone.windowVision","off")
    var share by pref(settings,"phone.share","off")
    var channel by pref(settings,"phone.channel","自动")
    var voice by pref(settings,"phone.voice","off")
    var interrupt by pref(settings,"phone.barge","off")
    var overlay by remember {mutableStateOf(false)}
    var broker by remember {mutableStateOf(false)}
    var rootBroker by remember {mutableStateOf(false)}
    var accessReady by remember {mutableStateOf(false)}
    var microphone by remember {mutableStateOf(false)}
    var note by remember {mutableStateOf("")}
    var advanced by rememberSaveable {mutableStateOf(false)}
    val address by pref(settings,"url","")
    val defaultModel by pref(settings,"model","")
    val model by pref(settings,"chatModel",defaultModel.ifBlank {offlineModel})
    val engine by pref(settings,"modelEngine",ModelEngine.Native.name)
    val provider=chatDigest("$engine:$address")
    val configured=address.isNotBlank() && model!=offlineModel && model.isNotBlank()
    var realtime by pref(settings,"phone.realtime.$provider","off")
    var liveModel by pref(settings,"phone.liveModel.$provider","gpt-realtime-2.1")
    val service=if(configured)(if(realtime=="on")liveModel else model)+" · "+address.toUri().host.orEmpty() else uiString(R.string.pref_local_shortcuts)
    fun refresh(){
        overlay=phoneOverlayAllowed(context)
        microphone=hasMicrophonePermission(context)
        accessReady=SkyAccessibility.connected!=null
        broker=runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)
        rootBroker=broker && DeviceAccess.rootBroker()
    }
    DisposableEffect(lifecycle){
        val resume=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_RESUME)refresh()}
        val received=Shizuku.OnBinderReceivedListener {refresh()}
        val died=Shizuku.OnBinderDeadListener {refresh()}
        val grant=Shizuku.OnRequestPermissionResultListener {code,result->
            if(code==4271){refresh();note=if(result==0)"" else uiString(R.string.pref_allow_aide_in_shizuku_341)}
        }
        lifecycle.addObserver(resume)
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(died)
        Shizuku.addRequestPermissionResultListener(grant)
        refresh()
        onDispose {
            lifecycle.removeObserver(resume)
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(died)
            Shizuku.removeRequestPermissionResultListener(grant)
        }
    }
    val mic=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        microphone=it
        voice=if(it)"on" else "off"
        note=if(it)"" else uiString(R.string.pref_microphone_unavailable_keyboard_input_still_works)
    }
    val active=phoneChannel(channel,broker,accessReady)
    val ready=access!=phoneOff && active!=null && overlay
    val canUseVirtual=Build.VERSION.SDK_INT>=34
    val usesImage=(!virtual && share=="on") ||
        (canUseVirtual && windowVision=="on" && (virtual || accessReady))
    fun system(intent:Intent){
        note=""
        runCatching {context.startActivity(intent)}.onFailure {note=uiString(R.string.pref_grant_access_in_system_settings)}
    }
    SettingsSection(uiString(R.string.pref_display)){
        SettingsInfo(uiString(R.string.pref_task_display),uiString(R.string.pref_default_for_manual_tasks_and_approval))
        if(canUseVirtual)SettingsForm {
            PreferenceRail(screenOptions,screen){screen=it;note=""}
            PanelSwap(virtual){side->
                Text(if(side)uiString(R.string.pref_runs_separately_but_shares_app_data)
                    else uiString(R.string.pref_use_this_display_view_or_stop),
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }else if(virtual)SettingsAction(uiString(R.string.pref_switch_to_main_display),uiString(R.string.pref_virtual_displays_require_android_14_or)){screen="主屏"}
        else SettingsInfo(uiString(R.string.pref_main_display),uiString(R.string.pref_android_14_or_later_required_for),"device")
    }
    SettingsSection(uiString(R.string.pref_phone_control)){
        SettingsChoice(uiString(R.string.pref_access),listOf(phoneOff,phoneWatch,phoneControl),access,
            if(virtual)uiString(R.string.pref_choose_allow_actions_for_a_virtual)
            else uiString(R.string.pref_control_labels_and_positions_are_sent),optionLabel=::prefLabel){value->
            settings.setPhoneAccess(value)
            note=""
        }
        SettingsLink("model",uiString(R.string.pref_model_services),service){go("模型服务")}
        PanelExpansion(!virtual){Column {
            var notePackage by pref(settings,NoteTargets.preference,"")
            val editors by produceState<List<SkyTarget>>(emptyList(),context){
                value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){NoteTargets.apps(context,true)}
            }
            val names=listOf(uiString(R.string.pref_detect_automatically))+editors.map {it.label}
            SettingsChoice(uiString(R.string.pref_notes_app),names,names[editors.indexOfFirst {it.pkg==notePackage}+1],
                uiString(R.string.pref_uses_the_system_browser_and_an)){
                notePackage=editors.getOrNull(names.indexOf(it)-1)?.pkg.orEmpty()
            }
            SettingsInfo(uiString(R.string.pref_web_research_and_notes),uiString(R.string.pref_queries_go_to_the_search_provider))
        }}
    }
    SettingsSection(uiString(R.string.pref_device_access)){
        val channels=if(virtual && channel!="无障碍")listOf("自动","Shizuku","Root")
            else listOf("自动","Shizuku","无障碍","Root")
        SettingsChoice(uiString(R.string.pref_control_method),channels,channel,
            if(virtual)when {
                channel=="无障碍"->uiString(R.string.pref_accessibility_alone_cannot_create_a_virtual)
                channel=="Root"->uiString(R.string.pref_first_use_may_require_root_manager)
                rootBroker->uiString(R.string.pref_shizuku_is_running_as_root_select)
                broker->DeviceAccess.brokerStatus()
                else->uiString(R.string.pref_requires_shizuku_or_root_automatic_never)
            }else when(active){
                "Root"->uiString(R.string.pref_prefers_root_shizuku_or_sui_using)
                "Shizuku"->uiString(R.string.pref_shizuku_sui_ready)
                "无障碍"->uiString(R.string.pref_accessibility_ready)
                else->uiString(R.string.pref_choose_one_method_automatic_prefers_shizuku)
            },optionLabel=::prefLabel){channel=it;note=""}
        val needsBroker=if(virtual)channel in listOf("自动","Shizuku") ||
            channel=="Root" && runCatching {Shizuku.pingBinder()}.getOrDefault(false) else channel!="无障碍" && active==null
        if(needsBroker && !broker)SettingsAction(uiString(R.string.pref_authorize_shizuku),DeviceAccess.brokerStatus()){
            note=""
            runCatching {
                if(!Shizuku.pingBinder())system(context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    ?: error(uiString(R.string.pref_start_shizuku_or_sui)))
                else Shizuku.requestPermission(4271)
            }.onFailure {note=uiString(R.string.pref_start_shizuku_or_sui_and_authorize)}
        }
        if(virtual || (channel!="Shizuku" && active==null))SettingsLink("device",
            if(accessReady)uiString(R.string.pref_accessibility_service) else uiString(R.string.pref_enable_accessibility),
            if(virtual){
                if(accessReady)uiString(R.string.pref_connected_reads_and_controls_the_virtual) else uiString(R.string.pref_enable_aide_accessibility_for_the_virtual)
            }else uiString(R.string.pref_use_android_accessibility_to_control_the)){
            system(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        SettingsLink("tiles",if(virtual)uiString(R.string.pref_virtual_display_overlay) else uiString(R.string.pref_overlay),if(virtual){
            if(overlay)uiString(R.string.pref_allowed_open_manually_from_the_tool) else uiString(R.string.pref_optional_preview_and_control_the_virtual)
        }else if(overlay)uiString(R.string.pref_allowed) else uiString(R.string.pref_display_over_other_apps_383)){
            note=if(openPhoneOverlaySettings(context,context::startActivity))"" else uiString(R.string.pref_allow_aide_to_display_overlays_in)
        }
        if(note.isNotEmpty())SettingsInfo(uiString(R.string.pref_permission_prompt),note)
    }
    SettingsSection(uiString(R.string.pref_session)){
        PanelExpansion(!virtual){Column {
            SettingsSwitch(uiString(R.string.pref_overlay_voice_input),voice=="on" && microphone,summary=uiString(R.string.pref_tap_the_microphone_to_dictate)){on->
                if(!on){voice="off";interrupt="off"}
                else if(hasMicrophonePermission(context)){microphone=true;voice="on"}
                else mic.launch(Manifest.permission.RECORD_AUDIO)
            }
            if(voice=="on" && microphone){
                if(SpeechOptions(context).preferred==SpeechEngine.Vosk)
                    SettingsSwitch(uiString(R.string.pref_interrupt_by_speaking),interrupt=="on",summary=uiString(R.string.pref_listen_through_the_microphone_while_running)){interrupt=if(it)"on" else "off"}
                else SettingsLink("mic",uiString(R.string.pref_speech_recognition),uiString(R.string.pref_local_vosk_required_for_voice_interruption)){go("语音识别")}
            }
        }}
        if(canUseVirtual && (virtual || share!="on")){
            SettingsSwitch(uiString(R.string.pref_window_screenshot_fallback),windowVision=="on",summary=uiString(R.string.pref_send_a_screenshot_to_the_model)){
                windowVision=if(it)"on" else "off"
                if(!it)canvasClick="off"
            }
            if(windowVision=="on")SettingsSwitch(uiString(R.string.pref_mark_canvas_automatically),canvasClick=="on",summary=uiString(R.string.pref_only_when_asked_tap_the_center)){
                canvasClick=if(it)"on" else "off"
            }
        }
        if(!virtual)SettingsSwitch(uiString(R.string.pref_share_screen_images),share=="on",summary=if(share=="on")uiString(R.string.pref_prefer_sending_only_the_target_window) else uiString(R.string.pref_use_controls_by_default_enable_for)){on->
            share=if(on)"on" else "off"
        }
        SettingsAction(if(advanced)uiString(R.string.pref_collapse_execution_settings) else uiString(R.string.pref_execution_settings),if(configured)uiString(R.string.pref_multi_step_planning_quick_taps_and) else uiString(R.string.pref_planning_and_quick_taps)){advanced=!advanced}
        PanelExpansion(advanced){Column {
            var plans by pref(settings,"phone.plan","on")
            var quick by pref(settings,"phone.quick","on")
            SettingsSwitch(uiString(R.string.pref_multi_step_planning),plans=="on",summary=uiString(R.string.pref_execute_while_planning_and_verify_searches)){plans=if(it)"on" else "off"}
            SettingsSwitch(uiString(R.string.pref_local_quick_taps),quick=="on"){quick=if(it)"on" else "off"}
            if(configured){
                val capabilities by pref(settings,"modelCapabilities."+chatDigest(address),"{}")
                val low=remember(capabilities,model){runCatching {
                    val levels=JSONObject(capabilities).optJSONArray(model)
                    levels!=null && (0 until levels.length()).any {levels.optString(it)=="low"}
                }.getOrDefault(false)}
                var speed by pref(settings,"phone.low."+chatDigest("$engine:$address:$model"),"off")
                if(low && realtime!="on"){
                    SettingsSwitch(uiString(R.string.pref_prefer_speed),speed=="on"){speed=if(it)"on" else "off"}
                }
                SettingsSwitch(uiString(R.string.pref_live_vision_connection),realtime=="on",summary=uiString(R.string.pref_fall_back_to_the_chat_model)){realtime=if(it)"on" else "off"}
                if(realtime=="on")SettingsForm {Field(liveModel,{liveModel=it.take(128)},uiString(R.string.pref_live_model_id))}
                key(provider,model,liveModel,realtime,speed,virtual,usesImage){
                    val host=LocalActivity.current as ComponentActivity
                    val scope=rememberCoroutineScope()
                    var testing by remember {mutableStateOf(false)}
                    var result by remember {mutableStateOf("")}
                    SettingsAction(if(testing)uiString(R.string.pref_verifying) else uiString(R.string.pref_test_model_connection),result.ifBlank {if(usesImage)uiString(R.string.pref_verify_vision_and_tools_using_a) else uiString(R.string.pref_test_tools_with_simulated_controls_without)},!testing){
                        testing=true
                        scope.launch {
                            try {
                                val token=ViewModelProvider(host)[ModelSession::class.java].key(context,address)
                                result=checkSkyApi(context,ModelEngine.valueOf(engine),address,model,token,
                                    low && speed=="on",liveModel.trim().takeIf {realtime=="on"},!usesImage)
                            }catch(e:TimeoutCancellationException){result=uiString(R.string.pref_verification_timed_out)}
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){result=skyFailure(e,uiString(R.string.pref_connection_failed))}
                            finally {testing=false}
                        }
                    }
                }
            }
        }}
        if(virtual)SettingsInfo(uiString(R.string.pref_preview_and_control),uiString(R.string.pref_runs_in_the_background_without_sharing),"chat")
        else {
            SettingsInfo(uiString(R.string.pref_stop_actions),uiString(R.string.pref_hold_the_floating_button_or_tap))
            if(start!=null)SettingsAction(uiString(R.string.pref_start_overlay),enabled=ready,click=start)
        }
    }
}
