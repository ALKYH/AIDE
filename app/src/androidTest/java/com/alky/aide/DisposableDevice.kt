package com.alky.aide

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** These probes write test settings. MuMu masks HARDWARE with the simulated phone brand.
 * Require both emulator-specific system files and explicit disposable-instance opt-in. */
internal fun disposableAgentDevice():Boolean = Build.HARDWARE=="ranchu" ||
    (InstrumentationRegistry.getArguments().getString("disposableMuMu")=="yes" &&
        Build.SUPPORTED_ABIS.firstOrNull()=="x86_64" &&
        File("/system/etc/mumu-configs").isDirectory && File("/system/priv-app/com.mumu.shared.sdk").isDirectory)
