// Metadados MP4/GPMF, sincronia vídeo × trilha e linha do tempo da renderização.
plugins {
    id("org.jetbrains.kotlin.jvm") // sem versão: vem do mesmo plugin Kotlin do Android (build raiz)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    api(project(":core:hud"))
    testImplementation(project(":core:track"))
    testImplementation(project(":core:gopro"))
    testImplementation(libs.json)
    testImplementation(libs.junit)
}
