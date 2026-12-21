package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

val WorkbenchGutter = 14.dp
val WorkbenchGap = 8.dp

// Give actions their natural width before measuring a long project or file name.
@Composable fun WorkbenchToolbar(
    leading: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { leading() }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}
