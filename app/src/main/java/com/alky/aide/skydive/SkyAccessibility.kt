package com.alky.aide

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo as Window
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class SkyAccessibility:AccessibilityService(){
    companion object {
        @Volatile internal var connected:SkyAccessibility?=null
            private set
    }
    override fun onServiceConnected(){
        // A cached label can make a completed tap look ineffective to the next turn.
        if(android.os.Build.VERSION.SDK_INT>=33)setCacheEnabled(false)
        connected=this
    }
    // One in-flight semantic scroll. Keep no event text or node, only the
    // timestamp for this window while the requested operation is settling.
    private class Pulse(val window:Int,val display:Int?){@Volatile var last=0L}
    @Volatile private var pulse:Pulse?=null
    override fun onAccessibilityEvent(event:AccessibilityEvent?){
        val active=pulse ?: return
        if(event?.eventType!=AccessibilityEvent.TYPE_VIEW_SCROLLED || event.windowId!=active.window)return
        if(active.display!=null && (android.os.Build.VERSION.SDK_INT<34 || event.displayId!=active.display))return
        active.last=SystemClock.uptimeMillis()
    }
    internal suspend fun scroll(window:Int,display:Int?=null,dispatch:()->Boolean):Boolean {
        val active=Pulse(window,display)
        pulse=active
        try {
            if(!dispatch())return false
            val start=SystemClock.uptimeMillis()
            delay(150)
            while(true){
                val now=SystemClock.uptimeMillis()
                val wait=SkyScroll.waitMillis(now-start,active.last.takeIf {it!=0L}?.let {now-it})
                if(wait<=0L)break
                delay(wait)
            }
            return true
        }finally {if(pulse===active)pulse=null}
    }
    override fun onInterrupt(){}
    override fun onUnbind(intent:Intent?):Boolean {
        if(connected===this)connected=null
        return super.onUnbind(intent)
    }
    override fun onDestroy(){if(connected===this)connected=null;super.onDestroy()}
}

internal interface SkyInput {
    val ready:Boolean
    fun skyForeground():String
    fun skyWindow(pkg:String,uid:Int):String
    suspend fun skyObserve(pkg:String,uid:Int,key:String):String
    suspend fun skyAct(ticket:String,op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String)
    fun skyInterrupt()
    fun skyCancel()
}
internal class BrokerInput(private val remote:IProjectDevice):SkyInput {
    override val ready get()=runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)
    override fun skyForeground():String=remote.skyForeground()
    override fun skyWindow(pkg:String,uid:Int):String=remote.skyWindow(pkg,uid)
    override suspend fun skyObserve(pkg:String,uid:Int,key:String):String=remote.skyObserve(pkg,uid,key)
    override suspend fun skyAct(ticket:String,op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String)=
        remote.skyAct(ticket,op,x,y,endX,endY,text)
    override fun skyInterrupt()=remote.skyInterrupt()
    override fun skyCancel()=remote.skyCancel()
}

// Only when the user selects Root without a root broker. Each command
// remains subject to the device's su grant.
internal class RootInput:SkyInput {
    private val caller=android.os.Process.myUid()
    private val bridge=SkyDeviceBridge(viaSu=true)
    @Volatile private var stopped=false
    override val ready get()=!stopped
    override fun skyForeground()=bridge.foreground(caller)
    override fun skyWindow(pkg:String,uid:Int)=bridge.window(pkg,uid,caller)
    override suspend fun skyObserve(pkg:String,uid:Int,key:String)=bridge.observe(pkg,uid,key,caller)
    override suspend fun skyAct(ticket:String,op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String)=
        bridge.act(ticket,op,x,y,endX,endY,text,caller)
    override fun skyInterrupt()=bridge.interrupt()
    override fun skyCancel(){stopped=true;bridge.cancel()}
}

// The window and its insets are sampled together for observation and preflight.
// Keep every visible application pixel, including edge-to-edge controls.
internal fun skyWindowArea(win:Window,windows:List<Window>,size:Point):SkyArea {
    fun boundsOf(window:Window)=Rect().also {window.getBoundsInScreen(it)}
    val rect=boundsOf(win)
    val w=size.x
    val h=size.y
    var area=SkyArea((rect.left*480+w-1)/w,(rect.top*800+h-1)/h,rect.right*480/w,rect.bottom*800/h)
    for(other in windows){
        if(other.layer<=win.layer)continue
        val r=boundsOf(other)
        when(other.type){
            Window.TYPE_INPUT_METHOD->area=area.copy(bottom=minOf(area.bottom,r.top*800/h))
            Window.TYPE_SYSTEM->area=area.excludeBar(r.left,r.top,r.right,r.bottom,w,h)
        }
    }
    return checkNotNull(SkyArea().clip(area.left,area.top,area.right,area.bottom)){skyStaleFrame}
}

// On a private display the focused application is normally not the globally active one.
// An absent display is a lost session, never a reason to use the default window list.
internal class SkyWindowScope(val display:Int?){
    init {require(display==null || display>0){"虚拟屏幕不能指向主屏"}}
    fun accepts(id:Int,focused:Boolean,active:Boolean)=
        id==(display ?: android.view.Display.DEFAULT_DISPLAY) && focused && (display!=null || active)
    fun key(pkg:String,uid:Int,id:Int)=if(display==null)"$pkg:$uid:$id" else "$pkg:$uid:d$display:$id"

    fun windows(service:SkyAccessibility):List<Window> {
        if(display==null)return service.windows
        check(android.os.Build.VERSION.SDK_INT>=30){"此设备无法读取虚拟屏幕窗口"}
        return service.windowsOnAllDisplays[display]?.filter {it.displayId==display}.orEmpty()
    }

    fun application(windows:List<Window>)=windows.singleOrNull {
        it.type==Window.TYPE_APPLICATION && accepts(
            if(android.os.Build.VERSION.SDK_INT>=30)it.displayId else android.view.Display.DEFAULT_DISPLAY,
            it.isFocused,it.isActive)
    }
}

// Resolve each step against fresh semantic controls only.
internal class AccessibilityInput(private val service:SkyAccessibility,private val size:Point,
    private val virtual:PhoneDisplay?=null):SkyInput {
    private val scope=SkyWindowScope(virtual?.id)
    private data class Screen(val pkg:String,val uid:Int,val key:String,val controls:String,val area:SkyArea,val editor:Boolean,val bounds:Rect) {
        val top get()=area.top
        val bottom get()=area.bottom
    }
    private data class Pending(val ticket:String,val screen:Screen,val epoch:Any,val time:Long=SystemClock.elapsedRealtime())
    private val pending=AtomicReference<Pending?>()
    @Volatile private var epoch=Any()
    private fun Pending.fresh()=ready && this.epoch===this@AccessibilityInput.epoch &&
        SystemClock.elapsedRealtime()-time in 0L until 60_000L
    // Keep only user-supplied values during this operation for local read-back.
    // Node equality uses source/window identity, independent of IME layout shifts.
    private class Assignment(val window:String,val label:String,val value:String)
    private val assignments=java.util.concurrent.ConcurrentHashMap<Node,Assignment>()
    @Volatile private var stopped=false
    override val ready get()=!stopped && SkyAccessibility.connected===service &&
        (virtual==null || virtual.id==scope.display && virtual.ready)
    private val review by lazy {ToolReviewGate(service.getSharedPreferences("studio",0))}
    @Volatile private var observedWindow:String?=null
    private val clipboardAction=Regex("""复制|粘贴|黏贴|剪切|剪贴板|\b(copy|paste|cut|clipboard)\b""",RegexOption.IGNORE_CASE)
    private var editorFocused=false
    fun expireTicket(){epoch=Any();pending.set(null);observedWindow=null}
    private var host:Pair<String,Int>?=null
    // Android flattens non-actionable layout containers by default. Only a
    // modal picker needs those parent IDs to distinguish the two numeric fields.
    private var timeWindow:String?=null
    private var expandedWindow:String?=null
    private fun includeLayouts(enabled:Boolean){
        val info=service.serviceInfo ?: return
        val flag=android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        if((info.flags and flag!=0)==enabled)return
        info.flags=if(enabled)info.flags or flag else info.flags and flag.inv()
        service.serviceInfo=info
    }
    override fun skyInterrupt(){expireTicket();assignments.clear();host=null;timeWindow=null;expandedWindow=null;runCatching {includeLayouts(false)}}
    override fun skyCancel(){stopped=true;skyInterrupt()}
    private fun active(windows:List<Window> = scope.windows(service)):Window {
        check(ready && !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        return scope.application(windows) ?: error(if(virtual==null)"请打开单个全屏应用" else skyStaleFrame)
    }
    override fun skyForeground()=checkNotNull(active().root?.packageName).toString()
    private fun bounds(window:Window)=Rect().also {window.getBoundsInScreen(it)}
    private fun full(rect:Rect)=rect.left==0 && rect.right==size.x && rect.top in 0..size.y/8 && rect.bottom>=size.y*7/8
    private val pickerParts=setOf("start_date","end_date","start_time","end_time","due_date","due_time",
        "hours","hour","minutes","minute","date_picker_header_date","date_picker_header_year",
        "material_hour_tv","material_minute_tv","material_timepicker_ok_button","material_timepicker_cancel_button",
        "material_timepicker_mode_button","mtrl_picker_header_selection_text","timepicker_hour","timepicker_minute")
    private val number=Regex("[0-9]{1,2}")
    private val year=Regex("""\b[12][0-9]{3}\b""")
    private fun Node.adapterCell():Boolean {
        if(isClickable || isEditable || className?.toString() !in setOf("android.widget.TextView","android.widget.CheckedTextView"))return false
        if(!isCheckable && text?.toString()?.matches(number)!=true)return false
        val group=parent ?: return false
        return group.packageName==packageName && (group.viewIdResourceName?.endsWith("/month_grid")==true ||
            isCheckable && group.className?.toString()=="android.widget.ListView")
    }
    override fun skyWindow(pkg:String,uid:Int):String {
        val win=active()
        val rect=bounds(win)
        val root=checkNotNull(win.root){skyStaleFrame}
        check(root.packageName?.toString()==pkg && service.skyTarget(pkg)?.uid==uid)
        check(!win.isInPictureInPictureMode && (virtual==null || root.windowId==win.id))
        if(virtual!=null){
            virtual.checkWindow(pkg)
            check(virtual.target?.uid==uid){skyStaleFrame}
        }
        // Permit a dialog only above a full-screen window of the same app.
        if(full(rect)){
            host=pkg to uid
        }else{
            // Modal windows may suppress access to their parent in Android's
            // window list. Require the same already verified application.
            check(host==pkg to uid && rect.width()>0 && rect.height()>0 && rect.left>=0 && rect.right<=size.x &&
                rect.top>=0 && rect.bottom<=size.y && root.windowId==win.id){skyStaleFrame}
        }
        // Launch animations temporarily resize the same window. Its ID is
        // stable, while the full geometry remains part of each input ticket.
        return scope.key(pkg,uid,win.id)
    }
    private val scrollIds=mapOf(
        SkyScroll.Move.Down to Node.AccessibilityAction.ACTION_SCROLL_DOWN.id,
        SkyScroll.Move.Up to Node.AccessibilityAction.ACTION_SCROLL_UP.id,
        SkyScroll.Move.Left to Node.AccessibilityAction.ACTION_SCROLL_LEFT.id,
        SkyScroll.Move.Right to Node.AccessibilityAction.ACTION_SCROLL_RIGHT.id,
        SkyScroll.Move.Forward to Node.AccessibilityAction.ACTION_SCROLL_FORWARD.id,
        SkyScroll.Move.Backward to Node.AccessibilityAction.ACTION_SCROLL_BACKWARD.id
    )
    private class ScrollHits(val x:Int,val y:Int){
        val nodes=mutableListOf<Node>()
        val targets=mutableListOf<SkyScroll.Target>()
    }
    private fun Node.formLabel():String? {
        if(!isEditable || !isEnabled || isPassword || isCheckable || isNativeSearch() ||
            extras.getString("AccessibilityNodeInfo.chromeRole")!=null ||
            actionList.none {it.id==Node.ACTION_SET_TEXT})return null
        return SkyForm.label(viewIdResourceName,hintText?.toString(),contentDescription?.toString(),inputType)
    }
    private fun Node.formState(key:String,label:String):String {
        val attempted=assignments[this]?.takeIf {it.window==key && it.label==label}?.value
        return SkyForm.state(isShowingHintText || text.isNullOrEmpty(),attempted,text)
    }
    private var listWindow:String?=null
    // Prefetch a batch only for a known native list. A new observation and
    // its action preflight must never share cached nodes.
    private fun inspect(pkg:String,uid:Int,key:String,scroll:ScrollHits?=null,collect:(Node,Rect)->Unit={_,_->}):Screen {
        val batch=android.os.Build.VERSION.SDK_INT>=33 && key==listWindow && service.setCacheEnabled(true)
        return try {
            val prefetch=batch && android.os.Build.VERSION.SDK_INT>=33 && service.clearCache()
            if(batch && !prefetch && android.os.Build.VERSION.SDK_INT>=33)service.setCacheEnabled(false)
            inspectTree(pkg,uid,key,scroll,collect,prefetch)
        }finally{
            if(batch && android.os.Build.VERSION.SDK_INT>=33)service.setCacheEnabled(false)
        }
    }
    private fun inspectTree(pkg:String,uid:Int,key:String,scroll:ScrollHits?,collect:(Node,Rect)->Unit,prefetch:Boolean):Screen {
        val windows=scope.windows(service)
        val win=active(windows)
        includeLayouts(key==expandedWindow || key==timeWindow && !full(bounds(win)))
        val flags=Node.FLAG_PREFETCH_DESCENDANTS_HYBRID or Node.FLAG_PREFETCH_UNINTERRUPTIBLE
        val root=checkNotNull(if(prefetch && android.os.Build.VERSION.SDK_INT>=33)win.getRoot(flags) else win.root){skyStaleFrame}
        check(key==scope.key(pkg,uid,win.id) && root.packageName?.toString()==pkg){skyStaleFrame}
        if(virtual!=null && full(bounds(win))){
            // During a task transition the window can already have focus while its
            // root is still translated. Never issue a ticket for that partial frame.
            val rootBox=Rect().also {root.getBoundsInScreen(it)}
            check(rootBox.left==0 && rootBox.right==size.x){skyStaleFrame}
        }
        val w=size.x
        val h=size.y
        val viewport=skyWindowArea(win,windows,size)
        val visibleWindow=Rect(viewport.left,viewport.top,viewport.right,viewport.bottom)
        val lines=StringBuilder()
        val popup=!full(bounds(win))
        if(popup)lines.append("Popup\n")
        var count=0
        var editor=false
        fun visit(node:Node,depth:Int,parentScroll:Int=-1,navDepth:Int=0,timeParent:String?=null){
            if(virtual!=null)check(node.windowId==win.id){skyStaleFrame}
            val resource=node.viewIdResourceName?.substringAfterLast('/')
            val timePart=when(resource){
                "material_hour_text_input"->"hour_input"
                "material_minute_text_input"->"minute_input"
                else->timeParent
            }
            var nestedParent=parentScroll
            var childrenNav=(navDepth-1).coerceAtLeast(0)
            if(android.os.Build.VERSION.SDK_INT<33)check(node.refresh()){skyStaleFrame}
            check(++count<=1800 && depth<=60){"页面过于复杂"}
            check(!node.isPassword){"密码页面已停止操作"}
            if(node.isVisibleToUser){
                if(android.os.Build.VERSION.SDK_INT>=34)check(!node.isAccessibilityDataSensitive){"敏感控件已停止操作"}
                val webRole=node.extras.getString("AccessibilityNodeInfo.chromeRole")
                if(webRole==null && node.childCount>0 && SkyBrowse.navGroup(node.viewIdResourceName,node.className.toString()))childrenNav=3
                if(webRole=="rootWebArea")lines.append("Web content\n")
                val search=node.isEditable && node.isEnabled && (webRole=="searchBox" || webRole==null && node.isNativeSearch())
                val empty=search && (node.isShowingHintText || node.text.isNullOrBlank())
                if(node.isEditable && node.isFocused && node.isEnabled && node.packageName?.toString()==pkg){
                    editor=true
                    if(search){
                        lines.append("Focused search field\n")
                        if(!empty)lines.append("Occupied search field\n")
                    }
                }
                // Use a fixed role label. Never expose a query, address or placeholder.
                val cell=webRole==null && node.isEnabled && node.packageName?.toString()==pkg && node.adapterCell()
                val clockPart=if(popup && timePart!=null && node.isEnabled && node.isClickable && webRole==null &&
                    (node.isEditable || node.className?.toString()=="android.view.View"))timePart else null
                val raw=when {
                    search->"Search"
                    node.isEditable->if(clockPart!=null && node.inputType and android.text.InputType.TYPE_MASK_CLASS==android.text.InputType.TYPE_CLASS_NUMBER)
                        node.text?.toString()?.takeIf {it.matches(number)} ?: "[input]" else "[input]"
                    else->node.text?.toString().orEmpty().ifBlank {node.contentDescription?.toString().orEmpty()}.let {value->
                        if(value.matches(number) && !cell && node.contentDescription?.contains(year)==true)node.contentDescription.toString() else value
                    }
                }
                check(!sensitiveLabel.containsMatchIn(raw)){"敏感页面已停止操作"}
                val r=Rect().also {node.getBoundsInScreen(it)}
                val box=Rect(r.left*480/w,r.top*800/h,(r.right*480+w-1)/w,(r.bottom*800+h-1)/h)
                if(!box.intersect(visibleWindow))box.setEmpty()
                if(node.isEnabled && node.packageName?.toString()==pkg && !box.isEmpty){
                    collect(node,box)
                    if(node.isEditable && !search && webRole==null){
                        val field=node.formLabel()
                        val visible=box
                        if(field!=null){
                            lines.append("Input [${visible.left},${visible.top},${visible.right},${visible.bottom}] ")
                                .append(field).append(" (").append(node.formState(key,field)).append(")")
                            if(node.isFocused)lines.append(" (focused)")
                            lines.append('\n')
                        }
                    }
                    if(node.isScrollable && !node.isEditable && !node.isCheckable && node.rangeInfo==null){
                        val area=box
                        val collection=node.collectionInfo
                        val actions=node.actionList
                        val moves=SkyScroll.moves(node.className.toString(),collection?.rowCount,collection?.columnCount,
                            r.width(),r.height(),scrollIds.filterValues {id->actions.any {it.id==id}}.keys)
                        if(SkyScroll.vertical(moves)){
                            val down=SkyScroll.Move.Down in moves || SkyScroll.Move.Forward in moves
                            val up=SkyScroll.Move.Up in moves || SkyScroll.Move.Backward in moves
                            val list=collection!=null || node.className?.toString()?.substringAfterLast('.') in setOf("GridView","ListView","RecyclerView")
                            lines.append("Scrollable [${area.left},${area.top},${area.right},${area.bottom}]")
                                .append(if(list)"#list" else "#panel").append(if(down)"#down" else "").append(if(up)"#up" else "").append('\n')
                        }
                        if(scroll!=null && moves.isNotEmpty() && area.contains(scroll.x,scroll.y)){
                            nestedParent=scroll.targets.size
                            scroll.nodes.add(node)
                            scroll.targets.add(SkyScroll.Target(parentScroll,moves))
                        }
                    }
                }
                if((!node.isEditable || node.formLabel()==null) && (raw.isNotBlank() || node.isClickable) && !box.isEmpty){
                    val tab=webRole==null && node.isEnabled && !node.isCheckable && !node.isEditable &&
                        (node.isSelected || node.isClickable) && node.packageName?.toString()==pkg &&
                        SkyBrowse.nativeTab(node.viewIdResourceName,node.className.toString(),navDepth>0 ||
                            node.collectionItemInfo!=null && node.extras.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString()?.lowercase() in setOf("tab","标签","标签页","选项卡"),raw)
                    val role=when {
                        tab->if(node.isSelected)"activeTab" else "tab"
                        (!node.isClickable && !cell) || !node.isEnabled || webRole=="heading"->"view"
                        webRole=="link"->"link"
                        else->"button"
                    }
                    if(webRole==null && node.packageName?.toString()==pkg && node.isEnabled){
                        val area="[${box.left},${box.top},${box.right},${box.bottom}]"
                        val kind=node.className?.toString()?.substringAfterLast('.')
                        if(kind=="Spinner" || kind=="Dropdown"){
                            val field=SkyChoice.field(resource,node.hintText?.toString(),node.contentDescription?.toString())
                            lines.append("Spinner $area"+(field?.let {" $it"} ?: "")+"\n")
                        }
                        if(kind=="RadioButton")lines.append("Radio $area\n")
                        val part=clockPart ?: resource?.takeIf {it in pickerParts && !node.isEditable}
                        if(part!=null)lines.append("PickerPart $area $part\n")
                        if(!tab && (node.isSelected || clockPart!=null && node.isEditable && node.isFocused))
                            lines.append("Selected $area\n")
                    }
                    if(empty && webRole=="searchBox")lines.append("Empty web search\n")
                    lines.append("$role [${box.left},${box.top},${box.right},${box.bottom}] ")
                        .append(raw.take(90).replace('\n',' ').replace('\r',' '))
                    if(node.isCheckable && !node.isEditable)lines.append(
                        if(android.os.Build.VERSION.SDK_INT>=36)when(node.checked){
                            Node.CHECKED_STATE_TRUE->" (checked)"
                            Node.CHECKED_STATE_PARTIAL->" (partial)"
                            else->" (unchecked)"
                        }else @Suppress("DEPRECATION") (if(node.isChecked)" (checked)" else " (unchecked)")
                    )
                    lines.append('\n')
                }
            }
            for(i in 0 until node.childCount){
                val child=if(prefetch && android.os.Build.VERSION.SDK_INT>=33)node.getChild(i,flags) else node.getChild(i)
                child?.let {visit(it,depth+1,nestedParent,childrenNav,timePart)}
            }
        }
        visit(root,0)
        check(runCatching {skyWindow(pkg,uid)}.getOrNull()==key){skyStaleFrame}
        return Screen(pkg,uid,key,lines.toString(),viewport,editor,bounds(win))
    }
    override suspend fun skyObserve(pkg:String,uid:Int,key:String):String {
        val before=epoch
        var frame=inspect(pkg,uid,key)
        if(!hasPhoneControls(frame.controls) && expandedWindow!=key){
            // Some custom views expose their children only in the uncompressed tree.
            // Use the same tree for the action preflight until this window changes.
            expandedWindow=key
            frame=inspect(pkg,uid,key)
        }
        if(timeWindow!=key && frame.controls.startsWith("Popup\n") &&
            " material_timepicker_mode_button" in frame.controls && " material_timepicker_ok_button" in frame.controls){
            timeWindow=key
            frame=inspect(pkg,uid,key)
        }
        // WindowManager can still animate the launch after the app takes focus.
        // Settle the first observation locally before spending a model round.
        // The editor may gain focus one layout before the IME changes the
        // visible bounds. Issue a ticket after that transition, so an approval
        // does not immediately expire. The actual dispatch still requires equality.
        val focusing=frame.editor && (observedWindow!=key || !editorFocused)
        if(observedWindow!=key || focusing){
            val last=if(virtual!=null)6 else 2
            for(attempt in 0..last){
                delay(48)
                val next=inspect(pkg,uid,key)
                val stable=next==frame && hasPhoneControls(next.controls)
                val previousBounds=frame.bounds
                frame=next
                if(stable && (!focusing || next.bottom<740 || attempt>0))break
                if(attempt==last && virtual!=null && !stable && hasPhoneControls(next.controls)){
                    // Dynamic text is fine. Reject a launch that is still moving.
                    check(next.bounds==previousBounds){skyStaleFrame}
                }
            }
            observedWindow=key
        }
        listWindow=key.takeIf {!frame.editor && "Web content" !in frame.controls &&
            "Input [" !in frame.controls && "]#list" in frame.controls}
        editorFocused=frame.editor
        val id=UUID.randomUUID().toString()
        check(before===epoch && ready){skyStaleFrame}
        pending.set(Pending(id,frame,before))
        return JSONObject().put("frame",id).put("controls",frame.controls.take(7800))
            .put("ime",scope.windows(service).any {it.type==Window.TYPE_INPUT_METHOD && bounds(it).height()>size.y/8})
            .put("appLeft",frame.area.left).put("appRight",frame.area.right)
            .put("editor",frame.editor).put("appTop",frame.top).put("keyboardTop",frame.bottom).put("w",size.x).put("h",size.y).put("live",true).toString()
    }
    suspend fun visualTap(ticket:String,x:Int,y:Int,image:String,visual:SkyVisual){
        val prior=checkNotNull(pending.getAndSet(null)){skyStaleFrame}
        val f=prior.screen
        check(prior.ticket==ticket && SystemClock.elapsedRealtime()-prior.time<60000){skyStaleFrame}
        if(!f.area.contains(x,y))throw SkyUnsent()
        SkyDeviceRules.input(1,x,y,0,0,"",size.x,size.y,f.bottom)
        check(visual.targets(virtual) && inspect(f.pkg,f.uid,f.key)==f && prior.fresh()){skyStaleFrame}
        check(visual.tap(f.pkg,f.uid,f.key,f.controls,f.top,f.bottom,x,y,image,userApproved=true){prior.fresh()}){
            "视觉点击未能确认，请检查画面"
        }
        delay(180)
    }
    override suspend fun skyAct(ticket:String,op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String){
        val prior=checkNotNull(pending.getAndSet(null)){skyStaleFrame}
        val f=prior.screen
        check(prior.ticket==ticket && SystemClock.elapsedRealtime()-prior.time<60000){skyStaleFrame}
        if((op==1 || op==2) && (!f.area.contains(x,y) || op==2 && !f.area.contains(endX,endY)))throw SkyUnsent()
        SkyDeviceRules.input(op,x,y,endX,endY,text,size.x,size.y,f.bottom)
        if(op==1){
            check(!SkyDeviceRules.restrictedTap(f.controls,x,y)){"请手动操作该按钮"}
            if(virtual!=null && clipboardAction.containsMatchIn(SkyDeviceRules.buttonAt(f.controls,x,y).orEmpty()))
                throw SkyPause("此操作可能影响系统剪贴板，请接管后核对")
        }
        val targets=mutableListOf<Node>()
        val fields=mutableListOf<Node>()
        val scroll=if(op==2)ScrollHits(x,y) else null
        val fresh=inspect(f.pkg,f.uid,f.key,scroll){node,box->
            if(op==1 && box.contains(x,y) && node.formLabel()!=null)fields.add(node)
            if(when(op){
                1->box.contains(x,y) && (node.isClickable || node.adapterCell()) && box.top>=f.top && box.bottom<=f.bottom &&
                    node.extras.getString("AccessibilityNodeInfo.chromeRole")!="heading"
                3->node.isEditable && node.isFocused
                else->false
            })targets.add(node)
        }
        check(ready && (fresh==f || op==2 && x==endX && fresh.copy(controls=f.controls)==f &&
            SkyScroll.settling(f.controls,fresh.controls,x,y))){skyStaleFrame}
        check(prior.fresh()){skyStaleFrame}
        if(virtual!=null && op!=3){
            val target=when(op){
                1->if(fields.isEmpty())targets.lastOrNull() else fields.singleOrNull()
                2->scroll?.let {hits->SkyScroll.choose(hits.targets,endX-x,endY-y)?.let {hits.nodes[it.index]}}
                else->null
            }
            if(op!=4 && target==null)throw SkyUnsent()
            dispatchVirtual(virtual,prior,target,op,x,y,endX,endY)
            return
        }
        val node=targets.lastOrNull()
        val ok=when(op){
            1->when {
                fields.isNotEmpty()->{
                    // Only focus the field itself. Do not activate an enclosing row.
                    val field=fields.singleOrNull()
                    when {
                        field==null->false
                        field.isFocused->true
                        field.actionList.any {it.id==Node.ACTION_FOCUS}->field.performAction(Node.ACTION_FOCUS)
                        field.isClickable->field.performAction(Node.ACTION_CLICK)
                        else->false
                    }
                }
                node==null->throw SkyUnsent()
                node.adapterCell() && node.actionList.none {it.id==Node.ACTION_CLICK} ||
                    node.extras.getString("AccessibilityNodeInfo.chromeRole") in setOf("link","searchBox")->{
                    // Some virtual web nodes acknowledge ACTION_CLICK without
                    // activation. Select one dispatch method, never replay it.
                    check(targets.size==1 && node.isVisibleToUser && node.isEnabled)
                    val rect=Rect().also {node.getBoundsInScreen(it)}
                    if(!rect.intersect((f.area.left*size.x+479)/480,(f.top*size.y+799)/800,
                            f.area.right*size.x/480,f.bottom*size.y/800))throw SkyUnsent()
                    val px=rect.centerX()
                    val py=rect.centerY()
                    val active=active()
                    if(scope.windows(service).any {it.layer>active.layer && bounds(it).contains(px,py)})throw SkyUnsent()
                    val cx=px*480/size.x
                    val cy=py*800/size.y
                    SkyDeviceRules.input(1,cx,cy,0,0,"",size.x,size.y,f.bottom)
                    check(!SkyDeviceRules.restrictedTap(f.controls,cx,cy) &&
                        SkyDeviceRules.buttonAt(f.controls,x,y)?.let {it==SkyDeviceRules.buttonAt(f.controls,cx,cy)}==true)
                    check(ready && skyWindow(f.pkg,f.uid)==f.key){skyStaleFrame}
                    val result=CompletableDeferred<Boolean>()
                    val stroke=GestureDescription.StrokeDescription(Path().apply {moveTo(px.toFloat(),py.toFloat())},0,55)
                    val gesture=GestureDescription.Builder().addStroke(stroke).build()
                    service.dispatchGesture(gesture,object:AccessibilityService.GestureResultCallback(){
                        override fun onCompleted(gestureDescription:GestureDescription){result.complete(true)}
                        override fun onCancelled(gestureDescription:GestureDescription){result.complete(false)}
                    },null) && withTimeoutOrNull(1500){result.await()}==true
                }
                else->node.performAction(Node.ACTION_CLICK)
            }
            2->{
                val hits=checkNotNull(scroll)
                val choice=SkyScroll.choose(hits.targets,endX-x,endY-y)
                // Dispatch at most one advertised action, never retry a sent swipe.
                if(choice==null)throw SkyUnsent()
                val list=hits.nodes[choice.index]
                service.scroll(list.windowId){list.performAction(scrollIds.getValue(choice.move))}
            }
            3->{
                val field=targets.singleOrNull()
                val label=field?.formLabel()
                val picker=field!=null && text.matches(number) && f.controls.startsWith("Popup\n") &&
                    " material_timepicker_ok_button" in f.controls && " material_timepicker_cancel_button" in f.controls &&
                    field.inputType and android.text.InputType.TYPE_MASK_CLASS==android.text.InputType.TYPE_CLASS_NUMBER &&
                    generateSequence(field.parent){it.parent}.take(4).any {it.viewIdResourceName?.substringAfterLast('/') in setOf("material_hour_text_input","material_minute_text_input")}
                if(virtual!=null)verifyEditor(virtual,prior,checkNotNull(field){skyStaleFrame})
                if(picker && field!=null){
                    field.performAction(Node.ACTION_SET_TEXT,Bundle().apply {putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text)})
                }else if(field==null || label==null)field?.insertSkyText(text)
                else {
                    // Never overwrite an existing value. An uncertain dispatch is
                    // reconciled only by observing, never by resending the text.
                    check(field.formState(f.key,label)=="empty"){"该字段已有内容或输入尚未核验"}
                    assignments[field]=Assignment(f.key,label,text)
                    field.insertSkyText(text)
                }
            }
            else->service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
        check(ok==true){"控件不支持此操作，请手动完成后继续"}
        if(op!=2)delay(if(op==3 && assignments.isNotEmpty())90 else 180)
    }

    // Text uses a semantic action, not the input dispatcher. Apply the same privileged
    // task checks before touching a node, without ever consulting the global IME.
    private fun verifyEditor(display:PhoneDisplay,prior:Pending,field:Node){
        val f=prior.screen
        val expected=checkNotNull(display.target){skyStaleFrame}
        check(expected.pkg==f.pkg && expected.uid==f.uid && prior.fresh()){skyStaleFrame}
        display.checkAccess()
        display.checkWindow(f.pkg)
        val text=field.text?.toString()
        val start=field.textSelectionStart
        val end=field.textSelectionEnd
        display.raw.confirm(expected.pkg,expected.uid)
        check(skyWindow(f.pkg,f.uid)==f.key && field.refresh() &&
            scope.key(f.pkg,f.uid,field.windowId)==f.key && field.packageName?.toString()==f.pkg &&
            field.isVisibleToUser && field.isEnabled && field.isEditable && field.isFocused &&
            !field.isPassword && (android.os.Build.VERSION.SDK_INT<34 || !field.isAccessibilityDataSensitive) &&
            field.actionList.any {it.id==Node.ACTION_SET_TEXT} && field.text?.toString()==text &&
            field.textSelectionStart==start && field.textSelectionEnd==end){skyStaleFrame}
        display.checkAccess()
        check(review.deviceAllowed(SkyTool.Type.wire,JSONObject())){"当前规则不允许文本输入"}
        display.checkWindow(f.pkg)
        check(display.target==expected && prior.fresh()){skyStaleFrame}
    }

    // A gesture or GLOBAL_ACTION_BACK on the accessibility service could cancel a
    // simultaneous gesture on the user's display. Only the private session delivers input.
    private suspend fun dispatchVirtual(display:PhoneDisplay,prior:Pending,node:Node?,
        op:Int,x:Int,y:Int,endX:Int,endY:Int){
        val f=prior.screen
        val windows=scope.windows(service)
        val win=active(windows)
        check(scope.key(f.pkg,f.uid,win.id)==f.key && bounds(win)==f.bounds &&
            win.root?.packageName?.toString()==f.pkg){skyStaleFrame}
        val px=x*(size.x-1)/479
        val py=y*(size.y-1)/799
        val ex=if(op==2)endX*(size.x-1)/479 else px
        val ey=if(op==2)endY*(size.y-1)/799 else py
        if(node!=null){
            val rect=Rect().also {node.getBoundsInScreen(it)}
            if(node.windowId!=win.id || !node.isVisibleToUser || !node.isEnabled || !rect.contains(px,py))throw SkyUnsent()
            val path=Rect(minOf(px,ex),minOf(py,ey),maxOf(px,ex)+1,maxOf(py,ey)+1)
            if(windows.any {it.layer>win.layer && Rect.intersects(bounds(it),path)})throw SkyUnsent()
        }
        check(prior.fresh()){skyStaleFrame}
        if(op==2)service.scroll(win.id,scope.display){
            display.inject(f.pkg,op,px,py,ex,ey)
            true
        }else{
            display.inject(f.pkg,op,px,py,0,0)
            delay(180)
        }
    }
}

private fun Node.isNativeSearch()=SkyBrowse.nativeSearch(viewIdResourceName,hintText?.toString(),contentDescription?.toString())

internal fun Node.insertSkyText(value:String):Boolean {
    SkyDeviceRules.validateText(value)
    check(isVisibleToUser && isEnabled && isEditable && isFocused && !isPassword){"需要聚焦普通文本输入框"}
    val old=if(android.os.Build.VERSION.SDK_INT>=26 && isShowingHintText)"" else text?.toString().orEmpty()
    val start=textSelectionStart.takeIf {it in 0..old.length} ?: old.length
    val end=textSelectionEnd.takeIf {it in 0..old.length} ?: start
    val updated=old.replaceRange(minOf(start,end),maxOf(start,end),value)
    check(updated.length<=4096 && (maxTextLength<=0 || updated.length<=maxTextLength)){"输入内容过长"}
    return performAction(Node.ACTION_SET_TEXT,Bundle().apply {
        putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,updated)
    })
}
