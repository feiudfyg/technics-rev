// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.feature.sound

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.feiudfyg.az100control.core.OriginalResponse
import org.feiudfyg.az100control.core.PeqBand
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val CURVE_STEPS = 320
private const val MIN_HZ = 20.0
private const val MAX_HZ = 20_000.0

private data class BandMarker(
    val freq: Double,
    val db: Double,
    val label: String,
)

private data class CurveSamples(
    val freqs: DoubleArray,
    val original: DoubleArray,
    val eq: DoubleArray,
    val after: DoubleArray,
    val markers: List<BandMarker>,
)

@Composable
fun EqCurvePreview(
    bands: List<PeqBand>,
    ancOn: Boolean,
    modifier: Modifier = Modifier,
) {
    val eqColor = Color(0xFFD97706)
    val transformedColor = Color(0xFF2E7D32)
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val zeroColor = MaterialTheme.colorScheme.onSurfaceVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val ancOffColor = Color(0xFF17BECF)
    val ancOnColor = Color(0xFF1F77B4)
    val context = LocalContext.current
    val originalResponses = remember { OriginalResponse.load(context) }
    var showAncOn by remember(ancOn) { mutableStateOf(ancOn) }
    val originalColor = if (showAncOn) ancOnColor else ancOffColor
    val samples = remember(bands, showAncOn, originalResponses) {
        val freqs = DoubleArray(CURVE_STEPS + 1) { freqAtIndex(it) }
        val biquads = bands.map(::biquadFor)
        val original = DoubleArray(freqs.size) { originalResponses.responseDb(freqs[it], showAncOn) }
        val eq = DoubleArray(freqs.size) { responseDb(biquads, freqs[it]) }
        val after = DoubleArray(freqs.size) { original[it] + eq[it] }
        val markers = bands.mapNotNull { band ->
            if (abs(band.gain) < 0.1) return@mapNotNull null
            val db = originalResponses.responseDb(band.freq, showAncOn) +
                responseDb(biquads, band.freq)
            BandMarker(band.freq, db, "${formatHz(band.freq)} ${formatDb(db)}")
        }
        CurveSamples(freqs, original, eq, after, markers)
    }

    Column(modifier) {
        Box(Modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(248.dp)) {
        val plotLeft = 44.dp.toPx()
        val plotRight = size.width - 8.dp.toPx()
        val plotTop = 18.dp.toPx()
        val plotBottom = size.height - 28.dp.toPx()
        val plotWidth = (plotRight - plotLeft).coerceAtLeast(1f)
        val plotHeight = (plotBottom - plotTop).coerceAtLeast(1f)
        val minDb = -18.0
        val maxDb = 18.0
        val minHz = 20.0
        val maxHz = 20_000.0
        val logRange = ln(maxHz / minHz)

        fun xFor(freq: Double): Float {
            val clamped = freq.coerceIn(minHz, maxHz)
            return plotLeft + (plotWidth * (ln(clamped / minHz) / logRange)).toFloat()
        }

        fun yFor(db: Double): Float =
            plotBottom - (plotHeight * ((db.coerceIn(minDb, maxDb) - minDb) / (maxDb - minDb))).toFloat()

        val labelPaint = Paint().apply {
            isAntiAlias = true
            color = labelColor.toArgb()
            textSize = 8.5.dp.toPx()
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.NORMAL)
        }
        drawRect(
            color = gridColor,
            topLeft = Offset(plotLeft, plotTop),
            size = androidx.compose.ui.geometry.Size(plotWidth, plotHeight),
            style = Stroke(width = 1.dp.toPx()),
        )

        for (db in -18..18 step 3) {
            val y = yFor(db.toDouble())
            drawLine(
                color = if (db == 0) zeroColor else gridColor,
                start = Offset(plotLeft, y),
                end = Offset(plotRight, y),
                strokeWidth = if (db == 0) 1.5f else 1f,
            )
        }
        for (db in -18..18 step 6) {
            val y = yFor(db.toDouble())
            drawLine(
                color = zeroColor,
                start = Offset(plotLeft - 4.dp.toPx(), y),
                end = Offset(plotLeft, y),
                strokeWidth = 1.dp.toPx(),
            )
            labelPaint.textAlign = Paint.Align.RIGHT
            val text = if (db > 0) "+$db" else db.toString()
            drawContext.canvas.nativeCanvas.drawText(
                text,
                plotLeft - 7.dp.toPx(),
                y + 3.dp.toPx(),
                labelPaint,
            )
        }

        val frequencyTicks = listOf(
            20.0 to true,
            50.0 to false,
            100.0 to true,
            200.0 to false,
            500.0 to true,
            1_000.0 to true,
            2_000.0 to true,
            5_000.0 to true,
            10_000.0 to true,
            20_000.0 to true,
        )
        frequencyTicks.forEach { (freq, major) ->
            val x = xFor(freq)
            drawLine(
                color = if (major) gridColor else gridColor.copy(alpha = 0.55f),
                start = Offset(x, plotTop),
                end = Offset(x, plotBottom),
                strokeWidth = if (major) 1f else 0.7f,
            )
            drawLine(
                color = if (major) zeroColor else gridColor,
                start = Offset(x, plotBottom),
                end = Offset(x, plotBottom + if (major) 5.dp.toPx() else 3.dp.toPx()),
                strokeWidth = if (major) 1.2f else 0.8f,
            )
            if (major) {
                labelPaint.textAlign = Paint.Align.CENTER
                drawContext.canvas.nativeCanvas.drawText(
                    formatHz(freq),
                    x,
                    plotBottom + 16.dp.toPx(),
                    labelPaint,
                )
            }
        }

        labelPaint.textAlign = Paint.Align.LEFT
        labelPaint.textSize = 9.dp.toPx()
        drawContext.canvas.nativeCanvas.drawText("dB SPL", 0f, 11.dp.toPx(), labelPaint)
        labelPaint.textAlign = Paint.Align.RIGHT
        drawContext.canvas.nativeCanvas.drawText("Hz", size.width, size.height - 2.dp.toPx(), labelPaint)

        labelPaint.textSize = 8.5.dp.toPx()

        fun curvePath(values: DoubleArray): Path {
            val path = Path()
            samples.freqs.forEachIndexed { index, freq ->
                val point = Offset(xFor(freq), yFor(values[index]))
                if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
            }
            return path
        }

        drawPath(
            path = curvePath(samples.original),
            color = originalColor,
            style = Stroke(
                width = 1.3.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(7.dp.toPx(), 4.dp.toPx()),
                ),
            ),
        )
        drawPath(
            path = curvePath(samples.eq),
            color = eqColor,
            style = Stroke(width = 1.3.dp.toPx(), cap = StrokeCap.Round),
        )
        drawPath(
            path = curvePath(samples.after),
            color = transformedColor,
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
        )

        labelPaint.color = transformedColor.toArgb()
        samples.markers.forEachIndexed { index, marker ->
            val point = Offset(xFor(marker.freq), yFor(marker.db))
            drawCircle(
                color = transformedColor,
                radius = 2.5.dp.toPx(),
                center = point,
            )
            labelPaint.textAlign = Paint.Align.LEFT
            val maxTextX = plotRight - 2.dp.toPx() - labelPaint.measureText(marker.label)
            val labelX = (point.x + 4.dp.toPx()).coerceIn(plotLeft + 2.dp.toPx(), maxTextX)
            val preferredY = point.y + if (index % 2 == 0) -6.dp.toPx() else 13.dp.toPx()
            val labelY = preferredY.coerceIn(plotTop + 9.dp.toPx(), plotBottom - 2.dp.toPx())
            drawContext.canvas.nativeCanvas.drawText(marker.label, labelX, labelY, labelPaint)
        }
    }
        TextButton(
            onClick = { showAncOn = !showAncOn },
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 6.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
        ) {
            Text(
                if (showAncOn) "ANC on" else "ANC off",
                style = MaterialTheme.typography.labelSmall,
            )
        }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LegendItem(originalColor, "Measured · ANC ${if (showAncOn) "on" else "off"}")
            LegendItem(eqColor, "EQ")
            LegendItem(transformedColor, "After EQ")
        }
    }
}

@Composable
private fun LegendItem(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

private fun freqAtIndex(index: Int): Double =
    MIN_HZ * (MAX_HZ / MIN_HZ).pow(index.toDouble() / CURVE_STEPS)

private fun formatHz(freq: Double): String = when {
    freq >= 10_000 -> "${(freq / 1_000).roundToInt()}k"
    freq >= 1_000 -> {
        val kilo = freq / 1_000.0
        if (kilo == kilo.roundToInt().toDouble()) "${kilo.roundToInt()}k"
        else String.format(Locale.US, "%.1fk", kilo)
    }
    else -> freq.roundToInt().toString()
}

private fun formatDb(db: Double): String =
    String.format(Locale.US, "%+.1f", db)

private data class Biquad(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a0: Double,
    val a1: Double,
    val a2: Double,
)

private fun biquadFor(band: PeqBand): Biquad {
    val sampleRate = 48_000.0
    val f0 = band.freq.coerceIn(20.0, 20_000.0)
    val gain = band.gain.coerceIn(-12.0, 12.0)
    val q = band.q.coerceIn(0.1, 10.0)
    val a = 10.0.pow(gain / 40.0)
    val w0 = 2.0 * PI * f0 / sampleRate
    val cosW0 = cos(w0)
    val sinW0 = sin(w0)
    val alpha = sinW0 / (2.0 * q)

    return when (band.type) {
        3 -> {
            val sqrtA = sqrt(a)
            Biquad(
                b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha),
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0),
                b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha),
                a0 = (a + 1.0) + (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha,
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0),
                a2 = (a + 1.0) + (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha,
            )
        }

        4 -> {
            val sqrtA = sqrt(a)
            Biquad(
                b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha),
                b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0),
                b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha),
                a0 = (a + 1.0) - (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha,
                a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0),
                a2 = (a + 1.0) - (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha,
            )
        }

        else -> {
            Biquad(
                b0 = 1.0 + alpha * a,
                b1 = -2.0 * cosW0,
                b2 = 1.0 - alpha * a,
                a0 = 1.0 + alpha / a,
                a1 = -2.0 * cosW0,
                a2 = 1.0 - alpha / a,
            )
        }
    }
}

private fun responseDb(biquads: List<Biquad>, freq: Double): Double {
    var db = 0.0
    biquads.forEach { db += bandResponseDb(it, freq) }
    return db.coerceIn(-30.0, 30.0)
}

private fun bandResponseDb(biquad: Biquad, freq: Double): Double {
    val sampleRate = 48_000.0
    val w = 2.0 * PI * freq / sampleRate
    val cosW = cos(w)
    val sinW = sin(w)
    val cos2W = cos(2.0 * w)
    val sin2W = sin(2.0 * w)
    val numRe = biquad.b0 + biquad.b1 * cosW + biquad.b2 * cos2W
    val numIm = -(biquad.b1 * sinW + biquad.b2 * sin2W)
    val denRe = biquad.a0 + biquad.a1 * cosW + biquad.a2 * cos2W
    val denIm = -(biquad.a1 * sinW + biquad.a2 * sin2W)
    val numerator = sqrt(numRe * numRe + numIm * numIm)
    val denominator = sqrt(denRe * denRe + denIm * denIm)
    if (denominator == 0.0) return 0.0
    return 20.0 * log10(numerator / denominator)
}
