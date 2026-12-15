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
import android.widget.EditText
import android.text.InputFilter
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class SkyEntry { Keyboard,Voice }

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
    val requests=Channel<SkyEntry>(Channel.CONFLATED)
    private var title="AIDE"
    private var interrupting=false
    private var preferSystem=false
    private var inputWait:CompletableDeferred<String?>?=null
    private var toKeyboard=false
    private var editing=false
    private var draft=""
    private fun request(entry:SkyEntry){
        if(interrupting || closed)return
        interrupting=true
        hide()
        message.text="正在暂停…"
        requests.trySend(entry)
    }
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
    private val keyboard=label(14,Color.rgb(155,211,255)).apply {
        text="打字"
        gravity=Gravity.CENTER
        filterTouchesWhenObscured=true
        setOnClickListener {
            val wait=inputWait
            if(wait==null)request(SkyEntry.Keyboard)
            else if(editing)wait.complete(null)
            else {toKeyboard=true;wait.complete(null)}
        }
    }
    private val voice=label(14,Color.rgb(111,240,202)).apply {
        text="语音"
        gravity=Gravity.CENTER
        filterTouchesWhenObscured=true
        visibility=if(voiceEnabled)View.VISIBLE else View.GONE
        setOnClickListener {
            val wait=inputWait
            if(wait!=null)wait.complete(null) else request(SkyEntry.Voice)
        }
    }
    private val ime=context.getSystemService(InputMethodManager::class.java)
    private val editor=object:EditText(android.view.ContextThemeWrapper(context,android.R.style.Theme_Material_NoActionBar)){
        override fun onKeyPreIme(keyCode:Int,event:KeyEvent):Boolean {
            if(keyCode==KeyEvent.KEYCODE_BACK && editing){
                if(event.action==KeyEvent.ACTION_UP)inputWait?.complete(null)
                return true
            }
            return super.onKeyPreIme(keyCode,event)
        }
        override fun onWindowFocusChanged(hasWindowFocus:Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if(hasWindowFocus && editing)post {
                if(editing && isAttachedToWindow && isFocused)ime.showSoftInput(this,InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }.apply {
        hint="输入新任务"
        contentDescription="悬浮窗任务输入"
        setTextColor(Color.WHITE)
        setHintTextColor(Color.rgb(160,184,198))
        textSize=16f
        setSingleLine(true)
        filters=arrayOf(InputFilter.LengthFilter(1200))
        imeOptions=EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        filterTouchesWhenObscured=true
        visibility=View.GONE
        setOnEditorActionListener {_,action,event->
            if(action==EditorInfo.IME_ACTION_SEND || action==EditorInfo.IME_ACTION_DONE ||
                event?.keyCode==KeyEvent.KEYCODE_ENTER){
                if(event==null || event.action==KeyEvent.ACTION_UP)sendText()
                true
            }else false
        }
    }
    private fun sendText(){
        if(!editing)return
        val value=editor.text.toString().trim()
        if(value.isNotEmpty())inputWait?.complete(value) else message.text="请先输入任务"
    }
    private fun feedback(value:String){
        feedback.text=value.take(2400)
        feedback.scrollTo(0,0)
        feedback.visibility=if(value.isBlank())View.GONE else View.VISIBLE
    }
    fun reply(value:String){
        if(!closed && !interrupting && inputWait==null && value.isNotBlank())feedback("助手 · "+value.trim())
    }
    suspend fun task(value:String)=withContext(Dispatchers.Main.immediate){
        hide()
        title="AIDE"
        feedback("")
        val spoken="你 · "+value.take(1200)
        transcript.text=spoken
        transcript.scrollTo(0,0)
        transcript.visibility=if(value.isBlank())View.GONE else View.VISIBLE
        position(false)
    }
    suspend fun app(name:String)=withContext(Dispatchers.Main.immediate){title=name.take(14)}

    private val confirm=label(14,Color.rgb(8,36,33)).apply {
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
            addView(keyboard,dp(48),dp(46))
            addView(voice,dp(48),dp(46))
            addView(confirm,dp(58),dp(46))
            addView(end,dp(50),dp(46))
        },LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        addView(editor,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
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
    suspend fun present(prompt:SkyPrompt)=withContext(Dispatchers.Main.immediate){
        val action=prompt.action
        val x=action.coordinates["x"]
        val y=action.coordinates["y"]
        check(!closed && !interrupting && panel.isAttachedToWindow){"操作已中断"}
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
                    val d=Rect()
                    keyboard.getBoundsOnScreenCompat(d)
                    Log.i("SkyQA","confirm=$a stop=$b voice=$c keyboard=$d")
                }
            },350)
        }
    }
    private fun View.getBoundsOnScreenCompat(rect:Rect){
        val p=IntArray(2)
        getLocationOnScreen(p)
        rect.set(p[0],p[1],p[0]+this.width,p[1]+this.height)
    }
    suspend fun input(entry:SkyEntry):String?=withContext(Dispatchers.Main.immediate){
        check(!closed)
        interrupting=false
        movable=false
        hide()
        position(false)
        feedback("")
        transcript.visibility=View.GONE
        if(entry==SkyEntry.Keyboard)return@withContext typeTask()
        toKeyboard=false
        val spoken=dictate()
        if(toKeyboard)typeTask() else spoken
    }
    private suspend fun typeTask():String? {
        val wait=CompletableDeferred<String?>()
        inputWait=wait
        editing=true
        val flags=bar.flags
        try {
            message.text="输入任务"
            keyboard.text="取消"
            voice.visibility=View.GONE
            feedback("")
            editor.setText(draft)
            editor.setSelection(editor.length())
            editor.visibility=View.VISIBLE
            button("发送","发送文字任务"){sendText()}
            bar.flags=(flags and LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or LayoutParams.FLAG_NOT_TOUCH_MODAL
            bar.softInputMode=LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            wm.updateViewLayout(panel,bar)
            editor.requestFocus()
            traceButtons(wait)
            return wait.await().also {draft=if(it==null)editor.text.toString() else ""}
        }finally {
            editing=false
            inputWait=null
            keyboard.text="打字"
            if(voiceEnabled)voice.visibility=View.VISIBLE
            ime.hideSoftInputFromWindow(editor.windowToken,0)
            editor.clearFocus()
            editor.visibility=View.GONE
            editor.text.clear()
            hide()
            bar.flags=flags
            bar.softInputMode=LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            if(!closed && panel.isAttachedToWindow)wm.updateViewLayout(panel,bar)
        }
    }

    private suspend fun dictate():String?=kotlinx.coroutines.coroutineScope {
        check(voiceEnabled && !closed)
        val wait=CompletableDeferred<String?>()
        inputWait=wait
        voice.text="取消"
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
                wait.complete(text)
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
                            if(system && onDevice){
                                feedback("可使用系统识别，语音服务可能联网处理音频。")
                                systemOption()
                            }else {
                                feedback("")
                                button("重试"){listen(onDevice)}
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
                !hasMicrophonePermission(context)->{toKeyboard=true;wait.complete(null)}
                preferSystem && system->listen(false)
                local->listen(true)
                system->{
                    message.text="系统语音输入"
                    feedback("系统语音服务可能联网处理音频。说完自动执行，也可点打字。")
                    systemOption()
                }
                else->{toKeyboard=true;wait.complete(null)}
            }
            wait.await()
        } finally {
            observer?.cancel()
            session?.close()
            inputWait=null
            voice.text="语音"
            hide()
        }
    }

    suspend fun idle(answer:String="")=withContext(Dispatchers.Main.immediate){
        val hint=if(voiceEnabled)"打开目标应用，点「打字」或「语音」。" else "打开目标应用，点「打字」输入任务。"
        result(answer.ifBlank {hint},true)
    }

    fun result(text:String,continuing:Boolean=false){
        hide()
        movable=true
        position(false)
        message.text=if(continuing)"AIDE · 等待指令" else "AIDE · 会话结束"
        feedback(text)
        transcript.visibility=if(transcript.text.isNullOrBlank())View.GONE else View.VISIBLE
        if(!continuing){end.text="关闭";voice.visibility=View.GONE;keyboard.visibility=View.GONE}
        traceButtons()
    }
    fun close(){
        if(closed)return
        closed=true
        if(editing)ime.hideSoftInputFromWindow(editor.windowToken,0)
        inputWait?.cancel()
        requests.close()
        listOf(cursor,panel).forEach {if(it.isAttachedToWindow)runCatching {wm.removeViewImmediate(it)}}
    }
}
