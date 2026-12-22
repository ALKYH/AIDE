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
    SettingsSection("phone-use · Android 调试") {
        if(!session.ready){
            SettingsInfo("连接调试应用","打开当前项目的调试沙箱，或选择主动接入调试桥的 Debug 应用。仅操作目标窗口。")
            if(targets.isNotEmpty()){
                SettingsChoice("调试目标",targets,selection)
                    {selection=it}
                SettingsAction("连接并打开应用",selection,enabled=selection.isNotBlank()){session.connect(selection)}
            }
            SettingsAction("重新查找调试应用",if(targets.isEmpty())"尚未找到独立调试目标" else null){refresh++}
            if(session.status.isNotEmpty())SettingsInfo("连接状态",session.status)
        }else{
            SettingsSwitch("本次连接启用 phone-use",session.skydiveEnabled,summary=session.targetName){session.skydiveEnabled=it}
            if(session.skydiveEnabled) {
                SettingsInfo("使用 Codex 执行模式","输入 /phone-use 和任务。画面及控件会发给当前模型服务，请勿展示敏感信息。每步操作需确认，断开后权限失效。")
                SettingsSwitch("允许发送画面和控件",session.allowInspect,summary="还需开启下方的沙箱观察权限。"){session.allowInspect=it}
                SettingsSwitch("允许逐步操作",session.allowInput,enabled=session.allowInspect,summary="沿用下方的沙箱交互权限。"){session.allowInput=it}
                key(session.lease,grants){
                    val port=AndroidSkydive(session){grants}
                    val scope=rememberCoroutineScope()
                    var preview by remember {mutableStateOf<SkyFrame?>(null)}
                    var loading by remember {mutableStateOf(false)}
                    var error by remember {mutableStateOf("")}
                    SettingsAction(if(loading)"正在读取…" else "本机预览",error.ifBlank {"仅在设备上显示，不发送给模型。"},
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
        if(session.ready || session.externalPackage!=null)SettingsAction("断开调试连接"){session.close()}
    }
}
