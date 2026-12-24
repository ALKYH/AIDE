package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class HunkChoice { Accept, Reject, AcceptRest }

@Composable internal fun ColumnScope.SelectionReviewPane(
    path:String,action:SelectionAction,review:SelectionReview,font:Int,locked:Boolean,error:String,
    decide:(Int,HunkChoice)->Unit,close:()->Unit
){
    val colors=MaterialTheme.colorScheme
    val dark=colors.surface.luminance()<.4f
    val plus=if(dark)Color(0xff84dca6) else Color(0xff17633b)
    val minus=if(dark)Color(0xffffa69e) else Color(0xff952e31)
    val gutter=MaterialTheme.typography.labelSmall.copy(fontFamily=FontFamily.Monospace)
    val code=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace,fontSize=font.sp,lineHeight=(font+6).sp)
    var cursor by remember {mutableIntStateOf(0)}
    val at=cursor.coerceIn(review.pending.indices)
    val count=review.pending.size
    val total=count+review.accepted+review.rejected
    val ordinal=review.pending[at].ordinal
    var menu by remember {mutableStateOf(false)}
    val touch=LocalTouch.current
    fun move(next:Int){
        cursor=next
        touch?.play(TouchCue.Detent)
    }
    val displayed by produceState<Pair<Int,List<DiffLine>>?>(null,review,at){
        value=withContext(Dispatchers.Default){ordinal to review.preview(at)}
    }
    val ready=displayed?.first==ordinal && !locked && error.isEmpty()
    Surface(Modifier.weight(1f).fillMaxWidth(),shape=MaterialTheme.shapes.large,color=colors.surfaceContainerLow,
        border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.55f))){
        Column {
            Row(Modifier.fillMaxWidth().padding(start=12.dp,end=2.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(path.substringAfterLast('/'),maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall)
                    Text("AI "+action.label+" · 第 $ordinal / $total 处",maxLines=1,
                        color=colors.primary,style=MaterialTheme.typography.labelMedium)
                }
                ActionIcon("up","上一处建议",at>0 && !locked){move(at-1)}
                ActionIcon("down","下一处建议",at<count-1 && !locked){move(at+1)}
                ActionIcon("close","放弃剩余建议",!locked,close)
            }
            HorizontalDivider(color=colors.outlineVariant.copy(alpha=.5f))
            val frame=displayed
            if(frame!=null)PanelSwap(frame,Modifier.weight(1f).fillMaxWidth(),direction={a,b->b.first.compareTo(a.first)},fixedSize=true){shown->
                val rows=shown.second
                val start=remember(rows){(rows.indexOfFirst {it.sign!=' '}-5).coerceAtLeast(0)}
                LazyColumn(Modifier.fillMaxSize().semantics {contentDescription="选区修改预览"},
                    state=rememberLazyListState(start),contentPadding=PaddingValues(vertical=8.dp)){
                    items(rows.size,contentType={rows[it].sign}){i->
                        val line=rows[i]
                        val ink=when(line.sign){'+'->plus;'-'->minus;else->colors.onSurfaceVariant}
                        val background=if(line.sign==' ')Color.Transparent else lerp(colors.surface,ink,if(dark).18f else .1f)
                        Row(Modifier.fillMaxWidth().background(background).padding(top=3.dp,bottom=3.dp,end=6.dp)){
                            Text((line.new ?: line.old).toString(),Modifier.width(42.dp),textAlign=TextAlign.End,color=ink,style=gutter)
                            Text(line.sign.toString(),Modifier.width(20.dp),textAlign=TextAlign.Center,color=ink,style=code)
                            val text=remember(line.text,dark){highlight(AnnotatedString(line.text.ifEmpty {" "}),dark).text}
                            SelectionContainer {Text(text,style=code,color=colors.onSurface)}
                        }
                    }
                }
            }else Spacer(Modifier.weight(1f))
            if(error.isNotEmpty()){
                Text(error,Modifier.padding(12.dp),style=MaterialTheme.typography.bodySmall,color=colors.error)
            }else if(frame!=null){
                val rows=frame.second
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("+${rows.count {it.sign=='+'}}",style=gutter,color=plus)
                    Spacer(Modifier.width(8.dp))
                    Text("−${rows.count {it.sign=='-'}}",style=gutter,color=minus)
                    Spacer(Modifier.weight(1f))
                    Text(if(review.accepted+review.rejected==0)"等待确认" else "已接受 ${review.accepted} · 已拒绝 ${review.rejected}",
                        color=colors.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top=6.dp,end=52.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(6.dp)){
        if(error.isNotEmpty()){
            WorkbenchButton(close,Modifier.weight(1f),emphasis=WorkbenchEmphasis.Secondary){Text("返回编辑器")}
        }else{
            Box {
                ActionIcon("more","更多审阅操作",ready){menu=true}
                WorkbenchMenu(menu,{menu=false},listOf(
                    WorkbenchChoice("全部接受",enabled=ready){decide(at,HunkChoice.AcceptRest)},
                    WorkbenchChoice("拒绝剩余建议",activate=close)
                ))
            }
            WorkbenchButton({decide(at,HunkChoice.Reject)},Modifier.weight(1f),ready,WorkbenchEmphasis.Secondary){
                Glyph("close",16);Spacer(Modifier.width(4.dp));Text("拒绝",maxLines=1)
            }
            WorkbenchButton({decide(at,HunkChoice.Accept)},Modifier.weight(1f),ready,WorkbenchEmphasis.Primary){
                Glyph("check",16);Spacer(Modifier.width(4.dp));Text("接受",maxLines=1)
            }
        }
    }
}
