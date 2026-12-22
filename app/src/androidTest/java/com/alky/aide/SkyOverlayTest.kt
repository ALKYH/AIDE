package com.alky.aide

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SkyOverlayTest {
    private val runner=InstrumentationRegistry.getInstrumentation()
    private val ctx=runner.targetContext
    private val ui=runner.uiAutomation
    private fun find(node:AccessibilityNodeInfo?,label:String):AccessibilityNodeInfo? {
        node ?: return null
        if(node.packageName==ctx.packageName && node.contentDescription?.toString()==label)return node
        for(i in 0 until node.childCount)find(node.getChild(i),label)?.let {return it}
        return null
    }
    private fun node(label:String):AccessibilityNodeInfo{
        repeat(if(label=="结束听写")90 else 45){
            ui.windows.forEach {find(it.root,label)?.let {n->return n}}
            Thread.sleep(150)
        }
        error("未找到 "+label)
    }
    private fun click(label:String){
        assertTrue(node(label).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        Thread.sleep(300)
    }
    private fun assertIcons(vararg labels:String){
        val icons=mutableListOf<String>()
        fun visit(n:AccessibilityNodeInfo){
            if(n.className=="android.widget.ImageButton" && n.refresh() && n.isVisibleToUser)
                icons.add(n.contentDescription.toString())
            for(i in 0 until n.childCount)n.getChild(i)?.let(::visit)
        }
        // Window bounds and node visibility can lag the resize animation.
        repeat(20){
            icons.clear()
            ui.windows.mapNotNull {it.root}.firstOrNull {find(it,labels.first())!=null}?.let(::visit)
            if(icons==labels.toList())return
            Thread.sleep(100)
        }
        assertEquals(labels.toList(),icons)
    }
    private fun shot(name:String){
        if(InstrumentationRegistry.getArguments().getString("skyShots")!="1")return
        Thread.sleep(500)
        val bitmap=ui.takeScreenshot()
        ctx.cacheDir.resolve("phone-"+name+".png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
        bitmap.recycle()
    }
    @Test fun launchTwoTestAppsFromOverlay(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("skySwitch")=="1" && Settings.canDrawOverlays(ctx))
        val dm=ctx.resources.displayMetrics
        lateinit var panel:SkyOverlay
        runner.runOnMainSync {
            panel=SkyOverlay(ctx,false,dm.widthPixels,dm.heightPixels){}
            panel.show()
            panel.result("正在切换应用",true)
        }
        try{
            val apps=ctx.skyTargets()
            assertNull(apps.resolveApp(ctx.packageName))
            assertNull(apps.resolveApp("com.android.settings"))
            for(pkg in listOf("dev.aide.skytest","org.fossify.math","dev.aide.skytest")){
                val target=checkNotNull(apps.resolveApp(pkg)){pkg}
                runner.runOnMainSync {ctx.launchSkyApp(target)}
                for(i in 1..40){
                    Thread.sleep(200)
                    if(ui.rootInActiveWindow?.packageName?.toString()==pkg)break
                }
                assertEquals(pkg,ui.rootInActiveWindow?.packageName?.toString())
            }
        }finally{runner.runOnMainSync {panel.close()}}
    }
    @Test fun bubbleExpandsIntoThreeActionsAndLiveOutput() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("skyOverlay")=="1" && Settings.canDrawOverlays(ctx))
        val old=ui.serviceInfo.flags
        ui.serviceInfo=ui.serviceInfo.apply {flags=old or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS}
        val stopped=CompletableDeferred<Unit>()
        val dm=ctx.resources.displayMetrics
        lateinit var panel:SkyOverlay
        runner.runOnMainSync {
            panel=SkyOverlay(ctx,true,dm.widthPixels,dm.heightPixels){stopped.complete(Unit)}
            panel.show()
            panel.result("",true)
        }
        try {
            node("展开工具")
            assertIcons("展开工具")
            val compact=runBlocking {panel.mask()}
            assertEquals(compact.width(),compact.height())
            assertTrue(compact.width()<=dm.density*54)
            shot("compact")
            runner.runOnMainSync {panel.reply("正在读取项目文件。")}
            click("展开工具")
            node("返回 AIDE")
            assertIcons("输入文字任务","返回 AIDE","语音输入")
            fun output(text:String)=ui.windows.any {window->
                window.root?.findAccessibilityNodeInfosByText(text)?.any {it.packageName==ctx.packageName}==true
            }
            assertTrue(output("正在读取项目文件"))
            runBlocking {panel.state("分析第 2 帧")}
            runner.runOnMainSync {panel.reply("已打开项目，正在检查构建日志中的错误。")}
            Thread.sleep(350)
            assertTrue(output("已打开项目"))
            shot("expanded")
            click("收起工具")
            node("展开工具")
            assertFalse(output("已打开项目"))
            runner.runOnMainSync {panel.result("助手 · 已检查构建日志，未发现错误。",true)}
            click("展开工具")
            assertTrue(output("已检查构建日志"))
            assertIcons("输入文字任务","返回 AIDE","语音输入")
            click("输入文字任务")
            runBlocking {
                val entry=withTimeout(3000){panel.requests.receive()}
                assertEquals(SkyEntry.Keyboard,entry)
                val input=async(Dispatchers.Main){panel.input(entry)}
                node("悬浮窗任务输入")
                assertIcons("发送文字任务","返回 AIDE","取消输入")
                Thread.sleep(750)
                shot("keyboard")
                click("取消输入")
                assertNull(withTimeout(4000){input.await()})
            }
            if(InstrumentationRegistry.getArguments().getString("skyVoice")=="1"){
                check(hasMicrophonePermission(ctx) && SpeechOptions(ctx).preferred==SpeechEngine.Vosk)
                runner.runOnMainSync {panel.result("",true)}
                click("语音输入")
                runBlocking {
                    val entry=withTimeout(3000){panel.requests.receive()}
                    assertEquals(SkyEntry.Voice,entry)
                    val input=async(Dispatchers.Main){panel.input(entry)}
                    try {
                        node("结束听写")
                        assertIcons("输入文字任务","返回 AIDE","结束听写")
                        shot("voice")
                        click("取消语音")
                        assertNull(withTimeout(4000){input.await()})
                    }finally {input.cancel()}
                }
            }
            click("返回 AIDE")
            assertTrue(stopped.isCompleted)
            runner.runOnMainSync {panel.close()}
            repeat(35){
                if(ui.rootInActiveWindow?.packageName?.toString()==ctx.packageName)return
                Thread.sleep(200)
            }
            fail("未返回 AIDE")
        }finally{
            runner.runOnMainSync {panel.close()}
            ui.serviceInfo=ui.serviceInfo.apply {flags=old}
        }
    }

    @Test fun longPressStopsWithoutExpanding(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("skyOverlay")=="1" && Settings.canDrawOverlays(ctx))
        val old=ui.serviceInfo.flags
        ui.serviceInfo=ui.serviceInfo.apply {flags=old or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS}
        val stopped=CompletableDeferred<Unit>()
        val dm=ctx.resources.displayMetrics
        lateinit var panel:SkyOverlay
        runner.runOnMainSync {
            panel=SkyOverlay(ctx,false,dm.widthPixels,dm.heightPixels){stopped.complete(Unit)}
            panel.show()
        }
        try {
            click("展开工具")
            assertIcons("输入文字任务","返回 AIDE","语音输入")
            click("收起工具")
            assertTrue(node("展开工具").performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            runBlocking {withTimeout(2500){stopped.await()}}
        }finally{
            runner.runOnMainSync {panel.close()}
            ui.serviceInfo=ui.serviceInfo.apply {flags=old}
        }
    }
}