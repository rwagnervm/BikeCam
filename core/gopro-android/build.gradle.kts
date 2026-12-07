// GoPro no Android: Bluetooth (comandos, hora, status), Wi-Fi da câmera e liveview.
plugins {
    id("com.android.library") // sem versão: o plugin do Android já está na build raiz
}

android {
    namespace = "com.bikecam.gopro.android"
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
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:gopro"))
    api(project(":core:model"))
    api(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx) // alinha as anotações do AndroidX com as do app
    implementation(libs.nordic.ble)
    implementation(libs.media3.exoplayer) // liveview (MPEG-TS por UDP)
    implementation(libs.media3.common)
}
