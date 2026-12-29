package com.alky.aide

import android.content.pm.PackageManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap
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
    private val readVersions=ConcurrentHashMap<String,String>()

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

    suspend fun execute(name:String,args:JSONObject,review:suspend (JSONObject,String)->Boolean):String=
        withContext(Dispatchers.IO) {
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
                in pythonActions->AgentPython(ws.context,ws.projectId).dispatch(name,args){preview->
                    authorize(preview)
                    true
                }
                "write_file","replace_at"->{
                    validateEdit(name,args)
                    val path=args.getString("path")
                    fun original()=if(ws.file(path).exists())ws.readSource(path) else null
                    val before=original()
                    readVersions[path]?.let {expected->
                        check(before!=null && expected==chatDigest(before)){"文件在读取后已变化，请重新读取"}
                    }
                    if(sampleOnly)check(before==null && reportPath.matches(path)){"示例只允许新建进度报告，请选择未使用的报告文件名"}
                    val change=if(name=="replace_at")sourceReplacement(requireNotNull(before){"文件不存在"},args) else null
                    val next=change?.text ?: args.getString("content")
                    val position=change?.let {"实际位置 · 第 ${it.line} 行第 ${it.column} 列\n"}.orEmpty()
                    authorize(args,position+reviewChange(path,before,next))
                    ws.checkoutLock.write {
                        ensureActive()
                        verifyScope(name,args)
                        check(original()==before){"文件在审查期间已变化，请重新读取"}
                        if(before==next)"内容相同，文件未变化" else {
                            snapshots.write(thread,turn,path,before,next){ws.write(path,next)}
                            readVersions[path]=chatDigest(next)
                            "已保存 $path"
                        }
                    }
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
                        "read_file","read_lines"->{
                            val path=args.getString("path")
                            val source=ws.readSource(path)
                            val result=if(name=="read_file")source.take(64000) else {
                                val start=args.getInt("start")
                                val count=args.getInt("count")
                                require(start>0 && count in 1..200){"起始行从 1 开始，每次最多读取 200 行"}
                                source.lineSequence().drop(start-1).take(count)
                                    .mapIndexed {i,line->"${start+i}  ${line.take(2000)}"}.joinToString("\n").take(32000)
                            }
                            readVersions[path]=chatDigest(source)
                            result
                        }
                        "search_source"->ws.searchSource(args.getString("query"),60,
                            ToolReviewPolicy.decode(settings.getString(ToolReviewPolicy.key,"").orEmpty())).joinToString("\n"){
                            "${it.path}:${it.line}:${it.column}  ${it.message}"
                        }.ifEmpty {"没有匹配的源码"}
                        "read_test_results"->prefs.getString("repoTestResult","该项目尚无测试结果").orEmpty()
                        "inspect_release"->releaseInfo()
                        inspectApkTool->ws.inspectApk(args)
                        in WorkspaceAssets.tools->runInterruptible {WorkspaceAssets.execute(ws,name,args)}
                        "terminal_command"->{
                            check(settings.getString("execution.terminal","off")=="on" && TermuxRuntime.installed(ws.context)){
                                "请在设置中部署并启用内置 Bash"
                            }
                            TermuxRuntime.execute(ws,args.getString("command")).takeLast(16000)
                        }
                        pythonTool->AgentPython(ws.context,ws.projectId).run(args.getString("code"))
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
