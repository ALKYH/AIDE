package com.alky.aide

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.view.*
import android.view.WindowManager.LayoutParams
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Two small windows. The pointer never consumes a touch. The pill always has a stop button. */
@SuppressLint("RtlHardcoded") // Coordinates are physical screen pixels regardless of locale.
internal class SkyOverlay(private val context:Context,private val target:SkyTarget,
    private val width:Int,private val height:Int,stop:()->Unit) {
    private val wm=context.getSystemService(WindowManager::class.java)
    private val density=context.resources.displayMetrics.density
    private fun dp(n:Int)=(n*density).toInt()
    private fun round(color:Int)=GradientDrawable().apply {setColor(color);cornerRadius=dp(18).toFloat()}
    private fun label(size:Int,color:Int)=TextView(context).apply {
        textSize=size.toFloat()
        setTextColor(color)
        gravity=Gravity.CENTER_VERTICAL
        includeFontPadding=false
        setPadding(dp(7),dp(4),dp(7),dp(4))
    }
    private val message=label(13,Color.WHITE).apply {
        setOnClickListener {if(movable)position(!this@SkyOverlay.bottom)}
    }
    private var bottom=false
    private var movable=false
    private fun position(low:Boolean){
        bottom=low
        bar.y=if(low)(height-maxOf(dp(148),panel.height+dp(68))).coerceAtLeast(dp(36)) else dp(36)
        wm.updateViewLayout(panel,bar)
    }
    private fun summary(value:String)=target.label.take(14)+" · "+value
    private val confirm=label(14,Color.rgb(8,36,33)).apply {
        text="确认"
        contentDescription="仅确认本次操作"
        gravity=Gravity.CENTER
        filterTouchesWhenObscured=true
        background=round(Color.rgb(98,235,190))
        visibility=View.GONE
    }
    private val end=label(14,Color.rgb(255,174,166)).apply {
        text="停止"
        gravity=Gravity.CENTER
        setOnClickListener {stop()}
    }
    private val panel=LinearLayout(context).apply {
        gravity=Gravity.CENTER_VERTICAL
        background=round(Color.rgb(19,30,39))
        setPadding(dp(8),dp(6),dp(6),dp(6))
        elevation=dp(6).toFloat()
        addView(message,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
        addView(confirm,dp(56),dp(44))
        addView(end,dp(54),dp(44))
    }
    private fun params(w:Int,h:Int)=LayoutParams(w,h,LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT).apply {
        gravity=Gravity.TOP or Gravity.LEFT
        if(Build.VERSION.SDK_INT>=30) setFitInsetsTypes(0)
    }
    private val bar=params(minOf(width-dp(24),dp(404)),LayoutParams.WRAP_CONTENT).apply {
        x=(this@SkyOverlay.width-this.width)/2
        y=dp(36)
        title="AIDE Skydive"
    }
    private val cursor=object:View(context){
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        val arrow=Path().apply {moveTo(0f,0f);lineTo(6f,24f);lineTo(11f,15f);lineTo(22f,12f);close()}
        override fun onDraw(canvas:Canvas) {
            val cx=this.width/2f
            canvas.translate(cx,cx)
            canvas.scale(density,density)
            paint.style=Paint.Style.FILL
            paint.color=0x5060efc4
            canvas.drawCircle(0f,0f,17f,paint)
            paint.style=Paint.Style.STROKE
            paint.color=Color.rgb(4,30,39)
            paint.strokeWidth=3f
            canvas.drawCircle(0f,0f,16f,paint)
            paint.color=Color.rgb(82,255,202)
            paint.strokeWidth=1.7f
            canvas.drawCircle(0f,0f,16f,paint)
            paint.style=Paint.Style.FILL
            paint.color=Color.WHITE
            canvas.drawPath(arrow,paint)
            paint.style=Paint.Style.STROKE
            paint.color=Color.rgb(5,28,31)
            canvas.drawPath(arrow,paint)
        }
    }
    private val point=params(dp(56),dp(56)).apply {
        flags=flags or LayoutParams.FLAG_NOT_TOUCHABLE
        alpha=.77f
        title="AIDE Pointer"
    }
    private var last=240 to 400
    private var pending:CompletableDeferred<Unit>?=null
    private var closed=false
    fun show(){
        message.text=summary("连接中")
        wm.addView(panel,bar)
        cursor.visibility=View.GONE
        wm.addView(cursor,point)
        pointer(last.first,last.second)
        movable=true
    }
    private fun hide(){
        cursor.visibility=View.GONE
        confirm.visibility=View.GONE
        confirm.setOnClickListener(null)
    }
    private fun pointer(x:Int,y:Int) {
        point.x=x*(width-1)/479-point.width/2
        point.y=y*(height-1)/799-point.height/2
        cursor.visibility=View.VISIBLE
        wm.updateViewLayout(cursor,point)
    }
    suspend fun state(text:String,showPointer:Boolean=false)=withContext(Dispatchers.Main.immediate){
        check(!closed && panel.isAttachedToWindow)
        hide()
        message.text=summary(text)
        movable=showPointer
        if(showPointer)pointer(last.first,last.second)
    }
    suspend fun mask():Rect=withContext(Dispatchers.Main.immediate){
        val p=IntArray(2)
        panel.getLocationOnScreen(p)
        Rect(p[0],p[1],p[0]+panel.width,p[1]+panel.height)
    }
    suspend fun approve(prompt:SkyPrompt)=withContext(Dispatchers.Main.immediate){
        val action=prompt.action
        val x=action.coordinates["x"]
        val y=action.coordinates["y"]
        check(!closed && panel.isAttachedToWindow && pending==null)
        val wait=CompletableDeferred<Unit>()
        pending=wait
        try {
            hide()
            val detail=prompt.detail.substringAfter('\n')
            val button=if(x!=null && y!=null)SkyDeviceRules.buttonAt(prompt.frame.controls,x,y) else null
            message.text=summary(when(action.op){
                SkyTool.Tap -> if(button.isNullOrBlank())detail else "点击「$button」"
                SkyTool.Swipe -> {
                    val dx=action.coordinates.getValue("endX")-action.coordinates.getValue("x")
                    val dy=action.coordinates.getValue("endY")-action.coordinates.getValue("y")
                    val direction=if(kotlin.math.abs(dx)>kotlin.math.abs(dy)){
                        if(dx>0)"右" else "左"
                    }else if(dy>0)"下" else "上"
                    "向"+direction+"滑动 · "+detail.removePrefix("滑动 ")
                }
                else -> detail
            })
            if(x!=null && y!=null){
                last=x to y
                pointer(x,y)
            }
            movable=true
            position(y!=null && y<260)
            confirm.visibility=View.VISIBLE
            confirm.setOnClickListener {wait.complete(Unit)}
            if(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0){
                confirm.postDelayed({
                    if(wait.isActive && !closed){
                        val a=Rect()
                        val b=Rect()
                        confirm.getBoundsOnScreenCompat(a)
                        end.getBoundsOnScreenCompat(b)
                        Log.i("SkyQA","confirm=$a stop=$b")
                    }
                },350)
            }
            withTimeout(45000){wait.await()}
            true
        } finally {
            pending=null
            hide()
        }
    }
    private fun View.getBoundsOnScreenCompat(rect:Rect){
        val p=IntArray(2)
        getLocationOnScreen(p)
        rect.set(p[0],p[1],p[0]+this.width,p[1]+this.height)
    }
    fun result(text:String){
        hide()
        movable=true
        position(false)
        message.text=text.take(120)
        end.text="关闭"
    }
    fun close(){
        if(closed)return
        closed=true
        pending?.cancel()
        listOf(cursor,panel).forEach {if(it.isAttachedToWindow)runCatching {wm.removeViewImmediate(it)}}
    }
}
