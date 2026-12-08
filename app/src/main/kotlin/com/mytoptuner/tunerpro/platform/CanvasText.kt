package com.mytoptuner.tunerpro.platform

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.MaskFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.TextLine
import org.jetbrains.skia.Typeface
import java.util.concurrent.ConcurrentHashMap

/*
 * Замена android.graphics.Paint + nativeCanvas.drawText.
 *
 * Skia сама запасные шрифты не подставляет, поэтому шрифт подбирается под
 * текст: Segoe UI, а для символов, которых в нём нет (✓, ♭, ♯, ⟶), — первый
 * системный шрифт, где они есть. Иначе вместо символа рисуется квадрат.
 */

private val fontMgr: FontMgr by lazy { FontMgr.default }
private val typefaces = ConcurrentHashMap<String, Typeface>()

private fun baseTypeface(bold: Boolean): Typeface? =
    fontMgr.matchFamilyStyle("Segoe UI", if (bold) FontStyle.BOLD else FontStyle.NORMAL)

private fun Typeface.hasAll(text: String): Boolean =
    text.codePoints().allMatch { Character.isWhitespace(it) || getUTF32Glyph(it).toInt() != 0 }

private fun typefaceFor(text: String, bold: Boolean): Typeface? {
    val key = "$bold|$text"
    typefaces[key]?.let { return it }
    val base = baseTypeface(bold)
    val found = if (base != null && base.hasAll(text)) base else {
        val style = if (bold) FontStyle.BOLD else FontStyle.NORMAL
        val missing = text.codePoints().filter { base == null || base.getUTF32Glyph(it).toInt() == 0 }.findFirst()
        val fallback = if (missing.isPresent) {
            fontMgr.matchFamilyStyleCharacter(null, style, arrayOf("en"), missing.asInt)
        } else null
        fallback ?: base
    }
    // null (шрифтов нет совсем) не кэшируем: Skia тогда возьмёт свой шрифт по умолчанию.
    return found?.also { typefaces[key] = it }
}

/**
 * Текст по центру относительно x; y — базовая линия, как у Android drawText с Align.CENTER.
 * glowRadius > 0 — мягкое свечение того же цвета (замена setShadowLayer).
 */
fun DrawScope.drawCenteredText(
    text: String,
    x: Float,
    y: Float,
    sizePx: Float,
    color: Color,
    bold: Boolean = false,
    glowRadius: Float = 0f,
) {
    val font = Font(typefaceFor(text, bold), sizePx)
    val line = TextLine.make(text, font)
    val left = x - line.width / 2f
    val canvas = drawContext.canvas.skiaCanvas
    if (glowRadius > 0f) {
        val glow = Paint().apply {
            this.color = color.toArgb()
            isAntiAlias = true
            maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, glowRadius / 2f)
        }
        canvas.drawTextLine(line, left, y, glow)
    }
    val paint = Paint().apply {
        this.color = color.toArgb()
        isAntiAlias = true
    }
    canvas.drawTextLine(line, left, y, paint)
}
