package com.alky.aide

import android.content.pm.PackageManager
import java.io.File
import kotlin.concurrent.write
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One instance per scheduled turn. The caller owns the turn snapshot and grants.
 * No Activity, active editor or UI-only directory grant is inherited. */
internal class FlowTools(val ws:Workspace,val thread:String,val turn:String,hello:Boolean=false,
    private val skill:StudioSkill?=null) {
    private val sampleOnly=hello || skill?.command=="/hello"
    private val prefs=ws.preferences
    private val settings=ws.context.getSharedPreferences("studio",0)
    private val snapshots by lazy {TurnSnapshots(File(ws.projectDir,"chat-snapshots.git"),ws::file)}
    private val projectType=prefs.getString("projectType","")
    private val schemeId=prefs.getString("scheme.selection","android").orEmpty()
    private val global=ws.isDeviceProject
    private val root by lazy {ws.root.canonicalFile}
    private val permission=FlowPermission(ws,thread)
    private val builds by lazy {FlowToolsBuild(ws,thread,permission,schemeId)}
    // Keep fingerprints, not a second workspace in memory. A read may span many
    // model round trips before a write, including a truncated read or line slice.
    private val files by lazy { FileToolSession(ws,null,snapshots) }

    // Evaluated by the background worker on IO. Intersect this with live grants
    // and plan/execute mode before advertising tools to either engine.
    val supported:Set<String> by lazy {
        val repo=ws.isRepository
        val gradle=repo && schemeId=="android" &&
            (!prefs.getBoolean("importedWithoutGradle",false) || ws.gradleRoots().isNotEmpty())
        val context=AgentContext(schemeId,repo,gradle,projectType=="apk",ws.isHello,deviceProject=global)
        val tools=mutableSetOf("list_files","read_file","read_lines","search_source","git_status","git_diff",
            "write_file","replace_at","inspect_release","list_artifacts",inspectApkTool,"read_test_results")
        if(!global && projectType!="apk")tools+=builds.available()
        if(permission.hasRootSession)tools+="list_root"
        tools+=WorkspaceAssets.tools
        if(pythonAllowed(settings)){
            tools+=pythonTool
            tools+=pythonActions
        }
        if(!global && settings.getString("execution.terminal","off")=="on" && TermuxRuntime.installed(ws.context))
            tools+="terminal_command"
        if(!global && settings.getString("execution.packages","off")=="on" &&
            ws.context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED)
            tools+=termuxPackagesTool
        val available=context.detached(context.available(tools,skill))
        if(sampleOnly)available.intersect(helloTools) else available
    }

    private fun verifyScope(name:String,args:JSONObject) {
        check(prefs.getString("projectType","")==projectType && root==ws.root.canonicalFile &&
            WorkspaceStorage.prefs(ws.context).getString("root."+ws.projectId,null)==ws.root.path){
            "工作区位置或类型已改变，请重新运行"
        }
        fun exact(path:String) {
            require(ws.file(path).relativeTo(root).invariantSeparatorsPath==path){
                "请使用项目中的真实文件路径"
            }
        }
        when(name){
            "read_file","read_lines","git_diff","write_file","replace_at",in WorkspaceAssets.tools->exact(args.getString("path"))
            inspectApkTool->args.optString("path").takeIf {it.isNotEmpty()}?.let {exact(it)}
        }
        if(name=="transform_media")exact(args.getString("output"))
    }

    var pythonReview:(suspend (String,JSONObject,String)->Unit)?=null
    private fun pythonFiles(author:DeviceAuthor)=PythonWorkspace(ws,author=author,snapshots=snapshots,
        canRead="read_file" in permission.allowed(),canWrite="write_file" in permission.allowed(),
        guard={verifyScope(pythonTool,JSONObject())}){op,params,detail->
        checkNotNull(pythonReview){"后台文件操作需要审批"}(op,params,detail)
        op in permission.allowed() && permission.permitted(op,params)
    }

    suspend fun execute(name:String,args:JSONObject,review:suspend (JSONObject,String)->Boolean):String=execute(name,args,"",review)

    suspend fun execute(name:String,args:JSONObject,card:String,review:suspend (JSONObject,String)->Boolean):String=
        withContext(Dispatchers.IO) {
            val author=DeviceAuthor(thread,turn,card,name)
            check(name in supported){"此工具无法在当前后台工作区执行"}
            verifyScope(name,args)
            suspend fun authorize(preview:JSONObject,details:String="") {
                val original=preview.toString()
                check(review(preview,details)){"工具安全审查未通过，未执行"}
                ensureActive()
                check(preview.toString()==original){"工具参数已改变，请重新审查"}
                verifyScope(name,args)
            }
            when(name){
                "build_apk","gradle_build","run_project_tests","sandbox_build","install_apk",publishSchemeTool->
                    builds.execute(name,args){details->authorize(args,details)}
                in pythonActions->AgentPython(ws.context,ws.projectId).dispatch(name,args,pythonFiles(author)){preview->
                    authorize(preview)
                    true
                }
                "write_file","replace_at"->files.edit(name,args,author,sampleOnly){details->
                    authorize(args,details)
                    true
                }
                termuxPackagesTool->{
                    val request=TermuxPackages.parse(args)
                    authorize(args,request.summary)
                    check(settings.getString("execution.packages","off")=="on"){"外部 Termux 工具管理已关闭"}
                    ws.runTermuxPackages(request)
                }
                else->{
                    authorize(args)
                    when(name){
                        "list_root"->permission.listRoot(args.getString("path"))
                        "inspect_release"->releaseInfo()
                        in sharedInspectionTools,in WorkspaceAssets.tools->files.runApproved(name,args,author,false){
                            ToolReviewPolicy.decode(settings.getString(ToolReviewPolicy.key,"").orEmpty())
                        }
                        pythonTool->pythonFiles(author).run(AgentPython(ws.context,ws.projectId),args.getString("code"))
                        else->runInterruptible {ws.inspectTool(name,args)}
                    }
                }
            }
        }

    private fun releaseInfo():String {
        if(projectType=="apk")return ws.analysisReport().lineSequence().take(6).joinToString("\n")+"\n"+
            prefs.getString("rebuildMessage","")
        val current=prefs.getString("scheme.selection","android")
        if(current!="android"){
            val scheme=schemeCatalog(prefs.getString("scheme.catalog","[]").orEmpty()).find {it.id==current}
                ?: return "尚未选择工具链。普通对话和文件任务无需配置工具链。"
            return "当前工具链 "+scheme.name+" · "+scheme.engine.title+"\n"+
                prefs.getString("scheme.log."+scheme.id,null).orEmpty().takeLast(2800).ifBlank {"尚无运行记录"}
        }
        return builds.releaseInfo()
    }
}
