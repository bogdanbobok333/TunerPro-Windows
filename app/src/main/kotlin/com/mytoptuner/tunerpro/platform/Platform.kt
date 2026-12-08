package com.mytoptuner.tunerpro.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import org.json.JSONObject
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/* Замены Android-API для настольной версии. */

/** Папки приложения в %LOCALAPPDATA%: пакет MSIX в свою папку писать не может. */
object AppPaths {
    private val root by lazy {
        // Переменная нужна съёмке скриншотов и тестам: они не должны трогать настройки владельца.
        val override = System.getProperty("tunerpro.home")
        val dir = if (override != null) {
            File(override)
        } else {
            File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "TunerPro")
        }
        dir.also { it.mkdirs() }
    }
    val configDir by lazy { File(root, "config").also { it.mkdirs() } }
    val cacheDir by lazy { File(root, "cache").also { it.mkdirs() } }
}

/** Замена SharedPreferences: JSON в UTF-8 с тем же набором методов. */
class PrefsFile(private val file: File) {

    private val values: JSONObject = runCatching {
        if (file.isFile) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject()
    }.getOrDefault(JSONObject())

    @Synchronized
    fun getString(key: String, default: String?): String? =
        if (values.has(key)) values.optString(key) else default

    @Synchronized
    fun getInt(key: String, default: Int): Int = values.optInt(key, default)

    @Synchronized
    fun getLong(key: String, default: Long): Long = values.optLong(key, default)

    @Synchronized
    fun getFloat(key: String, default: Float): Float =
        values.optDouble(key, default.toDouble()).toFloat()

    @Synchronized
    fun getBoolean(key: String, default: Boolean): Boolean = values.optBoolean(key, default)

    inner class Editor {
        fun putString(key: String, value: String) { values.put(key, value) }
        fun putInt(key: String, value: Int) { values.put(key, value) }
        fun putLong(key: String, value: Long) { values.put(key, value) }
        fun putFloat(key: String, value: Float) { values.put(key, value.toDouble()) }
        fun putBoolean(key: String, value: Boolean) { values.put(key, value) }
        fun remove(key: String) { values.remove(key) }
    }

    @Synchronized
    fun edit(@Suppress("UNUSED_PARAMETER") commit: Boolean = false, block: Editor.() -> Unit) {
        Editor().block()
        // Сначала во временный файл: обрыв записи не должен стирать настройки и ключ.
        runCatching {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(values.toString(2), Charsets.UTF_8)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/** Ссылка или ms-settings: / ms-windows-store: — всё открывает оболочка Windows. */
fun openUri(uri: String) {
    runCatching { ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", uri).start() }
}

/** Диалог «Сохранить как» проводника; null — отменили. */
fun chooseSaveFile(owner: Frame?, title: String, name: String): File? =
    FileDialog(owner, title, FileDialog.SAVE).run {
        file = name
        isVisible = true
        val chosen = file ?: return null
        File(directory, chosen)
    }

fun chooseOpenFile(owner: Frame?, title: String): File? =
    FileDialog(owner, title, FileDialog.LOAD).run {
        file = "*.json"
        isVisible = true
        val chosen = file ?: return null
        File(directory, chosen)
    }

/** Esc — «назад»: срабатывает обработчик самого верхнего экрана. */
object BackDispatcher {
    private val handlers = ArrayDeque<() -> Unit>()

    fun push(handler: () -> Unit) = handlers.addLast(handler)

    fun remove(handler: () -> Unit) {
        handlers.remove(handler)
    }

    fun onKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || event.key != Key.Escape) return false
        val handler = handlers.lastOrNull() ?: return false
        handler()
        return true
    }
}

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val current by rememberUpdatedState(onBack)
    DisposableEffect(enabled) {
        val handler = { current() }
        if (enabled) BackDispatcher.push(handler)
        onDispose { BackDispatcher.remove(handler) }
    }
}
