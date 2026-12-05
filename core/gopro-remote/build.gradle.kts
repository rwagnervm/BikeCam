// Controle remoto da GoPro (BikeGoPro no celular e no relógio): conexão mantida por um serviço em
// primeiro plano, câmera salva, comandos com vibração e notificação.
plugins {
    id("com.android.library") // sem versão: o plugin do Android já está na build raiz
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bikecam.gopro.remote"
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
    api(project(":core:gopro-android"))
    implementation(libs.androidx.core.ktx)
}
