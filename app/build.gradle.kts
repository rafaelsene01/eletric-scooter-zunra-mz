plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.rafael.moto"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.rafael.moto"
        minSdk = 26
        targetSdk = 36
        versionCode = 44
        versionName = "2.4.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// Copia o APK de debug para apk/Funride-v2-debug.apk (versionado; link no README).
// Roda sozinho depois de cada assembleDebug (Run / Build APK do Android Studio).
val copyDebugApk by tasks.registering(Copy::class) {
    from(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk"))
    into(rootProject.layout.projectDirectory.dir("apk"))
    rename { "Funride-v2-debug.apk" }
}
tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy(copyDebugApk) }

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
}
