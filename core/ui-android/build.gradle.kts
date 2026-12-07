// Componentes Compose comuns aos apps: telas de ajustes, editor genérico de layout do HUD, permissões.
plugins {
    id("com.android.library") // sem versão: o plugin do Android já está na build raiz
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.bikecam.ui.common"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:hud-android"))
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.material3)
    implementation(libs.androidx.core.ktx)
}
