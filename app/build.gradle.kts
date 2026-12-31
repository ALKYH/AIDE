plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21"
}
android.sourceSets["main"].kotlin.directories.add(rootProject.file("engine-core/src/commonMain/kotlin").path)
android {
    namespace = "com.alky.aide"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.alky.aide"
        minSdk = 29
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 27
        versionName = "3.7.0"
    }
    buildTypes.named("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    packaging.dex.useLegacyPackaging = true
    // JNA ships pre-Android-10 targets too. Keep the universal APK on the same four ABIs.
    packaging.jniLibs.excludes += setOf("**/libvosk.so", "lib/armeabi/libjnidispatch.so", "lib/mips/libjnidispatch.so", "lib/mips64/libjnidispatch.so")
    if (providers.gradleProperty("aideAbis").orNull == "true") {
        splits.abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64", "armeabi-v7a", "x86")
            isUniversalApk = true
        }
    }
    packaging.jniLibs.keepDebugSymbols += "**/libaidebash.so"
    packaging.jniLibs.useLegacyPackaging = true
    // Share the socket protocol, isolation watchdog and JNI boundary with the component.
    sourceSets["main"].java.srcDir(rootProject.file("python-runtime/src/main/java"))
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/termux-jni").get().asFile)
    buildFeatures { compose = true; aidl = true }
    if (providers.gradleProperty("withCodex").orNull == "true") {
        sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/codex-jni").get().asFile)
    }
    packaging.resources.excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
}
val prepareTermuxShell = tasks.register<Exec>("prepareTermuxShell") {
    val script = rootProject.file("native/termux_runtime.py")
    val destination = layout.buildDirectory.dir("generated/termux-jni")
    inputs.file(script)
    inputs.file(rootProject.file("app/src/main/assets/termux-bash.json"))
    outputs.dir(destination)
    commandLine("python", script.absolutePath, destination.get().asFile.absolutePath)
}
tasks.named("preBuild").configure { dependsOn(prepareTermuxShell) }

androidComponents.onVariants { variant ->
    if (variant.outputs.size == 1) {
        variant.outputs.single().outputFileName.set("AIDE-${variant.name}.apk")
    }
}

// Explicit opt-in for an offline APK with the Rust backend bundled.
if (providers.gradleProperty("withCodex").orNull == "true") {
    val nativeRoot = rootProject.file("native")
    val sdkDirectory = androidComponents.sdkComponents.sdkDirectory
    val selectedAbis = providers.gradleProperty("codexAbis").orElse("arm64-v8a,x86_64").get().split(",")
    val source = providers.gradleProperty("codexSource").orNull
    val embeddedCodex = tasks.register<Exec>("buildEmbeddedCodex") {
        inputs.file(nativeRoot.resolve("build_codex.py"))
        inputs.file(nativeRoot.resolve("build_openssl.sh"))
        inputs.file(nativeRoot.resolve("android_env.c"))
        inputs.dir(nativeRoot.resolve("codex"))
        inputs.dir(nativeRoot.resolve("patches"))
        inputs.property("abis", selectedAbis)
        selectedAbis.forEach { abi ->
            listOf("libaide_codex.so", "libaide_codex_android.so").forEach {
                outputs.file(layout.buildDirectory.file("generated/codex-jni/$abi/$it"))
            }
        }
        commandLine(listOf("python", nativeRoot.resolve("build_codex.py").absolutePath, "--ndk",
            sdkDirectory.get().dir("ndk/28.2.13676358").asFile.absolutePath, "--abi") +
            selectedAbis + (source?.let { listOf("--source", it) } ?: emptyList()))
    }
    tasks.named("preBuild") { dependsOn(embeddedCodex) }
}

dependencies {
    implementation("org.jsoup:jsoup:1.21.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Android 17 removed the hidden InputManager.getInstance used by older Espresso.
    androidTestImplementation("androidx.test:runner:1.8.0-alpha04")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.8.0-alpha04")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    // Android 10–12 lack InputStream.readNBytes(int), used by the Java 11 JGit line.
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.5.202508271544-r")
    implementation("org.codehaus.janino:janino:3.1.12")
    implementation("com.jakewharton.android.repackaged:dalvik-dx:16.0.1")

    implementation("androidx.javascriptengine:javascriptengine:1.1.1")

    val markwonVersion = "4.6.2"
    listOf("core", "ext-tables", "ext-tasklist", "ext-strikethrough", "linkify", "html", "image").forEach {
        implementation("io.noties.markwon:$it:$markwonVersion")
    }

    val miuixVersion = "0.9.4"
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:$miuixVersion")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("com.materialkolor:material-kolor:3.0.1")
    implementation("com.android.tools.build:apksig:9.5.3")
}



// Package the exact wrapper and launcher sources used by this checkout for project export.
val projectKit by tasks.registering(Sync::class) {
    from(rootProject.projectDir) { include("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar") }
    from(rootProject.file("preview/src/main")) {
        include("AndroidManifest.xml", "java/dev/local/preview/Preview.kt")
        into("app/src/main")
    }
    into(layout.buildDirectory.dir("generated/project-kit/project-kit"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/project-kit").get().asFile)
tasks.named("preBuild") { dependsOn(projectKit) }

val previewRuntime = configurations.create("previewRuntime") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    add(previewRuntime.name, project(path = ":preview", configuration = "previewRuntimeElements"))
}

val runtimeAssetsDirectory = layout.buildDirectory.dir("generated/preview-runtime")
val packagePreviewRuntime by tasks.registering(Sync::class) {
    from(previewRuntime)
    include("*.apk")
    rename { "runtime.bin" }
    duplicatesStrategy = DuplicatesStrategy.FAIL
    into(runtimeAssetsDirectory)
}
android.sourceSets["main"].assets.srcDir(runtimeAssetsDirectory.get().asFile)
tasks.named("preBuild") { dependsOn(packagePreviewRuntime) }
