package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Project-specific options only. Saving never submits or authorizes a task. */
@Composable internal fun ChatGradleOptions(ws:Workspace,close:()->Unit){
    val prefs=ws.preferences
    val state by pref(prefs,"repoState","")
    val idle=state!="running"
    var build by rememberSaveable(ws.projectId){mutableStateOf(prefs.getString("repoBuildTask","assembleDebug").orEmpty())}
    var test by rememberSaveable(ws.projectId){mutableStateOf(prefs.getString("repoTestTask","testDebugUnitTest").orEmpty())}
    var root by rememberSaveable(ws.projectId){mutableStateOf(prefs.getString("gradleRoot","").orEmpty())}
    var roots by remember(ws){mutableStateOf<List<String>?>(null)}
    var error by remember(ws){mutableStateOf("")}
    LaunchedEffect(ws){
        try {
            val found=withContext(Dispatchers.IO){if(ws.isRepository)ws.gradleRoots() else emptyList()}
            if(root !in found && found.size==1)root=found.single()
            roots=found
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage ?: "无法读取工程目录"}
    }
    val projects=roots.orEmpty()
    val selected=root in projects
    val tasksValid=validRepoTask(build) && validRepoTask(test)
    WorkspaceDialog(close,"Gradle 任务",text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            when {
                error.isNotEmpty()->SettingsInfo("无法读取工程",error,"warning")
                roots==null->top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth())
                projects.isEmpty()->SettingsInfo("未找到 Gradle 工程","仓库需要包含 settings.gradle 或 settings.gradle.kts。","info")
                else->{
                    if(projects.size==1)SettingsInfo("工程目录",root.ifEmpty {"仓库根目录"},"files")
                    else {
                        val paths=projects.map {if(it.isEmpty())"." else "./$it"}
                        val options=if(selected)paths else paths+"请选择目录"
                        SettingsChoice("工程目录",options,if(selected)paths[projects.indexOf(root)] else options.last(),enabled=idle){path->
                            val index=paths.indexOf(path)
                            if(index>=0)root=projects[index]
                        }
                    }
                    AideInput(build,{build=it},label="构建任务",hint="assembleDebug",enabled=idle)
                    AideInput(test,{test=it},label="单元测试任务",hint="testDebugUnitTest",enabled=idle)
                    Text(when{
                        !idle->"当前任务运行中，结束后可修改。"
                        !tasksValid->"每项填写一个任务名，可带模块路径，如 :app:assembleRelease。"
                        else->"保存后发送 /build 构建，或发送 /test 测试。"
                    },style=workspaceMeta())
                }
            }
        }
    },confirmButton={
        WorkbenchButton({
            if(selected && tasksValid && prefs.getString("repoState","")!="running"){
                prefs.edit {
                    putString("gradleRoot",root)
                    putString("repoBuildTask",build.trim())
                    putString("repoTestTask",test.trim())
                }
                close()
            }
        },enabled=idle && selected && tasksValid){Text("保存")}
    },dismissButton={WorkbenchButton(close){Text("取消")}})
}
