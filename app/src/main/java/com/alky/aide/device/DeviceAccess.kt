package com.alky.aide

import android.content.*
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
    internal suspend fun <T> broker(context:Context,rootRequired:Boolean=false,action:suspend (IProjectDevice)->T):T=serviceLock.withLock {
        check(brokerReady()){brokerStatus()}
        val args=Shizuku.UserServiceArgs(ComponentName(context,ProjectDeviceService::class.java))
            .processNameSuffix("project_device").daemon(false).version(8)
        var connection:ServiceConnection?=null
        try {
            val binder=withContext(Dispatchers.Main.immediate) {
                withTimeoutOrNull(15000) {suspendCancellableCoroutine<IBinder>{wait->
                    val conn=object:ServiceConnection {
                        override fun onServiceConnected(name:ComponentName?,binder:IBinder?){
                            if(wait.isActive){
                                if(binder?.pingBinder()==true)wait.resume(binder)
                                else wait.resumeWithException(IllegalStateException("设备服务未就绪"))
                            }
                        }
                        override fun onServiceDisconnected(name:ComponentName?){
                            if(wait.isActive)wait.resumeWithException(IllegalStateException("设备服务已断开"))
                        }
                    }
                    connection=conn
                    Shizuku.bindUserService(args,conn)
                }} ?: error("连接设备服务超时")
            }
            withContext(Dispatchers.IO){
                val service=IProjectDevice.Stub.asInterface(binder)
                check(!rootRequired || service.identity()==0){"服务身份已改变，请重新检测 Root"}
                action(service)
            }
        } finally {
            withContext(NonCancellable+Dispatchers.Main.immediate){connection?.let {runCatching {Shizuku.unbindUserService(args,it,true)}}}
        }
    }

    /** The workspace browser has no effect on the agent's execution policy. */
    suspend fun listDirectory(context:Context,path:String,mode:DeviceMode)=withContext(Dispatchers.IO){
        val settings=context.getSharedPreferences("studio",0)
        check(mode!=DeviceMode.STANDARD && settings.getString(directoryModeKey,null)==mode.name){
            "目录访问方式已改变，请重新打开"
        }
        if(mode==DeviceMode.SHIZUKU){
            check(brokerReady()){"请在设置 → 工作区目录中授权 Shizuku。若服务刚重启，请重新打开 AIDE。"}
            broker(context){service->
                mode.checkDirectoryUid(service.identity())
                service.listRoot(path)
            }
        }else rootListing(context,path)
    }
    suspend fun listRoot(context:Context,path:String,session:ToolReviewGate)=withContext(Dispatchers.IO){
        check(session.access==ExecutionAccess.Full && session.rootVerified){"当前会话未授权 Root 目录访问"}
        rootListing(context,path)
    }
    private suspend fun rootListing(context:Context,path:String):String{
        if(rootBroker())return broker(context,true){it.listRoot(path)}
        check(ProjectCommands.rootUid()=="0"){"请在 Root 管理器中授权 AIDE"}
        return ProjectCommands.listRoot(path,true)
    }
    suspend fun verifyRoot(context:Context)=withContext(Dispatchers.IO){
        if(rootBroker())return@withContext broker(context,true){"已授权 · UID "+it.identity()+" · Shizuku/Sui"}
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
