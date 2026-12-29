package com.alky.aide

import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Non-interactive variants of the existing build tools. They never request
 * permission, start an installer UI or turn a build into an install. */
internal class FlowToolsBuild(private val ws:Workspace,thread:String,private val permission:FlowPermission,
    private val schemeId:String) {
    private val prefs=ws.preferences
    private val settings=ws.context.getSharedPreferences("studio",0)
    private val guideKey="scheme.assist.$thread"
    private var publicationClosed=false
    private fun text(key:String,default:String="")=prefs.getString(key,default).orEmpty()
    private fun canUseTermux()=ws.context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED
    private fun canPublish()=!publicationClosed && text(guideKey).isEmpty() &&
        text("agentMode",AgentMode.EXECUTE.name)==AgentMode.EXECUTE.name

    private fun quickInstall():DeviceMode? {
        if(settings.getString("quickInstall","开")!="开")return null
        return when(DeviceMode.from(settings.getString("deviceMode",null))){
            DeviceMode.STANDARD->null
            DeviceMode.SHIZUKU->DeviceMode.SHIZUKU.takeIf {runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)}
            DeviceMode.ROOT->DeviceMode.ROOT.takeIf {permission.hasRootSession}
        }
    }

    fun available()=buildSet {
        add("build_apk")
        if(canUseTermux())addAll(setOf("gradle_build","run_project_tests","sandbox_build"))
        if(canPublish())add(publishSchemeTool)
        if(quickInstall()!=null)add("install_apk")
    }

    private fun idle() {
        check(text("scheme.selection","android")==schemeId){"当前工具链已变化，请重新运行"}
        check(text("scheme.job").isEmpty() && text("repoState")!="running" && text("chatBuildState")!="building"){
            "当前项目有构建正在运行"
        }
    }

    suspend fun execute(name:String,args:JSONObject,authorize:suspend (String)->Unit):String {
        idle()
        suspend fun approve(details:String){
            authorize(details)
            idle()
        }
        return when(name){
            publishSchemeTool->{
                check(canPublish()){"请在普通执行模式单独发布一次方案"}
                val proposal=preparePublication(text("scheme.catalog","[]"),schemeProposal(args,null))
                // Invalid proposals can be corrected. Once reviewed a model
                // cannot repeat a refused publication or replace a second one.
                try { approve(proposal.preview()) } finally { publicationClosed=true }
                withContext(Dispatchers.Main.immediate){
                    ensureActive()
                    idle()
                    check(text("agentMode",AgentMode.EXECUTE.name)==AgentMode.EXECUTE.name){"执行模式已变化"}
                    proposal.save(prefs,guideKey,"")
                }
                "已发布并选用「"+proposal.scheme.name+"」 · "+proposal.scheme.engine.title+
                    " · "+proposal.scheme.steps.size+" 个步骤。尚未执行。"
            }
            "build_apk"->{
                approve("打包当前项目并用设备密钥签名，不安装。")
                ws.buildWithReceipt()
            }
            "install_apk"->{
                val mode=checkNotNull(quickInstall()){"请在前台确认安装"}
                check(ws.readyToInstall){"项目没有可用的最新构建"}
                val digest=apkFileSha256(ws.artifact)
                check(previewFileDigest(ws.previewReceipt())==digest){"请先重新构建并验证签名"}
                approve("使用 "+mode.title+" 安装已验证的预览 APK，安装后不启动。")
                check(ws.readyToInstall && apkFileSha256(ws.artifact)==digest && quickInstall()==mode){
                    "安装包或安装授权已变化，请重新确认"
                }
                "已安装 "+DeviceAccess.install(ws,ws.artifact,mode)
            }
            "gradle_build","run_project_tests","sandbox_build"->{
                check(canUseTermux()){"请先在前台授权 Termux"}
                if(ws.isRepository){
                    val test=name=="run_project_tests"
                    val debug=name=="sandbox_build"
                    fun task()=if(test)text("repoTestTask","testDebugUnitTest") else text("repoBuildTask","assembleDebug")
                    val selected=text("gradleRoot")
                    val requested=task()
                    require(validRepoTask(requested)){"Gradle 任务名无效"}
                    approve((if(debug)"构建独立调试沙箱。 " else "")+"在 Termux 中运行仓库 Gradle Wrapper。\n目录 "+selected.ifBlank {"."}+" · "+requested)
                    check(canUseTermux() && selected==text("gradleRoot") && requested==task()){"授权或构建配置已变化"}
                    // The workflow owns this turn. Do not append a second receipt
                    // to whichever ordinary conversation next becomes visible.
                    val id=ws.startRepoJob(test,chat=false,sandbox=debug)
                    awaitResult(id,true,test)
                }else{
                    check(name=="gradle_build"){"请先打开可测试的 Gradle 仓库"}
                    val selectedProfile=profile()
                    val release=prefs.getBoolean("release",false)
                    approve("提交 Termux 构建，完成后不安装。\nSDK ${selectedProfile.sdk} · Gradle ${selectedProfile.gradle} · ${selectedProfile.applicationId}")
                    check(canUseTermux() && !ws.isRepository && selectedProfile==profile() && release==prefs.getBoolean("release",false)){
                        "授权或构建配置已变化"
                    }
                    ws.launchPhoneGradle(selectedProfile,release,chatRun=true,installWhenReady=false)
                    awaitResult(text("chatBuildId"),false,false)
                }
            }
            else->error("未知构建工具")
        }
    }

    private fun profile():GradleProfile {
        val sdk=text("compileSdk","37.2")
        val app=if(ws.projectId=="default")"com.alky.aide.preview" else "dev.local.p"+ws.projectId.replace("-","")
        return GradleProfile(sdk,text("gradle","9.7.1"),text("applicationId",app),text("minApi","29").toIntOrNull() ?: 0,
            text("targetApi",sdk.substringBefore('.')).toIntOrNull() ?: 0,text("versionCode","1").toIntOrNull() ?: 0,
            text("versionName","1.0"),text("appLabel","作品预览"))
    }

    fun releaseInfo():String {
        if(ws.isRepository)return text("repoJobSummary","仓库尚无构建记录")
        val config=runCatching {profile()}.fold({p->
            "Gradle 工程配置（不适用于轻量构建） ${p.applicationId} · ${p.versionName} (${p.versionCode})\n"+
                "Gradle ${p.gradle} · 编译 API ${p.sdk} · 目标 ${p.targetApi} · 最低 ${p.minApi}"
        },{"Gradle 配置无效："+it.message})
        return listOfNotNull(config,
            "轻量预览包请使用 inspect_apk(path=\"\") 核查实际清单与签名。",
            "最近构建："+text("jobLog").lineSequence().firstOrNull().orEmpty().ifBlank {"尚无记录"},
            prefs.getString("lastSignedLabel",null)?.let {"签名产物："+it},
            prefs.getString("lastDebugLabel",null)?.let {"调试产物："+it}).joinToString("\n")
    }

    private suspend fun awaitResult(id:String,repo:Boolean,test:Boolean):String {
        val key=if(repo)"repoJob" else "chatBuildId"
        val state=if(repo)"repoState" else "chatBuildState"
        val message=if(test)"repoTestResult" else if(repo)"repoJobSummary" else "chatBuildMessage"
        val complete=withTimeoutOrNull(15*60_000L){
            while(text(key)==id && text(state)==(if(repo)"running" else "building"))delay(750)
            true
        }
        check(complete==true){"等待 Gradle 回执超时，外部任务可能仍在运行，请先检查构建状态"}
        val status=text(state)
        val result=text(message)
        check(id.isNotEmpty() && text(key)==id){"当前任务已变化，无法确认本次构建结果"}
        check(status==(if(repo)"done" else "ready")){result.ifBlank {"Gradle 构建没有返回成功回执"}}
        return result.ifBlank {"Gradle 任务已完成"}
    }
}
