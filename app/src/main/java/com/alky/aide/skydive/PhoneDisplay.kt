package com.alky.aide

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.selects.select
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Only the originating tool card can present or control this session. No display id comes from the model. */
internal object PhoneDisplayControl {
    private val current=MutableStateFlow<PhoneDisplaySession?>(null)
    val session=current.asStateFlow()
    fun attach(value:PhoneDisplaySession){check(current.compareAndSet(null,value))}
    fun detach(value:PhoneDisplaySession){current.compareAndSet(value,null)}
}

/** Bound to one privileged display for its entire lifetime. No operation targets the default display. */
internal class PhoneDisplay(internal val context:Context,private val config:SkyLaunch,
    internal val raw:VirtualScreen,private val service:SkyAccessibility){
    val id=raw.id.also {require(it>0)}
    private val windows=SkyWindowScope(id)
    private val prefs=context.getSharedPreferences("studio",0)
    private val gate=ToolReviewGate(prefs)
    @Volatile var session:PhoneDisplaySession?=null
    @Volatile var target:SkyTarget?=null
        private set
    val ready get()=raw.ready && raw.id==id && SkyAccessibility.connected===service
    fun checkAccess(){
        check(ready && config.virtual && !config.readOnly && config.validFor(prefs) &&
            config.binding==SkyBinding.current(context) && context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            gate.deviceAllowed(SkyTool.Observe.wire,org.json.JSONObject())){"虚拟屏幕或设备授权已变化"}
    }
    fun launch(destination:SkyTarget){
        checkAccess()
        check(session?.automatic==true)
        session?.invalidateFrame()
        raw.launch(destination)
        target=destination
    }
    fun confirm(destination:SkyTarget){
        if(target==destination)return
        checkAccess()
        check(session?.automatic==true)
        session?.invalidateFrame()
        raw.confirm(destination.pkg,destination.uid)
        target=destination
    }
    fun checkWindow(pkg:String){
        check(ready && session?.automatic==true && target?.pkg==pkg){skyStaleFrame}
    }
    fun inject(pkg:String,op:Int,x:Int,y:Int,endX:Int,endY:Int){
        checkAccess()
        val selected=checkNotNull(target)
        checkWindow(pkg)
        raw.inject(pkg,selected.uid,op,x,y,endX,endY)
    }

    // Local card preview does not go to the LLM. Block confidential fields, system dialogs,
    // covered windows and unresolved ownership, even for user-initiated gestures.
    fun visible():Pair<SkyTarget,Int>? {
        checkAccess()
        val selected=target ?: return null
        val all=windows.windows(service)
        val win=windows.application(all) ?: return null
        if(win.isInPictureInPictureMode || all.any {it.layer>win.layer})return null
        val root=win.root ?: return null
        if(root.packageName?.toString()!=selected.pkg || root.windowId!=win.id)return null
        var remaining=350
        fun safe(node:AccessibilityNodeInfo,depth:Int):Boolean {
            if(--remaining<0 || depth>32 || node.isPassword || node.windowId!=win.id ||
                (android.os.Build.VERSION.SDK_INT>=34 && node.isAccessibilityDataSensitive))return false
            if(!node.isVisibleToUser && depth!=0)return true
            if(SkyVisual.blocked(listOfNotNull(node.text,node.hintText,node.contentDescription).joinToString(" ").take(512)))return false
            for(i in 0 until node.childCount)if(!safe(node.getChild(i) ?: return false,depth+1))return false
            return true
        }
        return if(safe(root,0))selected to win.id else null
    }
    fun manualInput(proof:Pair<SkyTarget,Int>,op:Int,x:Int,y:Int,endX:Int,endY:Int){
        check(visible()==proof && session?.manual?.value==true){"窗口已改变，请确认预览"}
        val tool=when(op){1->SkyTool.Tap;2->SkyTool.Swipe;4->SkyTool.Back;else->error("无效手势")}
        check(gate.deviceAllowed(tool.wire,org.json.JSONObject())){"当前规则不允许此操作"}
        raw.inject(proof.first.pkg,proof.first.uid,op,x,y,endX,endY)
    }
}

internal class PhoneDisplaySession(val card:String,private val display:PhoneDisplay,private val scope:CoroutineScope,
    private val end:()->Unit,private val alert:(String)->Unit){
    // The service owns this optional surface. A card leaving composition must
    // neither close the window nor cancel the user's background task.
    private val main=Handler(Looper.getMainLooper())
    private val showing=MutableStateFlow(false)
    val floating=showing.asStateFlow()
    private var overlay:PhoneDisplayOverlay?=null
    private val closed=AtomicBoolean()
    private val taking=MutableStateFlow(false)
    private val requested=AtomicBoolean()
    @Volatile private var started=false
    private val waiting=MutableStateFlow<String?>(null)
    private val image=MutableStateFlow<Bitmap?>(null)
    private val label=MutableStateFlow("正在准备虚拟屏幕")
    private val question=MutableStateFlow<String?>(null)
    val manual=taking.asStateFlow()
    val paused=waiting.asStateFlow()
    val frame=image.asStateFlow()
    val status=label.asStateFlow()
    val prompt=question.asStateFlow()
    private val take=Channel<Unit>(Channel.CONFLATED)
    private val go=Channel<Unit>(Channel.CONFLATED)
    private val inputBusy=AtomicBoolean()
    private val settled=MutableStateFlow(false)
    val canResume=settled.asStateFlow()
    private var drained:Boolean
        get()=settled.value
        set(value){settled.value=value}
    val windowToken get()=proof?.second
    @Volatile private var proof:Pair<SkyTarget,Int>?=null
    @Volatile private var preview:Job?=null
    private class Approval(val text:String,val result:CompletableDeferred<Boolean>)
    private val pending=AtomicReference<Approval?>()
    private var number=0
    val automatic get()=!closed.get() && !taking.value && waiting.value==null && display.session===this
    fun state(text:String){if(automatic && question.value==null)label.value=text}
    fun invalidateFrame(){proof=null;image.value=null}
    fun attach(){
        PhoneDisplayControl.attach(this)
        display.session=this
        preview=scope.launch(Dispatchers.IO){
            image.subscriptionCount.map {it>0}.distinctUntilChanged().collectLatest {watch->
                invalidateFrame()
                if(!watch)return@collectLatest
                try {
                    while(isActive && !closed.get()){
                        val next=try {
                            val check=display.visible()
                            val bytes=check?.let {display.raw.preview(it.first.pkg,it.first.uid)}
                            if(bytes==null || display.visible()!=check)null
                            else BitmapFactory.decodeByteArray(bytes,0,bytes.size)?.let {check to it}
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){null}
                        ensureActive()
                        if(next==null || closed.get())invalidateFrame() else {
                            proof=next.first
                            image.value=next.second
                        }
                        delay(if(taking.value)90L else 220L)
                    }
                }finally{invalidateFrame()}
            }
        }
    }
    private fun onMain(action:()->Unit){
        if(Looper.myLooper()==Looper.getMainLooper())action() else main.post {action()}
    }
    fun showFloating()=onMain {
        if(closed.get() || overlay!=null || PhoneDisplayControl.session.value!==this)return@onMain
        val app=display.context.applicationContext
        runCatching {
            check(Settings.canDrawOverlays(app))
            PhoneDisplayOverlay(app,this,::hideFloating).also {window->
                overlay=window
                window.show()
                showing.value=true
            }
        }.onFailure {
            hideFloating()
            android.widget.Toast.makeText(app,uiString(R.string.chat_overlay_error),android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    fun hideFloating()=onMain {
        val previous=overlay
        overlay=null
        showing.value=false
        runCatching {previous?.dismiss()}
        Unit
    }
    fun close(){
        closed.set(true)
        hideFloating()
        pending.getAndSet(null)?.result?.cancel()
        preview?.cancel()
        invalidateFrame()
        if(display.session===this)display.session=null
        PhoneDisplayControl.detach(this)
    }
    fun stop(){
        if(closed.compareAndSet(false,true)){
            hideFloating()
            end()
        }
    }
    suspend fun ask(value:String):Boolean{
        val ticket=Approval(uiString(R.string.chat_step_number, ++number, value.take(340)),CompletableDeferred())
        check(automatic && pending.compareAndSet(null,ticket))
        question.value=ticket.text
        label.value="等待你确认"
        alert("虚拟屏幕正在等待确认")
        return try {withTimeoutOrNull(skyIdleMs){ticket.result.await()}==true && automatic}
        finally {pending.compareAndSet(ticket,null);question.value=null}
    }
    fun approve(allow:Boolean,expected:String){
        val ticket=pending.get() ?: return
        if(automatic && ticket.text==expected)ticket.result.complete(allow)
    }
    fun takeover(){
        if(closed.get() || taking.value)return
        requested.set(true)
        // Do not abort an in-flight cold launch. The task cannot dispatch
        // input until drive starts and processes this request.
        if(!started || !requested.getAndSet(false) || !taking.compareAndSet(false,true))return
        label.value="正在暂停自动操作"
        if(waiting.value==null)take.trySend(Unit) else label.value="手动接管"
    }
    fun resume(){
        if(!closed.get() && drained && !inputBusy.get() && (taking.value || waiting.value!=null))go.trySend(Unit)
    }
    fun gesture(x:Float,y:Float,endX:Float,endY:Float){
        if(!listOf(x,y,endX,endY).all {it in 0f..1f})return
        fun px(value:Float)=(value*720).toInt().coerceAtMost(719)
        fun py(value:Float)=(value*1280).toInt().coerceAtMost(1279)
        send(if(x==endX && y==endY)1 else 2,px(x),py(y),px(endX),py(endY))
    }
    fun back()=send(4,0,0,0,0)
    private fun send(op:Int,x:Int,y:Int,endX:Int,endY:Int){
        val shown=proof ?: return
        if(!drained || !taking.value || closed.get() || !inputBusy.compareAndSet(false,true))return
        scope.launch(Dispatchers.IO){
            try {
                if(drained && !closed.get() && taking.value && proof==shown)
                    display.manualInput(shown,op,x,y,endX,endY)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){label.value="画面已变化，请核对后再操作"}
            finally {inputBusy.set(false)}
        }
    }
    /** Cancel inference and join any in-flight action before giving control to the user.
     * On resume start from a new observation, never from a queued coordinate. */
    suspend fun drive(run:SkyProgress,interrupt:()->Unit,work:suspend ()->String):String=coroutineScope {
        var answer:String?=null
        started=true
        if(requested.get())takeover()
        while(answer==null){
            val worker=async {
                if(taking.value)return@async null
                try {work()}catch(e:SkyPause){waiting.value=e.reason;null}
                catch(e:CancellationException){throw e}
                catch(e:Exception){if(taking.value)null else throw e}
            }
            try {
                answer=select {
                    take.onReceive {null}
                    worker.onAwait {it}
                }
            }finally {
                worker.cancel()
                interrupt()
                worker.join()
            }
            if(answer==null){
                take.tryReceive()
                label.value=if(taking.value)"手动接管" else "需要核对"
                drained=true
                alert(if(taking.value)"已暂停自动操作" else "虚拟屏幕需要核对")
                if(withTimeoutOrNull(skyIdleMs){go.receive()}==null)error("等待接管或继续超时")
                drained=false
                go.tryReceive()
                take.tryReceive()
                waiting.value=null
                taking.value=false
                run.resume()
                state("重新核验当前页面")
            }
        }
        answer
    }
}
