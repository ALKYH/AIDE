plugins { id("com.android.application") version "9.5.3" }

val abi = providers.gradleProperty("pythonAbi").orElse("arm64-v8a").get()
require(abi in setOf("arm64-v8a", "x86_64"))
val runtime = layout.buildDirectory.dir("generated/$abi")
android {
    namespace = "com.alky.aide.python"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.alky.aide.python"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "3.13.16-1"
    }
    androidResources.ignoreAssetsPattern = "!.git:!.svn:.*:!CVS:!thumbs.db:!*~"
    packaging.jniLibs.useLegacyPackaging = true
    sourceSets["main"].apply {
        jniLibs.srcDir(runtime.get().dir("jni"))
        assets.srcDir(runtime.get().dir("assets"))
    }
}
androidComponents.onVariants { variant ->
    variant.outputs.forEach { it.outputFileName.set("AIDE-Python-$abi-" + variant.name + ".apk") }
}
val preparePython = tasks.register<Exec>("preparePython") {
    inputs.files("prepare.py", "bridge.c")
    inputs.property("abi", abi)
    outputs.dir(runtime)
    commandLine("python", "prepare.py", androidComponents.sdkComponents.sdkDirectory.get().asFile, abi)
}
tasks.named("preBuild").configure { dependsOn(preparePython) }
