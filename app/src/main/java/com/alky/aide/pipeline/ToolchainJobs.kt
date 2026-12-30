package com.alky.aide

import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray

private val localProcess=UUID.randomUUID().toString()
private const val transferLimit=128L*1024*1024
private fun Workspace.handoff(id:String)=File(context.externalMediaDirs.firstOrNull {it!=null}
    ?: error("共享存储不可用"),"toolchain-jobs/"+UUID.fromString(id))
internal fun Workspace.schemeResults(job:String)=File(projectDir,"toolchain-results/"+UUID.fromString(job))
private val skippedDirs=setOf(".git",".gradle","node_modules","target","build","__pycache__")

private fun Workspace.sourceZip(dest:File):String {
    val hash=MessageDigest.getInstance("SHA-256")
    var bytes=0L
    var count=0
    ZipOutputStream(java.security.DigestOutputStream(dest.outputStream().buffered(),hash)).use {zip->
        zip.putNextEntry(ZipEntry("./"));zip.closeEntry()
        val buffer=ByteArray(32768)
        for(file in root.walkTopDown().onEnter {it==root || (it.isWorkspaceEntry() && it.name !in skippedDirs)}
            .onFail {_,error->throw error}){
            if(!file.isWorkspaceEntry() || !file.isFile)continue
            check(++count<=20000){"项目快照超过 20000 个文件"}
            val path=file.relativeTo(root).invariantSeparatorsPath
            require(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
            zip.putNextEntry(ZipEntry(path))
            file.inputStream().use {input->
                while(true){
                    val n=input.read(buffer)
                    if(n<0)break
                    bytes+=n
                    require(bytes<=transferLimit){"项目快照超过 128 MiB"}
                    zip.write(buffer,0,n)
                }
            }
            zip.closeEntry()
        }
    }
    return hash.digest().joinToString(""){"%02x".format(it)}
}

internal fun ToolchainScheme.termuxScript(directory:String,hash:String):String=buildString {
    appendLine("set -eo pipefail")
    appendLine("stage="+schemeQuote(directory))
    appendLine("work=\$(mktemp -d)");appendLine("trap 'rm -rf -- \"\$work\"' EXIT")
    appendLine("(")
    appendLine("cd \"\$stage\"")
    appendLine("printf '%s  source.zip\\n' "+schemeQuote(hash)+" | sha256sum -c -")
    appendLine("command -v unzip >/dev/null || { echo 'Termux 缺少 unzip'; exit 1; }")
    appendLine("unzip -qo source.zip -d \"\$work\"")
    appendLine("cd \"\$work\"")
    for((index,step) in steps.withIndex()){
        appendLine("printf '%s\\n' "+schemeQuote("[${index+1}/${steps.size}] "+step.title))
        appendLine("command "+step.args.joinToString(" ",transform=::schemeQuote)+" || exit \$?")
    }
    for((index,output) in outputs.withIndex()){
        appendLine("out="+schemeQuote(output))
        appendLine("[ -f \"\$out\" ] && [ \"\$(realpath -- \"\$out\")\" = \"\$(pwd -P)/\$out\" ] || { echo \"缺少产物或路径不是常规文件: \$out\"; exit 1; }")
        appendLine("cp -- \"\$out\" \"\$stage/out-$index\"")
    }
    appendLine(") 2>&1 | tail -c 12000")
}

internal fun Workspace.recoverSchemeJob(){
    synchronized(preferences){
        val owner=preferences.getString("scheme.owner",null)
        val job=preferences.getString("scheme.job",null) ?: return
        if(owner!=null && owner!=localProcess)endSchemeJob(job,"任务已中断，可重新运行")
    }
}

internal fun Workspace.endSchemeJob(job:String,result:String){
    synchronized(preferences){
        if(preferences.getString("scheme.job",null)!=job)return
        val key=preferences.getString("scheme.active",null) ?: return
        preferences.edit().remove("scheme.job").remove("scheme.active").remove("scheme.owner")
            .remove("scheme.outputs").putString("scheme.log.$key",result.takeLast(15000)).commit()
    }
    TaskAlerts.built(context,result.startsWith("运行成功"),"工具链任务")
    runCatching {handoff(job).deleteRecursively()}
}

internal suspend fun Workspace.startScheme(scheme:ToolchainScheme,files:PythonWorkspace?)=withContext(Dispatchers.IO){
    require(scheme.engine!=SchemeEngine.Android && scheme.steps.isNotEmpty() && scheme.ui==null){"请先解析工具链的运行选项"}
    val job=UUID.randomUUID().toString()
    synchronized(preferences){
        check(!preferences.contains("scheme.job")){"已有工具链任务正在运行"}
        check(preferences.edit().putString("scheme.job",job).putString("scheme.active",scheme.id)
            .putString("scheme.owner",localProcess).putString("scheme.outputs",JSONArray(scheme.outputs).toString())
            .putString("scheme.log."+scheme.id,"正在准备 "+scheme.name).commit())
    }
    try{
        if(scheme.engine==SchemeEngine.Python){
            val engine=AgentPython(context,projectId)
            val log=StringBuilder()
            for((i,step) in scheme.steps.withIndex()){
                currentCoroutineContext().ensureActive()
                log.appendLine("[${i+1}/${scheme.steps.size}] "+step.title)
                try{
                    val script=readSource(step.args.single())
                    log.appendLine(withContext(Dispatchers.Main.immediate){checkNotNull(files).run(engine,script)})
                }
                catch(e:Exception){if(e is kotlinx.coroutines.CancellationException)throw e;error(log.toString()+e.message)}
                if(log.length>12000)log.delete(0,log.length-12000)
            }
            endSchemeJob(job,"运行成功\n"+log.toString().trimEnd())
        }else{
            val dir=handoff(job)
            check(dir.mkdirs()){"无法建立工具链交接目录"}
            val hash=sourceZip(File(dir,"source.zip"))
            currentCoroutineContext().ensureActive()
            synchronized(preferences){
                check(preferences.getString("scheme.job",null)==job){"任务已结束"}
                check(preferences.edit().remove("scheme.owner").putString("scheme.log."+scheme.id,"等待 Termux 回执").commit())
                dispatchTermux(job,scheme.termuxScript(dir.absolutePath,hash),false,scheme.name,callbackHost="toolchain")
            }
        }
    }catch(e:Exception){
        endSchemeJob(job,"运行失败\n"+(e.localizedMessage ?: "任务已中断"))
        if(e is kotlinx.coroutines.CancellationException)throw e
    }
}

internal fun Workspace.finishScheme(job:String,result:Bundle?){
    synchronized(preferences){
        if(preferences.getString("scheme.job",null)!=job)return
        val key=preferences.getString("scheme.active",null) ?: return
        val log=listOf("stdout","stderr","errmsg").mapNotNull {result?.getString(it)?.trim()?.takeIf(String::isNotEmpty)}.joinToString("\n")
        val dir=schemeResults(job)
        try{
            check(result?.containsKey("exitCode")==true && result.getInt("exitCode")==0){
                "Termux "+(result?.takeIf {it.containsKey("exitCode")}?.let {"退出码 "+it.getInt("exitCode")} ?: "未返回退出码")+"\n"+log
            }
            val names=preferences.getString("scheme.outputs","[]") ?: "[]"
            val outputs=JSONArray(names)
            var total=0L
            if(outputs.length()>0)check(dir.mkdirs())
            for(i in 0 until outputs.length()){
                val file=File(handoff(job),"out-$i")
                check(file.isFile && file.canonicalFile==File(handoff(job).canonicalFile,"out-$i")){"未收到产物 "+outputs.getString(i)}
                total+=file.length();require(total<=transferLimit){"产物合计超过 128 MiB"}
                file.copyTo(File(dir,i.toString()))
            }
            // A test-only shortcut must not discard the last build's files.
            if(outputs.length()>0){
                val previous=preferences.getString("scheme.artifact.$key",null)
                check(preferences.edit().putString("scheme.artifact.$key",job).putString("scheme.files.$key",names).commit())
                if(previous!=null && previous!=job)schemeResults(previous).deleteRecursively()
            }
            endSchemeJob(job,"运行成功\n"+log)
        }catch(e:Exception){dir.deleteRecursively();endSchemeJob(job,"运行失败\n"+e.localizedMessage)}
    }
}
