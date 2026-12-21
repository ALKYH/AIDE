package com.alky.aide

import androidx.compose.runtime.*

/** Native material sits below shared gestures, labels and accessibility. */
internal interface MobileSurfaces {
    @Composable fun Glass(motion: DockMotion, count: Int, dark: Boolean)
    @Composable fun Terminal(remote: RemoteProject?, chat: MobileChat, project: String, dark: Boolean,
        close: () -> Unit, settings: () -> Unit, output: () -> Unit)
}

internal val LocalMobileSurfaces = staticCompositionLocalOf<MobileSurfaces?> { null }
