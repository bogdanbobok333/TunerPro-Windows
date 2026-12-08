package com.mytoptuner.tunerpro

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import be.tarsos.dsp.AudioDispatcher
import be.tarsos.dsp.AudioEvent
import be.tarsos.dsp.AudioProcessor
import be.tarsos.dsp.io.android.AudioDispatcherFactory
import be.tarsos.dsp.pitch.PitchDetectionResult
import be.tarsos.dsp.pitch.PitchProcessor
import com.mytoptuner.tunerpro.ui.theme.TunerProTheme
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ───────────────────────────────────────────────
// Темы
// ───────────────────────────────────────────────

enum class AppTheme { DARK }

data class ThemeColors(
    val background: Color, val surface: Color, val card: Color,
    val text: Color, val textSecondary: Color, val accent: Color, val divider: Color
)

fun themeColors(t: AppTheme) = ThemeColors(
    Color(0xFF121212), Color(0xFF1E1E1E), Color(0xFF1A1A1A),
    Color.White, Color.Gray, Color(0xFF00FF88), Color(0xFF2A2A2A)
)

// ───────────────────────────────────────────────
// Режим отображения отклонения
// ───────────────────────────────────────────────

enum class DisplayMode { CENTS, HZ }

enum class GaugeStyle { STYLE_2, STYLE_3 }

/** Режим «защёлки на ноту»:
 *  MIXED — защёлка: 4¢ для 3-й струны (G3), 3¢ для всех остальных
 *  OFF   — без защёлки (точное отклонение, ловит сотые герца) */
enum class SnapMode { MIXED, OFF }

// ───────────────────────────────────────────────
// Уровни чувствительности
// ───────────────────────────────────────────────

enum class SensitivityLevel(val minProbability: Float, val minRmsDb: Float, val emaAlpha: Float, val stableThreshold: Float) {
    LOW    (0.93f, -32f, 0.10f, 3.0f),   // только громкие уверенные, максимально плавно
    MEDIUM (0.88f, -42f, 0.18f, 2.0f),   // по умолчанию
    HIGH   (0.78f, -52f, 0.28f, 1.0f),   // реагирует на тихие
    MAX    (0.65f, -62f, 0.40f, 0.4f)    // ловит всё, минимальное сглаживание
}

// ───────────────────────────────────────────────
// Сглаживание показаний (антипрыжки)
// ───────────────────────────────────────────────

class PitchSmoother(
    private val medianWindowSize: Int = 7
) {
    private val medianBuffer = ArrayDeque<Float>(medianWindowSize + 1)
    private var emaValue: Float? = null
    private var lastStablePitch: Float = 0f
    private var outlierCount: Int = 0             // счётчик подряд идущих «подозрительных» отсчётов
    private val outlierThreshold: Int = 3          // сколько подряд нужно, чтобы принять как смену ноты
    private var pendingPitch: Float = 0f           // кандидат на смену ноты
    private var silentFrames: Int = 0              // сколько подряд кадров была тишина/брак
    private var snappedNote: Float = 0f            // частота ноты, на которую сейчас «защёлкнут» индикатор (0 = не защёлкнут)

    /**
     * Корректирует обертоны/субгармоники: если pitch близок к 2×, 3×, ½, ⅓ от цели —
     * сворачивает его в ту же октаву, что и цель. Особенно важно для G3/D3,
     * где 2-я гармоника громче основного тона.
     */
    private fun foldToTarget(pitch: Float, targetHz: Float, toleranceCents: Float = 70f): Float {
        if (targetHz <= 0f) return pitch
        // Перебираем множители обертонов/субгармоник
        val candidates = listOf(
            pitch,           // как есть
            pitch / 2f,      // если поймали 2-ю гармонику
            pitch / 3f,      // 3-ю гармонику
            pitch / 4f,
            pitch * 2f,      // если поймали субгармонику
            pitch * 3f
        )
        // Выбираем кандидата, ближайшего к цели по центам
        var best = pitch
        var bestDist = Float.MAX_VALUE
        for (c in candidates) {
            if (c <= 0f) continue
            val dist = kotlin.math.abs(1200 * log2(c / targetHz.toDouble())).toFloat()
            if (dist < bestDist) { bestDist = dist; best = c }
        }
        // Принимаем коррекцию только если итог попадает в допуск от цели
        return if (bestDist < toleranceCents) best else pitch
    }

    /** Ближайшая по равномерному строю нота к данной частоте (точная частота этой ноты).
     *  Используется для защёлки в авто-режиме, когда явной цели нет. */
    private fun nearestNoteHz(freq: Float, refA4: Float = 440f): Float {
        if (freq <= 0f) return 0f
        val n = (12 * log2(freq / refA4.toDouble())).toFloat()  // полутонов от A4
        val rounded = Math.round(n)
        return (refA4 * Math.pow(2.0, rounded / 12.0)).toFloat()
    }

    /** Вернёт сглаженную частоту или null, если сэмпл нужно проигнорировать.
     *  targetHz — ожидаемая частота струны (0 в авто-режиме).
     *  stringHzList — частоты струн инструмента (для притягивания в авто-режиме). */
    fun feed(rawPitch: Float, probability: Float, rmsDb: Float, sens: SensitivityLevel = SensitivityLevel.MEDIUM, targetHz: Float = 0f, stringHzList: List<Float> = emptyList(), snapMode: SnapMode = SnapMode.MIXED): Float? {
        // 1. Отбрасываем тихие / неуверенные
        if (rawPitch <= 0f || probability < sens.minProbability || rmsDb < sens.minRmsDb) {
            silentFrames++
            return null
        }
        // Детект новой атаки струны: если перед этим была тишина (пропуски),
        // следующий валидный сэмпл считаем «новым щипком» — нужно прыгнуть сразу.
        val freshAttack = silentFrames >= 3
        silentFrames = 0

        // 1.4 В авто-режиме определяем целевую струну с учётом октав.
        //     Перебираем кандидатов ½×, 1×, 2×, 3× от сырого питча и ищем,
        //     какой из них точнее всего ложится на одну из струн инструмента.
        //     Это убирает октавные ошибки (E4 ↔ E3) на старте щипка.
        val effectiveTarget: Float = if (targetHz > 0f) {
            targetHz
        } else if (stringHzList.isNotEmpty()) {
            // Кандидаты с «штрафом» за octave-сдвиг: 1× предпочтительнее, чем ½×/2×,
            // потому что YIN чаще прав, чем ошибается на октаву.
            val octaveCandidates = listOf(
                rawPitch       to 0f,    // как есть — без штрафа
                rawPitch * 2f  to 8f,    // удвоение (частая субгарм. ошибка вниз) — малый штраф
                rawPitch / 2f  to 12f,   // деление — чуть больше штраф
                rawPitch * 3f  to 20f,
                rawPitch / 3f  to 20f
            )
            var bestString = 0f
            var bestScore = Float.MAX_VALUE
            for ((cand, penalty) in octaveCandidates) {
                if (cand <= 0f) continue
                for (st in stringHzList) {
                    if (st <= 0f) continue
                    val dist = kotlin.math.abs(1200 * log2(cand / st.toDouble())).toFloat()
                    val score = dist + penalty
                    if (score < bestScore) { bestScore = score; bestString = st }
                }
            }
            // Принимаем струну, только если сырой питч (с учётом октав) реально близок к ней
            val reallyClose = bestString > 0f && listOf(rawPitch, rawPitch*2f, rawPitch/2f, rawPitch*3f, rawPitch/3f)
                .any { it > 0f && kotlin.math.abs(1200 * log2(it / bestString.toDouble())).toFloat() < 90f }
            if (reallyClose) bestString else 0f
        } else 0f

        // 1.5 Октавная коррекция обертонов.
        // Якорь: целевая струна (если определена) → emaValue → сам сырой питч.
        val anchor = if (effectiveTarget > 0f) effectiveTarget else (emaValue ?: rawPitch)

        // Проблемная зона D3–B3 (~150–250 Гц), куда попадает 3-я струна G3 (196 Гц):
        // обертоны здесь особенно сильны, поэтому фильтруем агрессивнее.
        val inProblemZone = anchor in 150f..250f
        val tol = when {
            effectiveTarget > 0f && inProblemZone -> 95f   // широкий захват обертонов для G3
            effectiveTarget > 0f                  -> 70f   // есть целевая струна — широкий захват
            inProblemZone                         -> 55f
            else                                  -> 35f
        }
        var corrected = foldToTarget(rawPitch, anchor, tol)
        // Дополнительный проход: если в проблемной зоне всё ещё близко к ½/2× от якоря —
        // ещё раз свернём (двойная защита от октавных скачков на G3).
        if (inProblemZone && anchor > 0f) {
            corrected = foldToTarget(corrected, anchor, tol)
        }

        // Новый щипок: очищаем медианный буфер, чтобы он набрался заново
        // из чистых данных атаки. Не показываем грубую первую оценку (195.3),
        // а ждём, пока накопится достаточно сэмплов для устойчивой медианы.
        if (freshAttack) {
            val keep = corrected
            medianBuffer.clear()
            medianBuffer.addLast(keep)
            emaValue = null; lastStablePitch = 0f; outlierCount = 0; pendingPitch = 0f; snappedNote = 0f
            return null   // первый кадр атаки — молчим, копим данные
        }

        // 2. Медианный фильтр — убираем одиночные выбросы.
        // В проблемной зоне используем увеличенное окно для большей стабильности.
        val effectiveWindow = if (inProblemZone) medianWindowSize + 4 else medianWindowSize
        medianBuffer.addLast(corrected)
        if (medianBuffer.size > effectiveWindow) medianBuffer.removeFirst()
        if (medianBuffer.size < 3) return null
        val sorted = medianBuffer.sorted()
        val median = sorted[medianBuffer.size / 2]

        // 3. Отбрасываем если медиана слишком разбросана (нестабильный сигнал).
        // В проблемной зоне порог разброса строже (быстрее отбрасываем «качели»).
        if (medianBuffer.size >= 5) {
            val q1 = sorted[medianBuffer.size / 4]
            val q3 = sorted[medianBuffer.size * 3 / 4]
            val spreadCents = kotlin.math.abs(1200 * log2(q3 / q1.toDouble())).toFloat()
            val spreadLimit = if (inProblemZone) 28f else 40f
            if (spreadCents > spreadLimit) return emaValue ?: return null
        }

        // 4. Защита от скачков: если EMA уже есть и новое значение скачнуло на 25–80 центов,
        //    не принимаем сразу — ждём outlierThreshold подряд подтверждений
        val prev = emaValue
        if (prev != null && prev > 0f) {
            val jumpCents = kotlin.math.abs(1200 * log2(median / prev.toDouble())).toFloat()
            if (jumpCents > 80f) {
                emaValue = median; lastStablePitch = median; outlierCount = 0; pendingPitch = 0f
                return median
            }
            if (jumpCents > 25f) {
                if (kotlin.math.abs(1200 * log2(median / (if (pendingPitch > 0f) pendingPitch else median).toDouble())).toFloat() < 15f) {
                    outlierCount++
                } else {
                    outlierCount = 1
                }
                pendingPitch = median
                if (outlierCount < outlierThreshold) {
                    return prev
                }
                outlierCount = 0; pendingPitch = 0f
            } else {
                outlierCount = 0; pendingPitch = 0f
            }
        }

        // 5. EMA-сглаживание БЕЗ перерегулирования.
        //    Раньше у цели alpha ускорялся (×2.2) — это давало «проскок» через
        //    истинную частоту (196 → 198). Теперь подход к цели плавный и
        //    критически задемпфированный: фильтр доходит до значения и не перепрыгивает.
        val smoothed = if (prev == null) {
            median
        } else {
            var alpha = sens.emaAlpha
            // В проблемной зоне G3 сглаживаем сильнее (плавнее, без рывков)
            if (inProblemZone) alpha *= 0.7f
            // Без защёлки — ускоряем EMA, чтобы стрелка живо ловила микро-подтяжки колка
            if (snapMode == SnapMode.OFF) alpha = (alpha * 1.6f).coerceAtMost(0.9f)
            alpha * median + (1f - alpha) * prev
        }
        emaValue = smoothed

        // 6. ЗАЩЁЛКА НА НОТУ (snap-to-note) с гистерезисом — управляется snapMode.
        //    Цель: целевая струна (effectiveTarget) — в ручном явная, в авто выбранная по октавам;
        //    если струн нет (другие инструменты) — ближайшая нота хроматики.
        val noteHz = if (effectiveTarget > 0f) effectiveTarget else nearestNoteHz(smoothed)
        if (snapMode != SnapMode.OFF && noteHz > 0f) {
            val centsToNote = kotlin.math.abs(1200 * log2(smoothed / noteHz.toDouble())).toFloat()
            // Порог входа защёлки по режиму:
            //   MIXED — 3-я струна (G3 ≈196 Гц) допускает 4¢, все остальные 3¢
            val ENTER = when (snapMode) {
                SnapMode.MIXED -> {
                    // Близко ли цель к G3 (3-я струна гитары)? ±50 центов вокруг 196 Гц
                    val isThirdString = noteHz in 190.4f..201.7f
                    if (isThirdString) 4f else 3f
                }
                SnapMode.OFF -> 0f
            }
            val EXIT = ENTER * 2.4f   // гистерезис: выход вдвое с лишним дальше входа
            if (snappedNote > 0f && kotlin.math.abs(1200 * log2(noteHz / snappedNote.toDouble())).toFloat() > 50f) {
                // Сменилась нота (другая струна) — сбрасываем защёлку
                snappedNote = 0f
            }
            if (snappedNote > 0f) {
                // Уже защёлкнуты: держим ноту, пока не уйдём дальше EXIT
                if (centsToNote > EXIT) {
                    snappedNote = 0f          // отпускаем — настоящая расстройка
                } else {
                    lastStablePitch = noteHz
                    return noteHz             // показываем ровно ноту
                }
            } else {
                // Ещё не защёлкнуты: входим, если попали в зону ENTER
                if (centsToNote < ENTER) {
                    snappedNote = noteHz
                    lastStablePitch = noteHz
                    return noteHz
                }
            }
        }

        // 7. Микро-snap вне защёлки: гасим дрожание в доли цента.
        //    При OFF (без защёлки) — НЕ применяем, чтобы ловить даже сотые герца
        //    (микро-подтяжки колка видны сразу, без накопления).
        if (snapMode != SnapMode.OFF && lastStablePitch > 0f) {
            // Порог микро-snap: на высокой/макс. чувствительности почти нулевой,
            // чтобы реакция была живой; на низкой — крупнее (стабильнее).
            val microThreshold = sens.stableThreshold * 0.5f
            val deltaCents = kotlin.math.abs(1200 * log2(smoothed / lastStablePitch.toDouble())).toFloat()
            if (deltaCents < microThreshold) {
                emaValue = lastStablePitch
                return lastStablePitch
            }
        }
        lastStablePitch = smoothed
        return smoothed
    }

    fun reset() { medianBuffer.clear(); emaValue = null; lastStablePitch = 0f; outlierCount = 0; pendingPitch = 0f; silentFrames = 0; snappedNote = 0f }
}

// ───────────────────────────────────────────────
// Алгоритмы определения высоты тона
// ───────────────────────────────────────────────

enum class PitchAlgorithm { TARSOS_YIN, PURE_YIN }

/**
 * Чистая реализация алгоритма YIN (de Cheveigné & Kawahara, 2002)
 * без зависимости от TarsosDSP. Работает как AudioProcessor TarsosDSP
 * для совместимости с AudioDispatcher.
 *
 * Шаги:
 * 1. Difference function — автокорреляционная разность
 * 2. Cumulative Mean Normalized Difference (CMND) — нормализация
 * 3. Absolute threshold — поиск первого провала ниже порога
 * 4. Parabolic interpolation — точность до долей семпла
 */
class PureYinProcessor(
    private val sampleRate: Float,
    private val bufferSize: Int,
    private val threshold: Float = 0.15f,  // классический порог YIN из статьи (de Cheveigné 2002)
    private val onResult: (pitch: Float, probability: Float, rmsDb: Float) -> Unit
) : AudioProcessor {

    private val halfBuffer = bufferSize / 2

    override fun process(audioEvent: AudioEvent): Boolean {
        val buf = audioEvent.floatBuffer
        val n = buf.size.coerceAtMost(bufferSize)
        val half = n / 2

        // RMS → dBFS
        var sumSq = 0.0
        for (i in 0 until n) sumSq += buf[i].toDouble() * buf[i].toDouble()
        val rms = sqrt(sumSq / n)
        val rmsDb = if (rms > 0.0) (20.0 * Math.log10(rms)).toFloat() else -100f

        // 1. Difference function  d(τ) = Σ (x[j] - x[j+τ])²
        val diff = FloatArray(half)
        for (tau in 1 until half) {
            var sum = 0f
            for (j in 0 until half) {
                val delta = buf[j] - buf[j + tau]
                sum += delta * delta
            }
            diff[tau] = sum
        }

        // 2. Cumulative Mean Normalized Difference (CMND)
        val cmnd = FloatArray(half)
        cmnd[0] = 1f
        var runningSum = 0f
        for (tau in 1 until half) {
            runningSum += diff[tau]
            cmnd[tau] = if (runningSum > 0f) diff[tau] * tau / runningSum else 1f
        }

        // 3. Absolute threshold — ищем первый «провал» ниже порога,
        //    спускаясь до самого дна долины (это устраняет октавные ошибки).
        var tauEstimate = -1
        var tau = 2
        while (tau < half) {
            if (cmnd[tau] < threshold) {
                // Спускаемся вниз по долине, пока CMND продолжает убывать —
                // именно дно долины соответствует настоящему периоду,
                // а не первая точка пересечения порога.
                while (tau + 1 < half && cmnd[tau + 1] < cmnd[tau]) {
                    tau++
                }
                tauEstimate = tau
                break
            }
            tau++
        }

        // Если порог не пересечён — берём глобальный минимум как запасной вариант,
        // но только если он достаточно глубокий (иначе сигнал — шум).
        if (tauEstimate < 1) {
            var globalMinTau = -1
            var globalMin = Float.MAX_VALUE
            for (t in 2 until half) {
                if (cmnd[t] < globalMin) { globalMin = cmnd[t]; globalMinTau = t }
            }
            if (globalMinTau > 0 && globalMin < 0.35f) {
                tauEstimate = globalMinTau
            } else {
                onResult(-1f, 0f, rmsDb)
                return true
            }
        }

        // 3.5 Защита от октавной ошибки.
        //     YIN иногда промахивается на октаву в обе стороны:
        //       • ловит 2-ю гармонику (период вдвое короче → частота вдвое выше)
        //       • «проваливается» на удвоенный период (частота вдвое ниже, E2→E1)
        //     Здесь мы НЕ удваиваем tau автоматически (это и давало E1).
        //     Вместо этого проверяем: если на ПОЛОВИННОМ лаге (вдвое выше частота)
        //     минимум CMND существенно глубже — значит истинный период короче.
        run {
            val halfTau = tauEstimate / 2
            if (halfTau >= 2) {
                val lo = (halfTau - 2).coerceAtLeast(1)
                val hi = (halfTau + 2).coerceAtMost(half - 1)
                var localMin = Float.MAX_VALUE
                var localMinTau = halfTau
                for (t in lo..hi) {
                    if (cmnd[t] < localMin) { localMin = cmnd[t]; localMinTau = t }
                }
                // Поднимаемся на октаву только если на половинном лаге минимум
                // ЗАМЕТНО глубже (на 15%+) и уверенно ниже порога — иначе оставляем как есть.
                if (localMin < cmnd[tauEstimate] * 0.85f && localMin < threshold) {
                    tauEstimate = localMinTau
                }
            }
        }

        // 4. Parabolic interpolation — уточняем между сэмплами
        val betterTau: Float
        if (tauEstimate > 0 && tauEstimate < half - 1) {
            val s0 = cmnd[tauEstimate - 1]
            val s1 = cmnd[tauEstimate]
            val s2 = cmnd[tauEstimate + 1]
            val shift = (s0 - s2) / (2f * (s0 - 2f * s1 + s2))
            betterTau = if (shift.isFinite()) tauEstimate + shift else tauEstimate.toFloat()
        } else {
            betterTau = tauEstimate.toFloat()
        }

        val pitch = sampleRate / betterTau
        // Вероятность = 1 - cmnd в точке минимума
        val probability = (1f - cmnd[tauEstimate]).coerceIn(0f, 1f)

        // Жёсткий нижний порог: самая низкая нота среди всех инструментов —
        // F#0 (~23 Гц) на 5-струнном басе в Drop B. Режем только то, что ниже —
        // это гул/наводки, а не музыкальный тон.
        if (pitch < 21f) {
            onResult(-1f, 0f, rmsDb)
            return true
        }

        onResult(pitch, probability, rmsDb)
        return true
    }

    override fun processingFinished() {}
}


// ───────────────────────────────────────────────
// Языки
// ───────────────────────────────────────────────

enum class AppLanguage(val flag: String, val nativeName: String) {
    RU("🇷🇺","Русский"),    EN("🇬🇧","English"),      UK("🇺🇦","Українська"), DE("🇩🇪","Deutsch"),
    FR("🇫🇷","Français"),   ES("🇪🇸","Español"),      PT("🇵🇹","Português"),  PL("🇵🇱","Polski"),
    CS("🇨🇿","Čeština"),    AR("🇸🇦","العربية"),      ZH("🇨🇳","中文"),        JA("🇯🇵","日本語"),
    IT("🇮🇹","Italiano"),   EL("🇬🇷","Ελληνικά"),     NO("🇳🇴","Norsk"),       SV("🇸🇪","Svenska"),
    RO("🇷🇴","Română"),     HI("🇮🇳","हिन्दी"),        TR("🇹🇷","Türkçe"),      ID("🇮🇩","Indonesia")
}

data class Strings(
    val settings: String, val referenceA4: String, val standard: String,
    val language: String, val theme: String,
    val themeDark: String, val themeLight: String,
    val done: String, val motto: String, val stringsWord: String, val tuning: String,
    val displayMode: String, val displayCents: String, val displayHz: String,
    // Инструменты
    val iChromatic: String, val iGuitar: String, val iBass: String, val iUkulele: String,
    val iViolin: String, val iCello: String, val iContrabass: String, val iAccordion: String,
    val iSaxophone: String, val iPiano: String, val iHarp: String, val iBanjo: String,
    val iMandolin: String, val iFlute: String, val iTrumpet: String, val iClarinet: String,
    val iTrombone: String, val iGusli: String, val iKobza: String, val iBandura: String,
    // Чувствительность
    val sensitivity: String, val sensLow: String, val sensMedium: String, val sensHigh: String, val sensMax: String,
    // Пианино
    val pianoOctave: String,
    // Алгоритм
    val algorithm: String,
    // Стиль шкалы
    val gaugeStyle: String, val gaugeStyle1: String, val gaugeStyle2: String, val gaugeStyle3: String,
    val sensHint: String,
    val autoSens: String,
    val snapTitle: String, val snapAll: String, val snapMixed: String, val snapOff: String,
    val metronome: String, val tempo: String, val beat: String,
    // Экран «Наши приложения»
    val moreApps: String, val openInPlay: String, val moreAppsEmpty: String
)

fun localize(lang: AppLanguage) = when (lang) {
    AppLanguage.RU -> Strings("Настройки","Эталон A4","стандарт","Язык","Тема","Тёмная","Светлая","Готово","Живите, Смейтесь, Любите","стр.","Строй","Отображение","Центы","Герцы",
        "Хромат.","Гитара","Бас","Укулеле","Скрипка","Виолон.","К.Бас","Аккорд.","Саксоф.","Пианино","Арфа","Банджо","Мандол.","Флейта","Труба","Кларн.","Тромб.","Гусли","Кобза","Бандура","Чувствительность","Низкая","Средняя","Высокая","Макс.","Октава","Алгоритм","Шкала","Шкала 1","Шкала 2","Шкала 3","Стрелка прыгает? Выберите средний или низкий уровень чувствительности или перейдите на другой алгоритм","Авто","Фиксация","5¢ все","Вкл","Без","Метроном","Темп","Размер","Наши приложения","Открыть в Google Play","Список приложений пока пуст")
    AppLanguage.EN -> Strings("Settings","Reference A4","standard","Language","Theme","Dark","Light","Done","Live, Laugh, Love","str.","Tuning","Display","Cents","Hertz",
        "Chromat.","Guitar","Bass","Ukulele","Violin","Cello","D.Bass","Accord.","Saxoph.","Piano","Harp","Banjo","Mandol.","Flute","Trumpet","Clarin.","Trombon.","Gusli","Kobza","Bandura","Sensitivity","Low","Medium","High","Max","Octave","Algorithm","Scale","Scale 1","Scale 2","Scale 3","Needle jumping? Choose medium or low sensitivity or switch to another algorithm","Auto","Lock","5¢ all","On","Off","Metronome","Tempo","Beat","Our apps","Open in Google Play","The list of apps is empty for now")
    AppLanguage.UK -> Strings("Налашт.","Еталон A4","стандарт","Мова","Тема","Темна","Світла","Готово","Живіть, Смійтесь, Кохайте","стр.","Строй","Відображення","Центи","Герци",
        "Хромат.","Гітара","Бас","Укулеле","Скрипка","Віолон.","К.Бас","Акорд.","Саксоф.","Піаніно","Арфа","Банджо","Мандол.","Флейта","Труба","Клар.","Тромб.","Гуслі","Кобза","Бандура","Чутливість","Низька","Середня","Висока","Макс.","Октава","Алгоритм","Шкала","Шкала 1","Шкала 2","Шкала 3","Стрілка стрибає? Виберіть середній або низький рівень чутливості або перейдіть на інший алгоритм","Авто","Фіксація","5¢ всі","Увімк","Без","Метроном","Темп","Розмір","Наші додатки","Відкрити в Google Play","Список додатків поки порожній")
    AppLanguage.DE -> Strings("Einst.","Referenz A4","Standard","Sprache","Thema","Dunkel","Hell","Fertig","Leben, Lachen, Lieben","Sait.","Stimmung","Anzeige","Cent","Hertz",
        "Chromat.","Gitarre","Bass","Ukulele","Geige","Cello","K.Bass","Akkord.","Saxoph.","Klavier","Harfe","Banjo","Mandol.","Flöte","Trompet.","Klarin.","Posaune","Gusli","Kobza","Bandura","Empfindlichk.","Niedrig","Mittel","Hoch","Max","Oktave","Algorithmus","Skala","Skala 1","Skala 2","Skala 3","Zeiger springt? Wählen Sie mittlere oder niedrige Empfindlichkeit oder einen anderen Algorithmus","Auto","Fixierung","5¢ alle","Ein","Aus","Metronom","Tempo","Takt","Unsere Apps","In Google Play öffnen","Die App-Liste ist noch leer")
    AppLanguage.FR -> Strings("Réglages","Référence A4","standard","Langue","Thème","Sombre","Clair","Terminé","Vivre, Rire, Aimer","cor.","Accord.","Affichage","Cents","Hertz",
        "Chromat.","Guitare","Basse","Ukulélé","Violon","Violon.","C.Basse","Accord.","Saxoph.","Piano","Harpe","Banjo","Mandol.","Flûte","Trompet.","Clarin.","Trombon.","Gousli","Kobza","Bandoura","Sensibilité","Basse","Moyenne","Haute","Max","Octave","Algorithme","Cadran","Cadran 1","Cadran 2","Cadran 3","Aiguille instable ? Choisissez une sensibilité moyenne ou basse ou changez d\"algorithme","Auto","Fixation","5¢ tous","Oui","Non","Métronome","Tempo","Mesure","Nos applications","Ouvrir dans Google Play","La liste des applications est encore vide")
    AppLanguage.ES -> Strings("Ajustes","Referencia A4","estándar","Idioma","Tema","Oscuro","Claro","Listo","Vivir, Reír, Amar","cuer.","Afinación","Pantalla","Cents","Hertz",
        "Cromat.","Guitarra","Bajo","Ukulele","Violín","Chelo","C.Bajo","Acordeón","Saxofón","Piano","Arpa","Banjo","Mandol.","Flauta","Trompeta","Clarin.","Trombón","Gusli","Kobza","Bandura","Sensibilidad","Baja","Media","Alta","Máx.","Octava","Algoritmo","Escala","Escala 1","Escala 2","Escala 3","¿La aguja salta? Elija sensibilidad media o baja o cambie de algoritmo","Auto","Fijación","5¢ todas","Sí","No","Metrónomo","Tempo","Compás","Nuestras apps","Abrir en Google Play","La lista de aplicaciones aún está vacía")
    AppLanguage.PT -> Strings("Config.","Referência A4","padrão","Idioma","Tema","Escuro","Claro","Pronto","Viver, Rir, Amar","cor.","Afinação","Exibição","Cents","Hertz",
        "Cromat.","Guitarra","Baixo","Ukulele","Violino","Violon.","C.Baixo","Acordeão","Saxofone","Piano","Harpa","Banjo","Mandol.","Flauta","Trompete","Clarin.","Trombone","Gusli","Kobza","Bandura","Sensibilidade","Baixa","Média","Alta","Máx.","Oitava","Algoritmo","Escala","Escala 1","Escala 2","Escala 3","Agulha pulando? Escolha sensibilidade média ou baixa ou mude de algoritmo","Auto","Fixação","5¢ todas","Sim","Não","Metrônomo","Tempo","Compasso","Nossos apps","Abrir no Google Play","A lista de aplicativos ainda está vazia")
    AppLanguage.PL -> Strings("Ustaw.","Wzorzec A4","standard","Język","Motyw","Ciemny","Jasny","Gotowe","Żyj, Śmiej się, Kochaj","str.","Strój","Wyświetl.","Centy","Herce",
        "Chromat.","Gitara","Bas","Ukulele","Skrzypce","Wiolonc.","K.Bas","Akordeon","Saksofon","Pianino","Harfa","Banjo","Mandol.","Flet","Trąbka","Klarne.","Puzon","Gusli","Kobza","Bandura","Czułość","Niska","Średnia","Wysoka","Maks.","Oktawa","Algorytm","Skala","Skala 1","Skala 2","Skala 3","Wskazówka skacze? Wybierz średnią lub niską czułość albo zmień algorytm","Auto","Blokada","5¢ wsz.","Wł","Bez","Metronom","Tempo","Metrum","Nasze aplikacje","Otwórz w Google Play","Lista aplikacji jest na razie pusta")
    AppLanguage.CS -> Strings("Nastav.","Reference A4","standard","Jazyk","Téma","Tmavé","Světlé","Hotovo","Žijte, Smějte se, Milujte","str.","Ladění","Zobrazení","Centy","Hertz",
        "Chromat.","Kytara","Baskyt.","Ukulele","Housle","Violonc.","K.Basa","Akordeon","Saxofon","Klavír","Harfa","Banjo","Mandol.","Flétna","Trubka","Klarin.","Pozoun","Gusli","Kobza","Bandura","Citlivost","Nízká","Střední","Vysoká","Max.","Oktáva","Algoritmus","Stupnice","Stupnice 1","Stupnice 2","Stupnice 3","Ručička skáče? Zvolte střední nebo nízkou citlivost nebo přepněte algoritmus","Auto","Fixace","5¢ vše","Zap","Bez","Metronom","Tempo","Takt","Naše aplikace","Otevřít v Google Play","Seznam aplikací je zatím prázdný")
    AppLanguage.AR -> Strings("إعدادات","مرجع A4","قياسي","اللغة","المظهر","داكن","فاتح","تم","عش، اضحك، أحبّ","وتر","ضبط","العرض","سنت","هرتز",
        "كروماتي","جيتار","باس","يوكيليلي","كمان","تشيلو","كمان كبير","أكورديون","ساكسفون","بيانو","قيثارة","بانجو","ماندولين","ناي","ترومبيت","كلارينيت","ترومبون","غوسلي","كوبزا","باندورا","الحساسية","منخفضة","متوسطة","عالية","قصوى","أوكتاف","خوارزمية","المقياس","المقياس 1","المقياس 2","المقياس 3","المؤشر يقفز؟ اختر حساسية متوسطة أو منخفضة أو غيّر الخوارزمية","تلقائي","تثبيت","5¢ الكل","تشغيل","بدون","مترونوم","الإيقاع","الميزان","تطبيقاتنا","فتح في Google Play","قائمة التطبيقات فارغة حالياً")
    AppLanguage.ZH -> Strings("设置","参考音 A4","标准","语言","主题","深色","浅色","完成","生活，欢笑，爱","弦","调弦","显示","音分","赫兹",
        "半音阶","吉他","贝斯","尤克里里","小提琴","大提琴","低音提琴","手风琴","萨克斯","钢琴","竖琴","班卓琴","曼陀林","长笛","小号","单簧管","长号","古斯利","科布扎","班杜拉","灵敏度","低","中","高","最高","八度","算法","刻度","刻度 1","刻度 2","刻度 3","指针跳动？选择中或低灵敏度或切换其他算法","自动","锁定","5¢ 全部","开","关","节拍器","速度","拍号","我们的应用","在 Google Play 中打开","应用列表暂时为空")
    AppLanguage.JA -> Strings("設定","基準音 A4","標準","言語","テーマ","ダーク","ライト","完了","生きて、笑って、愛して","弦","チューニング","表示","セント","ヘルツ",
        "半音階","ギター","ベース","ウクレレ","バイオリン","チェロ","コントラバス","アコーディオン","サックス","ピアノ","ハープ","バンジョー","マンドリン","フルート","トランペット","クラリネット","トロンボーン","グースリ","コブザ","バンドゥーラ","感度","低","中","高","最大","オクターブ","アルゴリズム","スケール","スケール 1","スケール 2","スケール 3","針が揺れる？感度を中または低にするか別のアルゴリズムに切り替えてください","自動","固定","5¢ 全","オン","無","メトロノーム","テンポ","拍子","私たちのアプリ","Google Play で開く","アプリのリストはまだ空です")
    AppLanguage.IT -> Strings("Impost.","Riferim. A4","standard","Lingua","Tema","Scuro","Chiaro","Fatto","Vivi, Ridi, Ama","cord.","Accordatura","Visualiz.","Cent","Hertz",
        "Cromat.","Chitarra","Basso","Ukulele","Violino","Violon.","C.Basso","Fisarm.","Sassofono","Pianoforte","Arpa","Banjo","Mandol.","Flauto","Tromba","Clarin.","Trombone","Gusli","Kobza","Bandura","Sensibilità","Bassa","Media","Alta","Max","Ottava","Algoritmo","Scala","Scala 1","Scala 2","Scala 3","L\"ago salta? Scegli sensibilità media o bassa o cambia algoritmo","Auto","Fissaggio","5¢ tutte","Sì","No","Metronomo","Tempo","Battuta","Le nostre app","Apri su Google Play","L’elenco delle app è ancora vuoto")
    AppLanguage.EL -> Strings("Ρυθμίσ.","Αναφορά A4","πρότυπο","Γλώσσα","Θέμα","Σκοτεινό","Φωτεινό","Τέλος","Ζεις, Γελάς, Αγαπάς","χορδ.","Κούρδισμα","Εμφάνιση","Cents","Hertz",
        "Χρωματ.","Κιθάρα","Μπάσο","Ουκουλέλε","Βιολί","Τσέλο","Κοντραμπ.","Ακορντεόν","Σαξόφωνο","Πιάνο","Άρπα","Μπάντζο","Μαντολ.","Φλάουτο","Τρομπέτα","Κλαρίν.","Τρομπόνι","Γκούσλι","Κόμπζα","Μπαντούρα","Ευαισθησία","Χαμηλή","Μέτρια","Υψηλή","Μέγ.","Οκτάβα","Αλγόριθμος","Κλίμακα","Κλίμακα 1","Κλίμακα 2","Κλίμακα 3","Πηδάει η βελόνα; Επιλέξτε μέτρια ή χαμηλή ευαισθησία ή αλλάξτε αλγόριθμο","Αυτό","Σταθερ.","5¢ όλες","Ναι","Όχι","Μετρονόμος","Ρυθμός","Μέτρο","Οι εφαρμογές μας","Άνοιγμα στο Google Play","Η λίστα εφαρμογών είναι ακόμη κενή")
    AppLanguage.NO -> Strings("Innstill.","Referanse A4","standard","Språk","Tema","Mørk","Lys","Ferdig","Lev, Latter, Kjærlighet","str.","Stemming","Visning","Cent","Hertz",
        "Kromat.","Gitar","Bass","Ukulele","Fiolin","Cello","Kontrabass","Trekkspill","Saksofon","Piano","Harpe","Banjo","Mandol.","Fløyte","Trompet","Klarinett","Trombone","Gusli","Kobza","Bandura","Sensitivitet","Lav","Middels","Høy","Maks.","Oktav","Algoritme","Skala","Skala 1","Skala 2","Skala 3","Hopper nålen? Velg middels eller lav følsomhet eller bytt algoritme","Auto","Lås","5¢ alle","På","Av","Metronom","Tempo","Takt","Våre apper","Åpne i Google Play","Applisten er tom foreløpig")
    AppLanguage.SV -> Strings("Inställn.","Referens A4","standard","Språk","Tema","Mörkt","Ljust","Klar","Lev, Skratta, Älska","str.","Stämning","Visning","Cent","Hertz",
        "Kromat.","Gitarr","Bas","Ukulele","Violin","Cello","Kontrabas","Dragspel","Saxofon","Piano","Harpa","Banjo","Mandol.","Flöjt","Trumpet","Klarinett","Trombon","Gusli","Kobza","Bandura","Känslighet","Låg","Medel","Hög","Max","Oktav","Algoritm","Skala","Skala 1","Skala 2","Skala 3","Hoppar nålen? Välj medel eller låg känslighet eller byt algoritm","Auto","Lås","5¢ alla","På","Av","Metronom","Tempo","Takt","Våra appar","Öppna i Google Play","Applistan är tom än så länge")
    AppLanguage.RO -> Strings("Setări","Referință A4","standard","Limbă","Temă","Întunecat","Luminos","Gata","Trăiește, Râzi, Iubește","cord.","Acordaj","Afișare","Cenți","Hertz",
        "Cromat.","Chitară","Bas","Ukulele","Vioară","Violoncel","Contrabas","Acordeon","Saxofon","Pian","Harpă","Banjo","Mandol.","Flaut","Trompetă","Clarinet","Trombon","Gusli","Kobza","Bandura","Sensibilitate","Joasă","Medie","Înaltă","Max.","Octava","Algoritm","Scală","Scală 1","Scală 2","Scală 3","Acul sare? Alegeți sensibilitate medie sau joasă sau schimbați algoritmul","Auto","Fixare","5¢ toate","Pornit","Fără","Metronom","Tempo","Măsură","Aplicațiile noastre","Deschide în Google Play","Lista de aplicații este încă goală")
    AppLanguage.HI -> Strings("सेटिंग्स","संदर्भ A4","मानक","भाषा","थीम","डार्क","लाइट","ठीक है","जियो, हँसो, प्यार करो","तार","ट्यूनिंग","प्रदर्शन","सेंट","हर्ट्ज",
        "क्रोमैट.","गिटार","बास","यूकुलेले","वायलिन","चेलो","डबल बास","अकॉर्डियन","सैक्सोफोन","पियानो","हार्प","बैंजो","मैंडोलिन","बाँसुरी","तुरही","क्लैरिनेट","ट्रॉम्बोन","गुस्ली","कोब्ज़ा","बंदुरा","संवेदनशीलता","कम","मध्यम","उच्च","अधिकतम","सप्तक","एल्गोरिदम","स्केल","स्केल 1","स्केल 2","स्केल 3","सुई कूद रही है? मध्यम या कम संवेदनशीलता चुनें या दूसरा एल्गोरिदम आज़माएं","स्वतः","फिक्स","5¢ सभी","चालू","बंद","मेट्रोनोम","गति","ताल","हमारे ऐप्स","Google Play में खोलें","ऐप्स की सूची अभी खाली है")
    AppLanguage.TR -> Strings("Ayarlar","Referans A4","standart","Dil","Tema","Koyu","Açık","Tamam","Yaşa, Gül, Sev","tel","Akort","Görüntüleme","Sent","Hertz",
        "Kromat.","Gitar","Bas","Ukulele","Keman","Viyolonsel","Kontrbas","Akordeon","Saksofon","Piyano","Arp","Banjo","Mandol.","Flüt","Trompet","Klarnet","Trombon","Gusli","Kobza","Bandura","Hassasiyet","Düşük","Orta","Yüksek","Maks.","Oktav","Algoritma","Kadran","Kadran 1","Kadran 2","Kadran 3","İğne zıplıyor mu? Orta veya düşük hassasiyet seçin veya başka algoritmaya geçin","Oto","Sabit","5¢ tüm","Açık","Yok","Metronom","Tempo","Ölçü","Uygulamalarımız","Google Play’de aç","Uygulama listesi şimdilik boş")
    AppLanguage.ID -> Strings("Pengatur.","Referensi A4","standar","Bahasa","Tema","Gelap","Terang","Selesai","Hidup, Tertawa, Cinta","senar","Penalaan","Tampilan","Sen","Hertz",
        "Kromat.","Gitar","Bass","Ukulele","Biola","Cello","Kontrabas","Akordeon","Saksofon","Piano","Harpa","Banjo","Mandol.","Seruling","Terompet","Klarinet","Trombon","Gusli","Kobza","Bandura","Sensitivitas","Rendah","Sedang","Tinggi","Maks.","Oktaf","Algoritma","Skala","Skala 1","Skala 2","Skala 3","Jarum melompat? Pilih sensitivitas sedang atau rendah atau ganti algoritma","Otomatis","Kunci","5¢ semua","Aktif","Mati","Metronom","Tempo","Birama","Aplikasi kami","Buka di Google Play","Daftar aplikasi masih kosong")
}

// ───────────────────────────────────────────────
// Модели данных
// ───────────────────────────────────────────────

data class InstrumentString(val note: String, val octave: Int)
private fun s(note: String, oct: Int) = InstrumentString(note, oct)

data class Tuning(
    val id: String, val name: String, val category: String,
    val forStringCounts: Set<Int>,
    val stringsByCount: Map<Int, List<InstrumentString>>
)

// ═══════════════════════════════════════════════
// СТРОИ ГИТАРЫ
// ═══════════════════════════════════════════════

val GUITAR_TUNINGS = listOf(
    Tuning("std_e","Standard E","Standard", setOf(6,7,8), mapOf(6 to listOf(s("E",2),s("A",2),s("D",3),s("G",3),s("B",3),s("E",4)), 7 to listOf(s("B",1),s("E",2),s("A",2),s("D",3),s("G",3),s("B",3),s("E",4)), 8 to listOf(s("F#",1),s("B",1),s("E",2),s("A",2),s("D",3),s("G",3),s("B",3),s("E",4)))),
    Tuning("drop_d","Drop D","Drop", setOf(6,7,8), mapOf(6 to listOf(s("D",2),s("A",2),s("D",3),s("G",3),s("B",3),s("E",4)), 7 to listOf(s("A",1),s("D",2),s("A",2),s("D",3),s("G",3),s("B",3),s("E",4)), 8 to listOf(s("E",1),s("A",1),s("D",2),s("A",2),s("D",3),s("G",3),s("B",3),s("E",4)))),
    Tuning("drop_c","Drop C","Drop", setOf(6,7,8), mapOf(6 to listOf(s("C",2),s("G",2),s("C",3),s("F",3),s("A",3),s("D",4)), 7 to listOf(s("G",1),s("C",2),s("G",2),s("C",3),s("F",3),s("A",3),s("D",4)), 8 to listOf(s("D",1),s("G",1),s("C",2),s("G",2),s("C",3),s("F",3),s("A",3),s("D",4)))),
    Tuning("drop_b","Drop B","Drop", setOf(6,7,8), mapOf(6 to listOf(s("B",1),s("F#",2),s("B",2),s("E",3),s("G#",3),s("C#",4)), 7 to listOf(s("F#",1),s("B",1),s("F#",2),s("B",2),s("E",3),s("G#",3),s("C#",4)), 8 to listOf(s("C#",1),s("F#",1),s("B",1),s("F#",2),s("B",2),s("E",3),s("G#",3),s("C#",4)))),
    Tuning("drop_a","Drop A","Drop", setOf(6,7,8), mapOf(6 to listOf(s("A",1),s("E",2),s("A",2),s("D",3),s("F#",3),s("B",3)), 7 to listOf(s("E",1),s("A",1),s("E",2),s("A",2),s("D",3),s("F#",3),s("B",3)), 8 to listOf(s("B",0),s("E",1),s("A",1),s("E",2),s("A",2),s("D",3),s("F#",3),s("B",3)))),
    Tuning("drop_g","Drop G","Drop", setOf(7,8), mapOf(7 to listOf(s("G",1),s("D",2),s("A",2),s("D",3),s("G",3),s("B",3),s("E",4)), 8 to listOf(s("D",1),s("G",1),s("D",2),s("A",2),s("D",3),s("G",3),s("B",3),s("E",4)))),
    Tuning("eb","Eb (½ down)","Flat", setOf(6,7,8), mapOf(6 to listOf(s("Eb",2),s("Ab",2),s("Db",3),s("Gb",3),s("Bb",3),s("Eb",4)), 7 to listOf(s("Bb",1),s("Eb",2),s("Ab",2),s("Db",3),s("Gb",3),s("Bb",3),s("Eb",4)), 8 to listOf(s("F",1),s("Bb",1),s("Eb",2),s("Ab",2),s("Db",3),s("Gb",3),s("Bb",3),s("Eb",4)))),
    Tuning("d_std","D Standard","Flat", setOf(6,7,8), mapOf(6 to listOf(s("D",2),s("G",2),s("C",3),s("F",3),s("A",3),s("D",4)), 7 to listOf(s("A",1),s("D",2),s("G",2),s("C",3),s("F",3),s("A",3),s("D",4)), 8 to listOf(s("E",1),s("A",1),s("D",2),s("G",2),s("C",3),s("F",3),s("A",3),s("D",4)))),
    Tuning("c_std","C Standard","Flat", setOf(6,7,8), mapOf(6 to listOf(s("C",2),s("F",2),s("Bb",2),s("Eb",3),s("G",3),s("C",4)), 7 to listOf(s("G",1),s("C",2),s("F",2),s("Bb",2),s("Eb",3),s("G",3),s("C",4)), 8 to listOf(s("D",1),s("G",1),s("C",2),s("F",2),s("Bb",2),s("Eb",3),s("G",3),s("C",4)))),
    Tuning("b_std","B Standard","Flat", setOf(6,7,8), mapOf(6 to listOf(s("B",1),s("E",2),s("A",2),s("D",3),s("F#",3),s("B",3)), 7 to listOf(s("F#",1),s("B",1),s("E",2),s("A",2),s("D",3),s("F#",3),s("B",3)), 8 to listOf(s("C#",1),s("F#",1),s("B",1),s("E",2),s("A",2),s("D",3),s("F#",3),s("B",3)))),
    Tuning("a_std","A Standard","Flat", setOf(6,7,8), mapOf(6 to listOf(s("A",1),s("D",2),s("G",2),s("C",3),s("E",3),s("A",3)), 7 to listOf(s("E",1),s("A",1),s("D",2),s("G",2),s("C",3),s("E",3),s("A",3)), 8 to listOf(s("B",0),s("E",1),s("A",1),s("D",2),s("G",2),s("C",3),s("E",3),s("A",3)))),
    Tuning("open_e","Open E","Open", setOf(6,7,8), mapOf(6 to listOf(s("E",2),s("B",2),s("E",3),s("G#",3),s("B",3),s("E",4)), 7 to listOf(s("B",1),s("E",2),s("B",2),s("E",3),s("G#",3),s("B",3),s("E",4)), 8 to listOf(s("F#",1),s("B",1),s("E",2),s("B",2),s("E",3),s("G#",3),s("B",3),s("E",4)))),
    Tuning("open_d","Open D","Open", setOf(6,7,8), mapOf(6 to listOf(s("D",2),s("A",2),s("D",3),s("F#",3),s("A",3),s("D",4)), 7 to listOf(s("A",1),s("D",2),s("A",2),s("D",3),s("F#",3),s("A",3),s("D",4)), 8 to listOf(s("E",1),s("A",1),s("D",2),s("A",2),s("D",3),s("F#",3),s("A",3),s("D",4)))),
    Tuning("open_g","Open G","Open", setOf(6,7,8), mapOf(6 to listOf(s("D",2),s("G",2),s("D",3),s("G",3),s("B",3),s("D",4)), 7 to listOf(s("G",1),s("D",2),s("G",2),s("D",3),s("G",3),s("B",3),s("D",4)), 8 to listOf(s("D",1),s("G",1),s("D",2),s("G",2),s("D",3),s("G",3),s("B",3),s("D",4)))),
    Tuning("open_a","Open A","Open", setOf(6,7,8), mapOf(6 to listOf(s("E",2),s("A",2),s("E",3),s("A",3),s("C#",4),s("E",4)), 7 to listOf(s("A",1),s("E",2),s("A",2),s("E",3),s("A",3),s("C#",4),s("E",4)), 8 to listOf(s("E",1),s("A",1),s("E",2),s("A",2),s("E",3),s("A",3),s("C#",4),s("E",4)))),
    Tuning("open_c","Open C","Open", setOf(6,7,8), mapOf(6 to listOf(s("C",2),s("G",2),s("C",3),s("G",3),s("C",4),s("E",4)), 7 to listOf(s("G",1),s("C",2),s("G",2),s("C",3),s("G",3),s("C",4),s("E",4)), 8 to listOf(s("C",1),s("G",1),s("C",2),s("G",2),s("C",3),s("G",3),s("C",4),s("E",4)))),
    Tuning("dadgad","DADGAD","Alternative", setOf(6,7,8), mapOf(6 to listOf(s("D",2),s("A",2),s("D",3),s("G",3),s("A",3),s("D",4)), 7 to listOf(s("A",1),s("D",2),s("A",2),s("D",3),s("G",3),s("A",3),s("D",4)), 8 to listOf(s("E",1),s("A",1),s("D",2),s("A",2),s("D",3),s("G",3),s("A",3),s("D",4)))),
    Tuning("double_drop_d","Double Drop D","Alternative", setOf(6,7,8), mapOf(6 to listOf(s("D",2),s("A",2),s("D",3),s("G",3),s("B",3),s("D",4)), 7 to listOf(s("A",1),s("D",2),s("A",2),s("D",3),s("G",3),s("B",3),s("D",4)), 8 to listOf(s("E",1),s("A",1),s("D",2),s("A",2),s("D",3),s("G",3),s("B",3),s("D",4)))),
    Tuning("all_4ths","All 4ths","Alternative", setOf(6,7,8), mapOf(6 to listOf(s("E",2),s("A",2),s("D",3),s("G",3),s("C",4),s("F",4)), 7 to listOf(s("B",1),s("E",2),s("A",2),s("D",3),s("G",3),s("C",4),s("F",4)), 8 to listOf(s("F#",1),s("B",1),s("E",2),s("A",2),s("D",3),s("G",3),s("C",4),s("F",4)))),
    Tuning("russian_7","Russian 7-str","Russian", setOf(7), mapOf(7 to listOf(s("D",2),s("G",2),s("B",2),s("D",3),s("G",3),s("B",3),s("D",4)))),
    Tuning("russian_open_g","Russian Open G","Russian", setOf(7), mapOf(7 to listOf(s("G",2),s("B",2),s("D",3),s("G",3),s("B",3),s("D",4),s("G",4))))
)
val GUITAR_CATEGORIES = GUITAR_TUNINGS.map { it.category }.distinct()

// ═══════════════════════════════════════════════
// СТРОИ БАСА
// ═══════════════════════════════════════════════

val BASS_TUNINGS = listOf(
    Tuning("b_std_e","Standard E","Standard", setOf(4,5,6), mapOf(4 to listOf(s("E",1),s("A",1),s("D",2),s("G",2)), 5 to listOf(s("B",0),s("E",1),s("A",1),s("D",2),s("G",2)), 6 to listOf(s("B",0),s("E",1),s("A",1),s("D",2),s("G",2),s("C",3)))),
    Tuning("b_drop_d","Drop D","Drop", setOf(4,5,6), mapOf(4 to listOf(s("D",1),s("A",1),s("D",2),s("G",2)), 5 to listOf(s("A",0),s("D",1),s("A",1),s("D",2),s("G",2)), 6 to listOf(s("A",0),s("D",1),s("A",1),s("D",2),s("G",2),s("C",3)))),
    Tuning("b_drop_c","Drop C","Drop", setOf(4,5,6), mapOf(4 to listOf(s("C",1),s("G",1),s("C",2),s("F",2)), 5 to listOf(s("G",0),s("C",1),s("G",1),s("C",2),s("F",2)), 6 to listOf(s("G",0),s("C",1),s("G",1),s("C",2),s("F",2),s("Bb",2)))),
    Tuning("b_drop_b","Drop B","Drop", setOf(4,5,6), mapOf(4 to listOf(s("B",0),s("F#",1),s("B",1),s("E",2)), 5 to listOf(s("F#",0),s("B",0),s("F#",1),s("B",1),s("E",2)), 6 to listOf(s("F#",0),s("B",0),s("F#",1),s("B",1),s("E",2),s("A",2)))),
    Tuning("b_eb","Eb (½ down)","Flat", setOf(4,5,6), mapOf(4 to listOf(s("Eb",1),s("Ab",1),s("Db",2),s("Gb",2)), 5 to listOf(s("Bb",0),s("Eb",1),s("Ab",1),s("Db",2),s("Gb",2)), 6 to listOf(s("Bb",0),s("Eb",1),s("Ab",1),s("Db",2),s("Gb",2),s("B",2)))),
    Tuning("b_d_std","D Standard","Flat", setOf(4,5,6), mapOf(4 to listOf(s("D",1),s("G",1),s("C",2),s("F",2)), 5 to listOf(s("A",0),s("D",1),s("G",1),s("C",2),s("F",2)), 6 to listOf(s("A",0),s("D",1),s("G",1),s("C",2),s("F",2),s("Bb",2)))),
    Tuning("b_c_std","C Standard","Flat", setOf(4,5,6), mapOf(4 to listOf(s("C",1),s("F",1),s("Bb",1),s("Eb",2)), 5 to listOf(s("G",0),s("C",1),s("F",1),s("Bb",1),s("Eb",2)), 6 to listOf(s("G",0),s("C",1),s("F",1),s("Bb",1),s("Eb",2),s("Ab",2)))),
    Tuning("b_b_std","B Standard","Flat", setOf(4,5,6), mapOf(4 to listOf(s("B",0),s("E",1),s("A",1),s("D",2)), 5 to listOf(s("F#",0),s("B",0),s("E",1),s("A",1),s("D",2)), 6 to listOf(s("F#",0),s("B",0),s("E",1),s("A",1),s("D",2),s("G",2)))),
    Tuning("b_open_d","Open D","Open", setOf(4,5,6), mapOf(4 to listOf(s("D",1),s("A",1),s("D",2),s("F#",2)), 5 to listOf(s("A",0),s("D",1),s("A",1),s("D",2),s("F#",2)), 6 to listOf(s("A",0),s("D",1),s("A",1),s("D",2),s("F#",2),s("A",2)))),
    Tuning("b_open_g","Open G","Open", setOf(4,5,6), mapOf(4 to listOf(s("D",1),s("G",1),s("D",2),s("G",2)), 5 to listOf(s("G",0),s("D",1),s("G",1),s("D",2),s("G",2)), 6 to listOf(s("G",0),s("D",1),s("G",1),s("D",2),s("G",2),s("B",2))))
)
val BASS_CATEGORIES = BASS_TUNINGS.map { it.category }.distinct()

// ═══════════════════════════════════════════════
// НАРОДНЫЕ ИНСТРУМЕНТЫ
// ═══════════════════════════════════════════════

fun makeGusliStrings(count: Int) = (0 until count).map { i -> s(listOf("C","D","E","F","G","A","B")[i%7], 3+i/7) }
fun makeKobzaStrings(count: Int) = listOf("C","D","E","F","G","A","B","C","D","E","F","G","A","B","C","D","E","F","G","A").take(count).mapIndexed { i,n -> s(n, if(i<7) 2 else if(i<14) 3 else 4) }
fun makeBanduraStrings(count: Int) = (0 until count).map { i -> s(listOf("C","D","E","F","G","A","B")[i%7], 1+i/7) }

val GUSLI_OPTIONS   = listOf(7, 11, 15, 22)
val KOBZA_OPTIONS   = listOf(8, 12, 20)
val BANDURA_OPTIONS = listOf(12, 21, 31, 55)

// ═══════════════════════════════════════════════
// ПИАНИНО — клавиши по октавам
// ═══════════════════════════════════════════════

val PIANO_OCTAVE_RANGE = listOf(0, 1, 2, 3, 4, 5, 6, 7)
val PIANO_NOTES = listOf("C","C#","D","D#","E","F","F#","G","G#","A","A#","B")

/** Допустимые октавы для каждого инструмента с октавным селектором */
val OCTAVE_RANGES = mapOf(
    "piano"     to (0..7),
    "accordion" to (2..5),
    "saxophone" to (3..5),
    "flute"     to (4..7),
    "trumpet"   to (3..5),
    "clarinet"  to (3..6),
    "trombone"  to (1..4)
)

/** Инструмент использует селектор октав? */
fun hasOctaveSelector(key: String) = key in OCTAVE_RANGES

/** Дефолтная октава для инструмента */
fun defaultOctave(key: String) = when (key) {
    "piano"     -> 4
    "accordion" -> 3
    "saxophone" -> 4  // Alto default
    "flute"     -> 5  // Concert default
    "trumpet"   -> 4  // Bb default
    "clarinet"  -> 4  // Soprano default
    "trombone"  -> 2  // Tenor default
    else        -> 4
}

// ═══════════════════════════════════════════════
// ВАРИАНТЫ ИНСТРУМЕНТОВ (количество струн/клавиш/тип)
// ═══════════════════════════════════════════════

data class InstrumentVariant(val label: String, val strings: List<InstrumentString>)

// Укулеле
val UKULELE_VARIANTS = mapOf(
    4 to listOf(s("G",4),s("C",4),s("E",4),s("A",4)),
    6 to listOf(s("G",3),s("G",4),s("C",3),s("C",4),s("E",4),s("A",4)),
    8 to listOf(s("G",3),s("G",4),s("C",3),s("C",4),s("E",3),s("E",4),s("A",3),s("A",4))
)
val UKULELE_OPTIONS = listOf(4, 6, 8)

// Скрипка
val VIOLIN_VARIANTS = mapOf(
    4 to listOf(s("G",3),s("D",4),s("A",4),s("E",5)),
    5 to listOf(s("C",3),s("G",3),s("D",4),s("A",4),s("E",5))
)
val VIOLIN_OPTIONS = listOf(4, 5)

// Виолончель
val CELLO_VARIANTS = mapOf(
    4 to listOf(s("C",2),s("G",2),s("D",3),s("A",3)),
    5 to listOf(s("C",2),s("G",2),s("D",3),s("A",3),s("E",4))
)
val CELLO_OPTIONS = listOf(4, 5)

// Контрабас
val CONTRABASS_VARIANTS = mapOf(
    4 to listOf(s("E",1),s("A",1),s("D",2),s("G",2)),
    5 to listOf(s("B",0),s("E",1),s("A",1),s("D",2),s("G",2))
)
val CONTRABASS_OPTIONS = listOf(4, 5)

// Банджо
val BANJO_VARIANTS = mapOf(
    4 to listOf(s("D",3),s("G",3),s("B",3),s("D",4)),
    5 to listOf(s("D",3),s("G",3),s("B",3),s("D",4),s("G",4)),
    6 to listOf(s("E",2),s("D",3),s("G",3),s("B",3),s("D",4),s("G",4))
)
val BANJO_OPTIONS = listOf(4, 5, 6)

// Мандолин
val MANDOLIN_VARIANTS = mapOf(
    4 to listOf(s("G",3),s("D",4),s("A",4),s("E",5)),
    5 to listOf(s("C",3),s("G",3),s("D",4),s("A",4),s("E",5)),
    8 to listOf(s("G",3),s("G",3),s("D",4),s("D",4),s("A",4),s("A",4),s("E",5),s("E",5))
)
val MANDOLIN_OPTIONS = listOf(4, 5, 8)

// Арфа
val HARP_OPTIONS = listOf(15, 22, 27, 34, 40, 47)

fun makeHarpStrings(count: Int): List<InstrumentString> {
    // Концертная арфа строится от C1 вверх, по диатонике C D E F G A B
    val notes = listOf("C","D","E","F","G","A","B")
    return (0 until count).map { i -> s(notes[i % 7], 1 + i / 7) }
}

// Пианино — варианты по числу клавиш
val PIANO_KEY_OPTIONS = listOf(25, 49, 61, 76, 88)

/** Диапазон октав для пианино в зависимости от числа клавиш */
fun pianoOctaveRange(keys: Int) = when (keys) {
    25  -> (3..5)
    49  -> (2..6)
    61  -> (1..6)
    76  -> (0..7)
    88  -> (0..7)
    else -> (0..7)
}

// Саксофон — типы
data class SaxType(val id: String, val label: String, val octaves: IntRange)
val SAX_TYPES = listOf(
    SaxType("soprano",  "Soprano",  4..6),
    SaxType("alto",     "Alto",     3..5),
    SaxType("tenor",    "Tenor",    2..4),
    SaxType("baritone", "Baritone", 1..3)
)

// Кларнет — типы
data class ClarinetType(val id: String, val label: String, val octaves: IntRange)
val CLARINET_TYPES = listOf(
    ClarinetType("soprano", "Soprano (Bb)", 3..6),
    ClarinetType("alto",    "Alto (Eb)",    2..5),
    ClarinetType("bass",    "Bass (Bb)",    1..4)
)

// Труба — типы
data class TrumpetType(val id: String, val label: String, val octaves: IntRange)
val TRUMPET_TYPES = listOf(
    TrumpetType("bb",      "Bb",      3..5),
    TrumpetType("c",       "C",       3..5),
    TrumpetType("piccolo", "Piccolo", 4..6)
)

// Тромбон — типы
data class TromboneType(val id: String, val label: String, val octaves: IntRange)
val TROMBONE_TYPES = listOf(
    TromboneType("tenor", "Tenor",  1..4),
    TromboneType("bass",  "Bass",   0..3),
    TromboneType("alto",  "Alto",   2..5)
)

// Флейта — типы
data class FluteType(val id: String, val label: String, val octaves: IntRange)
val FLUTE_TYPES = listOf(
    FluteType("concert",  "Concert",  4..7),
    FluteType("piccolo",  "Piccolo",  5..8),
    FluteType("alto",     "Alto",     3..6),
    FluteType("bass",     "Bass",     2..5)
)

/** Генерирует клавиши пианино для выбранной октавы */
fun makePianoKeys(octave: Int): List<InstrumentString> =
    PIANO_NOTES.map { note -> InstrumentString(note, octave) }

/** Генерирует все 88 клавиш стандартного пианино (A0 — C8) */
fun makeAllPianoKeys(): List<InstrumentString> {
    val keys = mutableListOf<InstrumentString>()
    // A0, A#0, B0
    keys.add(s("A", 0)); keys.add(s("A#", 0)); keys.add(s("B", 0))
    // Октавы 1-7 полные
    for (oct in 1..7) PIANO_NOTES.forEach { keys.add(s(it, oct)) }
    // C8
    keys.add(s("C", 8))
    return keys
}

// ───────────────────────────────────────────────
// Инструменты
// ───────────────────────────────────────────────

data class Instrument(val key: String, val emoji: String, val strings: List<InstrumentString>)

fun Instrument.localizedName(s: Strings) = when (key) {
    "chromatic"->""; "guitar"->s.iGuitar; "bass"->s.iBass; "ukulele"->s.iUkulele
    "violin"->s.iViolin; "cello"->s.iCello; "contrabass"->s.iContrabass
    "accordion"->s.iAccordion; "saxophone"->s.iSaxophone; "piano"->s.iPiano
    "harp"->s.iHarp; "banjo"->s.iBanjo; "mandolin"->s.iMandolin
    "flute"->s.iFlute; "trumpet"->s.iTrumpet; "clarinet"->s.iClarinet
    "trombone"->s.iTrombone; "gusli"->s.iGusli; "kobza"->s.iKobza; "bandura"->s.iBandura
    else -> key
}

val INSTRUMENTS = listOf(
    Instrument("chromatic","🎵", emptyList()),
    Instrument("guitar",   "🎸", emptyList()),
    Instrument("bass",     "🎸", emptyList()),
    Instrument("ukulele",  "🪕", listOf(s("G",4),s("C",4),s("E",4),s("A",4))),
    Instrument("violin",   "🎻", listOf(s("G",3),s("D",4),s("A",4),s("E",5))),
    Instrument("cello",    "🪕", listOf(s("C",2),s("G",2),s("D",3),s("A",3))),
    Instrument("contrabass","🎼",listOf(s("E",1),s("A",1),s("D",2),s("G",2))),
    Instrument("accordion","🪗", emptyList()),   // октава через селектор
    Instrument("saxophone","🎷", emptyList()),   // октава через селектор
    Instrument("piano",    "🎹", emptyList()),   // октава через селектор
    Instrument("harp",     "🔱", emptyList()),   // октава через селектор
    Instrument("banjo",    "🏵️",listOf(s("D",3),s("G",3),s("B",3),s("D",4),s("G",4))),
    Instrument("mandolin", "🍀", listOf(s("G",3),s("D",4),s("A",4),s("E",5))),
    Instrument("flute",    "🪈", emptyList()),   // октава через селектор
    Instrument("trumpet",  "🎺", emptyList()),   // октава через селектор
    Instrument("clarinet", "🎙️",emptyList()),   // октава через селектор
    Instrument("trombone", "📯", emptyList()),   // октава через селектор
    Instrument("gusli",    "🪆", makeGusliStrings(15)),
    Instrument("kobza",    "",   makeKobzaStrings(12)),
    Instrument("bandura",  "",   makeBanduraStrings(21))
)

// Какие инструменты сейчас ПОКАЗЫВАТЬ в выборе.
// Остальные определения выше сохранены — чтобы вернуть инструмент,
// достаточно добавить его ключ в этот список.
val VISIBLE_INSTRUMENT_KEYS = listOf("guitar", "bass")
val VISIBLE_INSTRUMENTS = INSTRUMENTS.filter { it.key in VISIBLE_INSTRUMENT_KEYS }

// ───────────────────────────────────────────────
// Activity
// ───────────────────────────────────────────────

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { TunerProTheme { TunerApp() } }
    }
}

@Composable
fun TunerApp() {
    var appTheme    by remember { mutableStateOf(AppTheme.DARK) }
    var appLanguage by remember { mutableStateOf(AppLanguage.RU) }
    val colors  = themeColors(appTheme)
    val strings = localize(appLanguage)
    Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
        TunerScreen(colors, strings, appTheme, appLanguage, { appTheme = it }, { appLanguage = it })
    }
}

// ───────────────────────────────────────────────
// Главный экран
// ───────────────────────────────────────────────

@Composable
fun TunerScreen(
    colors: ThemeColors, strings: Strings,
    appTheme: AppTheme, appLanguage: AppLanguage,
    onThemeChange: (AppTheme) -> Unit, onLanguageChange: (AppLanguage) -> Unit
) {
    val context = LocalContext.current
    var hasMicPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var referenceA4        by remember { mutableFloatStateOf(440f) }
    var showSettings       by remember { mutableStateOf(false) }
    var showMetronome      by remember { mutableStateOf(false) }
    var showMoreApps       by remember { mutableStateOf(false) }
    var selectedInstrument by remember { mutableStateOf(INSTRUMENTS.firstOrNull { it.key == "guitar" } ?: INSTRUMENTS[0]) }
    var autoMode           by remember { mutableStateOf(true) }
    var lockedString       by remember { mutableStateOf<InstrumentString?>(null) }

    // Режим отображения
    var displayMode        by remember { mutableStateOf(DisplayMode.CENTS) }
    // Чувствительность
    var sensitivityLevel   by remember { mutableStateOf(SensitivityLevel.MEDIUM) }
    // Автовыбор чувствительности (по умолчанию включён)
    var autoSensitivity    by remember { mutableStateOf(true) }
    // Режим защёлки на ноту (по умолчанию — 5¢ для всех струн)
    var snapMode           by remember { mutableStateOf(SnapMode.MIXED) }
    // Алгоритм
    var pitchAlgorithm     by remember { mutableStateOf(PitchAlgorithm.TARSOS_YIN) }
    // Стиль шкалы
    var gaugeStyle         by remember { mutableStateOf(GaugeStyle.STYLE_2) }

    var guitarStringCount    by remember { mutableIntStateOf(6) }
    var guitarCategory       by remember { mutableStateOf(GUITAR_CATEGORIES.first()) }
    var selectedGuitarTuning by remember { mutableStateOf(GUITAR_TUNINGS.first()) }
    var bassStringCount    by remember { mutableIntStateOf(4) }
    var bassCategory       by remember { mutableStateOf(BASS_CATEGORIES.first()) }
    var selectedBassTuning by remember { mutableStateOf(BASS_TUNINGS.first()) }
    var gusliCount   by remember { mutableIntStateOf(15) }
    var kobzaCount   by remember { mutableIntStateOf(12) }
    var banduraCount by remember { mutableIntStateOf(21) }
    var instrumentOctave by remember { mutableIntStateOf(4) }

    // Варианты по количеству струн
    var ukuleleCount    by remember { mutableIntStateOf(4) }
    var violinCount     by remember { mutableIntStateOf(4) }
    var celloCount      by remember { mutableIntStateOf(4) }
    var contrabassCount by remember { mutableIntStateOf(4) }
    var banjoCount      by remember { mutableIntStateOf(5) }
    var mandolinCount   by remember { mutableIntStateOf(4) }
    var harpCount       by remember { mutableIntStateOf(34) }
    var pianoKeyCount   by remember { mutableIntStateOf(88) }

    // Типы духовых
    var saxTypeIdx      by remember { mutableIntStateOf(1) }  // Alto
    var clarinetTypeIdx by remember { mutableIntStateOf(0) }  // Soprano Bb
    var trumpetTypeIdx  by remember { mutableIntStateOf(0) }  // Bb
    var tromboneTypeIdx by remember { mutableIntStateOf(0) }  // Tenor
    var fluteTypeIdx    by remember { mutableIntStateOf(0) }  // Concert // текущая октава для инструментов с селектором октав

    var frequency      by remember { mutableFloatStateOf(0f) }
    var noteName       by remember { mutableStateOf("-") }
    var noteOctave     by remember { mutableIntStateOf(0) }
    var centsDeviation by remember { mutableFloatStateOf(0f) }
    var dispatcher     by remember { mutableStateOf<AudioDispatcher?>(null) }
    // Детект «дёрганья» стрелки для подсказки о чувствительности
    var showSensitivityHint by remember { mutableStateOf(false) }
    val swingHistory = remember { mutableStateListOf<Float>() }

    val activeStrings: List<InstrumentString> = remember(
        selectedInstrument, guitarStringCount, selectedGuitarTuning,
        bassStringCount, selectedBassTuning, gusliCount, kobzaCount, banduraCount,
        instrumentOctave, ukuleleCount, violinCount, celloCount, contrabassCount,
        banjoCount, mandolinCount, harpCount, pianoKeyCount,
        saxTypeIdx, clarinetTypeIdx, trumpetTypeIdx, tromboneTypeIdx, fluteTypeIdx
    ) {
        when (selectedInstrument.key) {
            "guitar"     -> selectedGuitarTuning.stringsByCount[guitarStringCount] ?: emptyList()
            "bass"       -> selectedBassTuning.stringsByCount[bassStringCount]     ?: emptyList()
            "gusli"      -> makeGusliStrings(gusliCount)
            "kobza"      -> makeKobzaStrings(kobzaCount)
            "bandura"    -> makeBanduraStrings(banduraCount)
            "ukulele"    -> UKULELE_VARIANTS[ukuleleCount]    ?: UKULELE_VARIANTS[4]!!
            "violin"     -> VIOLIN_VARIANTS[violinCount]      ?: VIOLIN_VARIANTS[4]!!
            "cello"      -> CELLO_VARIANTS[celloCount]        ?: CELLO_VARIANTS[4]!!
            "contrabass" -> CONTRABASS_VARIANTS[contrabassCount] ?: CONTRABASS_VARIANTS[4]!!
            "banjo"      -> BANJO_VARIANTS[banjoCount]        ?: BANJO_VARIANTS[5]!!
            "mandolin"   -> MANDOLIN_VARIANTS[mandolinCount]  ?: MANDOLIN_VARIANTS[4]!!
            "harp"       -> makeHarpStrings(harpCount)
            "piano"      -> makePianoKeys(instrumentOctave)
            "accordion"  -> makePianoKeys(instrumentOctave)
            "saxophone"  -> makePianoKeys(instrumentOctave)
            "flute"      -> makePianoKeys(instrumentOctave)
            "trumpet"    -> makePianoKeys(instrumentOctave)
            "clarinet"   -> makePianoKeys(instrumentOctave)
            "trombone"   -> makePianoKeys(instrumentOctave)
            else         -> selectedInstrument.strings
        }
    }

    val smoother = remember { PitchSmoother() }

    // Чтобы аудио-колбэк всегда видел актуальные значения без пересоздания диспетчера
    val currentLocked by rememberUpdatedState(lockedString)
    val currentSens by rememberUpdatedState(sensitivityLevel)
    val currentA4 by rememberUpdatedState(referenceA4)
    val currentAuto by rememberUpdatedState(autoSensitivity)
    val currentSnap by rememberUpdatedState(snapMode)
    // Частоты струн активного инструмента — для притягивания в авто-режиме
    val currentStringHzList by rememberUpdatedState(
        activeStrings.map { noteToFrequency(it.note, it.octave, referenceA4) }
    )

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasMicPermission = it }

    DisposableEffect(hasMicPermission, pitchAlgorithm) {
        smoother.reset()
        if (hasMicPermission) {
            val d = AudioDispatcherFactory.fromDefaultMicrophone(44100, 4096, 2048)

            // Общий колбэк обработки pitch — одинаковый для обоих алгоритмов
            val handlePitch = { rawPitch: Float, probability: Float, rmsDb: Float ->
                val locked = currentLocked
                val targetHz = if (locked != null) noteToFrequency(locked.note, locked.octave, currentA4) else 0f

                val smoothed = smoother.feed(rawPitch, probability, rmsDb, currentSens, targetHz,
                    if (locked == null) currentStringHzList else emptyList(), currentSnap)
                if (smoothed != null) {
                    frequency = smoothed
                    val cents: Float
                    if (locked != null) {
                        cents = frequencyToCents(smoothed, targetHz)
                        noteName = locked.note; noteOctave = locked.octave; centsDeviation = cents
                    } else {
                        val res = getNoteOctaveAndCents(smoothed, currentA4)
                        noteName = res.note; noteOctave = res.octave; centsDeviation = res.cents
                        cents = res.cents
                    }
                    // ── Детект дёрганья + автовыбор чувствительности ──
                    swingHistory.add(cents)
                    if (swingHistory.size > 14) swingHistory.removeAt(0)
                    if (swingHistory.size >= 6) {
                        // Считаем развороты направления и общий размах
                        var reversals = 0
                        var lastDir = 0
                        for (k in 1 until swingHistory.size) {
                            val diff = swingHistory[k] - swingHistory[k-1]
                            val dir = if (diff > 1.5f) 1 else if (diff < -1.5f) -1 else 0
                            if (dir != 0 && lastDir != 0 && dir != lastDir) reversals++
                            if (dir != 0) lastDir = dir
                        }
                        val spread = swingHistory.max() - swingHistory.min()
                        val jumping = reversals >= 2 && spread > 12f
                        // Проблемная зона по частоте (3-я струна G3 ≈196, D3 ≈147)
                        val inProblemZone = smoothed in 150f..250f

                        if (currentAuto) {
                            // АВТО: подбираем чувствительность сами
                            val target = when {
                                // 3-я струна / проблемная зона + дёрганье → пониже для стабильности
                                inProblemZone && jumping -> SensitivityLevel.MEDIUM
                                // проблемная зона без дёрганья → высокая (как обычные струны)
                                inProblemZone            -> SensitivityLevel.HIGH
                                // дёргается на любой струне → на ступень ниже
                                jumping                  -> SensitivityLevel.MEDIUM
                                // стабильно → высокая
                                else                     -> SensitivityLevel.HIGH
                            }
                            if (target != sensitivityLevel) sensitivityLevel = target
                            showSensitivityHint = false  // в авто-режиме подсказка не нужна
                        } else {
                            // РУЧНОЙ: показываем подсказку при дёрганье
                            if (jumping && currentSens != SensitivityLevel.LOW) {
                                showSensitivityHint = true
                            } else if (currentSens == SensitivityLevel.LOW) {
                                showSensitivityHint = false
                            }
                        }
                    }
                }
            }

            when (pitchAlgorithm) {
                PitchAlgorithm.TARSOS_YIN -> {
                    d.addAudioProcessor(PitchProcessor(PitchProcessor.PitchEstimationAlgorithm.YIN, 44100f, 4096) { result: PitchDetectionResult, audioEvent: AudioEvent ->
                        val rmsDb = if (audioEvent.rms > 0.0) (20.0 * Math.log10(audioEvent.rms)).toFloat() else -100f
                        handlePitch(result.pitch, result.probability, rmsDb)
                    })
                }
                PitchAlgorithm.PURE_YIN -> {
                    d.addAudioProcessor(PureYinProcessor(44100f, 4096) { pitch, probability, rmsDb ->
                        handlePitch(pitch, probability, rmsDb)
                    })
                }
            }

            dispatcher = d
            Thread(d, "TarsosDSP-Audio").start()
        } else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        onDispose { dispatcher?.stop(); dispatcher = null; smoother.reset() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            TopBar(colors, strings, autoMode, { autoMode = !autoMode; if (autoMode) lockedString = null }, { showMetronome = true }, { showMoreApps = true }) { showSettings = true }
            InstrumentSelector(VISIBLE_INSTRUMENTS, selectedInstrument, colors, strings) {
                selectedInstrument = it
                lockedString = null
                if (hasOctaveSelector(it.key)) instrumentOctave = defaultOctave(it.key)
            }

            when (selectedInstrument.key) {
                "guitar" -> GuitarControls(colors, strings, guitarStringCount, { count ->
                    guitarStringCount = count
                    if (count !in selectedGuitarTuning.forStringCounts) { selectedGuitarTuning = GUITAR_TUNINGS.firstOrNull { count in it.forStringCounts } ?: GUITAR_TUNINGS.first(); guitarCategory = selectedGuitarTuning.category }
                }, guitarCategory, { guitarCategory = it }, selectedGuitarTuning, { selectedGuitarTuning = it }, guitarStringCount)
                "bass" -> BassControls(colors, strings, bassStringCount, { count ->
                    bassStringCount = count
                    if (count !in selectedBassTuning.forStringCounts) { selectedBassTuning = BASS_TUNINGS.firstOrNull { count in it.forStringCounts } ?: BASS_TUNINGS.first(); bassCategory = selectedBassTuning.category }
                }, bassCategory, { bassCategory = it }, selectedBassTuning, { selectedBassTuning = it }, bassStringCount)
                "ukulele"    -> FolkStringCountSelector(colors, strings.iUkulele,    UKULELE_OPTIONS,    ukuleleCount,    strings.stringsWord) { ukuleleCount = it }
                "violin"     -> FolkStringCountSelector(colors, strings.iViolin,     VIOLIN_OPTIONS,     violinCount,     strings.stringsWord) { violinCount = it }
                "cello"      -> FolkStringCountSelector(colors, strings.iCello,      CELLO_OPTIONS,      celloCount,      strings.stringsWord) { celloCount = it }
                "contrabass" -> FolkStringCountSelector(colors, strings.iContrabass,  CONTRABASS_OPTIONS, contrabassCount, strings.stringsWord) { contrabassCount = it }
                "banjo"      -> FolkStringCountSelector(colors, strings.iBanjo,      BANJO_OPTIONS,      banjoCount,      strings.stringsWord) { banjoCount = it }
                "mandolin"   -> FolkStringCountSelector(colors, strings.iMandolin,   MANDOLIN_OPTIONS,   mandolinCount,   strings.stringsWord) { mandolinCount = it }
                "gusli"      -> FolkStringCountSelector(colors, strings.iGusli,      GUSLI_OPTIONS,      gusliCount,      strings.stringsWord) { gusliCount   = it }
                "kobza"      -> FolkStringCountSelector(colors, strings.iKobza,      KOBZA_OPTIONS,      kobzaCount,      strings.stringsWord) { kobzaCount   = it }
                "bandura"    -> FolkStringCountSelector(colors, strings.iBandura,    BANDURA_OPTIONS,    banduraCount,    strings.stringsWord) { banduraCount = it }
                "harp"       -> FolkStringCountSelector(colors, strings.iHarp,       HARP_OPTIONS,       harpCount,       strings.stringsWord) { harpCount = it }
                "piano" -> {
                    FolkStringCountSelector(colors, strings.iPiano, PIANO_KEY_OPTIONS, pianoKeyCount, "") { pianoKeyCount = it; instrumentOctave = instrumentOctave.coerceIn(pianoOctaveRange(it)) }
                    OctaveSelector(colors, strings, pianoOctaveRange(pianoKeyCount).toList(), instrumentOctave) { instrumentOctave = it }
                }
                "accordion" -> OctaveSelector(colors, strings, (OCTAVE_RANGES["accordion"] ?: (2..5)).toList(), instrumentOctave) { instrumentOctave = it }
                "saxophone" -> {
                    WindTypeSelector(colors, SAX_TYPES.map { it.label }, saxTypeIdx) { saxTypeIdx = it; instrumentOctave = instrumentOctave.coerceIn(SAX_TYPES[it].octaves) }
                    OctaveSelector(colors, strings, SAX_TYPES[saxTypeIdx].octaves.toList(), instrumentOctave) { instrumentOctave = it }
                }
                "flute" -> {
                    WindTypeSelector(colors, FLUTE_TYPES.map { it.label }, fluteTypeIdx) { fluteTypeIdx = it; instrumentOctave = instrumentOctave.coerceIn(FLUTE_TYPES[it].octaves) }
                    OctaveSelector(colors, strings, FLUTE_TYPES[fluteTypeIdx].octaves.toList(), instrumentOctave) { instrumentOctave = it }
                }
                "trumpet" -> {
                    WindTypeSelector(colors, TRUMPET_TYPES.map { it.label }, trumpetTypeIdx) { trumpetTypeIdx = it; instrumentOctave = instrumentOctave.coerceIn(TRUMPET_TYPES[it].octaves) }
                    OctaveSelector(colors, strings, TRUMPET_TYPES[trumpetTypeIdx].octaves.toList(), instrumentOctave) { instrumentOctave = it }
                }
                "clarinet" -> {
                    WindTypeSelector(colors, CLARINET_TYPES.map { it.label }, clarinetTypeIdx) { clarinetTypeIdx = it; instrumentOctave = instrumentOctave.coerceIn(CLARINET_TYPES[it].octaves) }
                    OctaveSelector(colors, strings, CLARINET_TYPES[clarinetTypeIdx].octaves.toList(), instrumentOctave) { instrumentOctave = it }
                }
                "trombone" -> {
                    WindTypeSelector(colors, TROMBONE_TYPES.map { it.label }, tromboneTypeIdx) { tromboneTypeIdx = it; instrumentOctave = instrumentOctave.coerceIn(TROMBONE_TYPES[it].octaves) }
                    OctaveSelector(colors, strings, TROMBONE_TYPES[tromboneTypeIdx].octaves.toList(), instrumentOctave) { instrumentOctave = it }
                }
            }

            if (activeStrings.isNotEmpty()) {
                StringsPanel(activeStrings, noteName, noteOctave, colors, autoMode, lockedString, referenceA4, centsDeviation) { clicked ->
                    if (!autoMode) lockedString = if (lockedString == clicked) null else clicked
                }
            } else Spacer(modifier = Modifier.height(10.dp))

            NoteStripe(noteName, noteOctave, colors, referenceA4, centsDeviation)

            // ── Подсказка о чувствительности при дёрганье стрелки ──
            if (showSensitivityHint) {
                Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
                    .background(Color(0xFFFF8C00).copy(.15f), RoundedCornerShape(8.dp))
                    .clickable { sensitivityLevel = SensitivityLevel.MEDIUM; showSensitivityHint = false }
                    .padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("⚠ ${strings.sensHint}", fontSize = 11.sp, color = Color(0xFFFFAA33),
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
            }

            // ── Шкала + боковые панели (алгоритм слева, чувствительность справа) ──
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                // Шкала по центру
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    when (gaugeStyle) {
                        GaugeStyle.STYLE_2 -> TunerArcGaugeClassic(
                            deviation = centsDeviation, frequency = frequency, colors = colors,
                            noteName = noteName, noteOctave = noteOctave,
                            targetHz = if (noteName != "-") {
                                if (lockedString != null) noteToFrequency(lockedString!!.note, lockedString!!.octave, referenceA4)
                                else noteToFrequency(noteName, noteOctave, referenceA4)
                            } else 0f
                        )
                        GaugeStyle.STYLE_3 -> TunerLinearTrace(
                            deviation = centsDeviation, frequency = frequency, colors = colors,
                            noteName = noteName, noteOctave = noteOctave,
                            targetHz = if (noteName != "-") {
                                if (lockedString != null) noteToFrequency(lockedString!!.note, lockedString!!.octave, referenceA4)
                                else noteToFrequency(noteName, noteOctave, referenceA4)
                            } else 0f
                        )
                    }
                }

                // ── Фиксация + Алгоритм — аккуратные блоки слева внизу ──
                Column(modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 10.dp),
                    horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(10.dp)) {

                    // Блок «Фиксация»
                    Column(
                        modifier = Modifier
                            .width(124.dp)
                            .background(colors.surface.copy(0.6f), RoundedCornerShape(12.dp))
                            .border(0.5.dp, colors.divider, RoundedCornerShape(12.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(strings.snapTitle, fontSize = 9.sp, color = colors.textSecondary,
                            fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 2.dp, bottom = 1.dp))
                        listOf(
                            SnapMode.MIXED to strings.snapMixed,
                            SnapMode.OFF to strings.snapOff
                        ).forEach { (mode, label) ->
                            val isSel = mode == snapMode
                            Row(verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                                    .background(if (isSel) colors.accent.copy(.22f) else colors.card, RoundedCornerShape(8.dp))
                                    .clickable { snapMode = mode }
                                    .padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Text(if (isSel) "☑" else "☐", fontSize = 12.sp,
                                    color = if (isSel) colors.accent else colors.textSecondary)
                                Spacer(Modifier.width(5.dp))
                                Text(label, fontSize = 11.sp, color = if (isSel) colors.accent else colors.textSecondary,
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }

                    // Блок «Алгоритм»
                    Column(
                        modifier = Modifier
                            .width(124.dp)
                            .background(colors.surface.copy(0.6f), RoundedCornerShape(12.dp))
                            .border(0.5.dp, colors.divider, RoundedCornerShape(12.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(strings.algorithm, fontSize = 9.sp, color = colors.textSecondary,
                            fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 2.dp, bottom = 1.dp))
                        listOf(PitchAlgorithm.TARSOS_YIN to "Алгоритм Т", PitchAlgorithm.PURE_YIN to "Алгоритм Y").forEach { (algo, label) ->
                            val isSel = algo == pitchAlgorithm
                            Box(modifier = Modifier.fillMaxWidth()
                                .background(if (isSel) colors.accent.copy(.22f) else colors.card, RoundedCornerShape(8.dp))
                                .clickable { pitchAlgorithm = algo }
                                .padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Text(label, fontSize = 11.sp, color = if (isSel) colors.accent else colors.textSecondary,
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }

                // ── Чувствительность — аккуратный блок справа внизу ──
                Column(modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 10.dp)) {
                    Column(
                        modifier = Modifier
                            .width(132.dp)
                            .background(colors.surface.copy(0.6f), RoundedCornerShape(12.dp))
                            .border(0.5.dp, colors.divider, RoundedCornerShape(12.dp))
                            .padding(8.dp),
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(strings.sensitivity, fontSize = 9.sp, color = colors.textSecondary,
                            fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 2.dp, bottom = 1.dp))
                        // Галочка автовыбора
                        Row(verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                                .background(if (autoSensitivity) colors.accent.copy(.22f) else colors.card, RoundedCornerShape(8.dp))
                                .clickable { autoSensitivity = !autoSensitivity }
                                .padding(horizontal = 10.dp, vertical = 7.dp)) {
                            Text(if (autoSensitivity) "☑" else "☐", fontSize = 12.sp,
                                color = if (autoSensitivity) colors.accent else colors.textSecondary)
                            Spacer(Modifier.width(5.dp))
                            Text(strings.autoSens, fontSize = 11.sp,
                                color = if (autoSensitivity) colors.accent else colors.textSecondary,
                                fontWeight = if (autoSensitivity) FontWeight.Bold else FontWeight.Normal)
                        }
                        listOf(
                            SensitivityLevel.LOW to strings.sensLow,
                            SensitivityLevel.MEDIUM to strings.sensMedium,
                            SensitivityLevel.HIGH to strings.sensHigh,
                            SensitivityLevel.MAX to strings.sensMax
                        ).forEach { (level, label) ->
                            val isSel = level == sensitivityLevel
                            val dimmed = autoSensitivity
                            Box(modifier = Modifier.fillMaxWidth()
                                .background(if (isSel) colors.accent.copy(if (dimmed) .12f else .22f) else colors.card, RoundedCornerShape(8.dp))
                                .clickable { autoSensitivity = false; sensitivityLevel = level }
                                .padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Text(label, fontSize = 11.sp,
                                    color = if (isSel) colors.accent.copy(if (dimmed) .6f else 1f) else colors.textSecondary.copy(if (dimmed) .5f else 1f),
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }
            Text(strings.motto, fontSize = 12.sp, fontWeight = FontWeight.Light,
                color = colors.textSecondary.copy(alpha = 0.5f), modifier = Modifier.padding(bottom = 28.dp))
        }
        if (showSettings) {
            SettingsDialog(
                colors = colors, strings = strings,
                referenceA4 = referenceA4, appTheme = appTheme, appLanguage = appLanguage,
                displayMode = displayMode,
                sensitivityLevel = sensitivityLevel,
                gaugeStyle = gaugeStyle,
                onReferenceA4Change = { referenceA4 = it },
                onThemeChange = onThemeChange, onLanguageChange = onLanguageChange,
                onDisplayModeChange = { displayMode = it },
                onSensitivityChange  = { sensitivityLevel = it },
                onGaugeStyleChange = { gaugeStyle = it }
            ) { showSettings = false }
        }
        if (showMetronome) {
            MetronomeScreen(colors = colors, strings = strings) { showMetronome = false }
        }
        // Отдельный экран поверх главного: список других приложений разработчика.
        if (showMoreApps) {
            MoreAppsScreen(colors = colors, strings = strings) { showMoreApps = false }
        }
    }
}

// ───────────────────────────────────────────────
// МЕТРОНОМ
// ───────────────────────────────────────────────

/** Размер такта: число долей + нижняя цифра (для подписи). accents — индексы акцентируемых долей. */
data class TimeSignature(val beats: Int, val unit: Int, val accents: Set<Int>) {
    val label get() = "$beats/$unit"
}

val TIME_SIGNATURES = listOf(
    TimeSignature(2, 4, setOf(0)),
    TimeSignature(3, 4, setOf(0)),
    TimeSignature(4, 4, setOf(0)),          // по умолчанию
    TimeSignature(5, 4, setOf(0, 3)),
    TimeSignature(6, 8, setOf(0, 3)),
    TimeSignature(7, 8, setOf(0, 3, 5)),
    TimeSignature(3, 8, setOf(0)),
    TimeSignature(6, 4, setOf(0, 3)),
    TimeSignature(9, 8, setOf(0, 3, 6)),
    TimeSignature(12, 8, setOf(0, 3, 6, 9))
)

/** Генерирует короткий «клик» заданной частоты как PCM-семпл. */
private fun makeClick(freqHz: Double, durationMs: Int, sampleRate: Int): ShortArray {
    val n = sampleRate * durationMs / 1000
    val out = ShortArray(n)
    for (i in 0 until n) {
        val t = i.toDouble() / sampleRate
        val env = exp(-t * 45.0)                 // быстрое затухание → чёткий клик
        val s = sin(2 * PI * freqHz * t) * env
        out[i] = (s * Short.MAX_VALUE * 0.9).toInt().toShort()
    }
    return out
}

@Composable
fun MetronomeScreen(colors: ThemeColors, strings: Strings, onClose: () -> Unit) {
    val sampleRate = 44100
    // Готовим два клика: акцент (выше) и обычный (ниже)
    val accentClick = remember { makeClick(2000.0, 40, sampleRate) }
    val normalClick = remember { makeClick(1200.0, 35, sampleRate) }

    var bpm by remember { mutableIntStateOf(120) }
    var sigIndex by remember { mutableIntStateOf(2) }   // 4/4 по умолчанию
    var isPlaying by remember { mutableStateOf(false) }
    var currentBeat by remember { mutableIntStateOf(-1) }

    val sig = TIME_SIGNATURES[sigIndex]

    // Актуальные значения для звукового цикла без его перезапуска
    val curBpm by rememberUpdatedState(bpm)
    val curSig by rememberUpdatedState(sig)

    // Звуковой цикл: точный тайминг по System.nanoTime()
    LaunchedEffect(isPlaying) {
        if (!isPlaying) { currentBeat = -1; return@LaunchedEffect }
        withContext(Dispatchers.Default) {
            val track = AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                (accentClick.size.coerceAtLeast(normalClick.size)) * 2,
                AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            track.play()
            var beat = 0
            var nextTime = System.nanoTime()
            try {
                while (isActive) {
                    val isAccent = beat in curSig.accents || (curSig.accents.isEmpty() && beat == 0)
                    currentBeat = beat
                    val clip = if (isAccent) accentClick else normalClick
                    track.write(clip, 0, clip.size)

                    beat = (beat + 1) % curSig.beats
                    val interval = (60_000_000_000L / curBpm.coerceIn(1, 260))
                    nextTime += interval
                    val sleepNs = nextTime - System.nanoTime()
                    if (sleepNs > 0) {
                        val ms = sleepNs / 1_000_000L
                        val extra = (sleepNs % 1_000_000L).toInt()
                        kotlinx.coroutines.delay(ms)
                        if (extra > 0) {
                            val end = System.nanoTime() + extra
                            while (System.nanoTime() < end && isActive) { /* busy-wait доли мс */ }
                        }
                    } else {
                        nextTime = System.nanoTime()  // отстали — сбрасываем базу
                    }
                }
            } finally {
                try { track.stop(); track.release() } catch (_: Exception) {}
            }
        }
    }

    Dialog(onDismissRequest = { isPlaying = false; onClose() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background, RoundedCornerShape(20.dp))
                .border(0.5.dp, colors.divider, RoundedCornerShape(20.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Заголовок + закрыть
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(strings.metronome, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.text)
                IconButton(onClick = { isPlaying = false; onClose() }) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = colors.textSecondary)
                }
            }

            Spacer(Modifier.height(8.dp))

            // Индикатор долей (кружки)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                for (b in 0 until sig.beats) {
                    val active = b == currentBeat && isPlaying
                    val isAccent = b in sig.accents || (sig.accents.isEmpty() && b == 0)
                    val sizeDp = if (isAccent) 18.dp else 14.dp
                    Box(modifier = Modifier.size(sizeDp)
                        .background(
                            when {
                                active && isAccent -> Color(0xFF00FF66)
                                active -> colors.accent
                                isAccent -> colors.textSecondary.copy(0.6f)
                                else -> colors.textSecondary.copy(0.25f)
                            },
                            androidx.compose.foundation.shape.CircleShape))
                }
            }

            Spacer(Modifier.height(20.dp))

            // BPM крупно
            Text("$bpm", fontSize = 64.sp, fontWeight = FontWeight.Bold, color = colors.accent)
            Text("BPM", fontSize = 14.sp, color = colors.textSecondary, fontWeight = FontWeight.Bold)

            Spacer(Modifier.height(16.dp))

            // Слайдер BPM 1..260
            Slider(
                value = bpm.toFloat(),
                onValueChange = { bpm = it.roundToInt().coerceIn(1, 260) },
                valueRange = 1f..260f,
                colors = SliderDefaults.colors(
                    thumbColor = colors.accent, activeTrackColor = colors.accent,
                    inactiveTrackColor = colors.divider),
                modifier = Modifier.fillMaxWidth()
            )

            // Кнопки точной подстройки ±1 / ±5
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                listOf(-5, -1, +1, +5).forEach { delta ->
                    Box(modifier = Modifier
                        .background(colors.card, RoundedCornerShape(10.dp))
                        .clickable { bpm = (bpm + delta).coerceIn(1, 260) }
                        .padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text((if (delta > 0) "+$delta" else "$delta"), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Выбор размера такта (два ряда по 5)
            Text(strings.beat, fontSize = 12.sp, color = colors.textSecondary, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Start).padding(bottom = 6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TIME_SIGNATURES.chunked(5).forEach { rowSigs ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowSigs.forEach { ts ->
                            val idx = TIME_SIGNATURES.indexOf(ts)
                            val isSel = idx == sigIndex
                            Box(modifier = Modifier
                                .background(if (isSel) colors.accent.copy(.22f) else colors.card, RoundedCornerShape(10.dp))
                                .clickable { sigIndex = idx; currentBeat = -1 }
                                .padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text(ts.label, color = if (isSel) colors.accent else colors.textSecondary,
                                    fontSize = 13.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // Старт / Стоп
            Button(
                onClick = { isPlaying = !isPlaying },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isPlaying) Color(0xFFFF4444) else colors.accent,
                    contentColor = Color.Black)
            ) {
                Icon(if (isPlaying) Icons.Default.Close else Icons.Default.PlayArrow,
                    contentDescription = null, tint = Color.Black)
                Spacer(Modifier.width(8.dp))
                Text(if (isPlaying) "Стоп" else "Старт", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}


// ───────────────────────────────────────────────
// Топбар
// ───────────────────────────────────────────────

@Composable
fun TopBar(colors: ThemeColors, strings: Strings, autoMode: Boolean, onAutoToggle: () -> Unit, onMetronomeClick: () -> Unit, onMoreAppsClick: () -> Unit, onSettingsClick: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 40.dp, start = 16.dp, end = 16.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Light, fontSize = 22.sp)) { append("Tuner ") }
            withStyle(SpanStyle(fontWeight = FontWeight.Bold,  fontSize = 22.sp)) { append("Pro") }
        }, color = colors.text)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.background(if (autoMode) colors.accent.copy(.15f) else colors.card, RoundedCornerShape(20.dp))
                    .clickable { onAutoToggle() }.padding(horizontal = 10.dp, vertical = 4.dp)) {
                Checkbox(checked = autoMode, onCheckedChange = { onAutoToggle() }, modifier = Modifier.size(20.dp),
                    colors = CheckboxDefaults.colors(checkedColor = colors.accent, uncheckedColor = colors.textSecondary,
                        checkmarkColor = if (colors.background == Color(0xFFF5F5F5)) Color.White else Color.Black))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Авто", fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = if (autoMode) colors.accent else colors.textSecondary)
            }
            // Кнопка метронома
            IconButton(onClick = onMetronomeClick) {
                MetronomeIcon(colors.textSecondary)
            }
            // Кнопка «Наши приложения»
            IconButton(onClick = onMoreAppsClick) {
                Icon(Icons.Default.ShoppingCart, contentDescription = strings.moreApps, tint = colors.textSecondary)
            }
            IconButton(onClick = onSettingsClick) {
                Icon(Icons.Default.Settings, contentDescription = "Settings", tint = colors.textSecondary)
            }
        }
    }
}

/** Иконка метронома (треугольный корпус с маятником) */
@Composable
fun MetronomeIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(24.dp)) {
        val w = size.width; val h = size.height; val cx = w / 2f
        val argb = android.graphics.Color.argb((color.alpha*255).toInt(),(color.red*255).toInt(),(color.green*255).toInt(),(color.blue*255).toInt())
        val sp = android.graphics.Paint().apply { isAntiAlias = true; style = android.graphics.Paint.Style.STROKE; this.color = argb; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND; strokeWidth = w*0.09f }
        // Трапеция-корпус
        val path = android.graphics.Path()
        path.moveTo(cx - w*0.16f, h*0.12f)
        path.lineTo(cx + w*0.16f, h*0.12f)
        path.lineTo(cx + w*0.30f, h*0.86f)
        path.lineTo(cx - w*0.30f, h*0.86f)
        path.close()
        drawContext.canvas.nativeCanvas.drawPath(path, sp)
        // Маятник
        drawContext.canvas.nativeCanvas.drawLine(cx, h*0.80f, cx + w*0.14f, h*0.24f, sp)
    }
}

// ───────────────────────────────────────────────
// Казак SVG
// ───────────────────────────────────────────────

@Composable
fun CossackIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(24.dp)) {
        val w = size.width; val h = size.height; val cx = w / 2f
        val argb = android.graphics.Color.argb((color.alpha*255).toInt(),(color.red*255).toInt(),(color.green*255).toInt(),(color.blue*255).toInt())
        val paint = android.graphics.Paint().apply { isAntiAlias = true; style = android.graphics.Paint.Style.FILL; this.color = argb }
        val sp = android.graphics.Paint().apply { isAntiAlias = true; style = android.graphics.Paint.Style.STROKE; this.color = argb; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND }
        drawContext.canvas.nativeCanvas.apply {
            sp.strokeWidth = w*0.10f
            val path = android.graphics.Path(); path.moveTo(cx-w*0.03f, h*0.02f); path.quadTo(cx+w*0.18f, h*0.14f, cx+w*0.08f, h*0.26f); drawPath(path, sp)
            drawCircle(cx, h*0.38f, w*0.18f, paint)
            sp.strokeWidth = w*0.07f
            val m = android.graphics.Path(); m.moveTo(cx-w*0.16f, h*0.40f); m.quadTo(cx-w*0.08f, h*0.36f, cx, h*0.38f); m.quadTo(cx+w*0.08f, h*0.36f, cx+w*0.16f, h*0.40f); drawPath(m, sp)
            drawRoundRect(android.graphics.RectF(cx-w*0.18f, h*0.55f, cx+w*0.18f, h*0.82f), w*0.06f, w*0.06f, paint)
            val cp = android.graphics.Paint(); cp.isAntiAlias=true; cp.style=android.graphics.Paint.Style.STROKE; cp.strokeWidth=w*0.05f; cp.strokeCap=android.graphics.Paint.Cap.ROUND; cp.color=android.graphics.Color.argb(80,255,255,255)
            drawLine(cx, h*0.57f, cx, h*0.78f, cp); drawLine(cx-w*0.10f, h*0.65f, cx+w*0.10f, h*0.65f, cp)
            drawOval(android.graphics.RectF(cx-w*0.20f, h*0.78f, cx-w*0.01f, h*0.99f), paint)
            drawOval(android.graphics.RectF(cx+w*0.01f, h*0.78f, cx+w*0.20f, h*0.99f), paint)
        }
    }
}

// ───────────────────────────────────────────────
// Выбор инструмента
// ───────────────────────────────────────────────

@Composable
fun InstrumentSelector(instruments: List<Instrument>, selected: Instrument, colors: ThemeColors, strings: Strings, onSelect: (Instrument) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        instruments.forEach { inst ->
            val isSel = inst == selected
            val labelColor = if (isSel) colors.accent else colors.text.copy(alpha = 0.75f)
            Box(modifier = Modifier.width(64.dp).background(if (isSel) colors.accent.copy(.18f) else colors.card, RoundedCornerShape(10.dp)).clickable { onSelect(inst) }.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    when (inst.key) { "kobza","bandura" -> CossackIcon(color = labelColor); else -> Text(inst.emoji, fontSize = 18.sp) }
                    Text(inst.localizedName(strings), fontSize = 9.sp, fontWeight = FontWeight.Bold, color = labelColor, textAlign = TextAlign.Center, maxLines = 1)
                }
            }
        }
    }
}

// ───────────────────────────────────────────────
// Переключатель числа струн (народные)
// ───────────────────────────────────────────────

@Composable
fun FolkStringCountSelector(colors: ThemeColors, label: String, options: List<Int>, selected: Int, stringsWord: String, onSelect: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$label:", fontSize = 12.sp, color = colors.textSecondary)
        options.forEach { count ->
            val isSel = count == selected
            Box(modifier = Modifier.background(if (isSel) colors.accent.copy(.2f) else colors.card, RoundedCornerShape(8.dp)).clickable { onSelect(count) }.padding(horizontal = 14.dp, vertical = 6.dp)) {
                Text("$count${if(stringsWord.isNotEmpty()) " $stringsWord" else ""}", fontSize = 12.sp, color = if (isSel) colors.accent else colors.textSecondary, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

// ───────────────────────────────────────────────
// Переключатель октавы (пианино, арфа, духовые)
// ───────────────────────────────────────────────

@Composable
fun OctaveSelector(colors: ThemeColors, strings: Strings, octaves: List<Int>, selectedOctave: Int, onSelect: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${strings.pianoOctave}:", fontSize = 12.sp, color = colors.textSecondary)
        octaves.forEach { oct ->
            val isSel = oct == selectedOctave
            Box(modifier = Modifier.background(if (isSel) colors.accent.copy(.2f) else colors.card, RoundedCornerShape(8.dp)).clickable { onSelect(oct) }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text("$oct", fontSize = 12.sp, color = if (isSel) colors.accent else colors.textSecondary, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

// ───────────────────────────────────────────────
// Переключатель типа духового инструмента
// ───────────────────────────────────────────────

@Composable
fun WindTypeSelector(colors: ThemeColors, labels: List<String>, selectedIdx: Int, onSelect: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { idx, label ->
            val isSel = idx == selectedIdx
            Box(modifier = Modifier.background(if (isSel) colors.accent.copy(.2f) else colors.card, RoundedCornerShape(8.dp)).clickable { onSelect(idx) }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(label, fontSize = 11.sp, color = if (isSel) colors.accent else colors.textSecondary, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

// ───────────────────────────────────────────────
// Контролы гитары
// ───────────────────────────────────────────────

@Composable
fun GuitarControls(colors: ThemeColors, strings: Strings, stringCount: Int, onStringCountChange: (Int) -> Unit, selectedCategory: String, onCategoryChange: (String) -> Unit, selectedTuning: Tuning, onTuningChange: (Tuning) -> Unit, currentStringCount: Int) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${strings.iGuitar}:", fontSize = 12.sp, color = colors.textSecondary)
            listOf(6,7,8).forEach { count -> val isSel = count == stringCount; Box(modifier = Modifier.background(if(isSel) colors.accent.copy(.2f) else colors.card, RoundedCornerShape(8.dp)).clickable{onStringCountChange(count)}.padding(horizontal=12.dp,vertical=5.dp)){Text("$count ${strings.stringsWord}", fontSize=12.sp, color=if(isSel) colors.accent else colors.textSecondary, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal)} }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${strings.tuning}:", fontSize=12.sp, color=colors.textSecondary, modifier=Modifier.align(Alignment.CenterVertically))
            GUITAR_CATEGORIES.forEach { cat -> if(GUITAR_TUNINGS.none{it.category==cat && currentStringCount in it.forStringCounts}) return@forEach; val isSel=cat==selectedCategory; Box(modifier=Modifier.background(if(isSel) colors.accent.copy(.15f) else colors.divider, RoundedCornerShape(8.dp)).clickable{onCategoryChange(cat)}.padding(horizontal=10.dp,vertical=5.dp)){Text(cat, fontSize=11.sp, color=if(isSel) colors.accent else colors.textSecondary, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal)} }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GUITAR_TUNINGS.filter{it.category==selectedCategory && currentStringCount in it.forStringCounts}.forEach { tuning -> val isSel=tuning.id==selectedTuning.id; val notes=tuning.stringsByCount[currentStringCount]?.joinToString(" "){it.note}?:""; Box(modifier=Modifier.background(if(isSel) colors.accent.copy(.2f) else colors.card, RoundedCornerShape(8.dp)).clickable{onTuningChange(tuning)}.padding(horizontal=10.dp,vertical=6.dp)){Column(horizontalAlignment=Alignment.CenterHorizontally){Text(tuning.name, fontSize=11.sp, color=if(isSel) colors.accent else colors.text, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal);Text(notes, fontSize=9.sp, color=if(isSel) colors.accent.copy(.8f) else colors.textSecondary)}} }
        }
    }
}

// ───────────────────────────────────────────────
// Контролы баса
// ───────────────────────────────────────────────

@Composable
fun BassControls(colors: ThemeColors, strings: Strings, stringCount: Int, onStringCountChange: (Int) -> Unit, selectedCategory: String, onCategoryChange: (String) -> Unit, selectedTuning: Tuning, onTuningChange: (Tuning) -> Unit, currentStringCount: Int) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${strings.iBass}:", fontSize = 12.sp, color = colors.textSecondary)
            listOf(4,5,6).forEach { count -> val isSel = count == stringCount; Box(modifier = Modifier.background(if(isSel) colors.accent.copy(.2f) else colors.card, RoundedCornerShape(8.dp)).clickable{onStringCountChange(count)}.padding(horizontal=12.dp,vertical=5.dp)){Text("$count ${strings.stringsWord}", fontSize=12.sp, color=if(isSel) colors.accent else colors.textSecondary, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal)} }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${strings.tuning}:", fontSize=12.sp, color=colors.textSecondary, modifier=Modifier.align(Alignment.CenterVertically))
            BASS_CATEGORIES.forEach { cat -> if(BASS_TUNINGS.none{it.category==cat && currentStringCount in it.forStringCounts}) return@forEach; val isSel=cat==selectedCategory; Box(modifier=Modifier.background(if(isSel) colors.accent.copy(.15f) else colors.divider, RoundedCornerShape(8.dp)).clickable{onCategoryChange(cat)}.padding(horizontal=10.dp,vertical=5.dp)){Text(cat, fontSize=11.sp, color=if(isSel) colors.accent else colors.textSecondary, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal)} }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BASS_TUNINGS.filter{it.category==selectedCategory && currentStringCount in it.forStringCounts}.forEach { tuning -> val isSel=tuning.id==selectedTuning.id; val notes=tuning.stringsByCount[currentStringCount]?.joinToString(" "){it.note}?:""; Box(modifier=Modifier.background(if(isSel) colors.accent.copy(.2f) else colors.card, RoundedCornerShape(8.dp)).clickable{onTuningChange(tuning)}.padding(horizontal=10.dp,vertical=6.dp)){Column(horizontalAlignment=Alignment.CenterHorizontally){Text(tuning.name, fontSize=11.sp, color=if(isSel) colors.accent else colors.text, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal);Text(notes, fontSize=9.sp, color=if(isSel) colors.accent.copy(.8f) else colors.textSecondary)}} }
        }
    }
}

// ───────────────────────────────────────────────
// Панель струн
// ───────────────────────────────────────────────

@Composable
fun StringsPanel(strings: List<InstrumentString>, currentNote: String, currentOctave: Int, colors: ThemeColors, autoMode: Boolean = true, lockedString: InstrumentString? = null, referenceA4: Float = 440f, centsDeviation: Float = 0f, onStringClick: (InstrumentString) -> Unit = {}) {
    val total = strings.size
    val w  = if (total > 15) 32.dp else if (total > 8) 42.dp else 52.dp
    val fs = if (total > 15) 8.sp  else if (total > 8) 10.sp else 12.sp
    val devColor = deviationColor(centsDeviation)
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        strings.forEachIndexed { i, st ->
            val isActive = st.note == currentNote && st.octave == currentOctave
            val isLocked = !autoMode && lockedString?.note == st.note && lockedString?.octave == st.octave
            // Активная/залоченная струна меняет цвет по отклонению
            val highlightColor = if (isActive || isLocked) devColor else colors.accent
            val bgColor  = when { isLocked -> highlightColor.copy(.35f); isActive -> highlightColor.copy(.2f); else -> colors.card }
            val targetHz = noteToFrequency(st.note, st.octave, referenceA4)
            val hzText = if (targetHz >= 100f) "${"%.0f".format(targetHz)}" else "${"%.1f".format(targetHz)}"
            Box(modifier = Modifier.width(w).background(bgColor, RoundedCornerShape(6.dp)).clickable { onStringClick(st) }.padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (isLocked) "🔒" else "${total-i}", fontSize=if(isLocked) 7.sp else 8.sp, color=if(isLocked||isActive) highlightColor else colors.textSecondary.copy(.5f))
                    Text("${st.note}${st.octave}", fontSize=fs, fontWeight=if(isLocked||isActive) FontWeight.Bold else FontWeight.Normal, color=if(isLocked||isActive) highlightColor else colors.textSecondary, textAlign=TextAlign.Center)
                    Text("${hzText}", fontSize=if(total>15) 6.sp else 8.sp, color=if(isLocked||isActive) highlightColor.copy(.7f) else colors.textSecondary.copy(.4f), textAlign=TextAlign.Center)
                }
            }
        }
    }
}

// ───────────────────────────────────────────────
// Полоса нот
// ───────────────────────────────────────────────

@Composable
fun NoteStripe(currentNote: String, currentOctave: Int, colors: ThemeColors, referenceA4: Float = 440f, centsDeviation: Float = 0f) {
    val notes = listOf("C","C#","D","D#","E","F","F#","G","G#","A","A#","B")
    val devColor = if (currentNote != "-") deviationColor(centsDeviation) else colors.textSecondary
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 0.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.Bottom) {
        notes.forEach { note ->
            val isSel = note == currentNote
            Text(note, fontSize = if(isSel) 16.sp else 13.sp,
                fontWeight = if(isSel) FontWeight.Bold else FontWeight.Normal,
                color = if(isSel) devColor else colors.textSecondary.copy(.45f),
                modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

// ───────────────────────────────────────────────
// Циферблат — СТИЛЬ 2 (классический, как на референсе)
// ───────────────────────────────────────────────

@Composable
fun TunerArcGaugeClassic(
    deviation: Float, frequency: Float, colors: ThemeColors,
    noteName: String, noteOctave: Int, targetHz: Float
) {
    val animDev by animateFloatAsState(deviation.coerceIn(-50f,50f), tween(120), label = "C")

    Canvas(modifier = Modifier.size(340.dp)) {
        val c = Offset(size.width/2, size.height*0.92f)
        val r = size.width*0.80f
        // Дуга охватывает ~150° (от -75° до +75° относительно вертикали)
        val halfSpanDeg = 75f
        // Перевод центов (-50..50) в угол
        fun centsToAngleDeg(cents: Float) = 270f + (cents / 50f) * halfSpanDeg

        // ── Мелкие частые деления (как на референсе) ──
        val totalMinor = 100  // по делению на каждый цент
        for (k in 0..totalMinor) {
            val cents = -50f + k.toFloat()
            val angleDeg = centsToAngleDeg(cents)
            val ar = Math.toRadians(angleDeg.toDouble())
            val isMajor = k % 10 == 0      // крупные через каждые 10 центов
            val isMid = k % 5 == 0
            val tickLen = when { isMajor -> 26f; isMid -> 16f; else -> 9f }.dp.toPx()
            val ir = r - tickLen
            val tickColor = scalePositionColor(cents)
            val alpha = if (isMajor || isMid) 1f else 0.55f
            drawLine(tickColor.copy(alpha = alpha),
                Offset((c.x+ir*cos(ar)).toFloat(),(c.y+ir*sin(ar)).toFloat()),
                Offset((c.x+r*cos(ar)).toFloat(),(c.y+r*sin(ar)).toFloat()),
                strokeWidth = if (isMajor) 3.5.dp.toPx() else if (isMid) 2.dp.toPx() else 1.dp.toPx(),
                cap = StrokeCap.Round)
        }

        // ── Подсветка центрального деления (зелёная риска по центру) ──
        run {
            val ar = Math.toRadians(centsToAngleDeg(0f).toDouble())
            val ir = r - 30.dp.toPx()
            drawLine(Color(0xFF00FF66),
                Offset((c.x+ir*cos(ar)).toFloat(),(c.y+ir*sin(ar)).toFloat()),
                Offset((c.x+(r+4.dp.toPx())*cos(ar)).toFloat(),(c.y+(r+4.dp.toPx())*sin(ar)).toFloat()),
                strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
        }

        // ── Тонкая стрелка-волосок ──
        val nar = Math.toRadians(centsToAngleDeg(animDev).toDouble())
        val needleLen = r - 4.dp.toPx()
        val tipX = (c.x+needleLen*cos(nar)).toFloat()
        val tipY = (c.y+needleLen*sin(nar)).toFloat()
        val needleColor = if (kotlin.math.abs(deviation) <= 3f) Color(0xFF00FF66) else Color.White
        drawLine(needleColor,
            Offset(c.x, c.y), Offset(tipX, tipY),
            strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)

        // ── Втулка: белое кольцо с точкой в центре ──
        drawCircle(Color.White, 13.dp.toPx(), c, style = Stroke(width = 2.5.dp.toPx()))
        drawCircle(Color.White, 5.dp.toPx(), c)

        val white = android.graphics.Color.WHITE

        // ── Нота + целевая частота сверху ──
        if (noteName != "-") {
            val inTune = frequency > 0f && kotlin.math.abs(deviation) <= 3f
            // Нота зеленеет, когда струна настроена
            val noteColor = if (inTune) android.graphics.Color.argb(255,0,255,102) else white
            drawContext.canvas.nativeCanvas.drawText("$noteName$noteOctave",
                c.x, c.y - r - 56.dp.toPx(),
                android.graphics.Paint().apply{color=noteColor;textSize=34.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT;isAntiAlias=true})
            // Зелёная галочка ✓ когда настроено
            if (inTune) {
                val gc = android.graphics.Color.argb(255,0,255,102)
                drawContext.canvas.nativeCanvas.drawText("✓",
                    c.x + 46.dp.toPx(), c.y - r - 56.dp.toPx(),
                    android.graphics.Paint().apply{color=gc;textSize=34.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT_BOLD;isAntiAlias=true;setShadowLayer(18f,0f,0f,gc)})
            }
            if (targetHz > 0f) {
                drawContext.canvas.nativeCanvas.drawText("${"%.1f".format(targetHz)} Hz",
                    c.x, c.y - r - 18.dp.toPx(),
                    android.graphics.Paint().apply{color=white;textSize=30.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT;isAntiAlias=true})
            }
        }

        // ── Текущая частота под втулкой ──
        drawContext.canvas.nativeCanvas.drawText(
            if(frequency>0f) "${"%.1f".format(frequency)} Hz" else "— Hz",
            c.x, c.y + 52.dp.toPx(),
            android.graphics.Paint().apply{color=white;textSize=32.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT;isAntiAlias=true})

        // ── Цифры частот по краям шкалы (как 106.87 / 113.22) ──
        if (targetHz > 0f) {
            // Частоты на краях: ±50 центов = соотношение 2^(±50/1200)
            val loHz = targetHz * Math.pow(2.0, -50.0/1200.0).toFloat()
            val hiHz = targetHz * Math.pow(2.0,  50.0/1200.0).toFloat()
            // Левый край
            val arL = Math.toRadians(centsToAngleDeg(-50f).toDouble())
            val lxr = r + 26.dp.toPx()
            drawContext.canvas.nativeCanvas.drawText("${"%.1f".format(loHz)}",
                (c.x+lxr*cos(arL)).toFloat(), (c.y+lxr*sin(arL)).toFloat(),
                android.graphics.Paint().apply{color=white;textSize=18.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;isAntiAlias=true})
            // Правый край
            val arR = Math.toRadians(centsToAngleDeg(50f).toDouble())
            val rxr = r + 26.dp.toPx()
            drawContext.canvas.nativeCanvas.drawText("${"%.1f".format(hiHz)}",
                (c.x+rxr*cos(arR)).toFloat(), (c.y+rxr*sin(arR)).toFloat(),
                android.graphics.Paint().apply{color=white;textSize=18.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;isAntiAlias=true})
        }
    }
}

// ───────────────────────────────────────────────
// Шкала 3 — вертикальная линия с указателем и следом-диаграммой
// ───────────────────────────────────────────────

@Composable
fun TunerLinearTrace(
    deviation: Float, frequency: Float, colors: ThemeColors,
    noteName: String, noteOctave: Int, targetHz: Float = 0f
) {
    val animDev by animateFloatAsState(deviation.coerceIn(-50f,50f), tween(90), label = "L")
    val hasSound = frequency > 0f && noteName != "-"

    // Каждый сэмпл — пара (отклонение, есть ли звук). null-звук = разрыв (тишина).
    // Лента постоянно прокручивается: новый сэмпл добавляется каждые ~45мс,
    // даже в тишину (тогда звук=false), поэтому старый след всегда уезжает вниз.
    data class Sample(val dev: Float, val sound: Boolean)
    val tape = remember { mutableStateListOf<Sample>() }

    // Тикер прокрутки — добавляет сэмпл независимо от наличия звука
    val curDev by rememberUpdatedState(animDev)
    val curSound by rememberUpdatedState(hasSound)
    LaunchedEffect(Unit) {
        while (true) {
            tape.add(Sample(curDev, curSound))
            if (tape.size > 200) tape.removeAt(0)
            kotlinx.coroutines.delay(45)
        }
    }

    val indicatorColor = deviationColor(animDev)

    Canvas(modifier = Modifier.fillMaxWidth().height(460.dp)) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val maxOffsetX = w/2f - 50.dp.toPx()
        fun centsToX(cents: Float) = cx + (cents / 50f) * maxOffsetX

        // ── Фоновая сетка ──
        val gridColor = colors.textSecondary.copy(0.08f)
        val cell = 64.dp.toPx()
        var gx = cx % cell
        while (gx < w) { drawLine(gridColor, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f); gx += cell }
        var gy = 0f
        while (gy < h) { drawLine(gridColor, Offset(0f, gy), Offset(w, gy), strokeWidth = 1f); gy += cell }

        // ── Символы ♭ / ♯ ──
        val sc = android.graphics.Color.argb(120,(colors.textSecondary.red*255).toInt(),(colors.textSecondary.green*255).toInt(),(colors.textSecondary.blue*255).toInt())
        drawContext.canvas.nativeCanvas.drawText("♭", 36.dp.toPx(), 70.dp.toPx(),
            android.graphics.Paint().apply{color=sc;textSize=34.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;isAntiAlias=true})
        drawContext.canvas.nativeCanvas.drawText("♯", w - 36.dp.toPx(), 70.dp.toPx(),
            android.graphics.Paint().apply{color=sc;textSize=34.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;isAntiAlias=true})

        val circleY = 95.dp.toPx()
        val circleR = 46.dp.toPx()

        // ── Зелёная вертикальная линия-ориентир (0¢ = идеальный строй) ──
        val centerLineBot = h - 38.dp.toPx()
        // Свечение
        drawLine(Color(0xFF00FF66).copy(0.18f),
            Offset(cx, circleY + circleR), Offset(cx, centerLineBot),
            strokeWidth = 6.dp.toPx())
        // Сама линия
        drawLine(Color(0xFF00FF66).copy(0.55f),
            Offset(cx, circleY + circleR), Offset(cx, centerLineBot),
            strokeWidth = 2.dp.toPx())

        // ── Лента-самописец: голова (новое) сразу под кружком, уезжает вниз ──
        val traceTopY = circleY + circleR + 18.dp.toPx()
        val traceBotY = h - 38.dp.toPx()   // останавливаем над строкой частоты
        val stepY = 4.dp.toPx()             // шаг прокрутки на сэмпл
        if (tape.size > 1) {
            // Рисуем отрезками, разрывая на участках тишины
            var k = 0
            while (k < tape.size - 1) {
                val s0 = tape[tape.size - 1 - k]
                val s1 = tape[tape.size - 1 - (k+1)]
                val y0 = traceTopY + k * stepY
                val y1 = traceTopY + (k+1) * stepY
                if (y0 > traceBotY) break
                if (s0.sound && s1.sound) {
                    val x0 = centsToX(s0.dev)
                    val x1 = centsToX(s1.dev)
                    // Затухание к низу
                    val fade = (1f - k.toFloat() / tape.size).coerceIn(0.15f, 1f)
                    drawLine(deviationColor(s0.dev).copy(alpha = fade),
                        Offset(x0, y0), Offset(x1, y1),
                        strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                }
                k++
            }
        }

        // ── Кружок-указатель: ДВИЖЕТСЯ по горизонтали, рисует голову следа ──
        val headX = if (hasSound) centsToX(animDev) else cx
        // Носик-треугольник вниз (к началу следа)
        val nubBaseY = circleY + circleR - 2.dp.toPx()
        val nubTipY = circleY + circleR + 16.dp.toPx()
        val nub = androidx.compose.ui.graphics.Path().apply {
            moveTo(headX - 11.dp.toPx(), nubBaseY)
            lineTo(headX + 11.dp.toPx(), nubBaseY)
            lineTo(headX, nubTipY); close()
        }
        val circleStroke = if (hasSound) indicatorColor else Color.White
        drawPath(nub, color = circleStroke)
        drawCircle(colors.background, circleR, Offset(headX, circleY))
        drawCircle(circleStroke, circleR, Offset(headX, circleY), style = Stroke(width = 3.dp.toPx()))

        if (hasSound) {
            val wc = android.graphics.Color.argb(255,(circleStroke.red*255).toInt(),(circleStroke.green*255).toInt(),(circleStroke.blue*255).toInt())
            drawContext.canvas.nativeCanvas.drawText("$noteName",
                headX, circleY + 8.dp.toPx(),
                android.graphics.Paint().apply{color=wc;textSize=34.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT_BOLD;isAntiAlias=true})
            drawContext.canvas.nativeCanvas.drawText("$noteOctave",
                headX + 24.dp.toPx(), circleY - 10.dp.toPx(),
                android.graphics.Paint().apply{color=wc;textSize=16.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT_BOLD;isAntiAlias=true})

            // ── Эталонная частота струны (цель) — ВВЕРХУ, зелёным ──
            val inTune = kotlin.math.abs(deviation) <= 3f
            if (targetHz > 0f) {
                val gc = android.graphics.Color.argb(255,0,255,102)
                drawContext.canvas.nativeCanvas.drawText("⟶ ${"%.1f".format(targetHz)} Hz",
                    cx, 36.dp.toPx(),
                    android.graphics.Paint().apply{color=gc;textSize=20.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT_BOLD;isAntiAlias=true})
            }
            // ── Зелёная галочка ✓ когда струна настроена ──
            if (inTune) {
                val gc = android.graphics.Color.argb(255,0,255,102)
                drawContext.canvas.nativeCanvas.drawText("✓",
                    headX + circleR + 18.dp.toPx(), circleY + 10.dp.toPx(),
                    android.graphics.Paint().apply{color=gc;textSize=34.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT_BOLD;isAntiAlias=true;setShadowLayer(20f,0f,0f,gc)})
            }
            // ── Текущая фактическая частота — ВНИЗУ, по цвету отклонения ──
            val fc = android.graphics.Color.argb(255,(indicatorColor.red*255).toInt(),(indicatorColor.green*255).toInt(),(indicatorColor.blue*255).toInt())
            drawContext.canvas.nativeCanvas.drawText("${"%.1f".format(frequency)} Hz",
                cx, h - 10.dp.toPx(),
                android.graphics.Paint().apply{color=fc;textSize=24.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER;typeface=android.graphics.Typeface.DEFAULT_BOLD;isAntiAlias=true})
        }
    }
}

/** Линейная интерполяция двух цветов */
fun lerpColor(a: Color, b: Color, t: Float): Color {
    val tt = t.coerceIn(0f, 1f)
    return Color(
        red   = a.red   + (b.red   - a.red)   * tt,
        green = a.green + (b.green - a.green) * tt,
        blue  = a.blue  + (b.blue  - a.blue)  * tt,
        alpha = a.alpha + (b.alpha - a.alpha) * tt
    )
}

/** Цвет по отклонению в центах: зелёный (≤3¢) → жёлтый (≤10¢) → оранжевый (≤25¢) → красный (>25¢) */
fun deviationColor(cents: Float): Color {
    val abs = kotlin.math.abs(cents)
    return when {
        abs <= 3f  -> Color(0xFF00FF88)  // зелёный — в строе
        abs <= 10f -> lerpColor(Color(0xFF00FF88), Color(0xFFFFD400), (abs - 3f) / 7f)  // зелёный→жёлтый
        abs <= 25f -> lerpColor(Color(0xFFFFD400), Color(0xFFFF8C00), (abs - 10f) / 15f) // жёлтый→оранжевый
        else       -> lerpColor(Color(0xFFFF8C00), Color(0xFFFF3D00), ((abs - 25f) / 25f).coerceIn(0f, 1f)) // оранжевый→красный
    }
}

/**
 * Фиксированный цвет шкалы по позиции (центы от -50 до +50):
 * центр (±0) — зелёный, середина (±25) — оранжевый, края (±50) — красный.
 * Не зависит от текущего звука — это постоянная «карта точности».
 */
fun scalePositionColor(cents: Float): Color {
    val abs = kotlin.math.abs(cents).coerceIn(0f, 50f)
    return when {
        abs <= 6f  -> Color(0xFF00FF66)                                                  // насыщенный зелёный — центр (зона строя)
        abs <= 15f -> lerpColor(Color(0xFF00FF66), Color(0xFFFFD000), (abs - 6f) / 9f)    // зелёный→жёлтый
        abs <= 28f -> lerpColor(Color(0xFFFFD000), Color(0xFFFF8800), (abs - 15f) / 13f)  // жёлтый→оранжевый
        abs <= 40f -> lerpColor(Color(0xFFFF8800), Color(0xFFFF3300), (abs - 28f) / 12f)  // оранжевый→красный
        else       -> Color(0xFFFF1500)                                                  // ярко-красный — края (сильное отклонение)
    }
}

private val NOTE_ORDER = listOf("C","C#","D","D#","E","F","F#","G","G#","A","A#","B")
private fun noteNameFromMidi(midi: Int): String = NOTE_ORDER[midi % 12]

// ───────────────────────────────────────────────
// ───────────────────────────────────────────────
// Диалог настроек
// ───────────────────────────────────────────────

@Composable
fun SettingsDialog(
    colors: ThemeColors, strings: Strings,
    referenceA4: Float, appTheme: AppTheme, appLanguage: AppLanguage,
    displayMode: DisplayMode,
    sensitivityLevel: SensitivityLevel,
    gaugeStyle: GaugeStyle,
    onReferenceA4Change: (Float) -> Unit,
    onThemeChange: (AppTheme) -> Unit, onLanguageChange: (AppLanguage) -> Unit,
    onDisplayModeChange: (DisplayMode) -> Unit,
    onSensitivityChange:  (SensitivityLevel) -> Unit,
    onGaugeStyleChange: (GaugeStyle) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = colors.surface, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(24.dp).verticalScroll(rememberScrollState())) {
                Text(strings.settings, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.text)
                Spacer(Modifier.height(20.dp))

                // ── Эталон A4 — расширенный диапазон 415–466 Hz ──
                Text("${strings.referenceA4}: ${"%.1f".format(referenceA4)} Hz", color = colors.text, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Slider(referenceA4, onReferenceA4Change, valueRange = 415f..466f, steps = 101,
                    colors = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("415", fontSize = 10.sp, color = colors.textSecondary)
                    Text("432", fontSize = 10.sp, color = colors.textSecondary)
                    Text("440 (${strings.standard})", fontSize = 10.sp, color = colors.textSecondary)
                    Text("450", fontSize = 10.sp, color = colors.textSecondary)
                    Text("466", fontSize = 10.sp, color = colors.textSecondary)
                }
                Spacer(Modifier.height(20.dp))

                // ── Режим отображения ──
                Text(strings.displayMode, color = colors.text, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(DisplayMode.CENTS to strings.displayCents, DisplayMode.HZ to strings.displayHz).forEach { (mode, label) ->
                        val isSel = mode == displayMode
                        Box(Modifier.weight(1f).background(if(isSel) colors.accent.copy(.2f) else colors.divider, RoundedCornerShape(8.dp))
                            .clickable { onDisplayModeChange(mode) }.padding(vertical = 10.dp), Alignment.Center) {
                            Text(label, color=if(isSel) colors.accent else colors.textSecondary, fontSize=13.sp,
                                fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal, textAlign=TextAlign.Center)
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))

                // ── Стиль шкалы ──
                Text(strings.gaugeStyle, color = colors.text, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(GaugeStyle.STYLE_2 to strings.gaugeStyle1, GaugeStyle.STYLE_3 to strings.gaugeStyle2).forEach { (style, label) ->
                        val isSel = style == gaugeStyle
                        Box(Modifier.weight(1f).background(if(isSel) colors.accent.copy(.2f) else colors.divider, RoundedCornerShape(8.dp))
                            .clickable { onGaugeStyleChange(style) }.padding(vertical = 10.dp), Alignment.Center) {
                            Text(label, color=if(isSel) colors.accent else colors.textSecondary, fontSize=13.sp,
                                fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal, textAlign=TextAlign.Center)
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))

                // ── Чувствительность ──
                Text(strings.sensitivity, color = colors.text, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        SensitivityLevel.LOW to strings.sensLow,
                        SensitivityLevel.MEDIUM to strings.sensMedium,
                        SensitivityLevel.HIGH to strings.sensHigh,
                        SensitivityLevel.MAX to strings.sensMax
                    ).forEach { (level, label) ->
                        val isSel = level == sensitivityLevel
                        Box(Modifier.weight(1f).background(if(isSel) colors.accent.copy(.2f) else colors.divider, RoundedCornerShape(8.dp))
                            .clickable { onSensitivityChange(level) }.padding(vertical = 10.dp), Alignment.Center) {
                            Text(label, color=if(isSel) colors.accent else colors.textSecondary, fontSize=12.sp,
                                fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal, textAlign=TextAlign.Center)
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))

                // ── Язык ──
                Text(strings.language, color = colors.text, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                AppLanguage.entries.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { lang -> val isSel=lang==appLanguage; Box(Modifier.weight(1f).background(if(isSel) colors.accent.copy(.2f) else colors.divider, RoundedCornerShape(8.dp)).clickable{onLanguageChange(lang)}.padding(vertical=8.dp), Alignment.Center){Column(horizontalAlignment=Alignment.CenterHorizontally){Text(lang.flag, fontSize=20.sp);Text(lang.nativeName.take(6), color=if(isSel) colors.accent else colors.textSecondary, fontSize=9.sp, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal, textAlign=TextAlign.Center)}} }
                        repeat(4-row.size){Spacer(Modifier.weight(1f))}
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Spacer(Modifier.height(20.dp))

                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent,
                        contentColor = Color.Black)) {
                    Text(strings.done, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                // Код открыт под GPL-3.0 (из-за TarsosDSP) — ссылка обязана быть на виду.
                val uriHandler = LocalUriHandler.current
                Spacer(Modifier.height(10.dp))
                Text("${sourceCodeLabel(appLanguage)} · GPL-3.0", fontSize = 12.sp, color = colors.accent,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                        .clickable { runCatching { uriHandler.openUri(SOURCE_CODE_URL) } }
                        .padding(vertical = 6.dp))
            }
        }
    }
}

/**
 * Адрес открытого исходного кода. Приложение использует TarsosDSP (GPL-3.0), поэтому
 * код всего приложения открыт под той же лицензией, а ссылка видна в настройках.
 */
const val SOURCE_CODE_URL = "https://github.com/bogdanbobok333/TunerPro-Windows/tree/main/android"

/** Подпись ссылки на исходный код в настройках. */
fun sourceCodeLabel(lang: AppLanguage): String = when (lang) {
    AppLanguage.RU -> "Исходный код"
    AppLanguage.EN -> "Source code"
    AppLanguage.UK -> "Вихідний код"
    AppLanguage.DE -> "Quellcode"
    AppLanguage.FR -> "Code source"
    AppLanguage.ES -> "Código fuente"
    AppLanguage.PT -> "Código-fonte"
    AppLanguage.PL -> "Kod źródłowy"
    AppLanguage.CS -> "Zdrojový kód"
    AppLanguage.AR -> "الشيفرة المصدرية"
    AppLanguage.ZH -> "源代码"
    AppLanguage.JA -> "ソースコード"
    AppLanguage.IT -> "Codice sorgente"
    AppLanguage.EL -> "Πηγαίος κώδικας"
    AppLanguage.NO -> "Kildekode"
    AppLanguage.SV -> "Källkod"
    AppLanguage.RO -> "Cod sursă"
    AppLanguage.HI -> "सोर्स कोड"
    AppLanguage.TR -> "Kaynak kodu"
    AppLanguage.ID -> "Kode sumber"
}

// ───────────────────────────────────────────────
// Музыкальная логика
// ───────────────────────────────────────────────

data class NoteResult(val note: String, val octave: Int, val cents: Float)

fun getNoteOctaveAndCents(frequency: Float, referenceA4: Float = 440f): NoteResult {
    if (frequency < 20f) return NoteResult("-", 0, 0f)
    val notes = arrayOf("C","C#","D","D#","E","F","F#","G","G#","A","A#","B")
    val n = 12 * log2(frequency / referenceA4.toDouble()) + 69
    val roundedN = n.roundToInt()
    val noteIndex = (roundedN % 12).let { if (it < 0) it + 12 else it }
    return NoteResult(notes[noteIndex], (roundedN/12)-1, ((n-roundedN)*100).toFloat())
}

private val NOTE_NAMES_FREQ = listOf("C","C#","D","D#","E","F","F#","G","G#","A","A#","B")

private val FLAT_TO_SHARP = mapOf(
    "Db" to "C#", "Eb" to "D#", "Fb" to "E", "Gb" to "F#",
    "Ab" to "G#", "Bb" to "A#", "Cb" to "B"
)

fun noteToFrequency(note: String, octave: Int, referenceA4: Float = 440f): Float {
    val canonical = FLAT_TO_SHARP[note] ?: note
    val noteIndex = NOTE_NAMES_FREQ.indexOf(canonical).takeIf { it >= 0 } ?: return 0f
    val midi = (octave + 1) * 12 + noteIndex
    return (referenceA4 * Math.pow(2.0, (midi - 69) / 12.0)).toFloat()
}

fun frequencyToCents(actual: Float, target: Float): Float {
    if (target <= 0f || actual <= 0f) return 0f
    return (1200 * log2(actual / target.toDouble())).toFloat()
}

val GUSLI_OPTIONS_DEFINED   = listOf(7, 11, 15, 22)
val KOBZA_OPTIONS_DEFINED   = listOf(8, 12, 20)
val BANDURA_OPTIONS_DEFINED = listOf(12, 21, 31, 55)
