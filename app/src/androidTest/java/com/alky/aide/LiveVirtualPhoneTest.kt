package com.alky.aide

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

// Opt in only on an empty disposable AVD with Shizuku authorized, DeskClock and
// Fossify Calculator. Uses the real chat composer, device planner and foreground service.
class LiveVirtualPhoneTest {
    @get:Rule val ui=createEmptyComposeRule()

    @Test fun backgroundRound(){
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("virtualLive")=="1" && Build.HARDWARE=="ranchu" && Build.VERSION.SDK_INT>=34)
        val runner=InstrumentationRegistry.getInstrumentation()
        val automation=runner.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val ctx=runner.targetContext
        val prefs=ctx.getSharedPreferences("studio",0)
        val file=File(ctx.cacheDir,"live-model.json")
        val conf=try {JSONObject(file.readText())}finally {file.delete()}
        val url=conf.getString("url")
        val model=conf.getString("model")
        val clock="com.android.deskclock"
        val calc="org.fossify.math"
        val floating=args.getString("floating")=="1"
        val demo=floating || args.getString("manual")=="1"
        // Android Settings can suppress all third-party overlays. Use another local
        // app as the foreground fixture when testing user gestures on the overlay.
        val mainApp=if(floating)"org.fossify.notes" else "com.android.settings"
        val channel=args.getString("displayChannel") ?: "Shizuku"
        check(url.startsWith("https://") && !prefs.contains("url") && !prefs.contains("chat"))
        check(ctx.skyTarget(clock)!=null && ctx.skyTarget(calc)!=null && channel in listOf("Shizuku","Root"))
        val report=File(ctx.cacheDir,"virtual-report").apply {writeText("")}
        val session=ModelSession()
        val flags=automation.serviceInfo.flags
        var start=SystemClock.elapsedRealtime()
        fun elapsed()=SystemClock.elapsedRealtime()-start
        fun record(line:String){report.appendText(elapsed().toString()+" "+phoneExcerpt(line,180)+"\n")}
        fun shell(cmd:String)=ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(cmd))
            .bufferedReader().use {it.readText()}
        check(shell("getprop ro.boot.qemu").trim()=="1")
        try {
            automation.serviceInfo=automation.serviceInfo.apply {
                this.flags=flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            }
            session.update(ctx,url,conf.getString("key"),true)
            prefs.setPhoneAccess(phoneControl)
            prefs.edit().putString("phone.channel",channel).putString(phoneDisplayKey,"虚拟屏")
                .putString("phone.share","off").putString("url",url).putString("model",model)
                .putString("chatModel",model).putString("modelEngine",ModelEngine.Native.name)
                .putString("toolGroups","手机操作").putString("chatSuggestions","关")
                .putString("taskAlerts","关").putString("phone.plan","on").commit()
            ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
            record("Waiting for accessibility")
            ui.waitUntil(40000){SkyAccessibility.connected!=null && DeviceAccess.brokerReady()}
            ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                ui.waitUntil(20000){ui.onAllNodesWithContentDescription("消息").fetchSemanticsNodes().isNotEmpty()}
                val goal="打开 "+clock+" 查看 Stopwatch 标签的初始读数，不要启动计时。然后打开 "+calc+
                    " 在计算器上按键计算 17×23 并按等号，读取实际结果。汇总两项读数。"
                ui.onNodeWithContentDescription("消息").performTextReplacement("/device "+goal)
                ui.waitForIdle()
                start=SystemClock.elapsedRealtime()
                ui.onNodeWithContentDescription("发送").performClick()
                record("Sent")
                var last=""
                var window=""
                var status=""
                var bg=false
                var samples=0
                var preview=false
                var taken=false
                var resumed=false
                var opened=false
                var card=""
                var approvals=0
                var mainId=-1
                val visited=mutableSetOf<String>()
                var product=false
                var keypad=false
                var receipt=""
                while(elapsed()<210000){
                    ui.mainClock.advanceTimeBy(128)
                    val control=PhoneDisplayControl.session.value
                    val id=control?.card ?: prefs.getString("chat","").orEmpty()
                        .substringAfterLast("工具 · @","").substringBefore("\n")
                    val result=phoneCard(prefs,id)
                    if(result!=null){
                        check(card.isEmpty() || card==id)
                        card=id
                        val state=result.optString("state")
                        if(state.isNotEmpty() && state!="running"){
                            receipt=phoneExcerpt(result.optString("detail"),220)
                            record(state+" "+receipt)
                            check(state=="ok"){receipt}
                            break
                        }
                    }
                    if(control!=null){
                        automation.clearCache()
                        val windows=automation.windowsOnAllDisplays
                        fun focused(display:Int)=windows[display]?.firstOrNull {
                            it.type==AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
                        }
                        val main=focused(0)
                        val pkg=main?.root?.packageName?.toString()
                        if(bg && pkg!=null){
                            check(pkg==mainApp){"Main display changed to "+pkg}
                            if(mainId<0)mainId=main.id
                            check(main.id==mainId){"Main window changed"}
                            samples++
                        }
                        val other=(0 until windows.size()).map {windows.keyAt(it)}.filter {it>0}
                            .mapNotNull {focused(it)?.root}.singleOrNull()
                        val target=other?.packageName?.toString()
                        if(target!=null && window!=target){
                            window=target
                            record("main="+pkg+" secondary="+target)
                            visited.add(target)
                        }
                        if(target==calc && other!=null){
                            if(other.findAccessibilityNodeInfosByText("391").isNotEmpty())product=true
                            if(!keypad){
                                val keys=mutableListOf<String>()
                                fun scan(n:android.view.accessibility.AccessibilityNodeInfo){
                                    if(n.isVisibleToUser && !n.isPassword){
                                        val text=n.text?.toString().orEmpty()
                                        if(text.length==1 && text.first() in "0123456789+-−×÷*/=")
                                            keys.add((if(n.isClickable)"b" else "v")+text)
                                        for(i in 0 until n.childCount)n.getChild(i)?.let(::scan)
                                    }
                                }
                                scan(other)
                                if(keys.size>10){record("Keys "+keys.joinToString());keypad=true}
                            }
                        }
                        val label=control.status.value
                        if(label!=status){record(label);status=label}
                        control.paused.value?.let {record("Paused "+it);error(phoneExcerpt(it,120))}
                        if(demo && !opened && !bg && target==clock){
                            check(!control.floating.value){"A floating window opened by default"}
                            val toggle=ui.onAllNodesWithText("实时预览")
                            if(toggle.fetchSemanticsNodes().isNotEmpty())toggle.onFirst().performClick()
                            opened=true
                        }
                        if(demo && !taken && control.frame.value!=null){
                            preview=true
                            record("Live frame")
                            ui.onNodeWithText("接管").performClick()
                            taken=true
                        }
                        if(taken && control.canResume.value && !resumed){
                            record("Manual")
                            if(args.getString("zoom")=="1"){
                                ui.onNodeWithContentDescription("放大虚拟屏").performClick()
                                ui.waitUntil(6000){
                                    ui.onAllNodesWithContentDescription("已接管虚拟屏，点按或滑动以操作")
                                        .fetchSemanticsNodes().isNotEmpty() && control.frame.value!=null
                                }
                                ui.mainClock.advanceTimeBy(400)
                                record("Zoomed")
                                Thread.sleep(1800)
                                ui.onNodeWithContentDescription("关闭放大预览").performClick()
                            }else Thread.sleep(1800)
                            if(floating){
                                ui.onNodeWithContentDescription("打开虚拟屏悬浮窗").performClick()
                                ui.waitUntil(4000){control.floating.value}
                                val launch=checkNotNull(ctx.packageManager.getLaunchIntentForPackage(mainApp)?.component)
                                shell("am start -W --display 0 -n "+launch.flattenToShortString())
                                Thread.sleep(800)
                                record("Foreground "+mainApp)
                                bg=true
                                fun bounds(label:String):Rect {
                                    var box:Rect?=null
                                    fun find(n:Node,window:Rect){
                                        if(n.isVisibleToUser && n.contentDescription?.toString()==label){
                                            // After moving and enlarging an overlay, getBoundsInScreen
                                            // can temporarily include the old top-left translation.
                                            val local=Rect().also {n.getBoundsInWindow(it)}
                                            local.offset(window.left,window.top)
                                            if(window.contains(local))box=local
                                        }
                                        for(i in 0 until n.childCount)n.getChild(i)?.let {find(it,window)}
                                    }
                                    ui.waitUntil(6000){
                                        automation.clearCache()
                                        val visible=automation.windowsOnAllDisplays[0].orEmpty()
                                        val focused=visible.firstOrNull {it.type==AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused}
                                        check(focused?.root?.packageName?.toString()==mainApp){"Overlay stole focus"}
                                        if(mainId<0)mainId=focused.id
                                        check(mainId==focused.id)
                                        visible.forEach {w->
                                            val root=w.root ?: return@forEach
                                            if(root.packageName?.toString()==ctx.packageName)
                                                find(root,Rect().also {w.getBoundsInScreen(it)})
                                        }
                                        box?.isEmpty==false
                                    }
                                    return checkNotNull(box)
                                }
                                fun tap(label:String){
                                    val b=bounds(label)
                                    shell("input -d 0 tap "+b.centerX()+" "+b.centerY())
                                    Thread.sleep(660)
                                    record("Main tap "+label)
                                }
                                val small=bounds("放大虚拟屏")
                                val x=small.centerX()
                                val y=small.centerY()
                                shell("input -d 0 swipe "+x+" "+y+" "+(x-100)+" "+(y+80)+" 370")
                                Thread.sleep(400)
                                check(bounds("放大虚拟屏")!=small){"Window did not move"}
                                record("Floating window moved")
                                tap("放大虚拟屏")
                                val area=bounds("虚拟屏实时预览")
                                check(area.width()>small.width())
                                fun tabs():List<Pair<Rect,Boolean>>{
                                    automation.clearCache()
                                    val all=automation.windowsOnAllDisplays
                                    val root=(0 until all.size()).map {all.keyAt(it)}.filter {it>0}.flatMap {all[it].orEmpty()}
                                        .mapNotNull {it.root}.first {it.packageName?.toString()==clock}
                                    val rows=mutableMapOf<Rect,Boolean>()
                                    fun visit(n:Node){
                                        val b=Rect().also {n.getBoundsInScreen(it)}
                                        if(n.isVisibleToUser && n.isEnabled && (n.isClickable || n.isSelected) &&
                                            b.width()>=110 && b.top>=0 && b.bottom<=240)rows[b]=n.isSelected || rows[b]==true
                                        for(i in 0 until n.childCount)n.getChild(i)?.let(::visit)
                                    }
                                    visit(root.findAccessibilityNodeInfosByViewId(clock+":id/tabs").single())
                                    return rows.toList().filter {(r,_)->rows.keys.none {it!=r && it.contains(r)}}.sortedBy {it.first.left}
                                }
                                val before=tabs()
                                check(before.size==4 && before.count {it.second}==1)
                                val dest=if(before[2].second)1 else 2
                                val tab=before[dest].first
                                val px=area.left+area.width()*tab.centerX()/720
                                val py=area.top+area.height()*tab.centerY()/1280
                                record("Before manual action "+area.toShortString()+" tab "+tab.toShortString()+" ready="+control.canResume.value+" image="+(control.frame.value!=null))
                                ui.waitUntil(4000){control.frame.value!=null}
                                Thread.sleep(550)
                                shell("input -d 0 tap "+px+" "+py)
                                Thread.sleep(650)
                                record("After manual action "+control.status.value+" tabs="+tabs().map {it.second})
                                ui.waitUntil(4500){tabs().getOrNull(dest)?.second==true}
                                record("Verified manual tab change")
                                tap("收起虚拟屏")
                                check(bounds("放大虚拟屏").width()==small.width())
                                tap("放大虚拟屏")
                                tap("继续")
                                tap("关闭悬浮窗，后台继续")
                                check(!control.floating.value && !control.manual.value && control.automatic)
                                record("Closed window without stopping")
                            }else ui.onNodeWithText("继续").performClick()
                            resumed=true
                            record("Resumed")
                        }
                        if(!bg && (!demo || resumed && !control.manual.value) && target==clock){
                            shell("am start -W --display 0 -a android.settings.SETTINGS")
                            Thread.sleep(350)
                            record("Settings in foreground")
                            bg=true
                        }
                        control.prompt.value?.let {q->
                            if(last!=q){
                                record("Approval "+q)
                                check(++approvals<=10){"Unexpected number of actions"}
                                check(target in setOf(clock,calc) && q.substringBefore('\n').endsWith(target!!) &&
                                    (q.substringAfter('\n').matches(Regex("""点击 \d+, \d+""")) ||
                                    q.substringAfter('\n')=="切换到 "+calc)){"Unexpected operation"}
                                control.approve(true,q)
                                last=q
                            }
                        }
                    }
                    Thread.sleep(110)
                }
                record("main checks="+samples+" product on screen="+product)
                check(card.isNotBlank() && visited.containsAll(listOf(clock,calc)) && samples>=3)
                check("391" in receipt && product){"Expected real calculator result"}
                if(demo)check(preview && resumed)
            }
        }finally{
            PhoneDisplayControl.session.value?.stop()
            session.update(ctx,"","",false)
            prefs.edit().remove("url").remove("chat").commit()
            automation.serviceInfo=automation.serviceInfo.apply {this.flags=flags}
        }
    }
}
