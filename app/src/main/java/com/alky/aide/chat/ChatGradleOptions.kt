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
        catch(e:Exception){error=e.localizedMessage ?: uiString(R.string.chat_gradle_error)}
    }
    val projects=roots.orEmpty()
    val selected=root in projects
    val tasksValid=validRepoTask(build) && validRepoTask(test)
    WorkspaceDialog(close,uiString(R.string.chat_gradle_tasks),text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            when {
                error.isNotEmpty()->SettingsInfo(uiString(R.string.chat_gradle_read_error),error,"warning")
                roots==null->top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth())
                projects.isEmpty()->SettingsInfo(uiString(R.string.chat_gradle_missing),uiString(R.string.chat_gradle_require),"info")
                else->{
                    if(projects.size==1)SettingsInfo(uiString(R.string.chat_gradle_dir),root.ifEmpty {uiString(R.string.chat_gradle_root)},"files")
                    else {
                        val paths=projects.map {if(it.isEmpty())"." else "./$it"}
                        val options=if(selected)paths else paths+uiString(R.string.chat_gradle_pick)
                        SettingsChoice(uiString(R.string.chat_gradle_dir),options,if(selected)paths[projects.indexOf(root)] else options.last(),enabled=idle){path->
                            val index=paths.indexOf(path)
                            if(index>=0)root=projects[index]
                        }
                    }
                    AideInput(build,{build=it},label=uiString(R.string.chat_gradle_build),hint="assembleDebug",enabled=idle)
                    AideInput(test,{test=it},label=uiString(R.string.chat_gradle_test),hint="testDebugUnitTest",enabled=idle)
                    Text(when{
                        !idle->uiString(R.string.chat_gradle_busy)
                        !tasksValid->uiString(R.string.chat_gradle_format)
                        else->uiString(R.string.chat_gradle_hint)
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
        },enabled=idle && selected && tasksValid){Text(uiString(R.string.chat_save))}
    },dismissButton={WorkbenchButton(close){Text(uiString(R.string.chat_cancel))}})
}
