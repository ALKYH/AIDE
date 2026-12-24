package com.alky.aide

import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange

internal class EditorViewport {
    var selection by mutableStateOf(TextRange.Zero)
    var scrollY=0
}
