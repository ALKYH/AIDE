package com.alky.aide

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.alky.aide.engine.TaskKind
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assume.assumeTrue
import kotlin.coroutines.coroutineContext

/** Only on a disposable AVD. This suite creates projects and runs the on-device Gradle wrapper. */
class ToolParityDeviceTest {
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext
    private val opts=InstrumentationRegistry.getArguments()
    private val record=File(ctx.cacheDir,"qa45.log")
    private val fixture=ctx.getSharedPreferences("qa45",0)
    private val settings=ctx.getSharedPreferences("studio",0)
    private val thread=UUID.randomUUID().toString()
    private val failures=mutableListOf<String>()
    @Before fun guard(){
        assumeTrue(Build.HARDWARE=="ranchu" && opts.getString("qa45")=="isolated")
        settings.edit().putString("pythonTimeout","30").putString("execution.terminal","on")
            .putString("execution.packages","on").putString("toolGroups",toolGroups.keys.joinToString(","))
            .putString("agentDeniedTools","").commit()
    }
    private fun log(line:String)=record.appendText(line+"\n")
    private fun args(vararg entries:Pair<String,String>)=JSONObject(entries.toMap())
    private suspend fun probe(ws:Workspace,family:String,input:JSONObject,expected:String,
                              allowed:Set<String>,action:suspend (ResolvedCall)->Unit){
        val id=UUID.randomUUID().toString()
        val start=SystemClock.elapsedRealtime()
        log("start "+expected)
        try {
            val scope=ProjectedTools(allowed)
            val resolved=scope.resolve(family,input,id)
            check(resolved.legacyId==expected)
            val owner=scriptOwner(ws,thread)
            TaskLedger.begin(ctx,owner,TaskKind.Tool,expected,coroutineContext.job)
            ToolRegistry.dispatch(ctx,owner,resolved.legacyId,scope){action(resolved)}
            ToolRegistry.finish(owner.taskId,"ok")
            log("pass "+expected+" "+(SystemClock.elapsedRealtime()-start))
        }catch(e:Exception){
            failures.add(expected)
            if(expected=="sandbox_type")log("type_reason "+when{
                e.message?.contains("请先选择文本输入框")==true->"no_focus_or_commit"
                e.message?.contains("不可见")==true->"invisible"
                else->"unverified"
            })
            log("fail "+expected+" "+e.javaClass.simpleName+" "+e.stackTrace.filter {it.className.startsWith("com.alky.aide")}.take(4).joinToString(" "){it.fileName+":"+it.lineNumber})
        }
    }
    private fun finish(){check(failures.isEmpty()){failures.joinToString()}}
    private fun session(ws:Workspace):FlowTools {
        val turn=UUID.randomUUID().toString()
        TurnSnapshots(File(ws.projectDir,"chat-snapshots.git"),ws::file).begin(thread,turn)
        return FlowTools(ws,thread,turn).also {it.pythonReview={_,_,_->}}
    }
    private suspend fun FlowTools.runTool(family:String,action:String,id:String,vararg params:Pair<String,String>,verify:(String)->Boolean={it.isNotBlank()}){
        probe(ws,family,args(*params).put("action",action),id,supported){call->
            val result=execute(call.legacyId,call.args,call.callId){_,_->true}
            check(verify(result))
        }
    }

    @Test fun gradle()=runBlocking<Unit>{
        val id=fixture.getString("repo",null) ?: createKotlinProject(ctx,"QA45").also {fixture.edit().putString("repo",it).commit()}
        val ws=Workspace(ctx,id)
        ws.preferences.edit().putString("scheme.selection","android").commit()
        val file=ws.file("app/src/main/java/dev/local/preview/Preview.kt")
        val src=ctx.assets.open("starter/Preview.kt").bufferedReader().use {it.readText()}
        file.writeText(src.replace("gravity = Gravity.CENTER","gravity = Gravity.TOP")
            .replace("addView(record)","""addView(record,480,110)
            addView(android.widget.EditText(context).apply {hint="QA45"},480,115)
            addView(android.widget.ScrollView(context).apply {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    for(i in 1..40)addView(TextView(context).apply {text="QA45-"+i},480,70)
                })
            },480,340)"""))
        val tools=session(ws)
        if(opts.getString("onlySandbox")!="yes"){
        tools.runTool("git","status","git_status"){it.contains("Preview.kt")}
        tools.runTool("git","diff","git_diff","path" to file.relativeTo(ws.root).invariantSeparatorsPath){it.contains("QA45")}
        tools.runTool("shell","packages",termuxPackagesTool,"operation" to "check","packages" to "git"){it.contains("git",true)}
        tools.runTool("build","compile","gradle_build","engine" to "gradle"){ws.preferences.getString("repoState","")=="done"}
        tools.runTool("build","test","run_project_tests"){ws.preferences.getString("repoState","")=="done" && it.isNotBlank()}
        tools.runTool("build","test_results","read_test_results"){it==ws.preferences.getString("repoTestResult",null) && it.isNotBlank() && "run_project_tests" !in failures}
        }
        tools.runTool("sandbox","build","sandbox_build"){ws.sandboxInfo(ws.sandboxApk).packageName.endsWith(ws.sandboxSuffix())}
        if(ws.sandboxApk.isFile)ws.sandboxApk.copyTo(File(ctx.cacheDir,"qa45-sandbox.apk"),true)
        finish()
    }
    private fun fresh():Workspace{
        val id=UUID.randomUUID().toString()
        val root=File(privateProjectDir(ctx,id),"workspace")
        check(root.mkdirs())
        WorkspaceStorage.prefs(ctx).edit().putString("root.$id",root.path).commit()
        ctx.getSharedPreferences(projectPrefs(id),0).edit().putString("projectType","general").putString("scheme.selection","android").commit()
        return Workspace(ctx,id)
    }

    @Test fun files()=runBlocking<Unit>{
        val ws=fresh()
        val tools=session(ws)
        val path="path" to "qa45.txt"
        tools.runTool("filesystem","write","write_file",path,"content" to "first\nsecond"){ws.readSource(path.second)=="first\nsecond"}
        tools.runTool("filesystem","list","list_files"){"qa45.txt" in it}
        tools.runTool("filesystem","read","read_file",path){it=="first\nsecond"}
        tools.runTool("filesystem","read_lines","read_lines",path,"start" to "2","count" to "1"){it=="2  second"}
        tools.runTool("filesystem","search","search_source","query" to "second"){"qa45.txt" in it && "second" in it}
        tools.runTool("filesystem","replace","replace_at",path,"line" to "2","column" to "1","before" to "second","after" to "updated"){ws.readSource(path.second)=="first\nupdated"}
        tools.runTool("media","create","create_document","path" to "qa.docx","content" to "# Tool audit\nQA45DOC","layout" to ""){ws.file("qa.docx").length()>0}
        tools.runTool("media","inspect","inspect_asset","path" to "qa.docx"){"QA45DOC" in it}
        val image=android.graphics.Bitmap.createBitmap(64,64,android.graphics.Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.GREEN)
        ws.file("src.png").outputStream().use {image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        tools.runTool("media","transform","transform_media","path" to "src.png","output" to "out.jpg","maxEdge" to "32","quality" to "80","position" to ""){
            val result=android.graphics.BitmapFactory.decodeFile(ws.file("out.jpg").path)
            result.width==32 && result.height==32
        }
        tools.runTool("shell","execute","terminal_command","command" to "cat qa45.txt"){"updated" in it}
        tools.runTool("python","execute",pythonTool,"code" to "print(6 * 7)"){"42" in it}
        val name="name" to "qa_add"
        val desc="description" to "add one"
        val sample="sample" to "{\"n\":4}"
        tools.runTool("python","register",registerPythonTool,name,desc,"source" to "def run(args): return args['n'] + 1",sample){"qa_add" in it}
        tools.runTool("python","list",listPythonTools){"qa_add" in it}
        tools.runTool("python","call",callPythonTool,name,"input" to "{\"n\":41}"){"42" in it}
        tools.runTool("python","update",registerPythonTool,name,desc,"source" to "def run(args): return args['n'] + 2",sample){"6" in it}
        tools.runTool("python","delete",registerPythonTool,name,"description" to "","source" to "","sample" to "")
        tools.runTool("python","list",listPythonTools){"qa_add" !in it}
        val example=publishSchemeDescription.substringAfter("e.g. ").substringBefore(". Use a new")
        tools.runTool("build","publish_scheme",publishSchemeTool,"spec" to example){ws.preferences.getString("scheme.selection",null)=="demo" && "Demo" in it}
        tools.runTool("build","inspect","inspect_release"){"Demo" in it && "Termux" in it}
        finish()
    }

    @Test fun packages()=runBlocking<Unit>{
        withTimeoutOrNull(4000){while(!DeviceAccess.brokerReady())delay(100)}
        val ws=fresh()
        ws.write("Preview.java",nativeStarter)
        settings.edit().putString("deviceMode",DeviceMode.SHIZUKU.name).putString("quickInstall","开").commit()
        val tools=session(ws)
        tools.runTool("build","compile","build_apk","engine" to "lightweight"){ws.readyToInstall && ws.artifact.isFile}
        tools.runTool("artifact","list","list_artifacts"){ws.artifact.name in it}
        tools.runTool("artifact","inspect",inspectApkTool,"path" to ""){it.contains("DEX",true) || it.contains("APK")}
        tools.runTool("artifact","install","install_apk"){
            val pm=ctx.packageManager
            val pkg=checkNotNull(pm.getPackageArchiveInfo(ws.artifact.path,0)).packageName
            val installed=File(pm.getApplicationInfo(pkg,0).sourceDir)
            check(apkFileSha256(installed)==apkFileSha256(ws.artifact))
            true
        }
        val gate=ToolReviewGate(settings)
        probe(ws,"filesystem",args("action" to "list_root","path" to "/"),"list_root",setOf("list_root")){
            DeviceAccess.verifyRoot(ctx)
            gate.select(ExecutionAccess.Full,true)
            val listing=DeviceAccess.listRoot(ctx,it.args.getString("path"),gate)
            check("system" in listing && "data" in listing)
            gate.select(ExecutionAccess.Restricted)
            check(runCatching {DeviceAccess.listRoot(ctx,"/",gate)}.isFailure)
        }
        finish()
    }

    @Test fun knowledge()=runBlocking<Unit>{
        val ws=fresh()
        val store=KnowledgeStore {File(ws.projectDir,"notes").also {it.mkdirs()}}
        val initial=store.current()
        store.memory.update(initial.memoryRevision){it.copy(enabled=true)}
        val turn=KnowledgeTurn(store.current(),knowledgeTools,null,"保存并维护 QA45 的技能与偏好")
        suspend fun op(action:String,id:String,vararg fields:Pair<String,String>,verify:(KnowledgeState)->Boolean){
            probe(ws,"knowledge",args(*fields).put("action",action),id,knowledgeTools){call->
                val result=turn.execute(store,call.legacyId,call.args){_,_->true}
                check(result.isNotBlank() && verify(store.current()))
            }
        }
        val n="name" to "qa-check"
        val d="description" to "verify the sum"
        op("skill_create",manageSkillTool,n,d,"body" to "sum inputs"){it.skills.single().name=="qa-check"}
        op("skill_read",readSkillTool,n){it.skills.single().body=="sum inputs"}
        op("skill_update",manageSkillTool,n,d,"body" to "sum twice"){it.skills.single().body=="sum twice"}
        op("skill_read",readSkillTool,n){it.skills.single().body=="sum twice"}
        op("skill_delete",manageSkillTool,n,"body" to "","description" to ""){it.skills.isEmpty()}
        val key="key" to "theme"
        op("remember",memoryTool,key,"text" to "light"){it.memories.single().text=="light"}
        op("update_memory",memoryTool,key,"text" to "dark"){it.memories.single().text=="dark"}
        op("forget",memoryTool,key,"text" to ""){it.memories.isEmpty()}
        val goal=GoalRun(ChatGoal(objective="QA45")){}
        for(status in listOf("active","complete")){
            val input=args("action" to "checkpoint","progress" to "verified $status","next" to if(status=="active")"finish" else "","status" to status)
            probe(ws,"interaction",input,goalCheckpointTool,setOf(goalCheckpointTool)){
                goal.checkpoint(it.args)
                check(goal.active==(status=="active"))
            }
        }
        finish()
    }
    @Test fun sandbox()=runBlocking<Unit>{
        val ws=Workspace(ctx,checkNotNull(fixture.getString("repo",null)))
        withContext(Dispatchers.Main){
            val guest=SandboxSession(ws,this)
            suspend fun op(action:String,id:String,input:JSONObject=JSONObject(),run:suspend (JSONObject)->Unit){
                probe(ws,"sandbox",input.put("action",action),id,setOf(id)){run(it.args)}
            }
            suspend fun tree()=guest.request(2).also {result->
                for(row in result.lines().filter {it.contains("] ")}){
                    val box=row.substringAfter('[').substringBefore(']').split(',').map {it.toInt()}
                    check(box[0] in 0..box[2] && box[2]<480 && box[1] in 0..box[3] && box[3]<800)
                }
            }
            fun center(content:String,selector:String):JSONObject{
                val line=content.lines().first {it.contains(selector)}
                val xy=line.substringAfter('[').substringBefore(']').split(',').map {it.toInt()}
                return args("x" to ((xy[0]+xy[2])/2).toString(),"y" to ((xy[1]+xy[3])/2).toString())
            }
            fun points(params:JSONObject)=Bundle().apply {
                params.keys().forEach {key->putFloat(key,params.getInt(key).toFloat()/if(key.endsWith("x",true))479 else 799)}
            }
            try{
                op("open","sandbox_open"){
                    guest.show()
                    withTimeout(16000){while(!guest.ready)delay(100)}
                    guest.allowInspect=true
                    guest.allowInput=true
                    check(guest.open)
                }
                if(guest.ready){
                    var content=""
                    op("observe","sandbox_inspect",args("output" to "tree")){
                        content=tree()
                        check("输入框" in content && "记录灵感" in content)
                    }
                    fun decode(jpeg:String):android.graphics.Bitmap{
                        val data=android.util.Base64.decode(jpeg,0)
                        return checkNotNull(android.graphics.BitmapFactory.decodeByteArray(data,0,data.size))
                    }
                    op("observe","sandbox_frame",args("output" to "frame")){
                        val jpeg=guest.request(7)
                        File(ctx.cacheDir,"qa45.jpg").writeBytes(android.util.Base64.decode(jpeg,0))
                        val bmp=decode(jpeg)
                        check(bmp.width==480 && bmp.height==800)
                    }
                    if("记录灵感" in content){
                        op("tap","sandbox_tap",center(content,"记录灵感")){
                            guest.request(3,points(it))
                            delay(250)
                            check(tree().lines().any {row->row.endsWith("] 1")})
                        }
                    }
                    if("输入框" in content){
                        op("tap","sandbox_tap",center(tree(),"输入框")){guest.request(3,points(it));delay(300)}
                        op("type","sandbox_type",args("text" to "AIDE 测试")){
                            val before=decode(guest.request(7))
                            val reply=guest.request(4,Bundle().apply {putString("text",it.getString("text"))})
                            delay(300)
                            val jpeg=guest.request(7)
                            File(ctx.cacheDir,"qa45-typed.jpg").writeBytes(android.util.Base64.decode(jpeg,0))
                            check("已输入" in reply && !before.sameAs(decode(jpeg)))
                        }
                    }
                    op("swipe","sandbox_swipe",args("x" to "200","y" to "605","endX" to "200","endY" to "415")){
                        val before=tree()
                        guest.request(8,points(it))
                        delay(700)
                        check(tree()!=before)
                    }
                    op("back","sandbox_back"){check("已返回" in guest.request(9))}
                    op("close","sandbox_close"){
                        guest.close()
                        check(!guest.open && !guest.ready && !guest.allowInput && !guest.allowInspect)
                    }
                }
            }finally{guest.close()}
        }
        finish()
    }
}
