// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object PeqEngine {
    private val rates = listOf(44100 to 1, 48000 to 2, 88200 to 5, 96000 to 6)

    private data class Biquad(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double,
    )

    fun generatePayload(bands: List<PeqBand>, masterGain: Double): ByteArray {
        require(bands.size in 1..MAX_EQ_BANDS) { "1 to $MAX_EQ_BANDS EQ bands are supported" }

        val out = ByteArrayOutputStream()
        out.write(0)
        writeU16(out, rates.size)
        out.write(0)
        out.write(0)

        val bandCount = bands.size
        rates.forEach { (sampleRate, id) ->
            val coefficients = bands.map { biquad(it, sampleRate) }
            val maxima = coefficients.map { maxOf(abs(it.b0), abs(it.b1) * 0.5, abs(it.b2)) }
            var product = 1.0
            maxima.forEach { product *= it }
            val peak = peakResponse(coefficients, sampleRate)
            val scale = if (peak > 4.0) peak / 4.0 else 1.0
            val cap = if (peak > 8.0) 8.0 else peak

            var masterDb = masterGain
            if (peak > 8.0) {
                if (masterDb > 0.0) masterDb = 0.0
            } else {
                val limit = 18.0618 - 20.0 * log10(peak)
                if (masterDb > limit) masterDb = limit
            }
            val masterLinear = 10.0.pow(masterDb / 20.0)
            val trailing = masterLinear * 1.19 * product * scale * cap / peak

            writeU16(out, id)
            writeU16(out, 10 * bandCount + 3)
            writeU16(out, bandCount)
            coefficients.forEachIndexed { index, coeff ->
                val divisor = maxima[index] * (if (index == 0) 1.19 * scale else 1.0)
                writeWord(out, quantize(coeff.b0 / divisor, 23))
                writeWord(out, quantize(coeff.b1 / divisor, 22))
                writeWord(out, quantize(coeff.b2 / divisor, 23))
                writeWord(out, quantize(coeff.a1, 22))
                writeWord(out, quantize(coeff.a2, 23))
            }
            writeWord(out, quantize(trailing, 18))
        }

        return out.toByteArray()
    }

    private fun biquad(band: PeqBand, fs: Int): Biquad {
        require(band.q > 0.0) { "Q must be positive" }
        val w0 = 2.0 * PI * band.freq / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * band.q)

        when (band.type) {
            0, 1 -> {
                val a0 = 1.0 + alpha
                val b0 = if (band.type == 0) {
                    (1.0 - cosW0) * 0.5 / a0
                } else {
                    (1.0 + cosW0) * 0.5 / a0
                }
                val b1 = if (band.type == 0) {
                    (1.0 - cosW0) / a0
                } else {
                    -(1.0 + cosW0) / a0
                }
                return Biquad(b0, b1, b0, -2.0 * cosW0 / a0, (1.0 - alpha) / a0)
            }
        }

        val a = 10.0.pow(band.gain / 40.0)
        if (band.type == 3 || band.type == 4) {
            val alphaShelf = alpha * (2.0 * sqrt(a))
            if (band.type == 3) {
                val a0 = (a + 1.0) + (a - 1.0) * cosW0 + alphaShelf
                return Biquad(
                    a * ((a + 1.0) - (a - 1.0) * cosW0 + alphaShelf) / a0,
                    2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0) / a0,
                    a * ((a + 1.0) - (a - 1.0) * cosW0 - alphaShelf) / a0,
                    -2.0 * ((a - 1.0) + (a + 1.0) * cosW0) / a0,
                    ((a + 1.0) + (a - 1.0) * cosW0 - alphaShelf) / a0,
                )
            }
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + alphaShelf
            return Biquad(
                a * ((a + 1.0) + (a - 1.0) * cosW0 + alphaShelf) / a0,
                -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0) / a0,
                a * ((a + 1.0) + (a - 1.0) * cosW0 - alphaShelf) / a0,
                2.0 * ((a - 1.0) - (a + 1.0) * cosW0) / a0,
                ((a + 1.0) - (a - 1.0) * cosW0 - alphaShelf) / a0,
            )
        }

        val den = 1.0 + alpha / a
        return Biquad(
            (1.0 + alpha * a) / den,
            (-2.0 * cosW0) / den,
            (1.0 - alpha * a) / den,
            (-2.0 * cosW0) / den,
            (1.0 - alpha / a) / den,
        )
    }

    private fun peakResponse(coefficients: List<Biquad>, fs: Int): Double {
        var peak = 0.0
        val step = 2.0 * PI / fs
        for (freq in 0..fs / 2) {
            val w = freq * step
            val cosW = cos(w)
            val sinW = sin(w)
            val cos2W = 2.0 * cosW * cosW - 1.0
            val sin2W = 2.0 * sinW * cosW
            var magnitude = 1.0
            coefficients.forEach { c ->
                val numRe = c.b0 * cos2W + c.b1 * cosW + c.b2
                val numIm = c.b0 * sin2W + c.b1 * sinW
                val denRe = cos2W + c.a1 * cosW + c.a2
                val denIm = sin2W + c.a1 * sinW
                magnitude *= hypot(numRe, numIm) / hypot(denRe, denIm)
            }
            if (magnitude > peak) peak = magnitude
        }
        return peak
    }

    private fun quantize(value: Double, fractionBits: Int): Int {
        val scale = 1 shl fractionBits
        val raw = floor(value * scale + 0.5).toLong()
            .coerceIn(-(1L shl 23), (1L shl 23) - 1)
        return (raw shl 8).toInt()
    }

    private fun writeWord(out: ByteArrayOutputStream, word: Int) {
        writeU16(out, (word ushr 16) and 0xffff)
        writeU16(out, word and 0xffff)
    }

    fun persistencePayload(realtimePayload: ByteArray): ByteArray =
        realtimePayload.copyOfRange(1, realtimePayload.size)

    fun buildUiData(bands: List<PeqBand>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteArray(5))
        bands.forEach { band ->
            out.write(1)
            out.write(band.type)
            writeI32(out, (band.freq * 100.0).toInt())
            writeI32(out, (band.gain * 100.0).toInt())
            writeI32(out, ((band.freq / band.q.coerceAtLeast(0.01)) * 100.0).toInt())
            writeI32(out, (band.q * 100.0).toInt())
        }
        return out.toByteArray()
    }

    fun parseUiData(data: ByteArray): List<PeqBand> {
        if (data.size < 5) return emptyList()
        val result = ArrayList<PeqBand>()
        var offset = 5
        while (offset + 18 <= data.size && result.size < MAX_EQ_BANDS) {
            val type = data[offset + 1].toInt() and 0xff
            val freq = readI32(data, offset + 2) / 100.0
            val gain = readI32(data, offset + 6) / 100.0
            val q = readI32(data, offset + 14) / 100.0
            if (freq > 0.0 && q > 0.0) {
                result.add(PeqBand(type, freq, gain, q))
            }
            offset += 18
        }
        return result
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xff)
        out.write((value ushr 8) and 0xff)
    }

    private fun writeI32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xff)
        out.write((value ushr 8) and 0xff)
        out.write((value ushr 16) and 0xff)
        out.write((value ushr 24) and 0xff)
    }

    private fun readI32(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xff) or
            ((data[offset + 1].toInt() and 0xff) shl 8) or
            ((data[offset + 2].toInt() and 0xff) shl 16) or
            ((data[offset + 3].toInt() and 0xff) shl 24)
}
