package io.github.batatinha.pestana.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.batatinha.pestana.ChordShape
import io.github.batatinha.pestana.R
import androidx.compose.ui.res.stringResource

/** Chord box: strings vertical (the lowest-tuned on the left), 5 frets; 6 strings, or 4 for bass, ukulele and cavaquinho. */
@Composable
fun ChordDiagram(name: String, width: Dp = 64.dp, leftHanded: Boolean = false, showName: Boolean = true, instrument: String = "guitar", variant: Int = 0) {
    val t = LocalReading.current
    val shape = remember(name, instrument, variant) { ChordShape.pick(name, instrument, variant) }
    val measurer = rememberTextMeasurer()
    // The fret the box starts on, when it is not the nut; its label ("3fr", "3ª") depends on the language.
    val fretted = shape?.frets?.filter { it > 0 }.orEmpty()
    val maxF = fretted.maxOrNull() ?: 0
    val base = if (maxF <= 5) 1 else (fretted.minOrNull() ?: 1)
    val baseLabel = if (base > 1) stringResource(R.string.fret_position, base) else ""
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (showName) {
            Text(name, color = t.chord, fontWeight = FontWeight.Bold, fontSize = (width.value / 4.6f).sp, maxLines = 1)
        }
        Canvas(Modifier.size(width, width * 1.15f)) {
            val w = size.width
            val h = size.height
            val left = w * 0.16f
            val right = w * 0.9f
            val top = h * 0.16f
            val bottom = h * 0.97f
            val n = (shape?.frets?.size ?: 6).coerceAtLeast(2)
            val sx = (right - left) / (n - 1)
            val fy = (bottom - top) / 5f
            val line = t.text.copy(alpha = 0.55f)
            if (shape == null) {
                drawText(measurer, "?", Offset(w / 2 - 6, h / 2 - 12), TextStyle(color = t.muted, fontSize = 18.sp))
                return@Canvas
            }
            fun x(s: Int) = if (leftHanded) right - s * sx else left + s * sx
            // frets
            for (f in 0..5) {
                val y = top + f * fy
                drawLine(line, Offset(left, y), Offset(right, y), strokeWidth = if (f == 0 && base == 1) w * 0.045f else w * 0.012f)
            }
            for (s in 0 until n) drawLine(line, Offset(x(s), top), Offset(x(s), bottom), strokeWidth = w * (0.01f + (n - 1 - s) * 0.003f))
            if (base > 1) {
                drawText(measurer, baseLabel, Offset(0f, top + fy * 0.15f), TextStyle(color = t.muted, fontSize = (w / 7.5f / density).sp))
            }
            val r = sx * 0.36f
            if (shape.barre > 0) {
                val y = top + (shape.barre - base + 0.5f) * fy
                val x1 = x(shape.barreFrom)
                val x2 = x(n - 1)
                drawRoundRect(t.chord, Offset(minOf(x1, x2) - r, y - r), Size(kotlin.math.abs(x2 - x1) + 2 * r, 2 * r), CornerRadius(r))
            }
            shape.frets.forEachIndexed { s, f ->
                val cx = x(s)
                when {
                    f < 0 -> {
                        val m = r * 0.7f
                        val y = top - fy * 0.45f
                        drawLine(t.muted, Offset(cx - m, y - m), Offset(cx + m, y + m), strokeWidth = w * 0.02f)
                        drawLine(t.muted, Offset(cx - m, y + m), Offset(cx + m, y - m), strokeWidth = w * 0.02f)
                    }
                    f == 0 -> drawCircle(t.muted, r * 0.7f, Offset(cx, top - fy * 0.45f), style = Stroke(w * 0.018f))
                    shape.root >= 0 && s != shape.root -> drawCircle(t.chord, r * 0.85f, Offset(cx, top + (f - base + 0.5f) * fy), style = Stroke(w * 0.03f))
                    f != shape.barre || s < shape.barreFrom -> drawCircle(t.chord, r, Offset(cx, top + (f - base + 0.5f) * fy))
                }
            }
        }
    }
}
