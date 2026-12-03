// Layout, mostradores, temas e modelos do HUD (o desenho entra na Fase 2).
plugins {
    id("org.jetbrains.kotlin.jvm") // sem versão: vem do mesmo plugin Kotlin do Android (build raiz)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
}
