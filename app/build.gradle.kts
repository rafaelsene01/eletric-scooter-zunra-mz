import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Dados da SUA moto ficam no local.properties (não vai para o git): quem tiver o token
// consegue comandar a moto. Ver README → "Configurar a sua moto".
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun moto(key: String): String = "\"" + localProps.getProperty(key, "").trim() + "\""

android {
    namespace = "com.rafael.moto"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.rafael.moto"
        minSdk = 26
        targetSdk = 36
        versionCode = 43
        versionName = "2.4"

        buildConfigField("String", "MOTO_ADDRESS", moto("moto.address"))
        buildConfigField("String", "MOTO_TOKEN", moto("moto.token"))
        buildConfigField("String", "MOTO_PAIR_EXTRA", moto("moto.pairExtra"))
    }

    buildFeatures {
        buildConfig = true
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
