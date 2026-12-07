// Layout, mostradores, temas e modelos do HUD (o desenho entra na Fase 2).
plugins {
    id("org.jetbrains.kotlin.jvm") // sem versão: o plugin Kotlin já está na build raiz
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
}
