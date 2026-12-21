package com.alky.aide

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

@Composable
fun AideMiuixTheme(
    dark: Boolean,
    primary: Color,
    onPrimary: Color,
    container: Color,
    onContainer: Color,
    secondaryText: Color? = null,
    content: @Composable () -> Unit,
) {
    val colors = remember(dark, primary, onPrimary, container, onContainer, secondaryText) {
        val base = if (dark) darkColorScheme() else lightColorScheme()
        base.copy(
            primary = primary, onPrimary = onPrimary, primaryVariant = primary,
            primaryContainer = primary, onPrimaryContainer = onPrimary,
            tertiaryContainer = container, onTertiaryContainer = onContainer,
            onBackgroundVariant = secondaryText ?: base.onBackgroundVariant,
        )
    }
    MiuixTheme(colors = colors, content = content)
}
