// Desenho do HUD no Android: HudCanvas sobre android.graphics, fonte e tiles do mapa.
plugins {
    id("com.android.library") // sem versão: o plugin do Android já está na build raiz
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bikecam.hud.android"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:hud"))
}
