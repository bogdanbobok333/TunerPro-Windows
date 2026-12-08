package com.mytoptuner.tunerpro

import be.tarsos.dsp.AudioDispatcher
import be.tarsos.dsp.AudioEvent
import be.tarsos.dsp.AudioProcessor
import be.tarsos.dsp.io.jvm.AudioDispatcherFactory
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/*
 * Звук на Windows: замена android.media.AudioRecord (через TarsosDSP) и AudioTrack.
 */

enum class MicProblem { NONE, MISSING, SILENT }

/** Частота и размеры буфера — те же, что в Android-версии: на них настроены фильтры. */
const val MIC_SAMPLE_RATE = 44100
const val MIC_BUFFER = 4096
const val MIC_OVERLAP = 2048

/**
 * Микрофон по умолчанию. Запроса разрешения на Windows нет: если доступ запрещён
 * в параметрах конфиденциальности, ошибки тоже нет — приходят точные нули.
 * Возвращает null, если микрофона нет или он занят.
 */
fun openMicrophone(): AudioDispatcher? = runCatching {
    AudioDispatcherFactory.fromDefaultMicrophone(MIC_SAMPLE_RATE, MIC_BUFFER, MIC_OVERLAP)
}.getOrNull()

/**
 * Следит за «цифровой тишиной»: ~2,5 с из одних точных нулей означают, что Windows
 * не пускает приложение к микрофону. Настоящая тишина в комнате нулями не бывает.
 */
class SilenceWatch(private val onChange: (MicProblem) -> Unit) : AudioProcessor {
    private var zeroBuffers = 0
    private var reported = false
    private val limit = (2.5 * MIC_SAMPLE_RATE / (MIC_BUFFER - MIC_OVERLAP)).toInt()

    override fun process(audioEvent: AudioEvent): Boolean {
        val silent = audioEvent.floatBuffer.all { it == 0f }
        if (silent) {
            zeroBuffers++
            if (zeroBuffers >= limit && !reported) {
                reported = true
                onChange(MicProblem.SILENT)
            }
        } else {
            zeroBuffers = 0
            if (reported) {
                reported = false
                onChange(MicProblem.NONE)
            }
        }
        return true
    }

    override fun processingFinished() {}
}

/** Открытая линия вывода 16 бит моно; буфер ~50 мс, чтобы такт метронома не запаздывал. */
fun openClickLine(sampleRate: Int): SourceDataLine? = runCatching {
    val format = AudioFormat(sampleRate.toFloat(), 16, 1, true, false)
    (AudioSystem.getSourceDataLine(format)).apply {
        open(format, sampleRate / 20 * 2)
        start()
    }
}.getOrNull()

/** Пишет PCM-отсчёты в линию; блокируется, пока в буфере линии нет места. */
fun SourceDataLine.writeSamples(samples: ShortArray, from: Int, count: Int) {
    val bytes = ByteArray(count * 2)
    for (i in 0 until count) {
        val s = samples[from + i].toInt()
        bytes[i * 2] = (s and 0xFF).toByte()
        bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
    }
    write(bytes, 0, bytes.size)
}
