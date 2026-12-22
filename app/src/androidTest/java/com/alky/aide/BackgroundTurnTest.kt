package com.alky.aide

import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BackgroundTurnTest {
    @Test fun homeKeepsTurnAliveAndNotificationsAreActionable(){
        val harness=InstrumentationRegistry.getInstrumentation()
        val ctx=harness.targetContext
        val manager=ctx.getSystemService(NotificationManager::class.java)
        if(Build.VERSION.SDK_INT>=33)harness.uiAutomation.grantRuntimePermission(ctx.packageName,android.Manifest.permission.POST_NOTIFICATIONS)
        fun notification(id:Int)=manager.activeNotifications.firstOrNull {it.id==id}?.notification
        fun await(check:()->Boolean){
            repeat(100){if(check())return;Thread.sleep(80)}
            assertTrue(check())
        }
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            lateinit var job:Job
            val gate=CompletableDeferred<Unit>()
            scenario.onActivity {activity->
                job=activity.lifecycleScope.launch {
                    gate.await()
                    TaskAlerts.prompt(ctx,"助手需要操作授权")
                    try {awaitCancellation()} finally {TaskAlerts.prompt(ctx,null);TurnService.end("test")}
                }
                assertTrue(TurnService.begin(ctx,"test",job))
            }
            await {notification(TaskAlerts.running)!=null}
            val stop=notification(TaskAlerts.running)!!.actions.first().actionIntent
            ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            await {scenario.state==androidx.lifecycle.Lifecycle.State.CREATED}
            gate.complete(Unit)
            await {notification(7111)!=null}
            assertTrue(job.isActive)
            stop.send()
            await {job.isCancelled && notification(TaskAlerts.running)==null && notification(7111)==null}
            TaskAlerts.finished(ctx,false)
            await {notification(7112)!=null}
            TaskAlerts.built(ctx,false)
            await {notification(7113)!=null}
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                harness.uiAutomation.executeShellCommand("am start -n com.alky.aide/.Studio")
            ).use { it.readBytes() }
            await {notification(7112)==null && notification(7113)==null}
        }
    }
}
