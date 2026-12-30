package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.window.WindowListPopup

internal val WorkbenchGutter = 14.dp
internal val WorkbenchGap = 8.dp

// Give actions their natural width before measuring a long project or file name.
@Composable internal fun WorkbenchToolbar(
    leading: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { leading() }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@Composable internal fun WorkbenchTitleBar(title: String, actions: @Composable RowScope.() -> Unit) {
    SmallTopAppBar(title = title, color = Color.Transparent, titlePadding = WorkbenchGap,
        actionIconPadding = 0.dp, navigationIconPadding = 0.dp,
        defaultWindowInsetsPadding = false, actions = actions)
}

internal enum class WorkbenchEmphasis { Quiet, Secondary, Primary }

internal val LocalButtonEmphasis=staticCompositionLocalOf {WorkbenchEmphasis.Quiet}

@Composable internal fun WorkbenchButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    emphasis: WorkbenchEmphasis = LocalButtonEmphasis.current,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = when (emphasis) {
        WorkbenchEmphasis.Primary -> ButtonDefaults.buttonColorsPrimary(
            disabledColor = MaterialTheme.colorScheme.primary.copy(alpha = .12f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f))
        WorkbenchEmphasis.Secondary -> ButtonDefaults.buttonColors()
        WorkbenchEmphasis.Quiet -> ButtonDefaults.buttonColors(
            color = Color.Transparent, disabledColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary)
    }
    Button(onClick, modifier, enabled, minWidth = 40.dp, minHeight = 48.dp,
        colors = colors, insideMargin = PaddingValues(horizontal = if (emphasis == WorkbenchEmphasis.Quiet) 8.dp else 16.dp, vertical = 4.dp)) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) colors.contentColor else colors.disabledContentColor) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
        }
    }
}

@Composable internal fun WorkbenchIcon(icon: String, label: String, enabled: Boolean, prominent: Boolean = false, click: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val background = if (!prominent) Color.Transparent else androidx.compose.animation.animateColorAsState(
        if (enabled) scheme.primary else scheme.onSurface.copy(alpha = .08f),
        androidx.compose.animation.core.tween(160), label = "图标底色").value
    val tint = androidx.compose.animation.animateColorAsState(
        if (prominent && enabled) scheme.onPrimary else scheme.onSurface.copy(alpha = if (enabled) 1f else .38f),
        androidx.compose.animation.core.tween(155), label = "图标可用状态").value
    // Miuix drops clickable semantics when disabled. Keep the glyph label and
    // disabled state on the same accessibility node, including the full target.
    IconButton(click, modifier = if (enabled) Modifier else Modifier.semantics(mergeDescendants = true) { disabled() },
        enabled = enabled, backgroundColor = background, minWidth = 48.dp, minHeight = 48.dp) {
        Glyph(icon, description = label, tint = tint)
    }
}

internal data class WorkbenchChoice(val label: String, val enabled: Boolean = true,
    val selected: Boolean = false, val activate: () -> Unit)

@Composable internal fun WorkbenchMenu(
    expanded: Boolean, dismiss: () -> Unit, choices: List<WorkbenchChoice>, alignEnd: Boolean = false, footer:String?=null,
) {
    WindowListPopup(show = expanded, onDismissRequest = dismiss,
        alignment = if (alignEnd) PopupPositionProvider.Align.End else PopupPositionProvider.Align.Start) {
        ListPopupColumn {
            choices.forEachIndexed { index, choice ->
                DropdownImpl(text = choice.label, optionSize = choices.size, isSelected = choice.selected,
                    index = index, enabled = choice.enabled) { dismiss(); choice.activate() }
            }
            if(footer!=null){
                androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal=16.dp),
                    color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.5f))
                androidx.compose.material3.Text(footer,Modifier.padding(horizontal=16.dp,vertical=10.dp),
                    style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable internal fun WorkspacePanelHeader(title:String,detail:String?,icon:String?=null,actions:@Composable RowScope.()->Unit){
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start=WorkbenchGutter,end=4.dp).heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically){
        if(icon!=null)WorkspaceIcon(icon,Modifier.padding(end=10.dp))
        Column(Modifier.weight(1f).padding(end=6.dp,top=5.dp,bottom=5.dp)){
            androidx.compose.material3.Text(title,style=workspaceTitle(),color=colors.onSurface,maxLines=1,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,modifier=Modifier.semantics {heading()})
            if(!detail.isNullOrBlank())androidx.compose.material3.Text(detail,style=workspaceMeta(),
                color=colors.onSurfaceVariant,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        actions()
    }
}

@Composable internal fun PanelHandle(label:String,modifier:Modifier=Modifier,close:()->Unit){
    Box(modifier.fillMaxWidth().height(32.dp).clickable(onClickLabel=label,onClick=close)
        .semantics {contentDescription=label},contentAlignment=Alignment.Center){
        Spacer(Modifier.size(40.dp,4.dp).background(top.yukonga.miuix.kmp.layout.BottomSheetDefaults.dragHandleColor(),
            androidx.compose.foundation.shape.CircleShape))
    }
}
