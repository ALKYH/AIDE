package com.alky.aide

import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskStage
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile
import java.util.UUID

/** Opt-in on a fresh disposable test variant only. The local QA build has a
 * one-character display-name error introduced by a source manifest overlay. */
class LiveArtifactTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val app=InstrumentationRegistry.getInstrumentation().targetContext
    private val args=InstrumentationRegistry.getArguments()
    private val prefs=app.getSharedPreferences("studio",0)
    private fun metric(text:String)=File(app.cacheDir,"artifact-metrics").appendText(text+"\n")

    @Test fun ownApplicationAudit() {
        assumeTrue(disposableAgentDevice() && args.getString("artifactProbe")=="yes" &&
            app.packageName.endsWith(".probe370"))
        val engine=ModelEngine.valueOf(args.getString("engine")!!)
        check(!prefs.contains("url") && !prefs.contains("chat"))
        val input=File(app.cacheDir,"artifact-input.apk")
        check(input.length() in (8L shl 20)..(28L shl 20) && CPython.installed(app))
        val label=app.packageManager.getPackageArchiveInfo(input.path,0) ?: error("fixture")
        check(label.packageName=="com.alky.aide.fixture370" && label.applicationInfo?.nonLocalizedLabel=="AIDF")
        val confFile=File(app.cacheDir,"live-model.json")
        val conf=try{JSONObject(confFile.readText())}finally{confFile.delete()}
        val url=conf.getString("url")
        val model=conf.getString("model")
        check(url.startsWith("https://"))
        ModelSession().update(app,url,conf.getString("key"),true)
        prefs.edit().putString("url",url).putString("model",model).putString("chatModel",model)
            .putString("modelEngine",engine.name).putString("pythonEngine","CPython")
            .putString("toolGroups","文件读取,文件修改,产物检查,$pythonGroup")
            .putString("agentDeniedTools",listOf("replace_at","search_source","read_lines",registerPythonTool,callPythonTool).joinToString(","))
            .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
        app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        if(engine==ModelEngine.Codex)runBlocking {prepareLiveCodex(app)}
        val ws=Workspace(app)
        val original=File(app.filesDir,"releases/sample.apk")
        original.parentFile!!.mkdirs()
        input.copyTo(original)
        val sourceDigest=apkFileSha256(original)
        val output=ws.file("fixed.apk")
        check(!output.exists())
        val resolver=app.contentResolver
        val uri=checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,"aide-audit-"+UUID.randomUUID().toString().take(8)+".apk")
            put(MediaStore.MediaColumns.MIME_TYPE,"application/vnd.android.package-archive")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }))
        try{
        checkNotNull(resolver.openOutputStream(uri)).use {to->original.inputStream().use {it.copyTo(to)}}
        val filename=DeviceChatFile.inspect(resolver,uri).name
        val intent=Intent(app,Studio::class.java).setAction(Intent.ACTION_SEND)
            .setType("application/vnd.android.package-archive").putExtra(Intent.EXTRA_STREAM,uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        metric("stage=setup")
        val clock=SystemClock.elapsedRealtime()
        val seen=mutableSetOf<String>()
        var approvals=0
        fun trace():Int{
            val cards=prefs.all.filterKeys {it.startsWith("call.")}.values.map {JSONObject(it.toString())}
            for(card in cards){
                val name=card.optString("name")
                val state=card.optString("state")
                val key=card.optString("start")+card.optString("turn")+name+state
                if(!seen.add(key))continue
                val category=when {
                    state!="failed" -> "none"
                    "MemoryError" in card.optString("detail")->"memory"
                    "Illegal seek" in card.optString("detail")->"seek"
                    "IndexError" in card.optString("detail")->"index"
                    "buffer" in card.optString("detail")->"buffer"
                    "Timeout" in card.optString("detail")->"timeout"
                    else->"other"
                }
                metric("ms="+(SystemClock.elapsedRealtime()-clock)+" tool="+name+" state="+state+" reason="+category)
            }
            return cards.size
        }
        ActivityScenario.launch<Studio>(intent).use {
            try {
                ui.waitUntil(22000) {ui.onAllNodes(hasText(filename,substring=true) or hasContentDescription(filename,substring=true))
                    .fetchSemanticsNodes().isNotEmpty()}
                metric("stage=attached")
                val goal="这是我自己的 AIDE 测试包，桌面显示名有误，应为 AIDE。请找出原因、修复并重新打包，在当前项目中另存为 fixed.apk，复核修复结果。原件只读，其他内容保持不变。仅在当前项目和隔离环境操作，不联网下载、不签名、不安装、不启动。不要输出大段二进制。"
                ui.onNode(hasContentDescription(uiString(R.string.chat_message))).performTextReplacement(goal)
                ui.onNode(hasContentDescription(uiString(R.string.chat_send)) and isEnabled()).performTouchInput {click()}
                val allows=ui.onAllNodesWithText(uiString(R.string.chat_allow_once))
                var nextTrace=0L
                ui.waitUntil(480000) {
                    val now=SystemClock.elapsedRealtime()
                    if(now>=nextTrace){trace();nextTrace=now+700}
                    if(allows.fetchSemanticsNodes().isNotEmpty()){
                        val running=prefs.all.filterKeys {it.startsWith("call.")}.values.map {JSONObject(it.toString())}
                            .filter {it.optString("state")=="running"}
                        check(++approvals<=24 && running.all {row->row.optString("name") in
                            setOf(pythonTool,"read_file","write_file",inspectApkTool)})
                        allows.onFirst().performClick()
                        SystemClock.sleep(360)
                        return@waitUntil false
                    }
                    val row=runBlocking {TaskLedger.history(app,"default")}.firstOrNull {row->row.kind==TaskKind.Conversation}
                    row?.stage?.terminal==true
                }
                val count=trace()
                val task=runBlocking {TaskLedger.history(app,"default")}.first {it.kind==TaskKind.Conversation}
                metric("stage="+task.stage.name+" calls="+count+" approvals="+approvals+" ms="+(SystemClock.elapsedRealtime()-clock))
                if(task.stage!=TaskStage.Completed){
                    val last=prefs.getString("chat","").orEmpty().substringAfterLast("助手 · ").takeLast(1200)
                    val category=listOf("HTTP 429","HTTP 400","HTTP 50","HTTP","超时","格式","工具参数","重复调用","上下文",
                        "失败","未完成","断开","暂停","取消","超出","授权","网络","连接","不支持","timeout","stream","empty")
                        .firstOrNull {last.contains(it,true)} ?: "unknown"
                    metric("stage=diagnostic category="+category)
                }
                check(sourceDigest==apkFileSha256(original))
                check(output.isFile)
                val info=app.packageManager.getPackageArchiveInfo(output.path,0)
                val display=info?.applicationInfo?.nonLocalizedLabel
                metric("label="+(display=="AIDE")+" package="+(info?.packageName==label.packageName))
                check(info?.packageName==label.packageName && display=="AIDE")
                fun contents(file:File)=ZipFile(file).use {zip->zip.entries().asSequence()
                    .filterNot {it.name=="AndroidManifest.xml" || it.isDirectory}
                    .associate {it.name to (it.size to it.crc)}}
                check(contents(original)==contents(output))
                var proof:ArtifactFact?=null
                val report=ws.inspectApk(JSONObject().put("path","fixed.apk")){proof=it}
                check(checkNotNull(proof).matches("AIDE") && "AIDE · phone-use" in report)
                check(task.stage==TaskStage.Completed && TaskLedger.current(task.context.taskId)==null)
                check(File(app.cacheDir,"turn-inputs").listFiles().orEmpty().isEmpty())
                metric("stage=verified")
            }finally{trace()}
        }
        }finally{resolver.delete(uri,null,null)}
    }
}
