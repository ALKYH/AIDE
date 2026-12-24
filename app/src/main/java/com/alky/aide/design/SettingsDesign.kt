package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

internal val LocalSettingsUi=staticCompositionLocalOf {false}

@Composable internal fun AideMiuixTheme(content:@Composable ()->Unit){
    val scheme=MaterialTheme.colorScheme
    val colors=remember(scheme){
        val base=if(scheme.surface.luminance()>.5f)lightColorScheme() else darkColorScheme()
        base.copy(primary=scheme.primary,onPrimary=scheme.onPrimary,primaryVariant=scheme.primary,
            primaryContainer=scheme.primary,onPrimaryContainer=scheme.onPrimary,
            tertiaryContainer=scheme.primaryContainer,onTertiaryContainer=scheme.onPrimaryContainer,
            onBackgroundVariant=scheme.onSurfaceVariant)
    }
    MiuixTheme(colors=colors,content=content)
}

@Composable internal fun MiuixPanelStyle(content:@Composable ()->Unit){
    val colors=MiuixTheme.colorScheme
    val text=MiuixTheme.textStyles
    val typography=remember(text){androidx.compose.material3.Typography(titleLarge=text.title2,titleMedium=text.subtitle,titleSmall=text.subtitle,
        bodyLarge=text.main,bodyMedium=text.body1,bodySmall=text.body2,labelLarge=text.button,labelMedium=text.footnote1,labelSmall=text.footnote2)}
    val parentScheme=MaterialTheme.colorScheme
    val scheme=remember(parentScheme,colors){parentScheme.copy(surface=colors.surface,surfaceContainer=colors.surfaceContainer,
        onSurface=colors.onSurface,onSurfaceVariant=colors.onSurfaceVariantSummary,primary=colors.primary)}
    CompositionLocalProvider(LocalSettingsUi provides true,androidx.compose.material3.LocalContentColor provides colors.onSurface){
        MaterialTheme(colorScheme=scheme,typography=typography){androidx.compose.material3.ProvideTextStyle(text.main,content)}
    }
}

private val LocalPageTerminal=staticCompositionLocalOf<MutableState<State<TerminalSource>?>?> {null}

// Settings whose task is owned by a child provide its live output to the page toolbar.
@Composable internal fun PageTerminalOutput(source:TerminalSource){
    val slot=LocalPageTerminal.current ?: return
    val current=rememberUpdatedState(source)
    DisposableEffect(slot){
        slot.value=current
        onDispose {if(slot.value===current)slot.value=null}
    }
}

@Composable internal fun SettingsPageLayout(title:String,back:(()->Unit)?,terminal:TerminalSource=TerminalSource(title),
    actions:@Composable RowScope.()->Unit={},content:@Composable ColumnScope.()->Unit){
    SettingsPageFrame(title,back,terminal,actions){area->
        Column(area.verticalScroll(rememberScrollState()).padding(start=16.dp,end=16.dp,bottom=LocalDockInset.current+16.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
    }
}

@Composable internal fun SettingsPageFrame(title:String,back:(()->Unit)?,terminal:TerminalSource,
    actions:@Composable RowScope.()->Unit={},body:@Composable (Modifier)->Unit){
    val bar=MiuixScrollBehavior()
    val output=remember(title){mutableStateOf<State<TerminalSource>?>(null)}
    MiuixPanelStyle {
        CompositionLocalProvider(LocalPageTerminal provides output){
            Column(Modifier.fillMaxSize()){
                TopAppBar(title=title,color=androidx.compose.ui.graphics.Color.Transparent,scrollBehavior=bar,
                    defaultWindowInsetsPadding=false,actions={actions();TerminalAction(output.value?.value ?: terminal)},
                    navigationIcon={if(back!=null)ActionIcon("back","返回",onClick=back)})
                body(Modifier.fillMaxWidth().weight(1f).nestedScroll(bar.nestedScrollConnection))
            }
        }
    }
}

@Composable internal fun SettingsCard(title:String?=null,content:@Composable ColumnScope.()->Unit){
    Card(modifier=Modifier.fillMaxWidth()){
        if(title!=null)androidx.compose.material3.Text(title,
            Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=14.dp,bottom=8.dp).semantics {heading()},
            style=MiuixTheme.textStyles.subtitle,color=MiuixTheme.colorScheme.onSurface)
        content()
    }
}

@Composable internal fun SettingsSection(title:String,content:@Composable ColumnScope.()->Unit){
    Column(Modifier.fillMaxWidth()){
        SmallTitle(title,modifier=Modifier.semantics {heading()},insideMargin=PaddingValues(start=16.dp,end=16.dp,top=12.dp,bottom=7.dp))
        Card(Modifier.fillMaxWidth(),content=content)
    }
}

@Composable internal fun SettingsInfo(title:String,summary:String,icon:String?=null){
    top.yukonga.miuix.kmp.basic.BasicComponent(title=title,summary=summary,
        startAction=icon?.let {{Box(Modifier.padding(end=12.dp)){Glyph(it,20,tint=MiuixTheme.colorScheme.onSurfaceVariantSummary)}}})
}

@Composable internal fun SettingsChoice(title:String,options:List<String>,selected:String,summary:String?=null,
    enabled:Boolean=true,startAction:(@Composable ()->Unit)?=null,change:(String)->Unit){
    top.yukonga.miuix.kmp.preference.WindowDropdownPreference(items=options,selectedIndex=options.indexOf(selected),title=title,
        summary=summary,enabled=enabled,startAction=startAction,onSelectedIndexChange={change(options[it])})
}

@Composable internal fun SettingsAction(title:String,summary:String?=null,enabled:Boolean=true,click:()->Unit){
    top.yukonga.miuix.kmp.basic.BasicComponent(title=title,summary=summary,onClick=click,enabled=enabled,
        role=androidx.compose.ui.semantics.Role.Button)
}

@Composable internal fun SettingsForm(content:@Composable ColumnScope.()->Unit){
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
}

@Composable internal fun SettingsLink(icon:String,title:String,summary:String="",enabled:Boolean=true,open:()->Unit){
    ArrowPreference(title=title,summary=summary.ifBlank {null},onClick=open,enabled=enabled,
        startAction={Box(Modifier.padding(end=12.dp)){Glyph(icon,22,tint=MiuixTheme.colorScheme.onSurface)}})
}

@Composable internal fun SettingsSwitch(title:String,checked:Boolean,enabled:Boolean=true,summary:String?=null,change:(Boolean)->Unit){
    val touch=LocalTouch.current
    val feedback=androidx.compose.ui.platform.LocalHapticFeedback.current
    val rowFeedback=remember(feedback){object:androidx.compose.ui.hapticfeedback.HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType:androidx.compose.ui.hapticfeedback.HapticFeedbackType){
            // The row and draggable thumb share one toggle confirmation.
            if(hapticFeedbackType!=androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn &&
                hapticFeedbackType!=androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff)
                feedback.performHapticFeedback(hapticFeedbackType)
        }
    }}
    CompositionLocalProvider(androidx.compose.ui.platform.LocalHapticFeedback provides rowFeedback){
        top.yukonga.miuix.kmp.preference.SwitchPreference(checked,{next->
            if(next){change(true);touch?.play(TouchCue.On)}else{touch?.play(TouchCue.Off);change(false)}
        },title,modifier=Modifier.semantics {toggleableState=androidx.compose.ui.state.ToggleableState(checked)},
            enabled=enabled,summary=summary)
    }
}
