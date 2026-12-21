package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import top.yukonga.miuix.kmp.anim.DecelerateEasing
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class Page(val tab: Int) {
    Chat(0), Editor(1), Files(1), Git(1), Output(2), Settings(3)
}

internal enum class Panel { Projects, History, Directory }

@Composable
internal fun MobileIcon(icon: String, label: String, enabled: Boolean = true, filled: Boolean = false, click: () -> Unit) {
    val c = MiuixTheme.colorScheme
    val bg = if (!filled) Color.Transparent else if (enabled) c.primary else c.onSurface.copy(alpha = .08f)
    val tint = if (filled && enabled) c.onPrimary else c.onSurface.copy(alpha = if (enabled) 1f else .36f)
    IconButton(click, enabled = enabled, backgroundColor = bg, minWidth = 48.dp, minHeight = 48.dp,
        modifier = Modifier.semantics { if (!enabled) disabled() }) {
        StudioGlyph(icon, description = label, tint = tint)
    }
}

@Composable
internal fun ProjectTitle(title: String, expanded: Boolean, toggle: () -> Unit) {
    val ink = MiuixTheme.colorScheme.primary
    Row(Modifier.widthIn(max = 320.dp).height(48.dp).clip(CircleShape)
        .clickable(onClickLabel = "切换项目", onClick = toggle).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f, fill = false), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MiuixTheme.textStyles.body2)
        StudioGlyph(if (expanded) "up" else "down", 15, tint = ink)
    }
}

@Composable
internal fun MobileDock(tab: Int, labels: Boolean, nativeGlass: Boolean, navigate: (Int) -> Unit) {
    val c = MiuixTheme.colorScheme
    val height = if (labels) maxOf(60.dp, with(LocalDensity.current) { 16.sp.toDp() } + 42.dp) else 56.dp
    val surfaces = LocalMobileSurfaces.current.takeIf { nativeGlass }
    val base = if (c.background.luminance() > .5f) Color(0xfff9faf7) else Color(0xff202b24)
    val rim = Brush.linearGradient(listOf(Color.White.copy(.68f), c.onSurface.copy(.1f), Color.White.copy(.4f)))
    BoxWithConstraints(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 520.dp)
        .fillMaxWidth().height(height).shadow(5.dp, CircleShape).clip(CircleShape)
        .background(base.copy(.90f)).border(1.dp, rim, CircleShape)) {
        val cell = (maxWidth - 10.dp) / destinations.size
        val index = destinations.indexOfFirst { it.tab == tab }
        val (motion, drag) = rememberDockMotion(index, destinations.size) { navigate(destinations[it].tab) }
        val lens = remember(base, c.primary) {
            Brush.verticalGradient(listOf(lerp(base, c.primary, .14f), lerp(base, c.primary, .22f), lerp(base, c.primary, .36f)))
        }
        surfaces?.Glass(motion, destinations.size, c.background.luminance() < .5f)
        Box(Modifier.fillMaxSize().padding(5.dp).then(drag)) {
            if (surfaces == null) Spacer(motion.layer(Modifier.width(cell).fillMaxHeight(), cell)
                .background(lens, CircleShape).border(1.dp, rim, CircleShape))
            Row(Modifier.fillMaxSize().selectableGroup()) {
                destinations.forEach { item ->
                    val selected = tab == item.tab
                    val ink = if (selected) c.onSurface else c.onSurface.copy(alpha = .78f)
                    Column(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .selectable(selected, role = Role.Tab, onClick = { navigate(item.tab) }),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        StudioGlyph(item.icon, if (labels) 21 else 24, if (labels) null else item.label, ink)
                        if (labels) Text(item.label, color = ink, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PageEntrance(target: Any, content: @Composable () -> Unit) {
    val enter = remember(target) { Animatable(0f) }
    LaunchedEffect(enter) { enter.animateTo(1f, tween(185, easing = DecelerateEasing(1.5f))) }
    Box(Modifier.fillMaxSize().graphicsLayer {
        alpha = .72f + .28f * enter.value
        translationY = (1f - enter.value) * 6.dp.toPx()
    }) { content() }
}

@Composable
internal fun HeaderOverlay(panel: Panel?, close: () -> Unit, expand: () -> Unit,
    content: @Composable ColumnScope.(Panel) -> Unit) {
    var previous by remember { mutableStateOf<Panel?>(null) }
    SideEffect { if (panel != null) previous = panel }
    val shown = panel ?: previous ?: return
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val height = maxHeight * if (maxHeight < 380.dp) .77f else .52f
        var drag by remember(panel) { mutableFloatStateOf(0f) }
        val directory = shown == Panel.Directory
        val offset = animateFloatAsState(drag, spring(stiffness = 850f))
        AnimatedVisibility(panel != null, enter = fadeIn(), exit = fadeOut()) {
            Spacer(Modifier.fillMaxSize().background(Color.Black.copy(.24f)).clickable(onClickLabel = "收起面板", onClick = close))
        }
        AnimatedVisibility(panel != null, Modifier.align(Alignment.TopCenter),
            enter = slideInVertically(folmeSpring(damping = .9f, response = .38f)) { -it } + fadeIn(),
            exit = slideOutVertically(tween(240)) { -it } + fadeOut()) {
            val shape = RoundedCornerShape(bottomStart = 26.dp, bottomEnd = 26.dp)
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().height(height)
                .graphicsLayer { translationY = offset.value }.clip(shape)
                .background(MiuixTheme.colorScheme.background)
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                .padding(horizontal = WorkbenchGutter)) {
                Column(Modifier.weight(1f).fillMaxWidth()) { content(shown) }
                Box(Modifier.fillMaxWidth().height(32.dp).draggable(rememberDraggableState {
                    drag = (drag + it).coerceIn(-with(density) { height.toPx() }, if (directory) 180f else 0f)
                }, Orientation.Vertical, onDragStopped = { speed ->
                    val limit = with(density) { 36.dp.toPx() }
                    if (directory && (drag > limit || speed > 650f)) expand()
                    else if (drag < -limit || speed < -650f) close()
                    drag = 0f
                }).clickable(onClickLabel = if (directory) "展开工作区" else "收起面板",
                    onClick = if (directory) expand else close), contentAlignment = Alignment.Center) {
                    Spacer(Modifier.size(40.dp, 4.dp).background(MiuixTheme.colorScheme.onSurface.copy(.23f), CircleShape))
                }
            }
        }
    }
}

@Composable fun TreeGuides(path:String,index:DirectoryIndex?,ink:Color){
    val chain=remember(path){(directoryParents(path)+path).takeLast(8)}
    val color=ink.copy(alpha=.42f)
    androidx.compose.foundation.Canvas(Modifier.width((chain.size*12).dp).height(40.dp)){
        val step=12.dp.toPx()
        val stroke=1.dp.toPx()
        chain.forEachIndexed {i,part->
            val x=(i+.5f)*step
            val last=part in index?.lastChildren.orEmpty()
            if(i==chain.lastIndex){
                drawLine(color,Offset(x,0f),Offset(x,if(last)size.height/2 else size.height),stroke)
                drawLine(color,Offset(x,size.height/2),Offset(size.width,size.height/2),stroke)
            }else if(!last)drawLine(color,Offset(x,0f),Offset(x,size.height),stroke)
        }
    }
}

@Composable fun StudioSection(title:String,content:@Composable ColumnScope.()->Unit){
    Column(Modifier.fillMaxWidth()){
        SmallTitle(title,modifier=Modifier.semantics {heading()},insideMargin=PaddingValues(start=16.dp,end=16.dp,top=12.dp,bottom=7.dp))
        Card(Modifier.fillMaxWidth(),content=content)
    }
}

@Composable fun StudioLink(icon:String,title:String,summary:String="",enabled:Boolean=true,open:()->Unit){
    ArrowPreference(title=title,summary=summary.ifBlank {null},onClick=open,enabled=enabled,
        startAction={Box(Modifier.padding(end=12.dp)){StudioGlyph(icon,22,tint=MiuixTheme.colorScheme.onSurface)}})
}
