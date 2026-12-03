// Leitura e escrita de trilhas (FIT, GPX, TCX, Strava) e contas da telemetria.
plugins {
    id("org.jetbrains.kotlin.jvm") // sem versão: vem do mesmo plugin Kotlin do Android (build raiz)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    implementation(libs.garmin.fit)
    compileOnly(libs.json) // no Android o org.json vem do sistema; no PC entra como implementation
    testImplementation(libs.json)
    testImplementation(libs.junit)
}
