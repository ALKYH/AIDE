plugins { id("com.android.application") version "9.5.3" }
android {
    namespace = "dev.aide.skytest"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { applicationId = "dev.aide.skytest"; minSdk = 29; targetSdk = 35 }
}
