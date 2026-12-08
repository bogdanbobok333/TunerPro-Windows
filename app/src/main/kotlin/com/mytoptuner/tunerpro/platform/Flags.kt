package com.mytoptuner.tunerpro.platform

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Флаг языка, нарисованный кодом.
 *
 * Windows не рисует emoji-флаги (вместо них видны две буквы), поэтому по emoji
 * определяется код страны и рисуется упрощённый флаг. Незнакомый код — глобус.
 */
@Composable
fun LanguageFlag(emoji: String, modifier: Modifier = Modifier) {
    val code = countryCode(emoji)
    Canvas(modifier.size(width = 27.dp, height = 18.dp)) {
        clipRect { if (!drawFlag(code)) drawGlobe() }
        if (code.isNotEmpty()) drawRect(Color(0x55000000), style = Stroke(1f))
    }
}

/** Два «региональных индикатора» → две латинские буквы. */
internal fun countryCode(emoji: String): String =
    emoji.codePoints().toArray()
        .filter { it in 0x1F1E6..0x1F1FF }
        .joinToString("") { ('A' + (it - 0x1F1E6)).toString() }

private val white = Color.White
private val black = Color(0xFF111111)
private val red = Color(0xFFD52B1E)
private val blue = Color(0xFF0B3D91)
private val sky = Color(0xFF2A9DF4)
private val green = Color(0xFF138A36)
private val yellow = Color(0xFFFFD500)
private val orange = Color(0xFFFF9933)

private fun DrawScope.stripes(
    c1: Color, c2: Color, c3: Color? = null, c4: Color? = null, c5: Color? = null,
    c6: Color? = null, c7: Color? = null, c8: Color? = null, c9: Color? = null,
) {
    val colors = listOfNotNull(c1, c2, c3, c4, c5, c6, c7, c8, c9)
    val h = size.height / colors.size
    colors.forEachIndexed { i, color ->
        drawRect(color, Offset(0f, h * i), Size(size.width, h + 0.5f))
    }
}

private fun DrawScope.columns(c1: Color, c2: Color, c3: Color) {
    val colors = listOf(c1, c2, c3)
    val w = size.width / colors.size
    colors.forEachIndexed { i, color ->
        drawRect(color, Offset(w * i, 0f), Size(w + 0.5f, size.height))
    }
}

/** Прямоугольник в долях флага. */
private fun DrawScope.box(color: Color, x: Float, y: Float, w: Float, h: Float) =
    drawRect(color, Offset(size.width * x, size.height * y), Size(size.width * w, size.height * h))

private fun DrawScope.disc(color: Color, x: Float, y: Float, r: Float) =
    drawCircle(color, size.height * r, Offset(size.width * x, size.height * y))

private fun DrawScope.shape(color: Color, vararg points: Pair<Float, Float>) {
    val path = Path()
    points.forEachIndexed { i, (x, y) ->
        if (i == 0) path.moveTo(size.width * x, size.height * y)
        else path.lineTo(size.width * x, size.height * y)
    }
    path.close()
    drawPath(path, color)
}

private fun DrawScope.star(color: Color, x: Float, y: Float, r: Float) {
    val path = Path()
    repeat(10) { i ->
        val radius = size.height * r * if (i % 2 == 0) 1f else 0.42f
        val angle = -PI / 2 + i * PI / 5
        val px = size.width * x + (radius * cos(angle)).toFloat()
        val py = size.height * y + (radius * sin(angle)).toFloat()
        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
    }
    path.close()
    drawPath(path, color)
}

private fun DrawScope.crescent(background: Color, x: Float, y: Float, r: Float) {
    disc(white, x, y, r)
    disc(background, x + 0.08f, y, r * 0.82f)
}

private fun DrawScope.nordicCross(background: Color, cross: Color) {
    drawRect(background)
    box(cross, 0.28f, 0f, 0.14f, 1f)
    box(cross, 0f, 0.4f, 1f, 0.2f)
}

private fun DrawScope.drawFlag(code: String): Boolean {
    when (code) {
        "GB" -> {
            drawRect(blue)
            val a = size.height * 0.24f
            drawLine(white, Offset.Zero, Offset(size.width, size.height), a)
            drawLine(white, Offset(size.width, 0f), Offset(0f, size.height), a)
            drawLine(red, Offset.Zero, Offset(size.width, size.height), a * 0.35f)
            drawLine(red, Offset(size.width, 0f), Offset(0f, size.height), a * 0.35f)
            box(white, 0.39f, 0f, 0.22f, 1f)
            box(white, 0f, 0.33f, 1f, 0.34f)
            box(red, 0.43f, 0f, 0.14f, 1f)
            box(red, 0f, 0.4f, 1f, 0.2f)
        }
        "CN" -> { drawRect(red); star(yellow, 0.2f, 0.32f, 0.22f); star(yellow, 0.4f, 0.14f, 0.07f)
            star(yellow, 0.47f, 0.28f, 0.07f); star(yellow, 0.47f, 0.46f, 0.07f); star(yellow, 0.4f, 0.6f, 0.07f) }
        "IN" -> { stripes(orange, white, green); drawCircle(blue, size.height * 0.13f, style = Stroke(1.2f)) }
        "ES" -> { drawRect(red); box(yellow, 0f, 0.25f, 1f, 0.5f) }
        "FR" -> columns(blue, white, red)
        "SA" -> { drawRect(green); box(white, 0.22f, 0.32f, 0.56f, 0.12f); box(white, 0.25f, 0.66f, 0.5f, 0.06f) }
        "BD" -> { drawRect(Color(0xFF006A4E)); disc(red, 0.45f, 0.5f, 0.3f) }
        "PT" -> { drawRect(red); box(green, 0f, 0f, 0.4f, 1f); disc(yellow, 0.4f, 0.5f, 0.22f); disc(red, 0.4f, 0.5f, 0.12f) }
        "RU" -> stripes(white, blue, red)
        "PK" -> { val g = Color(0xFF01411C); drawRect(g); box(white, 0f, 0f, 0.25f, 1f)
            crescent(g, 0.6f, 0.5f, 0.28f); star(white, 0.74f, 0.32f, 0.12f) }
        "ID" -> stripes(red, white)
        "DE" -> stripes(black, red, yellow)
        "JP" -> { drawRect(white); disc(red, 0.5f, 0.5f, 0.3f) }
        "TR" -> { drawRect(red); crescent(red, 0.38f, 0.5f, 0.28f); star(white, 0.62f, 0.5f, 0.14f) }
        "VN" -> { drawRect(red); star(yellow, 0.5f, 0.52f, 0.32f) }
        "KR" -> { drawRect(white)
            val d = size.height * 0.56f
            val corner = Offset(center.x - d / 2, center.y - d / 2)
            drawArc(red, 180f, 180f, true, corner, Size(d, d))
            drawArc(blue, 0f, 180f, true, corner, Size(d, d))
            box(black, 0.1f, 0.18f, 0.14f, 0.1f); box(black, 0.76f, 0.18f, 0.14f, 0.1f)
            box(black, 0.1f, 0.72f, 0.14f, 0.1f); box(black, 0.76f, 0.72f, 0.14f, 0.1f) }
        "IR" -> { stripes(green, white, red); disc(red, 0.5f, 0.5f, 0.11f) }
        "NG" -> columns(green, white, green)
        "TZ" -> { drawRect(sky); shape(green, 0f to 0f, 1f to 0f, 0f to 1f)
            drawLine(yellow, Offset(0f, size.height), Offset(size.width, 0f), size.height * 0.46f)
            drawLine(black, Offset(0f, size.height), Offset(size.width, 0f), size.height * 0.3f) }
        "IT" -> columns(green, white, red)
        "TH" -> { stripes(red, white, blue, blue, white, red) }
        "PL" -> stripes(white, red)
        "UA" -> stripes(sky, yellow)
        "MY" -> { stripes(red, white, red, white, red, white, red, white); box(blue, 0f, 0f, 0.5f, 0.55f)
            disc(yellow, 0.2f, 0.27f, 0.18f); disc(blue, 0.24f, 0.27f, 0.15f); star(yellow, 0.34f, 0.27f, 0.13f) }
        "NL" -> stripes(red, white, blue)
        "RO" -> columns(blue, yellow, red)
        "GR" -> { stripes(sky, white, sky, white, sky, white, sky, white, sky)
            box(sky, 0f, 0f, 0.37f, 0.555f); box(white, 0.148f, 0f, 0.074f, 0.555f); box(white, 0f, 0.222f, 0.37f, 0.111f) }
        "HU" -> stripes(red, white, green)
        "CZ" -> { stripes(white, red); shape(blue, 0f to 0f, 0.5f to 0.5f, 0f to 1f) }
        "SE" -> nordicCross(Color(0xFF006AA7), yellow)
        "NO" -> { nordicCross(Color(0xFFBA0C2F), white); box(Color(0xFF00205B), 0.31f, 0f, 0.08f, 1f); box(Color(0xFF00205B), 0f, 0.44f, 1f, 0.12f) }
        "IL" -> { drawRect(white); box(blue, 0f, 0.12f, 1f, 0.12f); box(blue, 0f, 0.76f, 1f, 0.12f); star(blue, 0.5f, 0.5f, 0.2f) }
        "SI" -> { stripes(white, blue, red); disc(blue, 0.27f, 0.33f, 0.18f); shape(white, 0.19f to 0.42f, 0.27f to 0.22f, 0.35f to 0.42f) }
        else -> return false
    }
    return true
}

private fun DrawScope.drawGlobe() {
    val r = size.height / 2f
    drawCircle(sky, r)
    val line = Stroke(1.2f)
    drawCircle(white, r - 0.6f, style = line)
    drawOval(white, Offset(center.x - r * 0.45f, 0f), Size(r * 0.9f, size.height), style = line)
    drawLine(white, Offset(center.x - r, center.y), Offset(center.x + r, center.y), 1.2f)
}
