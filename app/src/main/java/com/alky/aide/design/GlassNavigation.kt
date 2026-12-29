package com.alky.aide

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositing
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Scrollable pages consume this inside their scroll container so the last item clears the dock.
internal val LocalDockInset = compositionLocalOf { 0.dp }
private val dockGap = 8.dp
internal val dockLensInset = 5.dp
private data class Destination(val tab: Int, val label: String, val icon: String)
private val destinations = listOf(Destination(1,"工作区","code"), Destination(2,"工作流","workflow"),
    Destination(0,"对话","chat"), Destination(3,"设置","settings"))

// Use the larger row as the coordinate system until the transition finishes.
// There is no per-frame text remeasure or shader resize. Both project trees
// derive the same positions from the owner's clock at the handoff.
private class DockTransfer(clock:WorkspaceMotion,items:List<Destination>,rtl:Boolean){
    private val from=clock.fromOutput
    private val to=clock.toOutput
    private val direction=if(rtl)-1f else 1f
    private val output=items.indexOfFirst {it.tab==2}
    private val ratio=items.size.toFloat()/(items.size-1)
    private val progress=derivedStateOf {clock.fraction.value.coerceIn(0f,1f).ease()}
    private val collapsed=derivedStateOf {
        when {from==to->0f;from->progress.value;else->1f-progress.value}
    }
    // The second slot closes towards the seam between workspace and chat.
    private fun shift(index:Int):Float {
        val center=index+.5f
        val compact=when {index<output->center;index==output->index.toFloat();else->center-1f}
        return compact*ratio-center
    }
    private fun slot(items:List<Destination>,tab:Int,hasOutput:Boolean):Float{
        val i=items.indexOfFirst {it.tab==tab}.coerceAtLeast(0)
        return if(hasOutput || output<0)i.toFloat() else i+shift(i)
    }
    private val first=slot(items,clock.fromTab,from)
    private val travel=slot(items,clock.toTab,to)-first
    private val idle=mutableFloatStateOf(0f)
    val selected=derivedStateOf(structuralEqualityPolicy()) {
        if(clock.fromTab==clock.toTab || progress.value<.45f)clock.fromTab else clock.toTab
    }
    val lens=DockMotion(derivedStateOf {first+travel*progress.value},derivedStateOf {
        val p=progress.value
        direction*travel.coerceIn(-.65f,.65f)*4f*p*(1f-p)
    },idle,idle,rtl,derivedStateOf {1f+(ratio-1f)*collapsed.value})

    fun item(index:Int,material:Boolean=false):Modifier {
        if(from==to)return Modifier
        val offset=shift(index)*direction
        return Modifier.graphicsLayer {
            val amount=collapsed.value
            // Material NavigationBar has an 8 dp gap between its weighted items.
            translationX=offset*amount*(size.width+if(material)8.dp.toPx() else 0f)
            if(index==output){
                val visible=(1f-amount*1.55f).coerceIn(0f,1f)
                alpha=visible.ease()
                scaleX=.46f+.54f*visible
                scaleY=scaleX
                translationY=(1f-visible)*size.height*.32f
            }
        }
    }
}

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassNavigationLayout(tab: Int, navigate: (Int) -> Unit, modifier: Modifier = Modifier,showOutput:Boolean=true,hideDock:Boolean=false,
                                  pageBackground:Modifier=Modifier,dockOverBackground:Boolean=false,
                                  page: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val navBars=WindowInsets.navigationBars
    val keyboard = WindowInsets.ime.getBottom(density) > navBars.getBottom(density)
    val touch=LocalTouch.current
    val clock=LocalWorkspaceMotion.current?.takeIf {it.active}
    fun pick(index:Int){
        if(index==tab || clock!=null)return
        touch?.play(TouchCue.Detent)
        navigate(index)
    }
    val display=LocalDisplay.current
    val glass=display.style==VisualStyle.GLASS
    val withOutput=if(clock==null)showOutput else clock.fromOutput || clock.toOutput
    val items=remember(withOutput){destinations.filter {withOutput || it.tab!=2}}
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    val transfer=if(clock==null)null else remember(clock,items,rtl){DockTransfer(clock,items,rtl)}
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
    // Keep the same scene, blur and lens attached throughout a tab switch.
    // A fixed footer simply samples the page surface underneath it.
    val liveDock=!hideDock && !keyboard
    val accelerated=glass && Build.VERSION.SDK_INT>=31 && LocalView.current.isHardwareAccelerated
    // The editor and chat reserve the whole dock inset. A scroll never
    // changes the material behind their lens. Only keep a live page recording
    // when a panel samples it or the dock actually overlays content.
    val fixed=accelerated && dockOverBackground && pageBackground!=Modifier && liveDock
    val background=if(fixed)rememberGraphicsLayer() else null
    val samplePage=accelerated && ((liveDock && !fixed) || (shared?.floatingSurfaces ?: 0)>0)
    val scene=if(samplePage)rememberGraphicsLayer() else null
    val dockScene=background ?: scene
    DisposableEffect(shared,scene){
        shared?.layer=scene
        onDispose {if(shared?.layer===scene)shared?.layer=null}
    }
    val insets = WindowInsets.safeDrawing
    val header=if(glass)lerp(scheme.surface,scheme.primaryContainer,.22f) else scheme.surface
    Box(modifier.fillMaxSize().drawBehind {
        val top=insets.getTop(this).toFloat().coerceAtMost(size.height)
        if(pageBackground==Modifier){
            drawRect(scheme.surface)
        }else{
            // Studio paints an opaque wash inside safeDrawing. Fill just the
            // uncovered bars and cutouts rather than clearing the entire page twice.
            val left=insets.getLeft(this,layoutDirection).toFloat()
            val right=insets.getRight(this,layoutDirection).toFloat()
            val bottom=insets.getBottom(this).toFloat().coerceAtMost(size.height)
            if(bottom>0)drawRect(scheme.surface,Offset(0f,size.height-bottom),Size(size.width,bottom))
            if(left>0)drawRect(scheme.surface,size=Size(left,size.height))
            if(right>0)drawRect(scheme.surface,Offset(size.width-right,0f),Size(right,size.height))
        }
        if(top>0)drawRect(header,size=Size(size.width,top))
    }.windowInsetsPadding(insets)) {
        val capture = if (scene == null) Modifier else Modifier.drawWithContent {
            scene.record { this@drawWithContent.drawContent() }
            drawLayer(scene)
        }
        Box(Modifier.fillMaxSize().onGloballyPositioned {shared?.origin=it.positionOnScreen()}.then(capture)) {
            if(pageBackground!=Modifier){
                val record=if(background==null)Modifier else Modifier.drawWithContent {
                    background.record {this@drawWithContent.drawContent()}
                    drawLayer(background)
                }
                Spacer(Modifier.matchParentSize().then(record).then(pageBackground))
            }
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface,
                LocalDockInset provides if (keyboard || hideDock) 0.dp else inset*reveal.value) { page() }
        }
        val highlighted=transfer?.selected?.value ?: tab
        val selectedIndex=items.indexOfFirst {it.tab==highlighted}.coerceAtLeast(0)
        val lens=when {
            !glass || !liveDock->null
            transfer!=null->transfer.lens to Modifier
            else->rememberDockMotion(selectedIndex,items.size,dockLensInset){i->pick(items[i].tab)}
        }
        val tracked=lens?.first
        val resting=remember(tracked,selectedIndex){derivedStateOf {
            transfer==null && tracked!=null && tracked.held.value==0f && tracked.bend.value==0f &&
                tracked.position.value==selectedIndex.toFloat()
        }}
        val dockMotion=Modifier.align(Alignment.BottomCenter)
            .offset {IntOffset(0,((inset+navBars.getBottom(this).toDp())*(1f-reveal.value)).roundToPx())}
            .graphicsLayer {
                alpha=(reveal.value*2f).coerceAtMost(1f)
                // During reading, reuse the complete stationary dock. While
                // dragging, cache only its base so the lens can move directly.
                compositingStrategy=if(fixed && resting.value)CompositingStrategy.Offscreen else CompositingStrategy.Auto
            }
        if (!hideDock && !keyboard && !glass) {
            val bar=dockMotion.fillMaxWidth().height(height)
            if(display.style==VisualStyle.MATERIAL3){
                CompositionLocalProvider(LocalRippleConfiguration provides null){
                    NavigationBar(modifier=bar,windowInsets=WindowInsets(0,0,0,0)){
                        items.forEachIndexed {i,item->
                            NavigationBarItem(selected=item.tab==highlighted,onClick={pick(item.tab)},
                                modifier=transfer?.item(i,material=true) ?: Modifier,
                                icon={Glyph(item.icon,23,description=if(display.navLabels)null else item.label)},
                                label=if(display.navLabels){{Text(item.label,maxLines=1)}} else null)
                        }
                    }
                }
            } else {
                Row(bar.shadow(6.dp,RectangleShape).background(scheme.surface).selectableGroup()){
                    items.forEachIndexed {i,item->
                        val selected=item.tab==highlighted
                        val ink by animateColorAsState(if(selected)scheme.primary else scheme.onSurfaceVariant,tween(170),label="导航颜色")
                        val underline=animateFloatAsState(if(selected)1f else 0f,tween(180),label="导航选中")
                        Box(Modifier.weight(1f).fillMaxHeight().then(transfer?.item(i) ?: Modifier)
                            .selectable(selected,interactionSource=null,indication=null,role=Role.Tab){pick(item.tab)}){
                            Spacer(Modifier.align(Alignment.TopCenter).width(32.dp).height(2.dp)
                                .graphicsLayer {scaleX=underline.value;alpha=underline.value}.background(scheme.primary))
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
                val baseOptics=remember(light,display.glassLevel,density.density){BackdropOptics(light,display.glassLevel,density.density/2f,false)}
                val lensOptics=remember(light,display.glassLevel,density.density){BackdropOptics(light,display.glassLevel,density.density,true)}
                val backdrop=if(accelerated)rememberGraphicsLayer() else null
                if(liveDock && dockScene!=null && backdrop!=null){
                    Box(Modifier.matchParentSize().graphicsLayer().background(scheme.surface).drawWithContent {
                        // Both the moving lens and the dock sample this texture.
                        // Cache only the stationary material, never a live page.
                        backdrop.compositingStrategy=if(fixed)LayerCompositing.Offscreen else LayerCompositing.Auto
                        backdrop.record {this@drawWithContent.drawContent()}
                        drawLayer(backdrop)
                    }){
                        DockBackdrop(dockScene,baseOptics,originOfScene={shared?.origin ?: Offset.Zero},reduction=2)
                    }
                }
                val body = scheme.surface.copy(alpha=if (!accelerated) .90f else if (light) .72f-display.glassLevel*.14f else .78f-display.glassLevel*.12f)
                val glint = Color.White.copy(alpha=if (light) .90f else .39f)
                val rim = remember(glint,scheme.outline){Brush.linearGradient(listOf(glint,
                    lerp(glint,Color(0xff8bdcec),.48f).copy(alpha=if(light).54f else .26f),
                    scheme.outline.copy(alpha=.15f),lerp(glint,Color(0xffffc7ab),.42f).copy(alpha=if(light).58f else .23f),glint))}
                Box(Modifier.matchParentSize().background(body).border(1.dp,rim,CircleShape))
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val (motion,drag)=checkNotNull(lens)
                    val icons=if(accelerated)rememberGraphicsLayer() else null
                    val cell = ((maxWidth - dockLensInset*2)/items.size).coerceAtLeast(0.dp)
                    val tint=scheme.primary
                    val strength=display.glassLevel
                    val coating=remember(scheme.surface,tint,strength){Brush.verticalGradient(listOf(
                        lerp(scheme.surface,tint,.22f).copy(alpha=.84f-strength*.07f),
                        lerp(scheme.surface,tint,.30f).copy(alpha=.74f-strength*.07f),
                        lerp(scheme.surface,tint,.48f).copy(alpha=.85f-strength*.05f)))}
                    val glintStep=remember(motion){derivedStateOf {(motion.bend.value*8f).toInt()}}
                    val contactStep=remember(motion){derivedStateOf {(motion.contact.value*motion.held.value*4).toInt()}}
                    Box(Modifier.fillMaxSize().then(drag)){
                    val lensModifier=motion.layer(Modifier.padding(dockLensInset).width(cell).fillMaxHeight(),cell).clip(CircleShape)
                    Box(lensModifier){
                        if(liveDock && backdrop!=null)DockBackdrop(backdrop,lensOptics,motion=motion)
                        Spacer(Modifier.matchParentSize().background(coating).drawWithCache {
                            val tilt=glintStep.value/8f
                            val contact=contactStep.value/4f
                            val rim=Brush.linearGradient(listOf(lerp(tint,Color.White,.84f),
                                lerp(tint,Color(0xff82deff),.72f).copy(alpha=.62f),scheme.surface.copy(alpha=.12f),
                                lerp(tint,Color(0xffffbea4),.6f).copy(alpha=.54f),lerp(tint,Color.White,.64f)),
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
                        items.forEachIndexed { i,item ->
                            val selected = item.tab == highlighted
                            val leading=if(i==0)dockLensInset else 0.dp
                            val trailing=if(i==items.lastIndex)dockLensInset else 0.dp
                            val ink by animateColorAsState(if(selected)scheme.onSurface else scheme.onSurfaceVariant,tween(170),label="玻璃导航颜色")
                            // The whole cell is tappable, including the glass rim.
                            // Only the visible lens has a pill-shaped clip.
                            Column(Modifier.width(cell+leading+trailing).fillMaxHeight()
                                .selectable(selected=selected, interactionSource=null, indication=null, role=Role.Tab, onClick={pick(item.tab)})
                                .padding(start=leading,end=trailing).then(transfer?.item(i) ?: Modifier),
                                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                Glyph(item.icon,if(display.navLabels)21 else 24,description=if(display.navLabels)null else item.label,tint=ink)
                                if(display.navLabels)Text(item.label,style=MaterialTheme.typography.labelMedium,color=ink,maxLines=1)
                            }
                        }
                    }
                    if(icons!=null)Spacer(lensModifier.refractDockIcons(icons,motion,items.size,strength,lerp(scheme.surface,tint,.25f)))
                    }
                }
            }
        }
    }
}

internal class BackdropOptics(private val light:Boolean,private val level:Int,private val density:Float,
    private val selected:Boolean,private val cornerDp:Float=0f,blurDp:Float=if(cornerDp>0f)12f-level else 5f-level){
    private val blurRadius=blurDp*density
    private val shader by lazy(LazyThreadSafetyMode.NONE){if(Build.VERSION.SDK_INT>=33)RuntimeShader(dockLensShader) else null}
    private var size=androidx.compose.ui.unit.IntSize.Zero
    private val effects=mutableMapOf<Int,RenderEffect?>()

    fun effect(extent:androidx.compose.ui.unit.IntSize,step:Int):RenderEffect?{
        if(extent.width<=0 || extent.height<=0)return null
        if(size!=extent){size=extent;effects.clear()}
        val phase=if(selected && Build.VERSION.SDK_INT>=33)step.coerceIn(-8,8) else 0
        return effects.getOrPut(phase){
            if(Build.VERSION.SDK_INT>=33)refraction(requireNotNull(shader),extent.width.toFloat(),extent.height.toFloat(),
                density,light,level,selected,phase/8f,cornerDp,blurRadius)
            else if(Build.VERSION.SDK_INT>=31 && !selected)BlurEffect(blurRadius,blurRadius,TileMode.Clamp)
            else null
        }
    }
}

@Composable
internal fun DockBackdrop(scene:GraphicsLayer,optics:BackdropOptics,originOfScene:()->Offset={Offset.Zero},motion:DockMotion?=null,reduction:Int=1){
    var origin by remember { mutableStateOf(Offset.Zero) }
    val bounds=if(motion!=null)Modifier.fillMaxSize() else Modifier.fillMaxSize().onGloballyPositioned {origin=it.positionOnScreen()}
    // Only downsample already frosted backgrounds. A recorded layer references
    // the live scene; moving the content does not require recording another crop.
    // The moving lens, icons, labels and the rim are always full resolution.
    if(reduction>1){
        Spacer(bounds.drawWithCache {
            val factor=reduction.toFloat()
            val crop=IntSize(ceil(size.width/factor).toInt(),ceil(size.height/factor).toInt())
            val offset=originOfScene()-origin
            val layer=if(crop.width>0 && crop.height>0)obtainGraphicsLayer().apply {
                clip=true
                renderEffect=optics.effect(crop,0)
                record(size=crop){
                    scale(1f/factor,pivot=Offset.Zero){
                        translate(offset.x,offset.y){drawLayer(scene)}
                    }
                }
            } else null
            onDrawBehind {if(layer!=null)scale(factor,pivot=Offset.Zero){drawLayer(layer)}}
        })
        return
    }
    Box(bounds.graphicsLayer {
        clip=true
        val extent=androidx.compose.ui.unit.IntSize(size.width.toInt(),size.height.toInt())
        renderEffect=optics.effect(extent,((motion?.bend?.value ?: 0f)*8).toInt())
    }.drawWithContent {
        // The lens moves in the render layer, independent of layout. Compute
        // its crop in the padded dock so the refraction follows the same frame.
        val offset=if(motion==null)originOfScene()-origin else {
            val inset=dockLensInset.roundToPx().toFloat()
            Offset(-inset-motion.left(scene.size.width-2*inset,size.width),-inset)
        }
        val ratio=motion?.widthRatio ?: 1f
        if(ratio==1f)translate(offset.x,offset.y){drawLayer(scene)}
        else scale(1f/ratio,1f){translate(offset.x,offset.y){drawLayer(scene)}}
    })
}

@RequiresApi(33)
private fun refraction(shader: RuntimeShader, width: Float, height: Float, density: Float, light: Boolean, level:Int,selected:Boolean,travel:Float,cornerDp:Float,radius:Float): RenderEffect {
    shader.setFloatUniform("extent",width,height)
    shader.setFloatUniform("corner",cornerDp*density)
    shader.setFloatUniform("density",density)
    shader.setFloatUniform("bending",if(selected)8f+level*2f else 5f+level*2.25f)
    shader.setFloatUniform("dispersion",if(selected)1.25f+level*.6f else .9f+level*.55f)
    shader.setFloatUniform("travel",travel)
    shader.setFloatUniform("shine",if(selected) .66f else if (light) .48f else .26f)
    val lens = android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"scene")
    if(selected)return lens.asComposeRenderEffect() // The small dock texture is already blurred.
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
uniform float dispersion;
uniform float travel;
half4 main(float2 p) {
    float radius = min(extent.x,extent.y)*.5;
    if(corner>0.)radius=min(corner,radius);
    float2 q=p-extent*.5;
    float2 axis=extent*.5-radius;
    float2 delta=q-clamp(q,-axis,axis);
    float d=length(delta);
    float depth=max(radius-d,0.);
    float edge=1.-smoothstep(0.,min(radius*.86,14.*density),depth);
    if(edge<=0.)return scene.eval(p);
    float2 n=delta/max(d,.001);
    float curve=edge*edge;
    float strength=min(radius*.72,bending*density*(1.+abs(travel)*.4));
    float2 focus=p-(n+float2(travel*.22,0.))*curve*strength;
    float2 split=n*curve*dispersion*density*(1.+abs(travel)*.85);
    half4 mid=scene.eval(focus);
    half3 rgb=half3(scene.eval(focus-split).r,mid.g,scene.eval(focus+split).b);
    float glint=max(dot(n,normalize(float2(-.55+travel*.65,-.83))),0.);
    float rim=1.-smoothstep(0.,2.8*density,depth);
    return half4(mix(min(rgb,half3(mid.a)),half3(mid.a),half(rim*glint*shine)),mid.a);
}
"""
