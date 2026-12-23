package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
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
    "list_files","list_root" -> "files"
    "read_file","read_lines" -> "file"
    "search_source" -> "search"
    "write_file","replace_at" -> "code"
    "git_status","git_diff" -> "graph"
    "install_apk","list_artifacts","inspect_release" -> "release"
    "run_project_tests","read_test_results" -> "term"
    "checkpoint_goal" -> "book"
    phoneTool -> "device"
    else -> "term"
}

private fun toolTitle(name:String)=when(name){
    "create_run_kotlin" -> "运行 Kotlin"
    "run_project_tests" -> "项目测试"
    "read_test_results" -> "测试结果"
    "inspect_release" -> "发布配置"
    "list_artifacts" -> "构建产物"
    "gradle_build" -> "Gradle 构建"
    "git_status" -> "Git 状态"
    "git_diff" -> "Git 差异"
    "git_review" -> "审查差异"
    "sandbox_inspect" -> "界面控件"
    "list_root" -> "Root 目录"
    inspectApkTool -> "分析 APK"
    "inspect_asset" -> "检查文件"
    "create_document" -> "创建文档"
    "transform_media" -> "转换媒体"
    termuxPackagesTool -> "Termux 工具"
    "terminal_command" -> "终端命令"
    else -> reviewTool(name)?.title ?: name.replace('_',' ')
}

private fun toolStateLabel(record:JSONObject,pending:Boolean)=when(record.optString("state")){
    "running"->if(pending)"待审批" else "执行中"
    "ok"->"已完成"
    "failed"->"失败"
    else->"已停止"
}

// The row reserves the preview once. Only its inner surface opens, so log writes
// cannot move the transcript. The final accent sweep is drawn behind the text.
private fun Modifier.toolLight(light:Color,entry:Animatable<Float,AnimationVector1D>,
    result:Animatable<Float,AnimationVector1D>,active:Boolean)=drawWithCache {
    val radius=CornerRadius(20.dp.toPx())
    val edge=Stroke(1.dp.toPx()*2)
    val wash=Brush.linearGradient(listOf(light.copy(alpha=.14f),Color.Transparent,light.copy(alpha=.05f)))
    val band=Brush.linearGradient(listOf(Color.Transparent,light.copy(alpha=.4f),Color.Transparent),
        start=Offset.Zero,end=Offset(size.width*.55f,size.height*.3f))
    onDrawWithContent {
        val t=result.value
        val flash=if(t<.19f)t/.19f else (1f-t)/.81f
        drawRoundRect(wash,cornerRadius=radius,alpha=if(active).62f else .22f)
        if(flash>0f)drawRoundRect(light,cornerRadius=radius,alpha=.12f*flash)
        drawRoundRect(light,cornerRadius=radius,style=edge,alpha=(if(active).16f else .09f)+flash*.34f)
        val sweep=if(entry.value<1f)entry.value else t
        if(sweep>0f && sweep<1f){
            translate(left=size.width*(1.85f*sweep-.76f)){
                // The angled gradient extends left of its origin at the bottom.
                drawRect(band,topLeft=Offset(-size.width,0f),
                    size=size.copy(width=size.width*3f),alpha=if(t>0f).35f else .26f)
            }
        }
        drawContent()
    }
}

@Composable internal fun ToolActivityCard(id:String,timeline:ChatTimeline,record:JSONObject,pending:Boolean,
    expanded:Boolean=false,viewport:Dp=LocalConfiguration.current.screenHeightDp.dp,open:()->Unit){
    val touch=LocalTouch.current
    val state=record.optString("state")
    val name=record.optString("name")
    val title=remember(name){toolTitle(name)}
    val running=state=="running"
    val label=toolStateLabel(record,pending)
    val colors=MaterialTheme.colorScheme
    val accent=when(state){
        "running"->colors.primary
        "ok"->if(colors.surface.luminance()>.5f)Color(0xff19734b) else Color(0xff80dfa7)
        "failed"->colors.error
        else->colors.outline
    }
    val light=when(state){
        "ok"->Color(0xff62ae8b)
        "failed"->Color(0xffc39d70)
        else->accent
    }
    // Miuix panels supply bodySmall with an unspecified line height. Use the
    // same explicit sp metrics for measurement and drawing in both surfaces.
    val summaryStyle=chatBody().copy(fontSize=12.sp,lineHeight=17.sp)
    val badgeStyle=chatLabel().copy(fontSize=11.sp,lineHeight=16.sp)
    val heading=chatLabel().copy(fontWeight=FontWeight.SemiBold,fontSize=13.sp)
    val headHeight=with(LocalDensity.current){maxOf(48.dp,heading.lineHeight.toDp()+22.dp)}
    val line=with(LocalDensity.current){summaryStyle.lineHeight.toDp()}
    val compact=headHeight+line*2+10.dp
    val full=maxOf(compact,viewport*2/3)
    val previewHeight=(headHeight+line*5+18.dp).coerceAtMost(full)

    // A fast file read may already be finished by the first composition.
    // A restored row or a past call must not replay a completion flash.
    var seen by rememberSaveable(id){mutableStateOf(false)}
    val fresh=remember(id){!seen && System.currentTimeMillis()-record.optLong("start") in 0..2000}
    val entry=remember(id){Animatable(if(fresh)0f else 1f)}
    val result=remember(id){Animatable(0f)}
    var preview by remember(id){mutableStateOf(running || fresh)}
    LaunchedEffect(id){
        seen=true
        if(fresh)entry.animateTo(1f,tween(420,easing=LinearEasing))
    }
    LaunchedEffect(id,state){
        if(!running && preview){
            snapshotFlow {entry.value}.first {it>=1f}
            if(state=="ok" || state=="failed"){
                result.animateTo(1f,tween(620,easing=LinearEasing)){
                    if(value>=.46f)preview=false
                }
            }else preview=false
        }
    }
    val detail=animateFloatAsState(if(expanded)1f else 0f,tween(if(expanded)360 else 290),label="工具详情")
    val showingDetail by remember {derivedStateOf {detail.value>.12f}}
    val output=if(running || expanded || showingDetail)toolOutput(timeline,id,record) else record.optString("detail")
    // Keep the last live lines steady through the flash, even if the final
    // receipt replaces the entire log in the same frame.
    var lastLines by remember(id){mutableStateOf("")}
    val live=if(running)remember(output){output.takeLast(1600)} else lastLines.ifBlank {output.takeLast(1600)}
    if(running)SideEffect {lastLines=live}
    val target=when {expanded->full;preview->previewHeight;else->compact}
    val height by animateDpAsState(target,tween(if(expanded)410 else 330,easing=FastOutSlowInEasing),label="工具卡高度")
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
    val shape=RoundedCornerShape(20.dp)
    Box(Modifier.fillMaxWidth().padding(vertical=4.dp).height(height).bringIntoViewRequester(reveal)){
        val unfold=FastOutSlowInEasing.transform(entry.value)
        Card(Modifier.fillMaxWidth().height(headHeight+(height-headHeight)*unfold)
            .graphicsLayer {
                alpha=(entry.value*3f).coerceAtMost(1f)
                transformOrigin=TransformOrigin(.12f,0f)
                scaleX=.91f+.09f*unfold
                translationY=10.dp.toPx()*(1f-unfold)
            }.clip(shape),colors=CardDefaults.defaultColors(color=colors.surfaceContainerLow)){
            Column(Modifier.fillMaxSize().toolLight(light,entry,result,running || expanded)){
                Row(Modifier.fillMaxWidth().height(headHeight).clickable(role=Role.Button,
                    onClickLabel=if(expanded)"收起工具详情" else "展开工具详情",onClick=toggle)
                    .semantics {stateDescription=label+if(expanded)"，已展开" else "，已收起"}.padding(horizontal=12.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Box(Modifier.size(29.dp).graphicsLayer {
                        rotationZ=-18f*(1f-unfold)
                        val pulse=1f+.14f*kotlin.math.sin(result.value*Math.PI).toFloat()
                        scaleX=pulse;scaleY=pulse
                    }.background(accent.copy(alpha=.12f),RoundedCornerShape(10.dp)),contentAlignment=Alignment.Center){
                        Glyph(toolGlyph(name),16,tint=accent)
                    }
                    Text(title,Modifier.weight(1f),style=heading,maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(state=="ok" || state=="failed"){
                        Box(Modifier.size(24.dp).background(accent.copy(alpha=.11f),CircleShape),contentAlignment=Alignment.Center){
                            Glyph(if(state=="ok")"check" else "close",15,label,tint=accent)
                        }
                    }else Row(Modifier.background(accent.copy(alpha=.11f),CircleShape).padding(horizontal=8.dp,vertical=4.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        Box(Modifier.size(5.dp).background(accent,CircleShape))
                        Text(label,style=badgeStyle,color=accent,maxLines=1)
                    }
                    Box(Modifier.graphicsLayer {rotationZ=180f*detail.value}){Glyph("down",15,tint=colors.onSurfaceVariant)}
                }
                val body=Modifier.fillMaxWidth().weight(1f).padding(horizontal=14.dp)
                if(expanded || showingDetail){
                    val args=record.optString("arguments")
                    val content=remember(name,args,output){
                        val bodyText=if(args.isBlank() || output.startsWith(args))output else "参数\n$args\n\n输出\n$output"
                        listOf(name,bodyText).filter(String::isNotBlank).joinToString("\n\n")
                    }
                    FollowingLog(content.ifBlank {"暂无输出"},body.graphicsLayer {
                        alpha=detail.value
                        translationY=(1f-detail.value)*10.dp.toPx()
                    },followInitially=running)
                }else {
                    val area=body.clickable(role=Role.Button,onClickLabel="展开工具详情",onClick=toggle)
                    // Measure the log at its final size while the surface reveals it.
                    // Otherwise tail following jumps up a line on every height change.
                    if(preview)FollowingLog(live,area.clipToBounds().wrapContentHeight(Alignment.Top,unbounded=true)
                        .height(previewHeight-headHeight-10.dp).graphicsLayer {
                            alpha=((entry.value-.17f)*2.2f).coerceIn(0f,1f)
                        },padding=0.dp)
                    else Box(area.graphicsLayer {
                        val progress=if(result.value==0f)1f else ((result.value-.46f)/.4f).coerceIn(0f,1f)
                        alpha=.25f+.75f*progress
                        translationY=(1f-progress)*6.dp.toPx()
                    }){Text(record.optString("summary").ifBlank {output},maxLines=2,
                        overflow=TextOverflow.Ellipsis,style=summaryStyle,color=colors.onSurfaceVariant)}
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}
