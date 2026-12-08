package com.mytoptuner.tunerpro

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import be.tarsos.dsp.AudioDispatcher
import be.tarsos.dsp.AudioEvent
import be.tarsos.dsp.pitch.PitchDetectionResult
import be.tarsos.dsp.pitch.PitchProcessor
import com.mytoptuner.tunerpro.platform.LanguageFlag
import com.mytoptuner.tunerpro.platform.appScrollbarStyle
import com.mytoptuner.tunerpro.platform.drawCenteredText
import com.mytoptuner.tunerpro.platform.openUri
import com.mytoptuner.tunerpro.platform.verticalScrollWithBar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Какой экран поверх главного открыт. */
enum class Overlay { NONE, SETTINGS, METRONOME, MORE_APPS }

/**
 * Состояние для снимков в Store: экран рисуется без микрофона с заданной нотой.
 * В обычной работе null.
 */
data class TunerDemo(
    val frequency: Float,
    val instrument: String = "guitar",
    val gaugeStyle: GaugeStyle = GaugeStyle.STYLE_2,
    val overlay: Overlay = Overlay.NONE,
    val metronomeBpm: Int = 120,
    val metronomeBeat: Int = -1,
)

@Composable
fun TunerApp(fixedLanguage: AppLanguage? = null, demo: TunerDemo? = null) {
    var appTheme    by remember { mutableStateOf(AppTheme.DARK) }
    var storedLanguage by rememberStoredEnum("language", languageFromSystem())
    val appLanguage = fixedLanguage ?: storedLanguage
    val colors  = themeColors(appTheme)
    val strings = localize(appLanguage)
    // Материальные компоненты (диалоги, ползунки) — в цветах самого тюнера.
    val scheme = darkColorScheme(
        primary = colors.accent, onPrimary = Color.Black,
        background = colors.background, surface = colors.surface,
        onBackground = colors.text, onSurface = colors.text,
        surfaceVariant = colors.card, onSurfaceVariant = colors.textSecondary,
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalScrollbarStyle provides appScrollbarStyle()) {
            Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
                TunerScreen(colors, strings, desktopStrings(appLanguage), appTheme, appLanguage,
                    { appTheme = it }, { storedLanguage = it }, demo)
            }
        }
    }
}

// ───────────────────────────────────────────────
// Главный экран
// ───────────────────────────────────────────────

@Composable
fun TunerScreen(
    colors: ThemeColors, strings: Strings, desk: DesktopStrings,
    appTheme: AppTheme, appLanguage: AppLanguage,
    onThemeChange: (AppTheme) -> Unit, onLanguageChange: (AppLanguage) -> Unit,
    demo: TunerDemo? = null,
) {
    // Разрешения на ПК не спрашивают: микрофон открывается сразу, проблемы видны плашкой.
    var micProblem         by remember { mutableStateOf(MicProblem.NONE) }
    var micAttempt         by remember { mutableIntStateOf(0) }
    var referenceA4        by rememberStoredFloat("referenceA4", 440f)
    var overlay            by remember { mutableStateOf(demo?.overlay ?: Overlay.NONE) }
    var selectedInstrumentKey by rememberStored("instrument", demo?.instrument ?: "guitar", { it }, { it })
    val selectedInstrument = VISIBLE_INSTRUMENTS.firstOrNull { it.key == (demo?.instrument ?: selectedInstrumentKey) } ?: VISIBLE_INSTRUMENTS[0]
    var autoMode           by rememberStoredBoolean("autoMode", true)
    var lockedString       by remember { mutableStateOf<InstrumentString?>(null) }

    // Режим отображения
    var displayMode        by rememberStoredEnum("displayMode", DisplayMode.CENTS)
    // Чувствительность
    var sensitivityLevel   by rememberStoredEnum("sensitivity", SensitivityLevel.MEDIUM)
    // Автовыбор чувствительности (по умолчанию включён)
    var autoSensitivity    by rememberStoredBoolean("autoSensitivity", true)
    // Режим защёлки на ноту (по умолчанию — 5¢ для всех струн)
    var snapMode           by rememberStoredEnum("snapMode", SnapMode.MIXED)
    // Алгоритм
    var pitchAlgorithm     by rememberStoredEnum("algorithm", PitchAlgorithm.TARSOS_YIN)
    // Стиль шкалы
    var storedGaugeStyle   by rememberStoredEnum("gaugeStyle", GaugeStyle.STYLE_2)
    val gaugeStyle = demo?.gaugeStyle ?: storedGaugeStyle

    var guitarStringCount    by rememberStoredInt("guitarStrings", 6)
    var selectedGuitarTuning by rememberStored("guitarTuning", GUITAR_TUNINGS.first(), { it.id }, { id -> GUITAR_TUNINGS.firstOrNull { it.id == id } })
    var guitarCategory       by remember { mutableStateOf(selectedGuitarTuning.category) }
    var bassStringCount    by rememberStoredInt("bassStrings", 4)
    var selectedBassTuning by rememberStored("bassTuning", BASS_TUNINGS.first(), { it.id }, { id -> BASS_TUNINGS.firstOrNull { it.id == id } })
    var bassCategory       by remember { mutableStateOf(selectedBassTuning.category) }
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

    // Демонстрационная нота для снимков: те же расчёты, что и для звука с микрофона.
    val demoNote = demo?.takeIf { it.frequency > 0f }?.let { getNoteOctaveAndCents(it.frequency, 440f) }
    var frequency      by remember { mutableFloatStateOf(demo?.frequency ?: 0f) }
    var noteName       by remember { mutableStateOf(demoNote?.note ?: "-") }
    var noteOctave     by remember { mutableIntStateOf(demoNote?.octave ?: 0) }
    var centsDeviation by remember { mutableFloatStateOf(demoNote?.cents ?: 0f) }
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

    DisposableEffect(micAttempt, pitchAlgorithm) {
        smoother.reset()
        val d = if (demo == null) openMicrophone() else null
        micProblem = if (demo == null && d == null) MicProblem.MISSING else MicProblem.NONE
        if (d != null) {
            d.addAudioProcessor(SilenceWatch { micProblem = it })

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
            Thread(d, "TarsosDSP-Audio").apply { isDaemon = true }.start()
        }
        onDispose { d?.stop(); dispatcher = null; smoother.reset() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            // Кнопка «Наши приложения» видна, только когда есть что показать (без сети, по файлам).
            val hasMoreApps = remember { MoreApps.hasApps() }
            TopBar(colors, strings, autoMode, { autoMode = !autoMode; if (autoMode) lockedString = null },
                { overlay = Overlay.METRONOME }, if (hasMoreApps) ({ overlay = Overlay.MORE_APPS }) else null) { overlay = Overlay.SETTINGS }
            InstrumentSelector(VISIBLE_INSTRUMENTS, selectedInstrument, colors, strings) {
                selectedInstrumentKey = it.key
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

            // ── Нет звука с микрофона: на ПК вместо системного запроса разрешения ──
            if (micProblem != MicProblem.NONE) {
                Row(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .background(Color(0xFFFF8C00).copy(.15f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("🎤", fontSize = 18.sp)
                    Spacer(Modifier.width(10.dp))
                    Text(if (micProblem == MicProblem.SILENT) desk.micBlocked else desk.micMissing,
                        fontSize = 12.sp, color = Color(0xFFFFBB55), modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(10.dp))
                    if (micProblem == MicProblem.SILENT) {
                        TextButton(onClick = { openUri("ms-settings:privacy-microphone") }) {
                            Text(desk.openSettings, color = colors.accent, fontWeight = FontWeight.Bold)
                        }
                    }
                    TextButton(onClick = { micAttempt++ }) {
                        Text(desk.retry, color = colors.accent, fontWeight = FontWeight.Bold)
                    }
                }
            }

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
                // Шкала по центру. На телефоне она 340 dp; в окне ПК — сколько позволяет высота,
                // а по бокам остаётся место для блоков настроек.
                BoxWithConstraints(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val dial = minOf(340.dp, maxHeight - 90.dp, maxWidth - 300.dp).coerceAtLeast(180.dp)
                    when (gaugeStyle) {
                        GaugeStyle.STYLE_2 -> TunerArcGaugeClassic(
                            modifier = Modifier.offset(y = 12.dp).size(dial),
                            deviation = centsDeviation, frequency = frequency, colors = colors,
                            noteName = noteName, noteOctave = noteOctave,
                            targetHz = if (noteName != "-") {
                                if (lockedString != null) noteToFrequency(lockedString!!.note, lockedString!!.octave, referenceA4)
                                else noteToFrequency(noteName, noteOctave, referenceA4)
                            } else 0f
                        )
                        GaugeStyle.STYLE_3 -> TunerLinearTrace(
                            modifier = Modifier.width(minOf(560.dp, maxWidth - 300.dp).coerceAtLeast(260.dp)).fillMaxHeight(),
                            demoTrace = demo != null,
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
                                TickBox(isSel, if (isSel) colors.accent else colors.textSecondary)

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
                        listOf(PitchAlgorithm.TARSOS_YIN to "${strings.algorithm} T", PitchAlgorithm.PURE_YIN to "${strings.algorithm} Y").forEach { (algo, label) ->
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
                            TickBox(autoSensitivity, if (autoSensitivity) colors.accent else colors.textSecondary)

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
                color = colors.textSecondary.copy(alpha = 0.5f), modifier = Modifier.padding(bottom = 10.dp))
        }
        if (overlay == Overlay.SETTINGS) {
            SettingsDialog(
                colors = colors, strings = strings, desk = desk,
                referenceA4 = referenceA4, appTheme = appTheme, appLanguage = appLanguage,
                displayMode = displayMode,
                sensitivityLevel = sensitivityLevel,
                gaugeStyle = gaugeStyle,
                onReferenceA4Change = { referenceA4 = it },
                onThemeChange = onThemeChange, onLanguageChange = onLanguageChange,
                onDisplayModeChange = { displayMode = it },
                onSensitivityChange  = { sensitivityLevel = it },
                onGaugeStyleChange = { storedGaugeStyle = it }
            ) { overlay = Overlay.NONE }
        }
        if (overlay == Overlay.METRONOME) {
            MetronomeScreen(colors = colors, strings = strings, desk = desk,
                demoBpm = demo?.metronomeBpm, demoBeat = demo?.metronomeBeat ?: -1) { overlay = Overlay.NONE }
        }
        // Отдельный экран поверх главного: список других приложений разработчика.
        if (overlay == Overlay.MORE_APPS) {
            MoreAppsScreen(colors = colors, strings = strings, languageCode = appLanguage.code) { overlay = Overlay.NONE }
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
fun MetronomeScreen(colors: ThemeColors, strings: Strings, desk: DesktopStrings,
                    demoBpm: Int? = null, demoBeat: Int = -1, onClose: () -> Unit) {
    val sampleRate = 44100
    // Готовим два клика: акцент (выше) и обычный (ниже)
    val accentClick = remember { makeClick(2000.0, 40, sampleRate) }
    val normalClick = remember { makeClick(1200.0, 35, sampleRate) }

    var bpm by rememberStoredInt("metronomeBpm", demoBpm ?: 120)
    var sigIndex by rememberStoredInt("metronomeSignature", 2)   // 4/4 по умолчанию
    if (sigIndex !in TIME_SIGNATURES.indices) sigIndex = 2
    var isPlaying by remember { mutableStateOf(demoBeat >= 0) }
    var currentBeat by remember { mutableIntStateOf(demoBeat) }

    val sig = TIME_SIGNATURES[sigIndex]

    // Актуальные значения для звукового цикла без его перезапуска
    val curBpm by rememberUpdatedState(bpm)
    val curSig by rememberUpdatedState(sig)

    // Звуковой цикл. На Android клики писались в AudioTrack по таймеру; здесь каждая доля —
    // непрерывный блок «клик + тишина» точной длины, поэтому темп держится с точностью
    // до отсчёта, а запись в линию сама задаёт ритм (блокируется, пока буфер полон).
    LaunchedEffect(isPlaying) {
        if (demoBeat >= 0) return@LaunchedEffect            // снимок для Store — без звука
        if (!isPlaying) { currentBeat = -1; return@LaunchedEffect }
        withContext(Dispatchers.IO) {
            val line = openClickLine(sampleRate) ?: return@withContext
            var beat = 0
            val chunk = 1024
            try {
                while (isActive) {
                    val isAccent = beat in curSig.accents || (curSig.accents.isEmpty() && beat == 0)
                    currentBeat = beat
                    val clip = if (isAccent) accentClick else normalClick
                    val beatSamples = (sampleRate * 60L / curBpm.coerceIn(1, 260)).toInt()
                    val block = ShortArray(beatSamples)
                    clip.copyInto(block, 0, 0, minOf(clip.size, beatSamples))
                    var pos = 0
                    while (pos < beatSamples && isActive) {
                        val n = minOf(chunk, beatSamples - pos)
                        line.writeSamples(block, pos, n)
                        pos += n
                    }
                    beat = (beat + 1) % curSig.beats
                }
            } finally {
                runCatching { line.flush(); line.stop(); line.close() }
            }
        }
    }

    Dialog(onDismissRequest = { isPlaying = false; onClose() }) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .verticalScrollWithBar(rememberScrollState())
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
                Text(if (isPlaying) desk.stop else desk.start, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}


// ───────────────────────────────────────────────
// Топбар
// ───────────────────────────────────────────────

@Composable
fun TopBar(colors: ThemeColors, strings: Strings, autoMode: Boolean, onAutoToggle: () -> Unit, onMetronomeClick: () -> Unit, onMoreAppsClick: (() -> Unit)?, onSettingsClick: () -> Unit) {
    // На телефоне сверху был отступ под строку состояния; в окне он не нужен.
    Row(modifier = Modifier.fillMaxWidth().padding(top = 10.dp, start = 16.dp, end = 16.dp, bottom = 4.dp),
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
                Text(strings.autoSens, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = if (autoMode) colors.accent else colors.textSecondary)
            }
            // Кнопка метронома
            IconButton(onClick = onMetronomeClick) {
                MetronomeIcon(colors.textSecondary)
            }
            // Кнопка «Наши приложения» — только если список не пуст
            if (onMoreAppsClick != null) {
                IconButton(onClick = onMoreAppsClick) {
                    Icon(Icons.Default.ShoppingCart, contentDescription = strings.moreApps, tint = colors.textSecondary)
                }
            }
            IconButton(onClick = onSettingsClick) {
                Icon(Icons.Default.Settings, contentDescription = strings.settings, tint = colors.textSecondary)
            }
        }
    }
}

/** Иконка метронома (треугольный корпус с маятником) */
@Composable
fun MetronomeIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(24.dp)) {
        val w = size.width; val h = size.height; val cx = w / 2f
        val stroke = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        // Трапеция-корпус
        val path = Path().apply {
            moveTo(cx - w*0.16f, h*0.12f)
            lineTo(cx + w*0.16f, h*0.12f)
            lineTo(cx + w*0.30f, h*0.86f)
            lineTo(cx - w*0.30f, h*0.86f)
            close()
        }
        drawPath(path, color, style = stroke)
        // Маятник
        drawLine(color, Offset(cx, h*0.80f), Offset(cx + w*0.14f, h*0.24f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
    }
}

// ───────────────────────────────────────────────
// Казак (кобза и бандура; в выборе сейчас скрыты, как в Android-версии)
// ───────────────────────────────────────────────

@Composable
fun CossackIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(24.dp)) {
        val w = size.width; val h = size.height; val cx = w / 2f
        val round = androidx.compose.ui.graphics.StrokeJoin.Round
        drawPath(Path().apply { moveTo(cx-w*0.03f, h*0.02f); quadraticTo(cx+w*0.18f, h*0.14f, cx+w*0.08f, h*0.26f) },
            color, style = Stroke(w*0.10f, cap = StrokeCap.Round, join = round))
        drawCircle(color, w*0.18f, Offset(cx, h*0.38f))
        drawPath(Path().apply { moveTo(cx-w*0.16f, h*0.40f); quadraticTo(cx-w*0.08f, h*0.36f, cx, h*0.38f); quadraticTo(cx+w*0.08f, h*0.36f, cx+w*0.16f, h*0.40f) },
            color, style = Stroke(w*0.07f, cap = StrokeCap.Round, join = round))
        drawRoundRect(color, Offset(cx-w*0.18f, h*0.55f), Size(w*0.36f, h*0.27f), androidx.compose.ui.geometry.CornerRadius(w*0.06f))
        val cross = Color.White.copy(alpha = 80f / 255f)
        drawLine(cross, Offset(cx, h*0.57f), Offset(cx, h*0.78f), w*0.05f, StrokeCap.Round)
        drawLine(cross, Offset(cx-w*0.10f, h*0.65f), Offset(cx+w*0.10f, h*0.65f), w*0.05f, StrokeCap.Round)
        drawOval(color, Offset(cx-w*0.20f, h*0.78f), Size(w*0.19f, h*0.21f))
        drawOval(color, Offset(cx+w*0.01f, h*0.78f), Size(w*0.19f, h*0.21f))
    }
}

// ───────────────────────────────────────────────
// Выбор инструмента
// ───────────────────────────────────────────────

@Composable
fun InstrumentSelector(instruments: List<Instrument>, selected: Instrument, colors: ThemeColors, strings: Strings, onSelect: (Instrument) -> Unit) {
    FlowRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
    FlowRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp), itemVerticalAlignment = Alignment.CenterVertically, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    FlowRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp), itemVerticalAlignment = Alignment.CenterVertically, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
    FlowRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp), itemVerticalAlignment = Alignment.CenterVertically, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${strings.tuning}:", fontSize=12.sp, color=colors.textSecondary, modifier=Modifier.align(Alignment.CenterVertically))
            GUITAR_CATEGORIES.forEach { cat -> if(GUITAR_TUNINGS.none{it.category==cat && currentStringCount in it.forStringCounts}) return@forEach; val isSel=cat==selectedCategory; Box(modifier=Modifier.background(if(isSel) colors.accent.copy(.15f) else colors.divider, RoundedCornerShape(8.dp)).clickable{onCategoryChange(cat)}.padding(horizontal=10.dp,vertical=5.dp)){Text(cat, fontSize=11.sp, color=if(isSel) colors.accent else colors.textSecondary, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal)} }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${strings.tuning}:", fontSize=12.sp, color=colors.textSecondary, modifier=Modifier.align(Alignment.CenterVertically))
            BASS_CATEGORIES.forEach { cat -> if(BASS_TUNINGS.none{it.category==cat && currentStringCount in it.forStringCounts}) return@forEach; val isSel=cat==selectedCategory; Box(modifier=Modifier.background(if(isSel) colors.accent.copy(.15f) else colors.divider, RoundedCornerShape(8.dp)).clickable{onCategoryChange(cat)}.padding(horizontal=10.dp,vertical=5.dp)){Text(cat, fontSize=11.sp, color=if(isSel) colors.accent else colors.textSecondary, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal)} }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
    FlowRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
    noteName: String, noteOctave: Int, targetHz: Float,
    modifier: Modifier = Modifier.size(340.dp),
) {
    val animDev by animateFloatAsState(deviation.coerceIn(-50f,50f), tween(120), label = "C")

    Canvas(modifier = modifier) {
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

        val white = Color.White
        val green = Color(0xFF00FF66)

        // ── Нота + целевая частота сверху ──
        if (noteName != "-") {
            val inTune = frequency > 0f && kotlin.math.abs(deviation) <= 3f
            // Нота зеленеет, когда струна настроена
            drawCenteredText("$noteName$noteOctave", c.x, c.y - r - 56.dp.toPx(), 34.sp.toPx(), if (inTune) green else white)
            // Зелёная галочка ✓ когда настроено
            if (inTune) {
                drawCenteredText("✓", c.x + 46.dp.toPx(), c.y - r - 56.dp.toPx(), 34.sp.toPx(), green, bold = true, glowRadius = 18f)
            }
            if (targetHz > 0f) {
                drawCenteredText("${"%.1f".format(targetHz)} Hz", c.x, c.y - r - 18.dp.toPx(), 30.sp.toPx(), white)
            }
        }

        // ── Текущая частота под втулкой ──
        drawCenteredText(if (frequency > 0f) "${"%.1f".format(frequency)} Hz" else "— Hz",
            c.x, c.y + 52.dp.toPx(), 32.sp.toPx(), white)

        // ── Цифры частот по краям шкалы (как 106.87 / 113.22) ──
        if (targetHz > 0f) {
            // Частоты на краях: ±50 центов = соотношение 2^(±50/1200)
            val loHz = targetHz * Math.pow(2.0, -50.0/1200.0).toFloat()
            val hiHz = targetHz * Math.pow(2.0,  50.0/1200.0).toFloat()
            val edge = r + 26.dp.toPx()
            val arL = Math.toRadians(centsToAngleDeg(-50f).toDouble())
            drawCenteredText("%.1f".format(loHz), (c.x+edge*cos(arL)).toFloat(), (c.y+edge*sin(arL)).toFloat(), 18.sp.toPx(), white)
            val arR = Math.toRadians(centsToAngleDeg(50f).toDouble())
            drawCenteredText("%.1f".format(hiHz), (c.x+edge*cos(arR)).toFloat(), (c.y+edge*sin(arR)).toFloat(), 18.sp.toPx(), white)
        }
    }
}

// ───────────────────────────────────────────────
// Шкала 3 — вертикальная линия с указателем и следом-диаграммой
// ───────────────────────────────────────────────

@Composable
fun TunerLinearTrace(
    deviation: Float, frequency: Float, colors: ThemeColors,
    noteName: String, noteOctave: Int, targetHz: Float = 0f,
    modifier: Modifier = Modifier.fillMaxWidth().height(460.dp),
    demoTrace: Boolean = false,
) {
    val animDev by animateFloatAsState(deviation.coerceIn(-50f,50f), tween(90), label = "L")
    val hasSound = frequency > 0f && noteName != "-"

    // Каждый сэмпл — пара (отклонение, есть ли звук). null-звук = разрыв (тишина).
    // Лента постоянно прокручивается: новый сэмпл добавляется каждые ~45мс,
    // даже в тишину (тогда звук=false), поэтому старый след всегда уезжает вниз.
    data class Sample(val dev: Float, val sound: Boolean)
    val tape = remember {
        mutableStateListOf<Sample>().apply {
            // Для снимка в Store: след подтягивания колка — от −28¢ к нужной ноте.
            if (demoTrace) for (i in 0 until 160) {
                val t = i / 159f
                val dev = -28f * exp(-4.2f * t) * cos(t * 7f) + deviation * t
                add(Sample(dev, i > 25))
            }
        }
    }

    // Тикер прокрутки — добавляет сэмпл независимо от наличия звука
    val curDev by rememberUpdatedState(animDev)
    val curSound by rememberUpdatedState(hasSound)
    LaunchedEffect(Unit) {
        if (demoTrace) return@LaunchedEffect
        while (true) {
            tape.add(Sample(curDev, curSound))
            if (tape.size > 200) tape.removeAt(0)
            kotlinx.coroutines.delay(45)
        }
    }

    val indicatorColor = deviationColor(animDev)
    val green = Color(0xFF00FF66)

    Canvas(modifier = modifier) {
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
        val sc = colors.textSecondary.copy(alpha = 120f / 255f)
        drawCenteredText("♭", 36.dp.toPx(), 70.dp.toPx(), 34.sp.toPx(), sc)
        drawCenteredText("♯", w - 36.dp.toPx(), 70.dp.toPx(), 34.sp.toPx(), sc)

        val circleY = 95.dp.toPx()
        val circleR = 46.dp.toPx()

        // ── Зелёная вертикальная линия-ориентир (0¢ = идеальный строй) ──
        val centerLineBot = h - 38.dp.toPx()
        // Свечение
        drawLine(green.copy(0.18f),
            Offset(cx, circleY + circleR), Offset(cx, centerLineBot),
            strokeWidth = 6.dp.toPx())
        // Сама линия
        drawLine(green.copy(0.55f),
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
        val nub = Path().apply {
            moveTo(headX - 11.dp.toPx(), nubBaseY)
            lineTo(headX + 11.dp.toPx(), nubBaseY)
            lineTo(headX, nubTipY); close()
        }
        val circleStroke = if (hasSound) indicatorColor else Color.White
        drawPath(nub, color = circleStroke)
        drawCircle(colors.background, circleR, Offset(headX, circleY))
        drawCircle(circleStroke, circleR, Offset(headX, circleY), style = Stroke(width = 3.dp.toPx()))

        if (hasSound) {
            drawCenteredText(noteName, headX, circleY + 8.dp.toPx(), 34.sp.toPx(), circleStroke, bold = true)
            drawCenteredText("$noteOctave", headX + 24.dp.toPx(), circleY - 10.dp.toPx(), 16.sp.toPx(), circleStroke, bold = true)

            // ── Эталонная частота струны (цель) — ВВЕРХУ, зелёным ──
            val inTune = kotlin.math.abs(deviation) <= 3f
            if (targetHz > 0f) {
                drawCenteredText("⟶ ${"%.1f".format(targetHz)} Hz", cx, 36.dp.toPx(), 20.sp.toPx(), green, bold = true)
            }
            // ── Зелёная галочка ✓ когда струна настроена ──
            if (inTune) {
                drawCenteredText("✓", headX + circleR + 18.dp.toPx(), circleY + 10.dp.toPx(), 34.sp.toPx(), green, bold = true, glowRadius = 20f)
            }
            // ── Текущая фактическая частота — ВНИЗУ, по цвету отклонения ──
            drawCenteredText("${"%.1f".format(frequency)} Hz", cx, h - 10.dp.toPx(), 24.sp.toPx(), indicatorColor, bold = true)
        }
    }
}

// ───────────────────────────────────────────────
// Диалог настроек
// ───────────────────────────────────────────────

@Composable
fun SettingsDialog(
    colors: ThemeColors, strings: Strings, desk: DesktopStrings,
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
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(20.dp), color = colors.surface,
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(0.92f).fillMaxHeight(0.92f)) {
            Column(modifier = Modifier.verticalScrollWithBar(rememberScrollState()).padding(24.dp)) {
                Text(strings.settings, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.text)
                Spacer(Modifier.height(20.dp))

                // ── Эталон A4 — расширенный диапазон 415–466 Hz ──
                Text("${strings.referenceA4}: ${"%.1f".format(referenceA4)} Hz", color = colors.text, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Slider(referenceA4, onReferenceA4Change, valueRange = 415f..466f, steps = 101,
                    colors = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent,
                        inactiveTrackColor = colors.divider,
                        activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent))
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
                        row.forEach { lang -> val isSel=lang==appLanguage; Box(Modifier.weight(1f).background(if(isSel) colors.accent.copy(.2f) else colors.divider, RoundedCornerShape(8.dp)).clickable{onLanguageChange(lang)}.padding(vertical=8.dp), Alignment.Center){Column(horizontalAlignment=Alignment.CenterHorizontally){LanguageFlag(lang.flag);Spacer(Modifier.height(4.dp));Text(lang.nativeName.take(10), maxLines=1, color=if(isSel) colors.accent else colors.textSecondary, fontSize=9.sp, fontWeight=if(isSel) FontWeight.Bold else FontWeight.Normal, textAlign=TextAlign.Center)}} }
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
                Spacer(Modifier.height(10.dp))
                Text("${desk.version} ${BuildInfo.VERSION}", fontSize = 11.sp, color = colors.textSecondary,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                // Код открыт под GPL-3.0 (из-за TarsosDSP) — ссылка обязана быть на виду.
                if (SOURCE_CODE_URL.isNotEmpty()) {
                    Text("${sourceCodeLabel(appLanguage)} · GPL-3.0", fontSize = 12.sp, color = colors.accent,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                            .clickable { openUri(SOURCE_CODE_URL) }.padding(vertical = 6.dp))
                }
            }
        }
    }
}

/** Квадрат-галочка: символы ☑/☐ Windows рисует цветным эмодзи, поэтому рисуем сами. */
@Composable
private fun TickBox(checked: Boolean, color: Color) {
    Canvas(Modifier.size(12.dp)) {
        val s = size.minDimension
        val stroke = s * 0.12f
        if (checked) {
            drawRoundRect(color, cornerRadius = androidx.compose.ui.geometry.CornerRadius(s * 0.18f))
            val tick = Path().apply {
                moveTo(s * 0.22f, s * 0.52f); lineTo(s * 0.42f, s * 0.72f); lineTo(s * 0.78f, s * 0.30f)
            }
            drawPath(tick, Color.Black, style = Stroke(stroke * 1.3f, cap = StrokeCap.Round))
        } else {
            drawRoundRect(color, topLeft = Offset(stroke / 2, stroke / 2), size = Size(s - stroke, s - stroke),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(s * 0.18f), style = Stroke(stroke))
        }
    }
}