package com.alky.aide

import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

private const val bridge = "dev.aide.sandbox.DebugGuest"
private const val permission = "com.alky.aide.permission.DEBUG_PROJECT"
private const val packageFlags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
internal val Workspace.sandboxApk get()=File(artifact.parentFile,"sandbox.apk")
internal fun Workspace.sandboxSuffix()=".aidesbx"+UUID.nameUUIDFromBytes(projectId.toByteArray()).toString().replace("-","").take(12)
internal fun Workspace.sandboxInfo(file:File):PackageInfo {
    val info=context.packageManager.getPackageArchiveInfo(file.path,packageFlags) ?: error("无法读取沙箱 APK")
    require(info.packageName.endsWith(sandboxSuffix()) && info.sharedUserId==null &&
        (requireNotNull(info.applicationInfo).flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0 &&
        info.services.orEmpty().any {it.name==bridge && it.exported && it.permission==permission} &&
        info.requestedPermissions.orEmpty().all {it==info.packageName+".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}){"沙箱包名、权限或调试服务不匹配"}
    return info
}

/** All mutable session state is owned by the host main looper. Guest IPC is one-way. */
internal class SandboxSession(private val ws:Workspace, private val scope:CoroutineScope) {
    var open by mutableStateOf(false); private set
    var status by mutableStateOf(""); private set
    var ready by mutableStateOf(false); private set
    var needsInstall by mutableStateOf(false); private set
    var allowInspect by mutableStateOf(false)
    var allowInput by mutableStateOf(false)
    private var generation=0
    private var nextId=0
    private var guest:Messenger?=null
    private var connection:ServiceConnection?=null
    private var startup:Job?=null
    private var watchdog:Job?=null
    private var pending:Pair<Int,CompletableDeferred<String>>?=null
    private var expected=java.util.concurrent.atomic.AtomicInteger(Int.MIN_VALUE)
    private var receiverThread:HandlerThread?=null
    private var target:String?=null
    private val context=ws.context

    fun show(){open=true;connect()}
    fun close(){detach();open=false}
    fun fullScreen(){
        val pkg=requireNotNull(target)
        val launch=context.packageManager.getLaunchIntentForPackage(pkg) ?: error("找不到沙箱入口")
        check(launch.component?.packageName==pkg)
        context.startActivity(launch)
    }

    private fun detach(){
        generation++
        allowInspect=false;allowInput=false
        startup?.cancel();startup=null
        watchdog?.cancel();watchdog=null
        pending?.second?.completeExceptionally(IllegalStateException("沙箱会话已断开"));pending=null
        guest?.let {runCatching {it.send(Message.obtain(null,5))}}
        guest=null;replies=null;target=null;ready=false
        expected.set(Int.MIN_VALUE)
        receiverThread?.quit();receiverThread=null
        connection?.let {runCatching {context.unbindService(it)}};connection=null
    }
    private fun failed(detail:String){detach();status=detail}
    fun buildFailed(detail:String){status=detail.lineSequence().firstOrNull().orEmpty()+" · 详情见构建日志"}
    fun connect(){
        detach()
        val version=generation
        needsInstall=false;status="正在检查沙箱"
        startup=scope.launch {
            try {
                val info=withContext(Dispatchers.IO){
                    check(ws.sandboxApk.isFile){"请先构建沙箱"}
                    ws.sandboxInfo(ws.sandboxApk)
                }
                val installed=withContext(Dispatchers.IO){try {
                    context.packageManager.getPackageInfo(info.packageName,packageFlags)
                } catch(e:PackageManager.NameNotFoundException){null}}
                if(installed==null){needsInstall=true;status="沙箱 APK 已就绪，请安装";return@launch}
                check(installed.signingInfo?.apkContentsSigners?.toSet()==info.signingInfo?.apkContentsSigners?.toSet() &&
                    installed.signingInfo!=null && installed.sharedUserId==null &&
                    installed.requestedPermissions.orEmpty().all {it==info.packageName+".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"} &&
                    installed.services.orEmpty().any {it.name==bridge && it.exported && it.permission==permission} &&
                    (requireNotNull(installed.applicationInfo).flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0){"已安装的调试包不匹配"}
                val current=withContext(Dispatchers.IO){
                    fun digest(file:File):ByteArray {
                        val md=java.security.MessageDigest.getInstance("SHA-256")
                        file.inputStream().buffered().use {src->
                            val buffer=ByteArray(32768)
                            while(true){val n=src.read(buffer);if(n<0)break;md.update(buffer,0,n)}
                        }
                        return md.digest()
                    }
                    digest(ws.sandboxApk).contentEquals(digest(File(requireNotNull(installed.applicationInfo).sourceDir)))
                }
                if(!current){needsInstall=true;status="新沙箱 APK 已就绪，请更新";return@launch}
                target=info.packageName
                val reader=HandlerThread("aide-sandbox-replies",Process.THREAD_PRIORITY_BACKGROUND).also {it.start()}
                receiverThread=reader
                val main=Handler(Looper.getMainLooper())
                val targetUid=requireNotNull(installed.applicationInfo).uid
                val responseId=java.util.concurrent.atomic.AtomicInteger(-1)
                expected=responseId
                val receiver=Messenger(Handler(reader.looper){msg ->
                    val id=msg.arg1
                    if(id < -1 || msg.sendingUid!=targetUid || !responseId.compareAndSet(id,Int.MIN_VALUE))return@Handler true
                    val ok=msg.what==0
                    val detail=runCatching {msg.data.getString("result").orEmpty().take(if(pendingFrame && id>0)310000 else 12000)}
                    main.post {
                        if(generation==version)runCatching {
                            val result=detail.getOrThrow()
                            when(id){
                                -1 -> {check(ok);expected.set(0);fullScreen()}
                                0 -> if(!ok)failed(result) else {ready=true;status="运行中"}
                                else -> pending?.takeIf {it.first==id}?.second?.let {
                                    if(ok)it.complete(result) else it.completeExceptionally(IllegalStateException(result))
                                }
                            }
                        }.onFailure {failed("调试回复无效")}
                    }
                    true
                })
                replies=receiver
                val binding=object:ServiceConnection {
                    override fun onServiceConnected(name:ComponentName,binder:IBinder){
                        if(version!=generation)return
                        guest=Messenger(binder)
                        runCatching {
                            val init=Message.obtain(null,1);init.replyTo=receiver
                            guest!!.send(init)
                        }.onFailure {failed("无法连接调试进程")}
                    }
                    override fun onServiceDisconnected(name:ComponentName){if(version==generation)failed("调试应用已退出")}
                    override fun onBindingDied(name:ComponentName){if(version==generation)failed("调试包已更新，请重新连接")}
                    override fun onNullBinding(name:ComponentName){if(version==generation)failed("应用未提供调试服务")}
                }
                val flags=Context.BIND_AUTO_CREATE or Context.BIND_NOT_FOREGROUND
                check(context.bindService(Intent().setComponent(ComponentName(info.packageName,bridge)),binding,flags)){"无法绑定调试服务"}
                connection=binding;status="正在启动应用"
                watchdog=scope.launch {
                    repeat(32){if(!ready)delay(250)}
                    if(!ready){failed("启动超时，已断开调试进程");return@launch}
                    while(isActive){
                        delay(2500)
                        if(pending==null)try {request(6)}catch(e:CancellationException){throw e}catch(e:Exception){failed(e.message.orEmpty());return@launch}
                    }
                }
            }catch(e:CancellationException){throw e}catch(e:Exception){if(generation==version)failed(e.message ?: "沙箱启动失败")}
        }
    }
    private var replies:Messenger?=null
    @Volatile private var pendingFrame=false
    private var pendingProbe=false
    suspend fun request(type:Int,args:Bundle=Bundle()):String {
        check(ready){"沙箱尚未就绪"}
        val old=pending
        if(old!=null && pendingProbe && type!=6){old.second.await();yield()}
        check(ready && pending==null){"沙箱正在处理操作"}
        val id=++nextId;val gate=CompletableDeferred<String>();pending=id to gate
        pendingFrame=type==7
        pendingProbe=type==6
        expected.set(id)
        try {
            val msg=Message.obtain(null,type,id,0);msg.replyTo=replies;msg.data=args
            requireNotNull(guest).send(msg)
            return withTimeoutOrNull(2500){gate.await()} ?: run {
                failed("调试应用无响应，已断开");error(status)
            }
        } finally {expected.compareAndSet(id,Int.MIN_VALUE);if(pending?.first==id)pending=null}
    }
}
