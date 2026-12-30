package com.alky.aide

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class PlanStatus(val label:String){Pending("待处理"),Active("进行中"),Done("已完成")}
internal data class PlanStep(val text:String,val status:PlanStatus)

internal fun planSteps(lines:List<String>):List<PlanStep> = lines.take(32).mapNotNull {raw->
    val line=raw.trimStart()
    val mark=line.substringBefore(" · ","")
    val status=when(mark){
        "✓","已完成","completed" -> PlanStatus.Done
        "进行中","inProgress","in_progress" -> PlanStatus.Active
        "待处理","pending" -> PlanStatus.Pending
        else -> return@mapNotNull if(line.isNotBlank())PlanStep(line.trimEnd(),PlanStatus.Pending) else null
    }
    val label=line.substringAfter(" · ").trim()
    if(label.isEmpty())null else PlanStep(label,status)
}

@Composable internal fun ChatPlan(lines:List<String>,live:Boolean){
    val steps=remember(lines){planSteps(lines)}
    if(steps.isEmpty())return
    val completed=steps.count {it.status==PlanStatus.Done}
    val active=steps.indexOfFirst {it.status==PlanStatus.Active}.takeIf {it>=0}
        ?: steps.indexOfFirst {it.status==PlanStatus.Pending}.takeIf {it>=0}
    var expanded by rememberSaveable {mutableStateOf(false)}
    val theme=MaterialTheme.colorScheme
    val touch=LocalTouch.current
    val info=uiString(R.string.chat_checklist_count, completed, steps.size)
    val current=if(live && !expanded)active?.let {steps[it].text} else null
    Card(Modifier.fillMaxWidth().padding(vertical=4.dp),colors=CardDefaults.defaultColors(color=theme.surfaceContainerLow)){
        Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel=if(expanded)uiString(R.string.chat_checklist_close) else uiString(R.string.chat_checklist_open)){
            touch?.play(if(expanded)TouchCue.Close else TouchCue.Open)
            expanded=!expanded
        }.semantics {
            contentDescription=info
            stateDescription=if(expanded)uiString(R.string.chat_expanded) else uiString(R.string.chat_collapsed)
        }.heightIn(min=48.dp).padding(horizontal=14.dp,vertical=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            ChatSwap(completed==steps.size){done->Glyph(if(done)"check" else "book",18,tint=theme.primary)}
            Text(uiString(R.string.chat_checklist),style=MaterialTheme.typography.labelLarge)
            ChatSwap("$completed/"+steps.size){count->Text(count,style=MaterialTheme.typography.labelMedium,color=theme.primary)}
            ChatSwap(current.orEmpty(),Modifier.weight(1f)){step->
                Text(step,style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis,color=theme.onSurfaceVariant)
            }
            val rotation=androidx.compose.animation.core.animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="清单箭头")
            Box(Modifier.graphicsLayer {rotationZ=rotation.value}){Glyph("down",16,tint=theme.outline)}
        }
        PanelExpansion(expanded){
            val state=rememberLazyListState(if(live && active!=null)(active-1).coerceAtLeast(0) else 0)
            LaunchedEffect(active){if(live && active!=null)state.animateScrollToItem((active-1).coerceAtLeast(0))}
            val height=(LocalConfiguration.current.screenHeightDp*.23f).coerceIn(92f,212f)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=height.dp),state=state,
                contentPadding=PaddingValues(start=14.dp,end=14.dp,bottom=10.dp)){
                items(steps.size){index->
                    val task=steps[index]
                    val color by androidx.compose.animation.animateColorAsState(when(task.status){
                        PlanStatus.Done -> theme.tertiary
                        PlanStatus.Active -> theme.primary
                        PlanStatus.Pending -> theme.outline
                    },label="计划状态颜色")
                    Row(Modifier.fillMaxWidth().padding(vertical=6.dp).semantics(mergeDescendants=true){
                        stateDescription=chatLabel(task.status.label)
                    },horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        Box(Modifier.padding(top=1.dp).size(18.dp).background(color.copy(alpha=.12f),CircleShape),
                            contentAlignment=Alignment.Center){
                            ChatSwap(task.status,align=Alignment.Center){status->
                                when(status){
                                    PlanStatus.Done -> Glyph("check",12,tint=color)
                                    PlanStatus.Active -> Box(Modifier.size(7.dp).background(color,CircleShape))
                                    PlanStatus.Pending -> Text((index+1).toString(),style=MaterialTheme.typography.labelSmall,color=color)
                                }
                            }
                        }
                        val ink by androidx.compose.animation.animateColorAsState(
                            if(task.status==PlanStatus.Active)theme.onSurface else theme.onSurfaceVariant,label="计划文字")
                        ChatSwap(task.text,Modifier.weight(1f)){text->
                            Text(text,style=MaterialTheme.typography.bodyMedium,color=ink)
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(theme.outlineVariant.copy(alpha=.4f))){
            val fraction=androidx.compose.animation.core.animateFloatAsState(completed.toFloat()/steps.size,panelSpring(),label="计划进度")
            Box(Modifier.fillMaxSize().graphicsLayer {
                transformOrigin=androidx.compose.ui.graphics.TransformOrigin(0f,.5f)
                scaleX=fraction.value.coerceIn(0f,1f)
            }.background(theme.primary))
        }
    }
}

// A choice completes only the pending question. It cannot authorize a separate tool request.
@Composable internal fun QuestionDock(prompt:AgentQuestion,custom:()->Unit,stop:(()->Unit)?){
    val focus=LocalFocusManager.current
    LaunchedEffect(prompt){focus.clearFocus()}
    val theme=MaterialTheme.colorScheme
    val touch=LocalTouch.current
    fun answer(value:String?){
        if(prompt.answer.complete(value))touch?.play(TouchCue.Close)
    }
    val height=LocalConfiguration.current.screenHeightDp.dp
    AidePanel(Modifier.fillMaxWidth().heightIn(max=height*.54f)){
        Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=6.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Glyph("chat",18,tint=theme.primary)
                Text(uiString(R.string.chat_question_pending),Modifier.weight(1f).padding(start=8.dp),style=MaterialTheme.typography.labelLarge,color=theme.primary)
                WorkbenchButton({answer(null)}){Text(uiString(R.string.chat_skip))}
                AnimatedVisibility(stop!=null){ActionIcon("stop",uiString(R.string.chat_stop),stop!=null){stop?.invoke()}}
            }
            Column(Modifier.fillMaxWidth().weight(1f,fill=false).verticalScroll(rememberScrollState())){
                Text(prompt.title,Modifier.padding(start=4.dp,end=4.dp,bottom=10.dp).semantics {heading()},
                    style=MaterialTheme.typography.titleMedium)
                if(prompt.choices.isNotEmpty()){
                    Card(Modifier.fillMaxWidth(),colors=CardDefaults.defaultColors(color=theme.surfaceContainerLowest)){
                        prompt.choices.forEachIndexed {i,option->
                            if(i!=0)Spacer(Modifier.fillMaxWidth().padding(start=46.dp,end=12.dp).height(1.dp)
                                .background(theme.outlineVariant.copy(alpha=.45f)))
                            BasicComponent(title=option,onClick={answer(option)},role=Role.Button,
                                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),
                                insideMargin=PaddingValues(horizontal=12.dp,vertical=9.dp),
                                startAction={
                                    Box(Modifier.padding(end=10.dp).size(24.dp).background(theme.primaryContainer,CircleShape),
                                        contentAlignment=Alignment.Center){
                                        Text((i+1).toString(),style=MaterialTheme.typography.labelMedium,color=theme.onPrimaryContainer)
                                    }
                                },endActions={Glyph("right",16,tint=theme.outline)})
                        }
                    }
                }
            }
            WorkbenchButton(custom,modifier=Modifier.fillMaxWidth()){
                Glyph("keyboard",18)
                Spacer(Modifier.width(8.dp))
                Text(if(prompt.choices.isEmpty())uiString(R.string.chat_answer_enter) else uiString(R.string.chat_answer_custom))
            }
        }
    }
}

// Only the actual answer may be displayed as a user bubble. Model-written role labels
// inside the question are part of the prompt, never delimiters.
internal fun questionReceipt(prompt:String,detail:String):Pair<String,String>{
    val prefix="问题："+prompt+"\n"
    if(prompt.isBlank() || !detail.startsWith(prefix))return detail to ""
    val response=detail.removePrefix(prefix)
    return prompt to when{
        response.startsWith("用户回答：")->response.removePrefix("用户回答：")
        response=="用户跳过，未选择答案。"->"已跳过"
        else->""
    }
}

@Composable internal fun QuestionReceipt(prompt:String,detail:String){
    val theme=MaterialTheme.colorScheme
    val (q,a)=questionReceipt(prompt,detail)
    SelectionContainer {
        Column(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            ChatSwap(q){question->Text(question,style=MiuixTheme.textStyles.body2,color=theme.onSurfaceVariant)}
            ChatSlot(a.takeIf {it.isNotBlank()}){answer->
                Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterEnd){
                    ChatSwap(answer,align=Alignment.CenterEnd){text->
                        Text(text,Modifier.background(theme.secondaryContainer,RoundedCornerShape(18.dp,18.dp,6.dp,18.dp))
                            .padding(horizontal=14.dp,vertical=10.dp),style=MiuixTheme.textStyles.body1,color=theme.onSecondaryContainer)
                    }
                }
            }
        }
    }
}
