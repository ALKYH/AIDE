package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/**
 * Opt in with -e overlayProbe yes on an unlocked, idle disposable emulator after onboarding.
 * The caller grants SYSTEM_ALERT_WINDOW through AppOps and POST_NOTIFICATIONS if required.
 * No model, user prompt or real scheduled automation is needed for this UI lifecycle test.
 */
class TaskOverlayTest {
    private val instrument=InstrumentationRegistry.getInstrumentation()
    private val ctx=instrument.targetContext
    private val manager=ctx.getSystemService(NotificationManager::class.java)
    private fun notification(id:Int)=manager.activeNotifications.firstOrNull {it.id==id}?.notification

    private fun await(description:String,check:()->Boolean){
        val end=SystemClock.uptimeMillis()+15000
        while(SystemClock.uptimeMillis()<end){
            if(check())return
            SystemClock.sleep(80)
        }
        fail(description)
    }

    private fun home(scenario:ActivityScenario<Studio>){
        ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        await("Studio did not move to background"){scenario.state==Lifecycle.State.CREATED}
    }

    // Look only at attached application overlay roots in this process. Do not depend
    // on screenshots or accessibility exposure of the secure, obscured-touch-filtered view.
    private fun button(label:String):Point?{
        var result:Point?=null
        instrument.runOnMainSync {
            fun visit(view:View){
                if(result!=null || !view.isShown)return
                if(view.contentDescription?.contains(label)==true && view.width>0 && view.height>0){
                    val xy=IntArray(2)
                    view.getLocationOnScreen(xy)
                    result=Point(xy[0]+view.width/2,xy[1]+view.height/2)
                }else if(view is ViewGroup)for(i in 0 until view.childCount)visit(view.getChildAt(i))
            }
            for(root in WindowInspector.getGlobalWindowViews()){
                val window=root.layoutParams as? WindowManager.LayoutParams ?: continue
                if(window.type==WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY && root.isAttachedToWindow)visit(root)
            }
        }
        return result
    }

    private fun touch(label:String,drag:Int=0):Point{
        await("Missing overlay control: $label"){button(label)!=null}
        SystemClock.sleep(300)
        val point=checkNotNull(button(label))
        val start=SystemClock.uptimeMillis()
        fun send(action:Int,offset:Int=0){
            val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,point.x.toFloat(),(point.y+offset).toFloat(),0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try{assertTrue(instrument.uiAutomation.injectInputEvent(event,true))}finally{event.recycle()}
            SystemClock.sleep(40)
        }
        send(MotionEvent.ACTION_DOWN)
        if(drag!=0)for(i in 1..4)send(MotionEvent.ACTION_MOVE,drag*i/4)
        send(MotionEvent.ACTION_UP,drag)
        return point
    }

    @Test fun manualAndScheduledTasksHaveIndependentActionsAndOverlay(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("overlayProbe")=="yes")
        assertTrue("Grant overlay AppOp before this test",Settings.canDrawOverlays(ctx))
        assertTrue("Allow app notifications before this test",manager.areNotificationsEnabled())
        check(ctx.getSharedPreferences("first-run",0).getBoolean("complete",false))
        val settings=ctx.getSharedPreferences("studio",0)
        val oldOverlay=settings.all["taskOverlay"] as? Boolean
        val oldAlerts=settings.getString("taskAlerts",null)
        val project=ctx.getSharedPreferences("projects",0).getString("active","default")!!
        val shelf=FlowShelf(ctx,project)
        val initial=shelf.chat.getString("chatThread","first")!!
        val selection=shelf.store.getString("selected",null)
        val manual=CompletableDeferred<Unit>()
        val scheduled=CompletableDeferred<Unit>()
        val next=CompletableDeferred<Unit>()
        val token=UUID.randomUUID().toString()
        val id=shelf.create(FlowSpec("浮窗验证",listOf(FlowNode(prompt="仅用于测试跳转"))))
        try{
            settings.edit().putBoolean("taskOverlay",true).putString("taskAlerts","开").commit()
            val launch=Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<Studio>(launch).use {scenario->
                scenario.onActivity {
                    assertTrue(TurnService.begin(it,token,manual,project,initial))
                    manual.invokeOnCompletion {Handler(Looper.getMainLooper()).post {TurnService.end(token)}}
                    TurnService.stage("手动任务测试")
                }
                await("Missing foreground task progress"){
                    notification(7110)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()=="手动任务测试"
                }
                assertNull(button("隐藏本次悬浮窗"))
                home(scenario)
                val distance=ctx.resources.displayMetrics.heightPixels/6
                val before=touch("返回对话",distance)
                await("Drag did not move the capsule"){(button("返回对话")?.y ?: 0)>before.y+distance/2}
                touch("隐藏本次悬浮窗")
                await("Close did not hide the capsule"){button("隐藏本次悬浮窗")==null}
                instrument.runOnMainSync {TurnService.stage("手动任务继续")}
                await("Closing the capsule interrupted updates"){
                    notification(7110)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()=="手动任务继续"
                }
                assertTrue(manual.isActive)
                assertNull(button("隐藏本次悬浮窗"))
                checkNotNull(notification(7110)).actions.first().actionIntent.send()
                await("Foreground stop did not release notification"){manual.isCancelled && notification(7110)==null}

                instrument.runOnMainSync {TaskAlerts.schedule(ctx,project,id,scheduled,"定时进度测试")}
                await("Missing independent schedule notification"){notification(7115)!=null}
                assertNull(notification(7110))
                val notice=checkNotNull(notification(7115))
                val destination=PendingIntent.getActivity(ctx,0,TaskAlerts.destination(ctx,0,project to id),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
                assertNotNull(destination)
                assertEquals(destination,notice.contentIntent)
                touch("返回对话")
                await("Overlay did not open the scheduled conversation"){
                    scenario.state==Lifecycle.State.RESUMED && shelf.chat.getString("chatThread",null)==id
                }
                await("Visible Studio must hide background UI"){notification(7115)==null && button("返回对话")==null}
                home(scenario)
                instrument.runOnMainSync {TaskAlerts.schedule(ctx,project,id,scheduled,"等待测试确认",waiting=true)}
                await("Missing confirmation reminder"){notification(7116)!=null && notification(7115)!=null}
                val stop=checkNotNull(notification(7115)).actions.first().actionIntent
                stop.send()
                await("Scheduled stop did not clean up"){
                    scheduled.isCancelled && notification(7115)==null && notification(7116)==null && button("返回对话")==null
                }
                instrument.runOnMainSync {
                    TaskAlerts.schedule(ctx,project,id,next,"下一次定时任务")
                    TaskAlerts.schedule(ctx,project,id,scheduled,null)
                }
                await("A stale completion removed the next run"){notification(7115)!=null && button("停止任务")!=null}
                runCatching {stop.send()}
                SystemClock.sleep(500)
                assertTrue("A stale stop action cancelled the next run",next.isActive)
                touch("停止任务")
                await("Overlay stop did not cancel and clean up"){
                    next.isCancelled && notification(7115)==null && button("停止任务")==null
                }
            }
        }finally{
            instrument.runOnMainSync {
                manual.cancel();scheduled.cancel();next.cancel()
                TurnService.end(token)
                TaskAlerts.schedule(ctx,project,id,scheduled,null)
                TaskAlerts.schedule(ctx,project,id,next,null)
                if(shelf.chat.getString("chatThread",null)==id)shelf.activate(initial,shelf.text(id))
                shelf.delete(id)
                shelf.store.edit().putString("selected",selection).commit()
                shelf.chat.edit().remove("seen.$id").remove("thread.$id").remove("workflow.name.$id").commit()
                settings.edit().apply {
                    if(oldOverlay==null)remove("taskOverlay") else putBoolean("taskOverlay",oldOverlay)
                    putString("taskAlerts",oldAlerts)
                }.commit()
            }
        }
    }
}
