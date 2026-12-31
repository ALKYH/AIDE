package com.alky.aide

import android.os.Build
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import top.yukonga.miuix.kmp.layout.DialogDefaults
import top.yukonga.miuix.kmp.window.WindowDialog
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import kotlin.math.ceil
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.dp

private const val FrostReduction=4f
internal val PageWashHeight=210.dp
internal fun ColorScheme.pageWashTint()=lerp(surface,primaryContainer,.22f)

internal class GlassScene {
    var layer by mutableStateOf<GraphicsLayer?>(null)
    var origin by mutableStateOf(Offset.Zero)
    var floatingSurfaces by mutableIntStateOf(0)
}
internal val LocalGlassScene=staticCompositionLocalOf<GlassScene?> {null}

// Apply only to an overlay outside the captured page (a sibling, dialog or sheet).
@Composable internal fun Modifier.frostedOverlay(shape:Shape,settled:Boolean=true,alreadyClipped:Boolean=false,base:Color=MaterialTheme.colorScheme.surface,anchor:Dp?=null):Modifier {
    val display=LocalDisplay.current
    if(display.style!=VisualStyle.GLASS)return this
    val scene=LocalGlassScene.current
    val hardware=Build.VERSION.SDK_INT>=31 && LocalView.current.isHardwareAccelerated
    val acceleration=settled && hardware
    val stationary=rememberUpdatedState(settled)
    DisposableEffect(scene,acceleration){
        if(acceleration && scene!=null)scene.floatingSurfaces++
        onDispose {if(acceleration && scene!=null)scene.floatingSurfaces--}
    }
    val highlight=Color.White.copy(alpha=if(base.luminance()>.5f).08f else .014f)
    val edge=MaterialTheme.colorScheme.primary.copy(alpha=.014f)
    val tint=MaterialTheme.colorScheme.pageWashTint()
    val sample=if(hardware)scene?.layer else null
    val density=androidx.compose.ui.platform.LocalDensity.current.density
    val optics=remember(base,display.glassLevel,density){
        BackdropOptics(base.luminance()>.5f,display.glassLevel,density/FrostReduction,false,
            cornerDp=24f,blurDp=26f-display.glassLevel*3f)
    }
    var origin by remember {mutableStateOf(Offset.Zero)}
    var coordinates by remember {mutableStateOf<LayoutCoordinates?>(null)}
    val position=if(sample==null)Modifier else Modifier.onGloballyPositioned {
        coordinates=it
        if(stationary.value)origin=it.positionOnScreen()
    }
    LaunchedEffect(settled,sample){
        if(settled && sample!=null)coordinates?.takeIf {it.isAttached}?.let {origin=it.positionOnScreen()}
    }
    val outline=if(alreadyClipped)this else clip(shape)
    return outline.then(position).drawWithCache {
        // Only sample a stationary panel. The rim and milky coating carry its
        // entrance/exit animation without rerendering the page behind it.
        val crop=IntSize(ceil(size.width/FrostReduction).toInt(),ceil(size.height/FrostReduction).toInt())
        val blurred=if(sample!=null && crop.width>0 && crop.height>0)obtainGraphicsLayer().apply {
            clip=true
            renderEffect=optics.effect(crop,0)
        }else null
        val milk=base.copy(alpha=if(sample==null)1f else .95f-.025f*display.glassLevel)
        val sheen=Brush.linearGradient(listOf(highlight,Color.Transparent,edge))
        // Continue the toolbar wash at its page coordinate rather than
        // starting a second gradient at the top edge of the dropdown.
        val fadeHeight=anchor?.let {(PageWashHeight-it).toPx()} ?: 0f
        val wash=anchor?.takeIf {fadeHeight>0f}?.let {
            Brush.verticalGradient(listOf(tint,tint.copy(alpha=0f)),
                startY=-it.toPx(),endY=fadeHeight)
        }
        if(blurred!=null && sample!=null && scene!=null){
            val offset=scene.origin-origin
            // The recorded commands reference the live page layer.
            blurred.record(size=crop){
                scale(1f/FrostReduction,pivot=Offset.Zero){translate(offset.x,offset.y){drawLayer(sample)}}
            }
        }
        onDrawBehind {
            val showBackdrop=blurred!=null && stationary.value
            if(showBackdrop && blurred!=null)scale(FrostReduction,pivot=Offset.Zero){drawLayer(blurred)}
            drawRect(if(showBackdrop)milk else base)
            drawRect(sheen)
            if(wash!=null)drawRect(wash,size=size.copy(height=minOf(size.height,fadeHeight)))
        }
    }
}

@Composable internal fun WorkspaceDialog(onDismissRequest:()->Unit,title:String,
    text:@Composable ()->Unit,confirmButton:@Composable ()->Unit,dismissButton:(@Composable ()->Unit)?=null,avoidPip:Boolean=false){
    val lifecycle=LocalDialogVisibility.current
    val visible=lifecycle?.visible ?: true
    val windowSize=LocalWindowInfo.current.containerDpSize
    val shortLandscape=windowSize.height<480.dp && windowSize.width>=600.dp
    val actions:@Composable ()->Unit={
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp,if(avoidPip) androidx.compose.ui.Alignment.Start else androidx.compose.ui.Alignment.End)){
            CompositionLocalProvider(LocalButtonEmphasis provides WorkbenchEmphasis.Secondary){dismissButton?.invoke()}
            CompositionLocalProvider(LocalButtonEmphasis provides WorkbenchEmphasis.Primary){confirmButton()}
        }
    }
    MiuixPanelStyle {WindowDialog(show=visible,title=if(shortLandscape)null else title,
        largeScreen=if(avoidPip)true else null,
        onDismissRequest={if(visible)onDismissRequest()},onDismissFinished=lifecycle?.finished,
        insideMargin=if(shortLandscape)DpSize(16.dp,8.dp) else DialogDefaults.insideMargin,
        outsideMargin=if(shortLandscape)DpSize(12.dp,4.dp) else DialogDefaults.outsideMargin,
        maxWidth=if(shortLandscape)720.dp else DialogDefaults.MaxWidth){
        Box(Modifier.fillMaxWidth().then(if(visible)Modifier else Modifier.blockExitingPanel())){
        if(shortLandscape){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                Box(Modifier.weight(3f)){text()}
                Column(Modifier.weight(2f).verticalScroll(rememberScrollState()),
                    horizontalAlignment=androidx.compose.ui.Alignment.End){
                    Text(title,Modifier.semantics {heading()},style=MaterialTheme.typography.titleMedium)
                    actions()
                }
            }
        }else Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Box(Modifier.fillMaxWidth().weight(1f,fill=false)){text()}
            actions()
        }
        }
    }}
}

@Composable internal fun FloatingPanel(modifier:Modifier,shape:Shape=RoundedCornerShape(top.yukonga.miuix.kmp.layout.BottomSheetDefaults.cornerRadius),
    settled:Boolean=true,cacheContent:Boolean=false,topAnchored:Boolean=false,content:@Composable ()->Unit){
    val glass=LocalDisplay.current.style==VisualStyle.GLASS
    // Read the page surface before the Miuix typography wrapper replaces it.
    val paper=MaterialTheme.colorScheme.surface
    val anchor=if(topAnchored)WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()+ProjectBarHeight else null
    MiuixPanelStyle(paper) {
        top.yukonga.miuix.kmp.basic.Surface(modifier.pointerInput(Unit){
            awaitPointerEventScope {while(true)awaitPointerEvent()}
        },shape,
            color=if(glass)Color.Transparent else paper,
            shadowElevation=5.dp){
            val layer=if(cacheContent)Modifier.graphicsLayer {compositingStrategy=CompositingStrategy.Offscreen} else Modifier
            Box(if(glass)layer.frostedOverlay(shape,settled,alreadyClipped=true,base=paper,anchor=anchor) else layer){content()}
        }
    }
}

// Small cards use a tint and a rim. Only floating surfaces resample the recorded page.
// Keep the already composed controls between visits. Unplaced children have no
// touch or accessibility target and contribute no pixels to the workspace.
@Composable internal fun RetainedWorkspacePanel(visible:Boolean,modifier:Modifier=Modifier,content:@Composable ()->Unit){
    var visited by remember {mutableStateOf(false)}
    if(!visible && !visited)return
    if(!visited)SideEffect {visited=true}
    Layout(content=content,modifier=modifier.fillMaxSize()){children,constraints->
        // Translated controls must remain inside their parent's hit-test bounds.
        val panel=if(visible)children.single().measure(constraints.copy(minWidth=0,minHeight=0)) else null
        layout(constraints.maxWidth,constraints.maxHeight){
            panel?.place((constraints.maxWidth-panel.width)/2,0)
        }
    }
}

@Composable internal fun AidePanel(modifier:Modifier=Modifier,floating:Boolean=false,
    shape:Shape?=null,settled:Boolean=true,cacheContent:Boolean=false,content:@Composable ()->Unit){
    val display=LocalDisplay.current
    val scheme=MaterialTheme.colorScheme
    val glass=display.style==VisualStyle.GLASS
    val form=shape ?: when(display.style){
        VisualStyle.CLASSIC->RoundedCornerShape(4.dp)
        VisualStyle.MATERIAL3->MaterialTheme.shapes.large
        VisualStyle.GLASS->RoundedCornerShape(if(floating)24.dp else 18.dp)
    }
    val light=scheme.surface.luminance()>.5f
    val colors=if(glass)Brush.linearGradient(listOf(
        Color.White.copy(alpha=if(light).85f else .23f),scheme.outlineVariant.copy(alpha=.45f),
        scheme.primary.copy(alpha=if(light).12f else .21f))) else null
    val base=if(floating)scheme.surface else scheme.surfaceContainerLow
    Surface(modifier,shape=form,color=if(floating && glass)Color.Transparent else base,contentColor=scheme.onSurface,
        border=colors?.let {BorderStroke(1.dp,it)},
        shadowElevation=when{floating->5.dp; display.style==VisualStyle.CLASSIC->2.dp;else->0.dp}){
        val contentLayer=if(cacheContent)Modifier.graphicsLayer {compositingStrategy=CompositingStrategy.Offscreen} else Modifier
        Box(if(floating)contentLayer.frostedOverlay(form,settled,alreadyClipped=true) else contentLayer) {
            if(glass && !floating)Spacer(Modifier.matchParentSize().background(Brush.linearGradient(listOf(
                Color.White.copy(alpha=if(light).18f else .035f),Color.Transparent,scheme.primary.copy(alpha=.028f+display.glassLevel*.013f)))))
            content()
        }
    }
}
