package com.alky.aide

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.window.WindowListPopup
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun Action(text: String, enabled: Boolean = true, primary: Boolean = false, click: () -> Unit) {
    val c = MiuixTheme.colorScheme
    TextButton(text, click, enabled = enabled, minHeight = 44.dp, minWidth = 48.dp,
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
        colors = if (primary) ButtonDefaults.textButtonColorsPrimary(
            disabledColor = c.primary.copy(.12f), disabledTextColor = c.onSurface.copy(.48f)) else ButtonDefaults.textButtonColors())
}

data class WorkbenchChoice(val label: String, val enabled: Boolean = true,
    val selected: Boolean = false, val activate: () -> Unit)

@Composable fun WorkbenchMenu(
    expanded: Boolean, dismiss: () -> Unit, choices: List<WorkbenchChoice>, alignEnd: Boolean = false,
) {
    WindowListPopup(show = expanded, onDismissRequest = dismiss,
        alignment = if (alignEnd) PopupPositionProvider.Align.End else PopupPositionProvider.Align.Start) {
        ListPopupColumn {
            choices.forEachIndexed { index, choice ->
                DropdownImpl(text = choice.label, optionSize = choices.size, isSelected = choice.selected,
                    index = index, enabled = choice.enabled) { dismiss(); choice.activate() }
            }
        }
    }
}
