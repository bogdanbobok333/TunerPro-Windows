package com.mytoptuner.tunerpro

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.swing.SwingUtilities

/**
 * Снимки для карточки в Store: `gradlew :app:storeScreens`.
 *
 * Всё рисуется вне экрана (ImageComposeScene): ни окон, ни захвата рабочего стола,
 * ни микрофона — нота задаётся через TunerDemo. Настройки — во временной папке.
 * Снимок — честная клиентская область окна 1200×750 dp при масштабе 160 %,
 * то есть 1920×1200 пикселей. Результат — screens/<язык>/NN.png.
 */
class StoreScreens {

    private val out = File(System.getProperty("storeScreens.out") ?: "build/store-screens")

    private fun edt(block: () -> Unit) = SwingUtilities.invokeAndWait(block)

    private fun ImageComposeScene.settle(millis: Long) {
        val end = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < end) {
            edt { render(System.nanoTime()) }
            Thread.sleep(50)
        }
    }

    private fun shoot(file: File, settleMs: Long = 1500, content: @Composable () -> Unit) {
        lateinit var scene: ImageComposeScene
        edt { scene = ImageComposeScene(1920, 1200, Density(1.6f), coroutineContext = Dispatchers.Swing, content = content) }
        scene.settle(settleMs)
        lateinit var bytes: ByteArray
        edt { bytes = scene.render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes }
        edt { scene.close() }
        file.parentFile.mkdirs()
        file.writeBytes(bytes)
        println("снимок: $file")
    }

    @Test
    fun capture() {
        System.setProperty("tunerpro.home", Files.createTempDirectory("tunerpro-screens").toString())
        Stored.openDefault()

        for ((code, language) in listOf("en" to AppLanguage.EN, "ru" to AppLanguage.RU)) {
            val dir = File(out, code)
            dir.listFiles()?.forEach { it.delete() }
            val shots = listOf(
                // E2 точно в строю — стрелка зелёная.
                TunerDemo(82.41f),
                // Струна G чуть ниже — лента отклонения.
                TunerDemo(194.9f, gaugeStyle = GaugeStyle.STYLE_3),
                // Бас: A1.
                TunerDemo(55.0f, instrument = "bass"),
                TunerDemo(0f, overlay = Overlay.METRONOME, metronomeBpm = 120, metronomeBeat = 0),
                TunerDemo(0f, overlay = Overlay.SETTINGS),
                TunerDemo(0f, overlay = Overlay.MORE_APPS),
            )
            shots.forEachIndexed { i, demo ->
                val wait = if (demo.overlay == Overlay.MORE_APPS) 8000L else 1500L
                shoot(File(dir, "%02d.png".format(i + 1)), wait) { TunerApp(fixedLanguage = language, demo = demo) }
            }
        }
    }
}
