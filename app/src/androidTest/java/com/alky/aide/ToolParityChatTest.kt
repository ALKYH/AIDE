package com.alky.aide

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Runs against an empty disposable app, without model credentials. */
class ToolParityChatTest {
    @get:Rule val ui=createEmptyComposeRule()
    @Test fun promptPlanAndPreview(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("qa45")=="isolated")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val prefs=context.getSharedPreferences("studio",0)
        check(!prefs.contains("url") && !prefs.contains("chat"))
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val host=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val client=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val ws=Workspace(context)
        ws.write("qa45.html","<p>Preview QA45</p>")
        fun reply(message:JSONObject)=MockResponse().setBody(
            JSONObject().put("choices",JSONArray().put(JSONObject().put("message",message))).toString())
        fun call(id:String,name:String,args:JSONObject)=reply(msg("assistant","").put("tool_calls",JSONArray()
            .put(JSONObject().put("id",id).put("type","function")
                .put("function",JSONObject().put("name",name).put("arguments",args.toString())))))
        fun tap(label:String){
            val nodes=ui.onAllNodesWithText(label)
            ui.waitUntil(18000){nodes.fetchSemanticsNodes().isNotEmpty()}
            nodes.onFirst().performClick()
        }
        try{
            HttpsURLConnection.setDefaultSSLSocketFactory(client.sslSocketFactory())
            MockWebServer().use {server->
                server.useHttps(host.sslSocketFactory(),false)
                server.start()
                server.enqueue(call("plan","interaction",JSONObject().put("action","plan")
                    .put("plan",JSONArray().put(JSONObject().put("step","QA45-check").put("status","in_progress")))))
                server.enqueue(call("question","interaction",JSONObject().put("action","ask").put("question","确认测试视图")
                    .put("options",JSONArray(listOf("QA45-demo","QA45-other")))))
                server.enqueue(call("preview","filesystem",JSONObject().put("action","preview").put("path","qa45.html")))
                server.enqueue(reply(msg("assistant","QA45 done")))
                prefs.edit().putString("url",server.url("/v1").toString()).putString("model","fixture")
                    .putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                    .putString("toolGroups",toolGroups.keys.joinToString(",")).putString("projectType","general")
                    .putBoolean("execution.auto",true).putString("chatSuggestions","关").putString("taskAlerts","关").commit()
                context.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
                ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    ui.waitUntil(20000){ui.onAllNodesWithContentDescription("消息").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithContentDescription("消息").performTextReplacement("请安排计划，提问后预览 qa45.html")
                    ui.onNodeWithContentDescription("发送").performTouchInput {click()}
                    tap("QA45-demo")
                    ui.waitUntil(20000){
                        if(ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isNotEmpty())
                            ui.onAllNodesWithText("仅允许这次").onFirst().performClick()
                        ui.onAllNodesWithText("静态预览").fetchSemanticsNodes().isNotEmpty()
                    }
                    ui.onAllNodesWithText("qa45.html").onFirst().assertExists()
                    tap("关闭")
                    ui.waitUntil(10000){server.requestCount>=4}
                    val sent=List(4){JSONObject(checkNotNull(server.takeRequest(2,TimeUnit.SECONDS)).body.readUtf8())}
                    val definitions=sent.first().getJSONArray("tools").toString()
                    check("interaction" in definitions && "filesystem" in definitions && "preview" in definitions)
                    check(prefs.all.any {(k,v)->k.startsWith("plan.") && "QA45-check" in v.toString()})
                    check("QA45-demo" in sent[2].getJSONArray("messages").toString())
                    for(id in listOf(planTool,askUserTool,previewFileTool)){
                        check(prefs.all.any {(k,v)->k.startsWith("call.") && JSONObject(v.toString()).let {obj->
                            obj.optString("name")==id && obj.optString("state")=="ok"
                        }}){id}
                    }
                }
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(tls)}
    }
}
