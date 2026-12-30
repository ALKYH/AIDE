package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onPlaced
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
    createFlowTool -> "workflow"
    publishSchemeTool -> "tiles"
    "list_files","list_root" -> "files"
    "read_file","read_lines" -> "file"
    previewFileTool -> "files"
    "search_source" -> "search"
    "write_file","replace_at" -> "code"
    "git_status","git_diff" -> "graph"
    "install_apk","list_artifacts","inspect_release" -> "release"
    "run_project_tests","read_test_results" -> "term"
    in pythonActions,pythonTool -> "code"
    readSkillTool,manageSkillTool -> "skill"
    memoryTool,"checkpoint_goal" -> "book"
    phoneTool -> "device"
    else -> "term"
}

private fun toolTitle(name:String)=when(name){
    "create_run_kotlin" -> uiString(R.string.chat_kotlin)
    "run_project_tests" -> uiString(R.string.chat_project_tests)
    "read_test_results" -> uiString(R.string.chat_test_results)
    "inspect_release" -> uiString(R.string.chat_chain)
    "list_artifacts" -> uiString(R.string.chat_build_artifacts)
    "gradle_build" -> uiString(R.string.chat_gradle)
    "git_status" -> uiString(R.string.chat_git_status)
    "git_diff" -> uiString(R.string.chat_git_diff)
    "git_review" -> uiString(R.string.chat_review_diff)
    "sandbox_inspect" -> uiString(R.string.chat_controls)
    "list_root" -> uiString(R.string.chat_root)
    inspectApkTool -> uiString(R.string.chat_apk)
    "inspect_asset" -> uiString(R.string.chat_file_info)
    "create_document" -> uiString(R.string.chat_doc)
    "transform_media" -> uiString(R.string.chat_convert)
    termuxPackagesTool -> uiString(R.string.chat_termux)
    "terminal_command" -> uiString(R.string.chat_command)
    else -> reviewTool(name)?.title?.let(::chatLabel) ?: name.replace('_',' ')
}

private fun toolStateLabel(state:String,pending:Boolean)=when(state){
    "running"->if(pending)uiString(R.string.chat_awaiting_approval) else uiString(R.string.chat_executing)
    "ok"->uiString(R.string.chat_done)
    "failed"->uiString(R.string.chat_failed)
    "recorded"->uiString(R.string.chat_recorded)
    else->uiString(R.string.chat_stopped)
}

// One uniform tint behind the content. No changes to the rim, glyphs or shadows.
internal fun resultTint(progress:Float):Float {
    val t=progress.coerceIn(0f,1f)
    val a=if(t<.24f)t/.24f else (1f-t)/.76f
    return .16f*a*a*(3f-2f*a)
}

@Composable internal fun ToolActivityCard(id:String,timeline:ChatTimeline,record:JSONObject,pending:Boolean,
    expanded:Boolean=false,viewport:Dp=LocalConfiguration.current.screenHeightDp.dp,nested:Boolean=false,stagger:Int=0,bottomInset:Dp=0.dp,open:()->Unit){
    val touch=LocalTouch.current
    // A local tool can return before Compose even measures its row. Only stage
    // presentation: the receipt, follow-up calls and history remain immediate.
    val motion=remember(timeline,id){timeline.arrival(id)}
    val fresh=motion!=null
    val entry=remember(timeline,id){Animatable(motion?.progress ?: 1f)}
    val arriving by remember(entry){derivedStateOf {entry.value<1f}}
    val outcome=record.optString("state")
    val state=if(arriving)"running" else outcome
    val name=record.optString("name")
    val display=if(name==phoneTool && outcome=="running")
        PhoneDisplayControl.session.collectAsState().value?.takeIf {it.card==id} else null
    val title=if(display==null)remember(name){toolTitle(name)} else uiString(R.string.chat_tool_phone_display)
    val running=state=="running"
    val label=if(display!=null)phoneDisplayLabel(display) else toolStateLabel(state,pending && outcome=="running")
    val colors=MaterialTheme.colorScheme
    val accent by androidx.compose.animation.animateColorAsState(when(state){
        "running"->colors.onSurfaceVariant
        "ok"->if(colors.surface.luminance()>.5f)Color(0xff19734b) else Color(0xff80dfa7)
        "failed"->colors.error
        else->colors.outline
    },tween(205),label="工具状态颜色")
    val light=if(state=="failed")Color(0xffd86570) else Color(0xff40ad79)
    // Miuix panels supply bodySmall with an unspecified line height. Use the
    // same explicit sp metrics for measurement and drawing in both surfaces.
    val summaryStyle=chatBody().copy(fontSize=12.sp,lineHeight=17.sp)
    val badgeStyle=chatLabel().copy(fontSize=11.sp,lineHeight=16.sp)
    val heading=chatLabel().copy(fontWeight=FontWeight.SemiBold,fontSize=13.sp)
    val headHeight=with(LocalDensity.current){maxOf(48.dp,heading.lineHeight.toDp()+22.dp)}
    val line=with(LocalDensity.current){summaryStyle.lineHeight.toDp()}
    val compact=headHeight+line*(if(nested)1 else 2)+10.dp
    val full=maxOf(compact,viewport*2/3)
    val previewHeight=(headHeight+line*(if(display!=null)3 else if(nested)2 else 5)+18.dp).coerceAtMost(full)

    var placed by remember(id){mutableStateOf(false)}
    val view=androidx.compose.ui.platform.LocalView.current
    val density=LocalDensity.current
    val arrival=remember(entry,view,density,nested){
        if(fresh && android.os.Build.VERSION.SDK_INT>=31 && view.isHardwareAccelerated &&
            android.animation.ValueAnimator.areAnimatorsEnabled() &&
            !view.context.getSystemService(android.view.accessibility.AccessibilityManager::class.java).isTouchExplorationEnabled)
            VerticalBlur((if(nested)3.45f else 4.3f)*density.density) else null
    }
    val result=remember(id){Animatable(0f)}
    var preview by remember(id){mutableStateOf(running || fresh)}
    if(motion!=null)LaunchedEffect(id){
        // Lazy prefetch must not spend the animation before the first placement.
        snapshotFlow {placed}.first {it}
        val from=maxOf(entry.value,motion.progress)
        entry.snapTo(from)
        entry.animateTo(1f,tween((460*(1f-from)).roundToInt().coerceAtLeast(1),
            delayMillis=if(from==0f)stagger else 0,easing=LinearEasing)){
            motion.progress=maxOf(motion.progress,value)
        }
    }
    LaunchedEffect(id,state){
        if(!running && preview){
            if(state=="ok" || state=="failed"){
                result.animateTo(1f,tween(620,easing=LinearEasing)){
                    if(value>=.46f)preview=false
                }
            }else preview=false
        }
    }
    val detail=animateFloatAsState(if(expanded)1f else 0f,tween(if(expanded)360 else 290),label="工具详情")
    val showingDetail by remember {derivedStateOf {detail.value>.12f}}
    val output=when {
        arriving && outcome!="running"->record.optString("arguments").ifBlank {if(name==phoneTool)uiString(R.string.chat_tool_phone_start) else uiString(R.string.chat_executing_tool, name)}
        running || expanded || showingDetail->toolOutput(timeline,id,record)
        else->record.optString("detail")
    }
    // Keep the last live lines steady through the flash, even if the final
    // receipt replaces the entire log in the same frame.
    var lastLines by remember(id){mutableStateOf("")}
    val live=if(running)remember(output){output.takeLast(1600)} else lastLines.ifBlank {output.takeLast(1600)}
    if(running)SideEffect {lastLines=live}
    val target=when {expanded->full;preview->previewHeight;else->compact}
    val height by animateDpAsState(target,tween(if(expanded)410 else 330,easing=FastOutSlowInEasing),label="工具卡高度")
    val reveal=remember(id){BringIntoViewRequester()}
    LaunchedEffect(expanded,target,bottomInset){
        if(expanded){
            snapshotFlow {height}.first {it==target}
            // The list extends behind the floating composer. For a group only reveal
            // this child's bounds, allowing the other children to scroll offscreen.
            val rect=if(bottomInset>0.dp)with(density){
                androidx.compose.ui.geometry.Rect(0f,0f,1f,(target+bottomInset).toPx())
            } else null
            reveal.bringIntoView(rect)
        }
    }
    val toggle={
        touch?.play(if(expanded)TouchCue.Close else TouchCue.Open)
        open()
    }
    val shape=RoundedCornerShape(20.dp)
    // Only size and drawing depend on the two clocks. A new frame should not
    // recompose the title, log, interaction handlers or the rest of a tool deck.
    val unfold=remember(entry){derivedStateOf {
        FastOutSlowInEasing.transform((entry.value*1.12f).coerceAtMost(1f))
    }}
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp).bringIntoViewRequester(reveal)
        .then(if(fresh)Modifier.onPlaced {placed=true} else Modifier)){
        val base=if(nested)colors.surface else colors.surfaceContainerLow
        Card(Modifier.fillMaxWidth().layout {measurable,limits->
            val reserved=limits.constrainHeight(height.roundToPx())
            val head=headHeight.toPx().coerceAtMost(reserved.toFloat())
            val shown=(head+(reserved-head)*unfold.value).roundToInt()
            val child=measurable.measure(limits.copy(minHeight=shown,maxHeight=shown))
            layout(child.width,reserved){child.placeRelative(0,0)}
        }
            .graphicsLayer {
                val t=entry.value
                renderEffect=arrival?.at(toolArrivalBlur(t))
                val lift=1f-t
                val spring=lift*lift*kotlin.math.cos(2f*Math.PI.toFloat()*t)
                alpha=FastOutSlowInEasing.transform((t*1.68f).coerceAtMost(1f))
                transformOrigin=TransformOrigin(.14f,.18f)
                scaleX=1f-.14f*spring
                scaleY=1f-.27f*spring
                translationY=24.dp.toPx()*spring
                translationX=-6.dp.toPx()*lift*lift
            }.clip(shape),colors=CardDefaults.defaultColors(color=base)){
            Column(Modifier.fillMaxSize().drawBehind {
                val strength=resultTint(result.value)
                if(strength>0f)drawRect(light,alpha=strength)
            }){
                Row(Modifier.fillMaxWidth().height(headHeight).clickable(role=Role.Button,
                    onClickLabel=if(expanded)uiString(R.string.chat_hide_tool) else uiString(R.string.chat_show_tool),onClick=toggle)
                    .semantics {stateDescription=uiString(R.string.chat_detail_state, label, if(expanded)uiString(R.string.chat_expanded) else uiString(R.string.chat_collapsed))}.padding(horizontal=12.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Box(Modifier.size(29.dp).graphicsLayer {
                        rotationZ=-18f*(1f-unfold.value)
                        scaleX=.82f+.18f*unfold.value
                        scaleY=scaleX
                    }.background(accent.copy(alpha=.12f),RoundedCornerShape(10.dp)),contentAlignment=Alignment.Center){
                        Glyph(toolGlyph(name),16,tint=accent)
                    }
                    Text(title,Modifier.weight(1f),style=heading,maxLines=1,overflow=TextOverflow.Ellipsis)
                    ChatSwap(state to label,align=Alignment.CenterEnd){(status,description)->
                        if(status=="ok" || status=="failed"){
                            Box(Modifier.size(24.dp).background(accent.copy(alpha=.11f),CircleShape),contentAlignment=Alignment.Center){
                                Glyph(if(status=="ok")"check" else "close",15,description,tint=accent)
                            }
                        }else Row(Modifier.background(accent.copy(alpha=.11f),CircleShape).padding(horizontal=8.dp,vertical=4.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            Box(Modifier.size(5.dp).background(accent,CircleShape))
                            Text(description,style=badgeStyle,color=accent,maxLines=1)
                        }
                    }
                    Box(Modifier.graphicsLayer {rotationZ=180f*detail.value}){Glyph("down",15,tint=colors.onSurfaceVariant)}
                }
                val showOverview by remember {derivedStateOf {detail.value<.36f}}
                Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal=14.dp).clipToBounds()){
                    val body=Modifier.fillMaxSize()
                    if(expanded || showingDetail){
                        val args=record.optString("arguments")
                        val content=remember(name,args,output){
                            val bodyText=if(args.isBlank() || output.startsWith(args))output else uiString(R.string.chat_args_output, args, output)
                            listOf(name,bodyText).filter(String::isNotBlank).joinToString("\n\n")
                        }
                        val area=body.graphicsLayer {
                            alpha=detail.value
                            translationY=(1f-detail.value)*10.dp.toPx()
                        }
                        if(display!=null)PhonePreview(display,content,expanded,area)
                        else FollowingLog(content.ifBlank {uiString(R.string.chat_no_output)},area,followInitially=running)
                    }
                    if(showOverview){
                        val hit=if(expanded)Modifier.blockExitingPanel() else
                            Modifier.clickable(role=Role.Button,onClickLabel=uiString(R.string.chat_show_tool),onClick=toggle)
                        val area=body.then(hit).graphicsLayer {
                            alpha=(1f-detail.value/.36f).coerceIn(0f,1f)
                            translationY=-detail.value*12.dp.toPx()
                        }
                        // Measure the log at its final size while the surface reveals it.
                        // Otherwise tail following jumps up a line on every height change.
                        if(display!=null)PhonePreviewSummary(display,area)
                        else if(preview)FollowingLog(live,area.clipToBounds().wrapContentHeight(Alignment.Top,unbounded=true)
                            .height(previewHeight-headHeight-10.dp).graphicsLayer {
                                alpha=((entry.value-.17f)*2.2f).coerceIn(0f,1f)*((.46f-result.value)/.24f).coerceIn(0f,1f)
                            },padding=0.dp)
                        else Box(area.graphicsLayer {
                            val progress=if(result.value==0f)1f else ((result.value-.46f)/.4f).coerceIn(0f,1f)
                            alpha=progress
                            translationY=(1f-progress)*6.dp.toPx()
                        }){Text(record.optString("summary").ifBlank {output},maxLines=if(nested)1 else 2,
                            overflow=TextOverflow.Ellipsis,style=summaryStyle,color=colors.onSurfaceVariant)}
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        if(name==phoneTool && !running)PhoneNote(record.optString("noteId"))
    }
}

@Composable internal fun PhoneNote(id:String){
    ChatSlot(id.takeIf {it.isNotBlank()}){noteId->
        val ctx=androidx.compose.ui.platform.LocalContext.current
        MenuRow("file",uiString(R.string.chat_note),uiString(R.string.chat_note_help)){ResearchFiles.open(ctx,noteId)}
    }
}
