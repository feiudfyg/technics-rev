// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control

import android.content.Context
import kotlin.math.ln

internal class OriginalCurve(
    private val coefficients: DoubleArray,
) {
    fun dbAt(freq: Double): Double {
        val clamped = freq.coerceIn(20.0, 16_000.0)
        val t = (2.0 * ln(clamped / 20.0) / LN_800 - 1.0).coerceIn(-1.0, 1.0)
        var b1 = 0.0
        var b2 = 0.0
        for (index in coefficients.lastIndex downTo 1) {
            val b0 = 2.0 * t * b1 - b2 + coefficients[index]
            b2 = b1
            b1 = b0
        }
        return coefficients[0] + t * b1 - b2
    }

    private companion object {
        val LN_800 = ln(800.0)
    }
}

internal class OriginalResponses(
    private val ancOff: OriginalCurve,
    private val ancOn: OriginalCurve,
) {
    fun responseDb(freq: Double, ancOn: Boolean): Double =
        (if (ancOn) this.ancOn else ancOff).dbAt(freq)
}

internal object OriginalResponse {
    @Volatile
    private var cached: OriginalResponses? = null

    fun load(context: Context): OriginalResponses =
        cached ?: synchronized(this) {
            cached ?: OriginalResponses(
                readCurve(context, "cheb_anc_off.txt"),
                readCurve(context, "cheb_anc_on.txt"),
            ).also { cached = it }
        }

    private fun readCurve(context: Context, assetName: String): OriginalCurve {
        val coefficients = ArrayList<Double>()
        context.assets.open(assetName).bufferedReader().use { reader ->
            reader.forEachLine { line ->
                line.trim().toDoubleOrNull()?.let(coefficients::add)
            }
        }
        return OriginalCurve(coefficients.toDoubleArray())
    }
}
