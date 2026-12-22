package com.alky.aide

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Scrollable pages consume this inside their scroll container so the last item clears the dock.
internal val LocalDockInset = compositionLocalOf { 0.dp }
private val dockGap = 8.dp
private data class Destination(val tab: Int, val label: String, val icon: String)
private val destinations = listOf(Destination(1,"工作区","code"), Destination(2,"产出","release"),
    Destination(0,"对话","chat"), Destination(3,"设置","settings"))

@Composable private fun dockHeight():androidx.compose.ui.unit.Dp {
    val display=LocalDisplay.current
    val density=LocalDensity.current
    return when(display.style){
        VisualStyle.GLASS->if(display.navLabels)maxOf(60.dp,with(density){16.sp.toDp()}+42.dp) else 56.dp
        VisualStyle.MATERIAL3->if(display.navLabels)maxOf(80.dp,with(density){16.sp.toDp()}+56.dp) else 64.dp
        VisualStyle.CLASSIC->if(display.navLabels)maxOf(56.dp,with(density){16.sp.toDp()}+38.dp) else 52.dp
    }
}

@Composable internal fun dockInset(height:androidx.compose.ui.unit.Dp=dockHeight()) =
    if(LocalDisplay.current.style==VisualStyle.GLASS) height+dockGap*2 else height

@Composable
internal fun GlassNavigationLayout(tab: Int, navigate: (Int) -> Unit, modifier: Modifier = Modifier,showOutput:Boolean=true,contentUnderDock:Boolean,hideDock:Boolean=false,
                                  page: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val navBars=WindowInsets.navigationBars
    val keyboard = WindowInsets.ime.getBottom(density) > navBars.getBottom(density)
    val touch=LocalTouch.current
    fun pick(index:Int){
        if(index!=tab)touch?.play(TouchCue.Detent)
        navigate(index)
    }
    val display=LocalDisplay.current
    val glass=display.style==VisualStyle.GLASS
    val items=remember(showOutput){destinations.filter {showOutput || it.tab!=2}}
    val height=dockHeight()
    val inset=dockInset(height)
    // A single progress value keeps the composer and all three dock styles together.
    // Start fully visible on cold launch, reset while the IME covers the dock.
    val reveal=remember {Animatable(if(keyboard)0f else 1f)}
    LaunchedEffect(keyboard){
        if(keyboard)reveal.snapTo(0f)
        else if(reveal.value<1f)reveal.animateTo(1f,tween(280,easing=LinearOutSlowInEasing))
    }
    val shared=LocalGlassScene.current
    // During the page entrance the tint and icon lens keep moving. Start live background
    // sampling once the destination has settled, instead of blurring each entrance frame.
    var settledTab by remember {mutableIntStateOf(tab)}
    LaunchedEffect(tab){
        if(settledTab!=tab){kotlinx.coroutines.delay(200);settledTab=tab}
    }
    val liveDock=contentUnderDock && !hideDock && !keyboard && settledTab==tab
    val accelerated=glass && Build.VERSION.SDK_INT>=31 && LocalView.current.isHardwareAccelerated
    // The workspace can open either panel. Keep its display list attached so a
    // sheet settling or dismissing doesn't replace the editor's draw modifier.
    val samplePage=accelerated && (tab==1 || liveDock || (shared?.floatingSurfaces ?: 0)>0)
    val pageLayer=if(accelerated)rememberGraphicsLayer() else null
    val scene=pageLayer.takeIf {samplePage}
    DisposableEffect(shared,scene){
        shared?.layer=scene
        onDispose {if(shared?.layer===scene)shared?.layer=null}
    }
    val insets = WindowInsets.safeDrawing
    val header=if(glass)lerp(scheme.surface,scheme.primaryContainer,.22f) else scheme.surface
    Box(modifier.fillMaxSize().drawBehind {
        drawRect(scheme.surface)
        drawRect(header,size=Size(size.width,insets.getTop(this).toFloat()))
    }.windowInsetsPadding(insets)) {
        val capture = if (scene == null) Modifier else Modifier.drawWithContent {
            scene.record { this@drawWithContent.drawContent() }
            drawLayer(scene)
        }
        Box(Modifier.fillMaxSize().onGloballyPositioned {shared?.origin=it.positionOnScreen()}.then(capture)) {
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface,
                LocalDockInset provides if (keyboard || hideDock) 0.dp else inset*reveal.value) { page() }
        }
        val dockMotion=Modifier.align(Alignment.BottomCenter)
            .offset {IntOffset(0,((inset+navBars.getBottom(this).toDp())*(1f-reveal.value)).roundToPx())}
            .graphicsLayer {alpha=(reveal.value*2f).coerceAtMost(1f)}
        if (!hideDock && !keyboard && !glass) {
            val bar=dockMotion.fillMaxWidth().height(height)
            if(display.style==VisualStyle.MATERIAL3){
                NavigationBar(modifier=bar,windowInsets=WindowInsets(0,0,0,0)){
                    items.forEach {item->
                        NavigationBarItem(selected=item.tab==tab,onClick={pick(item.tab)},
                            icon={Glyph(item.icon,23,description=if(display.navLabels)null else item.label)},
                            label=if(display.navLabels){{Text(item.label,maxLines=1)}} else null)
                    }
                }
            } else {
                Row(bar.shadow(6.dp,RectangleShape).background(scheme.surface).selectableGroup()){
                    items.forEach {item->
                        val selected=item.tab==tab
                        val ink=if(selected)scheme.primary else scheme.onSurfaceVariant
                        Box(Modifier.weight(1f).fillMaxHeight().selectable(selected,role=Role.Tab){pick(item.tab)}){
                            if(selected)Spacer(Modifier.align(Alignment.TopCenter).width(32.dp).height(2.dp).background(ink))
                            Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally){
                                Glyph(item.icon,23,description=if(display.navLabels)null else item.label,tint=ink)
                                if(display.navLabels)Text(item.label,color=ink,style=MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        } else if (!hideDock && !keyboard) {
            Box(dockMotion.padding(horizontal=12.dp, vertical=dockGap)
                .widthIn(max=520.dp).fillMaxWidth().height(height)
                .shadow(5.dp, CircleShape).clip(CircleShape)) {
                val light = scheme.surface.luminance() > .5f
                val baseOptics=remember(light,display.glassLevel,density.density){BackdropOptics(light,display.glassLevel,density.density,false)}
                val lensOptics=remember(light,display.glassLevel,density.density){BackdropOptics(light,display.glassLevel,density.density,true)}
                val backdrop=if(accelerated)rememberGraphicsLayer() else null
                var dockOrigin by remember {mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)}
                if(liveDock && scene!=null && backdrop!=null){
                    Box(Modifier.matchParentSize().onGloballyPositioned {dockOrigin=it.positionOnScreen()}.drawWithContent {
                        backdrop.record {this@drawWithContent.drawContent()}
                        drawLayer(backdrop)
                    }){
                        DockBackdrop(scene,baseOptics,originOfScene={shared?.origin ?: androidx.compose.ui.geometry.Offset.Zero})
                    }
                }
                val body = scheme.surface.copy(alpha=if (!accelerated) .90f else if (light) .72f-display.glassLevel*.14f else .78f-display.glassLevel*.12f)
                val glint = Color.White.copy(alpha=if (light) .90f else .39f)
                val rim = remember(glint,scheme.outline){Brush.linearGradient(listOf(glint, scheme.outline.copy(alpha=.20f), glint.copy(alpha=.56f)))}
                Box(Modifier.matchParentSize().background(body).border(1.dp,rim,CircleShape))
                BoxWithConstraints(Modifier.fillMaxSize().padding(5.dp)) {
                    val selectedIndex=items.indexOfFirst {it.tab==tab}.coerceAtLeast(0)
                    val (motion,drag)=rememberDockMotion(selectedIndex,items.size){i->pick(items[i].tab)}
                    val icons=if(accelerated)rememberGraphicsLayer() else null
                    val cell = maxWidth / items.size
                    val tint=scheme.primary
                    val strength=display.glassLevel
                    val coating=remember(scheme.surface,tint,strength){Brush.verticalGradient(listOf(
                        lerp(scheme.surface,tint,.22f).copy(alpha=.84f-strength*.07f),
                        lerp(scheme.surface,tint,.30f).copy(alpha=.74f-strength*.07f),
                        lerp(scheme.surface,tint,.48f).copy(alpha=.85f-strength*.05f)))}
                    val glintStep=remember(motion){derivedStateOf {(motion.bend.value*8f).toInt()}}
                    val contactStep=remember(motion){derivedStateOf {(motion.contact.value*motion.held.value*4).toInt()}}
                    Box(Modifier.fillMaxSize().then(drag)){
                    val lensModifier=motion.layer(Modifier.width(cell).fillMaxHeight(),cell).clip(CircleShape)
                    Box(lensModifier){
                        if(liveDock && backdrop!=null)DockBackdrop(backdrop,lensOptics,originOfScene={dockOrigin},travel=motion.bend)
                        Spacer(Modifier.matchParentSize().background(coating).drawWithCache {
                            val tilt=glintStep.value/8f
                            val contact=contactStep.value/4f
                            val rim=Brush.linearGradient(listOf(lerp(tint,Color.White,.84f),tint.copy(alpha=.38f),
                                scheme.surface.copy(alpha=.16f),lerp(tint,Color.White,.56f)),
                                start=androidx.compose.ui.geometry.Offset(size.width*(.22f+tilt*.37f),size.height*contact*.22f),
                                end=androidx.compose.ui.geometry.Offset(size.width*(.78f+tilt*.18f),size.height))
                            val stroke=1.dp.toPx()
                            onDrawBehind {drawRoundRect(rim,topLeft=androidx.compose.ui.geometry.Offset(stroke/2,stroke/2),
                                size=Size((size.width-stroke).coerceAtLeast(0f),(size.height-stroke).coerceAtLeast(0f)),
                                cornerRadius=androidx.compose.ui.geometry.CornerRadius((size.height-stroke)/2),
                                style=androidx.compose.ui.graphics.drawscope.Stroke(stroke))}
                        })
                    }
                    Row(Modifier.fillMaxSize().selectableGroup().recordDockIcons(icons,motion,items.size)) {
                        items.forEach { item ->
                            val selected = item.tab == tab
                            val ink = if (selected) scheme.onSurface else scheme.onSurfaceVariant
                            Column(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                                .selectable(selected=selected, role=Role.Tab, onClick={pick(item.tab)}),
                                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                Glyph(item.icon,if(display.navLabels)21 else 24,description=if(display.navLabels)null else item.label,tint=ink)
                                if(display.navLabels)Text(item.label,style=MaterialTheme.typography.labelMedium,color=ink,maxLines=1)
                            }
                        }
                    }
                    if(icons!=null)Spacer(lensModifier.refractDockIcons(icons,motion,items.size,strength))
                    }
                }
            }
        }
    }
}

internal class BackdropOptics(val light:Boolean,val level:Int,val density:Float,val selected:Boolean,val cornerDp:Float=0f){
    private val shader by lazy(LazyThreadSafetyMode.NONE){if(Build.VERSION.SDK_INT>=33)RuntimeShader(dockLensShader) else null}
    private var size=androidx.compose.ui.unit.IntSize.Zero
    private val effects=mutableMapOf<Int,RenderEffect?>()

    fun effect(extent:androidx.compose.ui.unit.IntSize,step:Int):RenderEffect?{
        if(extent.width<=0 || extent.height<=0)return null
        if(size!=extent){size=extent;effects.clear()}
        return effects.getOrPut(step){
            if(Build.VERSION.SDK_INT>=33)refraction(requireNotNull(shader),extent.width.toFloat(),extent.height.toFloat(),
                density,light,level,selected,step/8f,cornerDp)
            else if(Build.VERSION.SDK_INT>=31 && !selected){
                val blur=(if(cornerDp>0f)12f-level else 5f-level)*density
                BlurEffect(blur,blur,TileMode.Clamp)
            }else null
        }
    }
}

@Composable
internal fun DockBackdrop(scene:GraphicsLayer,optics:BackdropOptics,originOfScene:()->androidx.compose.ui.geometry.Offset,travel:State<Float>?=null){
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var extent by remember {mutableStateOf(androidx.compose.ui.unit.IntSize.Zero)}
    Box(Modifier.fillMaxSize().onGloballyPositioned {origin=it.positionOnScreen()}.onSizeChanged {extent=it}.graphicsLayer {
        clip=true
        renderEffect=optics.effect(extent,((travel?.value ?: 0f)*8).toInt())
    }.drawWithContent {
        val offset=originOfScene()-origin
        translate(offset.x,offset.y) {
            drawLayer(scene)
        }
    })
}

@RequiresApi(33)
private fun refraction(shader: RuntimeShader, width: Float, height: Float, density: Float, light: Boolean, level:Int,selected:Boolean,travel:Float,cornerDp:Float): RenderEffect {
    shader.setFloatUniform("extent",width,height)
    shader.setFloatUniform("corner",cornerDp*density)
    shader.setFloatUniform("density",density)
    shader.setFloatUniform("bending",if(selected)8f+level*3f else 4f+level*2.5f)
    shader.setFloatUniform("travel",travel)
    shader.setFloatUniform("shine",if(selected) .66f else if (light) .48f else .26f)
    val lens = android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"scene")
    if(selected)return lens.asComposeRenderEffect() // The small dock texture is already blurred.
    val radius=(if(cornerDp>0f)12f-level else 5f-level)*density
    val blur = android.graphics.RenderEffect.createBlurEffect(radius,radius,android.graphics.Shader.TileMode.CLAMP)
    return android.graphics.RenderEffect.createChainEffect(lens,blur).asComposeRenderEffect()
}

// The distance to the capsule rim controls both bending and a small separation of RGB samples.
private const val dockLensShader = """
uniform shader scene;
uniform float2 extent;
uniform float corner;
uniform float density;
uniform float shine;
uniform float bending;
uniform float travel;
half4 main(float2 p) {
    float radius = corner > 0.0 ? min(corner,min(extent.x,extent.y)*0.5) : extent.y*0.5;
    float2 q = p - extent * 0.5;
    float2 axis = max(extent * 0.5 - radius, float2(0.0));
    float2 delta = q - clamp(q, -axis, axis);
    float2 n = delta / max(length(delta), 0.001);
    float depth = max(radius - length(delta), 0.0);
    float edge = 1.0 - smoothstep(0.0, min(radius, 13.0 * density), depth);
    float2 bend = (n*(1.+abs(travel)*.40)+float2(travel*.36,0.)) * (edge * edge * bending * density);
    half4 center = scene.eval(p - bend);
    if (edge <= 0.0) return center;
    half3 rgb = half3(scene.eval(p - bend * (1.07+.08*abs(travel))).r,
                      center.g, scene.eval(p - bend * (.93-.08*abs(travel))).b);
    float glint = max(dot(n, normalize(float2(-0.55+travel*.8,-0.83))),0.0);
    float rim = 1.0 - smoothstep(0.0, 2.6 * density, depth);
    half alpha=center.a;
    return half4(mix(rgb,half3(alpha),half(rim * glint * shine)),alpha);
}
"""
