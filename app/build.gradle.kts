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

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
}
