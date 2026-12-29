package com.alky.aide

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeCommand
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.File
import java.nio.file.Files
import java.util.Comparator
import java.util.UUID

internal fun createKotlinProject(context:Context,label:String):String {
    val id=UUID.randomUUID().toString()
    val checkout=WorkspaceStorage.allocate(context,id)
    val dir=checkout.parentFile!!
    check(checkout.mkdirs())
    try {
        val profile=GradleProfile("37.2","9.7.1","dev.local.p"+id.replace("-",""),appLabel=label)
        writeGradleTemplate(context,profile,true){path,bytes->
            val target=File(checkout,path)
            target.parentFile!!.mkdirs()
            target.writeBytes(bytes)
        }
        for((asset,path) in listOf("Preview.kt" to "app/src/main/java/$kotlinEntry",
            "CounterTest.kt" to "app/src/test/java/dev/local/preview/CounterTest.kt")){
            val dest=File(checkout,path)
            dest.parentFile!!.mkdirs()
            context.assets.open("starter/$asset").use {src->dest.outputStream().use {src.copyTo(it)}}
        }
        File(checkout,"app/build.gradle.kts").appendText("\n\ndependencies { testImplementation(\"junit:junit:4.13.2\") }\n")
        File(checkout,".gitignore").writeText(".gradle/\n.kotlin/\nbuild/\nlocal.properties\n")
        File(checkout,"gradlew").setExecutable(true)
        if(System.getProperty("user.home").isNullOrBlank())System.setProperty("user.home",context.filesDir.path)
        Git.init().setInitialBranch("main").setDirectory(checkout).call().use {git->
            git.add().addFilepattern(".").call()
            git.commit().setMessage("创建 Kotlin 工程").setAuthor("AIDE","studio@localhost").setCommitter("AIDE","studio@localhost").call()
        }
        context.getSharedPreferences(projectPrefs(id),Context.MODE_PRIVATE).edit()
            .putString("lastFile","app/src/main/java/$kotlinEntry").apply()
        context.getSharedPreferences("projects",Context.MODE_PRIVATE).edit().putString("label.$id",label).apply()
        return id
    }catch(e:Exception){dir.deleteRecursively();throw e}
}

internal fun cloneGradleProject(context:Context,slug:String,branch:String,token:String,progress:(String)->Unit={}):String {
    require(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+").matches(slug))
    return cloneRemoteProject(context,"https://github.com/$slug.git",branch,token,true,progress)
}

internal fun repositoryAddress(value:String):java.net.URI {
    val input=value.trim()
    val ssh=Regex("git@([A-Za-z0-9.-]+):([^?#]+)").matchEntire(input)
    val address=when{
        ssh!=null->"https://"+ssh.groupValues[1]+"/"+ssh.groupValues[2]
        Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+").matches(input)->"https://github.com/$input"
        else->input
    }
    val uri=runCatching {java.net.URI(address)}.getOrNull()
    require(uri!=null && uri.scheme.equals("https",true) && !uri.host.isNullOrBlank() && uri.userInfo==null &&
        uri.rawQuery==null && uri.rawFragment==null && uri.path.trim('/').isNotEmpty() &&
        uri.path.split('/').none {it=="." || it==".."}){"请输入 HTTPS Git 仓库地址，或 GitHub 的 owner/repo"}
    return uri
}

internal fun cloneRemoteProject(context:Context,address:String,branch:String,token:String="",requireGradle:Boolean=false,progress:(String)->Unit={}):String {
    val uri=repositoryAddress(address)
    val github=uri.host.equals("github.com",true) && uri.port in listOf(-1,443)
    require(branch.isBlank() || Repository.isValidRefName("refs/heads/"+branch)){"分支名称无效"}
    val id=UUID.randomUUID().toString()
    val checkout=WorkspaceStorage.allocate(context,id)
    val dir=checkout.parentFile!!
    check(dir.isDirectory || dir.mkdirs())
    try {
        if(System.getProperty("user.home").isNullOrBlank())System.setProperty("user.home",context.filesDir.path)
        val clone=Git.cloneRepository().setURI(uri.toASCIIString()).setDirectory(checkout).setTimeout(120)
        progress("连接 "+uri.host+" · "+branch.ifBlank {"默认分支"})
        clone.setProgressMonitor(object:org.eclipse.jgit.lib.ProgressMonitor{
            private var label=""
            private var total=0
            private var count=0
            private var last=0L
            override fun start(totalTasks:Int){}
            override fun beginTask(title:String,totalWork:Int){
                label=when{
                    title.contains("receiv",true)->"接收 Git 对象"
                    title.contains("resolv",true)->"整理提交历史"
                    title.contains("check",true)->"检出工作区文件"
                    else->title
                }
                total=totalWork;count=0;last=android.os.SystemClock.elapsedRealtime()
                progress(label)
            }
            override fun update(completed:Int){
                count+=completed
                val now=android.os.SystemClock.elapsedRealtime()
                if(now-last>=350 && total>0){last=now;progress("$label · $count / $total")}
            }
            override fun endTask(){}
            override fun isCancelled()=false
        })
        if(branch.isNotBlank())clone.setBranch("refs/heads/"+branch)
        if(github && token.isNotBlank())clone.setCredentialsProvider(githubCredentials(token))
        clone.call().close()
        progress("识别 Gradle 工程")
        val ws=Workspace(context,id)
        val roots=ws.gradleRoots()
        require(!requireGradle || roots.isNotEmpty()){"仓库内未找到 settings.gradle 或 settings.gradle.kts"}
        val slug=uri.path.trim('/').removeSuffix(".git")
        val settings=ws.preferences.edit().putString("gradleRoot",roots.firstOrNull().orEmpty()).putBoolean("importedWithoutGradle",roots.isEmpty())
        if(github)settings.putString("githubRepo",slug)
        if(roots.isEmpty()){
            settings.putString("scheme.selection",unboundScheme)
            val files=ws.names()
            val first=files.asSequence().filter {it.startsWith("README",true)}.plus(files.asSequence())
                .firstOrNull {runCatching {ws.file(it).length()<=262144 && ws.readSource(it).isNotBlank()}.getOrDefault(false)}
            if(first!=null)settings.putString("lastFile",first)
        }
        settings.apply()
        context.getSharedPreferences("projects",Context.MODE_PRIVATE).edit().putString("label.$id",slug.substringAfterLast('/'))
            .putString("meta.$id",uri.host+"/"+slug+if(branch.isBlank())"" else " · "+branch).apply()
        return id
    }catch(e:Exception){
        // A repository may contain symlinks. Walk only the staged checkout itself.
        Files.walk(dir.toPath()).use {paths->paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)}
        throw e
    }
}

internal fun githubCredentials(token:String)=object:UsernamePasswordCredentialsProvider("x-access-token",token){
    override fun get(uri:org.eclipse.jgit.transport.URIish,vararg items:org.eclipse.jgit.transport.CredentialItem):Boolean =
        uri.scheme=="https" && uri.host.equals("github.com",true) && uri.port in listOf(-1,443) && super.get(uri,*items)
}

private val gradleScripts=listOf("settings.gradle.kts","settings.gradle")
private const val discoveredRootKey="gradle.discoveredRoot"

private fun Workspace.verifiedScript(path:String):String? = runCatching {
    val script=file(path)
    path.takeIf {script==File(root.canonicalFile,path) && script.isFile}
}.getOrNull()

// For large repositories, materialize relative paths only for settings files.
private fun Workspace.gradleScriptsInTree(checkActive:()->Unit={})=entries().mapNotNull {entry->
    checkActive()
    if(entry.name in gradleScripts)verifiedScript(entry.relativeTo(root).invariantSeparatorsPath) else null
}

internal fun Workspace.gradleRoots() = gradleScriptsInTree().map {it.substringBeforeLast('/',"")}
    .distinct().sortedWith(compareBy({it.length},{it})).toList()

// The discovery hint is not a build selection. Always recheck it after a checkout
// or an external edit, and never cache a miss or replace the user's last file.
internal fun Workspace.gradleEntryFile(search:Boolean=true,checkActive:()->Unit={}):String? {
    val hint=preferences.getString(discoveredRootKey,null)
    for(dir in listOfNotNull(preferences.getString("gradleRoot",null),"",hint).distinct()){
        checkActive()
        for(name in gradleScripts){
            val path=if(dir.isEmpty())name else "$dir/$name"
            verifiedScript(path)?.let {return it}
        }
    }
    if(!search)return null
    val script=gradleScriptsInTree(checkActive).firstOrNull() ?: return null
    checkActive()
    preferences.edit().putString(discoveredRootKey,script.substringBeforeLast('/',"")).apply()
    return script
}

internal suspend fun Workspace.hasAnyGradleRoot():Boolean=withContext(Dispatchers.IO){
    val context=currentCoroutineContext()
    gradleEntryFile {context.ensureActive()}!=null
}

internal fun Workspace.hasOrigin() = isRepository && ProjectGit(this).useRepo {
    !it.repository.config.getString("remote","origin","url").isNullOrBlank()
}

internal fun Workspace.pullOrigin(token:String):String = ProjectGit(this).useRepo { git ->
    check(git.status().call().isClean){"工作区有改动，请先提交后再拉取"}
    val origin=git.repository.config.getString("remote","origin","url").orEmpty()
    val remote=repositoryAddress(origin)
    val pull=git.pull().setRemote("origin").setRebase(false).setFastForward(MergeCommand.FastForwardMode.FF_ONLY).setTimeout(120)
    if(remote.host.equals("github.com",true) && token.isNotBlank())pull.setCredentialsProvider(githubCredentials(token))
    check(pull.call().isSuccessful){"无法快进，请先处理分支分歧"}
    "已拉取 "+git.repository.branch+" · "+git.repository.resolve("HEAD").abbreviate(10).name()
}
