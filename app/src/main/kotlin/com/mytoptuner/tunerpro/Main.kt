package com.mytoptuner.tunerpro

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.mytoptuner.tunerpro.platform.AppPaths
import com.mytoptuner.tunerpro.platform.BackDispatcher
import com.mytoptuner.tunerpro.platform.PrefsFile
import com.mytoptuner.tunerpro.platform.fitSavedWindowSize
import com.mytoptuner.tunerpro.platform.fitWindowPosition
import com.mytoptuner.tunerpro.platform.initialWindowSize
import com.mytoptuner.tunerpro.platform.minimumWindowSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.skia.Image
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.util.Date

const val APP_TITLE = "Tuner Pro: Guitar Tuner"

/** Держится до конца процесса: пока замок взят, второй экземпляр не запускается. */
private var instanceLock: FileLock? = null

/** Повторный запуск оставляет здесь просьбу показать уже работающее окно. */
private val showRequest by lazy { File(AppPaths.configDir, "show.request") }

private fun acquireSingleInstance(): Boolean = runCatching {
    instanceLock = RandomAccessFile(File(AppPaths.configDir, "instance.lock"), "rw").channel.tryLock()
    instanceLock != null
}.getOrDefault(true)

private fun logUncaughtErrors() {
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        runCatching {
            val log = File(AppPaths.configDir, "error.log")
            if (log.length() > 512 * 1024) log.delete()
            log.appendText("${Date()} [${thread.name}] ${error.stackTraceToString()}\n")
        }
    }
}

fun main() {
    logUncaughtErrors()
    // Два тюнера сразу не могут делить микрофон — второй запуск лишь поднимает первое окно.
    if (!acquireSingleInstance()) {
        runCatching { showRequest.writeText("") }
        return
    }
    showRequest.delete()
    Stored.openDefault()

    val geometry = PrefsFile(File(AppPaths.configDir, "window.json"))

    application {
        val width = geometry.getInt("width", 0)
        val size = if (width > 0) {
            fitSavedWindowSize(width, geometry.getInt("height", 800))
        } else {
            initialWindowSize(DpSize(1100.dp, 800.dp))
        }
        val state = rememberWindowState(
            placement = if (geometry.getBoolean("maximized", false)) WindowPlacement.Maximized else WindowPlacement.Floating,
            size = size,
            position = fitWindowPosition(
                geometry.getInt("x", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE },
                geometry.getInt("y", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE },
                size,
            ),
        )

        LaunchedEffect(Unit) {
            snapshotFlow { Triple(state.size, state.position, state.placement) }
                .collectLatest { (current, position, placement) ->
                    delay(500)
                    geometry.edit {
                        putBoolean("maximized", placement == WindowPlacement.Maximized)
                        if (placement == WindowPlacement.Floating && position.isSpecified) {
                            putInt("width", current.width.value.toInt())
                            putInt("height", current.height.value.toInt())
                            putInt("x", position.x.value.toInt())
                            putInt("y", position.y.value.toInt())
                        }
                    }
                }
        }

        val icon = remember {
            runCatching {
                val bytes = Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")!!.use { it.readBytes() }
                BitmapPainter(Image.makeFromEncoded(bytes).toComposeImageBitmap())
            }.getOrNull()
        }

        Window(
            onCloseRequest = ::exitApplication,
            state = state,
            title = APP_TITLE,
            icon = icon,
            onKeyEvent = BackDispatcher::onKey,
        ) {
            LaunchedEffect(Unit) { window.minimumSize = minimumWindowSize(900, 620) }
            LaunchedEffect(Unit) {
                while (true) {
                    delay(700)
                    if (showRequest.exists()) {
                        showRequest.delete()
                        state.isMinimized = false
                        window.toFront()
                        window.requestFocus()
                    }
                }
            }
            TunerApp()
        }
    }
}
