package com.alky.aide

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.view.*
import android.view.WindowManager.LayoutParams
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

/** Only the compact capsule receives touches. Closing it never cancels the owner's work. */
internal object TaskOverlay {
    private var window:Capsule?=null

    fun render(task:TaskStatus?){
        if(task==null || window?.task!==task)hide()
        if(task==null)return
        val ctx=task.app
        runCatching {
            if(!ctx.getSharedPreferences("studio",0).getBoolean("taskOverlay",false) ||
                !Settings.canDrawOverlays(ctx) || phoneActive(ctx)){
                hide()
                return
            }
            val capsule=window ?: Capsule(task).also {window=it;it.show()}
            capsule.update()
        }.onFailure {hide()}
    }

    private fun phoneActive(ctx:Context)=SkyDeviceService.inConversation(ctx) ||
        ctx.getSystemService(NotificationManager::class.java).activeNotifications.any {it.notification.channelId=="sky_device"}

    private fun hide(){
        val prior=window ?: return
        window=null
        prior.remove()
    }

    private fun windowContext(ctx:Context):Context{
        if(Build.VERSION.SDK_INT<30)return ctx
        val display=ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) ?: return ctx
        return ctx.createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY,null)
    }

    @SuppressLint("RtlHardcoded","ClickableViewAccessibility")
    private class Capsule(val task:TaskStatus){
        private val ctx=windowContext(task.app)
        private val wm=ctx.getSystemService(WindowManager::class.java)
        private val night=when(ctx.getSharedPreferences("studio",0).getString("theme","跟随系统")){
            "深色"->true
            "浅色"->false
            else->ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES
        }
        private fun dp(value:Int)=(value*ctx.resources.displayMetrics.density).roundToInt()
        private val ink=if(night)Color.WHITE else Color.rgb(30,33,39)
        private val accent=if(night)Color.rgb(130,222,183) else Color.rgb(12,108,79)
        private val params=LayoutParams(dp(254),dp(58),LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT).apply {
                gravity=Gravity.TOP or Gravity.LEFT
                title=uiString(R.string.chat_task_background)
            }
        private val root=object:LinearLayout(ctx){
            override fun onConfigurationChanged(newConfig:Configuration){
                super.onConfigurationChanged(newConfig)
                post {if(window===this@Capsule)move(params.x,params.y)}
            }
        }
        private val summary=LinearLayout(ctx)
        private fun label(size:Int)=TextView(ctx).apply {
            textSize=size.toFloat()
            isSingleLine=true
            ellipsize=TextUtils.TruncateAt.END
            includeFontPadding=false
            setTextColor(ink)
        }
        private val title=label(12)
        private val stage=label(13)

        private fun action(key:String,label:String,onTap:()->Unit){
            val button=ImageButton(ctx).apply {
                contentDescription=label
                tooltipText=label
                background=null
                setImageDrawable(SkyIcon(key,if(key=="stop")accent else ink))
                scaleType=android.widget.ImageView.ScaleType.FIT_CENTER
                val pad=dp(14)
                setPadding(pad,pad,pad,pad)
                filterTouchesWhenObscured=true
                setOnClickListener {if(window===this@Capsule)onTap()}
            }
            root.addView(button,dp(48),dp(48))
        }

        fun show(){
            root.orientation=LinearLayout.HORIZONTAL
            root.gravity=Gravity.CENTER_VERTICAL
            root.background=GradientDrawable().apply {
                cornerRadius=dp(26).toFloat()
                setColor(if(night)Color.argb(247,36,38,42) else Color.argb(247,251,252,254))
                setStroke(dp(1),ColorUtils.setAlphaComponent(ink,30))
            }
            root.setPadding(dp(16),0,dp(5),0)
            title.typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            summary.orientation=LinearLayout.VERTICAL
            summary.gravity=Gravity.CENTER_VERTICAL
            summary.filterTouchesWhenObscured=true
            summary.addView(title)
            summary.addView(stage)
            summary.setOnClickListener {
                if(window===this)runCatching {ctx.startActivity(TaskAlerts.destination(ctx,0,task.target))}
            }
            drag()
            root.addView(summary,LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.MATCH_PARENT,1f))
            action("stop",uiString(R.string.chat_task_stop)){task.job.cancel()}
            action("close",uiString(R.string.chat_task_hide)){task.dismissed=true;hide()}
            move(Int.MAX_VALUE,ctx.resources.displayMetrics.heightPixels/5,attach=true)
            root.alpha=0f
            root.translationY=dp(-5).toFloat()
            root.animate().alpha(1f).translationY(0f).setDuration(160).start()
        }

        fun update(){
            title.text="AIDE · "+task.title
            title.setTextColor(if(task.prompt==null)accent else if(night)Color.rgb(255,198,119) else Color.rgb(142,85,8))
            stage.text=task.body
            summary.contentDescription=uiString(R.string.chat_overlay_chat, task.title, task.body)
        }

        private fun move(x:Int,y:Int,attach:Boolean=false){
            val bounds=ctx.resources.displayMetrics
            val width=bounds.widthPixels
            val height=bounds.heightPixels
            val margin=dp(8)
            params.width=minOf(dp(254),(width-2*margin).coerceAtLeast(dp(144)))
            params.x=x.coerceIn(margin,(width-params.width-margin).coerceAtLeast(margin))
            params.y=y.coerceIn(margin,(height-params.height-margin).coerceAtLeast(margin))
            if(attach)wm.addView(root,params)
            else runCatching {wm.updateViewLayout(root,params)}.onFailure {hide()}
        }

        private fun drag(){
            val threshold=ViewConfiguration.get(ctx).scaledTouchSlop
            var x=0f
            var y=0f
            var left=0
            var top=0
            var moved=false
            summary.setOnTouchListener {view,event->
                val dx=event.rawX-x
                val dy=event.rawY-y
                when(event.actionMasked){
                    MotionEvent.ACTION_DOWN->{
                        x=event.rawX;y=event.rawY;left=params.x;top=params.y;moved=false
                    }
                    MotionEvent.ACTION_MOVE->{
                        if(dx*dx+dy*dy>threshold*threshold)moved=true
                        if(moved)move(left+dx.roundToInt(),top+dy.roundToInt())
                    }
                    MotionEvent.ACTION_UP->if(!moved)view.performClick()
                    MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN->moved=true
                }
                true
            }
        }

        fun remove(){
            root.animate().cancel()
            runCatching {wm.removeViewImmediate(root)}
        }
    }
}
