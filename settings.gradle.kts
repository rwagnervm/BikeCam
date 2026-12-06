pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
// Versões mínimas de dependências transitivas com vulnerabilidades conhecidas (alertas do Dependabot).
// Quase todas vêm dos plugins (Android, Kover, Sonar) e não vão para os apps; a Guava vai.
// A regra só sobe a versão, nunca rebaixa. Quando os plugins trouxerem versões corrigidas, a linha
// correspondente deixa de ter efeito e pode sair.
val versoesMinimas: List<Pair<Regex, String>> = listOf(
    Regex("""io\.netty:netty-.*""") to "4.1.141.Final",
    Regex("""org\.bouncycastle:bc.*-jdk18on""") to "1.87",
    Regex("""com\.google\.protobuf:protobuf-(java|java-util|kotlin)""") to "3.25.9",
    Regex("""io\.opentelemetry:opentelemetry-.*""") to "1.68.0",
    Regex("""org\.freemarker:freemarker""") to "2.3.35",
    Regex("""org\.bitbucket\.b_c:jose4j""") to "0.9.7",
    Regex("""org\.jdom:jdom2""") to "2.0.6.1",
    Regex("""com\.google\.guava:guava""") to "33.8.0", // sufixo -jre/-android mantido
)

/** Compara versões pelos números (4.1.93.Final < 4.1.141.Final); o resto do texto é ignorado. */
fun versaoMenor(a: String, b: String): Boolean {
    val na = Regex("""\d+""").findAll(a).map { it.value.toLong() }.toList()
    val nb = Regex("""\d+""").findAll(b).map { it.value.toLong() }.toList()
    for (i in 0 until maxOf(na.size, nb.size)) {
        val x = na.getOrElse(i) { 0 }
        val y = nb.getOrElse(i) { 0 }
        if (x != y) return x < y
    }
    return false
}

fun Configuration.versoesSeguras() = resolutionStrategy.eachDependency {
    val pedida = requested.version ?: return@eachDependency
    // Só versões estáveis da mesma linha (ex.: não mexe em 1.41.0-alpha do OpenTelemetry).
    if (!Regex("""\d+(\.\d+)*(\.Final|-jre|-android)?""").matches(pedida)) return@eachDependency
    val minima = versoesMinimas.firstOrNull { it.first.matches("${requested.group}:${requested.name}") }
        ?.second ?: return@eachDependency
    if (!versaoMenor(pedida, minima)) return@eachDependency
    val sufixo = if (requested.name == "guava") (if (pedida.endsWith("-android")) "-android" else "-jre") else ""
    useVersion(minima + sufixo)
    because("versão com vulnerabilidade conhecida")
}

gradle.beforeProject {
    buildscript.configurations.configureEach { versoesSeguras() }
    configurations.configureEach { versoesSeguras() }
}

rootProject.name = "BikeCam"
include(":apps:bikecam", ":apps:overlay")
include(":apps:bikegopro", ":apps:bikegopro-wear")
include(":pc:overlay-pc")
include(":core:model", ":core:hud", ":core:hud-android", ":core:ui-android", ":core:track", ":core:gopro", ":core:gopro-android", ":core:gopro-remote", ":core:video")
