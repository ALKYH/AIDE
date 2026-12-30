package com.alky.aide

import android.os.Bundle
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class AndroidSkydive(private val session:SandboxSession, private val grants:()->Set<String>):SkydivePort {
    private val lease=session.lease
    override val target=session.targetName
    override fun authorized(tool:SkyTool):Boolean {
        val allowed=grants()
        return tool!=SkyTool.OpenApp && session.ready && session.lease==lease && session.skydiveEnabled && session.allowInspect &&
            "sandbox_frame" in allowed && "sandbox_inspect" in allowed &&
            (tool==SkyTool.Observe || (session.allowInput && tool.grant in allowed))
    }
    // Wait for touch ripples and scroll settling. Re-sample only; never retry input.
    override suspend fun observe():SkyFrame {
        var previous:SkyFrame?=null
        repeat(9) {
            val frame=try {readFrame()} catch(e:IllegalStateException) {
                if(e.message!="页面更新中，请重新观察")throw e
                null
            }
            if(frame!=null && frame.jpeg==previous?.jpeg && frame.controls==previous.controls)return frame
            previous=frame
            delay(120)
        }
        return previous ?: error("页面仍在变化，请稍后重新观察")
    }

    private suspend fun readFrame():SkyFrame {
        check(authorized(SkyTool.Observe)){"授权已失效"}
        val packet=JSONObject(session.request(10,expectedLease=lease))
        val jpeg=packet.getString("jpeg")
        decodeSkyImage(jpeg,true)
        return SkyFrame(packet.getString("frame"),jpeg,packet.getString("controls"))
    }
    override suspend fun apply(action:SkyAction) {
        val args=Bundle()
        args.putString("frame",action.frame)
        args.putInt("op",when(action.op){
            SkyTool.Tap -> 3
            SkyTool.Type -> 4
            SkyTool.Swipe -> 8
            SkyTool.Back -> 9
            SkyTool.OpenApp,SkyTool.Observe -> error("观察不能作为操作")
        })
        for((key,value) in action.coordinates)
            args.putFloat(key,value/(if(key.endsWith("x",true))479f else 799f))
        if(action.op==SkyTool.Type)args.putString("text",action.text)
        session.request(11,args,lease)
        delay(if(action.op==SkyTool.Swipe)450L else 240L)
    }
}

@Composable internal fun SkydiveSettings(session:SandboxSession,grants:Set<String>) {
    val context=LocalContext.current
    var targets by remember { mutableStateOf(emptyList<String>()) }
    var refresh by remember { mutableIntStateOf(0) }
    var selection by remember { mutableStateOf("") }
    LaunchedEffect(refresh) {
        targets=withContext(Dispatchers.IO){skydiveTargets(context)}
        if(selection !in targets)selection=targets.firstOrNull().orEmpty()
    }
    SettingsSection(uiString(R.string.chat_step_android)) {
        if(!session.ready){
            SettingsInfo(uiString(R.string.chat_step_connect),uiString(R.string.chat_step_connect_hint))
            if(targets.isNotEmpty()){
                SettingsChoice(uiString(R.string.chat_step_target),targets,selection)
                    {selection=it}
                SettingsAction(uiString(R.string.chat_step_open),selection,enabled=selection.isNotBlank()){session.connect(selection)}
            }
            SettingsAction(uiString(R.string.chat_step_refresh),if(targets.isEmpty())uiString(R.string.chat_step_empty) else null){refresh++}
            if(session.status.isNotEmpty())SettingsInfo(uiString(R.string.chat_step_status),session.status)
        }else{
            SettingsSwitch(uiString(R.string.chat_step_enable),session.skydiveEnabled,summary=session.targetName){session.skydiveEnabled=it}
            if(session.skydiveEnabled) {
                SettingsInfo(uiString(R.string.chat_step_mode),uiString(R.string.chat_step_mode_hint))
                SettingsSwitch(uiString(R.string.chat_step_share),session.allowInspect,summary=uiString(R.string.chat_step_permissions)){session.allowInspect=it}
                SettingsSwitch(uiString(R.string.chat_step_actions),session.allowInput,enabled=session.allowInspect,summary=uiString(R.string.chat_step_control)){session.allowInput=it}
                key(session.lease,grants){
                    val port=AndroidSkydive(session){grants}
                    val scope=rememberCoroutineScope()
                    var preview by remember {mutableStateOf<SkyFrame?>(null)}
                    var loading by remember {mutableStateOf(false)}
                    var error by remember {mutableStateOf("")}
                    SettingsAction(if(loading)uiString(R.string.chat_reading) else uiString(R.string.chat_step_view),error.ifBlank {uiString(R.string.chat_step_preview)},
                        enabled=!loading && port.authorized(SkyTool.Observe)){
                        loading=true
                        scope.launch {
                            try {error="";preview=port.observe()}
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){error=e.message.orEmpty().take(150)}
                            finally {loading=false}
                        }
                    }
                    DialogRequest(preview){frame->SkydivePreview(frame){preview=null}}
                }
            }
        }
        if(session.ready || session.externalPackage!=null)SettingsAction(uiString(R.string.chat_step_disconnect)){session.close()}
    }
}
