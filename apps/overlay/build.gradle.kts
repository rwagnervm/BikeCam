import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Chaves de quem compila (opcionais), em local.properties, que fica fora do git: app de API do Strava
// e chave do MapTiler (mapa de satélite).
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun localString(key: String) = "\"${localProps.getProperty(key, "").trim()}\""

android {
    namespace = "com.bikecam.overlay"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.bikecam.overlay"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.3.0"
    }

    buildTypes {
        // Só o APK de debug, de uso pessoal, leva as credenciais: dá para extraí-las de qualquer APK.
        debug {
            buildConfigField("String", "STRAVA_CLIENT_ID", localString("strava.clientId"))
            buildConfigField("String", "STRAVA_CLIENT_SECRET", localString("strava.clientSecret"))
            buildConfigField("String", "MAPTILER_KEY", localString("maptiler.key"))
        }
        release {
            buildConfigField("String", "STRAVA_CLIENT_ID", "\"\"")
            buildConfigField("String", "STRAVA_CLIENT_SECRET", "\"\"")
            buildConfigField("String", "MAPTILER_KEY", "\"\"")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.transformer) // vídeo com HUD a partir de uma trilha
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(project(":core:ui-android"))
    implementation(project(":core:gopro-android"))
    implementation(project(":core:track"))
    implementation(project(":core:gopro"))
    implementation(project(":core:video"))
}
