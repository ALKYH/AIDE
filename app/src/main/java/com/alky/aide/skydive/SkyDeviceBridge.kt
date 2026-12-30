package com.alky.aide

import android.os.SystemClock
import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.UUID
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal const val skyStaleFrame="画面已变化，请重新观察"

// A fixed set of operations for a visible, selected window. No command strings cross Binder.
internal val sensitiveLabel=Regex("验证码|支付密码|确认支付|确认转账|付款码|一次性口令|verification code|one.time password|confirm payment",RegexOption.IGNORE_CASE)

/** Half-open bounds in the same coordinate system as the model's frame. */
internal data class SkyArea(val left:Int=0,val top:Int=0,val right:Int=480,val bottom:Int=800) {
    fun contains(x:Int,y:Int)=x in left until right && y in top until bottom
    fun clip(l:Int,t:Int,r:Int,b:Int):SkyArea? {
        val v=SkyArea(maxOf(left,l),maxOf(top,t),minOf(right,r),minOf(bottom,b))
        return v.takeIf {it.left<it.right && it.top<it.bottom}
    }
    // Exclude only genuine window-spanning system bars. Gesture insets are
    // not occlusions. Their underlying application nodes remain actionable.
    fun excludeBar(l:Int,t:Int,r:Int,b:Int,w:Int,h:Int):SkyArea=when {
        l<=0 && r>=w && t==0 && b in 1..h/4 -> copy(top=maxOf(top,(b*800+h-1)/h))
        l<=0 && r>=w && b==h && t in h*3/4 until h -> copy(bottom=minOf(bottom,t*800/h))
        t<=0 && b>=h && l==0 && r in 1..w/4 -> copy(left=maxOf(left,(r*480+w-1)/w))
        t<=0 && b>=h && r==w && l in w*3/4 until w -> copy(right=minOf(right,l*480/w))
        else -> this
    }
}

internal object SkyDeviceRules {
    private val sensitive=Regex("bank|wallet|authenticator|password|keychain|payment|alipay|permissioncontroller|packageinstaller",RegexOption.IGNORE_CASE)
    fun candidate(pkg:String,uid:Int,caller:Int):Boolean =
        uid!=caller && uid%100000 in 10000..19999 && uid/100000==caller/100000 &&
        pkg.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")) &&
        pkg !in setOf("com.alky.aide","moe.shizuku.privileged.api","com.android.settings","com.android.systemui") &&
        !sensitive.containsMatchIn(pkg)

    private fun primary(dump:String)=checkNotNull(VirtualScreenRules.windowSection(dump,0)){"无法确定唯一前台窗口"}
    private fun focused(displays:String,uid:Int):Pair<String,String> {
        val dump=primary(displays)
        val m=Regex("""mCurrentFocus\s*=\s*Window\{(\S+)\s+u(\d+)\s+([^/\s}]+)/[^\n}]+\}""")
            .findAll(dump).singleOrNull() ?: error("无法确定唯一前台窗口")
        val pkg=m.groupValues[3]
        check(m.groupValues[2].toInt()==uid/100000){"不是当前用户的窗口"}
        val activity=dump.lineSequence().singleOrNull {it.contains("mFocusedApp=ActivityRecord")}
        check(activity?.contains(" u"+uid/100000+" "+pkg+"/")==true){"前台应用不一致"}
        return pkg to m.groupValues[1]
    }
    fun foreground(dump:String,caller:Int)=focused(dump,caller).first
    fun focus(dump:String,pkg:String,uid:Int):String {
        val (name,id)=focused(dump,uid)
        check(name==pkg){"目标已离开前台"}
        return id
    }

    data class Geometry(val w:Int,val h:Int,val top:Int,val bottom:Int)
    private data class Box(val l:Int,val t:Int,val r:Int,val b:Int)
    private val rect=Regex("""(?:\[\s*(-?\d+)\s*,\s*(-?\d+)\s*]\s*\[\s*(-?\d+)\s*,\s*(-?\d+)\s*]|Rect\(\s*(-?\d+)\s*,\s*(-?\d+)\s*-\s*(-?\d+)\s*,\s*(-?\d+)\s*\))""")
    private fun box(raw:String):Box? {
        val m=rect.matchAt(raw,0) ?: return null
        val values=m.groupValues.drop(1).filter(String::isNotEmpty).map {it.toIntOrNull() ?: return null}
        return Box(values[0],values[1],values[2],values[3])
    }

    fun geometry(dump:String,window:String,pkg:String,uid:Int):Geometry {
        // Parse only the named WindowState, never an InsetsSource, previous frame or another app.
        val header=Regex("""(?m)^\s*Window #\d+ Window\{"""+Regex.escape(window)+
            """\s+u"""+uid/100000+"""\s+"""+Regex.escape(pkg)+"""/[^\n}]+\}""")
        val start=header.findAll(dump).singleOrNull()?.range?.last ?: error("找不到当前应用窗口")
        val block=dump.substring(start+1).substringBefore("Window #")
        check(Regex("""\bmOwnerUid=$uid\b""").containsMatchIn(block) && Regex("""\bmDisplayId=0\b""").containsMatchIn(block) &&
            block.contains("mWindowingMode=fullscreen") && block.contains("mHasSurface=true") &&
            block.contains("mViewVisibility=0x0") && !block.contains("mObscured=true") &&
            block.contains("mAttrs=") && block.contains("fl=") && !block.contains("SECURE") &&
            !block.contains("HIDE_NON_SYSTEM_OVERLAY_WINDOWS")){"仅支持可见的非安全全屏应用"}
        val rows=block.lines().map(String::trim)
        fun field(pattern:String):Box? {
            val key=Regex(pattern)
            val boxes=rows.mapNotNull {line->
                val match=key.find(line) ?: return@mapNotNull null
                box(line.substring(match.range.last+1)) ?: error("无法解析窗口边界")
            }.distinct()
            check(boxes.size<=1){"窗口边界不一致"}
            return boxes.singleOrNull()
        }
        val frame=field("""^(?:mFrame|frame)\s*=\s*|^Frames:.*?\bframe\s*=\s*""")
        val display=field("""^Frames:.*?\bdisplay\s*=\s*|^mDisplayFrame\s*=\s*""")
        val bounds=field("""^(?:mFullConfiguration=.*?\b)?mBounds\s*=\s*""")
        val visible=frame ?: bounds?.takeIf {it==display}
            ?: error("缺少窗口边界，请切换到正常全屏应用")
        val screen=bounds ?: display ?: visible
        if(display!=null)check(display.l==0 && display.r==screen.r && display.t in 0..visible.t &&
            display.b in visible.b..screen.b){"显示区域与应用窗口不一致"}
        check(screen.l==0 && screen.t==0 && screen.r in 240..8192 && screen.b in 240..8192 &&
            visible.l==0 && visible.r==screen.r && visible.t in 0..screen.b/10 &&
            visible.b in (screen.b-screen.b/10)..screen.b){"窗口不在主屏全屏区域"}
        return Geometry(screen.r,screen.b,(visible.t*800+screen.b-1)/screen.b,visible.b*800/screen.b)
    }

    // Coordinates in image space. A stationary, focused Activity can still be covered by an IME.
    private val imeType=Regex("""\b(?:mType|type)=(?:ITYPE_IME|ime)\b""",RegexOption.IGNORE_CASE)
    fun keyboardTop(displays:String,windows:String,height:Int):Int {
        val sources=primary(displays).lineSequence().filter {
            it.contains(imeType) &&
                it.contains("visible=true",ignoreCase=true)
        }.toList()
        val shown=windows.split("Window #").any {
            !Regex("""\bmDisplayId=[1-9]\d*\b""").containsMatchIn(it) &&
                it.contains("ty=INPUT_METHOD ") && it.contains("mViewVisibility=0x0") &&
                it.contains("isVisible=true") && it.contains("mHasSurface=true")
        }
        if(!shown && sources.isEmpty())return 800
        val top=sources.mapNotNull {
            Regex("""(?:frame|mFrame)=\[0,(\d+)]\[\d+,(\d+)]""").find(it)?.groupValues
                ?.takeIf {m->m[2].toInt()==height}?.get(1)?.toInt()
        }.distinct().singleOrNull()
        check(top!=null && top in 1 until height){"无法确认键盘位置，请先关闭键盘"}
        return (top*800/height-6).coerceAtLeast(0)
    }

    private val barType=Regex("""\b(?:mType|type)=(?:statusBars|navigationBars|ITYPE_STATUS_BAR|ITYPE_NAVIGATION_BAR)\b""",RegexOption.IGNORE_CASE)
    fun visibleArea(displays:String,geo:Geometry,ime:Int):SkyArea {
        var area=SkyArea(top=geo.top,bottom=minOf(geo.bottom,ime))
        var recognized=false
        for(line in primary(displays).lineSequence()){
            if(!barType.containsMatchIn(line))continue
            if(line.contains("visible=false",true)){recognized=true;continue}
            if(!line.contains("visible=true",true))continue
            val bar=box(line.substringAfter("frame=",line.substringAfter("mFrame=",""))) ?: continue
            recognized=true
            area=area.excludeBar(bar.l,bar.t,bar.r,bar.b,geo.w,geo.h)
        }
        // Older dump formats cannot establish which parts belong to the system.
        if(!recognized)area=area.copy(top=maxOf(41,area.top),bottom=minOf(753,area.bottom))
        return area
    }

    private val restricted=Regex("""删除|卸载|格式化|清空|付款|支付|转账|下单|购买|发布|发送|提交|授权|允许|登录|注销|\b(delete|uninstall|erase|pay|purchase|transfer|order now|send|submit|publish|allow|grant|sign in)\b""",RegexOption.IGNORE_CASE)
    fun restrictedTap(controls:String,x:Int,y:Int):Boolean {
        val row=Regex("""\w+ \[(\d+),(\d+),(\d+),(\d+)] (.+)""")
        return controls.lineSequence().any {line->
            val m=row.matchEntire(line)?.groupValues ?: return@any false
            x in m[1].toInt() until m[3].toInt() && y in m[2].toInt() until m[4].toInt() &&
                restricted.containsMatchIn(m[5])
        }
    }
    fun buttonAt(controls:String,x:Int,y:Int):String? {
        val pattern=Regex("""(?:button|link|tab) \[(\d+),(\d+),(\d+),(\d+)] (.+)""")
        return controls.lineSequence().mapNotNull {line->
            val m=pattern.matchEntire(line)?.groupValues ?: return@mapNotNull null
            if(x in m[1].toInt() until m[3].toInt() && y in m[2].toInt() until m[4].toInt())
                m[5].filterNot {it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt()}.take(18)
            else null
        }.singleOrNull()
    }

    private val plainText=Regex("""[\p{IsHan}A-Za-z0-9 .,!?_+@，。！？、：…《》“”（）·-]{1,160}""")
    fun validateText(text:String){
        require(text.length<=160 && plainText.matches(text) && !sensitiveLabel.containsMatchIn(text)){
            "仅支持普通中文、英文、数字和常用标点，最多 160 字符"
        }
    }
    fun input(op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String,width:Int,height:Int,keyboardTop:Int=800):List<String> {
        require(width in 240..8192 && height in 240..8192)
        fun point(a:Int,b:Int):List<String>{
            require(a in 0..479 && b in 0..799){"坐标越界"}
            require(b<keyboardTop){"目标被键盘遮挡，请先返回"}
            return listOf((a*(width-1)/479).toString(),(b*(height-1)/799).toString())
        }
        return listOf("/system/bin/input")+when(op) {
            1 -> listOf("tap")+point(x,y)
            2 -> listOf("swipe")+point(x,y)+point(endX,endY)+"360"
            3 -> {
                validateText(text)
                // Unicode input is exclusively an accessibility node operation.
                if(text.any {it.code>127})return emptyList()
                listOf("text",text.replace(" ","%s"))
            }
            4 -> listOf("keyevent","KEYCODE_BACK")
            else -> error("未知设备操作")
        }
    }
}

internal class SkyDeviceBridge(preferLive:Boolean=true,private val viaSu:Boolean=false) {
    private val treeLock=Any()
    private var useLive=preferLive && !viaSu
    private var reader:SkyLiveTree?=null
    internal val liveConnected get()=synchronized(treeLock){reader!=null}
    private val epoch=java.util.concurrent.atomic.AtomicLong()

    private fun hierarchy(pkg:String,w:Int,h:Int,generation:Long):String {
        val live=synchronized(treeLock) {
            check(!cancelled && generation==epoch.get()){"观察已中断"}
            if(useLive && reader==null){
                reader=SkyLiveTree.connect(pkg)
                if(reader==null)useLive=false
            }
            reader
        }
        if(live!=null)return live.read(pkg,w,h)
        val command=listOf("/system/bin/uiautomator","dump")
        val raw=run(command+listOf("--compressed","/dev/stdout"),10)
        if("<node " in raw || cancelled || generation!=epoch.get())return raw
        return run(command+"/dev/stdout",10)
    }

    private data class Snapshot(val caller:Int,val pkg:String,val uid:Int,val window:String,val w:Int,val h:Int,
        val controls:String,val editor:Boolean,val area:SkyArea,val digest:ByteArray,val id:String=UUID.randomUUID().toString(),val at:Long=SystemClock.elapsedRealtime())
    private val ticket=AtomicReference<Snapshot?>()
    @Volatile private var cancelled=false
    private val executing=AtomicReference<Snapshot?>()
    fun interrupt(){
        epoch.incrementAndGet()
        ticket.set(null)
        executing.set(null)
        synchronized(treeLock){reader?.close();reader=null}
    }
    fun cancel(){cancelled=true;interrupt()}

    private fun run(args:List<String>,timeout:Long=4):String {
        check(!cancelled){"会话已结束"}
        // The su fallback uses the same fixed window/tree/input operations.
        val command=if(viaSu)ProjectCommands.rootCommand(args) else args
        val process=ProcessBuilder(command).redirectErrorStream(true).start()
        val output=FutureTask {
            process.inputStream.bufferedReader().use {reader->
                val out=StringBuilder()
                val buf=CharArray(8192)
                while(true){
                    val n=reader.read(buf)
                    if(n<0)break
                    check(out.length+n<=2_000_000){"窗口信息过大"}
                    out.append(buf,0,n)
                }
                // Timed Process.waitFor polls in coarse intervals on Android. Drain to EOF
                // first and block on the child in this worker, bounded by FutureTask.get.
                check(process.waitFor()==0){"系统未完成设备操作"}
                out.toString()
            }
        }
        Thread(output,"sky-read").apply {isDaemon=true;start()}
        try {
            return output.get(timeout,TimeUnit.SECONDS)
        } catch(e:java.util.concurrent.ExecutionException){
            throw IllegalStateException("系统未完成设备操作",e.cause)
        } catch(e:java.util.concurrent.TimeoutException){
            error("设备操作超时")
        } finally {
            process.destroyForcibly()
            output.cancel(true)
        }
    }
    fun foreground(caller:Int)=SkyDeviceRules.foreground(run(listOf("/system/bin/dumpsys","window","displays")),caller)
    fun window(pkg:String,uid:Int,caller:Int):String {
        require(SkyDeviceRules.candidate(pkg,uid,caller)){"不支持此目标"}
        return SkyDeviceRules.focus(run(listOf("/system/bin/dumpsys","window","displays")),pkg,uid)
    }
    private val space=Regex("\\s+")
    private val number=Regex("""-?\d+""")

    private fun inspect(pkg:String,uid:Int,key:String,caller:Int,generation:Long):Snapshot {
        require(SkyDeviceRules.candidate(pkg,uid,caller))
        val displays=run(listOf("/system/bin/dumpsys","window","displays"))
        check(SkyDeviceRules.focus(displays,pkg,uid)==key){"前台窗口已改变"}
        val windows=run(listOf("/system/bin/dumpsys","window","windows"))
        val geometry=SkyDeviceRules.geometry(windows,key,pkg,uid)
        val (w,h)=geometry
        fun currentArea(dump:String)=SkyDeviceRules.visibleArea(dump,geometry,SkyDeviceRules.keyboardTop(dump,windows,h))
        val area=currentArea(displays)
        val keyboard=area.bottom
        val raw=hierarchy(pkg,w,h,generation)
        check(raw.contains("<hierarchy") && raw.contains("</hierarchy>")){"暂时无法读取控件，请关闭其他自动化工具"}
        val parser=Xml.newPullParser()
        val tree="<hierarchy"+raw.substringAfter("<hierarchy").substringBefore("</hierarchy>")+"</hierarchy>"
        parser.setInput(StringReader(tree))
        val lines=StringBuilder()
        if(keyboard<800)lines.append("Content ends before y=$keyboard.\n")
        var editor=false
        var count=0
        while(parser.next()!=XmlPullParser.END_DOCUMENT){
            if(parser.eventType!=XmlPullParser.START_TAG || parser.name!="node")continue
            fun attr(name:String)=parser.getAttributeValue(null,name).orEmpty()
            check(++count<=1800 && attr("package")==pkg){"页面包含其他应用或过于复杂"}
            check(attr("password")=="false"){"检测到密码控件，已停止"}
            val role=attr("class").substringAfterLast('.')
            val edit=role.contains("EditText") || attr("editable")=="true"
            if(edit && attr("focused")=="true"){
                editor=true
                if(listOf("resource-id","hint","content-desc","text").any {
                    val field=attr(it)
                    field.contains("search",true) || field.contains("搜索") || field.contains("查找")
                })lines.append("Focused search field\n")
            }
            val label=if(edit)"[input]" else attr("text").ifBlank {attr("content-desc")}.take(90).replace(space," ")
            check(!sensitiveLabel.containsMatchIn(label)){"敏感页面，已停止"}
            if(lines.length>7800 || label.isBlank() && attr("clickable")!="true")continue
            val (l,t,r,b)=number.findAll(attr("bounds")).map {it.value.toInt()}.toList().takeIf {it.size==4} ?: continue
            val visible=area.clip(l*480/w,t*800/h,r*480/w,b*800/h) ?: continue
            lines.append(if(attr("clickable")=="true")"button" else role).append(" [")
                .append(visible.left).append(',').append(visible.top).append(',').append(visible.right).append(',').append(visible.bottom)
                .append("] ").append(label).append('\n')
        }
        check(count>0 && run(listOf("/system/bin/dumpsys","window","displays")).let {
            SkyDeviceRules.focus(it,pkg,uid)==key && currentArea(it)==area
        }){"窗口在观察时发生变化"}
        return Snapshot(caller,pkg,uid,key,w,h,lines.toString(),editor,area,MessageDigest.getInstance("SHA-256").digest(tree.toByteArray()))
    }
    fun observe(pkg:String,uid:Int,window:String,caller:Int):String {
        val generation=epoch.get()
        ticket.set(null)
        val f=inspect(pkg,uid,window,caller,generation)
        ticket.set(f)
        if(cancelled || generation!=epoch.get()){
            ticket.compareAndSet(f,null)
            error("观察已中断")
        }
        return JSONObject().put("editor",f.editor).put("live",liveConnected).put("frame",f.id).put("controls",f.controls).put("w",f.w).put("h",f.h).put("appTop",f.area.top).put("keyboardTop",f.area.bottom)
            .put("appLeft",f.area.left).put("appRight",f.area.right).toString()
    }
    fun act(id:String,op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String,caller:Int){
        val generation=epoch.get()
        val f=ticket.get()
        check(f!=null && f.caller==caller && f.id==id && !cancelled){"操作凭据已失效"}
        if(op==1 || op==2)require(f.area.contains(x,y) && (op!=2 || f.area.contains(endX,endY))){"操作超出应用边界"}
        val args=SkyDeviceRules.input(op,x,y,endX,endY,text,f.w,f.h,f.area.bottom)
        check(executing.compareAndSet(null,f)){"已有动作正在执行"}
        try {
            check(ticket.compareAndSet(f,null)){"动作已中断"}
            val live=inspect(f.pkg,f.uid,f.window,caller,generation)
            check(f.w==live.w && f.h==live.h && f.area==live.area &&
                f.digest.contentEquals(live.digest) && f.editor==live.editor &&
                SystemClock.elapsedRealtime()-f.at in 0..60000){skyStaleFrame}
            if(op==3)check(live.editor){"请先聚焦普通文本输入框"}
            if(op==1)check(!SkyDeviceRules.restrictedTap(live.controls,x,y)){"请手动处理敏感操作"}
            check(window(f.pkg,f.uid,caller)==f.window){"前台应用已变化"}
            val events=synchronized(treeLock){reader}
            fun dispatch(){
                check(!cancelled && generation==epoch.get() && executing.compareAndSet(f,null)){"动作已中断"}
                if(op==3 && events!=null)events.insert(f.pkg,text)
                else {
                    check(args.isNotEmpty()){"中文输入需要实时控件通道或无障碍服务"}
                    check(run(args).isBlank()){"系统未确认设备操作"}
                }
            }
            if(events!=null)events.dispatch(op,::dispatch)
            else {dispatch();Thread.sleep(175)}
        } finally {executing.compareAndSet(f,null)}
    }
}
