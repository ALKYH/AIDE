package com.alky.aide

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent

/** This broker never calls an input API without a display and target uid.
 * If the ROM does not offer both constraints, setup fails before launch. */
internal class VirtualScreenInput(private val display:Int) {
    private val api=Class.forName("android.hardware.input.InputManagerGlobal")
    private val instance=api.getMethod("getInstance").invoke(null)
    private val inject=api.getMethod("injectInputEvent",InputEvent::class.java,Integer.TYPE,Integer.TYPE)
    private val setDisplay=InputEvent::class.java.getMethod("setDisplayId",Integer.TYPE)
    private val getDisplay=InputEvent::class.java.getMethod("getDisplayId")
    init {require(display>0)}

    private fun dispatch(event:InputEvent,uid:Int){
        setDisplay.invoke(event,display)
        check(getDisplay.invoke(event)==display){"输入屏幕不匹配"}
        check(inject.invoke(instance,event,1,uid)==true){"虚拟屏幕未接受输入"}
    }

    fun send(uid:Int,op:Int,x:Int,y:Int,endX:Int,endY:Int){
        val down=SystemClock.uptimeMillis()
        if(op==4){
            for(action in intArrayOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)){
                dispatch(KeyEvent(down,SystemClock.uptimeMillis(),action,KeyEvent.KEYCODE_BACK,0,0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,InputDevice.SOURCE_KEYBOARD),uid)
            }
            return
        }
        require(op==1 || op==2)
        require(x in 0..719 && y in 0..1279 && (op==1 || endX in 0..719 && endY in 0..1279)){"副屏坐标越界"}
        fun event(action:Int,px:Float,py:Float){
            val point=MotionEvent.PointerCoords().apply {
                this.x=px;this.y=py
                pressure=if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL)0f else 1f
                size=1f
            }
            val finger=MotionEvent.PointerProperties().apply {id=0;toolType=MotionEvent.TOOL_TYPE_FINGER}
            val motion=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,1,arrayOf(finger),arrayOf(point),
                0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0)
            try {dispatch(motion,uid)}finally {motion.recycle()}
        }
        event(MotionEvent.ACTION_DOWN,x.toFloat(),y.toFloat())
        try {
            if(op==1){
                SystemClock.sleep(35)
                event(MotionEvent.ACTION_UP,x.toFloat(),y.toFloat())
            }else{
                for(i in 1..20){
                    SystemClock.sleep(16)
                    val fraction=i/20f
                    event(MotionEvent.ACTION_MOVE,x+(endX-x)*fraction,y+(endY-y)*fraction)
                }
                event(MotionEvent.ACTION_UP,endX.toFloat(),endY.toFloat())
            }
        }catch(e:Exception){
            runCatching {event(MotionEvent.ACTION_CANCEL,x.toFloat(),y.toFloat())}
            throw e
        }
    }
}
