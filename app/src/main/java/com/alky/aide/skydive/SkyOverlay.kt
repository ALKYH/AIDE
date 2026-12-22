package com.alky.aide

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import android.graphics.*
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.RippleDrawable
import android.widget.ImageButton
import android.widget.ImageView
import android.text.TextUtils
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.method.ScrollingMovementMethod
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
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

internal enum class SkyEntry { Keyboard,Voice,Speech,Resume }

/** One resizable touch window. Its size also defines the redaction area in SkyCapture. */
@SuppressLint("RtlHardcoded") // Coordinates are physical screen pixels regardless of locale.
internal class SkyOverlay(private val context:Context,private val voiceEnabled:Boolean,
    private val width:Int,private val height:Int,private val stop:()->Unit) {
    private val wm=context.getSystemService(WindowManager::class.java)
    private val density=context.resources.displayMetrics.density
    private fun dp(n:Int)=(n*density).toInt()
    private val night=context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES
    private fun shade(day:String,dark:String)=Color.parseColor(if(night)dark else day)
    private val paper=shade("#FAFBFC","#232528")
    private val ink=shade("#181B20","#F5F6F8")
    private val secondary=shade("#59616B","#B7BEC8")
    private val accent=shade("#11664B","#91E1C0")
    private val accentBg=shade("#DDF4E9","#1B493C")
    private val muted=shade("#ECEFF3","#36393E")
    private fun round(color:Int,radius:Int=20)=GradientDrawable().apply {
        setColor(color);cornerRadius=dp(radius).toFloat()
    }
    private fun ImageButton.symbol(key:String,label:String,tint:Int=ink){
        contentDescription=label
        tooltipText=label
        setImageDrawable(SkyIcon(key,tint))
    }
    private fun icon(key:String,label:String,tint:Int=ink,fill:Int=muted)=ImageButton(context).apply {
        scaleType=ImageView.ScaleType.FIT_XY
        background=RippleDrawable(ColorStateList.valueOf(0x25000000),android.graphics.drawable.InsetDrawable(
            round(fill,24),dp(5)),null)
        val pad=dp(13)
        setPadding(pad,pad,pad,pad)
        filterTouchesWhenObscured=true
        symbol(key,label,tint)
    }
    private fun label(size:Int,color:Int)=TextView(context).apply {
        textSize=size.toFloat()
        setTextColor(color)
        gravity=Gravity.CENTER_VERTICAL
        includeFontPadding=false
        setPadding(dp(7),dp(4),dp(7),dp(4))
    }
    private val message=label(14,ink).apply {
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        maxLines=2
        ellipsize=TextUtils.TruncateAt.END
        setPadding(dp(7),dp(3),dp(7),dp(4))
    }
    private var anchorX=width-dp(12)-dp(52)
    private var anchorY=height/5
    private var expanded=false
    private var ended=false
    private var waitingForTask=false
    private val cardWidth=minOf(width-dp(24),dp(312))
    private fun place(){
        if(closed || !panel.isAttachedToWindow)return
        val size=if(expanded)cardWidth else dp(52)
        val x=if(expanded)anchorX+(dp(52)-size)/2 else anchorX
        val y=if(editing)dp(42) else anchorY
        bar.x=x.coerceIn(dp(8),maxOf(dp(8),width-size-dp(8)))
        val panelHeight=if(expanded)maxOf(dp(120),panel.height) else dp(52)
        bar.y=y.coerceIn(dp(38),maxOf(dp(38),height-panelHeight-dp(66)))
        bar.width=size
        wm.updateViewLayout(panel,bar)
    }
    @SuppressLint("ClickableViewAccessibility")
    private fun draggable(view:View){
        val threshold=ViewConfiguration.get(context).scaledTouchSlop
        var dx=0f
        var dy=0f
        var x=0
        var y=0
        var dragging=false
        view.setOnLongClickListener {stop();true}
        ViewCompat.replaceAccessibilityAction(view,AccessibilityActionCompat.ACTION_LONG_CLICK,"停止手机操作"){_,_->stop();true}
        view.setOnTouchListener {target,event->
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN -> {
                    dx=event.rawX;dy=event.rawY
                    x=anchorX;y=anchorY
                    dragging=false
                }
                MotionEvent.ACTION_MOVE -> {
                    val mx=(event.rawX-dx).toInt()
                    val my=(event.rawY-dy).toInt()
                    if(!editing && (dragging || kotlin.math.abs(mx)>threshold || kotlin.math.abs(my)>threshold)){
                        dragging=true
                        target.cancelLongPress()
                        target.isPressed=false
                        anchorX=(x+mx).coerceIn(dp(8),maxOf(dp(8),width-dp(60)))
                        anchorY=(y+my).coerceIn(dp(38),maxOf(dp(38),height-dp(118)))
                        place()
                    }
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> {
                    if(dragging){
                        dragging=false
                        return@setOnTouchListener true
                    }
                }
            }
            dragging
        }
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
    private var listening=false
    fun listening(active:Boolean){
        listening=active
        if(!closed && !interrupting)message.text=summary(if(active)"可说话打断" else "正在执行")
    }
    fun spoken(text:String){draft=text.take(1200)}
    fun interruptSpeech(){request(SkyEntry.Speech)}
    private fun summary(value:String)=(if(listening)"麦克风 · " else "")+title+" · "+value
    private val feedback=label(14,secondary).apply {
        maxLines=5
        setLineSpacing(dp(2).toFloat(),1f)
        movementMethod=ScrollingMovementMethod()
        visibility=View.GONE
    }
    private var latestOutput=""
    private var voiceAction:(()->Unit)?=null
    private val keyboard=icon("keyboard","输入文字任务").apply {
        setOnClickListener {
            val wait=inputWait
            when {
                editing -> sendText()
                wait==null -> request(SkyEntry.Keyboard)
                else -> {toKeyboard=true;wait.complete(null)}
            }
        }
    }
    private val returnHome=icon("returnApp","返回 AIDE",accent,accentBg).apply {
        setOnClickListener {
            if(waitingForTask && !interrupting && inputWait==null){
                returnToChat()
                return@setOnClickListener
            }
            try {
                context.startActivity(Intent(context,Studio::class.java).setAction(TaskAlerts.route).putExtra("page",0).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }catch(_:RuntimeException){
                Toast.makeText(context,"请从桌面打开 AIDE",Toast.LENGTH_SHORT).show()
            }finally {stop()}
        }
    }
    private val voice=icon("mic","语音输入").apply {
        setOnClickListener {
            val wait=inputWait
            when {
                editing -> wait?.complete(null)
                wait!=null -> voiceAction?.invoke() ?: wait.complete(null)
                !voiceEnabled -> Toast.makeText(context,"请在设置 → phone-use 开启悬浮窗语音",Toast.LENGTH_SHORT).show()
                else -> request(SkyEntry.Voice)
            }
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
        setTextColor(ink)
        setHintTextColor(secondary)
        background=round(muted,16)
        setPadding(dp(14),dp(10),dp(14),dp(10))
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
    private var pendingScroll=false
    private fun feedback(value:String){
        val tail=value.takeLast(4800)
        if(feedback.text.toString()==tail)return
        val follow=!expanded || pendingScroll || !feedback.canScrollVertically(1)
        val offset=feedback.scrollY
        feedback.text=tail
        feedback.visibility=if(tail.isBlank())View.GONE else View.VISIBLE
        if(expanded && tail.isNotBlank())scrollOutput(if(follow)null else offset)
    }
    // TextView's new line heights are available only after layout. Coalesce streamed tokens per frame.
    private fun scrollOutput(offset:Int?=null){
        if(pendingScroll || feedback.visibility!=View.VISIBLE)return
        pendingScroll=true
        panel.doOnPreDraw {
            pendingScroll=false
            if(!expanded || closed)return@doOnPreDraw
            val layout=feedback.layout ?: return@doOnPreDraw
            val end=maxOf(0,layout.height-feedback.height+feedback.compoundPaddingTop+feedback.compoundPaddingBottom)
            feedback.scrollTo(0,minOf(offset ?: end,end))
        }
    }
    fun reply(value:String){
        if(closed || interrupting || inputWait!=null || value.isBlank())return
        latestOutput=value.trim().takeLast(4800)
        feedback(latestOutput)
    }
    suspend fun task(value:String)=withContext(Dispatchers.Main.immediate){
        waitingForTask=false
        hide()
        title="AIDE"
        message.text=summary("正在执行")
        latestOutput="你 · "+value.take(1200)
        feedback(latestOutput)
    }
    suspend fun app(name:String)=withContext(Dispatchers.Main.immediate){title=name.take(14)}

    private val bubble=ImageButton(context).apply {
        background=RippleDrawable(ColorStateList.valueOf(0x35FFFFFF),
            GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(
                Color.parseColor("#26996F"),Color.parseColor("#096045"))).apply {shape=GradientDrawable.OVAL},null)
        scaleType=ImageView.ScaleType.FIT_XY
        setPadding(0,0,0,0)
        setImageResource(R.drawable.studio_mark)
        contentDescription="展开工具"
        filterTouchesWhenObscured=true
        setOnClickListener {expandTools(true)}
        draggable(this)
    }
    private val resumeTask=label(15,accent).apply {
        text="继续原任务"
        gravity=Gravity.CENTER
        background=round(accentBg,16)
        visibility=View.GONE
        filterTouchesWhenObscured=true
        setOnClickListener {request(SkyEntry.Resume)}
    }
    suspend fun pauseTask(reason:String)=withContext(Dispatchers.Main.immediate){
        result(reason,true)
        message.text="任务暂停 · 等待继续"
        resumeTask.visibility=View.VISIBLE
        expandTools(true)
    }
    suspend fun clearPause()=withContext(Dispatchers.Main.immediate){
        resumeTask.visibility=View.GONE
        interrupting=false
        place()
    }
    private var decision:CompletableDeferred<Boolean>?=null
    private val approval=LinearLayout(context).apply {
        visibility=View.GONE
        for(allow in listOf(false,true))addView(label(15,if(allow)accent else secondary).apply {
            text=if(allow)"执行这一步" else "拒绝"
            gravity=Gravity.CENTER
            filterTouchesWhenObscured=true
            setOnClickListener {decision?.complete(allow)}
        },LinearLayout.LayoutParams(0,dp(48),1f))
    }
    suspend fun approve(prompt:SkyPrompt)=withContext(Dispatchers.Main.immediate){
        check(!closed && !interrupting)
        val wait=CompletableDeferred<Boolean>()
        decision=wait
        try {
            feedback(prompt.detail)
            approval.visibility=View.VISIBLE
            expandTools(true)
            kotlinx.coroutines.withTimeoutOrNull(45000){wait.await()}==true
        }finally{
            decision=null
            approval.visibility=View.GONE
            expandTools(false)
        }
    }
    private val actions=LinearLayout(context).apply {
        gravity=Gravity.CENTER
        for(action in listOf(keyboard,returnHome,voice))addView(action,LinearLayout.LayoutParams(dp(50),dp(50)).apply {
            setMargins(dp(8),0,dp(8),0)
        })
    }
    private fun controls(){
        keyboard.isEnabled=!ended
        keyboard.alpha=if(ended).38f else 1f
        voice.isEnabled=!ended
        voice.alpha=if(ended || !voiceEnabled && !editing).38f else 1f
        if(editing){
            keyboard.symbol("send","发送文字任务",accent)
            voice.symbol("close","取消输入")
        }else{
            keyboard.symbol("keyboard","输入文字任务")
            if(inputWait!=null)voice.symbol("close","取消语音")
            else voice.symbol("mic","语音输入")
        }
        header.contentDescription=if(inputWait==null)"收起工具" else if(editing)"取消文字输入" else "取消语音"
    }
    private fun collapse(){
        decision?.complete(false)
        inputWait?.let {it.complete(null);return}
        expandTools(false)
    }
    private fun expandTools(show:Boolean){
        if(closed)return
        expanded=show
        bubble.visibility=if(show)View.GONE else View.VISIBLE
        card.visibility=if(show)View.VISIBLE else View.GONE
        if(!show)cursor.visibility=View.GONE
        controls()
        place()
        if(show){
            scrollOutput()
            card.animate().cancel()
            card.alpha=.8f
            card.scaleX=.96f
            card.scaleY=.96f
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(155).start()
        }
    }
    private val header=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        gravity=Gravity.CENTER_HORIZONTAL
        addView(View(context).apply {background=round(shade("#C6CDD0","#62686C"),2)},dp(32),dp(4))
        addView(message,LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply {
            topMargin=dp(6)
        })
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        filterTouchesWhenObscured=true
        setOnClickListener {collapse()}
        draggable(this)
    }
    private val card=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        visibility=View.GONE
        background=round(paper,24).apply {setStroke(1,shade("#16000000","#25FFFFFF"))}
        setPadding(dp(11),dp(9),dp(11),dp(7))
        addView(header,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        addView(feedback,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        addView(editor,LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(5),dp(4),dp(5),dp(5))
        })
        addView(View(context).apply {setBackgroundColor(shade("#13000000","#24FFFFFF"))},
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,1).apply {setMargins(dp(7),dp(7),dp(7),dp(4))})
        addView(resumeTask,LayoutParams.MATCH_PARENT,dp(44))
        addView(approval,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        addView(actions,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
    }
    private val panel=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        addView(bubble,dp(52),dp(52))
        addView(card,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        addOnLayoutChangeListener {_,_,_,_,b,_,_,_,oldB->
            if(expanded && b!=oldB)post {place()}
        }
    }
    private fun params(w:Int,h:Int)=LayoutParams(w,h,LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT).apply {
        gravity=Gravity.TOP or Gravity.LEFT
        if(Build.VERSION.SDK_INT>=30) setFitInsetsTypes(0)
    }
    private val bar=params(dp(52),LayoutParams.WRAP_CONTENT).apply {
        x=anchorX
        y=anchorY
        title="AIDE phone-use"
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
            paint.color=accent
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
    private var closed=false
    // Focus a visible window briefly for the explicit browser Copy image action.
    // Never read pre-existing clipboard data or accept a foreign provider.
    suspend fun copiedImage(browser:SkyTarget,since:Long):android.net.Uri?=withContext(Dispatchers.Main.immediate){
        val cm=context.getSystemService(android.content.ClipboardManager::class.java)
        val prompt=TextView(context).apply {
            text="正在粘贴浏览器图片";setTextColor(ink);background=round(paper)
            setPadding(dp(18),dp(12),dp(18),dp(12))
        }
        val p=params(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT).apply {
            flags=LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_ALT_FOCUSABLE_IM
            gravity=Gravity.CENTER
        }
        if(closed)return@withContext null
        wm.addView(prompt,p)
        try{
            repeat(16){
                delay(65)
                if(!prompt.hasWindowFocus())return@repeat
                val description=cm.primaryClipDescription ?: return@repeat
                if(description.timestamp<since || !description.hasMimeType("image/*"))return@repeat
                val clip=cm.primaryClip ?: return@repeat
                if(clip.itemCount!=1 || clip.description.timestamp<since)return@repeat
                val uri=clip.getItemAt(0).uri ?: return@repeat
                if(uri.scheme=="content" && uri.authority?.let {
                    context.packageManager.resolveContentProvider(it,0)?.applicationInfo?.uid
                }==browser.uid)return@withContext uri
            }
            null
        }finally{wm.removeViewImmediate(prompt)}
    }
    fun reveal(){expandTools(true)}
    fun returnToChat(){
        if(closed)return
        expandTools(false)
        runCatching {
            context.startActivity(Intent(context,Studio::class.java).setAction(TaskAlerts.route).putExtra("page",0)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }.onFailure {Toast.makeText(context,"请返回 AIDE 查看结果",Toast.LENGTH_SHORT).show()}
    }
    fun show(){
        message.text=summary("连接中")
        wm.addView(panel,bar)
        cursor.visibility=View.GONE
        wm.addView(cursor,point)
        controls()
    }
    private fun hide(){
        cursor.visibility=View.GONE
        voiceAction=null
        if(inputWait!=null)controls()
    }
    private fun pointer(x:Int,y:Int) {
        if(!expanded)return
        point.x=x*(width-1)/479-point.width/2
        point.y=y*(height-1)/799-point.height/2
        cursor.visibility=View.VISIBLE
        wm.updateViewLayout(cursor,point)
    }
    suspend fun state(text:String,refresh:Boolean=false)=withContext(Dispatchers.Main.immediate){
        check(!closed && panel.isAttachedToWindow)
        hide()
        message.text=summary(text)
        // Collapsed cards hide the text. Redraw the masked bubble as well so a
        // static window supplies a fresh projection buffer without a timer.
        if(refresh && bubble.visibility==View.VISIBLE)bubble.invalidate()
    }
    suspend fun mask():Rect=withContext(Dispatchers.Main.immediate){
        val p=IntArray(2)
        panel.getLocationOnScreen(p)
        Rect(p[0],p[1],p[0]+panel.width,p[1]+panel.height)
    }
    private fun voiceButton(key:String,label:String,click:()->Unit){
        voice.symbol(key,label,accent)
        voiceAction=click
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
            val targetY=y*height/800
            val targetX=x*width/480
            if(mask().contains(targetX,targetY)){
                anchorY=if(targetY<height/2)height-dp(120) else dp(42)
                place()
            }
            pointer(x,y)
        }
    }
    suspend fun input(entry:SkyEntry):String?=withContext(Dispatchers.Main.immediate){
        check(!closed)
        interrupting=false
        hide()
        if(!expanded)expandTools(true)
        if(entry!=SkyEntry.Voice)return@withContext typeTask()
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
            controls()
            place()
            editor.setText(draft)
            editor.setSelection(editor.length())
            editor.visibility=View.VISIBLE
            bar.flags=(flags and LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or LayoutParams.FLAG_NOT_TOUCH_MODAL
            bar.softInputMode=LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            wm.updateViewLayout(panel,bar)
            editor.requestFocus()
            return wait.await().also {draft=if(it==null)editor.text.toString() else ""}
        }finally {
            editing=false
            inputWait=null
            controls()
            ime.hideSoftInputFromWindow(editor.windowToken,0)
            editor.clearFocus()
            editor.visibility=View.GONE
            editor.text.clear()
            hide()
            bar.flags=flags
            bar.softInputMode=LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            place()
        }
    }

    private suspend fun dictate():String?=kotlinx.coroutines.coroutineScope {
        check(voiceEnabled && !closed)
        val wait=CompletableDeferred<String?>()
        inputWait=wait
        controls()
        var session:SpeechSession?=null
        var observer:Job?=null
        val options=SpeechOptions(context)
        val system=options.system
        val preferred=options.preferred
        lateinit var listen:(SpeechEngine)->Unit
        fun systemOption(){
            voiceButton("mic","使用系统语音识别"){preferSystem=true;listen(SpeechEngine.System)}
        }
        listen={engine->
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
                current.phases.collectLatest {phase->
                    when(phase){
                        SpeechPhase.Starting -> {delay(if(engine==SpeechEngine.Vosk)12000 else 5000);current.timeout()}
                        SpeechPhase.Listening -> {
                            message.text="请说话 · 点标题取消"
                            voiceButton("check","结束听写"){current.finish()}
                            kotlinx.coroutines.withTimeoutOrNull(45000){
                                current.previews.collect {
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
                            if(system && engine!=SpeechEngine.System){
                                feedback("可使用系统识别，语音服务可能联网处理音频。")
                                systemOption()
                            }else {
                                feedback("")
                                voiceButton("refresh","重试"){listen(engine)}
                            }
                        }
                        SpeechPhase.Closed -> Unit
                    }
                }
            }
            current.start(context,engine)
        }
        try {
            when{
                !hasMicrophonePermission(context)->{toKeyboard=true;wait.complete(null)}
                preferSystem && system->listen(SpeechEngine.System)
                preferred!=null && preferred!=SpeechEngine.System->listen(preferred)
                system->{
                    message.text="系统语音输入"
                    feedback("系统语音服务可能联网处理音频。点麦克风开始，说完自动执行。")
                    systemOption()
                }
                else->{toKeyboard=true;wait.complete(null)}
            }
            wait.await()
        } finally {
            observer?.cancel()
            session?.close()
            inputWait=null
            controls()
            feedback(latestOutput)
            hide()
        }
    }

    suspend fun idle(answer:String="")=withContext(Dispatchers.Main.immediate){
        result(answer,true)
        waitingForTask=true
    }

    fun result(text:String,continuing:Boolean=false){
        waitingForTask=false
        hide()
        resumeTask.visibility=View.GONE
        ended=!continuing
        message.text=if(continuing)"AIDE · 等待指令" else "AIDE · 会话结束"
        if(text.isNotBlank())latestOutput=text.removePrefix("助手 · ").takeLast(4800)
        feedback(latestOutput)
        controls()
    }
    fun close(){
        decision?.complete(false)
        if(closed)return
        closed=true
        if(editing)ime.hideSoftInputFromWindow(editor.windowToken,0)
        inputWait?.cancel()
        requests.close()
        listOf(cursor,panel).forEach {if(it.isAttachedToWindow)runCatching {wm.removeViewImmediate(it)}}
    }
}
