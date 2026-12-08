package com.mytoptuner.tunerpro

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Одно приложение в списке: всё выводится из ссылки на страницу в Google Play. */
class PlayAppLink(val url: String, val packageId: String)

/** Название и логотип, взятые со страницы приложения в Google Play. */
class PlayAppDetails(val title: String, val icon: ImageBitmap?)

/**
 * Список «Наши приложения».
 *
 * Добавить приложение — значит вписать одну ссылку в `assets/more_apps.txt`;
 * название и логотип берутся с его страницы в Google Play.
 *
 * Данные обновляются раз в сутки. Считается это от времени последнего успешного
 * обновления: у запечённых сборкой данных — по отметке `more_apps/stamp.txt`,
 * у скачанного — по времени файла в кеше. Пока данные свежие, экран не делает
 * ни одного сетевого запроса, поэтому сразу после установки список виден
 * целиком и без интернета. Через сутки список приложений разворачивается со
 * страницы разработчика заново — новые приложения появляются сами, а снятые
 * с публикации уходят, — и вместе с ним обновляются названия и логотипы.
 *
 * Если сети нет, показывается то, что известно: обновление просто не состоится
 * и повторится при следующем заходе.
 */
object MoreApps {

    private const val ASSET = "more_apps.txt"
    private const val PLAY_DETAILS_URL = "https://play.google.com/store/apps/details?id="
    private const val BUNDLED_DIR = "more_apps"
    private const val CACHE_DIR = "play_apps"
    private const val INDEX_FILE = "index.txt"
    private const val STAMP_FILE = "stamp.txt"

    /** Раз в сутки: названия и значки меняются редко, а список — ещё реже. */
    private const val REFRESH_INTERVAL_MS = 24L * 60 * 60 * 1000

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    private val memoryCache = ConcurrentHashMap<String, PlayAppDetails>()

    /** Google спокойно отвечает на несколько параллельных запросов, но не на полсотни. */
    private val networkLimit = Semaphore(3)

    /** Прогрев со старта приложения переживает экраны, поэтому область своя. */
    private val warmUpScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Два экрана подряд не должны разворачивать страницу разработчика дважды. */
    private val listRefreshLock = Mutex()

    /** Когда сборка запекла данные. Читается один раз: файл в assets не меняется. */
    @Volatile
    private var bundledStampCache: Long? = null

    // ──────────────────────────────────────────────────────────────────────
    //  Список приложений
    // ──────────────────────────────────────────────────────────────────────

    /**
     * Список приложений для экрана. Отдаёт известное — перечень из прошлого
     * захода либо собранный при сборке, — а раз в сутки перед этим обновляет его
     * из Google Play.
     */
    suspend fun loadLinks(context: Context): List<PlayAppLink> = withContext(Dispatchers.IO) {
        refreshLinks(context) ?: knownLinks(context)
    }

    /** Известный список без единого сетевого запроса. */
    suspend fun knownLinks(context: Context): List<PlayAppLink> = withContext(Dispatchers.IO) {
        readCachedIndex(context) ?: readBundledIndex(context) ?: readLinkFile(context)
    }

    /**
     * Заново разворачивает `more_apps.txt` в список пакетов, но не чаще раза в
     * сутки. Возвращает `null`, если обновляться рано или сеть недоступна, —
     * тогда остаётся тот список, что уже известен.
     */
    suspend fun refreshLinks(context: Context): List<PlayAppLink>? = listRefreshLock.withLock {
        withContext(Dispatchers.IO) {
            // Пока нет своего перечня, возраст списка — это возраст сборки.
            val updatedAt = cachedIndexFile(context).takeIf { it.exists() }?.lastModified()
                ?: bundledStamp(context).takeIf { it > 0L }
            if (!isStale(updatedAt)) return@withContext null

            val packageIds = expandSources(context) ?: return@withContext null
            if (packageIds.isEmpty()) return@withContext null

            cachedIndexFile(context).writeText(packageIds.joinToString("\n"))
            forgetDropped(context, packageIds)
            packageIds.map { PlayAppLink(url = PLAY_DETAILS_URL + it, packageId = it) }
        }
    }

    /** Те же суточные обновления списка под именами, принятыми в разных экранах. */
    suspend fun refreshIfStale(context: Context): List<PlayAppLink>? = refreshLinks(context)

    suspend fun refreshIfDue(context: Context): List<PlayAppLink>? = refreshLinks(context)

    suspend fun refreshLinksDaily(context: Context): List<PlayAppLink>? = refreshLinks(context)

    suspend fun refreshedLinks(context: Context): List<PlayAppLink>? = refreshLinks(context)

    /**
     * Фоновый прогрев со старта приложения: к открытию экрана список и значки уже
     * готовы. Вызывается не из корутины, поэтому запускает её сам; всё та же
     * суточная выдержка внутри, так что лишних запросов не будет.
     */
    fun refreshDaily(context: Context) {
        val app = context.applicationContext
        warmUpScope.launch {
            val links = refreshLinks(app) ?: knownLinks(app)
            links.forEach { link ->
                try {
                    refreshedDetails(app, link)
                } catch (e: Exception) {
                    // одно приложение не обновилось — остальные не при чём
                }
            }
        }
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Название и логотип одного приложения
    // ──────────────────────────────────────────────────────────────────────

    /**
     * Название и логотип. Пока данным меньше суток, отдаётся известное — из
     * памяти, кеша или сборки; как только они устарели, строка перечитывается
     * с Google Play. Не удалось — показывается прежнее, а совсем без данных —
     * имя пакета.
     */
    suspend fun details(context: Context, link: PlayAppLink): PlayAppDetails {
        memoryCache[link.packageId]?.let { return it }
        return withContext(Dispatchers.IO) {
            val known = knownDetails(context, link.packageId)
            if (known != null && !isStale(knownSince(context, link.packageId))) {
                memoryCache[link.packageId] = known
                return@withContext known
            }
            val fetched = networkLimit.withPermit { fetch(context, link) }
            val details = fetched ?: known ?: PlayAppDetails(link.packageId, null)
            memoryCache[link.packageId] = details
            details
        }
    }

    /** Известное про приложение без единого сетевого запроса. */
    suspend fun known(context: Context, link: PlayAppLink): PlayAppDetails? {
        memoryCache[link.packageId]?.let { return it }
        return withContext(Dispatchers.IO) {
            knownDetails(context, link.packageId)?.also { memoryCache[link.packageId] = it }
        }
    }

    /**
     * Перечитывает название и логотип из Google Play, если им больше суток либо
     * если про это приложение ещё ничего не известно. Возвращает `null`, когда
     * обновляться рано или запрос не удался.
     */
    suspend fun refreshedDetails(context: Context, link: PlayAppLink): PlayAppDetails? =
        withContext(Dispatchers.IO) {
            if (!isStale(knownSince(context, link.packageId))) return@withContext null
            val fetched = networkLimit.withPermit { fetch(context, link) } ?: return@withContext null
            memoryCache[link.packageId] = fetched
            fetched
        }

    /** Кеш новее запечённого, поэтому спрашивается первым. */
    private fun knownDetails(context: Context, packageId: String): PlayAppDetails? =
        readCache(context, packageId) ?: readBundled(context, packageId)

    /**
     * Когда данные о приложении в последний раз были свежими: время файла в кеше,
     * а если кеша нет — отметка сборки. `null` означает, что про это приложение
     * не известно ничего и спросить придётся в любом случае.
     */
    private fun knownSince(context: Context, packageId: String): Long? {
        val cached = File(cacheDir(context), "$packageId.txt")
        if (cached.exists()) return cached.lastModified()
        val bundled = try {
            context.assets.open("$BUNDLED_DIR/$packageId.txt").close(); true
        } catch (e: Exception) {
            false
        }
        return if (bundled) bundledStamp(context) else null
    }

    /** Неизвестное (`null`) обновляем всегда, известное — раз в сутки. */
    private fun isStale(updatedAt: Long?): Boolean {
        val stamp = updatedAt ?: return true
        return System.currentTimeMillis() - stamp > REFRESH_INTERVAL_MS
    }

    // ──────────────────────────────────────────────────────────────────────
    //  Источники данных
    // ──────────────────────────────────────────────────────────────────────

    /**
     * Разворачивает ссылки из `more_apps.txt` в имена пакетов — ровно так же, как
     * при сборке это делает задача `prefetchPlayApps`. Возвращает `null`, если
     * хоть одну страницу разработчика открыть не удалось: лучше оставить прежний
     * список, чем подменить его огрызком.
     */
    private fun expandSources(context: Context): List<String>? {
        val sources = try {
            context.assets.open(ASSET).bufferedReader().use { it.readText() }
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toList()
        } catch (e: Exception) {
            return null
        }

        val packageIds = LinkedHashSet<String>()
        sources.forEach { link ->
            if (link.contains("/developer?") || link.contains("/dev?")) {
                val html = httpGet(link)?.toString(Charsets.UTF_8) ?: return null
                Regex("""/store/apps/details\?id=([A-Za-z0-9_.]+)""")
                    .findAll(html).map { it.groupValues[1] }.toSortedSet()
                    .let { packageIds.addAll(it) }
            } else {
                packageIdOf(link)?.let { packageIds.add(it) }
            }
        }
        // Себя в списке своих же приложений показывать незачем.
        packageIds.remove(context.packageName)
        return packageIds.toList()
    }

    /** Приложения, ушедшие из списка, незачем держать в кеше и в памяти. */
    private fun forgetDropped(context: Context, packageIds: List<String>) {
        try {
            cacheDir(context).listFiles()?.forEach { file ->
                if (file.name == INDEX_FILE) return@forEach
                val id = file.name.substringBeforeLast('.')
                if (id !in packageIds) {
                    file.delete()
                    memoryCache.remove(id)
                }
            }
        } catch (e: Exception) {
            // не смогли прибрать — переживём, место занимают считаные килобайты
        }
    }

    private fun cachedIndexFile(context: Context): File = File(cacheDir(context), INDEX_FILE)

    private fun readCachedIndex(context: Context): List<PlayAppLink>? = try {
        cachedIndexFile(context).takeIf { it.exists() }?.readText()?.let(::parseIndex)
    } catch (e: Exception) {
        null
    }

    private fun readBundledIndex(context: Context): List<PlayAppLink>? = try {
        context.assets.open("$BUNDLED_DIR/$INDEX_FILE").bufferedReader().use { it.readText() }
            .let(::parseIndex)
    } catch (e: Exception) {
        null
    }

    private fun parseIndex(text: String): List<PlayAppLink>? = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { PlayAppLink(url = PLAY_DETAILS_URL + it, packageId = it) }
        .toList()
        .takeIf { it.isNotEmpty() }

    /** Отметка времени, которую при сборке ставит `prefetchPlayApps`. */
    private fun bundledStamp(context: Context): Long {
        bundledStampCache?.let { return it }
        val stamp = try {
            context.assets.open("$BUNDLED_DIR/$STAMP_FILE").bufferedReader()
                .use { it.readText() }.trim().toLong()
        } catch (e: Exception) {
            0L // старая сборка без отметки — считаем данные несвежими
        }
        bundledStampCache = stamp
        return stamp
    }

    /**
     * Пустые строки, комментарии и страницы разработчика пропускаются: развернуть
     * страницу разработчика в список приложений без сети невозможно.
     */
    private fun readLinkFile(context: Context): List<PlayAppLink> = try {
        context.assets.open(ASSET).bufferedReader().use { it.readText() }
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val packageId = packageIdOf(line) ?: return@mapNotNull null
                PlayAppLink(url = line, packageId = packageId)
            }
            .distinctBy { it.packageId }
            .toList()
    } catch (e: Exception) {
        emptyList()
    }

    /** `https://play.google.com/store/apps/details?id=com.foo.bar` в `com.foo.bar` */
    internal fun packageIdOf(url: String): String? {
        val match = Regex("[?&]id=([A-Za-z0-9_.]+)").find(url)
        return match?.groupValues?.get(1)?.takeIf { it.contains('.') }
    }

    /** Убирает хвост «— Приложения в Google Play», который Play добавляет к заголовку. */
    internal fun cleanTitle(rawTitle: String, packageId: String): String {
        val decoded = rawTitle
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
        if (!decoded.contains("Google Play")) return decoded.ifEmpty { packageId }
        val cut = decoded.lastIndexOfAny(listOf(" - ", " – ", " — "))
        val trimmed = if (cut > 0) decoded.substring(0, cut).trim() else decoded
        return trimmed.ifEmpty { packageId }
    }

    private fun fetch(context: Context, link: PlayAppLink): PlayAppDetails? {
        val html = httpGet(link.url)?.toString(Charsets.UTF_8) ?: return null
        val title = cleanTitle(metaContent(html, "og:title") ?: "", link.packageId)
        val iconUrl = metaContent(html, "og:image")
        val iconBytes = iconUrl?.let { httpGet(it) }
        writeCache(context, link.packageId, title, iconBytes)
        return PlayAppDetails(title, iconBytes?.let { decodeIcon(it) })
    }

    private fun metaContent(html: String, property: String): String? =
        Regex("""<meta\s+property="$property"\s+content="([^"]*)"""").find(html)?.groupValues?.get(1)
            ?: Regex("""<meta\s+content="([^"]*)"\s+property="$property"""").find(html)?.groupValues?.get(1)

    private fun httpGet(urlString: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }
            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                connection.inputStream.use { it.readBytes() }
            } else {
                null
            }
        } catch (e: Exception) {
            null // нет сети, таймаут, блокировка — остаётся показанное сейчас
        } finally {
            connection?.disconnect()
        }
    }

    /** Логотип раскодируется под размер строки списка, а не в полные 512 точек. */
    private fun decodeIcon(bytes: ByteArray): ImageBitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 192) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    } catch (e: Exception) {
        null
    }

    /**
     * Читает `assets/more_apps/<пакет>.txt` и `.img` — их пишет задача сборки
     * `prefetchPlayApps`. Туда же можно положить своё название и логотип руками.
     */
    private fun readBundled(context: Context, packageId: String): PlayAppDetails? = try {
        val title = context.assets.open("$BUNDLED_DIR/$packageId.txt")
            .bufferedReader().use { it.readText() }.trim()
        val icon = try {
            context.assets.open("$BUNDLED_DIR/$packageId.img").use { decodeIcon(it.readBytes()) }
        } catch (e: Exception) {
            null
        }
        if (title.isEmpty()) null else PlayAppDetails(title, icon)
    } catch (e: Exception) {
        null // для этой ссылки ничего не запечено — покажем, что придёт из сети
    }

    private fun cacheDir(context: Context): File =
        File(context.cacheDir, CACHE_DIR).apply { mkdirs() }

    private fun readCache(context: Context, packageId: String): PlayAppDetails? {
        val titleFile = File(cacheDir(context), "$packageId.txt")
        if (!titleFile.exists()) return null
        return try {
            val iconFile = File(cacheDir(context), "$packageId.img")
            val icon = if (iconFile.exists()) decodeIcon(iconFile.readBytes()) else null
            PlayAppDetails(titleFile.readText(), icon)
        } catch (e: Exception) {
            null
        }
    }

    private fun writeCache(context: Context, packageId: String, title: String, icon: ByteArray?) {
        try {
            File(cacheDir(context), "$packageId.txt").writeText(title)
            if (icon != null) File(cacheDir(context), "$packageId.img").writeBytes(icon)
        } catch (e: Exception) {
            // единственное последствие — промах кеша в следующий раз
        }
    }
}
