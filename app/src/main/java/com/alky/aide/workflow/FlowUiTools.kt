package com.alky.aide

import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** JobService never launches an activity. Reuse only a matching, already authorized
 * session. Otherwise wait for a user to open this conversation from the status UI. */
internal class FlowUiTools(
    private val ws:Workspace,
    private val thread:String,
    private val model:FlowModel,
    private val timeline:ChatTimeline,
    private val reconnect:suspend ()->Unit
) {
    private val settings=ws.context.getSharedPreferences("studio",0)
    private val binding=SkyBinding(ws.projectId,thread)
    private fun host()=FlowChatGate.host?.takeIf { it.project==ws.projectId && binding==SkyBinding.current(ws.context) }
    private val session=host()?.sandbox?.takeIf {it.ready}
    private val lease=session?.lease
    private val delegated=mutableSetOf<Pair<String,String>>()
    val connected get()=session!=null && host()?.sandbox===session && session.ready && session.lease==lease

    fun available()=buildSet {
        if(settings.phoneAccess()!=phoneOff && !connected)add(phoneTool)
        if(!ws.isDeviceProject){
            add("install_apk")
            if(ws.isRepository){
                add("sandbox_open")
                if(connected){
                    add("sandbox_close")
                    if(session?.allowInspect==true)addAll(setOf("sandbox_inspect","sandbox_frame"))
                    if(session?.allowInput==true)addAll(setOf("sandbox_tap","sandbox_type","sandbox_swipe","sandbox_back"))
                }
            }
        }
    }

    private suspend fun window():FlowChatGate.Host {
        if(host()?.visible?.invoke(thread)!=true)reconnect()
        return checkNotNull(host()?.takeIf {it.visible(thread)}){"请返回工作流对话继续"}
    }

    suspend fun phone(card:String,args:JSONObject,history:String,meter:TurnMeter,checkPermission:()->Boolean):String {
        val app=ws.context
        if(binding!=SkyBinding.current(app) || !SkyDeviceService.inConversation(app))window()
        check(binding==SkyBinding.current(app) && settings.phoneAccess()!=phoneOff && checkPermission()){"手机操作会话或权限已变化"}
        val receipt=invokePhoneTool(app,timeline,card,args,delegated,PhoneParent(binding,history),
            false,model.address,model.model,model.backend,meter::record){request->
            if(!checkNotNull(request.handoff).started){
                val ui=checkNotNull(host()?.takeIf {it.visible(thread)}){"请回到工作流对话授权手机操作"}
                ui.phone(request)
            }
        }
        check(receipt.state=="ok"){receipt.detail}
        return receipt.detail
    }

    suspend fun install(approve:suspend (String)->Unit,permitted:()->Boolean):String {
        suspend fun digest()=withContext(Dispatchers.IO){
            check(ws.readyToInstall){"请先构建当前项目"}
            apkFileSha256(ws.artifact).also {check(previewFileDigest(ws.previewReceipt())==it){"安装包已变化，请重新构建"}}
        }
        val before=digest()
        approve("在系统安装器中确认安装已验证的预览 APK。")
        val ui=window()
        check(before==digest() && permitted() && host()===ui && ui.visible(thread)){"安装包、会话或授权已变化"}
        ui.install(ws.artifact)
        return "已打开系统安装器，等待用户确认。尚未验证安装结果。"
    }

    suspend fun sandbox(name:String,args:JSONObject,permitted:()->Boolean):String {
        if(name=="sandbox_open"){
            val ui=window()
            check(permitted() && !ui.dirty()){"工作区或权限已变化"}
            ui.sandbox.show()
            return "已打开沙箱面板"
        }
        val current=checkNotNull(session)
        check(connected && permitted()){"调试沙箱连接或权限已变化"}
        return when(name){
            "sandbox_close"->{current.close();"已关闭沙箱"}
            "sandbox_inspect"->{
                check(current.allowInspect)
                current.request(2,expectedLease=lease).ifBlank {"没有可见文本控件"}
            }
            "sandbox_frame"->{
                check(current.allowInspect)
                current.request(7,expectedLease=lease).also {
                    check(it.startsWith("/9j/") && it.length in 32..310000 && connected && current.allowInspect){"沙箱画面无效或授权已变化"}
                }
            }
            else->{
                check(current.allowInput)
                when(name){
                    "sandbox_back"->current.request(9,expectedLease=lease)
                    "sandbox_type"->{
                        val text=args.getString("text")
                        require(text.length<=512)
                        current.request(4,Bundle().apply {putString("text",text)},lease)
                    }
                    "sandbox_tap","sandbox_swipe"->{
                        val swipe=name=="sandbox_swipe"
                        val points=Bundle()
                        for(key in if(swipe)listOf("x","y","endX","endY") else listOf("x","y")){
                            val max=if(key.endsWith("x",true))479 else 799
                            val value=args.getInt(key)
                            require(value in 0..max){"坐标超出沙箱"}
                            points.putFloat(key,value.toFloat()/max)
                        }
                        current.request(if(swipe)8 else 3,points,lease)
                    }
                    else->error("未知调试操作")
                }
            }
        }
    }

    fun syncFrame(input:JSONArray,frame:String?,permitted:Boolean) {
        if(frame==null && connected && session?.allowInspect==true && permitted)return
        for(i in input.length()-1 downTo 0)if(input.getJSONObject(i).optJSONArray("content")!=null)input.remove(i)
        if(frame!=null && !model.offline && connected && session?.allowInspect==true && permitted){
            val image=JSONObject().put("type","image_url").put("image_url",JSONObject().put("url","data:image/jpeg;base64,"+frame))
            input.put(JSONObject().put("role","user").put("content",JSONArray().put(image)))
        }
    }
}
