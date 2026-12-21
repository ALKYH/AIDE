package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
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
    gutter: @Composable (TextLayoutResult?, ScrollState, Int) -> Unit = { _, _, _ -> },
    footer: @Composable (String, TextRange, () -> Unit) -> Unit,
) {
    var field by remember(path){mutableStateOf(TextFieldValue(source))}
    val current=if(field.text==source) field else TextFieldValue(source,field.selection.coerceIn(0,source.length))
    val transform=remember(dark){VisualTransformation {highlight(it,dark)}}
    var layout by remember(path,font){mutableStateOf<TextLayoutResult?>(null)}
    // Logical lines are independent of soft wrapping. Reuse the index for cursor
    // movement, line-number width and navigation (including a trailing empty line).
    val lineStarts=remember(source){
        val starts=IntArray(source.count {it=='\n'}+1)
        var next=1
        source.forEachIndexed {i,c->if(c=='\n')starts[next++]=i+1}
        starts
    }
    val scroll=key(path){rememberScrollState()}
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
        field=TextFieldValue(source,TextRange(offset))
        val displayLine=metrics.getLineForOffset(offset)
        scroll.scrollTo((metrics.getLineTop(displayLine).toInt()-scroll.viewportSize/3).coerceAtLeast(0))
        pulseOffset=offset; pulseKey++
        onJumped()
    }
    frame {
        Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(vertical=12.dp,horizontal=8.dp)){
            gutter(layout, scroll, lineStarts.size)
            BasicTextField(current,{
                field=it;change(it.text)
                selected(if(it.selection.collapsed)null else it.selection.min until it.selection.max)
            },Modifier.weight(1f).heightIn(min=220.dp).drawBehind {
                val metrics=layout
                if(pulse.value>0f && metrics!=null){
                    val row=metrics.getLineForOffset(pulseOffset.coerceIn(0,metrics.layoutInput.text.length))
                    val top=metrics.getLineTop(row)
                    drawRect(accent.copy(alpha=.14f*pulse.value),Offset(0f,top),Size(size.width,metrics.getLineBottom(row)-top))
                }
            }.semantics {contentDescription="源码编辑器"},
                textStyle=style,cursorBrush=SolidColor(accent),visualTransformation=transform,onTextLayout={layout=it})
        }
    }
    val cursor = current.selection.start
    val match = lineStarts.binarySearch(cursor)
    val line = if (match >= 0) match else -match - 2
    footer("Ln ${line + 1}   Col ${cursor - lineStarts[line] + 1}", current.selection) {
        val from = current.selection.min
        val next = source.replaceRange(from, current.selection.max, " ".repeat(indent))
        field = TextFieldValue(next, TextRange(from + indent))
        change(next)
        selected(null)
    }
}
