package com.alky.aide

import android.graphics.BitmapFactory
import android.util.Base64
import kotlin.math.abs

/** Local proposal only. The caller must still obtain permission, re-check the
 * window and consume a single-use ticket before dispatching a gesture. */
internal object SkyCanvas {
    private const val width=480
    private const val height=800
    private enum class Shape(val label:String) { Circle("空心圆"), Box("空心方框"), Rectangle("空心矩形"), Any("空心图形") }
    internal data class Target internal constructor(val x:Int,val y:Int,val label:String,
        internal val ticket:String,internal val span:Int)

    private val quoted=Regex("""(?:「[^」]*」|『[^』]*』|“[^”]*”|"[^"]*")""")
    private val sentence=Regex("""[。！？;；.!?\n]""")
    private val context=Regex("""画布|画板|绘图|画图|绘画|\b(?:draw|drawing|canvas|sketch)\b""")
    private val center=Regex("""中心|中间|正中|圆心|\b(?:cent(?:er|re)|middle)\b""")
    private val dot=Regex("""(?:画|标|加|留|打|点)(?:上|出|下)?(?:一?个|一颗|一粒|一)小?(?:圆)?点|点一下|点一次|点击|点按|\b(?:tap|click|(?:draw|put|place|add) (?:a|one) (?:small )?dot)\b""")
    private val denied=Regex("""不要|别|禁止|如果|怎么|如何|教程|多次|两次|双击|长按|拖动|涂满|填充|删除|清空|保存|取消|提交|发布|发送|授权|付款|\b(?:no|not|don't|double|twice|hold|drag|fill|delete|clear|save|submit|pay|how|if)\b""")
    // This action uses the current pen and cannot choose another colour, tool
    // or size. Leave those tasks to planning rather than partially applying them.
    private val style=Regex("""[黑白红橙黄绿青蓝紫粉灰棕彩]色|颜色|粗细|像素|#[0-9a-f]{3,8}|\b(?:colou?r|red|orange|yellow|green|blue|purple|black|white|pixels?)\b""")
    private val shapes=Regex("""圆形|圆圈|圆环|空心圆|圆心|正方形|方框|方形|长方形|矩形|图形|\b(?:circle|ring|square|box|rectangle|shape)\b""")
    private val drawingTool=Regex("""画笔|铅笔|笔刷|橡皮|吸管|取色器|油漆桶|填色桶|\b(?:brush|pencil|eraser|eyedropper|paint bucket|bucket fill|color picker)\b""",RegexOption.IGNORE_CASE)
    private val secondary=Regex("""更改颜色|颜色|画布|撤销|重做|调色|\b(?:colou?r|palette|canvas|undo|redo)\b""",RegexOption.IGNORE_CASE)
    private val row=Regex("""(\w+) \[(\d+),(\d+),(\d+),(\d+)](?: (.*))?""")

    private fun shape(task:String):Shape? {
        if(task.length !in 2..1200)return null
        val scope=quoted.replace(task.lowercase()," ")
        val clause=sentence.split(scope).singleOrNull {
            context.containsMatchIn(it) && center.containsMatchIn(it) && dot.containsMatchIn(it)
        } ?: return null
        if(denied.containsMatchIn(clause) || style.containsMatchIn(clause) || dot.findAll(clause).count()!=1)return null
        return shapes.findAll(clause).map {match->when(match.value){
            "圆形","圆圈","圆环","空心圆","圆心","circle","ring"->Shape.Circle
            "正方形","方形","方框","square","box"->Shape.Box
            "长方形","矩形","rectangle"->Shape.Rectangle
            else->Shape.Any
        }}.distinct().singleOrNull()
    }
    fun requested(task:String)=shape(task)!=null

    // Do not infer canvas capability from an app name or from an empty tree.
    private fun drawing(frame:SkyFrame):Boolean {
        if(!frame.windowImage || frame.windowKey.isBlank() || frame.controlsOnly ||
            frame.id.isBlank() || frame.jpeg.isBlank() || !SkyVisual.sparse(frame.controls))return false
        val tools=mutableSetOf<String>()
        var extra=false
        for(line in frame.controls.lineSequence()){
            if(line=="Popup" || line.startsWith("Scrollable "))return false
            val fields=row.matchEntire(line)?.groupValues ?: continue
            val name=fields[6]
            if(drawingTool.containsMatchIn(name))tools+=name
            else if(secondary.containsMatchIn(name))extra=true
        }
        return tools.size>=2 || tools.size==1 && extra
    }

    private fun clear(frame:SkyFrame,x:Int,y:Int):Boolean {
        if(!SkyVisual.canTap(frame.controls,x,y,0,height,true))return false
        return frame.controls.lineSequence().none {line->
            val fields=row.matchEntire(line)?.groupValues ?: return@none false
            fields[1]!="view" && x in fields[2].toInt()-4..fields[4].toInt()+4 &&
                y in fields[3].toInt()-4..fields[5].toInt()+4
        }
    }

    private fun decode(jpeg:String):IntArray? {
        if(!jpeg.startsWith("/9j/") || jpeg.length>310023)return null
        return try {
            val bytes=Base64.decode(jpeg,Base64.NO_WRAP)
            val options=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            if(options.outWidth!=width || options.outHeight!=height)return null
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return null
            try {
                IntArray(width*height).also {bitmap.getPixels(it,0,width,0,0,width,height)}
            } finally {bitmap.recycle()}
        }catch(_:RuntimeException){null}
    }

    fun locate(task:String,frame:SkyFrame):Target? {
        if(!requested(task) || !drawing(frame))return null
        return locate(task,frame,decode(frame.jpeg) ?: return null)
    }

    private fun difference(a:Int,b:Int)=maxOf(abs((a and 255)-(b and 255)),
        abs(((a shr 8) and 255)-((b shr 8) and 255)),abs(((a shr 16) and 255)-((b shr 16) and 255)))

    private fun background(image:IntArray):Int? {
        // Modal colour at five bits per channel. Reject textured backgrounds.
        val counts=IntArray(32768)
        var best=0
        var color=0
        for(i in image.indices step 7){
            val rgb=image[i]
            val bin=((rgb shr 9) and 31744) or ((rgb shr 6) and 992) or ((rgb shr 3) and 31)
            if(++counts[bin]>best){best=counts[bin];color=rgb}
        }
        return color.takeIf {best*7>=image.size/3}
    }

    // Find enclosed components of canvas-coloured pixels, never the bounding
    // box of ink. Open strokes, several matching holes and filled centres fail.
    internal fun locate(task:String,frame:SkyFrame,image:IntArray):Target? {
        val wanted=shape(task) ?: return null
        if(!drawing(frame) || image.size!=width*height)return null
        val paper=background(image) ?: return null
        val available=BooleanArray(image.size){i->
            i>=width && i<image.size-width && i%width in 1 until width-1 && difference(image[i],paper)<=36
        }
        val queue=IntArray(image.size)
        var target:Target?=null
        for(seed in available.indices){
            if(!available[seed])continue
            var head=0
            var tail=0
            fun push(index:Int){
                if(available[index]){available[index]=false;queue[tail++]=index}
            }
            push(seed)
            var l=width
            var t=height
            var r=0
            var b=0
            var sx=0L
            var sy=0L
            while(head<tail){
                val p=queue[head++]
                val x=p%width
                val y=p/width
                l=minOf(l,x);r=maxOf(r,x);t=minOf(t,y);b=maxOf(b,y)
                sx+=x;sy+=y
                push(p-1);push(p+1);push(p-width);push(p+width)
            }
            val w=r-l+1
            val h=b-t+1
            val span=minOf(w,h)
            if(l<6 || r>=width-6 || t<46 || b>=height-52 || span<42 || maxOf(w,h)>3*span)continue
            val x=(l+r+1)/2
            val y=(t+b+1)/2
            if(abs(sx/tail-x)>w/14 || abs(sy/tail-y)>h/14 || !clear(frame,x,y))continue
            val fill=tail*100/(w*h)
            val kind=when {
                fill in 68..86 && maxOf(w,h)*10<=span*17->Shape.Circle
                fill>=91->if(wanted==Shape.Rectangle || maxOf(w,h)*10>span*17)Shape.Rectangle else Shape.Box
                else->continue
            }
            if(wanted!=Shape.Any && wanted!=kind)continue
            // Require an empty central patch and a contrasting outline that
            // returns to the same paper colour outside in all four directions.
            val radius=span/4
            if((y-radius..y+radius).any {j->(x-radius..x+radius).any {i->difference(image[j*width+i],paper)>36}})continue
            fun outline(dx:Int,dy:Int):Boolean {
                var ink=false
                val reach=if(dx!=0)w/2 else h/2
                for(d in reach*3/4..reach+span/2){
                    val a=x+dx*d
                    val c=y+dy*d
                    if(a !in 0 until width || c !in 0 until height)return false
                    val delta=difference(image[c*width+a],paper)
                    if(delta>=70)ink=true
                    if(ink && delta<=36)return true
                }
                return false
            }
            if(!outline(-1,0) || !outline(1,0) || !outline(0,-1) || !outline(0,1))continue
            if(target!=null)return null
            target=Target(x,y,kind.label+"中心",frame.id,span)
        }
        return target
    }

    fun verified(before:SkyFrame,after:SkyFrame,target:Target):Boolean {
        if(!comparable(before,after,target))return false
        return verified(before,after,target,decode(before.jpeg) ?: return false,decode(after.jpeg) ?: return false)
    }
    private fun comparable(a:SkyFrame,b:SkyFrame,target:Target)=
        a.id==target.ticket && a.id!=b.id && a.windowKey==b.windowKey && a.jpeg!=b.jpeg &&
            drawing(a) && drawing(b) && clear(b,target.x,target.y)

    internal fun verified(before:SkyFrame,after:SkyFrame,target:Target,a:IntArray,b:IntArray):Boolean {
        if(!comparable(before,after,target) || a.size!=width*height || b.size!=a.size)return false
        val x=target.x
        val y=target.y
        val radius=minOf(36,target.span/3)
        if(radius<6 || x !in radius until width-radius || y !in radius until height-radius)return false
        var near=0
        var changed=0
        var sumX=0
        var sumY=0
        for(dy in -radius..radius)for(dx in -radius..radius){
            val index=(y+dy)*width+x+dx
            if(difference(a[index],b[index])<64)continue
            if(abs(dy)==radius || abs(dx)==radius)return false
            changed++
            if(abs(dx)<=1 && abs(dy)<=1)near++
            sumX+=dx
            sumY+=dy
        }
        // An unrelated animation, a flood fill or a shifted canvas is not a dot.
        if(near<3 || changed>radius*radius*2 || abs(sumX)>changed*3 || abs(sumY)>changed*3)return false
        var outside=0
        for(j in 0 until height step 4)for(i in 0 until width step 4){
            if(abs(j-y)<=radius && abs(i-x)<=radius)continue
            val p=j*width+i
            if(difference(a[p],b[p])>48 && ++outside>width*height/16/50)return false
        }
        return true
    }
}
