plugins { id("com.android.library") }

android {
    namespace = "com.limelight"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = "29.0.14033849"
    defaultConfig {
        minSdk = 28
        buildConfigField("boolean", "ROOT_BUILD", "false")
        buildConfigField("String", "APPLICATION_ID", "\"dev.remotedock.usb\"")
        resValue("string", "app_label", "RemoteDock")
        resValue("string", "app_label_root", "RemoteDock")
        externalNativeBuild { ndkBuild { arguments += "PRODUCT_FLAVOR=nonRoot" } }
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { buildConfig = true; resValues = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    externalNativeBuild { ndkBuild { path = file("src/main/jni/Android.mk") } }
}

dependencies {
    implementation(project(":input"))
    implementation("org.bouncycastle:bcprov-jdk18on:1.85.2")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.85")
    implementation("org.jcodec:jcodec:0.2.5")
    implementation("com.squareup.okhttp3:okhttp:5.5.0")
    implementation("org.jmdns:jmdns:3.6.3")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}
