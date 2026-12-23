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
    override fun onAccessibilityEvent(event:AccessibilityEvent?){}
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

// Resolve each step against fresh semantic controls only.
internal class AccessibilityInput(private val service:SkyAccessibility,private val size:Point):SkyInput {
    private data class Screen(val pkg:String,val uid:Int,val key:String,val controls:String,val top:Int,val bottom:Int,val editor:Boolean,val bounds:Rect)
    private data class Pending(val ticket:String,val screen:Screen,val time:Long=SystemClock.elapsedRealtime())
    private val pending=AtomicReference<Pending?>()
    @Volatile private var stopped=false
    override val ready get()=!stopped && SkyAccessibility.connected===service
    @Volatile private var observedWindow:String?=null
    private var editorFocused=false
    override fun skyInterrupt(){pending.set(null);observedWindow=null}
    override fun skyCancel(){stopped=true;skyInterrupt()}
    private fun active():Window {
        check(ready && !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        return service.windows.singleOrNull {it.type==Window.TYPE_APPLICATION && it.isActive && it.isFocused}
            ?: error("请打开单个全屏应用")
    }
    override fun skyForeground()=checkNotNull(active().root?.packageName).toString()
    private fun bounds(window:Window)=Rect().also {window.getBoundsInScreen(it)}
    override fun skyWindow(pkg:String,uid:Int):String {
        val win=active()
        val rect=bounds(win)
        check(win.root?.packageName?.toString()==pkg && service.skyTarget(pkg)?.uid==uid)
        check(rect.left==0 && rect.right==size.x && rect.top in 0..size.y/8 && rect.bottom>=size.y*7/8)
        // Launch animations temporarily resize the same window. Its ID is
        // stable, while the full geometry remains part of each input ticket.
        return "$pkg:$uid:${win.id}"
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
    private fun inspect(pkg:String,uid:Int,key:String,scroll:ScrollHits?=null,collect:(Node,Rect)->Unit={_,_->}):Screen {
        val win=active()
        val root=checkNotNull(win.root){skyStaleFrame}
        check(key=="$pkg:$uid:${win.id}" && root.packageName?.toString()==pkg){skyStaleFrame}
        val w=size.x
        val h=size.y
        val top=bounds(win).top*800/h
        val bottom=service.windows.filter {it.type==Window.TYPE_INPUT_METHOD}
            .map {bounds(it).top}.plus(bounds(win).bottom).min()*800/h
        val lines=StringBuilder()
        var count=0
        var editor=false
        fun visit(node:Node,depth:Int,parentScroll:Int=-1,navDepth:Int=0){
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
                val raw=if(search)"Search" else if(node.isEditable)"[input]" else node.text?.toString().orEmpty().ifBlank {node.contentDescription?.toString().orEmpty()}
                check(!sensitiveLabel.containsMatchIn(raw)){"敏感页面已停止操作"}
                val r=Rect().also {node.getBoundsInScreen(it)}
                val box=Rect(r.left*480/w,r.top*800/h,r.right*480/w,r.bottom*800/h)
                if(node.isEnabled && node.packageName?.toString()==pkg && !box.isEmpty){
                    collect(node,box)
                    if(node.isScrollable && !node.isEditable && !node.isCheckable && node.rangeInfo==null){
                        val area=Rect(box)
                        if(area.intersect(5,maxOf(41,top),475,minOf(753,bottom))){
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
                }
                if((raw.isNotBlank() || node.isClickable) && !box.isEmpty && box.left>=0 && box.right<=480 &&
                    box.top>=top && box.bottom<=bottom){
                    val tab=webRole==null && node.isEnabled && !node.isCheckable && !node.isEditable &&
                        (node.isSelected || node.isClickable) && node.packageName?.toString()==pkg &&
                        SkyBrowse.nativeTab(node.viewIdResourceName,node.className.toString(),navDepth>0 ||
                            node.collectionItemInfo!=null && node.extras.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString()?.lowercase() in setOf("tab","标签","标签页","选项卡"),raw)
                    val role=when {
                        tab->if(node.isSelected)"activeTab" else "tab"
                        !node.isClickable || !node.isEnabled || webRole=="heading"->"view"
                        webRole=="link"->"link"
                        else->"button"
                    }
                    if(empty && webRole=="searchBox")lines.append("Empty web search\n")
                    lines.append("$role [${box.left},${box.top},${box.right},${box.bottom}] ")
                        .append(raw.take(90).replace('\n',' ').replace('\r',' '))
                    if(node.isCheckable && !node.isEditable)lines.append(if(node.isChecked)" (checked)" else " (unchecked)")
                    lines.append('\n')
                }
            }
            for(i in 0 until node.childCount)node.getChild(i)?.let {visit(it,depth+1,nestedParent,childrenNav)}
        }
        visit(root,0)
        check(runCatching {skyWindow(pkg,uid)}.getOrNull()==key){skyStaleFrame}
        return Screen(pkg,uid,key,lines.toString(),top,bottom,editor,bounds(win))
    }
    override suspend fun skyObserve(pkg:String,uid:Int,key:String):String {
        var frame=inspect(pkg,uid,key)
        // WindowManager can still animate the launch after the app takes focus.
        // Settle the first observation locally before spending a model round.
        // The editor may gain focus one layout before the IME changes the
        // visible bounds. Issue a ticket after that transition, so an approval
        // does not immediately expire. The actual dispatch still requires equality.
        val focusing=frame.editor && (observedWindow!=key || !editorFocused)
        if(observedWindow!=key || focusing){
            for(attempt in 0..2){
                delay(48)
                val next=inspect(pkg,uid,key)
                val stable=next==frame && next.controls.isNotBlank()
                frame=next
                if(stable && (!focusing || next.bottom<740 || attempt>0))break
            }
            observedWindow=key
        }
        editorFocused=frame.editor
        val id=UUID.randomUUID().toString()
        pending.set(Pending(id,frame))
        return JSONObject().put("frame",id).put("controls",frame.controls.take(7800))
            .put("editor",frame.editor).put("appTop",frame.top).put("keyboardTop",frame.bottom).put("w",size.x).put("h",size.y).put("live",true).toString()
    }
    override suspend fun skyAct(ticket:String,op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String){
        val prior=checkNotNull(pending.getAndSet(null)){skyStaleFrame}
        val f=prior.screen
        check(prior.ticket==ticket && SystemClock.elapsedRealtime()-prior.time<60000){skyStaleFrame}
        SkyDeviceRules.input(op,x,y,endX,endY,text,size.x,size.y,f.bottom)
        if(op==1 || op==2)check(y>=f.top && (op!=2 || endY>=f.top))
        if(op==1)check(!SkyDeviceRules.restrictedTap(f.controls,x,y)){"请手动操作该按钮"}
        val targets=mutableListOf<Node>()
        val scroll=if(op==2)ScrollHits(x,y) else null
        val fresh=inspect(f.pkg,f.uid,f.key,scroll){node,box->
            if(when(op){
                1->box.contains(x,y) && node.isClickable && box.top>=f.top && box.bottom<=f.bottom &&
                    node.extras.getString("AccessibilityNodeInfo.chromeRole")!="heading"
                3->node.isEditable && node.isFocused
                else->false
            })targets.add(node)
        }
        check(fresh==f && ready){skyStaleFrame}
        val node=targets.lastOrNull()
        val ok=when(op){
            1->when {
                node==null->false
                node.extras.getString("AccessibilityNodeInfo.chromeRole") in setOf("link","searchBox")->{
                    // Some virtual web nodes acknowledge ACTION_CLICK without
                    // activation. Select one dispatch method, never replay it.
                    check(targets.size==1 && node.isVisibleToUser && node.isEnabled)
                    val rect=Rect().also {node.getBoundsInScreen(it)}
                    val px=rect.centerX()
                    val py=rect.centerY()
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
                choice!=null && hits.nodes[choice.index].performAction(scrollIds.getValue(choice.move))
            }
            3->{
                targets.singleOrNull()?.insertSkyText(text)
            }
            else->service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
        check(ok==true){"控件不支持此操作，请手动完成后继续"}
        delay(180)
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
