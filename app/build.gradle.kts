import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

// JDK 21 от Adoptium: в нём есть jpackage (в JBR из Android Studio его нет).
val javaVersion = 21

kotlin {
    jvmToolchain(javaVersion)
}

val packagingJavaHome: String by lazy {
    javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(javaVersion))
        vendor.set(JvmVendorSpec.ADOPTIUM)
    }.get().metadata.installationPath.asFile.absolutePath
}

// Версия: каждый новый пакет — +1 к третьему числу (и в packaging/msix-identity.json).
val appVersion = "1.0.1"

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.json)
    // TarsosDSP 2.4 — тот же jar, что в Android-версии; микрофон через пакет be.tarsos.dsp.io.jvm.
    implementation(files("libs/TarsosDSP-2.4.jar"))

    testImplementation(libs.junit)
}

/** BuildInfo.kt — версия приложения для экрана настроек. */
abstract class GenerateBuildInfo : DefaultTask() {
    @get:Input
    abstract val versionName: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val dir = outputDir.get().asFile.resolve("com/mytoptuner/tunerpro")
        dir.mkdirs()
        dir.resolve("BuildInfo.kt").writeText(
            "package com.mytoptuner.tunerpro\n\nobject BuildInfo {\n    const val VERSION = \"${versionName.get()}\"\n}\n",
            Charsets.UTF_8,
        )
    }
}

val generateBuildInfo = tasks.register<GenerateBuildInfo>("generateBuildInfo") {
    versionName.set(appVersion)
    outputDir.set(layout.buildDirectory.dir("generated/buildinfo"))
}

kotlin.sourceSets.named("main") { kotlin.srcDir(generateBuildInfo) }

compose.desktop {
    application {
        mainClass = "com.mytoptuner.tunerpro.MainKt"
        javaHome = packagingJavaHome

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            // Без пробелов: иначе служба подписи Store падает с 0x800700C1.
            packageName = "TunerPro"
            packageVersion = appVersion
            // Только латиница — ограничение кодовой страницы MSI.
            description = "Tuner Pro - chromatic tuner for guitar and bass with metronome"
            vendor = "Bohdan Bobok"

            // java.desktop — микрофон и звук (javax.sound); jdk.crypto.ec — https для «Наших приложений».
            modules(
                "java.desktop",
                "java.logging",
                "java.prefs",
                "jdk.crypto.ec",
                "jdk.charsets",
                "jdk.unsupported"
            )

            windows {
                packageVersion = appVersion
                menuGroup = "Tuner Pro: Guitar Tuner"
                perUserInstall = true
                shortcut = true
                dirChooser = true
                upgradeUuid = "3f6a9c2e-71b4-4d0a-8e5f-2c9b1d7a4e63"
                iconFile.set(project.file("icon.ico"))
            }
        }
    }
}

/**
 * Обновляет стартовый список для экрана «Наши приложения».
 *
 * Готовое приложение ходит в Microsoft Store само — раз в сутки, при открытии
 * экрана (см. MoreApps.kt). Эта задача делает тот же запрос на этапе сборки и
 * кладёт ответ вместе с иконками в src/main/resources/more_apps/, чтобы экран
 * работал сразу после установки, до первого выхода в сеть.
 *
 * Запускается вручную перед сборкой пакета для Store: `gradlew :app:refreshMoreApps`.
 */
tasks.register("refreshMoreApps") {
    group = "build"
    description = "Обновляет список приложений для экрана «Наши приложения»"

    val outputDir = project.file("src/main/resources/more_apps")
    val publisher = "Bohdan Bobok"
    // Это приложение в Store — в списке его не показываем. Пусто, пока имя
    // не зарезервировано в Partner Center (то же значение, что в MoreApps.kt).
    val ownProductId = "9P2VZSF4KLL5"

    doLast {
        // Без браузерного User-Agent витрина отвечает 403.
        val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

        fun openConnection(url: String): HttpURLConnection =
            (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
            }

        fun httpGetText(url: String): String? = runCatching {
            openConnection(url).inputStream.bufferedReader().use { it.readText() }
        }.onFailure { println("refreshMoreApps: $url — $it") }.getOrNull()

        fun httpGetBytes(url: String): ByteArray? = runCatching {
            openConnection(url).inputStream.use { it.readBytes() }
        }.getOrNull()

        val endpoint = "https://apps.microsoft.com/api/Products/SearchByPublisherName" +
            "?publisherName=" + URLEncoder.encode(publisher, StandardCharsets.UTF_8) +
            "&gl=US&hl=en-US"

        val body = httpGetText(endpoint)
        if (body == null) {
            println("refreshMoreApps: магазин не ответил (нет сети?) — оставляем прежний список")
            return@doLast
        }

        @Suppress("UNCHECKED_CAST")
        val products = runCatching {
            val parsed = groovy.json.JsonSlurper().parseText(body) as Map<String, Any?>
            parsed["productsList"] as? List<Map<String, Any?>> ?: emptyList()
        }.getOrDefault(emptyList())

        if (products.isEmpty()) {
            println("refreshMoreApps: магазин вернул пустой список — оставляем прежний")
            return@doLast
        }

        outputDir.mkdirs()
        val entries = mutableListOf<String>()
        for (product in products) {
            val productId = (product["productId"] as? String).orEmpty().trim()
            val title = (product["title"] as? String).orEmpty().trim()
            if (productId.isEmpty() || title.isEmpty()) continue
            if (ownProductId.isNotEmpty() && productId.equals(ownProductId, ignoreCase = true)) continue
            // Витрина ищет по имени издателя, поэтому в выдачу попадают и чужие.
            val owner = (product["publisherName"] as? String).orEmpty().trim()
            if (!owner.equals(publisher, ignoreCase = true)) continue

            val key = productId.lowercase()
            val iconUrl = (product["iconUrl"] as? String).orEmpty().trim()
            if (iconUrl.isNotEmpty()) {
                httpGetBytes(iconUrl)?.let { bytes -> File(outputDir, "$key.png").writeBytes(bytes) }
            }
            entries += listOf(key, title.replace('|', '/'), iconUrl, productId.uppercase(), "")
                .joinToString("|")
            println("refreshMoreApps: $productId — $title")
        }

        if (entries.isEmpty()) {
            println("refreshMoreApps: других приложений у «$publisher» нет — оставляем прежний список")
            return@doLast
        }

        val keep = entries.map { it.substringBefore('|') + ".png" }.toSet() + "apps.txt"
        outputDir.listFiles()?.forEach { if (it.name !in keep) it.delete() }

        File(outputDir, "apps.txt").writeText(
            "# Приложения издателя в Microsoft Store: ключ|название|иконка|ProductId|подпись.\n" +
                "# Файл пишет задача refreshMoreApps; приложение само обновляет список раз в сутки.\n\n" +
                entries.joinToString("\n", postfix = "\n"),
            Charsets.UTF_8
        )
        println("refreshMoreApps: записано приложений — ${entries.size}")
    }
}

/**
 * Пакет MSIX для Microsoft Store (packaging/make-msix.ps1).
 *
 *   gradlew :app:packageMsix                  — пакет для загрузки в Store
 *   gradlew :app:packageMsix -PmsixSelfSign   — с тестовой подписью, для проверки
 *   gradlew :app:packageMsix -PmsixDev        — проверочный, без подписи и без данных Partner Center
 */
tasks.register<Exec>("packageMsix") {
    group = "distribution"
    description = "Собирает пакет MSIX для Microsoft Store"
    dependsOn("createDistributable")

    val script = rootProject.file("packaging/make-msix.ps1")
    val cmd = mutableListOf(
        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath
    )
    if (project.hasProperty("msixSelfSign")) cmd += "-SelfSign"
    if (project.hasProperty("msixDev")) cmd += "-Dev"
    commandLine(cmd)
    // Запуск из PowerShell 7 передаёт свой PSModulePath в Windows PowerShell 5.1 — модули не грузятся.
    environment.remove("PSModulePath")
}

listOf("packageMsi", "packageExe").forEach { name ->
    val kind = name.removePrefix("package").lowercase()
    val outputDir = project.file("build/compose/binaries/main/$kind")
    tasks.matching { it.name == name }.configureEach {
        doFirst {
            outputDir.listFiles()
                ?.filter { it.extension.equals(kind, ignoreCase = true) }
                ?.forEach { old ->
                    old.delete()
                    println("Удалена прошлая сборка: ${old.name}")
                }
        }
    }
}

/**
 * Снимки экранов для карточки в Store: `gradlew :app:storeScreens`.
 * Рисуются вне экрана (StoreScreens.kt) в packaging/store-listing/screens/<язык>/.
 */
tasks.register<Test>("storeScreens") {
    group = "distribution"
    description = "Снимает экраны приложения для карточки в Microsoft Store"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { includeTestsMatching("*StoreScreens*") }
    systemProperty("storeScreens.out", rootProject.file("packaging/store-listing/screens").absolutePath)
    systemProperty("storeScreens.icon", rootProject.file("packaging/icon-source.png").absolutePath)
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}

tasks.named<Test>("test") {
    filter { excludeTestsMatching("*StoreScreens*") }
}
