package dev.local.az100control

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@Composable
fun EqCurvePreview(bands: List<PeqBand>, masterGain: Double, modifier: Modifier = Modifier) {
    val curveColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val zeroColor = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.fillMaxWidth().height(180.dp).padding(top = 4.dp)) {
        val minDb = -18.0
        val maxDb = 18.0
        val minHz = 20.0
        val maxHz = 20_000.0
        val logRange = ln(maxHz / minHz)

        fun xFor(freq: Double): Float =
            (size.width * (ln(freq / minHz) / logRange)).toFloat()

        fun yFor(db: Double): Float =
            (size.height * (1.0 - ((db - minDb) / (maxDb - minDb)))).toFloat()

        listOf(100.0, 1_000.0, 10_000.0).forEach { freq ->
            val x = xFor(freq)
            drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        }
        listOf(-12.0, -6.0, 0.0, 6.0, 12.0).forEach { db ->
            val y = yFor(db)
            drawLine(
                if (db == 0.0) zeroColor else gridColor,
                Offset(0f, y),
                Offset(size.width, y),
                strokeWidth = if (db == 0.0) 1.5f else 1f,
            )
        }

        val path = Path()
        val steps = 240
        for (index in 0..steps) {
            val freq = minHz * (maxHz / minHz).pow(index.toDouble() / steps)
            val db = responseDb(bands, masterGain, freq)
            val point = Offset(xFor(freq), yFor(db))
            if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
        }
        drawPath(
            path = path,
            color = curveColor,
            style = Stroke(width = 3f, cap = StrokeCap.Round),
        )
    }
    Text(
        "20 Hz · 100 Hz · 1 kHz · 10 kHz · 20 kHz",
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.padding(top = 2.dp),
    )
}

private fun responseDb(bands: List<PeqBand>, masterGain: Double, freq: Double): Double {
    var db = masterGain
    bands.forEach { band ->
        db += bandResponseDb(band, freq)
    }
    return db.coerceIn(-30.0, 30.0)
}

private fun bandResponseDb(band: PeqBand, freq: Double): Double {
    val sampleRate = 48_000.0
    val f0 = band.freq.coerceIn(20.0, 20_000.0)
    val gain = band.gain.coerceIn(-12.0, 12.0)
    val q = band.q.coerceIn(0.1, 10.0)
    val a = 10.0.pow(gain / 40.0)
    val w0 = 2.0 * PI * f0 / sampleRate
    val cosW0 = cos(w0)
    val sinW0 = sin(w0)
    val alpha = sinW0 / (2.0 * q)

    val coefficients = when (band.type) {
        3 -> {
            val sqrtA = sqrt(a)
            val b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha)
            val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
            val b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha)
            val a0 = (a + 1.0) + (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha
            val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
            val a2 = (a + 1.0) + (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha
            doubleArrayOf(b0, b1, b2, a0, a1, a2)
        }

        4 -> {
            val sqrtA = sqrt(a)
            val b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha)
            val b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
            val b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha)
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha
            val a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
            val a2 = (a + 1.0) - (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha
            doubleArrayOf(b0, b1, b2, a0, a1, a2)
        }

        else -> {
            val b0 = 1.0 + alpha * a
            val b1 = -2.0 * cosW0
            val b2 = 1.0 - alpha * a
            val a0 = 1.0 + alpha / a
            val a1 = -2.0 * cosW0
            val a2 = 1.0 - alpha / a
            doubleArrayOf(b0, b1, b2, a0, a1, a2)
        }
    }

    val w = 2.0 * PI * freq / sampleRate
    val cosW = cos(w)
    val sinW = sin(w)
    val cos2W = cos(2.0 * w)
    val sin2W = sin(2.0 * w)
    val numRe = coefficients[0] + coefficients[1] * cosW + coefficients[2] * cos2W
    val numIm = -(coefficients[1] * sinW + coefficients[2] * sin2W)
    val denRe = coefficients[3] + coefficients[4] * cosW + coefficients[5] * cos2W
    val denIm = -(coefficients[4] * sinW + coefficients[5] * sin2W)
    val numerator = sqrt(numRe * numRe + numIm * numIm)
    val denominator = sqrt(denRe * denRe + denIm * denIm)
    if (denominator == 0.0) return 0.0
    return 20.0 * log10(numerator / denominator)
}
