package com.alky.aide

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

/** -e queueProbe yes on a clean disposable AVD with notifications granted.
 * Real Studio, queue, Native transport and foreground service. Only HTTPS replies are staged.
 */
class BackgroundQueueTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs=ctx.getSharedPreferences("studio",0)
    private val manager=ctx.getSystemService(NotificationManager::class.java)
    private val questions=listOf("第一份记录仅回复甲","第二份记录仅回复乙","第三份记录仅回复丙","第四份记录仅回复丁")
    private val answers=listOf("第一份核验完成","第二份核验完成","第三份核验完成","不应写入的迟到回复")
    private val arrived=List(questions.size){CountDownLatch(1)}
    private val release=List(questions.size){CountDownLatch(1)}

    private fun chat()=prefs.getString("chat","").orEmpty()
    private fun notice(id:Int)=manager.activeNotifications.firstOrNull {it.id==id}
    private fun await(reason:String,check:()->Boolean){
        val deadline=SystemClock.uptimeMillis()+20000
        while(SystemClock.uptimeMillis()<deadline){
            if(check())return
            SystemClock.sleep(40)
        }
        fail(reason)
    }

    private fun node(matcher:SemanticsMatcher):SemanticsNodeInteraction{
        val list=ui.onAllNodes(matcher)
        ui.waitUntil(18000){list.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return list.onFirst()
    }

    private fun submit(index:Int,queue:Boolean){
        node(hasContentDescription("消息") and hasSetTextAction()).performTextReplacement(questions[index])
        Espresso.closeSoftKeyboard()
        node(hasContentDescription(if(queue)"排队发送" else "发送") and isEnabled()).performTouchInput {click()}
        if(queue){
            node(hasTestTag("queue-slot-0") and isEnabled()).performClick()
            node(hasText("等待发送 · 1")).assertExists()
        }
    }

    private fun runPair(index:Int,cancel:Boolean){
        val second=index+1
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            submit(index,false)
            assertTrue("First request did not reach Native endpoint",arrived[index].await(20,TimeUnit.SECONDS))
            await("Foreground notification did not start"){notice(TaskAlerts.running)!=null}
            val key=checkNotNull(notice(TaskAlerts.running)).key
            submit(second,true)
            assertFalse(questions[second] in chat())
            assertEquals(1L,arrived[second].count)
            ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            await("Studio never stopped"){scenario.state==Lifecycle.State.CREATED}

            fun ongoing():Notification{
                val entry=checkNotNull(notice(TaskAlerts.running)){"Queue dropped its running notification"}
                assertEquals(key,entry.key)
                assertTrue("Queue lost foreground service",entry.notification.flags and Notification.FLAG_FOREGROUND_SERVICE!=0)
                assertTrue("Missing stop action",entry.notification.actions.orEmpty().any {it.title.toString()=="停止"})
                return entry.notification
            }
            val firstStop=ongoing().actions.first {it.title.toString()=="停止"}.actionIntent
            release[index].countDown()
            // No Compose interaction or Activity resume between Home and the second reply.
            await("Queue did not continue in the background"){
                ongoing()
                arrived[second].count==0L
            }
            assertEquals(Lifecycle.State.CREATED,scenario.state)
            assertTrue(answers[index] in chat())
            assertTrue(questions[second] in chat())
            assertFalse(answers[second] in chat())
            await("Queue did not refresh the notification stop target"){
                ongoing().actions.first {it.title.toString()=="停止"}.actionIntent!=firstStop
            }
            assertNull("Intermediate turn posted a completion reminder",notice(7112))
            if(cancel){
                firstStop.send()
                SystemClock.sleep(400)
                ongoing().actions.first {it.title.toString()=="停止"}.actionIntent.send()
                await("Notification stop did not cancel the queued request"){notice(TaskAlerts.running)==null}
                release[second].countDown()
                SystemClock.sleep(600)
                assertFalse("Cancelled reply was committed",answers[second] in chat())
            }else{
                release[second].countDown()
                await("Second reply was not recorded"){answers[second] in chat()}
                await("Finished queue did not release notification"){notice(TaskAlerts.running)==null}
                await("Missing background completion notice"){notice(7112)!=null}
            }
            assertEquals(Lifecycle.State.CREATED,scenario.state)
            assertEquals("first",prefs.getString("chatThread","first"))
        }
    }

    @Test fun homeContinuesNativeQueueAndStopCancelsTheNextTurn(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("queueProbe")=="yes")
        check(!prefs.contains("url") && !prefs.contains("chat")){"Use a clean test app"}
        check(ctx.getSharedPreferences("projects",0).getString("active","default")=="default")
        check(manager.areNotificationsEnabled()){"Grant POST_NOTIFICATIONS first"}
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        try{
            val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            MockWebServer().use {server->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
                server.dispatcher=object:Dispatcher(){
                    private val next=AtomicInteger()
                    override fun dispatch(request:RecordedRequest):MockResponse{
                        val index=next.getAndIncrement()
                        if(index !in questions.indices)return MockResponse().setResponseCode(400)
                        arrived[index].countDown()
                        if(!release[index].await(90,TimeUnit.SECONDS))return MockResponse().setResponseCode(504)
                        val choice=JSONObject().put("message",msg("assistant",answers[index]))
                        return MockResponse().setBody(JSONObject().put("choices",JSONArray().put(choice)).toString())
                    }
                }
                server.start()
                prefs.edit().putString("url",server.url("/v1").toString()).putString("model","fixture")
                    .putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                    .putString("chatSuggestions","关").putString("taskAlerts","开")
                    .putBoolean("backgroundQueue",true).putBoolean("askedTaskAlerts",true)
                    .putString("chatThread","first").commit()
                ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
                try{
                    runPair(0,cancel=false)
                    runPair(2,cancel=true)
                    assertEquals(questions.size,server.requestCount)
                    for((index,text) in questions.withIndex()){
                        val raw=checkNotNull(server.takeRequest(3,TimeUnit.SECONDS)).body.readUtf8()
                        val messages=JSONObject(raw).getJSONArray("messages")
                        val latest=(0 until messages.length()).map {messages.getJSONObject(it)}.last {it.optString("role")=="user"}
                        assertTrue("Wrong prompt order at $index",text in latest.optString("content"))
                        if(index%2==1)assertTrue("Missing first answer at $index",answers[index-1] in raw)
                    }
                    val sent=chatLines(chat()).filter {it.text.startsWith("你 · ")}
                    assertEquals(questions.map {"你 · "+it},sent.map {it.text})
                    assertEquals(questions.size,sent.map {checkNotNull(prefs.getString("turn.first."+it.offset,null))}.distinct().size)
                }finally{release.forEach {it.countDown()}}
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(tls)}
    }
}
