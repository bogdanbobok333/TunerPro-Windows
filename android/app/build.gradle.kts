import java.io.File
import java.net.HttpURLConnection
import java.net.URL

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.mytoptuner.tunerpro"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mytoptuner.tunerpro"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.4"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

kotlin {
    jvmToolchain(11)
}

dependencies {
    // TarsosDSP — локальный JAR (положи файл в app/libs/)
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// ──────────────────────────────────────────────────────────────────────────────
//  Экран «Наши приложения».
//  Задача разворачивает assets/more_apps.txt в список пакетов (страница
//  разработчика превращается в перечень его приложений), скачивает название и
//  логотип каждого и кладёт их в assets/more_apps. Благодаря этому список виден
//  сразу после установки и без интернета.
//      gradlew prefetchPlayApps --rerun-tasks
//  Если сети нет, сборка всё равно проходит: используется то, что запечено в
//  прошлый раз, а недостающее приложение догрузит само при показе экрана.
// ──────────────────────────────────────────────────────────────────────────────
val playLinksFile = file("src/main/assets/more_apps.txt")
val playAssetsDir = file("src/main/assets/more_apps")

// Своё приложение в списке своих же приложений показывать незачем.
val playSelfPackage = android.namespace

val prefetchPlayApps = tasks.register("prefetchPlayApps") {
    description = "Разворачивает more_apps.txt в названия и логотипы приложений из Google Play"
    inputs.file(playLinksFile)
    outputs.dir(playAssetsDir)
    doLast {
        val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"

        fun httpGet(url: String): ByteArray? {
            var connection: HttpURLConnection? = null
            return try {
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 15000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                }
                if (connection.responseCode == 200) connection.inputStream.readBytes() else null
            } catch (e: Exception) {
                null
            } finally {
                connection?.disconnect()
            }
        }

        fun meta(html: String, property: String): String? =
            Regex("""<meta\s+property="$property"\s+content="([^"]*)"""").find(html)?.groupValues?.get(1)
                ?: Regex("""<meta\s+content="([^"]*)"\s+property="$property"""").find(html)?.groupValues?.get(1)

        if (!playLinksFile.exists()) return@doLast
        playAssetsDir.mkdirs()

        // 1) Ссылки превращаются в имена пакетов; страница разработчика разворачивается.
        val packageIds = LinkedHashSet<String>()
        playLinksFile.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { link ->
                val isDeveloperPage = link.contains("/developer?") || link.contains("/dev?")
                if (isDeveloperPage) {
                    val html = httpGet(link)?.toString(Charsets.UTF_8)
                    if (html == null) {
                        logger.warn("prefetchPlayApps: не удалось открыть страницу разработчика $link")
                        return@forEach
                    }
                    val found = Regex("""/store/apps/details\?id=([A-Za-z0-9_.]+)""")
                        .findAll(html).map { it.groupValues[1] }.toSet()
                    logger.lifecycle("prefetchPlayApps: на странице разработчика найдено ${found.size} приложений")
                    packageIds.addAll(found.sorted())
                } else {
                    val id = Regex("[?&]id=([A-Za-z0-9_.]+)").find(link)?.groupValues?.get(1)
                    if (id == null) {
                        logger.warn("prefetchPlayApps: в ссылке нет имени пакета — $link")
                    } else {
                        packageIds.add(id)
                    }
                }
            }

        // Себя в списке своих же приложений показывать незачем.
        packageIds.remove(playSelfPackage)

        // 2) Скачиваем то, чего ещё нет в сборке.
        val resolved = mutableListOf<String>()
        packageIds.forEach { packageId ->
            val titleFile = File(playAssetsDir, "$packageId.txt")
            val iconFile = File(playAssetsDir, "$packageId.img")
            if (titleFile.exists() && iconFile.exists()) {
                resolved.add(packageId)
                return@forEach
            }
            val url = "https://play.google.com/store/apps/details?id=$packageId"
            val html = httpGet(url)?.toString(Charsets.UTF_8)
            if (html == null) {
                logger.warn("prefetchPlayApps: не удалось загрузить $url (приложение догрузит само)")
                resolved.add(packageId)
                return@forEach
            }
            val rawTitle = meta(html, "og:title").orEmpty()
                .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
                .trim()
            val title = if (rawTitle.contains("Google Play")) {
                val cut = rawTitle.lastIndexOfAny(listOf(" - ", " – ", " — "))
                if (cut > 0) rawTitle.substring(0, cut).trim() else rawTitle
            } else {
                rawTitle
            }
            val icon = meta(html, "og:image")?.let { httpGet(it) }
            titleFile.writeText(title.ifEmpty { packageId })
            if (icon != null) iconFile.writeBytes(icon)
            resolved.add(packageId)
            logger.lifecycle("prefetchPlayApps: $packageId -> ${title.ifEmpty { packageId }}")
        }

        // 3) Отметка времени: по ней приложение понимает, насколько запечённые
        //    данные свежие, и раз в сутки обновляет список прямо из Google Play.
        File(playAssetsDir, "stamp.txt").writeText(System.currentTimeMillis().toString())

        // 4) Приложение читает этот перечень вместо разбора файла ссылок.
        File(playAssetsDir, "index.txt").writeText(resolved.joinToString("\n"))

        // Данные приложений, которых больше нет в списке, удаляем.
        playAssetsDir.listFiles()?.forEach { file ->
            val id = file.name.substringBeforeLast('.')
            if (file.name !in setOf("index.txt", "stamp.txt") && id !in packageIds) file.delete()
        }
    }
}
tasks.named("preBuild") { dependsOn(prefetchPlayApps) }
