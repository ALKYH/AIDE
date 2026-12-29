package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*

private val tokens=Regex("""(?s:/\*.*?(?:\*/|$)|<!--.*?(?:-->|$))|//[^\n]*|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|</?[\w:-]+|#[\da-fA-F]{3,8}\b|\b(?:package|import|fun|val|var|class|interface|override|private|public|return|if|else|when|for|while|new|void|static|extends|const|let|function|true|false|null|object|data|in|is|int|this|super)\b|\b\d+(?:\.\d+)?[fL]?\b""")
fun highlight(source:AnnotatedString,dark:Boolean):TransformedText {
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

@Composable
fun CodePane(
    path: String, source: String, change: (String) -> Unit,
    font: Int, indent: Int, dark: Boolean, accent: Color, style: TextStyle,
    jump: SourceIssue?, onJumped: () -> Unit, selected: (IntRange?) -> Unit,
    frame: @Composable (@Composable () -> Unit) -> Unit,
    gutter: @Composable (TextLayoutResult?, ScrollState, Int, String) -> Unit = { _, _, _, _ -> },
    viewport: EditorViewport = remember(path) { EditorViewport() },
    completion:InlineCodeSource?=null,
    feedback:(Boolean)->Unit={},
    suggestionBar:@Composable (String,(Boolean)->Unit,()->Unit)->Unit={_,_,_->},
    shortcuts: (adjust: (Boolean) -> Unit) -> Modifier = { Modifier },
    workspaceLines:Boolean?=null,
    activeGutter:(@Composable (TextLayoutResult?, ScrollState, Int, String, Int, Int, State<Boolean>) -> Unit)?=null,
    footer: @Composable (String, TextRange, () -> Unit) -> Unit,
) {
    var field by remember(path,viewport){mutableStateOf(TextFieldValue(source,viewport.selection))}
    val current=if(field.text==source) field else TextFieldValue(source,TextRange(field.selection.end.coerceIn(0,source.length)))
    val prediction=rememberInlineCode(completion,viewport)
    val ghost=if(jump==null)prediction?.visible(current).orEmpty() else ""
    val insertionPoint=if(ghost.isEmpty())0 else current.selection.start
    val markdown=remember(path){path.endsWith(".md",true) || path.endsWith(".markdown",true) || path.endsWith(".mdx",true)}
    val syntax=remember(markdown,dark,accent,workspaceLines){EditorSyntax(dark,if(markdown && workspaceLines!=null)accent else null)}
    val transform=remember(syntax,insertionPoint,ghost){
        VisualTransformation {syntax.render(it,insertionPoint,ghost)}
    }
    var layout by remember(path,font){mutableStateOf<TextLayoutResult?>(null)}
    // Logical lines are independent of soft wrapping. Reuse the index for cursor
    // movement, line-number width and navigation (including a trailing empty line).
    val lineStarts=remember(source){
        val starts=IntArray(source.count {it=='\n'}+1)
        var next=1
        source.forEachIndexed {i,c->if(c=='\n')starts[next++]=i+1}
        starts.asList()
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
    val density=LocalDensity.current
    frame {
        val minHeight by remember(scroll,density,workspaceLines){derivedStateOf {
            if(workspaceLines==null)220.dp else with(density){(scroll.viewportSize.toDp()-24.dp).coerceAtLeast(0.dp)}
        }}
        val padding=if(workspaceLines==null)Modifier.padding(horizontal=8.dp)
            else Modifier.padding(start=if(workspaceLines)6.dp else 14.dp,end=12.dp)
        Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(vertical=12.dp).then(padding)){
            if(activeGutter!=null)activeGutter(layout,scroll,lineStarts.size,ghost,insertionPoint,line,focused)
            else gutter(layout, scroll, lineStarts.size,ghost)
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
            }.completionInput(ghost,current.selection.start,layout,::accept,::ignore).then(shortcuts(::adjust)).drawBehind {
                val metrics=layout
                if(workspaceLines!=null && focused.value && current.selection.collapsed && metrics!=null){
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
            }.semantics {contentDescription="源码编辑器"},
                textStyle=style,cursorBrush=SolidColor(accent),visualTransformation=transform,onTextLayout={layout=it})
        }
    }
    if(ghost.isNotEmpty()){
        suggestionBar(ghost,::accept,::ignore)
        return
    }
    footer("Ln ${line + 1}   Col ${cursor - lineStarts[line] + 1}", current.selection) {
        adjust(false)
    }
}
