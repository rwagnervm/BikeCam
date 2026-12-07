// Tipos compartilhados: telemetria, pontos da trilha, traçado e perfil de elevação.
plugins {
    id("org.jetbrains.kotlin.jvm") // sem versão: o plugin Kotlin já está na build raiz
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(libs.junit)
}
