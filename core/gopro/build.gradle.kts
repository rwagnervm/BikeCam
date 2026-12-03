// Protocolo Open GoPro (BLE e HTTP) e nomes dos arquivos da câmera, sem Android.
plugins {
    id("org.jetbrains.kotlin.jvm") // sem versão: vem do mesmo plugin Kotlin do Android (build raiz)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    compileOnly(libs.json) // no Android o org.json vem do sistema; no PC entra como implementation
    testImplementation(libs.json)
    testImplementation(libs.junit)
}
