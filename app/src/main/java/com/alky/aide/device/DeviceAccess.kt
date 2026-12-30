package com.alky.aide

import android.content.*
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku
import java.io.File

internal enum class DeviceMode(val title:String) {
    STANDARD("标准"), SHIZUKU("Shizuku"), ROOT("Root");
    companion object {fun from(value:String?)=entries.firstOrNull {it.name==value} ?: STANDARD}
}

internal const val directoryModeKey="directoryMode"

// A change of Shizuku backend must never silently turn shell access into Root.
internal fun DeviceMode.checkDirectoryUid(uid:Int){
    when(this){
        DeviceMode.SHIZUKU->check(uid==2000){
            if(uid==0)"Shizuku 正以 Root 运行，请在工作区目录中明确选择 Root" else "Shizuku 身份已改变，请重新授权"
        }
        DeviceMode.ROOT->check(uid==0){"未获得 Root 授权"}
        DeviceMode.STANDARD->error("请在设置 → 工作区目录中选择访问方式")
    }
}

internal object DeviceAccess {
    private val serviceLock=Mutex()
    fun brokerReady()=Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED
    fun brokerStatus():String=runCatching {
        when {
            !Shizuku.pingBinder()->"未连接，请先启动 Shizuku 或 Sui"
            Shizuku.isPreV11()->"请升级 Shizuku"
            !brokerReady()->"已连接，等待授权"
            else->"已授权 · "+when(val uid=Shizuku.getUid()){0->"Root (UID 0)";2000->"ADB (UID 2000)";else->"UID "+uid}
        }
    }.getOrDefault("连接已断开")

    internal fun rootBroker()=runCatching {brokerReady() && Shizuku.getUid()==0}.getOrDefault(false)
    // Use a distinct Shizuku connection cache key for short reads. A phone-use
    // session can last minutes and owns mutable input state until skyCancel().
    private val readers=DeviceReadChannel<Link>(CoroutineScope(SupervisorJob()+Dispatchers.IO),
        alive={it.alive()},disconnect={it.close()})

    private class Link(context:Context,reader:Boolean):ServiceConnection{
        private val server=Shizuku.getBinder()
        private val args=Shizuku.UserServiceArgs(ComponentName(context,ProjectDeviceService::class.java))
            .processNameSuffix(if(reader)"project_reader" else "project_device").daemon(false).version(8)
            .also {if(reader)it.tag("aide_project_reader")}
        private val ready=CompletableDeferred<IBinder>()
        @Volatile private var lost=false
        lateinit var service:IProjectDevice
            private set

        override fun onServiceConnected(name:ComponentName?,binder:IBinder?){
            if(binder!=null)ready.complete(binder) else onServiceDisconnected(name)
        }
        override fun onServiceDisconnected(name:ComponentName?){
            lost=true
            ready.completeExceptionally(DeviceDisconnected())
        }
        override fun onBindingDied(name:ComponentName?)=onServiceDisconnected(name)
        override fun onNullBinding(name:ComponentName?)=onServiceDisconnected(name)

        fun alive()=!lost && Shizuku.getBinder()===server && server?.isBinderAlive==true &&
            service.asBinder().isBinderAlive

        suspend fun open():Link {
            try {
                withContext(Dispatchers.Main){Shizuku.bindUserService(args,this@Link)}
                val binder=withTimeoutOrNull(15_000){ready.await()} ?: error("连接设备服务超时")
                service=IProjectDevice.Stub.asInterface(binder)
                if(!alive())throw DeviceDisconnected()
                return this
            }catch(e:Throwable){
                close()
                throw e
            }
        }

        suspend fun close()=withContext(NonCancellable+Dispatchers.Main){
            // Shizuku 13.1.5 remove=true alone leaves the old callback in its
            // cache until the asynchronous death notification. Detach it first.
            runCatching {Shizuku.unbindUserService(args,this@Link,false)}
            if(Shizuku.getBinder()===server)runCatching {Shizuku.unbindUserService(args,this@Link,true)}
            Unit
        }
    }

    internal suspend fun <T> broker(context:Context,rootRequired:Boolean=false,action:suspend (IProjectDevice)->T):T=serviceLock.withLock {
        withContext(Dispatchers.IO){
            check(brokerReady()){brokerStatus()}
            val link=Link(context,false).open()
            try {
                val service=link.service
                check(!rootRequired || service.identity()==0){"服务身份已改变，请重新检测 Root"}
                action(service)
            }finally{link.close()}
        }
    }

    // The Shizuku client wraps DeadObjectException in RuntimeException.
    private inline fun <T> readTransport(block:()->T):T=try {
        block()
    }catch(e:Exception){
        if(e is CancellationException || e is SecurityException)throw e
        if(e is DeadObjectException || e.cause is DeadObjectException)throw DeviceDisconnected(e)
        throw e
    }

    private suspend fun <T> readService(context:Context,mode:DeviceMode,authorize:()->Unit,read:(IProjectDevice)->T):T{
        return readers.read(authorize={
            authorize()
            readTransport {
                if(!brokerReady()){
                    if(Shizuku.getBinder()?.isBinderAlive!=true)throw DeviceDisconnected()
                    error(brokerStatus())
                }
                mode.checkDirectoryUid(Shizuku.getUid())
            }
        },connect={readTransport {Link(context,true).open()}}){link->
            readTransport {
                if(!link.alive())throw DeviceDisconnected()
                mode.checkDirectoryUid(link.service.identity())
                read(link.service).also {if(!link.alive())throw DeviceDisconnected()}
            }
        }
    }

    /** The workspace browser has no effect on the agent's execution policy. */
    suspend fun listDirectory(context:Context,path:String,mode:DeviceMode):String=
        directory(context,path,mode).display()
    suspend fun directory(context:Context,path:String,mode:DeviceMode)=withContext(Dispatchers.IO){
        val settings=context.getSharedPreferences("studio",0)
        listing(context,path,mode){
            check(mode!=DeviceMode.STANDARD && settings.getString(directoryModeKey,null)==mode.name){
                "目录访问方式已改变，请重新打开"
            }
        }
    }
    suspend fun listRoot(context:Context,path:String,session:ToolReviewGate)=withContext(Dispatchers.IO){
        val revision=session.revision
        listing(context,path,DeviceMode.ROOT){
            check(session.access==ExecutionAccess.Full && session.rootVerified && session.revision==revision){
                "当前会话未授权 Root 目录访问"
            }
        }.display()
    }
    private suspend fun listing(context:Context,path:String,mode:DeviceMode,authorize:()->Unit):DirectoryPage =
        DeviceDirectoryProvider(authorize){requested->
            if(mode==DeviceMode.SHIZUKU || rootBroker()){
                readService(context,mode,authorize){it.listRoot(requested)}
            }else{
                check(mode==DeviceMode.ROOT && ProjectCommands.rootUid()=="0"){"请在 Root 管理器中授权 AIDE"}
                currentCoroutineContext().ensureActive()
                authorize()
                ProjectCommands.listRoot(requested,true)
            }
        }.list(path)

    suspend fun verifyRoot(context:Context)=withContext(Dispatchers.IO){
        if(rootBroker())return@withContext readService(context,DeviceMode.ROOT,{}){"已授权 · UID 0 · Shizuku/Sui"}
        check(ProjectCommands.rootUid()=="0") {"Root 管理器未授予 UID 0"}
        "已授权 · UID 0 · su"
    }
    private fun archive(ws:Workspace,file:File,repositoryLogs:Boolean=false):android.content.pm.PackageInfo {
        val release=ws.artifact.canonicalFile.parentFile
        val target=file.canonicalFile
        val currentJob=repositoryLogs && listOfNotNull(ws.repoArtifactDirectory(),ws.repoSignedDirectory()).any {job->
            job.canonicalFile==File(release,job.name) && target.toPath().startsWith(job.canonicalFile.toPath())
        }
        require(target.isFile && (target.parentFile==release || currentJob) && target.extension=="apk"){"请选择本项目的构建产物"}
        val pkg=ws.context.packageManager.getPackageArchiveInfo(file.path,PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("无法读取 APK")
        require(pkg.packageName!=ws.context.packageName && pkg.signingInfo?.apkContentsSigners?.isNotEmpty()==true){"需要已签名的项目 APK"}
        return pkg
    }

    suspend fun install(ws:Workspace,file:File,mode:DeviceMode):String=withContext(Dispatchers.IO){
        val pkg=archive(ws,file)
        val user=ProjectCommands.androidUser(Process.myUid())
        when {
            mode==DeviceMode.SHIZUKU || (mode==DeviceMode.ROOT && rootBroker())->broker(ws.context,mode==DeviceMode.ROOT){service->
                ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use {fd->service.install(fd,fd.statSize,user)}
            }
            mode==DeviceMode.ROOT->file.inputStream().use {ProjectCommands.installApk(it,file.length(),user,true)}
            else->error("请选择系统安装器")
        }
        pkg.packageName
    }
    suspend fun logs(ws:Workspace,file:File,mode:DeviceMode):String=withContext(Dispatchers.IO){
        val pkg=archive(ws,file,repositoryLogs=true)
        val installed=try {ws.context.packageManager.getPackageInfo(pkg.packageName,PackageManager.GET_SIGNING_CERTIFICATES)}
            catch(e:PackageManager.NameNotFoundException){error("请先安装本项目应用")}
        val signers=pkg.signingInfo!!.apkContentsSigners.toSet()
        check(installed.signingInfo?.apkContentsSigners?.toSet()==signers && installed.sharedUserId==null){"已安装应用的签名或 UID 与项目不匹配"}
        val uid=requireNotNull(installed.applicationInfo).uid
        val result=when {
            mode==DeviceMode.SHIZUKU || (mode==DeviceMode.ROOT && rootBroker())->broker(ws.context,mode==DeviceMode.ROOT){it.logs(uid)}
            mode==DeviceMode.ROOT->ProjectCommands.readLogs(uid,Process.myUid(),root=true)
            else->error("请先启用设备增强")
        }
        pkg.packageName+" · UID "+uid+"\n"+result.ifBlank {"暂无运行日志"}
    }
}
