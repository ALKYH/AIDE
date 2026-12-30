plugins {
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.20"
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
        commonMain.get().kotlin.srcDir(rootProject.file("engine-core/src/commonMain/kotlin"))
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
            api("org.jetbrains.compose.foundation:foundation:1.12.0")
            implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.4")
            implementation("top.yukonga.miuix.kmp:miuix-preference:0.9.4")
        }
        iosMain.dependencies {
            implementation("com.squareup.okio:okio:3.15.0")
            implementation("io.ktor:ktor-client-darwin:3.5.4")
        }
        if (providers.gradleProperty("bridgeTest").isPresent) {
            iosTest.get().kotlin.srcDir("src/bridgeTest/kotlin")
        }
        commonTest.get().kotlin.srcDir(rootProject.file("engine-core/src/commonTest/kotlin"))
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
