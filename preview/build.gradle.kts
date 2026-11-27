plugins { id("com.android.application") version "9.5.3" }
android {
    namespace = "dev.local.preview"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { applicationId = "dev.local.preview"; minSdk = 29; targetSdk = 37 }
}

val previewRuntimeElements = configurations.consumable("previewRuntimeElements")
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    artifacts.add(previewRuntimeElements.name, variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))
}
