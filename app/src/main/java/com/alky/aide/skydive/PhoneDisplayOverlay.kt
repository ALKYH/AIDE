package com.alky.aide

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.*
import android.view.WindowManager.LayoutParams as Params
import android.widget.*
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Opt-in, non-focusable mirror on the main display. The session owns the screen and all input. */
@SuppressLint("RtlHardcoded", "ClickableViewAccessibility")
internal class PhoneDisplayOverlay(context:Context,private val session:PhoneDisplaySession,private val close:()->Unit) {
    private val ui=if(Build.VERSION.SDK_INT>=31){
        val primary=checkNotNull(context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
        context.createWindowContext(primary,Params.TYPE_APPLICATION_OVERLAY,null)
    }else context
    private val wm=ui.getSystemService(WindowManager::class.java)
    private val slop=ViewConfiguration.get(ui).scaledTouchSlop
    private fun dp(value:Int)=(value*ui.resources.displayMetrics.density).roundToInt()
    private val prefs=ui.getSharedPreferences("studio",0)
    private val dark=when(prefs.getString("theme","跟随系统")){
        "深色"->true
        "浅色"->false
        else->ui.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES
    }
    private fun color(light:String,night:String)=Color.parseColor(if(dark)night else light)
    private val paper=color("#FAFBFC","#232528")
    private val ink=color("#171A1F","#F4F6FA")
    private val muted=color("#5A626B","#B6BEC9")
    private val accent=run {
        val palette=prefs.getString("palette","AIDE")
        val seed=if(palette=="系统" && Build.VERSION.SDK_INT>=31)ui.getColor(android.R.color.system_accent1_500)
            else Color.parseColor("#"+(palettes[palette] ?: accentHex(prefs.getString("accentHex","").orEmpty()) ?: "14674F"))
        val base=if(dark)ColorUtils.blendARGB(seed,Color.WHITE,.48f) else seed
        readable(androidx.compose.ui.graphics.Color(base),androidx.compose.ui.graphics.Color(paper)).toArgb()
    }
    private fun rounded(tint:Int,radius:Int)=GradientDrawable().apply {
        setColor(tint)
        cornerRadius=dp(radius).toFloat()
    }
    private fun ripple(tint:Int)=RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink,32)),
        InsetDrawable(rounded(tint,24),dp(3)),null)
    private fun label(size:Int,tint:Int)=TextView(ui).apply {
        textSize=size.toFloat()
        setTextColor(tint)
        includeFontPadding=false
        gravity=Gravity.CENTER
        ellipsize=TextUtils.TruncateAt.END
        maxLines=1
    }
    private fun icon(name:String,description:String,tint:Int=ink,action:()->Unit)=ImageButton(ui).apply {
        contentDescription=description
        scaleType=ImageView.ScaleType.FIT_XY
        setImageDrawable(SkyIcon(name,tint))
        setPadding(dp(11),dp(11),dp(11),dp(11))
        background=ripple(ColorUtils.setAlphaComponent(tint,17))
        setOnClickListener {if(active())action()}
    }
    private fun button(title:String,action:()->Unit)=label(14,accent).apply {
        text=title
        contentDescription=title
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        background=ripple(ColorUtils.setAlphaComponent(accent,29))
        setOnClickListener {if(active())action()}
    }
    private val params=Params(0,0,Params.TYPE_APPLICATION_OVERLAY,
        Params.FLAG_NOT_FOCUSABLE or Params.FLAG_NOT_TOUCH_MODAL or Params.FLAG_SECURE or
            Params.FLAG_HARDWARE_ACCELERATED,PixelFormat.TRANSLUCENT).apply {
        gravity=Gravity.TOP or Gravity.LEFT
        softInputMode=Params.SOFT_INPUT_ADJUST_NOTHING
        title=uiString(R.string.chat_overlay_screen)
        if(Build.VERSION.SDK_INT>=30){
            setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            setFitInsetsIgnoringVisibility(true)
        }
    }
    private var scope:CoroutineScope?=null
    private var expanded=false
    private var maxWidth=0
    private var maxHeight=0
    private var edgeX=1f
    private var edgeY=.19f
    private val handle=label(12,accent).apply {
        gravity=Gravity.CENTER_VERTICAL
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        setPadding(dp(7),0,0,0)
    }
    private val collapse=icon("collapse",uiString(R.string.chat_overlay_collapse)){resize(false)}
    private val exit=icon("close",uiString(R.string.chat_overlay_hide)){close()}
    private val hint=label(12,muted).apply {maxLines=4;setPadding(dp(6),0,dp(6),0)}
    private val status=label(12,muted)
    private val back=icon("back",uiString(R.string.chat_phone_back_action)){if(touchable())session.back()}
    private val take=button(uiString(R.string.chat_phone_take)){if(session.prompt.value==null)session.takeover()}
    private val resume=button(uiString(R.string.chat_continue)){if(session.prompt.value==null)session.resume()}
    private val stop=icon("stop",uiString(R.string.chat_phone_stop),color("#B43B35","#FF9A95")){session.stop()}
    private val chat=button(uiString(R.string.chat_overlay_confirm)){
        if(session.prompt.value!=null)try {
            ui.startActivity(Intent(ui,Studio::class.java).setAction(TaskAlerts.route).putExtra("page",0)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            close()
        }catch(_:RuntimeException){Toast.makeText(ui,uiString(R.string.chat_overlay_prompt),Toast.LENGTH_SHORT).show()}
    }
    private val controls=LinearLayout(ui).apply {
        gravity=Gravity.CENTER
        addView(back,dp(42),dp(42))
        for(button in listOf(take,resume,chat))addView(button,LinearLayout.LayoutParams(0,dp(44),1f))
        addView(stop,dp(42),dp(42))
    }
    private var drawn:Bitmap?=null
    private var drawnWindow:Int?=null
    private var stamped=0L
    private var downWindow:Int?=null
    private val surface=object:ImageView(ui){
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            val shown=(drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            drawn=shown
            drawnWindow=session.windowToken.takeIf {shown!=null && session.frame.value===shown}
            if(downWindow!=drawnWindow)downWindow=null
        }
    }.apply {
        scaleType=ImageView.ScaleType.FIT_XY
        contentDescription=uiString(R.string.chat_preview_live)
        setOnTouchListener {_,event->gesture(event)}
    }
    private val stage=FrameLayout(ui).apply {
        background=rounded(ColorUtils.setAlphaComponent(ink,14),13)
        clipToOutline=true
        addView(surface,FrameLayout.LayoutParams(1,1,Gravity.CENTER))
        addView(hint,Params.MATCH_PARENT,Params.MATCH_PARENT)
    }
    private val root=object:LinearLayout(ui){
        // Cancel the child stream before Android can split a second finger into
        // an independent title drag or button press while a gesture is held.
        override fun onInterceptTouchEvent(event:MotionEvent)=event.pointerCount>1 || super.onInterceptTouchEvent(event)
        override fun onConfigurationChanged(newConfig:Configuration){
            super.onConfigurationChanged(newConfig)
            if(scope!=null)post {if(active())resize(expanded,false)}
        }
    }.apply {
        orientation=LinearLayout.VERTICAL
        filterTouchesWhenObscured=true
        background=rounded(ColorUtils.setAlphaComponent(paper,241),20).apply {
            setStroke(1,ColorUtils.setAlphaComponent(ink,34))
        }
        clipToOutline=true
        elevation=dp(9).toFloat()
        addView(LinearLayout(ui).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(handle,LinearLayout.LayoutParams(0,Params.MATCH_PARENT,1f))
            addView(collapse,dp(40),dp(40))
            addView(exit,dp(40),dp(40))
        },Params.MATCH_PARENT,dp(42))
        addView(stage,LinearLayout.LayoutParams(Params.MATCH_PARENT,0,1f))
        addView(status,Params.MATCH_PARENT,dp(24))
        addView(controls,Params.MATCH_PARENT,dp(44))
    }

    init {
        for(view in listOf(handle,stage)){
            view.setOnClickListener {if(active() && !expanded)resize(true)}
            view.setOnTouchListener {v,e->(v===handle || !expanded) && drag(v,e)}
        }
    }
    private fun active()=scope!=null && PhoneDisplayControl.session.value===session

    fun show(){
        if(scope!=null)return
        check(Build.VERSION.SDK_INT>=34 && Settings.canDrawOverlays(ui)){"请允许 AIDE 显示悬浮窗"}
        check(PhoneDisplayControl.session.value===session){"虚拟屏会话已结束"}
        resize(false,false)
        wm.addView(root,params)
        val job=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        scope=job
        job.launch {
            combine(session.manual,session.paused,session.canResume,session.status,session.prompt){_,_,_,_,_->Unit}
                .collect {if(active())render()}
        }
        job.launch {
            session.prompt.collectLatest {prompt->
                clearImage()
                if(prompt==null)session.frame.collect {bitmap->
                    if(active() && session.prompt.value==null){
                        if(bitmap==null || bitmap.isRecycled)clearImage()
                        else {
                            stamped=SystemClock.elapsedRealtime()
                            surface.setImageBitmap(bitmap)
                            hint.isVisible=false
                        }
                    }
                }
            }
        }
    }

    fun dismiss(){
        scope?.cancel()
        scope=null
        root.animate().cancel()
        clearImage()
        if(root.parent!=null)runCatching {wm.removeViewImmediate(root)}
    }

    private fun clearImage(){
        downWindow=null
        drawnWindow=null
        drawn=null
        surface.setImageDrawable(null)
        hint.isVisible=true
    }
    private fun render(){
        val prompt=session.prompt.value
        val manual=session.manual.value
        val ready=session.canResume.value
        val paused=session.paused.value
        val state=when {
            prompt!=null->uiString(R.string.chat_phone_pending)
            manual->if(ready)uiString(R.string.chat_phone_manual) else uiString(R.string.chat_phone_taking)
            paused!=null->uiString(R.string.chat_paused)
            else->uiString(R.string.chat_executing)
        }
        handle.text=if(expanded)uiString(R.string.chat_virtual)+" · "+state else state
        handle.contentDescription=if(expanded)uiString(R.string.chat_overlay_drag) else uiString(R.string.chat_overlay_zoom, state)
        stage.contentDescription=if(expanded)null else uiString(R.string.chat_preview_zoom)
        if(prompt!=null || !manual || !ready)downWindow=null
        if(prompt!=null)clearImage()
        hint.text=when {
            prompt==null->uiString(R.string.chat_overlay_wait)
            expanded->prompt.take(100)
            else->uiString(R.string.chat_overlay_tap)
        }
        status.text=when {
            prompt!=null->uiString(R.string.chat_overlay_review)
            manual && ready->uiString(R.string.chat_overlay_manual)
            else->paused ?: chatLabel(session.status.value)
        }
        controls.isVisible=expanded
        collapse.isVisible=expanded
        status.isVisible=expanded
        back.isVisible=manual && prompt==null
        back.isEnabled=ready
        take.isVisible=!manual && prompt==null
        resume.isVisible=(manual || paused!=null) && prompt==null
        resume.isEnabled=ready
        resume.alpha=if(ready)1f else .48f
        stop.isVisible=prompt==null
        chat.isVisible=prompt!=null
    }

    /** Layout coordinates are relative to the inset-safe frame, including on rotation. */
    private fun resize(large:Boolean,animate:Boolean=true){
        if(Build.VERSION.SDK_INT<30)return
        downWindow=null
        dragging=false
        val metrics=wm.currentWindowMetrics
        val insets=metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        maxWidth=metrics.bounds.width()-insets.left-insets.right
        maxHeight=metrics.bounds.height()-insets.top-insets.bottom
        val padding=dp(if(large)8 else 6)
        val width=minOf(maxWidth-dp(16),dp(if(large)276 else 110))
        val extra=dp(if(large)110 else 42)+padding
        val picture=minOf((width-2*padding)*16/9,maxHeight-extra-dp(16))
        if(width<=0 || picture<=0){if(scope!=null){close();return}else error("可用屏幕空间不足")}
        params.width=width
        params.height=picture+extra
        expanded=large
        root.setPadding(padding,0,padding,padding)
        surface.layoutParams=FrameLayout.LayoutParams(picture*9/16,picture,Gravity.CENTER)
        render()
        // Keep a parked window on the same edge after expansion, collapse or rotation.
        position(dp(8)+(edgeX*(maxWidth-width-dp(8)*2)).roundToInt(),
            dp(8)+(edgeY*(maxHeight-params.height-dp(8)*2)).roundToInt())
        if(animate && active()){
            root.animate().cancel()
            root.alpha=.66f
            root.scaleX=.93f
            root.scaleY=.93f
            root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(185).withEndAction {
                if(active())root.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            }.start()
        }
    }
    private fun position(x:Int,y:Int,remember:Boolean=false){
        params.x=x.coerceIn(dp(8),maxOf(dp(8),maxWidth-params.width-dp(8)))
        params.y=y.coerceIn(dp(8),maxOf(dp(8),maxHeight-params.height-dp(8)))
        if(remember){
            val rangeX=maxWidth-params.width-dp(8)*2
            val rangeY=maxHeight-params.height-dp(8)*2
            if(rangeX>0)edgeX=(params.x-dp(8)).toFloat()/rangeX
            if(rangeY>0)edgeY=(params.y-dp(8)).toFloat()/rangeY
        }
        if(scope!=null)try {wm.updateViewLayout(root,params)}catch(_:RuntimeException){close()}
    }
    private var startX=0f
    private var startY=0f
    private var anchorX=0
    private var anchorY=0
    private var moved=false
    private var dragging=false
    private fun drag(view:View,event:MotionEvent):Boolean {
        if(event.pointerCount!=1 || event.actionMasked==MotionEvent.ACTION_CANCEL){dragging=false;return true}
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN->{
                startX=event.rawX;startY=event.rawY
                anchorX=params.x;anchorY=params.y
                moved=false;dragging=true
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP->if(dragging && active()){
                val x=event.rawX-startX
                val y=event.rawY-startY
                if(hypot(x,y)>slop)moved=true
                if(moved)position(anchorX+x.roundToInt(),anchorY+y.roundToInt(),remember=true)
                if(event.actionMasked==MotionEvent.ACTION_UP){
                    dragging=false
                    if(!moved)view.performClick()
                }
            }
        }
        return true
    }
    // A fresher frame from the same verified window can arrive during a swipe.
    // Reject the old window immediately, but do not lose the gesture between draws.
    private fun touchable():Boolean=active() && expanded && root.scaleX==1f && session.prompt.value==null && session.manual.value &&
        session.canResume.value && drawnWindow!=null && session.windowToken==drawnWindow &&
        drawn!=null && session.frame.value!=null && SystemClock.elapsedRealtime()-stamped in 0L..1400L
    private fun gesture(event:MotionEvent):Boolean {
        if(!expanded)return false
        val x=event.x
        val y=event.y
        if(!touchable() || event.pointerCount!=1 || event.actionMasked==MotionEvent.ACTION_CANCEL ||
            x<0 || x>=surface.width || y<0 || y>=surface.height){
            downWindow=null
            return true
        }
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN->{
                downWindow=drawnWindow
                startX=x;startY=y;moved=false
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP->{
                if(downWindow==null || downWindow!=drawnWindow)return true
                val swipe=hypot(x-startX,y-startY)>slop
                if(event.actionMasked==MotionEvent.ACTION_UP){
                    downWindow=null
                    if(!swipe && (moved || event.eventTime-event.downTime>=ViewConfiguration.getLongPressTimeout()))return true
                    session.gesture(startX/surface.width,startY/surface.height,
                        (if(swipe)x else startX)/surface.width,(if(swipe)y else startY)/surface.height)
                }else moved=moved || swipe
            }
        }
        return true
    }
}
