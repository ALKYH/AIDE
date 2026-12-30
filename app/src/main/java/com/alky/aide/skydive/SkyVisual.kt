package com.alky.aide

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.PowerManager
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

/** An opt-in, on-demand observation of one window. Never fall back to a display capture. */
internal class SkyVisual(
    private val service:SkyAccessibility,private val size:Point,
    private val mask:suspend ()->Rect,private val virtual:PhoneDisplay?=null,private val enabled:()->Boolean
){
    private val target=SkyWindowScope(virtual?.id)
    internal fun targets(display:PhoneDisplay?)=virtual===display && target.display==display?.id
    private suspend fun overlayMask()=if(virtual==null)mask() else Rect()
    companion object {
        private val row=Regex("""\w+ \[\d+,(\d+),\d+,(\d+)] (.*)""")
        private val sensitive=Regex("""密码|口令|银行卡|密钥|付款|验证码|\b(?:password|passcode|otp|credit card|api key|access token|security code)\b""",RegexOption.IGNORE_CASE)
        // Ignore chrome-only trees around a canvas. Ordinary lists and text
        // fields should keep the faster semantic route.
        fun sparse(controls:String):Boolean {
            if(blocked(controls) || controls.lineSequence().any {it.startsWith("Focused ") ||
                it.startsWith("Input [") || it=="Web content" || it.endsWith(" [input]")})return false
            // A scroll container alone can be a document rendered as a bitmap.
            val minLabels=if(controls.lineSequence().any {it.startsWith("Scrollable ")})1 else 3
            var labels=0
            for(line in controls.lineSequence()){
                val m=row.matchEntire(line)?.groupValues ?: continue
                if(m[3].isBlank())continue
                val top=m[1].toIntOrNull() ?: continue
                val bottom=m[2].toIntOrNull() ?: continue
                if(top<640 && bottom>160 && ++labels>=minLabels)return false
            }
            return true
        }
        internal fun blocked(text:String)=sensitiveLabel.containsMatchIn(text) || sensitive.containsMatchIn(text)
        internal fun canTap(controls:String,x:Int,y:Int,top:Int,bottom:Int,approved:Boolean):Boolean =
            approved && !blocked(controls) && "Web content" !in controls && "Input [" !in controls &&
                "Focused " !in controls && "[input]" !in controls && x in 0..479 && y in maxOf(0,top) until minOf(800,bottom) &&
                SkyDeviceRules.buttonAt(controls,x,y)==null && !SkyDeviceRules.restrictedTap(controls,x,y)

        // Round outwards and leave a margin for scaling filters and glyphs
        // painted a little outside an input's reported bounds.
        internal fun interval(a:Int,b:Int,size:Int,out:Int):IntRange =
            (a.coerceIn(0,size)*out/size-6).coerceAtLeast(0) until
                ((b.coerceIn(0,size)*out+size-1)/size+6).coerceAtMost(out)
    }

    private data class Scope(val pkg:String,val uid:Int,val key:String,val top:Int,val bottom:Int)
    private data class Layout(val id:Int,val bounds:Rect,val masks:List<Rect>)
    private data class Result(val jpeg:String?=null,val error:Int=0)
    private fun checkAccess(){
        check(enabled() && SkyAccessibility.connected===service &&
            service.getSystemService(PowerManager::class.java).isInteractive &&
            !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked){"视觉授权或锁屏状态已改变"}
    }

    @RequiresApi(34)
    private fun layout(scope:Scope,overlay:Rect,point:Point?):Layout {
        checkAccess()
        val windows=target.windows(service)
        val win=target.application(windows) ?: error(skyStaleFrame)
        val root=checkNotNull(win.root){skyStaleFrame}
        check(!win.isInPictureInPictureMode && scope.key==target.key(scope.pkg,scope.uid,win.id) &&
            root.packageName?.toString()==scope.pkg && service.skyTarget(scope.pkg)?.uid==scope.uid){skyStaleFrame}
        if(virtual!=null){
            virtual.checkWindow(scope.pkg)
            check(virtual.target?.uid==scope.uid){skyStaleFrame}
        }
        val bounds=Rect().also {win.getBoundsInScreen(it)}
        val w=size.x
        val h=size.y
        val area=skyWindowArea(win,windows,size)
        check(bounds.left==0 && bounds.right==w && bounds.top in 0..h/8 && bounds.bottom in h*7/8..h &&
            area.top==scope.top && area.bottom==scope.bottom){skyStaleFrame}
        if(point!=null)check(windows.none {other->other.layer>win.layer &&
            Region().also {other.getRegionInScreen(it)}.contains(point.x,point.y)}){skyStaleFrame}

        val masks=mutableListOf(Rect(0,0,480,scope.top),Rect(0,scope.bottom,480,800),
            Rect(0,0,area.left,800),Rect(area.right,0,480,800))
        fun redact(rect:Rect){
            val x=interval(rect.left,rect.right,w,480)
            val y=interval(rect.top,rect.bottom,h,800)
            masks+=Rect(x.first,y.first,x.last+1,y.last+1)
        }
        // takeScreenshotOfWindow contains only the target's own surface.
        // Covering it with the bubble's rectangle would erase valid content.
        // Still disallow gestures through a floating control.
        if(point!=null && !overlay.isEmpty)redact(overlay)
        var count=0
        fun visit(node:Node,depth:Int){
            if(virtual!=null)check(node.windowId==win.id){skyStaleFrame}
            check(++count<=1800 && depth<=60){"页面过于复杂"}
            check(!node.isPassword && !node.isAccessibilityDataSensitive){"敏感页面无法读取画面"}
            if(node.isVisibleToUser){
                val input=node.isEditable || node.inputType!=0 || node.className?.endsWith("EditText")==true ||
                    node.actionList.any {it.id==Node.ACTION_SET_TEXT}
                check(!blocked(node.contentDescription?.toString().orEmpty()) &&
                    !blocked(node.hintText?.toString().orEmpty()) &&
                    (input || !blocked(node.text?.toString().orEmpty()))){"敏感页面无法读取画面"}
                if(input || node.packageName?.toString()!=scope.pkg || point!=null){
                    val r=Rect().also {node.getBoundsInScreen(it)}
                    if(input || node.packageName?.toString()!=scope.pkg){
                        check(!r.isEmpty){skyStaleFrame}
                        redact(r)
                    }
                    if(point!=null && r.contains(point.x,point.y)){
                        check(!input && !node.isClickable && !node.isLongClickable && !node.isCheckable &&
                            node.rangeInfo==null && node.actionList.none {it.id==Node.ACTION_CLICK}){"请使用原生控件操作"}
                    }
                }
            }
            for(i in 0 until node.childCount)visit(checkNotNull(node.getChild(i)){skyStaleFrame},depth+1)
        }
        visit(root,0)
        if(point!=null && masks.any {it.contains(point.x*480/w,point.y*800/h)})throw SkyUnsent()
        return Layout(win.id,bounds,masks)
    }

    suspend fun jpeg(pkg:String,uid:Int,key:String,controls:String,appTop:Int,keyboardTop:Int,broker:Boolean=false):String? {
        if(Build.VERSION.SDK_INT<34 || !enabled() || blocked(controls))return null
        // A privileged bridge uses a WindowManager token, not an accessibility
        // window id. Bind its foreground proof to a separately verified app
        // window. The caller checks the broker token again after capture.
        val scope=if(broker){
            check(virtual==null)
            val win=target.application(target.windows(service)) ?: return null
            if(win.root?.packageName?.toString()!=pkg || service.skyTarget(pkg)?.uid!=uid)return null
            Scope(pkg,uid,target.key(pkg,uid,win.id),appTop,keyboardTop)
        }else Scope(pkg,uid,key,appTop,keyboardTop)
        return capture(scope,null)
    }

    @RequiresApi(34)
    private suspend fun capture(scope:Scope,point:Point?):String? {
        // The only automatic retry is a read explicitly throttled by Android.
        repeat(2){attempt->
            currentCoroutineContext().ensureActive()
            val before=layout(scope,overlayMask(),point)
            val result=one(before) ?: return null
            when(result.error){
                AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW->error("安全窗口禁止截图")
                AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW->error(skyStaleFrame)
                AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT->if(attempt==0)delay(360) else return null
                0->{
                    check(before==layout(scope,overlayMask(),point)){skyStaleFrame}
                    return result.jpeg
                }
                else->return null
            }
        }
        return null
    }

    @RequiresApi(34)
    private suspend fun one(layout:Layout):Result? {
        val result=CompletableDeferred<Result>()
        try {
            service.takeScreenshotOfWindow(layout.id,Dispatchers.Default.asExecutor(),
                object:AccessibilityService.TakeScreenshotCallback{
                    override fun onSuccess(screenshot:AccessibilityService.ScreenshotResult){
                        // A callback can outlive timeout or cancellation. Release
                        // every buffer, even if no consumer is waiting anymore.
                        screenshot.hardwareBuffer.use {buffer->
                            if(!result.isActive)return
                            try {
                                val wrapped=Bitmap.wrapHardwareBuffer(buffer,screenshot.colorSpace)
                                val jpeg=if(wrapped==null)null else try {encode(wrapped,layout)}finally {wrapped.recycle()}
                                result.complete(Result(jpeg))
                            }catch(_:RuntimeException){result.complete(Result())}
                        }
                    }
                    override fun onFailure(errorCode:Int){result.complete(Result(error=errorCode))}
                })
            return withTimeoutOrNull(1800){result.await()}
        }catch(_:SecurityException){return null}
        finally {result.cancel()}
    }

    private fun encode(source:Bitmap,layout:Layout):String? {
        // Some devices return the exact window crop, others a full-size layer.
        val destination=when {
            source.width==size.x && source.height==size.y->Rect(0,0,480,800)
            source.width==layout.bounds.width() && source.height==layout.bounds.height()->
                Rect(0,layout.bounds.top*800/size.y,480,layout.bounds.bottom*800/size.y)
            else->return null
        }
        if(source.width.toLong()*source.height>12_000_000L)return null
        val bitmap=source.copy(Bitmap.Config.ARGB_8888,false) ?: return null
        val output=createBitmap(480,800)
        try {
            val canvas=Canvas(output)
            val paint=Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(bitmap,null,destination,paint)
            for(r in layout.masks)canvas.drawRect(r,paint)
            val bytes=ByteArrayOutputStream()
            if(!output.compress(Bitmap.CompressFormat.JPEG,78,bytes))return null
            // Keep Base64 within the same limit as the device tool protocol.
            if(bytes.size()>232_500){
                bytes.reset()
                if(!output.compress(Bitmap.CompressFormat.JPEG,52,bytes) || bytes.size()>232_500)return null
            }
            return Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP)
        } finally {output.recycle();bitmap.recycle()}
    }

    // Called only after consuming a single-use action ticket and receiving
    // approval for this location on this masked observation.
    suspend fun tap(pkg:String,uid:Int,key:String,controls:String,appTop:Int,keyboardTop:Int,
                    x:Int,y:Int,approvedJpeg:String,userApproved:Boolean,valid:()->Boolean):Boolean {
        if(Build.VERSION.SDK_INT<34 || approvedJpeg.isBlank() || !enabled() ||
            !canTap(controls,x,y,appTop,keyboardTop,userApproved))throw SkyUnsent()
        val position=Point(x*(size.x-1)/479,y*(size.y-1)/799)
        val scope=Scope(pkg,uid,key,appTop,keyboardTop)
        val image=capture(scope,position) ?: throw SkyUnsent()
        if(image!=approvedJpeg){
            check(SkyVisualStability.sameTarget(approvedJpeg,image,x,y)){skyStaleFrame}
            // Decoding both images takes time. Recheck ownership, masks and
            // overlying windows once more before delivering the gesture.
            layout(scope,overlayMask(),position)
        }
        if(virtual!=null){
            currentCoroutineContext().ensureActive()
            checkAccess()
            check(valid()){skyStaleFrame}
            virtual.inject(pkg,1,position.x,position.y,0,0)
            return true
        }
        val result=CompletableDeferred<Boolean>()
        val path=Path().apply {moveTo(position.x.toFloat(),position.y.toFloat())}
        val gesture=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,55)).build()
        currentCoroutineContext().ensureActive()
        checkAccess()
        check(valid()){skyStaleFrame}
        return service.dispatchGesture(gesture,object:AccessibilityService.GestureResultCallback(){
            override fun onCompleted(gestureDescription:GestureDescription){result.complete(true)}
            override fun onCancelled(gestureDescription:GestureDescription){result.complete(false)}
        },null) && withTimeoutOrNull(1500){result.await()}==true
    }
}
