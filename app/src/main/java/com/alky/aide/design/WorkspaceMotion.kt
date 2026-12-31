package com.alky.aide

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal val LocalWorkspaceMotion=staticCompositionLocalOf<WorkspaceMotion?> {null}

internal data class WorkspaceReturn(
    val thread:String?,val draft:String,val reference:String,val files:List<ChatAttachment>,
    val documents:List<DeviceChatFile>,val folder:DeviceChatFolder?,val section:String,val preview:String,
    val resumeReference:String=""
)

internal data class WorkspaceDestination(
    val id:String?,val device:Boolean,val fromTab:Int,val toTab:Int,
    val settingsPage:String,val origin:String,val title:String,
    val resume:WorkspaceReturn
)

internal fun Float.part(start:Float,end:Float):Float=((this-start)/(end-start)).coerceIn(0f,1f)
internal fun Float.ease():Float=this*this*(3f-2f*this)

/** Lives above the project key. Only one workspace, model session and set of
 * activity-result callbacks is ever mounted. No screen is cached at rest. */
@Stable
internal class WorkspaceMotion {
    private val clock=Animatable(0f)
    val fraction:State<Float> = clock.asState()
    var active by mutableStateOf(false)
        private set
    val locked get()=active
    suspend fun awaitIdle(){
        if(active)snapshotFlow {active}.first { !it }
    }
    // True only for the destination's first composition. The original page
    // stays mounted until preparation finishes; input unlocks only after entry.
    var mounting by mutableStateOf(false)
        private set
    var arrived by mutableStateOf(false)
        private set
    var fromTab=0
        private set
    var toTab=0
        private set
    var oldTitle=""
        private set
    var nextTitle=""
        private set
    var fromDevice=false
        private set
    var toDevice=false
        private set
    val direction get()=if(toDevice || fromDevice==toDevice)1f else -1f
    // Equality gates keep the full-page layer out of the invalidation set
    // while only the toolbar is changing, including at lock and unlock.
    val bodyOffset:State<Float> = derivedStateOf(structuralEqualityPolicy()){
        val t=fraction.value
        when{
            t<=0f || !active->0f
            !arrived->-t.part(0f,.30f).ease()
            else->{
                val rest=1f-t.part(.30f,1f)
                rest*rest*rest
            }
        }
    }
    val global:State<Float> = derivedStateOf(structuralEqualityPolicy()) {
        val t=FastOutSlowInEasing.transform(fraction.value.part(0f,.84f))
        when {
            !active || fromDevice==toDevice->if(toDevice)1f else 0f
            toDevice->t
            else->1f-t
        }
    }
    // The project key is replaced one third into the switch. Keep the reveal
    // on the same clock so neither the rail nor its captions jump at handoff.
    private val captionHold=Animatable(0f)
    val modeCaptions:State<Float> = derivedStateOf(structuralEqualityPolicy()) {
        val rest=captionHold.value
        if(active && fromDevice!=toDevice)rest+(1f-rest)*fraction.value.part(0f,.56f).ease() else rest
    }
    suspend fun dismissModeCaptions(){
        if(captionHold.value==0f)return
        delay(1200)
        captionHold.animateTo(0f,panelDismiss())
    }
    var grabbed by mutableStateOf<Float?>(null)
    fun thumb():Float{
        val start=grabbed ?: return global.value
        val to=if(toDevice)1f else 0f
        return start+(to-start)*FastOutSlowInEasing.transform(fraction.value.part(0f,.64f))
    }
    private val saved=mutableMapOf<String,WorkspaceReturn>()
    fun resume(id:String)=saved.remove(id)

    suspend fun switch(request:WorkspaceDestination,device:Boolean,
                       load:suspend ()->OpenProject,title:(String)->String,valid:()->Boolean,
                       replace:(OpenProject)->Unit)=coroutineScope {
        if(locked)return@coroutineScope
        // Start moving on the first frame. Preparation can finish in parallel;
        // a slow checkout holds the live old page, never an empty destination.
        fromTab=request.fromTab
        toTab=request.toTab
        fromDevice=device
        toDevice=request.device
        oldTitle=request.title
        nextTitle=if(request.device)"" else request.id?.let(title).orEmpty()
        arrived=false
        clock.snapTo(0f)
        active=true
        try {
            val opening=async {load()}
            clock.animateTo(.30f,tween(112,easing=LinearEasing))
            val opened=opening.await()
            if(!valid() || opened.workspace.projectId==request.origin)return@coroutineScope
            toDevice=opened.workspace.isDeviceProject
            nextTitle=title(opened.workspace.projectId)
            saved[request.origin]=request.resume
            arrived=true
            // A welcome page has no lazy history to measure. Splitting it
            // would request another frame while the first is still in traversal.
            mounting=fromDevice!=toDevice && (toTab==1 ||
                (toTab==0 && !opened.timeline.prefs.getString("chat",null).isNullOrEmpty()))
            replace(opened)
            // Use the existing frame boundary: lay out the controls and the
            // input field first, then mount the editor or the message list.
            withFrameNanos { }
            mounting=false
            clock.animateTo(1f,tween(248,easing=LinearEasing))
            if(fromDevice!=toDevice)captionHold.snapTo(1f)
        }finally{
            mounting=false
            active=false
            grabbed=null
            oldTitle=""
            nextTitle=""
        }
    }
}

// No bitmap readback or persistent screenshot. The two live compositions
// share a clock and are never mounted at the same time.
@Composable internal fun WorkspaceBody(modifier:Modifier,content:@Composable ()->Unit){
    val motion=LocalWorkspaceMotion.current
    val rtl=if(androidx.compose.ui.platform.LocalLayoutDirection.current==androidx.compose.ui.unit.LayoutDirection.Rtl)-1f else 1f
    Box(modifier){
        // Isolate motion to the render layer. The idle page has no backing
        // texture. During a switch the GPU reuses the settled content across
        // transforms, including the expensive frosted composer and Markdown.
        val transform=if(motion==null)Modifier else Modifier.graphicsLayer {
            val offset=motion.bodyOffset.value
            if(offset==0f)return@graphicsLayer
            val entering=offset>0f
            val distance=kotlin.math.abs(offset)
            compositingStrategy=CompositingStrategy.Offscreen
            val staging=motion.fromDevice!=motion.toDevice &&
                (if(entering)motion.toTab else motion.fromTab)==1
            alpha=1f-(if(staging).92f else .62f)*distance
            translationX=rtl*motion.direction*size.width*(if(entering).125f else -.096f)*distance
            translationY=12.dp.toPx()*distance
            scaleX=1f-.038f*distance
            scaleY=scaleX
            transformOrigin=TransformOrigin(.5f,.2f)
        }
        if(motion?.mounting==true && motion.toTab==1)Spacer(Modifier.fillMaxSize())
        else Box(Modifier.fillMaxSize().then(transform)){content()}
    }
}

/** Per-element entrance, without running independent timers in list rows. */
@Composable internal fun Modifier.workspaceArrival(index:Int=0):Modifier{
    val motion=LocalWorkspaceMotion.current
    if(motion==null || !motion.active || !motion.arrived)return this
    return graphicsLayer {
        val start=.31f+index.coerceIn(0,6)*.043f
        val t=motion.fraction.value.part(start,start+.40f)
        val left=(1f-t)*(1f-t)
        translationY=24.dp.toPx()*left
        alpha=t.part(0f,.72f).ease()
        scaleX=1f-.035f*left
        scaleY=scaleX
        transformOrigin=TransformOrigin(.5f,0f)
    }
}
