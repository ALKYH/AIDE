package com.alky.aide

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

private const val width=720
private const val height=1280
private const val maxTasks=400
private val noFrame=ByteArray(0)

/** Runs inside the authorized broker, never in AIDE's UI process. No projection,
 * no secure content, no lock-screen override, no public display and no mirroring. */
internal class VirtualScreenEngine(private val context:Context,private val caller:Int):Closeable {
    private val pm=context.packageManager
    private val manager=context.getSystemService(ActivityManager::class.java)
    private val displays=context.getSystemService(DisplayManager::class.java)
    private val power=context.getSystemService(PowerManager::class.java)
    private val lock=context.getSystemService(KeyguardManager::class.java)
    private val taskDisplay=Class.forName("android.app.TaskInfo").getField("displayId")
    private val approved=mutableMapOf<String,Int>()
    private val outside=mutableMapOf<Int,Int>()
    private val frames:ScreenFrames
    private val vd:VirtualDisplay
    val id:Int
    private val input:VirtualScreenInput
    private val policy:PrivateDisplayPolicy
    private var stopped=false
    private var closed=false
    private var changedAt=0L
    private var lastInput=0L
    private var previewWindow=""

    init {
        check(caller in 10000..19999 && pm.getPackageUid("com.alky.aide",0)==caller){"请在主用户中使用 AIDE 虚拟屏幕"}
        unlocked()
        val flags=listOf("SUPPORTS_TOUCH","DESTROY_CONTENT_ON_REMOVAL","TRUSTED","OWN_FOCUS","STEAL_TOP_FOCUS_DISABLED")
            .fold(DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY){bits,name->
                bits or DisplayManager::class.java.getField("VIRTUAL_DISPLAY_FLAG_"+name).getInt(null)
            }
        frames=ScreenFrames()
        try {
            vd=checkNotNull(displays.createVirtualDisplay("AIDE phone-use",width,height,320,frames.reader.surface,flags)){
                "无法建立虚拟屏幕"
            }
            try {
                val screen=vd.display
                id=screen.displayId
                // Verify effective flags, since some vendors ignore unsupported options.
                val required=listOf("TRUSTED","OWN_FOCUS","STEAL_TOP_FOCUS_DISABLED").fold(Display.FLAG_PRIVATE){bits,name->
                    bits or Display::class.java.getField("FLAG_"+name).getInt(null)
                }
                check(id>0 && screen.flags and required==required && screen.flags and Display.FLAG_SECURE==0){
                    "设备无法提供独立焦点，已停止虚拟屏幕"
                }
                policy=PrivateDisplayPolicy.open(screen)
                input=VirtualScreenInput(id)
                snapshot()
            }catch(e:Throwable){vd.release();throw e}
        }catch(e:Throwable){frames.close();throw e}
    }

    private fun unlocked(){
        check(!stopped && power.isInteractive && !lock.isKeyguardLocked && !lock.isDeviceLocked){"请解锁手机后再使用虚拟屏幕"}
    }

    private data class Task(val id:Int,val display:Int,val top:String?,val packages:Set<String>)

    @Suppress("DEPRECATION")
    private fun tasks():List<Task>{
        val current=manager.getRunningTasks(maxTasks)
        check(current.size<maxTasks){"系统任务过多，无法确认屏幕隔离"}
        return current.map {task->
            Task(task.taskId,taskDisplay.getInt(task),task.topActivity?.packageName,
                setOfNotNull(task.baseActivity?.packageName,task.topActivity?.packageName,
                    task.origActivity?.packageName,task.baseIntent?.component?.packageName,task.baseIntent?.getPackage()))
        }
    }

    // Keep no copy of other apps' intents, labels, window text or captures.
    // Detect an existing task that the OS relocated despite MULTIPLE_TASK.
    private fun rejectMovedTasks(current:List<Task>){
        val moved=current.filter {it.display==id && outside.containsKey(it.id)}
        if(moved.isEmpty())return
        stopped=true
        for(task in moved)runCatching {
            val original=outside.getValue(task.id)
            check(original==Display.DEFAULT_DISPLAY)
            val atm=Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
            Class.forName("android.app.IActivityTaskManager")
                .getMethod("moveRootTaskToDisplay",Integer.TYPE,Integer.TYPE).invoke(atm,task.id,original)
        }
        error("系统复用了其他屏幕的任务，已停止虚拟屏幕")
    }

    private fun snapshot():List<Task>{
        unlocked()
        check(id>0 && vd.display.isValid && vd.display.displayId==id){"虚拟屏幕已断开"}
        policy.verify()
        val current=tasks()
        check(current.any {it.display==0 && it.top!=null}){"无法核验主屏任务，已停止操作"}
        rejectMovedTasks(current)
        current.filter {it.display!=id}.forEach {outside[it.id]=it.display}
        return current
    }

    private fun target(pkg:String,uid:Int){
        check(pkg.length in 1..240 && SkyDeviceRules.candidate(pkg,uid,caller) && pm.getPackageUid(pkg,0)==uid){
            "此应用不允许在虚拟屏幕中操作"
        }
    }

    // RunningTaskInfo only describes the top and base activity. On launch, also
    // inspect the middle of back stacks. Never forward the dump to the caller.
    private fun launch(pkg:String,uid:Int){
        val intent=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        val resolved=pm.resolveActivity(intent,0)?.activityInfo ?: error("未找到应用入口")
        check(resolved.enabled && resolved.exported && resolved.packageName==pkg && resolved.applicationInfo.uid==uid){
            "应用启动入口不匹配"
        }
        val launcher=android.content.ComponentName(pkg,resolved.name)
        val home=pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),PackageManager.MATCH_DEFAULT_ONLY)
        check(home?.activityInfo?.packageName!=pkg){"不在副屏启动系统桌面"}
        val dump=command("/system/bin/dumpsys","activity","activities")
        check(VirtualScreenRules.available(dump,id,pkg)){"目标已有其他屏幕任务或无法确认隔离，请先关闭该任务"}
        val fresh=snapshot()
        check(fresh.none {it.display!=id && pkg in it.packages}){"目标应用正在其他屏幕使用"}
        val existing=fresh.firstOrNull {it.display==id && pkg in it.packages}
        approved.remove(pkg)
        if(fresh.firstOrNull {it.display==id}?.top==pkg){
            verifyLaunch(pkg,uid)
            return
        }
        changedAt=SystemClock.elapsedRealtime()
        previewWindow=""
        // Suppress task cards and private screen thumbnails in system recents.
        val flags=Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
            (if(existing==null)Intent.FLAG_ACTIVITY_MULTIPLE_TASK else 0)
        val result=command("/system/bin/cmd","activity","start","--user","0","--display",id.toString(),
            "-f","0x"+flags.toString(16),"-a",Intent.ACTION_MAIN,"-c",Intent.CATEGORY_LAUNCHER,"-n",launcher.flattenToString())
        check(!result.contains("Error",true) && !result.contains("Exception")){"系统拒绝副屏启动"}
        verifyLaunch(pkg,uid)
    }

    // A successful ActivityManager result can also mean a reused or redirected
    // task. Wait for two consistent snapshots of the actual secondary task.
    private fun verifyLaunch(pkg:String,uid:Int){
        val deadline=SystemClock.elapsedRealtime()+3000
        var previous:Int?=null
        do {
            val all=snapshot()
            if(all.any {it.display!=id && pkg in it.packages}){
                stopped=true
                error("目标已在其他屏幕打开，副屏操作已停止")
            }
            val found=all.firstOrNull {it.display==id}?.takeIf {it.top==pkg}?.id
            if(found!=null && found==previous){
                target(pkg,uid)
                approved[pkg]=uid
                return
            }
            previous=found
            SystemClock.sleep(60)
        }while(SystemClock.elapsedRealtime()<deadline)
        error("目标未在虚拟屏幕中稳定打开，请检查应用跳转或授权提示")
    }

    @Synchronized fun call(op:Int,pkg:String,uid:Int,x:Int,y:Int,endX:Int,endY:Int):ByteArray {
        require(op in listOf(1,2,4,vdLaunch,vdPreview,vdConfirm))
        target(pkg,uid)
        val current=snapshot()
        if(op==vdLaunch){
            launch(pkg,uid)
            return noFrame
        }
        val foreground=current.firstOrNull {it.display==id}
        if(foreground?.top!=pkg || current.any {it.display!=id && pkg in it.packages}){
            changedAt=SystemClock.elapsedRealtime()
            if(op==vdPreview)return noFrame
            error("虚拟屏幕窗口不匹配或应用正在其他屏幕使用")
        }
        if(op==vdConfirm){
            approved[pkg]=uid
            return noFrame
        }
        check(approved[pkg]==uid){"未确认目标应用"}
        if(op==vdPreview){
            if(!frames.available())return noFrame
            val window=VirtualScreenRules.focus(command("/system/bin/dumpsys","window","displays"),id,pkg)
            if(window.isEmpty()){
                changedAt=SystemClock.elapsedRealtime()
                return noFrame
            }
            // An ignored tap on a static surface may never generate another
            // frame. Reuse the verified frame only within the same window.
            if(previewWindow!=window){
                changedAt=maxOf(changedAt,lastInput)
                previewWindow=window
            }
            val data=frames.jpeg(changedAt)
            val still=snapshot().firstOrNull {it.display==id}
            return if(still?.id==foreground.id && still.top==pkg)data else noFrame
        }
        lastInput=SystemClock.elapsedRealtime()
        input.send(uid,op,x,y,endX,endY)
        return noFrame
    }

    private fun command(vararg args:String):String {
        val p=ProcessBuilder(*args).redirectErrorStream(true).start()
        try {
            p.outputStream.close()
            val reader=FutureTask {
                p.inputStream.bufferedReader().use {source->
                    val text=StringBuilder()
                    val buf=CharArray(8192)
                    while(true){
                        val n=source.read(buf)
                        if(n<0)break
                        if(text.length+n>4*1024*1024)error("无法核验全部窗口")
                        text.append(buf,0,n)
                    }
                    text.toString()
                }
            }
            Thread(reader,"phone-display-check").apply {isDaemon=true;start()}
            check(p.waitFor(4,TimeUnit.SECONDS) && p.exitValue()==0){"无法核验虚拟屏幕"}
            return reader.get(1,TimeUnit.SECONDS)
        }finally {p.destroyForcibly()}
    }

    @Synchronized override fun close(){
        if(closed)return
        closed=true
        stopped=true
        approved.clear()
        // No force-stop, package kill, global IME reset or broad removeTask.
        // DESTROY_CONTENT_ON_REMOVAL is scoped to this specific display token.
        // Let WM remove its private IME policy together with the display.
        try {
            if(vd.display.isValid)runCatching {rejectMovedTasks(tasks())}
        } finally {
            try {vd.release()}finally {frames.close()}
        }
        val deadline=SystemClock.elapsedRealtime()+700
        do {
            if(runCatching {tasks().none {it.display==id} && displays.getDisplay(id)==null}.getOrDefault(false))return
            SystemClock.sleep(35)
        }while(SystemClock.elapsedRealtime()<deadline)
        android.util.Log.w("AideVirtualScreen","系统尚未确认虚拟屏幕与任务退出")
    }
}

/** The policy is attached to this private virtual display only. Never change the
 * user's selected IME or any global setting, not even briefly during teardown. */
private class PrivateDisplayPolicy private constructor(private val display:Display){
    private val id=display.displayId
    private val api=Class.forName("android.view.IWindowManager")
    private val manager=Class.forName("android.view.WindowManagerGlobal")
        .getMethod("getWindowManagerService").invoke(null)
    private val query=api.getMethod("getDisplayImePolicy",Integer.TYPE)
    private val hide=android.view.WindowManager::class.java.getField("DISPLAY_IME_POLICY_HIDE").getInt(null)

    private fun owned(){
        check(id>0 && display.displayId==id && display.isValid && display.flags and Display.FLAG_PRIVATE!=0){
            "虚拟屏幕已失效"
        }
    }

    private fun configure(){
        owned()
        api.getMethod("setDisplayImePolicy",Integer.TYPE,Integer.TYPE).invoke(manager,id,hide)
        // The WM display cache may be published asynchronously.
        val until=SystemClock.elapsedRealtime()+700
        while(query.invoke(manager,id)!=hide && SystemClock.elapsedRealtime()<until)SystemClock.sleep(25)
        verify()
    }
    fun verify(){
        owned()
        check(query.invoke(manager,id)==hide){"副屏输入法隔离已失效，操作已停止"}
    }

    companion object {
        fun open(display:Display):PrivateDisplayPolicy {
            try {return PrivateDisplayPolicy(display).also {it.configure()}}
            catch(e:Exception){
                throw IllegalStateException("无法确认副屏输入法隔离，已停止启动。请检查系统版本与 Shizuku 或 Root 权限",e)
            }
        }
    }
}

internal object VirtualScreenRules {
    private val header=Regex("""(?m)^[ \t]*Display #(\d+)\s+\(activities from top to bottom\):""")
    private val display=Regex("""(?m)^[ \t]*Display:[ \t]*mDisplayId[ \t]*=[ \t]*(\d+)\b""")
    private val focus=Regex("""(?m)^[ \t]*mCurrentFocus=Window\{(\S+)\s+u0\s+([^/\s}]+)/[^\n}]+\}""")
    private val activity=Regex("""(?:ActivityRecord\{\S+\s+u\d+ |(?:realActivity|origActivity|cmp)=)([\w.]+)/""")

    fun available(dump:String,id:Int,pkg:String):Boolean {
        val sections=header.findAll(dump).toList()
        if(id<=0 || sections.none {it.groupValues[1]=="0"} || dump.contains("DUMP TIMEOUT"))return false
        for((index,section) in sections.withIndex()){
            if(section.groupValues[1]==id.toString())continue
            val block=dump.substring(section.range.last+1,sections.getOrNull(index+1)?.range?.first ?: dump.length)
            if(activity.findAll(block).any {it.groupValues[1]==pkg})return false
        }
        return true
    }

    // WindowManager reports one focus per display, including cast and private screens.
    fun windowSection(dump:String,id:Int):String? {
        if("DUMP TIMEOUT" in dump)return null
        val sections=display.findAll(dump).toList()
        if(sections.isEmpty())return dump.takeIf {id==0 && "mDisplayId" !in dump}
        val index=sections.indices.singleOrNull {sections[it].groupValues[1]==id.toString()} ?: return null
        return dump.substring(sections[index].range.last+1,sections.getOrNull(index+1)?.range?.first ?: dump.length)
    }

    fun focus(dump:String,id:Int,pkg:String):String {
        if(id<=0)return ""
        val block=windowSection(dump,id) ?: return ""
        val win=focus.findAll(block).singleOrNull() ?: return ""
        return if(win.groupValues[2]==pkg)pkg+"/"+win.groupValues[1] else ""
    }
}

/** Keep one native buffer, no full-size bitmap queue and no video encoder. */
private class ScreenFrames:Closeable {
    val reader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,3)
    private val thread=HandlerThread("phone-display-frames").apply {start()}
    private var latest:Image?=null
    private var stamp=0L
    private var last=0L
    private var closed=false
    private var cached:ByteArray?=null
    private var staging:Bitmap?=null
    private var thumbnail:Bitmap?=null
    private val sourceBounds=android.graphics.Rect(0,0,width,height)
    private val destBounds=android.graphics.Rect(0,0,width/2,height/2)
    private val paint=android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    init {
        reader.setOnImageAvailableListener({source->
            synchronized(this){
                if(!closed){
                    val next=source.acquireLatestImage()
                    if(next!=null){
                        latest?.close()
                        latest=next
                        cached=null
                        stamp=SystemClock.elapsedRealtime()
                    }
                }
            }
        },Handler(thread.looper))
    }
    fun available():Boolean {
        val now=SystemClock.elapsedRealtime()
        if(now-last<86)return false
        last=now
        return true
    }
    @Synchronized fun jpeg(after:Long):ByteArray {
        val image=latest ?: return noFrame
        if(stamp<after)return noFrame
        cached?.let {return it}
        val plane=image.planes.first()
        val stride=plane.rowStride
        check(plane.pixelStride==4 && stride in width*4..width*8 && stride%4==0)
        val buffer=plane.buffer.apply {rewind()}
        val padded=buffer.remaining()>=height*stride
        val row=if(padded)stride/4 else width
        val full=staging?.takeIf {it.width==row} ?: run {
            staging?.recycle()
            Bitmap.createBitmap(row,height,Bitmap.Config.ARGB_8888).also {staging=it}
        }
        if(padded)full.copyPixelsFromBuffer(buffer)
        else {
            // Some readers do not map the final row padding.
            val packed=java.nio.ByteBuffer.allocate(width*4*height)
            for(i in 0 until height){
                buffer.limit(i*stride+width*4)
                buffer.position(i*stride)
                packed.put(buffer)
            }
            full.copyPixelsFromBuffer(packed.apply {rewind()})
        }
        val small=thumbnail ?: Bitmap.createBitmap(width/2,height/2,Bitmap.Config.ARGB_8888).also {thumbnail=it}
        android.graphics.Canvas(small).drawBitmap(full,sourceBounds,destBounds,paint)
        val bytes=ByteArrayOutputStream()
        check(small.compress(Bitmap.CompressFormat.JPEG,70,bytes))
        return if(bytes.size()<=vdMaxFrame)bytes.toByteArray().also {cached=it} else noFrame
    }
    @Synchronized override fun close(){
        closed=true
        reader.setOnImageAvailableListener(null,null)
        latest?.close()
        cached=null
        thumbnail?.recycle()
        staging?.recycle()
        reader.close()
        thread.quitSafely()
        if(Thread.currentThread()!==thread)runCatching {thread.join(180)}
    }
}
