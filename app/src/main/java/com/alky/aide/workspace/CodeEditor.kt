package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import top.yukonga.miuix.kmp.anim.DecelerateEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*

private val tokens=Regex("""(?s:/\*.*?(?:\*/|$)|<!--.*?(?:-->|$))|//[^\n]*|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|</?[\w:-]+|#[\da-fA-F]{3,8}\b|\b(?:package|import|fun|val|var|class|interface|override|private|public|return|if|else|when|for|while|new|void|static|extends|const|let|function|true|false|null|object|data|in|is|int|this|super)\b|\b\d+(?:\.\d+)?[fL]?\b""")
internal fun highlight(source:AnnotatedString,dark:Boolean):TransformedText {
    val result=AnnotatedString.Builder(source)
    tokens.findAll(source).forEach { token ->
        val color=when(token.value.first()){
            '/' -> if(dark) 0xffa8b7a9 else 0xff617365
            '"','\'' -> if(dark) 0xff9ce3aa else 0xff16663b
            in '0'..'9','#' -> if(dark) 0xfff0bf8e else 0xff995421
            '<' -> if(dark) 0xff9acbff else 0xff215996
            else -> if(dark) 0xffd7b5fc else 0xff744392
        }
        result.addStyle(SpanStyle(color=Color(color)),token.range.first,token.range.last+1)
    }
    return TransformedText(result.toAnnotatedString(),OffsetMapping.Identity)
}

// Studio keys the editor on its session. Keep only the file name and the
// entrance clock outside that key. There is never a second input connection,
// text layout or document bitmap behind the incoming editor.
private class DisplayedFile(var path:String)
private val LocalFileArrival=compositionLocalOf<State<Float>?> {null}

@Composable internal fun ColumnScope.EditorDocument(path:String,editor:@Composable ColumnScope.()->Unit){
    val displayed=remember {DisplayedFile(path)}
    val active=LocalPanelActive.current
    val clock=remember(path){
        // Page navigation already has its own transition, including the first open.
        if(active && displayed.path!=path)Animatable(0f) else null
    }
    SideEffect {displayed.path=path}
    var settled by remember(clock){mutableStateOf(clock==null)}
    if(clock!=null)LaunchedEffect(clock){
        clock.animateTo(1f,tween(310,easing=LinearEasing))
        settled=true
    }
    // Release the temporary render layers as soon as the entrance settles.
    CompositionLocalProvider(LocalFileArrival provides if(settled)null else clock?.asState()){
        editor()
    }
}

private val fileEase=DecelerateEasing(1.5f)

// Read the clock in the graphics layer, never during text composition or layout.
// The code layer belongs to the viewport, outside the potentially very tall scroll content.
private fun Modifier.fileArrival(clock:State<Float>?,start:Float,end:Float,lift:Dp,icon:Boolean=false):Modifier{
    if(clock==null)return this
    return graphicsLayer {
        val p=fileEase.transform(clock.value.part(start,end))
        compositingStrategy=CompositingStrategy.ModulateAlpha
        alpha=.38f+.62f*p
        translationY=(1f-p)*lift.toPx()
        if(icon){
            scaleX=.78f+.22f*p
            scaleY=scaleX
            rotationZ=-6f*(1f-p)
        }
    }
}

@Composable private fun EditorFileBar(path:String,dirty:Boolean,command:(String)->Unit,ask:(()->Unit)?){
    // The sheet uncovers the file heading last. Let the code move first.
    val arrival=LocalFileArrival.current
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp).heightIn(min=54.dp),verticalAlignment=Alignment.CenterVertically){
        WorkspaceFileIcon(path,false,Modifier.padding(end=10.dp).fileArrival(arrival,.18f,.92f,4.dp,icon=true))
        Column(Modifier.weight(1f).padding(vertical=6.dp).fileArrival(arrival,.24f,1f,7.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(path.substringAfterLast('/'),Modifier.weight(1f,fill=false),style=workspaceBody().copy(fontWeight=FontWeight.SemiBold),
                    color=colors.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
                androidx.compose.animation.AnimatedVisibility(dirty){
                    Spacer(Modifier.padding(start=6.dp).size(6.dp).background(colors.primary,RoundedCornerShape(50))
                        .semantics {contentDescription=uiString(R.string.work_unsaved)})
                }
            }
            val parent=path.substringBeforeLast('/',"")
            if(parent.isNotBlank())Text(parent,style=workspaceMeta(),color=colors.onSurfaceVariant,maxLines=1,
                overflow=TextOverflow.StartEllipsis)
        }
        if(ask!=null)ActionIcon("skill",uiString(R.string.work_ask_assistant),onClick=ask)
        ActionIcon("search",uiString(R.string.work_find_and_replace)){command("查找与替换")}
        ActionIcon("save",uiString(R.string.work_save_file),dirty){command("保存文件")}
    }
    HorizontalDivider(Modifier.padding(horizontal=12.dp),color=colors.onSurface.copy(alpha=.075f))
}

@Composable internal fun ColumnScope.SourceEditor(path:String,source:String,change:(String)->Unit,font:Int,showLines:Boolean,indent:Int,
    jump:SourceIssue?=null,actions:@Composable RowScope.()->Unit={},ask:((Int,Int)->Unit)?=null,
    selected:(IntRange?)->Unit={},viewport:EditorViewport=remember(path){EditorViewport()},
    command:((String)->Unit)?=null,dirty:Boolean=false,selectionBar:@Composable ()->Unit={},
    completion:InlineCodeSource?=null,onJumped:()->Unit={}) {
    var field by remember(path,viewport){mutableStateOf(TextFieldValue(source,viewport.selection))}
    val current=if(field.text==source) field else TextFieldValue(source,TextRange(field.selection.end.coerceIn(0,source.length)))
    val arrival=LocalFileArrival.current
    val dark=MaterialTheme.colorScheme.surface.luminance()<0.4f
    val touch=LocalTouch.current
    fun feedback(accepted:Boolean){touch?.play(if(accepted)TouchCue.On else TouchCue.Off)}
    val prediction=rememberInlineCode(completion,viewport)
    val ghost=if(jump==null)prediction?.visible(current).orEmpty() else ""
    val insertionPoint=if(ghost.isEmpty())0 else current.selection.start
    val accent=MaterialTheme.colorScheme.primary
    val markdown=remember(path){path.endsWith(".md",true) || path.endsWith(".markdown",true) || path.endsWith(".mdx",true)}
    val syntax=remember(markdown,dark,accent){EditorSyntax(dark,if(markdown)accent else null)}
    val transform=remember(syntax,insertionPoint,ghost){
        VisualTransformation {syntax.render(it,insertionPoint,ghost)}
    }
    val style=chatBody().copy(fontFamily=if(markdown)FontFamily.Default else FontFamily.Monospace,
        fontSize=font.sp,lineHeight=(font+if(markdown)9 else 7).sp,color=MaterialTheme.colorScheme.onSurface)
    var layout by remember(path,font){mutableStateOf<TextLayoutResult?>(null)}
    // Logical lines are independent of soft wrapping. Reuse the index for cursor
    // movement, line-number width and navigation (including a trailing empty line).
    val lineStarts=remember(source){
        val starts=IntArray(source.count {it=='\n'}+1)
        var next=1
        source.forEachIndexed {i,c->if(c=='\n')starts[next++]=i+1}
        starts
    }
    val scroll=remember(path,viewport){ScrollState(viewport.scrollY)}
    DisposableEffect(path,viewport){onDispose {viewport.scrollY=scroll.value}}
    SideEffect {
        if(field.text!=source){prediction?.clear();field=current}
        viewport.selection=current.selection
    }
    val focused=remember(path,viewport){mutableStateOf(false)}
    fun update(next:TextFieldValue){
        field=next
        if(source!=next.text)change(next.text)
        selected(if(next.selection.collapsed)null else next.selection.min until next.selection.max)
    }
    fun accept(oneLine:Boolean){
        if(!focused.value || field!=current)return
        val next=prediction?.accept(current,oneLine) ?: return
        update(next)
        feedback(true)
    }
    fun ignore(){
        prediction?.clear()
        feedback(false)
    }
    fun adjust(reverse:Boolean){
        prediction?.clear()
        val next=indentText(source,current.selection.start,current.selection.end,indent,reverse)
        update(TextFieldValue(next.text,TextRange(next.start,next.end)))
    }
    val pulse=remember(path){Animatable(0f)}
    var pulseKey by remember(path){mutableIntStateOf(0)}
    var pulseOffset by remember(path){mutableIntStateOf(0)}
    LaunchedEffect(pulseKey){
        if(pulseKey!=0){
            pulse.snapTo(1f)
            pulse.animateTo(0f,keyframes {durationMillis=900;1f at 240})
        }
    }
    LaunchedEffect(jump,path,layout){
        val target=jump ?: return@LaunchedEffect
        val metrics=layout ?: return@LaunchedEffect
        if(target.path!=path || metrics.layoutInput.text.text!=source)return@LaunchedEffect
        val line=(target.line-1).coerceIn(lineStarts.indices)
        val start=lineStarts[line]
        val end=if(line<lineStarts.lastIndex)lineStarts[line+1]-1 else source.length
        val offset=start+(target.column-1).coerceIn(0,end-start)
        prediction?.clear()
        update(TextFieldValue(source,TextRange(offset)))
        val displayLine=metrics.getLineForOffset(offset)
        scroll.scrollTo((metrics.getLineTop(displayLine).toInt()-scroll.viewportSize/3).coerceAtLeast(0))
        pulseOffset=offset; pulseKey++
        onJumped()
    }
    val cursor=current.selection.start
    val match=lineStarts.binarySearch(cursor)
    val line=if(match>=0)match else -match-2
    val askSelection:(()->Unit)?=if(!current.selection.collapsed && ask!=null){
        {ask(current.selection.min,current.selection.max)}
    }else null
    val density=LocalDensity.current
    val ink=MaterialTheme.colorScheme.onSurfaceVariant
    WorkspaceSurface(Modifier.weight(1f)){
        if(command!=null)EditorFileBar(path,dirty,command,askSelection)
        // The viewport, not a fixed block, defines the editable hit area below the last line.
        val minHeight by remember(scroll,density){derivedStateOf {
            with(density){(scroll.viewportSize.toDp()-24.dp).coerceAtLeast(0.dp)}
        }}
        Row(Modifier.fillMaxSize().fileArrival(arrival,.12f,1f,11.dp).verticalScroll(scroll).padding(vertical=12.dp)
            .padding(start=if(showLines)6.dp else 14.dp,end=12.dp)){
            if(showLines) {
                val metrics=layout
                val paint=remember(font,density){
                    android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        textAlign=android.graphics.Paint.Align.RIGHT
                        typeface=android.graphics.Typeface.MONOSPACE
                        textSize=with(density){(font-2).coerceAtLeast(10).sp.toPx()}
                    }
                }
                val lineNumbers=remember(metrics,insertionPoint,ghost){editorLineNumbers(metrics,insertionPoint,ghost)}
                val digits=lineStarts.size.toString().length.coerceAtLeast(2)
                val width=with(density){(paint.measureText("0")*digits).toDp()+17.dp}
                Canvas(Modifier.width(width).height(with(density){(metrics?.size?.height ?: 0).toDp()})){
                    if(metrics!=null && lineNumbers.isNotEmpty()){
                        val top=metrics.getLineForVerticalPosition(scroll.value.toFloat()).coerceAtLeast(0)
                        val bottom=metrics.getLineForVerticalPosition((scroll.value+scroll.viewportSize).toFloat()).coerceAtMost(lineNumbers.lastIndex)
                        val normal=ink.copy(alpha=.68f).toArgb()
                        val active=accent.toArgb()
                        for(i in top..bottom)if(lineNumbers[i]>0){
                            paint.color=if(focused.value && lineNumbers[i]==line+1)active else normal
                            drawContext.canvas.nativeCanvas.drawText(lineNumbers[i].toString(),size.width-13.dp.toPx(),metrics.getLineBaseline(i),paint)
                        }
                    }
                }
            }
            BasicTextField(current,{next->
                // BasicTextField collapses selections on blur, e.g. when opening the project tree.
                if(focused.value || next.text!=current.text || current.selection.collapsed || !next.selection.collapsed){
                    if(focused.value)prediction?.edit(field,next)
                    update(next)
                }
            },Modifier.weight(1f).heightIn(min=minHeight).onFocusChanged {state->
                focused.value=state.isFocused
                if(!state.isFocused)prediction?.clear()
                // The IME may report the collapse just before the focus event.
                if(!state.isFocused && field.text==current.text && !current.selection.collapsed && field.selection.collapsed)
                    update(current.copy(composition=null))
            }.completionInput(ghost,current.selection.start,layout,::accept,::ignore).onPreviewKeyEvent { event->
                if(event.type!=KeyEventType.KeyDown || event.isAltPressed || event.isMetaPressed)return@onPreviewKeyEvent false
                if(event.key==Key.Tab && !event.isCtrlPressed){
                    adjust(event.isShiftPressed)
                    return@onPreviewKeyEvent true
                }
                if(!event.isCtrlPressed || command==null)return@onPreviewKeyEvent false
                val action=when(event.key){
                    Key.F->if(event.isShiftPressed)"搜索项目内容" else "查找与替换"
                    Key.Z->if(event.isShiftPressed)"重做编辑" else "撤销编辑"
                    Key.Y->"重做编辑"
                    Key.S->"保存文件"
                    Key.G->"跳至行"
                    else->return@onPreviewKeyEvent false
                }
                command(action)
                true
            }.drawBehind {
                val metrics=layout
                if(focused.value && current.selection.collapsed && metrics!=null){
                    val active=metrics.getLineForOffset(cursor.coerceAtMost(metrics.layoutInput.text.length))
                    val top=metrics.getLineTop(active)
                    val bounds=Size(size.width+10.dp.toPx(),metrics.getLineBottom(active)-top)
                    drawRoundRect(accent.copy(alpha=if(dark).11f else .06f),Offset(-5.dp.toPx(),top),bounds,CornerRadius(5.dp.toPx()))
                }
                if(pulse.value>0f && metrics!=null){
                    val row=metrics.getLineForOffset(pulseOffset.coerceIn(0,metrics.layoutInput.text.length))
                    val top=metrics.getLineTop(row)
                    drawRect(accent.copy(alpha=.14f*pulse.value),Offset(0f,top),Size(size.width,metrics.getLineBottom(row)-top))
                }
            }.semantics {contentDescription=uiString(R.string.work_code_editor)},
                textStyle=style,cursorBrush=SolidColor(MaterialTheme.colorScheme.primary),visualTransformation=transform,onTextLayout={layout=it})
        }
    }
    selectionBar()
    if(ghost.isNotEmpty()){
        InlineActions(ghost,::accept,::ignore)
        return
    }
    // A separate thumb row leaves the assistant target clear. In split preview the
    // row can scroll without consuming editor width or squeezing buttons to zero.
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=WorkbenchGap,end=56.dp)
        .clip(workspaceShape()).background(workspacePaper())){
        val width=maxWidth
        Row(Modifier.horizontalScroll(rememberScrollState()).widthIn(min=width),verticalAlignment=Alignment.CenterVertically){
            val position="Ln "+(line+1)+"   Col "+(cursor-lineStarts[line]+1)
            val target=if(command!=null)Modifier.clickable(onClickLabel=uiString(R.string.work_go_to_line)){command("跳至行")} else Modifier
            val stacked=width<144.dp+with(density){(position.length*7.4f).sp.toDp()}+24.dp
            Box(target.heightIn(min=48.dp).padding(horizontal=if(stacked)10.dp else 12.dp),contentAlignment=Alignment.CenterStart){
                Text(if(stacked)position.replace("   ","\n") else position,Modifier.fileArrival(arrival,0f,.76f,4.dp),
                    style=workspaceMeta().copy(fontFamily=FontFamily.Monospace),maxLines=if(stacked)2 else 1,
                    color=if(command!=null)accent else ink)
            }
            Spacer(Modifier.weight(1f))
            if(command==null && askSelection!=null)ActionIcon("skill",uiString(R.string.work_ask_assistant),onClick=askSelection)
            actions()
            ActionIcon("indent",uiString(R.string.work_indent)){adjust(false)}
        }
    }
}
