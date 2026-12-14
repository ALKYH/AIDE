package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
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

@Composable internal fun ColumnScope.SourceEditor(path:String,source:String,change:(String)->Unit,font:Int,showLines:Boolean,indent:Int,
    jump:SourceIssue?=null,actions:@Composable RowScope.()->Unit={},ask:((Int,Int)->Unit)?=null,
    selected:(IntRange?)->Unit={},onJumped:()->Unit={}) {
    var field by remember(path){mutableStateOf(TextFieldValue(source))}
    val current=if(field.text==source) field else TextFieldValue(source,field.selection.coerceIn(0,source.length))
    val dark=MaterialTheme.colorScheme.surface.luminance()<0.4f
    val transform=remember(dark){VisualTransformation {highlight(it,dark)}}
    val style=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace,fontSize=font.sp,lineHeight=(font+7).sp,color=MaterialTheme.colorScheme.onSurface)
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
    val accent=MaterialTheme.colorScheme.primary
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
    Surface(Modifier.weight(1f).fillMaxWidth(),shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.surfaceContainerLow,
        border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=.55f))){
        Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(vertical=12.dp,horizontal=8.dp)){
            if(showLines) {
                val metrics=layout
                val density=LocalDensity.current
                val ink=MaterialTheme.colorScheme.onSurfaceVariant
                val paint=remember(ink,font,density){
                    android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color=ink.toArgb();typeface=android.graphics.Typeface.MONOSPACE;textSize=with(density){font.sp.toPx()}
                    }
                }
                val lineNumbers=remember(metrics) {
                    val content=metrics?.layoutInput?.text?.text.orEmpty()
                    var number=0
                    IntArray(metrics?.lineCount ?: 0){i ->
                        val start=metrics!!.getLineStart(i)
                        if(start==0 || content.getOrNull(start-1)=='\n') ++number else 0
                    }
                }
                val digits=lineStarts.size.toString().length
                Canvas(Modifier.width((10+digits*font*0.7f).dp).height(with(density){(metrics?.size?.height ?: 0).toDp()})){
                    if(metrics!=null && lineNumbers.isNotEmpty()){
                        val top=metrics.getLineForVerticalPosition(scroll.value.toFloat()).coerceAtLeast(0)
                        val bottom=metrics.getLineForVerticalPosition((scroll.value+scroll.viewportSize).toFloat()).coerceAtMost(lineNumbers.lastIndex)
                        for(i in top..bottom)if(lineNumbers[i]>0)drawContext.canvas.nativeCanvas.drawText(lineNumbers[i].toString(),0f,metrics.getLineBaseline(i),paint)
                    }
                }
            }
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
                textStyle=style,cursorBrush=SolidColor(MaterialTheme.colorScheme.primary),visualTransformation=transform,onTextLayout={layout=it})
        }
    }
    Row(Modifier.fillMaxWidth().padding(end=48.dp),verticalAlignment=Alignment.CenterVertically){
        val cursor=current.selection.start
        val match=lineStarts.binarySearch(cursor)
        val line=if(match>=0)match else -match-2
        Text("Ln "+(line+1)+"   Col "+(cursor-lineStarts[line]+1),Modifier.weight(1f),maxLines=1,style=MaterialTheme.typography.labelSmall)
        if(!current.selection.collapsed && ask!=null)ActionIcon("chat","问助手"){ask(current.selection.min,current.selection.max)}
        actions()
        ActionIcon("indent","增加缩进"){val from=current.selection.min;val to=current.selection.max;val next=source.replaceRange(from,to," ".repeat(indent))
            field=TextFieldValue(next,TextRange(from+indent));change(next)}
    }
}
