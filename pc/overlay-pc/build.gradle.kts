// BikeCam Overlay no computador: o HUD desenhado pelo Skia (Skiko) e o vídeo pelo FFmpeg, com a GPU
// quando houver. Reaproveita os módulos JVM de core/ (trilha, sincronia, desenho do HUD).
plugins {
    id("org.jetbrains.kotlin.jvm") // sem versão: vem do mesmo plugin Kotlin do Android (build raiz)
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("com.bikecam.pc.MainKt")
    applicationName = "overlay-pc"
    // O Skiko carrega a biblioteca nativa do Skia; sem isto o Java 21+ avisa a cada execução.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-Xmx2g")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:hud"))
    implementation(project(":core:track"))
    implementation(project(":core:video"))
    implementation(project(":core:gopro")) // capítulos da GoPro (GX01…, GX02…)
    implementation(libs.json) // no Android vem do sistema
    implementation(libs.skiko.awt)
    // Biblioteca nativa do Skia: Linux (Docker) e Windows (fora do Docker).
    runtimeOnly(libs.skiko.runtime.linux.x64)
    runtimeOnly(libs.skiko.runtime.windows.x64)
    testImplementation(libs.junit)
}

// Os testes não podem deixar cache nem tokens na pasta do projeto.
tasks.test {
    environment("OVERLAY_DATA", layout.buildDirectory.dir("test-dados").get().asFile.path)
}
