package com.alky.aide

import android.content.Context
import android.content.res.AssetManager
import java.io.FileNotFoundException
import java.io.InputStream

// Both editions share one DEX. Resolve only a requested, version-pinned component.
// Missing assets use the normal online installer. Verification errors must propagate.
internal fun Context.offlineExtension(name: String): InputStream? {
    require(name.isNotBlank() && '/' !in name && '\\' !in name)
    return try {
        assets.open("offline/$name", AssetManager.ACCESS_STREAMING)
    } catch (_: FileNotFoundException) {
        null
    }
}

// The edition is immutable for this process. No network or payload decompression.
internal fun Context.includesExtensions(): Boolean = runCatching {
    assets.openFd("offline/vosk-model-small-cn-0.22.zip").use { it.length > 0 }
}.getOrDefault(false)
