plugins {
    id("org.jetbrains.kotlin.multiplatform") version "2.4.20"
    id("com.android.kotlin.multiplatform.library") version "9.5.3"
    id("org.jetbrains.compose") version "1.12.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

kotlin {
    android {
        namespace = "com.alky.aide.shared"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 29
        withHostTestBuilder {}
    }

    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "AideShared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.compose.foundation:foundation:1.12.0")
            implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.4")
        }
        iosMain.dependencies { implementation("com.squareup.okio:okio:3.15.0") }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
