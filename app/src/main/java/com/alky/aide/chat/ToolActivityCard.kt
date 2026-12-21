package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import kotlinx.coroutines.flow.first
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults

private fun toolGlyph(name:String)=when(name){
    "list_files" -> "files"
    "read_file","read_lines" -> "file"
    "search_source" -> "search"
    "write_file","replace_at" -> "code"
    "git_status","git_diff" -> "graph"
    "install_apk","list_artifacts","inspect_release" -> "release"
    "run_project_tests","read_test_results" -> "check"
    "checkpoint_goal" -> "book"
    phoneTool -> "device"
    else -> "term"
}

private fun toolStateLabel(record:JSONObject,pending:Boolean)=when(record.optString("state")){
    "running"->if(pending)"待审批" else "执行中"
    "ok"->"已完成"
    "failed"->"失败"
    else->"已停止"
}

@Composable internal fun ToolActivityCard(id:String,timeline:ChatTimeline,record:JSONObject,pending:Boolean,
    expanded:Boolean=false,viewport:Dp=LocalConfiguration.current.screenHeightDp.dp,open:()->Unit){
    val touch=LocalTouch.current
    val state=record.optString("state")
    val name=record.optString("name")
    val title=remember(name){reviewTool(name)?.title ?: name}
    val running=state=="running"
    val output=if(running || expanded)toolOutput(timeline,id,record) else record.optString("detail")
    val label=toolStateLabel(record,pending)
    val colors=MaterialTheme.colorScheme
    val accent=when(state){
        "running"->colors.primary
        "ok"->if(colors.surface.luminance()>.5f)Color(0xff19734b) else Color(0xff80dfa7)
        "failed"->colors.error
        else->colors.outline
    }
    val type=MaterialTheme.typography
    val heading=chatLabel()
    val headHeight=with(LocalDensity.current){maxOf(32.dp,heading.lineHeight.toDp()+8.dp)}
    val logHeight=with(LocalDensity.current){type.bodySmall.lineHeight.toDp()*2+2.dp}
    val flash=remember(id){Animatable(0f)}
    var previous by remember(id){mutableStateOf(state)}
    LaunchedEffect(id,state){
        val finished=previous=="running" && state in setOf("ok","failed")
        previous=state
        if(finished){
            flash.animateTo(.19f,tween(85))
            flash.animateTo(0f,tween(440))
        }
    }
    val compact=headHeight+logHeight+8.dp
    val target=if(expanded)maxOf(compact,viewport*2/3) else compact
    val height by animateDpAsState(target,tween(250),label="工具卡高度")
    val rotation=animateFloatAsState(if(expanded)180f else 0f,tween(240),label="详情箭头")
    val reveal=remember(id){BringIntoViewRequester()}
    LaunchedEffect(expanded,target){
        if(expanded){
            snapshotFlow {height}.first {it==target}
            reveal.bringIntoView()
        }
    }
    val toggle={
        touch?.play(if(expanded)TouchCue.Close else TouchCue.Open)
        open()
    }
    Card(Modifier.fillMaxWidth().padding(vertical=4.dp).height(height).clip(RoundedCornerShape(20.dp)).bringIntoViewRequester(reveal),
        colors=CardDefaults.defaultColors(color=colors.surfaceContainerLow)){
        Column(Modifier.fillMaxSize().drawBehind {drawRect(accent,alpha=flash.value)}){
            Row(Modifier.fillMaxWidth().height(headHeight).clickable(role=Role.Button,
                onClickLabel=if(expanded)"收起工具详情" else "展开工具详情",onClick=toggle)
                .semantics {stateDescription=label+if(expanded)"，已展开" else "，已收起"}.padding(horizontal=15.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Glyph(toolGlyph(name),16,tint=accent)
                Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){
                    Text(title,style=heading,maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(name!=title)Text(name,Modifier.padding(start=8.dp),style=type.labelSmall,
                        maxLines=1,overflow=TextOverflow.Ellipsis,color=colors.onSurfaceVariant)
                }
                Box(Modifier.size(6.dp).background(accent,CircleShape))
                Text(label,style=type.labelSmall,color=accent)
                Box(Modifier.graphicsLayer {rotationZ=rotation.value}){Glyph("down",15,tint=colors.onSurfaceVariant)}
            }
            if(expanded){
                val args=record.optString("arguments")
                val content=remember(args,output){
                    if(args.isBlank() || output.startsWith(args))output else "参数\n$args\n\n输出\n$output"
                }
                FollowingLog(content.ifBlank {"暂无输出"},Modifier.weight(1f).fillMaxWidth().padding(horizontal=15.dp),
                    followInitially=running)
            }else {
                val preview=if(running)output.takeLast(1600) else record.optString("summary").ifBlank {output}
                val area=Modifier.fillMaxWidth().weight(1f).clickable(role=Role.Button,onClickLabel="展开工具详情",onClick=toggle)
                    .padding(horizontal=15.dp)
                if(running)FollowingLog(preview,area,padding=0.dp)
                else Box(area){Text(preview,maxLines=2,overflow=TextOverflow.Ellipsis,style=type.bodySmall,color=colors.onSurfaceVariant)}
            }
            Spacer(Modifier.height(6.dp))
            if(running)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),color=accent,trackColor=colors.surfaceVariant)
            else Spacer(Modifier.height(2.dp))
        }
    }
}
