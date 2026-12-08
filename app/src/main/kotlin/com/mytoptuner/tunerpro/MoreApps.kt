package com.mytoptuner.tunerpro

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import org.json.JSONObject
import com.mytoptuner.tunerpro.platform.AppPaths
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/** Одно приложение разработчика в списке «Наши приложения». */
data class StoreApp(
    /** Уникальный ключ; по нему же ищется файл иконки «<ключ>.png». */
    val key: String,
    val title: String,
    val iconUrl: String,
    /** ProductId в Microsoft Store; пусто — откроется поиск по названию. */
    val storeProductId: String,
    /** Подпись под названием: цена из магазина («Бесплатно», «0,99 $»). */
    val subtitle: String = "",
)

/**
 * Данные для экрана «Наши приложения».
 *
 * В Android-версии список брался со страницы разработчика в Google Play. Здесь —
 * из Microsoft Store: витрина отдаёт все приложения издателя одним запросом
 * (SearchByPublisherName), тем же, которым пользуется сайт apps.microsoft.com.
 * Поэтому новое опубликованное приложение появится в списке само, без пересборки.
 *
 * Правила — из общей инструкции по публикации (microsoft-store-publishing-guide):
 *  - в сеть ходим только при открытии экрана, не при запуске программы;
 *  - список обновляется раз в сутки, кэш — в %LOCALAPPDATA%;
 *  - без сети показываем прошлый список, а до первого выхода в сеть — вложенный
 *    в приложение при сборке (задача Gradle `refreshMoreApps`);
 *  - пока показывать нечего, кнопки нет вовсе: пустой экран — замечание
 *    при сертификации.
 */
object MoreApps {

    private const val RESOURCE_DIR = "/more_apps"
    private const val RESOURCE_INDEX = "$RESOURCE_DIR/apps.txt"
    private const val CACHE_NAME = "more_apps_store.txt"
    private const val ICON_CACHE_DIR = "more_apps"

    /** Издатель в Microsoft Store — по этому имени витрина отдаёт список. */
    private const val PUBLISHER = "Bohdan Bobok"

    /**
     * Это приложение в Store — его в списке не показываем.
     *
     * Пусто, пока имя не зарезервировано в Partner Center. Вписать Store ID из
     * раздела «Идентификационные данные продукта» (и в refreshMoreApps тоже).
     */
    private const val SELF_PRODUCT_ID = "9P2VZSF4KLL5"

    private const val ENDPOINT = "https://apps.microsoft.com/api/Products/SearchByPublisherName"

    /** Как часто ходим в магазин за списком — раз в сутки. */
    private const val REFRESH_INTERVAL_MS = 24L * 60 * 60 * 1000

    /** Без браузерного User-Agent витрина отвечает 403. */
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    private const val FALLBACK_LOCALE = "en-US"

    /** Уже декодированные иконки — чтобы прокрутка списка не дёргала диск. */
    private val iconMemoryCache = ConcurrentHashMap<String, ImageBitmap>()

    private fun cacheFile(): File = File(AppPaths.configDir, CACHE_NAME)

    /** Разобранный кэш: список, когда он получен и для какого языка. */
    private data class Cached(val apps: List<StoreApp>, val updatedAt: Long, val locale: String)

    /**
     * Есть ли что показывать — только по файлам, без сети. По этому решаем,
     * рисовать ли кнопку в шапке: ждать ответа магазина при запуске нельзя.
     */
    fun hasApps(): Boolean = runCatching {
        (readCache()?.apps?.takeIf { it.isNotEmpty() } ?: bundledApps()).isNotEmpty()
    }.getOrDefault(false)

    /**
     * Список для экрана.
     *
     * Свежий (моложе суток) кэш на текущем языке отдаём сразу; иначе идём
     * в магазин, а при неудаче откатываемся к прошлому списку.
     *
     * @param force принудительно сходить в магазин — кнопка «Обновить» на экране
     */
    suspend fun load(languageCode: String, force: Boolean = false): List<StoreApp> =
        withContext(Dispatchers.IO) {
            val locale = STORE_LOCALES[languageCode] ?: FALLBACK_LOCALE
            val cached = readCache()
            if (!force && cached != null && cached.locale == locale && cached.apps.isNotEmpty()) {
                val age = System.currentTimeMillis() - cached.updatedAt
                // Отрицательный возраст — часы перевели назад; такой кэш считаем устаревшим.
                if (age in 0 until REFRESH_INTERVAL_MS) return@withContext cached.apps
            }

            val fetched = fetchFromStore(locale)
            if (!fetched.isNullOrEmpty()) {
                writeCache(locale, fetched)
                return@withContext fetched
            }

            cached?.apps?.takeIf { it.isNotEmpty() } ?: bundledApps()
        }

    /** Вложенный в приложение список — он же первый до выхода в сеть. */
    private fun bundledApps(): List<StoreApp> = runCatching {
        val text = MoreApps::class.java.getResourceAsStream(RESOURCE_INDEX)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        parseIndex(text)
    }.getOrDefault(emptyList()).filterNot { isSelf(it.storeProductId) }

    private fun parseIndex(text: String): List<StoreApp> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val parts = line.split('|')
                val key = parts.getOrNull(0)?.trim().orEmpty()
                val title = parts.getOrNull(1)?.trim().orEmpty()
                if (key.isEmpty() || title.isEmpty()) return@mapNotNull null
                StoreApp(
                    key = key,
                    title = title,
                    iconUrl = parts.getOrNull(2)?.trim().orEmpty(),
                    storeProductId = parts.getOrNull(3)?.trim().orEmpty(),
                    subtitle = parts.getOrNull(4)?.trim().orEmpty(),
                )
            }
            .toList()

    private fun isSelf(productId: String): Boolean =
        SELF_PRODUCT_ID.isNotEmpty() && productId.equals(SELF_PRODUCT_ID, ignoreCase = true)

    /* ------------------------------------------------ список из Microsoft Store */

    /**
     * Страна для цен. Берём из свойства JVM, а не из Locale.getDefault():
     * тот меняется вместе с языком интерфейса, и страна теряется.
     */
    private fun storeMarket(): String =
        System.getProperty("user.country")?.takeIf { it.length == 2 }?.uppercase() ?: "US"

    private fun fetchFromStore(locale: String): List<StoreApp>? {
        val body = httpGetText(storeUrl(locale))
            ?: if (locale != FALLBACK_LOCALE) httpGetText(storeUrl(FALLBACK_LOCALE)) else null
        return body?.let { runCatching { parseStoreResponse(it) }.getOrNull() }
    }

    private fun storeUrl(locale: String): String {
        val publisher = URLEncoder.encode(PUBLISHER, StandardCharsets.UTF_8)
        return "$ENDPOINT?publisherName=$publisher&gl=${storeMarket()}&hl=$locale"
    }

    /** Разбор ответа витрины; вынесен отдельно, чтобы его проверял тест. */
    internal fun parseStoreResponse(body: String): List<StoreApp> {
        val products = JSONObject(body).optJSONArray("productsList") ?: return emptyList()
        val apps = mutableListOf<StoreApp>()
        for (i in 0 until products.length()) {
            val product = products.optJSONObject(i) ?: continue
            val id = product.optString("productId").trim()
            val title = product.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            if (isSelf(id)) continue
            // Витрина ищет по имени издателя, а не по номеру — чужих отсеиваем.
            if (!product.optString("publisherName").trim().equals(PUBLISHER, ignoreCase = true)) continue
            apps += StoreApp(
                key = id.lowercase(),
                title = title,
                iconUrl = product.optString("iconUrl").trim(),
                // В ответе ID в нижнем регистре, а ссылкам в магазин нужен верхний.
                storeProductId = id.uppercase(),
                subtitle = product.optString("displayPrice").trim(),
            )
        }
        return apps.distinctBy { it.key }
    }

    private fun readCache(): Cached? = runCatching {
        val file = cacheFile()
        if (!file.isFile) return@runCatching null
        val text = file.readText(Charsets.UTF_8)
        val header = text.lineSequence().firstOrNull { it.startsWith("# updated=") }.orEmpty()
        val updatedAt = Regex("updated=(\\d+)").find(header)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val locale = Regex("locale=([\\w-]+)").find(header)?.groupValues?.get(1).orEmpty()
        Cached(parseIndex(text), updatedAt, locale)
    }.getOrNull()

    private fun writeCache(locale: String, apps: List<StoreApp>) {
        runCatching {
            val text = buildString {
                append("# Список приложений из Microsoft Store, обновляется раз в сутки.\n")
                append("# updated=${System.currentTimeMillis()} locale=$locale\n")
                apps.forEach { app ->
                    val fields = listOf(app.key, app.title, app.iconUrl, app.storeProductId, app.subtitle)
                    append(fields.joinToString("|") { it.replace('|', '/').replace('\n', ' ') })
                    append('\n')
                }
            }
            cacheFile().writeText(text, Charsets.UTF_8)
        }
    }

    /* ------------------------------------------------------------------ иконки */

    /** Иконка из памяти, если она уже загружена — для мгновенной отрисовки. */
    fun cachedIcon(key: String): ImageBitmap? = iconMemoryCache[key]

    /** Иконка по цепочке: память → ресурсы приложения → кэш на диске → сеть. */
    suspend fun icon(app: StoreApp): ImageBitmap? = withContext(Dispatchers.IO) {
        iconMemoryCache[app.key]?.let { return@withContext it }

        val fromResources = runCatching {
            MoreApps::class.java.getResourceAsStream("$RESOURCE_DIR/${app.key}.png")
                ?.use { it.readBytes() }
        }.getOrNull()

        // Адрес картинки в имени файла: магазин меняет ссылку, когда логотип
        // обновляют, и старый кэш тогда сам перестаёт использоваться.
        val stamp = Integer.toHexString(app.iconUrl.hashCode())
        val cacheFile = File(File(AppPaths.cacheDir, ICON_CACHE_DIR), "${app.key}_$stamp.png")
        val bytes = fromResources
            ?: runCatching { if (cacheFile.isFile) cacheFile.readBytes() else null }.getOrNull()
            ?: app.iconUrl.takeIf { it.isNotEmpty() }?.let { url ->
                httpGetBytes(url)?.also { downloaded ->
                    runCatching {
                        cacheFile.parentFile?.mkdirs()
                        cacheFile.writeBytes(downloaded)
                    }
                }
            }
            ?: return@withContext null

        val bitmap = runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }
            .getOrNull() ?: return@withContext null

        iconMemoryCache[app.key] = bitmap
        bitmap
    }

    /* -------------------------------------------------------------------- сеть */

    private fun httpGetBytes(url: String): ByteArray? = runCatching {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", USER_AGENT)
        try {
            if (connection.responseCode !in 200..299) return@runCatching null
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun httpGetText(url: String): String? = httpGetBytes(url)?.toString(Charsets.UTF_8)

    /* ------------------------------------------------------- переход в магазин */

    /**
     * Открыть страницу приложения в Microsoft Store. Без ProductId — поиск по
     * названию, чтобы ссылка не вела в никуда.
     */
    fun openInStore(app: StoreApp) {
        val uri = if (app.storeProductId.isNotEmpty()) {
            "ms-windows-store://pdp/?ProductId=${app.storeProductId}"
        } else {
            val query = URLEncoder.encode(app.title, StandardCharsets.UTF_8)
            "ms-windows-store://search?query=$query"
        }
        // Desktop.browse понимает только http, поэтому ссылку на магазин
        // отдаём оболочке Windows.
        runCatching { ProcessBuilder("cmd", "/c", "start", "", uri).start() }
    }

    /**
     * Языки интерфейса в кодах витрины. Код без страны магазин не принимает
     * (на «ru» отвечает 403), поэтому у каждого языка указан регион.
     */
    private val STORE_LOCALES: Map<String, String> = mapOf(
        "en" to "en-US", "zh" to "zh-CN", "hi" to "hi-IN", "es" to "es-ES",
        "fr" to "fr-FR", "ar" to "ar-SA", "bn" to "bn-BD", "pt" to "pt-BR",
        "ru" to "ru-RU", "ur" to "ur-PK", "id" to "id-ID", "de" to "de-DE",
        "ja" to "ja-JP", "mr" to "mr-IN", "te" to "te-IN", "tr" to "tr-TR",
        "ta" to "ta-IN", "vi" to "vi-VN", "ko" to "ko-KR", "fa" to "fa-IR",
        "sw" to "sw-KE", "it" to "it-IT", "th" to "th-TH", "gu" to "gu-IN",
        "pl" to "pl-PL", "uk" to "uk-UA", "ml" to "ml-IN", "kn" to "kn-IN",
        "pa" to "pa-IN", "or" to "or-IN", "ms" to "ms-MY", "nl" to "nl-NL",
        "ro" to "ro-RO", "el" to "el-GR", "hu" to "hu-HU", "cs" to "cs-CZ",
        "sv" to "sv-SE", "he" to "he-IL", "sl" to "sl-SI", "no" to "nb-NO",
    )
}
