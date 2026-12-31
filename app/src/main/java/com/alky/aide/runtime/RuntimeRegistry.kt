package com.alky.aide

import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.TaskKind

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Runtime IDs persist across locale and title changes. Tools keep their own grant checks. */
internal enum class RuntimeKind(val id:String,val title:String,val icon:String,val page:String) {
    SYSTEM("system","Android","settings","设备增强"),
    NATIVE("native","Native","model","模型服务"),
    CODEX("codex","Codex","tiles",codexLibraryPage),
    CPYTHON("cpython","CPython","code",pythonExtensionsPage),
    MICRO("micropython","MicroPython","code",pythonGroup),
    BASH("termux","Termux Bash","term",localShellPage),
    EXTERNAL("external_termux",runtimePackagesPage,"term",runtimePackagesPage),
    GRADLE("gradle","JDK 与 Gradle","release","Termux"),
    PHONE("phone_use",phonePage,"device",phonePage),
    REMOTE("remote_shell","远程工作区","cloud",remoteRuntimePage);

    companion object {
        private val byId=entries.associateBy {it.id}
        inline fun resolve(tool:String,python:()->RuntimeKind):RuntimeKind=byId[tool] ?: when(tool){
            pythonTool,callPythonTool,registerPythonTool->python()
            "terminal_command","exec_command","shell","run_command"->BASH
            "gradle_build","run_project_tests","sandbox_build"->GRADLE
            termuxPackagesTool->EXTERNAL
            phoneTool,"skydive_open_app"->PHONE
            else->SYSTEM
        }
    }
}

internal data class RuntimeRun(
    val sequence:Long,val project:String,val taskId:String,val kind:RuntimeKind,val tool:String
)
internal enum class RuntimePhase { Started, Completed, Cancelled, Failed }
internal data class RuntimeEvent(val run:RuntimeRun,val phase:RuntimePhase)

/** Track only handles and operation names. Do not retain commands, model data, arguments or output.
 * Several calls from the same turn may overlap. Cancellation reaches each child without cancelling
 * the UI scope that launched it. Parent task cancellation is inherited through coroutineScope. */
internal class RuntimeExecutions {
    private var sequence=0L
    private val entries=mutableMapOf<RuntimeRun,Job>()
    private val exclusive=mutableSetOf<RuntimeKind>()
    private val running=MutableStateFlow<List<RuntimeRun>>(emptyList())
    val active=running.asStateFlow()
    private val notifications=MutableSharedFlow<RuntimeEvent>(
        extraBufferCapacity=64,onBufferOverflow=kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val events=notifications.asSharedFlow()

    private fun emit(run:RuntimeRun,phase:RuntimePhase){
        running.value=entries.keys.toList()
        notifications.tryEmit(RuntimeEvent(run,phase))
    }
    suspend fun <T> execute(project:String,taskId:String,kind:RuntimeKind,tool:String,block:suspend ()->T):T=coroutineScope {
        require(taskId.isNotBlank())
        val run=synchronized(this@RuntimeExecutions){
            check(kind !in exclusive){"运行环境正在维护，请稍后重试"}
            RuntimeRun(++sequence,project,taskId,kind,tool).also {
                entries[it]=coroutineContext.job
                emit(it,RuntimePhase.Started)
            }
        }
        var phase=RuntimePhase.Failed
        try{
            ensureActive()
            val value=block()
            ensureActive()
            phase=RuntimePhase.Completed
            value
        }catch(denied:ToolDenied){
            phase=RuntimePhase.Cancelled
            throw denied
        }catch(cancelled:CancellationException){
            phase=RuntimePhase.Cancelled
            throw cancelled
        }finally{
            synchronized(this@RuntimeExecutions){
                entries.remove(run)
                emit(run,phase)
            }
        }
    }
    fun cancel(taskId:String):Boolean {
        val children=synchronized(this){entries.filterKeys {it.taskId==taskId}.values.toList()}
        children.forEach { it.cancel(CancellationException("已停止执行")) }
        return children.isNotEmpty()
    }
    suspend fun <T> maintain(kind:RuntimeKind,block:suspend ()->T):T {
        synchronized(this){
            check(entries.keys.none {it.kind==kind} && exclusive.add(kind)){"环境正在使用，请稍后操作"}
        }
        try{return block()}finally{synchronized(this){exclusive.remove(kind)}}
    }
}

internal object RuntimeRegistry {
    private val executions=RuntimeExecutions()
    val active=executions.active
    val events=executions.events
    private val providers=runtimeProviders().associateBy {it.kind}.also {map->
        check(map.keys==RuntimeKind.entries.toSet())
    }
    suspend fun <T> execute(context:Context,project:String,taskId:String,tool:String,block:suspend ()->T):T {
        // A single descriptor governs both the environment card and task dispatch.
        val kind=RuntimeKind.resolve(tool){
            withContext(Dispatchers.IO){
                if(CPython.selected(context,context.getSharedPreferences("studio",0))) RuntimeKind.CPYTHON else RuntimeKind.MICRO
            }
        }
        return providers.getValue(kind).execute(executions,project,taskId,tool,block)
    }
    /** Manual work has a lifecycle but no synthetic conversation. Never put host, task arguments,
     * file contents, model request text or secrets in the ledger label. */
    suspend fun <T> manual(context:Context,project:String,tool:String,title:String,block:suspend ()->T):T=coroutineScope {
        val id=java.util.UUID.randomUUID().toString()
        val owner=ExecutionContext(project,"","",id)
        TaskLedger.begin(context,owner,TaskKind.Script,title,coroutineContext.job)
        withContext(ActiveExecution(owner)){execute(context,project,id,tool,block)}
    }

    fun cancel(taskId:String)=executions.cancel(taskId)
    suspend fun inspect(context:Context,project:String,kind:RuntimeKind):RuntimeStatus=withContext(Dispatchers.IO){
        val app=context.applicationContext
        try{providers.getValue(kind).inspect(app,project)}
        catch(e:CancellationException){throw e}
        catch(e:Exception){RuntimeStatus(RuntimeHealth.Error,e.localizedMessage ?: "无法检测当前环境")}
    }
    suspend fun manage(context:Context,kind:RuntimeKind,operation:RuntimeOperation,source:Uri?=null):RuntimeResult =
        withContext(Dispatchers.IO){
            executions.maintain(kind){
                val provider=providers.getValue(kind)
                require(operation in provider.operations){"当前环境不支持此操作"}
                provider.manage(context.applicationContext,operation,source)
            }
        }
}

internal enum class RuntimeHealth(val title:String){
    Ready("已就绪"), NotInstalled("未安装"), Configuration("待配置"), Unsupported("不支持"), Error("检测异常")
}
internal data class RuntimeStatus(val health:RuntimeHealth,val detail:String,val managedBytes:Long=0L)
internal enum class RuntimeOperation { Install, Update, Import, Remove }
internal data class RuntimeResult(val message:String="",val installer:Uri?=null)

internal abstract class RuntimeProvider(val kind:RuntimeKind,val operations:Set<RuntimeOperation> = emptySet()) {
    abstract suspend fun inspect(app:Context,project:String):RuntimeStatus
    open suspend fun manage(app:Context,operation:RuntimeOperation,source:Uri?):RuntimeResult =
        error("由系统或外部服务管理此环境")
    suspend fun <T> execute(tracker:RuntimeExecutions,project:String,taskId:String,tool:String,block:suspend ()->T)=
        tracker.execute(project,taskId,kind,tool,block)
}
