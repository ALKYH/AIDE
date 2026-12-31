package com.alky.aide

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Point AIDE_CODEX_APP_SERVER at a local codex executable, then run
 * :app:testDebugUnitTest --tests '*KnowledgeAppServerTest' --rerun --offline
 * The executable gets an isolated home and a local model provider.
 */
class KnowledgeAppServerTest {
    private val skill=UserSkill("weekly-notes","整理周报","单独列出延期任务。")
    private val revised=skill.copy(body="单独列出延期任务，标出下一步。")
    private val preference="每份周报都用中文"
    private val calls=listOf(
        readSkillTool to JSONObject().put("name",skill.name),
        memoryTool to JSONObject().put("action","remember").put("key","weekly-language").put("text",preference),
        manageSkillTool to JSONObject().put("action","update").put("name",skill.name)
            .put("description",revised.description).put("body",revised.body),
        listPythonTools to JSONObject(),
        callPythonTool to JSONObject().put("name","double_value").put("input","""{"n":21}""")
    )

    private fun response(index:Int):String {
        val id="resp_$index"
        val call=calls.getOrNull(index)
        val item=if(call!=null)JSONObject().put("id","fc_$index").put("type","function_call")
            .put("call_id","call_$index").put("name",call.first).put("arguments",call.second.toString())
        else JSONObject().put("id","msg_$index").put("type","message").put("role","assistant")
            .put("content",JSONArray().put(JSONObject().put("type","output_text").put("text","周报偏好已保存。")))
        fun event(type:String,key:String,data:JSONObject):String =
            "event: $type\ndata: "+JSONObject().put("type",type).put(key,data)+"\n\n"
        return event("response.created","response",JSONObject().put("id",id))+
            event("response.output_item.done","item",item)+
            event("response.completed","response",JSONObject().put("id",id).put("status","completed"))
    }

    private fun start(executable:String,home:File,base:String):Process {
        home.resolve("config.toml").writeText("""
            model_provider = "aide"
            check_for_update_on_startup = false
            [analytics]
            enabled = false
            [feedback]
            enabled = false
        """.trimIndent())
        // Exercise Android's real retry settings together with the provider
        // overrides supplied by the JNI launcher.
        installDirectCatalog(home, File("src/main/assets/codex-direct-models.json").readBytes())
        val launcher=ProcessBuilder(executable,"app-server",
            "-c","model_providers.aide.name=\"AIDE\"",
            "-c","model_providers.aide.base_url=\"$base\"",
            "-c","model_providers.aide.wire_api=\"responses\""
        ).directory(home).redirectError(home.resolve("stderr.log"))
        launcher.environment().apply {
            keys.removeIf {it.lowercase() !in setOf("systemroot","windir","path","pathext","comspec")}
            for (key in listOf("CODEX_HOME","HOME","USERPROFILE","APPDATA","LOCALAPPDATA"))
                put(key,home.absolutePath)
            val temp=home.resolve("tmp").apply {mkdir()}
            for (key in listOf("TMP","TEMP","TMPDIR"))put(key,temp.absolutePath)
            put("NO_PROXY","127.0.0.1,localhost")
            for(key in listOf("ALL_PROXY","HTTPS_PROXY","HTTP_PROXY"))put(key,"http://127.0.0.1:1")
        }
        return launcher.start()
    }

    @Test fun nativeAppServerDeliversDynamicSkillsAndMemory(){
        val executable=System.getenv("AIDE_CODEX_APP_SERVER").orEmpty()
        assumeTrue("Set AIDE_CODEX_APP_SERVER to a codex executable",executable.isNotBlank())
        val home=System.getenv("AIDE_CODEX_TEST_TMP")?.let {Files.createTempDirectory(File(it).toPath(),"host-codex-")}
            ?.toFile() ?: Files.createTempDirectory("aide-codex-").toFile()
        val workspace=home.resolve("workspace").apply {mkdir()}
        val data=home.resolve("storage").apply {mkdir()}
        val requests=CopyOnWriteArrayList<String>()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/v1/responses") {exchange->
            exchange.use {
                val index=requests.size
                requests.add(it.requestBody.bufferedReader().readText())
                val body=response(index).toByteArray()
                it.responseHeaders.set("Content-Type","text/event-stream")
                it.sendResponseHeaders(200,body.size.toLong())
                it.responseBody.write(body)
            }
        }
        server.start()
        try {
            val process=start(executable,home,"http://127.0.0.1:${server.address.port}/v1")
            val watchdog=thread(isDaemon=true){if(!process.waitFor(32,TimeUnit.SECONDS))process.destroyForcibly()}
            try {
                val rpc=CodexRpc(process.inputStream.bufferedReader(),process.outputStream.bufferedWriter(),workspace.absolutePath,"fixture")
                rpc.session=CodexSession(persistent=true)
                runBlocking {
                    val store=KnowledgeStore {data}
                    val initial=store.current()
                    store.skills.update(initial.skillRevision){it.copy(entries=listOf(skill))}
                    store.memory.update(initial.memoryRevision){it.copy(enabled=true)}
                    val state=store.current()
                    val policy=ToolReviewPolicy()
                    val request="请记住$preference，并更新周报技能，标出延期任务的下一步。"
                    val turn=KnowledgeTurn(state,state.allowedKnowledge(true,policy),null,request)
                    val history=JSONArray().put(msg("system","Use the supplied AIDE tools."))
                    turn.addContext(history)
                    history.put(msg("user",request))
                    val available=turn.tools+pythonActions+pythonTool
                    calls.forEachIndexed {i,(expected,_) ->
                        val answer=rpc.step(history,available){}
                        val call=answer.getJSONArray("tool_calls").getJSONObject(0)
                        val function=call.getJSONObject("function")
                        assertEquals("call_$i",call.getString("id"))
                        assertEquals(expected,function.getString("name"))
                        val args=JSONObject(function.getString("arguments"))
                        val receipt=if(expected==listPythonTools)"double_value"
                        else if(expected==callPythonTool){
                            assertEquals("double_value",args.getString("name"))
                            (2*JSONObject(args.getString("input")).getInt("n")).toString()
                        }else turn.execute(store,expected,args){_,automatic->
                            val decision=policy.evaluate(expected,args,automaticMemory=automatic)
                            assertEquals(expected==memoryTool,automatic)
                            // Simulate the user's one-time approval for this update only.
                            if(expected==manageSkillTool){
                                assertEquals(ReviewEffect.Ask,decision.effect)
                                args.getString("body")==revised.body
                            } else decision.effect==ReviewEffect.Allow
                        }
                        history.put(answer).put(msg("tool",receipt).put("tool_call_id",call.getString("id")).put("aideToolSucceeded",true))
                    }
                    assertEquals("周报偏好已保存。",rpc.step(history,available){}.getString("content"))
                    val restored=KnowledgeStore {data}.current()
                    assertEquals(preference,restored.memories.single().text)
                    assertEquals(revised,restored.skills.single())
                }
                assertEquals(calls.size+1,requests.size)
                val first=JSONObject(requests[0])
                val tools=first.getJSONArray("tools")
                val names=(0 until tools.length()).map {tools.getJSONObject(it).optString("name")}
                assertTrue(names.toString(),names.containsAll(knowledgeTools+pythonActions))
                assertTrue(skill.description in requests[0] && skill.body !in requests[0])
                listOf(skill.body,"已新增一条记忆","已更新技能","double_value","42").forEachIndexed {i,expected->
                    val input=JSONObject(requests[i+1]).getJSONArray("input")
                    val result=(0 until input.length()).map {input.getJSONObject(it)}.single {
                        it.optString("type")=="function_call_output" && it.optString("call_id")=="call_$i"
                    }
                    assertTrue(expected in result.get("output").toString())
                }
            } catch(e:Throwable) {
                throw AssertionError("Model requests: ${requests.size}. "+home.resolve("stderr.log").readText().takeLast(2000),e)
            } finally {
                process.outputStream.close()
                if(!process.waitFor(3,TimeUnit.SECONDS))process.destroyForcibly().waitFor()
                watchdog.join(1000)
            }
        } finally {
            server.stop(0)
            home.deleteRecursively()
        }
    }
}
