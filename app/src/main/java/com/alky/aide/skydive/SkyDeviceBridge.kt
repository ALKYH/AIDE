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

// A fixed set of operations for a visible, selected window. No command strings cross Binder.
internal object SkyDeviceRules {
    private val sensitive=Regex("bank|wallet|authenticator|password|keychain|payment|alipay|permissioncontroller|packageinstaller",RegexOption.IGNORE_CASE)
    fun candidate(pkg:String,uid:Int,caller:Int):Boolean =
        uid!=caller && uid%100000 in 10000..19999 && uid/100000==caller/100000 &&
        pkg.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")) &&
        pkg !in setOf("com.alky.aide","moe.shizuku.privileged.api","com.tencent.mm","com.android.settings") &&
        !sensitive.containsMatchIn(pkg)

    fun focus(dump:String,pkg:String,uid:Int):String {
        val windows=Regex("""mCurrentFocus=Window\{([^\s]+) u(\d+) ([^/\s}]+)/[^\n}]+\}""").findAll(dump).toList()
        val m=windows.singleOrNull() ?: error("无法确定唯一前台窗口")
        check(m.groupValues[2].toInt()==uid/100000 && m.groupValues[3]==pkg){"目标已离开前台"}
        check(dump.lineSequence().filter {it.contains("mFocusedApp=ActivityRecord")}.singleOrNull()?.contains(" $pkg/")==true){"前台应用不一致"}
        return m.groupValues[1]
    }

    fun bounds(dump:String,window:String,pkg:String,uid:Int):Pair<Int,Int> {
        val block=dump.substringAfter("Window{$window u"+uid/100000+" $pkg/","").substringBefore("Window #")
        check(block.contains("mOwnerUid=$uid ") && block.contains("mDisplayId=0 ") &&
            block.contains("mWindowingMode=fullscreen") && block.contains("mHasSurface=true") &&
            block.contains("mViewVisibility=0x0") && !block.contains("mObscured=true") &&
            block.contains("mAttrs=") && block.contains("fl=") && !block.contains("SECURE") &&
            !block.contains("HIDE_NON_SYSTEM_OVERLAY_WINDOWS")){"仅支持可见的非安全全屏应用"}
        val m=Regex("""mFrame=\[0,0]\[(\d+),(\d+)]""").find(block) ?: error("窗口尺寸不可用")
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    // Coordinates in image space. A stationary, focused Activity can still be covered by an IME.
    fun keyboardTop(displays:String,windows:String,height:Int):Int {
        val sources=displays.lineSequence().filter {
            it.contains(Regex("""\b(?:mType|type)=(?:ITYPE_IME|ime)\b""",RegexOption.IGNORE_CASE)) &&
                it.contains("visible=true",ignoreCase=true)
        }.toList()
        val shown=windows.split("Window #").any {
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

    fun buttonAt(controls:String,x:Int,y:Int):String? {
        val pattern=Regex("""button \[(\d+),(\d+),(\d+),(\d+)] (.+)""")
        return controls.lineSequence().mapNotNull {line->
            val m=pattern.matchEntire(line)?.groupValues ?: return@mapNotNull null
            if(x in m[1].toInt() until m[3].toInt() && y in m[2].toInt() until m[4].toInt())
                m[5].filterNot {it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt()}.take(18)
            else null
        }.singleOrNull()
    }

    fun input(op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String,width:Int,height:Int,keyboardTop:Int=800):List<String> {
        require(width in 240..8192 && height in 240..8192)
        fun point(a:Int,b:Int):List<String>{
            require(a in 0..479 && b in 0..799){"坐标越界"}
            require(b in 41..752 && a in 5..474){"不允许操作系统边缘"}
            require(b<keyboardTop){"目标被键盘遮挡，请先返回"}
            return listOf((a*(width-1)/479).toString(),(b*(height-1)/799).toString())
        }
        return listOf("/system/bin/input")+when(op) {
            1 -> listOf("tap")+point(x,y)
            2 -> listOf("swipe")+point(x,y)+point(endX,endY)+"360"
            3 -> {
                require(text.matches(Regex("[A-Za-z0-9 .,!?_+@-]{1,160}"))){"设备模式仅支持普通英文、数字、空格和常用标点，最多 160 字符"}
                listOf("text",text.replace(" ","%s"))
            }
            4 -> listOf("keyevent","KEYCODE_BACK")
            else -> error("未知设备操作")
        }
    }
}

internal class SkyDeviceBridge {
    private data class Snapshot(val caller:Int,val pkg:String,val uid:Int,val window:String,val w:Int,val h:Int,
        val controls:String,val editor:Boolean,val keyboardTop:Int,val digest:ByteArray,val id:String=UUID.randomUUID().toString(),val at:Long=SystemClock.elapsedRealtime())
    private val ticket=AtomicReference<Snapshot?>()
    @Volatile private var cancelled=false
    fun cancel(){cancelled=true;ticket.set(null)}

    private fun run(args:List<String>,timeout:Long=4):String {
        check(!cancelled){"会话已结束"}
        val process=ProcessBuilder(args).redirectErrorStream(true).start()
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
                out.toString()
            }
        }
        Thread(output,"sky-read").apply {isDaemon=true;start()}
        try {
            check(process.waitFor(timeout,TimeUnit.SECONDS) && process.exitValue()==0){"系统未完成设备操作"}
            return output.get(1,TimeUnit.SECONDS)
        } finally {process.destroyForcibly()}
    }
    fun window(pkg:String,uid:Int,caller:Int):String {
        require(SkyDeviceRules.candidate(pkg,uid,caller)){"不支持此目标"}
        return SkyDeviceRules.focus(run(listOf("/system/bin/dumpsys","window","displays")),pkg,uid)
    }
    private fun inspect(pkg:String,uid:Int,key:String,caller:Int):Snapshot {
        require(SkyDeviceRules.candidate(pkg,uid,caller))
        val displays=run(listOf("/system/bin/dumpsys","window","displays"))
        check(SkyDeviceRules.focus(displays,pkg,uid)==key){"前台窗口已改变"}
        val windows=run(listOf("/system/bin/dumpsys","window","windows"))
        val (w,h)=SkyDeviceRules.bounds(windows,key,pkg,uid)
        val keyboard=SkyDeviceRules.keyboardTop(displays,windows,h)
        val raw=run(listOf("/system/bin/uiautomator","dump","--compressed","/dev/stdout"),10)
        check(raw.contains("<hierarchy") && raw.contains("</hierarchy>")){"暂时无法读取控件，请关闭其他自动化工具"}
        val parser=Xml.newPullParser()
        val tree="<hierarchy"+raw.substringAfter("<hierarchy").substringBefore("</hierarchy>")+"</hierarchy>"
        parser.setInput(StringReader(tree))
        val lines=StringBuilder()
        if(keyboard<800)lines.append("Keyboard covers y >= $keyboard. Use Back to dismiss.\n")
        var editor=false
        var count=0
        while(parser.next()!=XmlPullParser.END_DOCUMENT){
            if(parser.eventType!=XmlPullParser.START_TAG || parser.name!="node")continue
            fun attr(name:String)=parser.getAttributeValue(null,name).orEmpty()
            check(++count<=1800 && attr("package")==pkg){"页面包含其他应用或过于复杂"}
            check(attr("password")=="false"){"检测到密码控件，已停止"}
            val role=attr("class").substringAfterLast('.')
            val edit=role.contains("EditText")
            if(edit && attr("focused")=="true")editor=true
            val label=if(edit)"[input]" else attr("text").ifBlank {attr("content-desc")}.take(90).replace(Regex("\\s+")," ")
            check(!Regex("验证码|支付密码|一次性口令|verification code|one.time password",RegexOption.IGNORE_CASE).containsMatchIn(label)){"敏感页面，已停止"}
            if(lines.length>7800 || label.isBlank() && attr("clickable")!="true")continue
            val (l,t,r,b)=Regex("""\d+""").findAll(attr("bounds")).map {it.value.toInt()}.toList().takeIf {it.size==4} ?: continue
            if(r<=l || b<=t || r>w || b>h || b*800/h>keyboard)continue
            lines.append(if(attr("clickable")=="true")"button" else role).append(" [")
                .append(l*480/w).append(',').append(t*800/h).append(',').append(r*480/w).append(',').append(b*800/h)
                .append("] ").append(label).append('\n')
        }
        check(count>0 && run(listOf("/system/bin/dumpsys","window","displays")).let {
            SkyDeviceRules.focus(it,pkg,uid)==key && SkyDeviceRules.keyboardTop(it,windows,h)==keyboard
        }){"窗口在观察时发生变化"}
        return Snapshot(caller,pkg,uid,key,w,h,lines.toString(),editor,keyboard,MessageDigest.getInstance("SHA-256").digest(tree.toByteArray()))
    }
    fun observe(pkg:String,uid:Int,window:String,caller:Int):String {
        ticket.set(null)
        val f=inspect(pkg,uid,window,caller)
        ticket.set(f)
        return JSONObject().put("frame",f.id).put("controls",f.controls).put("w",f.w).put("h",f.h).put("keyboardTop",f.keyboardTop).toString()
    }
    fun act(id:String,op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String,caller:Int){
        val f=ticket.getAndSet(null)
        check(f!=null && f.caller==caller && f.id==id && !cancelled){"操作凭据已失效"}
        val args=SkyDeviceRules.input(op,x,y,endX,endY,text,f.w,f.h,f.keyboardTop)
        val live=inspect(f.pkg,f.uid,f.window,caller)
        check(f.w==live.w && f.h==live.h && f.keyboardTop==live.keyboardTop && f.digest.contentEquals(live.digest) && f.editor==live.editor &&
            SystemClock.elapsedRealtime()-f.at in 0..60000){"画面已变化，请重新观察"}
        if(op==3)check(live.editor){"请先聚焦普通文本输入框"}
        check(!cancelled && window(f.pkg,f.uid,caller)==f.window){"前台应用已变化"}
        check(run(args).isBlank()){"系统未确认设备操作"}
    }
}
