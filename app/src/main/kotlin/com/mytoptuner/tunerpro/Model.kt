package com.mytoptuner.tunerpro

import androidx.compose.ui.graphics.Color
import be.tarsos.dsp.AudioEvent
import be.tarsos.dsp.AudioProcessor
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Модель тюнера: перенесена из Android-версии (MainActivity.kt) без изменений логики —
 * строи, фильтр показаний, алгоритм YIN, переводы, музыкальные расчёты.
 */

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
        "Хромат.","Гитара","Бас","Укулеле","Скрипка","Виолон.","К.Бас","Аккорд.","Саксоф.","Пианино","Арфа","Банджо","Мандол.","Флейта","Труба","Кларн.","Тромб.","Гусли","Кобза","Бандура","Чувствительность","Низкая","Средняя","Высокая","Макс.","Октава","Алгоритм","Шкала","Шкала 1","Шкала 2","Шкала 3","Стрелка прыгает? Выберите средний или низкий уровень чувствительности или перейдите на другой алгоритм","Авто","Фиксация","5¢ все","Вкл","Без","Метроном","Темп","Размер","Наши приложения","Открыть в Microsoft Store","Список приложений пока пуст")
    AppLanguage.EN -> Strings("Settings","Reference A4","standard","Language","Theme","Dark","Light","Done","Live, Laugh, Love","str.","Tuning","Display","Cents","Hertz",
        "Chromat.","Guitar","Bass","Ukulele","Violin","Cello","D.Bass","Accord.","Saxoph.","Piano","Harp","Banjo","Mandol.","Flute","Trumpet","Clarin.","Trombon.","Gusli","Kobza","Bandura","Sensitivity","Low","Medium","High","Max","Octave","Algorithm","Scale","Scale 1","Scale 2","Scale 3","Needle jumping? Choose medium or low sensitivity or switch to another algorithm","Auto","Lock","5¢ all","On","Off","Metronome","Tempo","Beat","Our apps","Open in Microsoft Store","The list of apps is empty for now")
    AppLanguage.UK -> Strings("Налашт.","Еталон A4","стандарт","Мова","Тема","Темна","Світла","Готово","Живіть, Смійтесь, Кохайте","стр.","Строй","Відображення","Центи","Герци",
        "Хромат.","Гітара","Бас","Укулеле","Скрипка","Віолон.","К.Бас","Акорд.","Саксоф.","Піаніно","Арфа","Банджо","Мандол.","Флейта","Труба","Клар.","Тромб.","Гуслі","Кобза","Бандура","Чутливість","Низька","Середня","Висока","Макс.","Октава","Алгоритм","Шкала","Шкала 1","Шкала 2","Шкала 3","Стрілка стрибає? Виберіть середній або низький рівень чутливості або перейдіть на інший алгоритм","Авто","Фіксація","5¢ всі","Увімк","Без","Метроном","Темп","Розмір","Наші додатки","Відкрити в Microsoft Store","Список додатків поки порожній")
    AppLanguage.DE -> Strings("Einst.","Referenz A4","Standard","Sprache","Thema","Dunkel","Hell","Fertig","Leben, Lachen, Lieben","Sait.","Stimmung","Anzeige","Cent","Hertz",
        "Chromat.","Gitarre","Bass","Ukulele","Geige","Cello","K.Bass","Akkord.","Saxoph.","Klavier","Harfe","Banjo","Mandol.","Flöte","Trompet.","Klarin.","Posaune","Gusli","Kobza","Bandura","Empfindlichk.","Niedrig","Mittel","Hoch","Max","Oktave","Algorithmus","Skala","Skala 1","Skala 2","Skala 3","Zeiger springt? Wählen Sie mittlere oder niedrige Empfindlichkeit oder einen anderen Algorithmus","Auto","Fixierung","5¢ alle","Ein","Aus","Metronom","Tempo","Takt","Unsere Apps","In Microsoft Store öffnen","Die App-Liste ist noch leer")
    AppLanguage.FR -> Strings("Réglages","Référence A4","standard","Langue","Thème","Sombre","Clair","Terminé","Vivre, Rire, Aimer","cor.","Accord.","Affichage","Cents","Hertz",
        "Chromat.","Guitare","Basse","Ukulélé","Violon","Violon.","C.Basse","Accord.","Saxoph.","Piano","Harpe","Banjo","Mandol.","Flûte","Trompet.","Clarin.","Trombon.","Gousli","Kobza","Bandoura","Sensibilité","Basse","Moyenne","Haute","Max","Octave","Algorithme","Cadran","Cadran 1","Cadran 2","Cadran 3","Aiguille instable ? Choisissez une sensibilité moyenne ou basse ou changez d\"algorithme","Auto","Fixation","5¢ tous","Oui","Non","Métronome","Tempo","Mesure","Nos applications","Ouvrir dans Microsoft Store","La liste des applications est encore vide")
    AppLanguage.ES -> Strings("Ajustes","Referencia A4","estándar","Idioma","Tema","Oscuro","Claro","Listo","Vivir, Reír, Amar","cuer.","Afinación","Pantalla","Cents","Hertz",
        "Cromat.","Guitarra","Bajo","Ukulele","Violín","Chelo","C.Bajo","Acordeón","Saxofón","Piano","Arpa","Banjo","Mandol.","Flauta","Trompeta","Clarin.","Trombón","Gusli","Kobza","Bandura","Sensibilidad","Baja","Media","Alta","Máx.","Octava","Algoritmo","Escala","Escala 1","Escala 2","Escala 3","¿La aguja salta? Elija sensibilidad media o baja o cambie de algoritmo","Auto","Fijación","5¢ todas","Sí","No","Metrónomo","Tempo","Compás","Nuestras apps","Abrir en Microsoft Store","La lista de aplicaciones aún está vacía")
    AppLanguage.PT -> Strings("Config.","Referência A4","padrão","Idioma","Tema","Escuro","Claro","Pronto","Viver, Rir, Amar","cor.","Afinação","Exibição","Cents","Hertz",
        "Cromat.","Guitarra","Baixo","Ukulele","Violino","Violon.","C.Baixo","Acordeão","Saxofone","Piano","Harpa","Banjo","Mandol.","Flauta","Trompete","Clarin.","Trombone","Gusli","Kobza","Bandura","Sensibilidade","Baixa","Média","Alta","Máx.","Oitava","Algoritmo","Escala","Escala 1","Escala 2","Escala 3","Agulha pulando? Escolha sensibilidade média ou baixa ou mude de algoritmo","Auto","Fixação","5¢ todas","Sim","Não","Metrônomo","Tempo","Compasso","Nossos apps","Abrir no Microsoft Store","A lista de aplicativos ainda está vazia")
    AppLanguage.PL -> Strings("Ustaw.","Wzorzec A4","standard","Język","Motyw","Ciemny","Jasny","Gotowe","Żyj, Śmiej się, Kochaj","str.","Strój","Wyświetl.","Centy","Herce",
        "Chromat.","Gitara","Bas","Ukulele","Skrzypce","Wiolonc.","K.Bas","Akordeon","Saksofon","Pianino","Harfa","Banjo","Mandol.","Flet","Trąbka","Klarne.","Puzon","Gusli","Kobza","Bandura","Czułość","Niska","Średnia","Wysoka","Maks.","Oktawa","Algorytm","Skala","Skala 1","Skala 2","Skala 3","Wskazówka skacze? Wybierz średnią lub niską czułość albo zmień algorytm","Auto","Blokada","5¢ wsz.","Wł","Bez","Metronom","Tempo","Metrum","Nasze aplikacje","Otwórz w Microsoft Store","Lista aplikacji jest na razie pusta")
    AppLanguage.CS -> Strings("Nastav.","Reference A4","standard","Jazyk","Téma","Tmavé","Světlé","Hotovo","Žijte, Smějte se, Milujte","str.","Ladění","Zobrazení","Centy","Hertz",
        "Chromat.","Kytara","Baskyt.","Ukulele","Housle","Violonc.","K.Basa","Akordeon","Saxofon","Klavír","Harfa","Banjo","Mandol.","Flétna","Trubka","Klarin.","Pozoun","Gusli","Kobza","Bandura","Citlivost","Nízká","Střední","Vysoká","Max.","Oktáva","Algoritmus","Stupnice","Stupnice 1","Stupnice 2","Stupnice 3","Ručička skáče? Zvolte střední nebo nízkou citlivost nebo přepněte algoritmus","Auto","Fixace","5¢ vše","Zap","Bez","Metronom","Tempo","Takt","Naše aplikace","Otevřít v Microsoft Store","Seznam aplikací je zatím prázdný")
    AppLanguage.AR -> Strings("إعدادات","مرجع A4","قياسي","اللغة","المظهر","داكن","فاتح","تم","عش، اضحك، أحبّ","وتر","ضبط","العرض","سنت","هرتز",
        "كروماتي","جيتار","باس","يوكيليلي","كمان","تشيلو","كمان كبير","أكورديون","ساكسفون","بيانو","قيثارة","بانجو","ماندولين","ناي","ترومبيت","كلارينيت","ترومبون","غوسلي","كوبزا","باندورا","الحساسية","منخفضة","متوسطة","عالية","قصوى","أوكتاف","خوارزمية","المقياس","المقياس 1","المقياس 2","المقياس 3","المؤشر يقفز؟ اختر حساسية متوسطة أو منخفضة أو غيّر الخوارزمية","تلقائي","تثبيت","5¢ الكل","تشغيل","بدون","مترونوم","الإيقاع","الميزان","تطبيقاتنا","فتح في Microsoft Store","قائمة التطبيقات فارغة حالياً")
    AppLanguage.ZH -> Strings("设置","参考音 A4","标准","语言","主题","深色","浅色","完成","生活，欢笑，爱","弦","调弦","显示","音分","赫兹",
        "半音阶","吉他","贝斯","尤克里里","小提琴","大提琴","低音提琴","手风琴","萨克斯","钢琴","竖琴","班卓琴","曼陀林","长笛","小号","单簧管","长号","古斯利","科布扎","班杜拉","灵敏度","低","中","高","最高","八度","算法","刻度","刻度 1","刻度 2","刻度 3","指针跳动？选择中或低灵敏度或切换其他算法","自动","锁定","5¢ 全部","开","关","节拍器","速度","拍号","我们的应用","在 Microsoft Store 中打开","应用列表暂时为空")
    AppLanguage.JA -> Strings("設定","基準音 A4","標準","言語","テーマ","ダーク","ライト","完了","生きて、笑って、愛して","弦","チューニング","表示","セント","ヘルツ",
        "半音階","ギター","ベース","ウクレレ","バイオリン","チェロ","コントラバス","アコーディオン","サックス","ピアノ","ハープ","バンジョー","マンドリン","フルート","トランペット","クラリネット","トロンボーン","グースリ","コブザ","バンドゥーラ","感度","低","中","高","最大","オクターブ","アルゴリズム","スケール","スケール 1","スケール 2","スケール 3","針が揺れる？感度を中または低にするか別のアルゴリズムに切り替えてください","自動","固定","5¢ 全","オン","無","メトロノーム","テンポ","拍子","私たちのアプリ","Microsoft Store で開く","アプリのリストはまだ空です")
    AppLanguage.IT -> Strings("Impost.","Riferim. A4","standard","Lingua","Tema","Scuro","Chiaro","Fatto","Vivi, Ridi, Ama","cord.","Accordatura","Visualiz.","Cent","Hertz",
        "Cromat.","Chitarra","Basso","Ukulele","Violino","Violon.","C.Basso","Fisarm.","Sassofono","Pianoforte","Arpa","Banjo","Mandol.","Flauto","Tromba","Clarin.","Trombone","Gusli","Kobza","Bandura","Sensibilità","Bassa","Media","Alta","Max","Ottava","Algoritmo","Scala","Scala 1","Scala 2","Scala 3","L\"ago salta? Scegli sensibilità media o bassa o cambia algoritmo","Auto","Fissaggio","5¢ tutte","Sì","No","Metronomo","Tempo","Battuta","Le nostre app","Apri su Microsoft Store","L’elenco delle app è ancora vuoto")
    AppLanguage.EL -> Strings("Ρυθμίσ.","Αναφορά A4","πρότυπο","Γλώσσα","Θέμα","Σκοτεινό","Φωτεινό","Τέλος","Ζεις, Γελάς, Αγαπάς","χορδ.","Κούρδισμα","Εμφάνιση","Cents","Hertz",
        "Χρωματ.","Κιθάρα","Μπάσο","Ουκουλέλε","Βιολί","Τσέλο","Κοντραμπ.","Ακορντεόν","Σαξόφωνο","Πιάνο","Άρπα","Μπάντζο","Μαντολ.","Φλάουτο","Τρομπέτα","Κλαρίν.","Τρομπόνι","Γκούσλι","Κόμπζα","Μπαντούρα","Ευαισθησία","Χαμηλή","Μέτρια","Υψηλή","Μέγ.","Οκτάβα","Αλγόριθμος","Κλίμακα","Κλίμακα 1","Κλίμακα 2","Κλίμακα 3","Πηδάει η βελόνα; Επιλέξτε μέτρια ή χαμηλή ευαισθησία ή αλλάξτε αλγόριθμο","Αυτό","Σταθερ.","5¢ όλες","Ναι","Όχι","Μετρονόμος","Ρυθμός","Μέτρο","Οι εφαρμογές μας","Άνοιγμα στο Microsoft Store","Η λίστα εφαρμογών είναι ακόμη κενή")
    AppLanguage.NO -> Strings("Innstill.","Referanse A4","standard","Språk","Tema","Mørk","Lys","Ferdig","Lev, Latter, Kjærlighet","str.","Stemming","Visning","Cent","Hertz",
        "Kromat.","Gitar","Bass","Ukulele","Fiolin","Cello","Kontrabass","Trekkspill","Saksofon","Piano","Harpe","Banjo","Mandol.","Fløyte","Trompet","Klarinett","Trombone","Gusli","Kobza","Bandura","Sensitivitet","Lav","Middels","Høy","Maks.","Oktav","Algoritme","Skala","Skala 1","Skala 2","Skala 3","Hopper nålen? Velg middels eller lav følsomhet eller bytt algoritme","Auto","Lås","5¢ alle","På","Av","Metronom","Tempo","Takt","Våre apper","Åpne i Microsoft Store","Applisten er tom foreløpig")
    AppLanguage.SV -> Strings("Inställn.","Referens A4","standard","Språk","Tema","Mörkt","Ljust","Klar","Lev, Skratta, Älska","str.","Stämning","Visning","Cent","Hertz",
        "Kromat.","Gitarr","Bas","Ukulele","Violin","Cello","Kontrabas","Dragspel","Saxofon","Piano","Harpa","Banjo","Mandol.","Flöjt","Trumpet","Klarinett","Trombon","Gusli","Kobza","Bandura","Känslighet","Låg","Medel","Hög","Max","Oktav","Algoritm","Skala","Skala 1","Skala 2","Skala 3","Hoppar nålen? Välj medel eller låg känslighet eller byt algoritm","Auto","Lås","5¢ alla","På","Av","Metronom","Tempo","Takt","Våra appar","Öppna i Microsoft Store","Applistan är tom än så länge")
    AppLanguage.RO -> Strings("Setări","Referință A4","standard","Limbă","Temă","Întunecat","Luminos","Gata","Trăiește, Râzi, Iubește","cord.","Acordaj","Afișare","Cenți","Hertz",
        "Cromat.","Chitară","Bas","Ukulele","Vioară","Violoncel","Contrabas","Acordeon","Saxofon","Pian","Harpă","Banjo","Mandol.","Flaut","Trompetă","Clarinet","Trombon","Gusli","Kobza","Bandura","Sensibilitate","Joasă","Medie","Înaltă","Max.","Octava","Algoritm","Scală","Scală 1","Scală 2","Scală 3","Acul sare? Alegeți sensibilitate medie sau joasă sau schimbați algoritmul","Auto","Fixare","5¢ toate","Pornit","Fără","Metronom","Tempo","Măsură","Aplicațiile noastre","Deschide în Microsoft Store","Lista de aplicații este încă goală")
    AppLanguage.HI -> Strings("सेटिंग्स","संदर्भ A4","मानक","भाषा","थीम","डार्क","लाइट","ठीक है","जियो, हँसो, प्यार करो","तार","ट्यूनिंग","प्रदर्शन","सेंट","हर्ट्ज",
        "क्रोमैट.","गिटार","बास","यूकुलेले","वायलिन","चेलो","डबल बास","अकॉर्डियन","सैक्सोफोन","पियानो","हार्प","बैंजो","मैंडोलिन","बाँसुरी","तुरही","क्लैरिनेट","ट्रॉम्बोन","गुस्ली","कोब्ज़ा","बंदुरा","संवेदनशीलता","कम","मध्यम","उच्च","अधिकतम","सप्तक","एल्गोरिदम","स्केल","स्केल 1","स्केल 2","स्केल 3","सुई कूद रही है? मध्यम या कम संवेदनशीलता चुनें या दूसरा एल्गोरिदम आज़माएं","स्वतः","फिक्स","5¢ सभी","चालू","बंद","मेट्रोनोम","गति","ताल","हमारे ऐप्स","Microsoft Store में खोलें","ऐप्स की सूची अभी खाली है")
    AppLanguage.TR -> Strings("Ayarlar","Referans A4","standart","Dil","Tema","Koyu","Açık","Tamam","Yaşa, Gül, Sev","tel","Akort","Görüntüleme","Sent","Hertz",
        "Kromat.","Gitar","Bas","Ukulele","Keman","Viyolonsel","Kontrbas","Akordeon","Saksofon","Piyano","Arp","Banjo","Mandol.","Flüt","Trompet","Klarnet","Trombon","Gusli","Kobza","Bandura","Hassasiyet","Düşük","Orta","Yüksek","Maks.","Oktav","Algoritma","Kadran","Kadran 1","Kadran 2","Kadran 3","İğne zıplıyor mu? Orta veya düşük hassasiyet seçin veya başka algoritmaya geçin","Oto","Sabit","5¢ tüm","Açık","Yok","Metronom","Tempo","Ölçü","Uygulamalarımız","Microsoft Store’da aç","Uygulama listesi şimdilik boş")
    AppLanguage.ID -> Strings("Pengatur.","Referensi A4","standar","Bahasa","Tema","Gelap","Terang","Selesai","Hidup, Tertawa, Cinta","senar","Penalaan","Tampilan","Sen","Hertz",
        "Kromat.","Gitar","Bass","Ukulele","Biola","Cello","Kontrabas","Akordeon","Saksofon","Piano","Harpa","Banjo","Mandol.","Seruling","Terompet","Klarinet","Trombon","Gusli","Kobza","Bandura","Sensitivitas","Rendah","Sedang","Tinggi","Maks.","Oktaf","Algoritma","Skala","Skala 1","Skala 2","Skala 3","Jarum melompat? Pilih sensitivitas sedang atau rendah atau ganti algoritma","Otomatis","Kunci","5¢ semua","Aktif","Mati","Metronom","Tempo","Birama","Aplikasi kami","Buka di Microsoft Store","Daftar aplikasi masih kosong")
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
