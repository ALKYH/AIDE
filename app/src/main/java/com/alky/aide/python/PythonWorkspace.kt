package com.alky.aide

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal const val pythonFileGuide="In run_python and registered Python tools, cwd /work is a writable virtual view of authorized project files. "+
    "Use open('relative/path') or Path('relative/path'). If os.getenv('AIDE_FILE_API') == '3', open dynamic paths directly, including binary files and directories. /output aliases work/output when a working directory is attached. "+
    "Older engines can preload dynamic inputs with a top-level # aide-files: [\"data.csv\"] comment. Attachment copies are in /input and /tmp is temporary. "+
    "Successful writes require workspace approval. Older engines cannot delete or rename. "+
    "Without a scoped workspace, /work is private sandbox storage."

// The interpreter receives bytes, never a host path, document URI or directory grant.
// The parent owns both the source versions and the permission checks on the way back.
internal data class PythonMount(
    val inputs:Map<String,ByteArray>,val sources:Map<String,ByteArray>,val project:Boolean,
    val directories:Set<String> = emptySet(), val bridge:PythonFileBridge? = null,
    val permissions:Set<String>? = null
) {
    var outputs:Map<String,ByteArray> = emptyMap()
    fun seed(files:JSONArray,native:Boolean):String {
        val dirs=mutableSetOf<String>()
        fun add(path:String,data:ByteArray){
            var parent=""
            for(part in path.split('/').dropLast(1)){
                parent+=part
                if(dirs.add(parent))files.put(JSONObject().put("p",parent))
                parent+="/"
            }
            files.put(JSONObject().put("p",path).put("b",data.toHexString()))
        }
        for(dir in directories){
            var parent=""
            for(part in dir.split('/')){
                parent+=part
                if(dirs.add(parent))files.put(JSONObject().put("p",parent))
                parent+="/"
            }
        }
        sources.forEach(::add)
        if(!native)return ""
        val stage=".inputs-"+java.util.UUID.randomUUID()
        inputs.forEach {(name,data)->add("$stage/$name",data)}
        return if(inputs.isEmpty())"import os\nos.mkdir('/input')\n"
            else "import os\nos.rename('/work/$stage','/input')\n"
    }
}

private fun mountName(name:String):String?{
    if(name.startsWith('/') && name!="/work" && !name.startsWith("/work/"))return null
    return if(name=="/work")"" else name.removePrefix("/work/").removePrefix("./").trimEnd('/').let {if(it==".")"" else it}
}

private fun checkedMounts(paths:Set<String>):Set<String>{
    require(paths.size<=64){"每次最多挂载 64 个文件"}
    return paths.onEach {require(it.length in 1..192 && it.split('/').size<=12 &&
        it.split('/').all {part->part.isNotBlank() && part!="." && part!=".." && !part.equals(".git",true) &&
            part.none {c->c=='\\' || c.isISOControl()}}){"请使用工作区相对路径"}}
}

private fun pythonDirectories(code:String):Set<String>{
    val calls=Regex("""\b(?:listdir|scandir)\s*\(\s*(?:[rRuU]?(['"])([^'"\r\n]*)\1\s*)?\)""")
    val paths=calls.findAll(code).mapNotNull {mountName(it.groupValues[2])}.toMutableSet()
    val iters=Regex("""\bPath\s*\(\s*(?:[rRuU]?(['"])([^'"\r\n]*)\1\s*)?\)\s*\.\s*(?:iterdir|glob)\(""")
    iters.findAll(code).mapNotNullTo(paths){mountName(it.groupValues[2])}
    checkedMounts(paths-"")
    return paths
}

internal fun pythonPaths(code:String,references:List<String> = emptyList()):Set<String>{
    // Literal open/Path calls work without boilerplate. A manifest handles variables,
    // imported modules and packages which open their own data files.
    val paths=linkedSetOf<String>()
    for(line in code.lineSequence()){
        if(line.startsWith("# aide-files:")){
            val names=JSONArray(line.substringAfter(':'))
            for(i in 0 until names.length())paths+=names.getString(i)
        }
    }
    val literals=Regex("""\b(?:open|Path|read_csv|read_excel|load_workbook|read_table|read_json|read_text|read_bytes)\s*\(\s*[rbRuU]?(['"])([^'"\r\n]+)\1\s*[,)]""")
    for(hit in literals.findAll(code)){
        val p=hit.groupValues[2]
        mountName(p)?.takeIf {it.isNotEmpty()}?.let(paths::add)
    }
    return checkedMounts(paths+references)
}

internal fun ByteArray.pythonText():String?=if(0.toByte() in this)null else
    runCatching {decodeToString(throwOnInvalidSequence=true)}.getOrNull()

internal class PythonWorkspace(
    private val ws:Workspace, private val inputs:Map<String,ByteArray> = emptyMap(),
    private val references:List<String> = emptyList(),
    private val device:DeviceTurn?=null, private val author:DeviceAuthor?=null,
    private val snapshots:TurnSnapshots?=null,
    private val canRead:Boolean=true, private val canWrite:Boolean=true,
    private val guard:(String)->Unit={},
    private val changed:(String,String?)->Unit={_,_->},
    private val staged:Map<String,java.io.File> = emptyMap(),
    private val verifiedRead:(String)->Unit={},
    private val approve:suspend (String,JSONObject,String)->Boolean
){
    private fun target(path:String)=if(device==null)path else JSONObject().put("path",path)
        .also {device.qualify("read_file",it)}.getString("path")

    suspend fun run(engine:AgentPython,code:String,expected:PythonAction?=null):String {
        val rule=expected?.let { action->engine.storage { it.packageFor(action).permissions } }
        val canRead=this.canRead && (rule==null || "file.read" in rule)
        val canWrite=this.canWrite && (rule==null || "file.write" in rule)
        val inputs=if(canRead || rule==null)this.inputs else emptyMap()
        val scoped=!ws.isDeviceProject || device!=null && (device.base.isNotEmpty() || references.isNotEmpty())
        val fs=withContext(Dispatchers.IO){WorkspaceFiles(ws,device,author,snapshots)}
        val bridge=PythonFileBridge(fs,ws,device,scoped,inputs,canRead,canWrite,guard,changed,approve,
            currentCoroutineContext()[kotlin.coroutines.ContinuationInterceptor] ?: Dispatchers.IO,::target,
            if(canRead || rule==null)staged.filterValues {it.length() in 1..localPythonLimit} else emptyMap())
        if(engine.liveFiles()){
            // v3 discovers names during execution, not by inspecting the source.
            val mount=PythonMount(inputs,emptyMap(),scoped,bridge=bridge,permissions=rule)
            val answer=engine.run(code,expected=expected,mount=mount)
            return bridge.publish(answer,verifiedRead)
        }

        // Small selected binaries used to work on the one-shot backend. Preserve
        // that path without serializing the files to a remote model.
        val legacyInputs=if(staged.isEmpty() || !canRead && rule!=null)inputs else withContext(Dispatchers.IO){
            val total=inputs.values.sumOf {it.size.toLong()} + staged.values.sumOf {it.length()}
            require(total<=8L*1024*1024){"大附件需要 CPython 文件桥接 v3，请在设置中更新 Python 扩展。"}
            inputs + staged.mapValues {(_,file)->file.readBytes()}
        }
        // Legacy components and WebView's WASM backend have one-shot channels.
        // Stage explicit inputs, use the same host versions and publisher.
        val sources=linkedMapOf<String,ByteArray>()
        val names=if(scoped && canRead)pythonPaths(code,references).toMutableSet() else linkedSetOf()
        val directories=linkedSetOf<String>()
        if(scoped && canRead)for(dir in pythonDirectories(code)){
            val folder=if(dir.isEmpty())device?.base.orEmpty() else target(dir)
            guard(folder)
            check(approve("list_files",JSONObject(),"Python 列出目录 · "+folder.ifEmpty {"."})){"未获准列出文件"}
            guard(folder)
            val listing=withContext(Dispatchers.IO){
                if(fs.stat(folder)==null)return@withContext null
                fs.list(folder).filterNot {it.directory}.map {
                    it.path.removePrefix(if(device==null || device.base.isEmpty())"" else device.base+"/")
                }
            } ?: continue
            if(dir.isNotEmpty())directories+=dir
            names+=listing.filterNot {it.substringAfterLast('/').startsWith(".")}
            checkedMounts(names)
        }
        var size=0
        for(name in names){
            val path=target(name)
            if(device!=null && (!device.allows(path) || name in directories))continue
            if(!canRead)continue
            guard(path)
            val stat=withContext(Dispatchers.IO){fs.stat(path)} ?: continue
            if(stat.directory){directories+=name;continue}
            val bytes=withContext(Dispatchers.IO){bridge.source(path,2*1024*1024)}
            size+=bytes.size
            require(size<=2*1024*1024){"本次项目输入超过 2 MiB，请减少引用"}
            sources[name]=bytes
        }
        val mount=PythonMount(legacyInputs,sources,scoped,directories,permissions=rule)
        val answer=engine.run(code,expected=expected,mount=mount)
        if(scoped)for((name,bytes) in mount.outputs)bridge.propose(target(name),bytes)
        return bridge.publish(answer,verifiedRead)
    }
}
