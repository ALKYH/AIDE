package com.alky.aide

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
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
    private val settings=context.getSharedPreferences("studio",0)
    private val night=when(settings.getString("theme","跟随系统")){
        "深色"->true
        "浅色"->false
        else->context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES
    }
    private fun shade(day:String,dark:String)=Color.parseColor(if(night)dark else day)
    private val paper=shade("#FAFBFC","#232528")
    private val ink=shade("#181B20","#F5F6F8")
    private val secondary=shade("#59616B","#B7BEC8")
    private val accent=run {
        val key=settings.getString("palette","AIDE")
        val seed=if(key=="系统" && Build.VERSION.SDK_INT>=31)context.getColor(android.R.color.system_accent1_500)
            else Color.parseColor("#"+(palettes[key] ?: accentHex(settings.getString("accentHex","").orEmpty()) ?: "14674F"))
        val base=if(night)ColorUtils.blendARGB(seed,Color.WHITE,.48f) else seed
        readable(androidx.compose.ui.graphics.Color(base),androidx.compose.ui.graphics.Color(paper)).toArgb()
    }
    private val accentBg=ColorUtils.blendARGB(paper,accent,if(night).19f else .11f)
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
    private val cardWidth=minOf(width-dp(24),dp(324))
    private var observer:PhoneRoundObserver?=null
    private var latestRound:PhoneRound?=null
    private var notice=""
    private val promptLine=label(13,secondary).apply {
        maxLines=2
        ellipsize=TextUtils.TruncateAt.END
    }
    private val replyLine=label(14,ink).apply {
        maxLines=3
        setLineSpacing(dp(2).toFloat(),1f)
        ellipsize=TextUtils.TruncateAt.END
    }
    private val caption=label(12,accent).apply {
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private val roundView=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        setPadding(dp(6),dp(5),dp(6),dp(7))
        background=round(ColorUtils.blendARGB(paper,accent,if(night).09f else .055f),16)
        visibility=View.GONE
        for(line in listOf(caption,promptLine,replyLine))addView(line,LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
    }
    private fun updateRound(round:PhoneRound?){
        if(closed)return
        latestRound=round
        val visible=round!=null && decision==null && inputWait==null && !ended
        roundView.visibility=if(visible)View.VISIBLE else View.GONE
        if(round==null){
            promptLine.text=""
            replyLine.text=""
            return
        }
        caption.text=when(round.state){
            "failed"->uiString(R.string.chat_overlay_failed)
            "stopped"->uiString(R.string.chat_overlay_stopped)
            "ok"->uiString(R.string.chat_overlay_done)
            else->uiString(R.string.chat_overlay_turn)
        }
        promptLine.text=round.question
        val changed=replyLine.text.toString()!=round.answer
        replyLine.text=round.answer
        replyLine.visibility=if(round.answer.isBlank())View.GONE else View.VISIBLE
        if(changed && visible && expanded && round.answer.isNotBlank()){
            replyLine.animate().cancel()
            replyLine.alpha=.45f
            replyLine.translationY=dp(3).toFloat()
            replyLine.animate().alpha(1f).translationY(0f).setDuration(175).start()
        }
        if(waitingForTask && visible && resumeTask.visibility!=View.VISIBLE)feedback(notice)
    }
    fun follow(binding:SkyBinding){
        observer?.close()
        val subscription=PhoneRoundObserver(context,binding,::updateRound,stop)
        observer=subscription
        subscription.start()
    }
    private fun place(){
        if(closed)return
        val size=if(expanded)cardWidth else dp(52)
        val x=if(expanded)anchorX+(dp(52)-size)/2 else anchorX
        val y=if(editing)dp(42) else anchorY
        bar.x=x.coerceIn(dp(8),maxOf(dp(8),width-size-dp(8)))
        val panelHeight=if(expanded)maxOf(dp(120),panel.height) else dp(52)
        bar.y=y.coerceIn(dp(38),maxOf(dp(38),height-panelHeight-dp(66)))
        bar.width=size
        if(panel.isAttachedToWindow)wm.updateViewLayout(panel,bar)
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
        ViewCompat.replaceAccessibilityAction(view,AccessibilityActionCompat.ACTION_LONG_CLICK,uiString(R.string.chat_phone_stop)){_,_->stop();true}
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
        message.text=uiString(R.string.chat_overlay_pause)
        requests.trySend(entry)
    }
    private var listening=false
    fun listening(active:Boolean){
        listening=active
        if(!closed && !interrupting)message.text=summary(if(active)uiString(R.string.chat_overlay_speak) else uiString(R.string.chat_task_executing))
    }
    fun spoken(text:String){draft=text.take(1200)}
    fun keepDraft(text:String,reason:String){
        spoken(text)
        notice=uiString(R.string.chat_overlay_saved, reason)
    }
    fun interruptSpeech(){request(SkyEntry.Speech)}
    private fun summary(value:String)=(if(listening)uiString(R.string.chat_overlay_mic)+" · " else "")+title+" · "+value
    private val feedback=label(14,secondary).apply {
        maxLines=5
        setLineSpacing(dp(2).toFloat(),1f)
        movementMethod=ScrollingMovementMethod()
        visibility=View.GONE
    }
    private var latestOutput=""
    private var voiceAction:(()->Unit)?=null
    private val keyboard=icon("keyboard",uiString(R.string.chat_overlay_type)).apply {
        setOnClickListener {
            val wait=inputWait
            when {
                editing -> sendText()
                wait==null -> request(SkyEntry.Keyboard)
                else -> {toKeyboard=true;wait.complete(null)}
            }
        }
    }
    private val returnHome=icon("returnApp",uiString(R.string.chat_overlay_return),accent,accentBg).apply {
        setOnClickListener {
            if(waitingForTask && !interrupting && inputWait==null){
                returnToChat()
                return@setOnClickListener
            }
            try {
                context.startActivity(Intent(context,Studio::class.java).setAction(TaskAlerts.route).putExtra("page",0).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }catch(_:RuntimeException){
                Toast.makeText(context,uiString(R.string.chat_overlay_launcher),Toast.LENGTH_SHORT).show()
            }finally {stop()}
        }
    }
    private val voice=icon("mic",uiString(R.string.chat_speech)).apply {
        setOnClickListener {
            val wait=inputWait
            when {
                editing -> wait?.complete(null)
                wait!=null -> voiceAction?.invoke() ?: wait.complete(null)
                !voiceEnabled -> Toast.makeText(context,uiString(R.string.chat_overlay_voice),Toast.LENGTH_SHORT).show()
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
        hint=uiString(R.string.chat_overlay_task)
        contentDescription=uiString(R.string.chat_overlay_input)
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
        if(value.isNotEmpty())inputWait?.complete(value) else message.text=uiString(R.string.chat_overlay_empty)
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
        notice=""
        hide()
        title="AIDE"
        message.text=summary(uiString(R.string.chat_task_executing))
        latestOutput=if(latestRound==null)uiString(R.string.chat_overlay_user, phoneExcerpt(value,180)) else ""
        feedback(latestOutput)
        controls()
    }
    suspend fun app(name:String)=withContext(Dispatchers.Main.immediate){title=name.take(14)}

    private val bubble=ImageButton(context).apply {
        background=RippleDrawable(ColorStateList.valueOf(0x35FFFFFF),
            GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(
                Color.parseColor("#26996F"),Color.parseColor("#096045"))).apply {shape=GradientDrawable.OVAL},null)
        scaleType=ImageView.ScaleType.FIT_XY
        setPadding(0,0,0,0)
        setImageResource(R.drawable.studio_mark)
        contentDescription=uiString(R.string.chat_overlay_expand)
        filterTouchesWhenObscured=true
        setOnClickListener {expandTools(true)}
        draggable(this)
    }
    private val resumeTask=label(15,accent).apply {
        text=uiString(R.string.chat_overlay_resume)
        gravity=Gravity.CENTER
        background=round(accentBg,16)
        visibility=View.GONE
        filterTouchesWhenObscured=true
        setOnClickListener {request(SkyEntry.Resume)}
    }
    suspend fun pauseTask(reason:String)=withContext(Dispatchers.Main.immediate){
        result(reason,true)
        message.text=uiString(R.string.chat_overlay_paused)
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
            text=if(allow)uiString(R.string.chat_overlay_step) else uiString(R.string.chat_reject)
            gravity=Gravity.CENTER
            filterTouchesWhenObscured=true
            setOnClickListener {decision?.complete(allow)}
        },LinearLayout.LayoutParams(0,dp(48),1f))
    }
    suspend fun approve(prompt:SkyPrompt)=withContext(Dispatchers.Main.immediate){
        check(!closed && !interrupting)
        val wait=CompletableDeferred<Boolean>()
        decision=wait
        updateRound(latestRound)
        try {
            feedback(prompt.detail)
            approval.visibility=View.VISIBLE
            expandTools(true)
            kotlinx.coroutines.withTimeoutOrNull(45000){wait.await()}==true
        }finally{
            decision=null
            approval.visibility=View.GONE
            feedback(latestOutput)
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
        keyboard.alpha=if(ended || decision!=null).38f else 1f
        voice.alpha=if(ended || decision!=null || !voiceEnabled && !editing).38f else 1f
        if(inputWait!=null)resumeTask.visibility=View.GONE
        if(editing){
            keyboard.symbol("send",uiString(R.string.chat_overlay_submit),accent)
            voice.symbol("close",uiString(R.string.chat_overlay_cancel))
        }else{
            keyboard.symbol("keyboard",uiString(R.string.chat_overlay_type))
            if(inputWait!=null)voice.symbol("close",uiString(R.string.chat_overlay_cancel_voice))
            else voice.symbol("mic",uiString(R.string.chat_speech))
        }
        header.contentDescription=if(inputWait==null)uiString(R.string.chat_overlay_tools) else if(editing)uiString(R.string.chat_overlay_cancel_type) else uiString(R.string.chat_overlay_cancel_voice)
        returnHome.symbol("returnApp",if(!waitingForTask && !ended && observer!=null)uiString(R.string.chat_overlay_home) else uiString(R.string.chat_overlay_return),accent)
        keyboard.isEnabled=!ended && decision==null
        voice.isEnabled=!ended && decision==null
        endAction.text=if(ended || waitingForTask)uiString(R.string.chat_close) else uiString(R.string.chat_stop)
        endAction.contentDescription=if(ended || waitingForTask)uiString(R.string.chat_overlay_exit) else uiString(R.string.chat_phone_stop)
        updateRound(latestRound)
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
    private val endAction=label(13,secondary).apply {
        gravity=Gravity.CENTER
        background=RippleDrawable(ColorStateList.valueOf(0x25000000),android.graphics.drawable.InsetDrawable(
            round(muted,15),0,dp(7),0,dp(7)),null)
        filterTouchesWhenObscured=true
        setOnClickListener {stop()}
    }
    private val header=LinearLayout(context).apply {
        gravity=Gravity.CENTER_VERTICAL
        addView(View(context).apply {background=round(accent,5)},LinearLayout.LayoutParams(dp(7),dp(7)).apply {
            marginStart=dp(7)
        })
        addView(message,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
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
        addView(View(context).apply {background=round(shade("#C6CDD0","#62686C"),2)},
            LinearLayout.LayoutParams(dp(32),dp(4)).apply {gravity=Gravity.CENTER_HORIZONTAL})
        addView(LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(header,LinearLayout.LayoutParams(0,LayoutParams.MATCH_PARENT,1f))
            addView(endAction,LinearLayout.LayoutParams(dp(56),dp(46)).apply {marginEnd=dp(4)})
        },LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT)
        addView(roundView,LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(3),dp(1),dp(3),dp(3))
        })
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
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS or LayoutParams.FLAG_SECURE,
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
            text=uiString(R.string.chat_overlay_paste);setTextColor(ink);background=round(paper)
            setPadding(dp(18),dp(12),dp(18),dp(12))
        }
        val p=params(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT).apply {
            flags=LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_ALT_FOCUSABLE_IM or LayoutParams.FLAG_SECURE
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
        }.onFailure {Toast.makeText(context,uiString(R.string.chat_overlay_result),Toast.LENGTH_SHORT).show()}
    }
    fun show(open:Boolean=false){
        message.text=summary(uiString(R.string.chat_overlay_connecting))
        // Size an empty desktop launch before attaching the window. Otherwise
        // WindowManager briefly stretches a bubble frame into the card bounds.
        if(open)expandTools(true)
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
        message.text=summary(chatLabel(text))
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
            SkyTool.Tap -> if(button.isNullOrBlank())detail else uiString(R.string.chat_overlay_button, button)
            SkyTool.Swipe -> {
                val dx=action.coordinates.getValue("endX")-action.coordinates.getValue("x")
                val dy=action.coordinates.getValue("endY")-action.coordinates.getValue("y")
                val direction=if(kotlin.math.abs(dx)>kotlin.math.abs(dy)){
                    if(dx>0)uiString(R.string.chat_direction_right) else uiString(R.string.chat_direction_left)
                }else if(dy>0)uiString(R.string.chat_direction_down) else uiString(R.string.chat_direction_up)
                uiString(R.string.chat_overlay_swipe, direction, detail.removePrefix("滑动 "))
            }
            else -> detail
        })
        if(x!=null && y!=null){
            val targetY=y*(height-1)/799
            val targetX=x*(width-1)/479
            val endX=(action.coordinates["endX"] ?: x)*(width-1)/479
            val endY=(action.coordinates["endY"] ?: y)*(height-1)/799
            val path=Rect(minOf(targetX,endX),minOf(targetY,endY),maxOf(targetX,endX)+1,maxOf(targetY,endY)+1)
            path.inset(-dp(8),-dp(8))
            if(Rect.intersects(mask(),path)){
                anchorY=if(path.centerY()<height/2)height-dp(120) else dp(42)
                if(path.height()>height/2)anchorX=if(path.centerX()<width/2)width-dp(64) else dp(12)
                place()
                // Wait for WindowManager before the input preflight sees the old overlay.
                delay(48)
            }
            pointer(x,y)
        }
    }
    suspend fun input(entry:SkyEntry):String?=withContext(Dispatchers.Main.immediate){
        check(!closed)
        interrupting=false
        notice=""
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
            message.text=uiString(R.string.chat_overlay_input_task)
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
            voiceButton("mic",uiString(R.string.chat_overlay_system)){preferSystem=true;listen(SpeechEngine.System)}
        }
        listen={engine->
            observer?.cancel()
            session?.close()
            hide()
            feedback("")
            message.text=uiString(R.string.chat_speech_preparing)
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
                            message.text=uiString(R.string.chat_overlay_dictate)
                            voiceButton("check",uiString(R.string.chat_overlay_end_speech)){current.finish()}
                            kotlinx.coroutines.withTimeoutOrNull(45000){
                                current.previews.collect {
                                    if(current.phase==SpeechPhase.Listening)feedback(it)
                                }
                            }
                            current.finish()
                        }
                        SpeechPhase.Finishing -> {
                            message.text=uiString(R.string.chat_speech_processing)
                            hide()
                            delay(12000)
                            current.timeout()
                        }
                        SpeechPhase.Failed -> {
                            hide()
                            message.text=chatLabel(current.error)
                            if(system && engine!=SpeechEngine.System){
                                feedback(uiString(R.string.chat_overlay_system_warning))
                                systemOption()
                            }else {
                                feedback("")
                                voiceButton("refresh",uiString(R.string.chat_retry)){listen(engine)}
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
                    message.text=uiString(R.string.chat_overlay_speech)
                    feedback(uiString(R.string.chat_overlay_speech_info))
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
        controls()
        if(notice.isNotBlank())feedback(notice)
    }

    fun result(text:String,continuing:Boolean=false){
        waitingForTask=false
        hide()
        resumeTask.visibility=View.GONE
        ended=!continuing
        message.text=if(continuing)uiString(R.string.chat_overlay_ready) else uiString(R.string.chat_overlay_end)
        if(text.isNotBlank())latestOutput=when {
            observer==null -> text.removePrefix("助手 · ").takeLast(4800)
            continuing && latestRound!=null && !text.startsWith("尚未完成") -> ""
            else -> phoneExcerpt(text.removePrefix("助手 · "),320)
        }
        feedback(latestOutput)
        controls()
    }
    fun close(){
        decision?.complete(false)
        if(closed)return
        closed=true
        observer?.close()
        observer=null
        card.animate().cancel()
        replyLine.animate().cancel()
        if(editing)ime.hideSoftInputFromWindow(editor.windowToken,0)
        inputWait?.cancel()
        requests.close()
        listOf(cursor,panel).forEach {if(it.isAttachedToWindow)runCatching {wm.removeViewImmediate(it)}}
    }
}
