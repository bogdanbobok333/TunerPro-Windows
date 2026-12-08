package com.mytoptuner.tunerpro.platform

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Rectangle

/*
 * Общее для настольной версии: окно, которое всегда помещается на экран,
 * и заметный ползунок прокрутки (плейбук, разделы 7 и 8).
 */

/* ------------------------------------------------------------------ окно */

/** Рабочая область экрана без панели задач, в логических точках (тех же единицах, что dp окна). */
fun usableScreenArea(): Rectangle? =
    runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()

/**
 * Желаемый размер окна, но не больше 90 % рабочей области: иначе на ноутбуке с масштабом
 * 125–150 % заголовок с кнопками «свернуть / развернуть / закрыть» уходит за край экрана.
 */
fun initialWindowSize(desired: DpSize): DpSize {
    val area = usableScreenArea() ?: return desired
    return DpSize(
        minOf(desired.width, (area.width * 0.9f).dp),
        minOf(desired.height, (area.height * 0.9f).dp),
    )
}

/** Сохранённый размер окна, подрезанный под текущую рабочую область (монитор или масштаб могли смениться). */
fun fitSavedWindowSize(width: Int, height: Int): DpSize {
    val area = usableScreenArea() ?: return DpSize(width.dp, height.dp)
    return DpSize(minOf(width, area.width).dp, minOf(height, area.height).dp)
}

/**
 * Позиция сохранённого окна: сдвигаем так, чтобы окно целиком лежало в рабочей области.
 * Без сохранённой позиции — по центру.
 */
fun fitWindowPosition(x: Int?, y: Int?, size: DpSize): WindowPosition {
    val area = usableScreenArea()
    if (area == null || x == null || y == null) return WindowPosition(Alignment.Center)
    val w = size.width.value.toInt()
    val h = size.height.value.toInt()
    return WindowPosition(
        x.coerceIn(area.x, maxOf(area.x, area.x + area.width - w)).dp,
        y.coerceIn(area.y, maxOf(area.y, area.y + area.height - h)).dp,
    )
}

/** Минимальный размер окна, но не больше рабочей области. */
fun minimumWindowSize(width: Int, height: Int): Dimension {
    val area = usableScreenArea() ?: return Dimension(width, height)
    return Dimension(minOf(width, area.width), minOf(height, area.height))
}

/* -------------------------------------------------------------- ползунок */

/** Стандартный ползунок почти прозрачный и в тёмной теме не виден, поэтому свой: 12 dp, 35 % / 60 %. */
@Composable
fun appScrollbarStyle(): ScrollbarStyle {
    val base = MaterialTheme.colorScheme.onSurface
    return ScrollbarStyle(
        minimalHeight = 32.dp,
        thickness = 12.dp,
        shape = RoundedCornerShape(6.dp),
        hoverDurationMillis = 200,
        unhoverColor = base.copy(alpha = 0.35f),
        hoverColor = base.copy(alpha = 0.6f),
    )
}

/**
 * LazyColumn с ползунком справа. Те же параметры, что у LazyColumn, поэтому замена —
 * одно слово в вызове. modifier относится ко всему блоку (вместе с weight, padding и т. п.).
 */
@Composable
fun ScrollbarLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    verticalArrangement: Arrangement.Vertical = if (!reverseLayout) Arrangement.Top else Arrangement.Bottom,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    Box(modifier, propagateMinConstraints = true) {
        LazyColumn(
            state = state,
            contentPadding = contentPadding,
            reverseLayout = reverseLayout,
            verticalArrangement = verticalArrangement,
            horizontalAlignment = horizontalAlignment,
            flingBehavior = flingBehavior,
            userScrollEnabled = userScrollEnabled,
            content = content,
        )
        // Отдельный слой во весь размер списка: ползунок не влияет на размеры самого блока.
        Box(Modifier.matchParentSize()) {
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(state),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                reverseLayout = reverseLayout,
                style = appScrollbarStyle(),
            )
        }
    }
}

/** LazyVerticalGrid с ползунком справа; параметры как у LazyVerticalGrid. */
@Composable
fun ScrollbarLazyVerticalGrid(
    columns: GridCells,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    verticalArrangement: Arrangement.Vertical = if (!reverseLayout) Arrangement.Top else Arrangement.Bottom,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    content: LazyGridScope.() -> Unit,
) {
    Box(modifier, propagateMinConstraints = true) {
        LazyVerticalGrid(
            columns = columns,
            state = state,
            contentPadding = contentPadding,
            reverseLayout = reverseLayout,
            verticalArrangement = verticalArrangement,
            horizontalArrangement = horizontalArrangement,
            flingBehavior = flingBehavior,
            userScrollEnabled = userScrollEnabled,
            content = content,
        )
        Box(Modifier.matchParentSize()) {
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(state),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                reverseLayout = reverseLayout,
                style = appScrollbarStyle(),
            )
        }
    }
}

/**
 * verticalScroll с ползунком: рисуется поверх правого края и тянется мышью (щелчок по
 * дорожке переносит туда ползунок). Замена в вызове — `.verticalScroll(` → `.verticalScrollWithBar(`.
 */
fun Modifier.verticalScrollWithBar(
    state: ScrollState,
    enabled: Boolean = true,
    flingBehavior: FlingBehavior? = null,
    reverseScrolling: Boolean = false,
): Modifier = composed {
    val base = MaterialTheme.colorScheme.onSurface
    this
        .scrollThumb(state, base.copy(alpha = 0.35f), base.copy(alpha = 0.6f))
        .verticalScroll(state, enabled, flingBehavior, reverseScrolling)
}

private fun Modifier.scrollThumb(state: ScrollState, idle: Color, active: Color): Modifier = composed {
    var hover by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val thickness = with(density) { 12.dp.toPx() }
    val margin = with(density) { 2.dp.toPx() }
    val minThumb = with(density) { 32.dp.toPx() }

    // Положение и высота ползунка для окна высотой viewH; null — листать нечего.
    fun thumb(viewH: Float): Pair<Float, Float>? {
        val max = state.maxValue
        if (max <= 0 || max == Int.MAX_VALUE || viewH <= 0f) return null
        val h = maxOf(minThumb, viewH * viewH / (viewH + max)).coerceAtMost(viewH)
        return (viewH - h) * state.value / max to h
    }

    this
        // Подсветка при наведении на правую полосу.
        .pointerInput(state) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val x = event.changes.firstOrNull()?.position?.x ?: continue
                    hover = event.type != PointerEventType.Exit && x >= size.width - thickness - margin * 2
                }
            }
        }
        // Перетаскивание ползунка и щелчок по дорожке.
        .pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (down.position.x < size.width - thickness - margin * 2) return@awaitEachGesture
                val viewH = size.height.toFloat()
                val (y, h) = thumb(viewH) ?: return@awaitEachGesture
                down.consume()
                if (down.position.y < y || down.position.y > y + h) {
                    val target = ((down.position.y - h / 2) / (viewH - h)).coerceIn(0f, 1f) * state.maxValue
                    state.dispatchRawDelta(target - state.value)
                }
                dragging = true
                var last = down.position.y
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        val dy = change.position.y - last
                        last = change.position.y
                        val (_, hNow) = thumb(viewH) ?: break
                        state.dispatchRawDelta(dy * state.maxValue / (viewH - hNow).coerceAtLeast(1f))
                        change.consume()
                    }
                } finally {
                    dragging = false
                }
            }
        }
        .drawWithContent {
            drawContent()
            val (y, h) = thumb(size.height) ?: return@drawWithContent
            drawRoundRect(
                color = if (hover || dragging) active else idle,
                topLeft = Offset(size.width - thickness - margin, y),
                size = Size(thickness, h),
                cornerRadius = CornerRadius(thickness / 2),
            )
        }
}

