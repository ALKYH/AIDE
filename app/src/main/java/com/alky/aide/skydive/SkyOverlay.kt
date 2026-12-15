package com.alky.aide

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.speech.SpeechRecognizer
import android.text.method.ScrollingMovementMethod
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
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
internal class SkyOverlay(private val context:Context,private val voiceEnabled:Boolean,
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
        if(closed || !panel.isAttachedToWindow)return
        bottom=low
        bar.y=if(low)(height-maxOf(dp(148),panel.height+dp(68))).coerceAtLeast(dp(36)) else dp(36)
        wm.updateViewLayout(panel,bar)
    }
    val voiceRequests=Channel<Unit>(Channel.CONFLATED)
    private var title="AIDE"
    private var interrupting=false
    private var preferSystem=false
    private var voiceWait:CompletableDeferred<String?>?=null
    private fun summary(value:String)=title+" · "+value
    private val feedback=label(14,Color.rgb(197,233,225)).apply {
        maxLines=4
        movementMethod=ScrollingMovementMethod()
        visibility=View.GONE
    }
    private val transcript=label(13,Color.rgb(161,200,219)).apply {
        maxLines=2
        movementMethod=ScrollingMovementMethod()
        visibility=View.GONE
    }
    private val voice=label(14,Color.rgb(111,240,202)).apply {
        text="语音"
        gravity=Gravity.CENTER
        filterTouchesWhenObscured=true
        visibility=if(voiceEnabled)View.VISIBLE else View.GONE
        setOnClickListener {
            val active=voiceWait
            if(active!=null)active.complete(null)
            else if(!interrupting && !closed){
                interrupting=true
                hide()
                message.text="正在暂停…"
                voiceRequests.trySend(Unit)
            }
        }
    }
    private fun feedback(value:String){
        feedback.text=value.take(2400)
        feedback.scrollTo(0,0)
        feedback.visibility=if(value.isBlank())View.GONE else View.VISIBLE
    }
    fun reply(value:String){
        if(!closed && !interrupting && voiceWait==null && value.isNotBlank())feedback("助手 · "+value.trim())
    }
    suspend fun task(value:String)=withContext(Dispatchers.Main.immediate){
        hide()
        title="AIDE"
        feedback("")
        transcript.text="你 · "+value.take(1200)
        transcript.scrollTo(0,0)
        transcript.visibility=if(value.isBlank())View.GONE else View.VISIBLE
        position(false)
    }
    suspend fun app(name:String)=withContext(Dispatchers.Main.immediate){title=name.take(14)}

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
        orientation=LinearLayout.VERTICAL
        background=round(Color.rgb(19,30,39))
        setPadding(dp(8),dp(6),dp(6),dp(6))
        elevation=dp(6).toFloat()
        addView(LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(message,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
            addView(voice,dp(50),dp(46))
            addView(confirm,dp(58),dp(46))
            addView(end,dp(50),dp(46))
        },LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        addView(transcript,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        addView(feedback,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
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
        traceButtons()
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
        transcript.visibility=if(showPointer && transcript.text.isNotBlank())View.VISIBLE else View.GONE
        feedback.visibility=if(showPointer && feedback.text.isNotBlank())View.VISIBLE else View.GONE
        movable=showPointer
        if(showPointer)pointer(last.first,last.second)
    }
    suspend fun mask():Rect=withContext(Dispatchers.Main.immediate){
        val p=IntArray(2)
        panel.getLocationOnScreen(p)
        Rect(p[0],p[1],p[0]+panel.width,p[1]+panel.height)
    }
    private fun button(value:String,label:String=value,click:()->Unit){
        confirm.text=value
        confirm.contentDescription=label
        confirm.setOnClickListener {if(!interrupting)click()}
        confirm.visibility=View.VISIBLE
    }
    suspend fun share(app:SkyTarget)=withContext(Dispatchers.Main.immediate){
        check(!closed && pending==null && !interrupting)
        hide()
        position(false)
        title=app.label.take(14)
        message.text="共享「$title」的画面？"
        feedback(app.pkg)
        val wait=CompletableDeferred<Unit>()
        pending=wait
        button("共享","确认共享当前应用"){wait.complete(Unit)}
        traceButtons(wait)
        try {withTimeout(45000){wait.await()}}
        finally {pending=null;hide();feedback("")}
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
            button("确认","仅确认本次操作"){wait.complete(Unit)}
            traceButtons(wait)
            withTimeout(45000){wait.await()}
            true
        } finally {
            pending=null
            hide()
        }
    }
    private fun traceButtons(wait:CompletableDeferred<*>?=null){
        if(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0){
            panel.postDelayed({
                if(!closed && wait?.isActive!=false){
                    val a=Rect()
                    val b=Rect()
                    val c=Rect()
                    confirm.getBoundsOnScreenCompat(a)
                    end.getBoundsOnScreenCompat(b)
                    voice.getBoundsOnScreenCompat(c)
                    Log.i("SkyQA","confirm=$a stop=$b voice=$c")
                }
            },350)
        }
    }
    private fun View.getBoundsOnScreenCompat(rect:Rect){
        val p=IntArray(2)
        getLocationOnScreen(p)
        rect.set(p[0],p[1],p[0]+this.width,p[1]+this.height)
    }
    /** Entered only after the previous model request and any pending approval have been cancelled. */
    suspend fun dictate():String?=withContext(Dispatchers.Main.immediate){
        check(voiceEnabled && !closed)
        hide()
        movable=false
        interrupting=false
        position(false)
        val wait=CompletableDeferred<String?>()
        voiceWait=wait
        voice.text="取消"
        transcript.visibility=View.GONE
        var session:SpeechSession?=null
        var observer:Job?=null
        val system=runCatching {SpeechRecognizer.isRecognitionAvailable(context)}.getOrDefault(false)
        val local=Build.VERSION.SDK_INT>=31 && runCatching {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        }.getOrDefault(false)
        lateinit var listen:(Boolean)->Unit
        fun systemOption(){
            button("听写","使用系统语音识别"){preferSystem=true;listen(false)}
            traceButtons(wait)
        }
        listen={onDevice->
            observer?.cancel()
            session?.close()
            hide()
            feedback("")
            message.text="正在准备麦克风…"
            val current=SpeechSession {text->
                if(!wait.isActive || text.length>1200)return@SpeechSession false
                message.text="核对新指令"
                feedback(text)
                button("发送","发送语音指令"){wait.complete(text)}
                traceButtons(wait)
                true
            }
            session=current
            observer=launch {
                snapshotFlow {current.phase}.collectLatest {phase->
                    when(phase){
                        SpeechPhase.Starting -> {delay(5000);current.timeout()}
                        SpeechPhase.Listening -> {
                            message.text="请说话…"
                            button("完成","结束听写"){current.finish()}
                            traceButtons(wait)
                            kotlinx.coroutines.withTimeoutOrNull(45000){
                                snapshotFlow {current.preview}.collect {
                                    if(current.phase==SpeechPhase.Listening)feedback(it)
                                }
                            }
                            current.finish()
                        }
                        SpeechPhase.Finishing -> {
                            message.text="正在识别…"
                            hide()
                            delay(12000)
                            current.timeout()
                        }
                        SpeechPhase.Failed -> {
                            hide()
                            message.text=current.error
                            if(system){
                                feedback("可使用系统识别，语音服务可能联网处理音频。")
                                systemOption()
                            }else {
                                feedback("")
                                button("重试"){listen(true)}
                            }
                        }
                        SpeechPhase.Closed -> Unit
                    }
                }
            }
            current.start(context,onDevice)
        }
        try {
            when{
                !hasMicrophonePermission(context)->wait.complete(null)
                local && (!system || !preferSystem)->listen(true)
                system->{
                    message.text="系统语音输入"
                    feedback("系统语音服务可能联网处理音频。核对文字后再发送。")
                    systemOption()
                }
                else->wait.complete(null)
            }
            wait.await()
        } finally {
            observer?.cancel()
            session?.close()
            voiceWait=null
            voice.text="语音"
            hide()
        }
    }

    suspend fun resumeAfterSwitch():Boolean=withContext(Dispatchers.Main.immediate){
        result("前台已切换，旧动作已取消。点继续可在新画面上重新检查任务。",true)
        message.text="切换应用"
        val wait=CompletableDeferred<Unit>()
        button("继续","在新画面上继续任务"){wait.complete(Unit)}
        traceButtons(wait)
        try {
            kotlinx.coroutines.selects.select {
                voiceRequests.onReceive {false}
                wait.onAwait {true}
            }
        }finally {wait.cancel();hide()}
    }

    fun result(text:String,continuing:Boolean=false){
        hide()
        movable=true
        position(false)
        message.text=if(continuing)"AIDE · 可继续听写" else "AIDE · 会话结束"
        feedback(text)
        transcript.visibility=if(transcript.text.isNullOrBlank())View.GONE else View.VISIBLE
        if(!continuing){end.text="关闭";voice.visibility=View.GONE}
        traceButtons()
    }
    fun close(){
        if(closed)return
        closed=true
        pending?.cancel()
        voiceWait?.cancel()
        voiceRequests.close()
        listOf(cursor,panel).forEach {if(it.isAttachedToWindow)runCatching {wm.removeViewImmediate(it)}}
    }
}
