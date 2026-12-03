// Tipos compartilhados: telemetria, pontos da trilha, traçado e perfil de elevação.
plugins {
    id("org.jetbrains.kotlin.jvm") // sem versão: vem do mesmo plugin Kotlin do Android (build raiz)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(libs.junit)
}
