package com.alky.aide

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo as Window
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import rikka.shizuku.Shizuku

/**
 * Opt in on an isolated, unlocked emulator with the selected transport already authorized.
 * -e displayProbe 1 -e displayChannel Shizuku (or Root). No live model or user project.
 * With -e displayGrant 1 the tester may answer Shizuku's own permission dialog.
 * This test opens Fossify Calculator on display 0 and uses DeskClock as a secondary fixture.
 */
class VirtualScreenTest {
    private val clock="com.android.deskclock"
    private val calculator="org.fossify.math"

    private suspend fun <T:Any> await(label:String,read:()->T?):T {
        val deadline=SystemClock.elapsedRealtime()+15_000
        do {
            read()?.let {return it}
            delay(150)
        }while(SystemClock.elapsedRealtime()<deadline)
        error("Timeout waiting for $label")
    }

    private fun window(ui:UiAutomation,id:Int,pkg:String):Window? {
        ui.clearCache()
        return ui.windowsOnAllDisplays[id]?.singleOrNull {
            it.displayId==id && it.type==Window.TYPE_APPLICATION && it.isFocused &&
                it.root?.packageName?.toString()==pkg
        }
    }

    // Select a different native tab without touching an alarm, starting the timer or
    // depending on the emulator language. Reject a different layout rather than guessing.
    private data class Tabs(val boxes:List<Rect>,val selected:Int)
    private fun tabs(ui:UiAutomation,id:Int):Tabs? {
        val root=window(ui,id,clock)?.root ?: return null
        val group=root.findAccessibilityNodeInfosByViewId("$clock:id/tabs").singleOrNull() ?: return null
        val values=mutableMapOf<Rect,Boolean>()
        fun visit(node:Node){
            if(node.isVisibleToUser && node.isEnabled && (node.isClickable || node.isSelected)){
                val bounds=Rect().also {node.getBoundsInScreen(it)}
                if(!bounds.isEmpty && bounds.width()>=110 && bounds.top>=0 && bounds.bottom<=240){
                    values[bounds]=node.isSelected || values[bounds]==true
                }
            }
            for(i in 0 until node.childCount)node.getChild(i)?.let(::visit)
        }
        visit(group)
        // A selected tab can expose a second, selected text child. Count the outer hit area once.
        val cells=values.keys.filter {r->values.keys.none {it!=r && it.contains(r)}}.sortedBy {it.left}
        if(cells.size!=4 || cells.any {it.left<0 || it.right>720} || cells.zipWithNext().any {(a,b)->a.right>b.left})return null
        val selected=cells.indices.singleOrNull {values[cells[it]]==true} ?: return null
        return Tabs(cells,selected)
    }

    private fun visibleFrame(frame:ByteArray?):Boolean{
        if(frame==null || frame.isEmpty())return false
        val bitmap=BitmapFactory.decodeByteArray(frame,0,frame.size) ?: return false
        try {
            if(bitmap.height<=bitmap.width)return false
            val first=bitmap.getPixel(0,0)
            for(y in 0 until bitmap.height step 7)for(x in 0 until bitmap.width step 7)
                if(bitmap.getPixel(x,y)!=first)return true
            return false
        }finally{bitmap.recycle()}
    }

    @Test fun independentInputPreviewConflictAndRelease()=runBlocking {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("displayProbe")=="1")
        check(Build.HARDWARE=="ranchu" && Build.VERSION.SDK_INT>=34)
        val channel=args.getString("displayChannel") ?: "Shizuku"
        check(channel=="Root" || channel=="Shizuku")
        val runner=InstrumentationRegistry.getInstrumentation()
        val app=runner.targetContext
        val primary=checkNotNull(app.skyTarget(calculator)){"Install $calculator on the disposable emulator"}
        val secondary=checkNotNull(app.skyTarget(clock)){"Install $clock on the disposable emulator"}
        val ui=runner.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val original=ui.serviceInfo.flags
        try {
            ui.serviceInfo=ui.serviceInfo.apply {
                flags=original or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
            if(channel=="Shizuku"){
                await("Shizuku connection"){Unit.takeIf {Shizuku.pingBinder()}}
                val prompt=args.getString("displayGrant")=="1"
                if(prompt && !DeviceAccess.brokerReady()){
                    runner.runOnMainSync {Shizuku.requestPermission(4271)}
                }
                val until=SystemClock.elapsedRealtime()+if(prompt)60_000L else 15_000L
                while(!DeviceAccess.brokerReady() && SystemClock.elapsedRealtime()<until)delay(200)
                check(DeviceAccess.brokerReady()){DeviceAccess.brokerStatus()}
            }
            val launcher=checkNotNull(app.packageManager.getLaunchIntentForPackage(calculator)?.component){
                "No launcher activity for $calculator"
            }
            check(launcher.packageName==calculator)
            val am="am start -W --display 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${launcher.flattenToShortString()}"
            val result=ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(am)).bufferedReader().use {it.readText()}
            check(!result.contains("Error:",true) && !result.contains("Unable to resolve",true)){result}
            await("calculator on the main display"){window(ui,0,calculator)}
            delay(450)
            val primaryId=checkNotNull(window(ui,0,calculator)).id
            fun unchanged(){
                assertEquals("The user's main window changed",primaryId,window(ui,0,calculator)?.id)
            }
            val controls=args.getString("displayControls")=="1"
            val service=if(controls)await("AIDE accessibility service"){SkyAccessibility.connected} else null
            suspend fun snapshot(input:AccessibilityInput,target:SkyTarget):org.json.JSONObject {
                repeat(10){
                    try{
                        val key=input.skyWindow(target.pkg,target.uid)
                        return org.json.JSONObject(input.skyObserve(target.pkg,target.uid,key))
                    }catch(e:IllegalStateException){
                        if(e.message!=skyStaleFrame)throw e
                        delay(100)
                    }
                }
                error("Window did not settle")
            }
            suspend fun observe(target:SkyTarget,display:PhoneDisplay?=null){
                if(service==null)return
                val size=if(display==null)android.graphics.Point(
                    app.resources.displayMetrics.widthPixels,app.resources.displayMetrics.heightPixels)
                    else android.graphics.Point(720,1280)
                val input=AccessibilityInput(service,size,display)
                try {
                    val snapshot=snapshot(input,target)
                    val rows=snapshot.getString("controls").lines().count {"] " in it}
                    android.util.Log.i("DisplayProbe","display=${display?.id ?: 0} size=$size rows=$rows")
                    assertTrue("Expected named controls in ${target.pkg}",rows>0)
                }finally{input.skyCancel()}
            }
            if(controls){
                val prefs=app.getSharedPreferences("studio",0)
                prefs.setPhoneAccess(phoneControl)
                prefs.edit().putString("phone.channel",channel).putString(phoneDisplayKey,"虚拟屏").commit()
            }
            observe(primary)
            val closed=withVirtualScreen(app,checkNotNull(virtualChannel(channel,accessibility=true))){screen->
                assertTrue(screen.ready)
                assertTrue(screen.id>0)
                val display=service?.let {
                    val config=SkyLaunch(false,offlineModel,"","",false,ModelEngine.Native,channel=channel,
                        accessibility=true,virtual=true,binding=SkyBinding.current(app))
                    PhoneDisplay(app,config,screen,it)
                }
                val session=display?.let {PhoneDisplaySession("probe",it,this,{},{})}
                session?.attach()
                try {
                    if(display!=null)display.launch(secondary) else screen.launch(secondary)
                    var last:Tabs?=null
                    val before=await("stable clock tabs on private display"){
                        val now=tabs(ui,screen.id)
                        val stable=now?.takeIf {it==last}
                        last=now
                        stable
                    }
                    unchanged()
                    screen.confirm(secondary.pkg,secondary.uid)
                    val target=(before.selected+1)%before.boxes.size
                    val box=before.boxes[target]
                    val dump=ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("dumpsys window displays"))
                        .bufferedReader().use {it.readText()}
                    assertEquals(primary.pkg,SkyDeviceRules.foreground(dump,primary.uid))
                    assertTrue(VirtualScreenRules.focus(dump,screen.id,secondary.pkg).isNotEmpty())
                    observe(secondary,display)
                    if(service!=null && display!=null){
                        val input=AccessibilityInput(service,android.graphics.Point(720,1280),display)
                        try {
                            val frame=snapshot(input,secondary)
                            input.skyAct(frame.getString("frame"),1,box.centerX()*480/720,box.centerY()*800/1280,0,0,"")
                        }finally{input.skyCancel()}
                    }else screen.inject(secondary.pkg,secondary.uid,1,box.centerX(),box.centerY(),0,0)
                    await("selected tab on private display"){tabs(ui,screen.id)?.takeIf {it.selected==target}}
                    unchanged()
                    await("non-blank private preview"){
                        Unit.takeIf {visibleFrame(screen.preview(secondary.pkg,secondary.uid))}
                    }
                    assertTrue("Refuse input authority for a mismatched UID",
                        runCatching {screen.confirm(secondary.pkg,secondary.uid+1)}.isFailure)
                    screen.confirm(secondary.pkg,secondary.uid)
                    assertTrue("Do not move the user's current task to the private display",
                        runCatching {screen.launch(primary)}.isFailure)
                    delay(450)
                    unchanged()
                    screen.confirm(secondary.pkg,secondary.uid)
                    screen
                }finally{session?.close()}
            }
            assertFalse(closed.ready)
            assertTrue(runCatching {closed.preview(secondary.pkg,secondary.uid)}.isFailure)
            await("removal of private display windows"){
                ui.clearCache()
                Unit.takeIf {ui.windowsOnAllDisplays[closed.id].isNullOrEmpty()}
            }
            unchanged()
        }finally{
            ui.serviceInfo=ui.serviceInfo.apply {flags=original}
        }
    }
}
