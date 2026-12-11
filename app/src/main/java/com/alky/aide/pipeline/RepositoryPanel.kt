package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable internal fun RepositoryPanel(ws:Workspace,picker:@Composable ()->Unit,run:(Boolean)->Unit,
    jump:(SourceIssue)->Unit,install:(File)->Unit,logMode:DeviceMode?) {
    val prefs=ws.preferences
    val scope=rememberCoroutineScope()
    var exportPath by rememberSaveable(ws.projectId){mutableStateOf("")}
    var exportFeedback by rememberSaveable(ws.projectId){mutableStateOf("")}
    var exporting by remember {mutableStateOf(false)}
    val saveApk=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")){uri->
        val source=File(exportPath)
        exportPath=""
        if(uri!=null)scope.launch {
            exporting=true
            try{
                val savedName=withContext(Dispatchers.IO){
                    require(source.isFile && source.canonicalFile.toPath().startsWith(ws.artifact.parentFile!!.canonicalFile.toPath())){"所选 APK 已不可用"}
                    val resolver=ws.context.contentResolver
                    source.inputStream().use {input->requireNotNull(resolver.openOutputStream(uri,"wt")).use {input.copyTo(it)}}
                    runCatching {
                        val name=android.provider.OpenableColumns.DISPLAY_NAME
                        resolver.query(uri,arrayOf(name),null,null,null)?.use {cursor->
                            if(cursor.moveToFirst())cursor.getString(cursor.getColumnIndexOrThrow(name)) else null
                        }
                    }.getOrNull()
                }
                exportFeedback=listOfNotNull("APK 已导出",savedName?.takeIf(String::isNotBlank)).joinToString(" · ")
            }catch(e:CancellationException){throw e}catch(e:Exception){exportFeedback=e.localizedMessage ?: "导出失败"}finally{exporting=false}
        }
    }
    val state by pref(prefs,"repoState","")
    val id by pref(prefs,"repoJob","")
    val summary by pref(prefs,"repoJobSummary","")
    var root by pref(prefs,"gradleRoot","")
    val build by pref(prefs,"repoBuildTask","assembleDebug")
    val test by pref(prefs,"repoTestTask","testDebugUnitTest")
    val discovered by produceState<List<String>?>(null,ws){
        value=withContext(Dispatchers.IO){ws.gradleRoots()}
    }
    val roots=discovered.orEmpty()
    val running=state=="running"
    val savedTemplate by pref(prefs,"repoTemplate","")
    val template=when{
        savedTemplate==BuildTemplate.Custom.name->BuildTemplate.Custom
        build.substringAfterLast(':')=="assembleDebug" && test.substringAfterLast(':')=="testDebugUnitTest"->BuildTemplate.Debug
        build.substringAfterLast(':')=="assembleRelease" && test.substringAfterLast(':')=="testReleaseUnitTest"->BuildTemplate.Release
        else->BuildTemplate.Custom
    }
    fun selectTemplate(next:BuildTemplate){
        if(running || next==template)return
        val edit=prefs.edit().putString("repoTemplate",next.name)
        if(template==BuildTemplate.Custom)edit.putString("customRepoBuild",build).putString("customRepoTest",test)
        if(next==BuildTemplate.Custom){
            edit.putString("repoBuildTask",prefs.getString("customRepoBuild",build))
                .putString("repoTestTask",prefs.getString("customRepoTest",test))
        }else{
            fun replaceTask(task:String,leaf:String)=task.dropLast(task.substringAfterLast(':').length)+leaf
            edit.putString("repoBuildTask",replaceTask(build,"assemble"+next.name))
                .putString("repoTestTask",replaceTask(test,"test"+next.name+"UnitTest"))
        }
        edit.apply()
    }
    fun editTask(key:String,value:String){
        prefs.edit().putString(key,value).putString("repoTemplate",BuildTemplate.Custom.name).apply()
    }
    LaunchedEffect(roots,running){
        if(!running && roots.size==1 && root!=roots.single())root=roots.single()
    }
    val job=remember(id){runCatching {java.util.UUID.fromString(id)}.getOrNull()}
    val issues by produceState(emptyList<SourceIssue>(),ws,job,state){
        value=emptyList()
        if(job!=null && !running)value=withContext(Dispatchers.IO){
            val log=ws.repoLog(job.toString())
            try{
                if(!log.isFile)emptyList() else log.useLines {lines->
                    lines.mapNotNull {sourceIssue(it,prefs.getString("repoJobRoot","").orEmpty()){name->
                        runCatching {ws.file(name).isFile}.getOrDefault(false)
                    }}.distinct().take(80).toList()
                }
            }catch(_:java.io.IOException){emptyList()}catch(_:SecurityException){emptyList()}
        }
    }
    val source=TerminalSource("Gradle · "+prefs.getString("repoJobTask","构建"),summary,id,running){
        if(job==null)null else if(running)ws.context.externalMediaDirs.firstOrNull()?.let {File(it,"repo-jobs/$job/log.txt")}
        else ws.repoLog(job.toString())
    }
    SettingsPageLayout("构建与发布",null,terminal=source){
        picker()
        if(discovered==null)return@SettingsPageLayout
        if(roots.isEmpty()){
            SettingsCard {SettingsInfo("未找到 Gradle 工程","可在工作区编辑文件和查看 Git 记录。")}
            return@SettingsPageLayout
        }
        SettingsCard {
            BuildTemplatePicker(listOf(BuildTemplate.Debug,BuildTemplate.Release,BuildTemplate.Custom),template,!running,::selectTemplate)
            if(roots.size>1){
                val paths=roots.map {it.ifEmpty {"."}}
                SettingsChoice("工程目录",paths,root.ifEmpty {"."},enabled=!running){root=roots[paths.indexOf(it)]}
            }
            SettingsForm {
                AideInput(build,{editTask("repoBuildTask",it)},Modifier.fillMaxWidth(),label="构建任务",enabled=!running)
                AideInput(test,{editTask("repoTestTask",it)},Modifier.fillMaxWidth(),label="单元测试任务",enabled=!running)
                if(!validRepoTask(build) || !validRepoTask(test))
                    Text("每项填写一个 Gradle 任务，可包含模块路径，如 :app:assembleDebug。",style=MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    WorkbenchButton({run(false)},enabled=!running && root in roots && validRepoTask(build),emphasis=WorkbenchEmphasis.Primary){Text("构建项目")}
                    WorkbenchButton({run(true)},enabled=!running && root in roots && validRepoTask(test),emphasis=WorkbenchEmphasis.Secondary){Text("运行项目测试")}
                }
            }
        }
        PanelExpansion(summary.isNotBlank() || running){
            val scheme=MaterialTheme.colorScheme
            val ink=if(state=="failed")scheme.error else scheme.primary
            val result=summary.substringBefore("\n\n").take(1500)
            SettingsCard("运行结果"){
                Column(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Glyph(when(state){"failed"->"info";"done"->"check";else->"term"},18,tint=ink)
                        Text(result.substringBefore('\n'),color=ink,style=MaterialTheme.typography.bodyMedium)
                    }
                    val details=result.substringAfter('\n',"")
                    if(details.isNotBlank())Text(details,style=MaterialTheme.typography.bodySmall)
                    if(running && job!=null)RepositoryProgress(ws,job)
                }
            }
        }
        issues.forEach {issue->WorkbenchButton({jump(issue)}){Text("${issue.path}:${issue.line}:${issue.column}\n${issue.message}")}}
        val artifactJob by pref(prefs,"repoArtifactJob","")
        val apks by key(ws,artifactJob){
            produceState<List<File>?>(null,id,state){
                value=withContext(Dispatchers.IO){ws.repoApks()}
            }
        }
        if(apks?.isEmpty()==true && state=="done" && prefs.getString("repoKind","")=="build"){
            Text("这次构建没有生成 APK，可在任务配置中选择应用模块的 assemble 任务。",style=MaterialTheme.typography.bodySmall)
        }
        if(!apks.isNullOrEmpty())Text(if(artifactJob==id)"本次构建产物" else "上次成功构建的产物",style=MaterialTheme.typography.titleSmall)
        apks.orEmpty().forEach {apk->key(apk){
            RepositoryArtifact(ws,apk,install,logMode,exporting){selected->
                exportFeedback="";exportPath=selected.path;saveApk.launch(selected.name)
            }
        }}
        if(exportFeedback.isNotEmpty())Text(exportFeedback,style=MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun RepositoryProgress(ws:Workspace,job:java.util.UUID){
    val owner=LocalActivity.current as ComponentActivity
    var stage by remember(job){mutableStateOf("")}
    var elapsed by remember(job){mutableLongStateOf(0L)}
    LaunchedEffect(ws,job){
        val start=ws.preferences.getLong("repoStarted",0)
        var seen=-1L
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
            while(true){
                if(start>0)elapsed=((System.currentTimeMillis()-start)/1000).coerceAtLeast(0)
                val update=withContext(Dispatchers.IO){
                    try{
                        val dir=ws.context.externalMediaDirs.firstOrNull() ?: return@withContext null
                        val file=File(dir,"repo-jobs/$job/log.txt")
                        val length=file.length()
                        if(length==seen || length==0L)return@withContext null
                        RandomAccessFile(file,"r").use {
                            val count=minOf(length,2048L).toInt()
                            it.seek(length-count)
                            val tail=ByteArray(count).also(it::readFully).toString(Charsets.UTF_8)
                            seen=length
                            tail.lineSequence().lastOrNull {line->line.startsWith("> Task ") || line.startsWith("> Configure project ")}
                                ?.removePrefix("> ")?.take(120)
                        }
                    }catch(_:java.io.IOException){null}catch(_:SecurityException){null}
                }
                if(update!=null)stage=update
                delay(4000)
            }
        }
    }
    val time=if(elapsed>0)"%d:%02d".format(java.util.Locale.ROOT,elapsed/60,elapsed%60) else ""
    Text(listOf(stage.ifBlank {"等待 Gradle 输出"},time).filter(String::isNotEmpty).joinToString(" · "),style=MaterialTheme.typography.labelMedium)
    LinearProgressIndicator(Modifier.fillMaxWidth())
}
