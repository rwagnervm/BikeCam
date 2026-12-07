import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import dev.detekt.gradle.report.ReportMergeTask

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover)
    alias(libs.plugins.sonarqube)
}

// Qualidade de código:
//   ./gradlew detekt                 análise estática (regras em config/detekt/detekt.yml)
//   ./gradlew detektBaselineAll      aceita os problemas atuais (só os novos passam a falhar)
//   ./gradlew koverXmlReport         cobertura dos testes JVM (build/reports/kover/report.xml)
//   ./gradlew sonar                  envia tudo ao SonarCloud (precisa de SONAR_TOKEN)

// Módulos JVM puros (têm testes): entram na cobertura agregada.
val jvmModules = listOf(
    ":core:model", ":core:hud", ":core:track", ":core:gopro", ":core:video", ":pc:overlay-pc",
)

// Junta os SARIF de todos os módulos num só, enviado ao GitHub pelo CI.
val detektSarifMerge = tasks.register<ReportMergeTask>("detektSarifMerge") {
    output.set(layout.buildDirectory.file("reports/detekt/merge.sarif"))
}

subprojects {
    apply(plugin = "dev.detekt")

    detekt {
        buildUponDefaultConfig = true
        config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        // Um arquivo por módulo; cada tarefa (main, test, debug…) grava o seu com sufixo.
        baseline = rootProject.file("config/detekt/baseline/${path.removePrefix(":").replace(':', '-')}.xml")
        parallel = true
    }

    dependencies {
        add("detektPlugins", rootProject.libs.detekt.ktlint)
    }

    tasks.withType<Detekt>().configureEach {
        reports {
            html.required.set(true)
            checkstyle.required.set(true) // lido pelo Sonar
            sarif.required.set(true) // lido pelo GitHub (aba Security)
            markdown.required.set(false)
        }
        finalizedBy(detektSarifMerge)
    }
    // O detekt 2 analisa cada source set com e sem resolução de tipos, e cada um tem o seu baseline.
    tasks.register("detektBaselineAll") {
        group = "verification"
        description = "Gera todos os baselines do detekt deste módulo."
        dependsOn(tasks.withType<DetektCreateBaselineTask>())
    }
    detektSarifMerge.configure { input.from(tasks.withType<Detekt>().map { it.reports.sarif.outputLocation }) }

    // O detekt traz o próprio compilador Kotlin (2.4); sem isto o plugin do Kotlin do projeto força a
    // versão dele na configuração do detekt e a análise quebra.
    configurations.matching { it.name.startsWith("detekt") }.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.kotlin") useVersion("2.4.10")
        }
    }

    if (path in jvmModules) apply(plugin = "org.jetbrains.kotlinx.kover")
}

dependencies {
    jvmModules.forEach { kover(project(it)) }
}

sonar {
    properties {
        property("sonar.projectKey", "rwagnervm_BikeCam")
        property("sonar.organization", "rwagnervm")
        property("sonar.host.url", "https://sonarcloud.io")
        property(
            "sonar.coverage.jacoco.xmlReportPaths",
            rootProject.layout.buildDirectory.file("reports/kover/report.xml").get().asFile.path,
        )
    }
}

subprojects {
    sonar {
        properties {
            property(
                "sonar.kotlin.detekt.reportPaths",
                layout.buildDirectory.file("reports/detekt/detekt.xml").get().asFile.path,
            )
        }
    }
}
