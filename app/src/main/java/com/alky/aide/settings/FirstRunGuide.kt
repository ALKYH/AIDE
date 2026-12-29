package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class GuideStep(val label: String, val title: String, val intro: String) {
    Look("个性化", "你的随身工作区", "写代码、整理文件，和助手一起完成任务。"),
    Model("模型服务", "选择你的助手", "本地助手无需联网。接入在线模型后，可以让助手规划任务、修改代码和调用工具。"),
    Assistant("助手偏好", "技能与记忆", "技能与记忆可发给模型，请勿保存敏感信息。"),
    Workspace("工作区与权限", "划定操作范围", "全局模式可跨目录跟踪助手的文件改动。"),
    Tools("工具与运行", "准备常用工具", "基础工具已内置，可按需扩展运行环境。");

    companion object {
        fun resume(guide: SharedPreferences): GuideStep {
            val saved = guide.getString("guideStep", null)
            // Both of the old environment and scheme screens now live under Tools.
            return entries.firstOrNull { it.name == saved }
                ?: if (guide.getString("step", "") in listOf("1","2")) Tools else Look
        }
    }
}

@Composable internal fun FirstRunGuide(
    ws: Workspace, guide: SharedPreferences, session: ModelSession, modifier: Modifier,
    logoModifier: Modifier = Modifier, launch: () -> Float = { 1f }, finish: (generate: Boolean) -> Unit
) {
    val settings = remember(ws) { ws.context.getSharedPreferences("studio", 0) }
    val knowledge = remember(ws) { KnowledgeStore.shared(ws.context) }
    val first = remember(guide) { !guide.getBoolean("complete", false) }
    var step by remember { mutableStateOf(GuideStep.resume(guide)) }
    var details by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val scrolls = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    val touch = LocalTouch.current
    var leaving by remember { mutableStateOf(false) }

    fun leave(generate: Boolean = false) {
        if (leaving) return
        leaving = true
        focus.clearFocus()
        guide.edit().remove("step").remove("guideStep").apply()
        finish(generate)
    }
    fun go(next: GuideStep) {
        if (leaving || next == step) return
        touch?.play(TouchCue.Detent)
        focus.clearFocus()
        step = next
        guide.edit().remove("step").putString("guideStep",next.name).apply()
    }
    fun open(page: String) {
        if (details.lastOrNull() != page) details = ArrayList(details + page)
    }
    fun back() {
        focus.clearFocus()
        when {
            details.isNotEmpty() -> details = ArrayList(details.dropLast(1))
            step != GuideStep.Look -> go(GuideStep.entries[step.ordinal - 1])
            !first -> leave()
        }
    }

    val backProgress = rememberBackPreview(details.isNotEmpty() || step != GuideStep.Look || !first) { back() }
    val background = MaterialTheme.colorScheme.surface
    val primary = MaterialTheme.colorScheme.primary
    val tint by animateColorAsState(primary.copy(alpha = if (step == GuideStep.Look) .115f else .056f),
        tween(310), label = "引导背景")
    val wash = Brush.verticalGradient(0f to tint, .56f to background.copy(alpha = 0f))
    MiuixPanelStyle {
        BoxWithConstraints(modifier.backPreview(backProgress).background(background).background(wash)
            .safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            val compact = maxHeight < 660.dp || LocalDensity.current.fontScale > 1.16f
            val showArtwork = maxHeight >= 440.dp
            // The host already reserves space for the dock when reopened from settings.
            CompositionLocalProvider(LocalDockInset provides 0.dp) {
                PanelSwap(details.lastOrNull().orEmpty(), Modifier.widthIn(max=540.dp).fillMaxSize(),
                    fixedSize=true, direction={from,to -> if (to.isEmpty() || from !in details) -1 else 1 }) { detail ->
                    if (detail.isNotEmpty()) {
                        GuideDetail(detail,ws,settings,knowledge,session,::open,::back)
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            Row(Modifier.fillMaxWidth().padding(start=22.dp,end=14.dp).heightIn(min=56.dp),
                                verticalAlignment=Alignment.CenterVertically) {
                                if(first) AideWordmark(logoModifier.size(86.dp,25.dp))
                                else Text("设置引导", style=MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.weight(1f))
                                WorkbenchButton({leave()},emphasis=WorkbenchEmphasis.Quiet) {
                                    Text(if(first)"稍后设置" else "退出引导",color=MaterialTheme.colorScheme.primary)
                                }
                            }
                            Column(Modifier.fillMaxWidth().weight(1f).graphicsLayer {
                                val t = launch()
                                alpha=t
                                translationY=(1f-t)*22.dp.toPx()
                            }) {
                                GuideProgress(step)
                                Spacer(Modifier.height(6.dp))
                                PanelSwap(step,Modifier.fillMaxWidth().weight(1f),fixedSize=true,
                                    direction={from,to -> to.ordinal.compareTo(from.ordinal)}) { shown ->
                                    scrolls.SaveableStateProvider(shown.name) {
                                        val scroll = rememberScrollState()
                                        Column(Modifier.fillMaxSize().drawWithCache {
                                            val fade = Brush.verticalGradient(listOf(Color.Transparent,background),
                                                startY=size.height-22.dp.toPx(),endY=size.height)
                                            onDrawWithContent {
                                                drawContent()
                                                if(scroll.canScrollForward) drawRect(fade)
                                            }
                                        }.verticalScroll(scroll)
                                            .padding(horizontal=18.dp).padding(top=if(compact) 6.dp else 12.dp,bottom=10.dp),
                                            verticalArrangement=Arrangement.spacedBy(10.dp)) {
                                            if(shown==GuideStep.Look && showArtwork) WelcomeArtwork(compact)
                                            GuideHeading(shown,compact,ws.isHello)
                                            when (shown) {
                                                GuideStep.Look -> GuideAppearance(settings)
                                                GuideStep.Model -> GuideModel(settings,::open)
                                                GuideStep.Assistant -> GuideAssistant(settings,knowledge,::open)
                                                GuideStep.Workspace -> GuideWorkspace(ws,settings,::open)
                                                GuideStep.Tools -> GuideTools(ws,settings,::open) { leave(true) }
                                            }
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=10.dp),
                                    verticalAlignment=Alignment.CenterVertically,
                                    horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                    androidx.compose.animation.AnimatedVisibility(step!=GuideStep.Look,
                                        enter=expandHorizontally(expandFrom=Alignment.Start)+fadeIn(),
                                        exit=shrinkHorizontally(shrinkTowards=Alignment.Start)+fadeOut()) {
                                        WorkbenchButton(::back,Modifier.heightIn(min=52.dp).widthIn(min=98.dp),
                                            emphasis=WorkbenchEmphasis.Secondary) { Text("上一步") }
                                    }
                                    WorkbenchButton({
                                        if (step==GuideStep.Tools) leave()
                                        else go(GuideStep.entries[step.ordinal+1])
                                    }, Modifier.weight(1f).heightIn(min=52.dp),enabled=!leaving,
                                        emphasis=WorkbenchEmphasis.Primary) {
                                        Text(when {
                                            step!=GuideStep.Tools -> "下一步"
                                            first -> "开始使用"
                                            else -> "完成设置"
                                        })
                                        Spacer(Modifier.width(6.dp))
                                        Glyph(if(step==GuideStep.Tools)"check" else "right",18)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun GuideProgress(step: GuideStep) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal=22.dp).padding(top=6.dp)
        .semantics(mergeDescendants=true) {
            progressBarRangeInfo=ProgressBarRangeInfo(step.ordinal+1f,0f..GuideStep.entries.size.toFloat())
        }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        GuideStep.entries.forEach { item ->
            val color by animateColorAsState(when {
                item > step -> scheme.onSurface.copy(alpha=.10f)
                item == step -> scheme.primary
                else -> scheme.primary.copy(alpha=.48f)
            },tween(280),label="引导进度")
            Spacer(Modifier.weight(1f).height(4.dp).background(color,CircleShape))
        }
    }
}

@Composable private fun GuideHeading(step: GuideStep, compact: Boolean, hello: Boolean) {
    Column(Modifier.fillMaxWidth().padding(horizontal=5.dp),
        verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Text("0${step.ordinal+1}  /  0${GuideStep.entries.size}    ${step.label}",
            fontSize=13.sp, fontWeight=FontWeight.SemiBold, color=MaterialTheme.colorScheme.primary)
        Text(step.title,Modifier.semantics { heading() },
            fontSize=if(compact) 24.sp else 29.sp,lineHeight=if(compact) 31.sp else 37.sp,
            fontWeight=FontWeight.SemiBold,letterSpacing=(-.4).sp)
        val intro = if (hello && step == GuideStep.Tools) "无需安装组件，发送 /hello 即可试用。" else step.intro
        Text(intro,style=MaterialTheme.typography.bodyMedium,
            color=lerp(MaterialTheme.colorScheme.onSurfaceVariant,MaterialTheme.colorScheme.onSurface,.22f))
    }
}
