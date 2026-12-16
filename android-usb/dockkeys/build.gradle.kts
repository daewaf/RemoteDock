plugins { alias(libs.plugins.android.application) }

android {
    namespace = "dev.remotedock.keys"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "dev.remotedock.keys"
        minSdk = 28
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1-dev"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies { implementation(project(":input")) }
