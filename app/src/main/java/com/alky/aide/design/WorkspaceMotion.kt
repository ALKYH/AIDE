package com.alky.aide

import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.sin

internal val LocalWorkspaceMotion=staticCompositionLocalOf<WorkspaceMotion?> {null}

internal data class WorkspaceReturn(
    val thread:String?,val draft:String,val reference:String,val files:List<ChatAttachment>,
    val documents:List<DeviceChatFile>,val folder:DeviceChatFolder?,val section:String,val preview:String
)

internal data class WorkspaceDestination(
    val id:String?,val device:Boolean,val fromTab:Int,val toTab:Int,
    val showOutput:Boolean,val settingsPage:String,val origin:String,val title:String,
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
    var preparing by mutableStateOf(false)
        private set
    var active by mutableStateOf(false)
        private set
    val locked get()=preparing || active
    var arrived by mutableStateOf(false)
        private set
    var fromTab=0
        private set
    var toTab=0
        private set
    var fromOutput=true
        private set
    var toOutput=true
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
    val global:State<Float> = derivedStateOf {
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
    val modeCaptions:State<Float> = derivedStateOf {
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
    var frameRequest by mutableStateOf<CompletableDeferred<ImageBitmap?>?>(null)
        private set
    var outgoing:ImageBitmap?=null
        private set
    private val saved=mutableMapOf<String,WorkspaceReturn>()
    fun resume(id:String)=saved.remove(id)

    suspend fun switch(request:WorkspaceDestination,device:Boolean,
                       load:suspend ()->OpenProject,title:(String)->String,valid:()->Boolean,
                       replace:(OpenProject)->Unit)=coroutineScope {
        if(locked)return@coroutineScope
        preparing=true
        try {
            val frame=CompletableDeferred<ImageBitmap?>()
            frameRequest=frame
            val first=async {withTimeoutOrNull(145){frame.await()}}
            val opened=load()
            if(!valid() || opened.workspace.projectId==request.origin)return@coroutineScope
            fromTab=request.fromTab
            toTab=request.toTab
            fromOutput=request.showOutput
            fromDevice=device
            toDevice=opened.workspace.isDeviceProject
            toOutput=!toDevice && opened.workspace.preferences.getString("projectType","")!="apk"
            oldTitle=request.title
            nextTitle=title(opened.workspace.projectId)
            outgoing=first.await()
            if(!valid())return@coroutineScope
            frameRequest=null
            clock.snapTo(0f)
            arrived=false
            active=true
            preparing=false
            clock.animateTo(.30f,tween(145,easing=LinearEasing))
            if(!valid())return@coroutineScope
            saved[request.origin]=request.resume
            arrived=true
            replace(opened)
            // Start the entrance clock on the new composition's first frame.
            clock.animateTo(1f,tween(355,easing=LinearEasing))
            if(fromDevice!=toDevice)captionHold.snapTo(1f)
        }finally{
            frameRequest=null
            preparing=false
            active=false
            grabbed=null
            outgoing=null
            oldTitle=""
            nextTitle=""
        }
    }
}

// A single, in-memory image of the outgoing Compose body bridges disposal of
// nested layers. Excludes the system bars, dialogs, keyboard, header and dock.
private fun Modifier.leaving(motion:WorkspaceMotion,rtl:Float)=graphicsLayer {
    val end=if(motion.outgoing==null).44f else .74f
    val t=motion.fraction.value.part(0f,end).ease()
    alpha=1f-t
    translationX=-rtl*motion.direction*size.width*.31f*t
    translationY=14.dp.toPx()*t
    scaleX=1f-.09f*t
    scaleY=scaleX
    rotationZ=-rtl*motion.direction*.85f*t
    transformOrigin=TransformOrigin(.5f,.25f)
    clip=true
    shape=RoundedCornerShape((24f*t).dp)
}

@Composable internal fun WorkspaceBody(modifier:Modifier,content:@Composable ()->Unit){
    val motion=LocalWorkspaceMotion.current
    val rtl=if(androidx.compose.ui.platform.LocalLayoutDirection.current==androidx.compose.ui.unit.LayoutDirection.Rtl)-1f else 1f
    val request=motion?.frameRequest
    val layer=if(request!=null)rememberGraphicsLayer() else null
    val drawn=remember(request){if(request!=null)CompletableDeferred<Unit>() else null}
    if(request!=null && layer!=null && drawn!=null)LaunchedEffect(request){
        drawn.await()
        val image=try {layer.toImageBitmap()}
        catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){null}
        request.complete(image)
    }
    // Keep content at the same composition slot when capture starts/stops.
    Box(modifier){
        val transform=when{
            layer!=null && drawn!=null->Modifier.drawWithContent {
                layer.record {this@drawWithContent.drawContent()}
                drawLayer(layer)
                drawn.complete(Unit)
            }
            motion==null || !motion.active->Modifier
            !motion.arrived->Modifier.leaving(motion,rtl)
            else->Modifier.graphicsLayer {
                val t=motion.fraction.value.part(.30f,.97f)
                val left=(1f-t)*(1f-t)*(1f-t)
                // If capture was unavailable, overlap the handoff in
                // time instead of rendering an empty intermediate page.
                val floor=if(motion.outgoing==null).34f else 0f
                alpha=floor+(1f-floor)*t.part(0f,.60f).ease()
                translationX=rtl*motion.direction*size.width*.22f*left
                translationY=22.dp.toPx()*left
                scaleX=1f-.06f*left+.006f*sin(t*3.141593f)
                scaleY=scaleX
                transformOrigin=TransformOrigin(.5f,.18f)
                shape=RoundedCornerShape((24*left).dp)
                clip=left>0f
            }
        }
        Box(Modifier.fillMaxSize().then(transform)){content()}
        if(motion!=null && motion.active && motion.arrived){
            motion.outgoing?.let {image->
                Image(image,null,Modifier.matchParentSize().leaving(motion,rtl),contentScale=ContentScale.FillBounds)
            }
        }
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
