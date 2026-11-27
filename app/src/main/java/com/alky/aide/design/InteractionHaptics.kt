package com.alky.aide

import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.os.VibratorManager
import android.os.VibrationEffect
import android.os.VibrationAttributes
import android.provider.Settings
import androidx.annotation.RequiresApi
import android.view.HapticFeedbackConstants as Feedback
import android.view.View
import androidx.compose.runtime.*
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView

internal enum class TouchCue { On, Off, Detent, Limit, SelectText, Type, Open, Close, Success, Failure }

internal class InteractionHaptics(private val view: View, private val store: SharedPreferences) {
    private val texture by lazy {
        if(Build.VERSION.SDK_INT>=33)TextTexture.create(view) else null
    }
    private var lastText = -100L
    private var lastDetent = -100L
    private var quietTextUntil = 0L
    fun enabled() = store.getString("interactionHaptics","开") == "开"
    fun play(cue: TouchCue) {
        if (!enabled() || !view.isShown || !view.hasWindowFocus()) return
        val now = SystemClock.uptimeMillis()
        when (cue) {
            TouchCue.SelectText, TouchCue.Type -> {
                if (store.getString("textHaptics","开") != "开" || now < quietTextUntil || now-lastText < 48) return
                lastText=now
                if(Build.VERSION.SDK_INT>=33 && texture!=null){
                    if(view.isHapticFeedbackEnabled && Settings.System.getInt(view.context.contentResolver,
                            Settings.System.HAPTIC_FEEDBACK_ENABLED,1)!=0)texture?.play(cue)
                    return
                }
            }
            TouchCue.Detent -> {
                if (now-lastDetent < 32) return
                lastDetent=now
            }
            TouchCue.Success, TouchCue.Failure -> quietTextUntil=now+145
            else -> Unit
        }
        val modern = Build.VERSION.SDK_INT >= 34
        val effect = when (cue) {
            TouchCue.On -> if (modern) Feedback.TOGGLE_ON else Feedback.VIRTUAL_KEY
            TouchCue.Off -> if (modern) Feedback.TOGGLE_OFF else Feedback.CLOCK_TICK
            TouchCue.Detent -> if (modern) Feedback.SEGMENT_TICK else Feedback.CLOCK_TICK
            TouchCue.Limit -> if (modern) Feedback.GESTURE_THRESHOLD_ACTIVATE else Feedback.VIRTUAL_KEY
            TouchCue.SelectText -> Feedback.TEXT_HANDLE_MOVE
            TouchCue.Type -> if (modern) Feedback.SEGMENT_FREQUENT_TICK else Feedback.TEXT_HANDLE_MOVE
            TouchCue.Open -> if (Build.VERSION.SDK_INT >= 30) Feedback.GESTURE_START else Feedback.VIRTUAL_KEY
            TouchCue.Close -> if (Build.VERSION.SDK_INT >= 30) Feedback.GESTURE_END else Feedback.CLOCK_TICK
            TouchCue.Success -> if (Build.VERSION.SDK_INT >= 30) Feedback.CONFIRM else Feedback.VIRTUAL_KEY
            TouchCue.Failure -> if (Build.VERSION.SDK_INT >= 30) Feedback.REJECT else Feedback.LONG_PRESS
        }
        view.performHapticFeedback(effect)
    }
}

// A short low tick keeps letters distinct on actuators with amplitude-scaled primitives.
@RequiresApi(33)
private class TextTexture(private val vibrator:android.os.Vibrator) {
    private val attributes=VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
    private fun tick(strength:Float)=VibrationEffect.startComposition()
        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK,strength).compose()
    private val letter=tick(.16f)
    private val handle=tick(.28f)
    fun play(cue:TouchCue){vibrator.vibrate(if(cue==TouchCue.Type)letter else handle,attributes)}
    companion object {
        fun create(view:View):TextTexture? {
            val motor=view.context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return null
            return if(motor.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK))TextTexture(motor) else null
        }
    }
}

internal val LocalTouch = staticCompositionLocalOf<InteractionHaptics?> { null }

@Composable
internal fun AideHapticProvider(store: SharedPreferences, content: @Composable ()->Unit) {
    val view=LocalView.current
    val platform=LocalHapticFeedback.current
    val touch=remember(view,store){InteractionHaptics(view,store)}
    val selection=remember(platform,touch){object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            if (hapticFeedbackType == HapticFeedbackType.TextHandleMove) touch.play(TouchCue.SelectText)
            else if (touch.enabled()) platform.performHapticFeedback(hapticFeedbackType)
        }
    }}
    CompositionLocalProvider(LocalTouch provides touch, LocalHapticFeedback provides selection,content=content)
}
