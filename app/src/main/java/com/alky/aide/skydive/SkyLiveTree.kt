package com.alky.aide

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.TargetApi
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Build
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Xml
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.StringWriter

/**
 * Task-scoped UI tree reader in the already authorized Shizuku user service.
 * UiAutomation has no public constructor outside instrumentation. Try the framework's
 * shell connection only where available. No exemption from hidden API policy is requested.
 */
@TargetApi(34)
internal class SkyLiveTree private constructor(
    private val ui:UiAutomation, private val thread:HandlerThread
) : AutoCloseable {
    @Volatile private var target:String?=null
    private class Pending(val start:Long=android.os.SystemClock.uptimeMillis(),val latch:CountDownLatch=CountDownLatch(1))
    @Volatile private var changed:Pending?=null

    // A change only wakes the observer. Success still requires inspecting a new tree and image.
    fun dispatch(op:Int,input:()->Unit){
        val signal=if(op==1 || op==3)Pending() else null
        changed=signal
        try {
            input()
            if(signal!=null){
                signal.latch.await(125,TimeUnit.MILLISECONDS)
                Thread.sleep(if(op==1)105 else 150)
            }else Thread.sleep(175)
        } finally {changed=null}
    }

    companion object {
        private val events=setOf(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, AccessibilityEvent.TYPE_VIEW_SELECTED)
        fun connect(pkg:String):SkyLiveTree? {
            if(Build.VERSION.SDK_INT<34 || Process.myUid() !in setOf(0,2000))return null
            val thread=HandlerThread("sky-window-events").apply {start()}
            var connection:SkyLiveTree?=null
            try {
                val type=UiAutomation::class.java
                val binder=Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance()
                val ui=type.getConstructor(Looper::class.java,Class.forName("android.app.IUiAutomationConnection"))
                    .newInstance(thread.looper,binder)
                type.getMethod("disconnect")
                connection=SkyLiveTree(ui,thread)
                type.getMethod("connect",Int::class.javaPrimitiveType)
                    .invoke(ui,UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
                connection.selectTarget(pkg)
                ui.setOnAccessibilityEventListener { event ->
                    if(event.packageName?.toString()==connection.target && event.eventType in events){
                        connection.changed?.let {if(event.eventTime>=it.start)it.latch.countDown()}
                    }
                }
                check(ui.clearCache())
                return connection
            }catch(e:Exception){
                connection?.close() ?: thread.quitSafely()
                return null
            }
        }
    }

    override fun close(){
        changed?.latch?.countDown()
        try {UiAutomation::class.java.getMethod("disconnect").invoke(ui)}
        catch(_:Exception){ /* The broker process also ends with this device session. */ }
        finally {thread.quitSafely()}
    }

    private fun mainRoot():AccessibilityNodeInfo? {
        val windows=ui.windowsOnAllDisplays[android.view.Display.DEFAULT_DISPLAY].orEmpty()
        return windows.singleOrNull {
            it.displayId==android.view.Display.DEFAULT_DISPLAY && it.isFocused && it.isActive &&
                it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
        }?.let {window->window.root?.takeIf {it.windowId==window.id}}
    }

    fun insert(pkg:String,text:String){
        check(target==pkg && ui.clearCache()){skyStaleFrame}
        val root=checkNotNull(mainRoot()){skyStaleFrame}
        val field=checkNotNull(root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)){"输入框已失焦"}
        check(root.packageName?.toString()==pkg && field.windowId==root.windowId &&
            field.packageName?.toString()==pkg){skyStaleFrame}
        check(field.insertSkyText(text)){"控件不支持直接输入，请手动完成"}
    }

    private fun selectTarget(pkg:String){
        val info=checkNotNull(ui.serviceInfo)
        info.packageNames=arrayOf(pkg)
        info.flags=(info.flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS.inv()) or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        ui.serviceInfo=info
        target=pkg
    }

    // Reuse the connection only. Never authorize an action with a cached tree.
    @Suppress("DEPRECATION")
    fun read(pkg:String,w:Int,h:Int):String {
        if(target!=pkg)selectTarget(pkg)
        // An animated page may never report idle. Bound the wait, then obtain a
        // fresh tree. Identity, secure-window and digest checks still apply.
        try {ui.waitForIdle(90,450)}catch(_:java.util.concurrent.TimeoutException){}
        check(ui.clearCache()){"无法刷新控件"}
        // Window focus can precede publication of the first accessibility root.
        // Retry only a missing root, never an action or a rejected window.
        var active=mainRoot()
        for(wait in listOf(40L,80L,160L,240L)){
            if(active!=null)break
            Thread.sleep(wait)
            check(ui.clearCache()){"无法刷新控件"}
            active=mainRoot()
        }
        val root=checkNotNull(active){"无法读取当前窗口"}
        val writer=StringWriter()
        val xml=Xml.newSerializer().also {it.setOutput(writer)}
        val rect=Rect()
        var count=0
        fun visit(node:AccessibilityNodeInfo,depth:Int,index:Int){
            check(depth<=80 && ++count<=1800 && node.packageName?.toString()==pkg &&
                node.windowId==root.windowId){"页面包含其他应用或过于复杂"}
            check(!node.isPassword){"检测到密码控件，已停止"}
            node.getBoundsInScreen(rect)
            if(!rect.intersect(0,0,w,h))rect.setEmpty()
            xml.startTag(null,"node")
            fun attr(key:String,value:Any?){
                val text=value?.toString().orEmpty()
                check(text.length<=100_000){"窗口信息过大"}
                xml.attribute(null,key,text)
            }
            attr("index",index)
            attr("package",pkg)
            attr("class",node.className)
            attr("resource-id",node.viewIdResourceName)
            attr("text",node.text)
            attr("content-desc",node.contentDescription)
            attr("hint",node.hintText)
            attr("password",node.isPassword)
            attr("editable",node.isEditable)
            attr("clickable",node.isClickable)
            attr("focused",node.isFocused)
            attr("focusable",node.isFocusable)
            attr("checked",node.isChecked)
            attr("checkable",node.isCheckable)
            attr("enabled",node.isEnabled)
            attr("selected",node.isSelected)
            attr("scrollable",node.isScrollable)
            attr("long-clickable",node.isLongClickable)
            attr("drawing-order",node.drawingOrder)
            attr("bounds",rect.toShortString())
            check(writer.buffer.length<=2_000_000){"窗口信息过大"}
            val children=node.childCount
            check(children in 0..1800){"页面过于复杂"}
            for(i in 0 until children){
                val child=checkNotNull(node.getChild(i)){"控件发生变化，请重新观察"}
                if(child.isVisibleToUser)visit(child,depth+1,i)
            }
            xml.endTag(null,"node")
        }
        xml.startTag(null,"hierarchy").attribute(null,"window",root.windowId.toString())
        visit(root,0,0)
        xml.endTag(null,"hierarchy")
        xml.flush()
        return writer.toString()
    }
}
