package com.alky.aide

import android.app.PendingIntent
import android.content.*
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.edit
import java.util.UUID

class GradleResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment ?: return
        if(intent.data?.host=="environment-storage"){
            finishEnvironmentStorage(context,id,intent.getBundleExtra("result"))
            return
        }
        if(intent.data?.host=="setup-guide"){
            finishGuideCommand(context,id,intent.getBundleExtra("result"))
            return
        }
        val project = intent.data?.pathSegments?.takeIf { it.size==2 }?.first() ?: "default"
        val prefs = context.getSharedPreferences(projectPrefs(project),Context.MODE_PRIVATE)
        if(intent.data?.host=="toolchain"){
            val pending=goAsync()
            val result=intent.getBundleExtra("result")
            Thread {try {Workspace(context,project).finishScheme(id,result)} finally {pending.finish()}}.start()
            return
        }
        if(intent.data?.host=="terminal"){
            finishTerminalCommand(prefs,id,intent.getBundleExtra("result"))
            return
        }
        if(intent.data?.host=="apk-rebuild"){
            val pending=goAsync()
            val result=intent.getBundleExtra("result")
            Thread {
                try { Workspace(context,project).finishApkRebuild(id,result) } finally { pending.finish() }
            }.start()
            return
        }
        if(intent.data?.host=="apk-analysis" || (id==prefs.getString("analysisJob",null) && prefs.getString("analysisState","")=="running")){
            val pending=goAsync();val result=intent.getBundleExtra("result")
            Thread {
                try {Workspace(context,project).finishAnalysis(id,result)} finally {pending.finish()}
            }.start()
            return
        }
        if(id==prefs.getString("repoJob",null) && prefs.getString("repoState","")=="running"){
            val pending=goAsync()
            val result=intent.getBundleExtra("result")
            Thread {
                try { Workspace(context,project).finishRepoJob(id,result) }
                finally {pending.finish()}
            }.start()
            return
        }
        val chat = id == prefs.getString("chatBuildId",null) && prefs.getString("chatBuildState",null)=="building"
        if (!chat && id != prefs.getString("jobId","") && !prefs.contains("gradleCard.$id")) return
        val result = intent.getBundleExtra("result")
        val ok = result?.getInt("exitCode",-1)==0 && result.getString("errmsg").isNullOrBlank()
        val stdout = result?.getString("stdout").orEmpty()
        val log = listOfNotNull(stdout,result?.getString("stderr"),result?.getString("errmsg")).joinToString("\n").trim()
        if (id == prefs.getString("jobId","")) prefs.edit {
            putString("jobLog", (prefs.getString("jobLabel","构建") + if (ok) "成功" else "失败")+"\n"+log.takeLast(6000))
        }
        if (!chat) {
            TaskAlerts.built(context,ok,"Gradle 构建")
            ChatTimeline(prefs).finishJob(id,ok,(if(ok)"Gradle 构建完成" else "Gradle 构建失败")+"\n"+log.takeLast(5000))
            return
        }
        val pending = goAsync()
        val removeProgress=prefs.getString("chatBuildCard",null)==null
        Thread {
            try {
                check(ok) { log.takeLast(1200).ifBlank { "Termux 未返回成功回执" } }
                val hash = Regex("""POCKET_RELEASE $id ([a-f0-9]{64})""")
                    .matchEntire(stdout.trimEnd().substringAfterLast('\n'))?.groupValues?.get(1) ?: error("回执中缺少本次 APK 的摘要")
                val ws = Workspace(context,project)
                val raw = ws.unsignedChatRelease(id)
                val debug=prefs.getBoolean("jobDebug",false)
                val label = try {
                    ws.importGradleApk(Uri.fromFile(raw),requireNotNull(prefs.getString("chatBuildPackage",null)),hash,ws.chatRelease(id),debug)
                } finally { raw.delete() }
                prefs.edit(commit=true) {
                    putString(if(debug)"lastDebugJob" else "lastSignedJob",id)
                    putString(if(debug)"lastDebugLabel" else "lastSignedLabel",label)
                    putString("chatBuildMessage",(if(debug)"Debug APK 已校验。" else "Release APK 已签名并通过校验。")+"\n"+label)
                    putString("chatBuildState","ready")
                }
            } catch(e:Exception) {
                prefs.edit(commit=true) { putString("chatBuildMessage","构建或签名失败："+e.localizedMessage); putString("chatBuildState","failed") }
            } finally {
                TaskAlerts.built(context,prefs.getString("chatBuildState","")=="ready","APK 构建",prefs.getBoolean("chatBuildInstall",true))
                val timeline=ChatTimeline(prefs)
                val progress=context.externalMediaDirs.firstOrNull()?.let {java.io.File(it,"build-results/$id.log")}
                val tail=progress?.let {runCatching {readLogTail(it,8000)}.getOrDefault("")}.orEmpty()
                timeline.finishJob(id,prefs.getString("chatBuildState","")=="ready",prefs.getString("chatBuildMessage","").orEmpty(),tail)
                if(removeProgress)runCatching {
                    context.externalMediaDirs.firstOrNull()?.let {java.io.File(it,"build-results/"+UUID.fromString(id)+".log").delete()}
                }
                pending.finish()
            }
        }.start()
    }
}

fun Workspace.launchPhoneGradle(profile: GradleProfile, release: Boolean, chatRun: Boolean = false, installWhenReady:Boolean=true,toolCard:String?=null) {
    val state=preferences.getString("chatBuildState","")
    check(!chatRun || state!="building") {"本项目已有构建正在运行"}
    check(!chatRun || state!="ready" || !preferences.getBoolean("chatBuildInstall",true)) {"请返回对话完成上一次构建的安装"}
    val id = UUID.randomUUID().toString()
    val name = "AIDE-$id.zip"
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME,name)
        put(MediaStore.Downloads.MIME_TYPE,"application/zip")
        put(MediaStore.Downloads.RELATIVE_PATH,"Download/AIDE")
        put(MediaStore.Downloads.IS_PENDING,1)
    }
    val resolver = context.contentResolver
    val transfer=if(chatRun)java.io.File(unsignedChatRelease(id).parentFile,"$id.zip") else null
    val uri=if(transfer==null)requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)) else null
    try {
        val archiveDigest = java.security.MessageDigest.getInstance("SHA-256")
        val stream=if(transfer!=null){
            check(transfer.parentFile!!.isDirectory || transfer.parentFile!!.mkdirs())
            transfer.outputStream()
        } else requireNotNull(resolver.openOutputStream(requireNotNull(uri)))
        stream.use { exportGradle(profile,java.security.DigestOutputStream(it,archiveDigest)) }
        val archiveHash = archiveDigest.digest().joinToString("") { "%02x".format(it) }
        if(uri!=null)resolver.update(uri,ContentValues().apply {put(MediaStore.Downloads.IS_PENDING,0)},null,null)
        val variant=if(release) "release" else "debug"
        val fileName=if(release) "app-release-unsigned.apk" else "app-debug.apk"
        val progress=if(chatRun || toolCard!=null){
            val file=java.io.File(unsignedChatRelease(id).parentFile,"$id.log")
            file.parentFile!!.mkdirs()
            if(toolCard!=null)ChatTimeline(preferences).attachLog(toolCard,file)
            " '${file.path.replace("'","'\"'\"'")}'"
        } else ""
        val handoff = if (chatRun) {
            require(release || !installWhenReady)
            val raw = unsignedChatRelease(id)
            check(raw.parentFile!!.isDirectory || raw.parentFile!!.mkdirs()) { "无法创建 APK 接收目录" }
            """
                apk=app/build/outputs/apk/$variant/$fileName
                cp "${'$'}apk" "${raw.absolutePath}"
                hash=$(sha256sum "${'$'}apk")
                echo "POCKET_RELEASE $id ${'$'}{hash%% *}"
            """.trimIndent()
        } else ""
        val script = """
            set -eu
            archive="${transfer?.absolutePath ?: "/sdcard/Download/AIDE/$name"}"
            if [ ! -r "${'$'}archive" ]; then echo '在 Termux 中运行 termux-setup-storage 后重试' >&2; exit 2; fi
            mkdir -p "${'$'}HOME/AIDE/jobs"
            dir=$(mktemp -d "${'$'}HOME/AIDE/jobs/$id.XXXXXXXX")
            trap 'rm -rf -- "${'$'}dir"; ${if(chatRun)"rm -f -- \"${'$'}archive\"" else ":"}' EXIT
            cd "${'$'}dir"
            cp "${'$'}archive" project.zip
            echo "$archiveHash  project.zip" | sha256sum -c -
            ${if(chatRun)"rm -f -- \"${'$'}archive\"" else ""}
            unzip -q project.zip
            rm project.zip
            set -o pipefail
            echo "设备构建：$(uname -m) · uid=$(id -u) · $variant"
            bash build-phone.sh $variant 2>&1 | tee "${if(chatRun)"/dev/null" else "/sdcard/Download/AIDE/$id-build.log"}"$progress ${if (chatRun) "| tail -c 4000" else ""}
            ${if(chatRun)"" else "cp app/build/outputs/apk/$variant/$fileName /sdcard/Download/AIDE/$id-$variant.apk && echo Download/AIDE/$id-$variant.apk"}
            $handoff
        """.trimIndent()
        dispatchTermux(id,script,false,"构建",if(chatRun) profile.applicationId else null,installWhenReady,debug=!release,toolCard=toolCard)
    } catch(e:Exception) {transfer?.delete();if(uri!=null)resolver.delete(uri,null,null);throw e}
}




internal fun Workspace.setupToolchainScript(sdk:String,id:String):String {
    require(sdk in listOf("36","37.2"))
    val installer=context.assets.open("build-phone.sh").use {
        android.util.Base64.encodeToString(it.readBytes(),android.util.Base64.NO_WRAP)
    }
    val script="""
        set -eu
        mkdir -p "${'$'}HOME/.local/share/pocket-setup"
        dir=$(mktemp -d "${'$'}HOME/.local/share/pocket-setup/$id.XXXXXXXX")
        trap 'rm -rf -- "${'$'}dir"' EXIT
        cd "${'$'}dir"
        printf '%s' '$installer' | base64 -d > build-phone.sh
        printf '%s\n' '$sdk' > .pocket-sdk
        bash build-phone.sh setup
        if [ ! -w /sdcard/Download ] || [ ! -d "${'$'}HOME/storage/shared" ]; then termux-setup-storage; fi
        echo '工具链已安装。授权共享存储后可返回 AIDE。'
    """.trimIndent()
    return script
}

fun Workspace.setupToolchain(sdk:String) {
    val id=UUID.randomUUID().toString()
    dispatchTermux(id,setupToolchainScript(sdk,id),true,"工具链安装")
}

internal fun Workspace.dispatchTermux(id:String, script:String, interactive:Boolean, label:String, chatPackage:String? = null, installWhenReady:Boolean=true,debug:Boolean=false,callbackHost:String="gradle",toolCard:String?=null) {
        val callback = Intent(context,GradleResult::class.java).setData(Uri.parse("aide://$callbackHost/$projectId/$id"))
        val flags = PendingIntent.FLAG_ONE_SHOT or (if(Build.VERSION.SDK_INT>=31) PendingIntent.FLAG_MUTABLE else 0)
        val pending = PendingIntent.getBroadcast(context,0,callback,flags)
        val guarded=if(callbackHost !in setOf("gradle","setup-guide"))script else """
            exec 9>>"${'$'}HOME/.aide-environment.lock" || exit 2
            flock -s 9 || exit 2
            if [ -z "${'$'}{GRADLE_USER_HOME:-}" ] && { [ -d "${'$'}HOME/.local/share/aide-gradle" ] || [ ! -e "${'$'}HOME/.gradle" ]; }; then
                export GRADLE_USER_HOME="${'$'}HOME/.local/share/aide-gradle"
            fi
        """.trimIndent()+"\n(\n"+script+"\n) 9>&-\nstatus=$?\nexit \"${'$'}status\""
        val track=callbackHost !in setOf("setup-guide","environment-storage","terminal","toolchain")
        val run = Intent("com.termux.RUN_COMMAND").setClassName("com.termux","com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH","/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c",guarded))
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND",!interactive)
            .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION","0")
            .putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL",label)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT",pending)
        val prefs = preferences
        if(track)prefs.edit(commit=true) {
            putString("jobId",id);putString("jobLabel",label);putString("jobLog","已提交，等待 Termux 回传结果。")
            if(chatPackage!=null) {
                putString("chatBuildCard",toolCard)
                putBoolean("jobDebug",debug);putBoolean("chatBuildInstall",installWhenReady);putString("chatBuildId",id);putString("chatBuildPackage",chatPackage);putString("chatBuildState","building")
            }
        }
        try {
            if(toolCard!=null)ChatTimeline(prefs).trackJob(id,toolCard)
            checkNotNull(context.startService(run)) { "请安装并启动 Termux" }
        } catch (e:Exception) {
            pending.cancel()
            ChatTimeline(prefs).finishJob(id,false,e.localizedMessage ?: "启动失败")
            if(track)prefs.edit {putString("jobLog","启动失败："+e.localizedMessage)}
            if(chatPackage!=null) prefs.edit { putString("chatBuildState","idle") }
            throw e
        }
}
