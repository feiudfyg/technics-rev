// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control

import com.airoha.libNativePeq.NativePeq
import java.io.ByteArrayOutputStream

object PeqEngine {
    private val rates = listOf(44100 to 1, 48000 to 2, 88200 to 5, 96000 to 6)

    fun generatePayload(bands: List<PeqBand>, masterGain: Double): ByteArray {
        require(bands.size in 1..MAX_EQ_BANDS) { "1 to $MAX_EQ_BANDS EQ bands are supported" }

        val out = ByteArrayOutputStream()
        out.write(0)
        writeU16(out, rates.size)
        out.write(0)
        out.write(0)

        rates.forEach { (sampleRate, id) ->
            NativePeq.setParam(0, sampleRate.toDouble(), bands.size, 1, 0, 0)
            bands.forEachIndexed { index, band ->
                when (band.type) {
                    3 -> NativePeq.setLsfPoint(0, index, band.freq, band.gain, band.q)
                    4 -> NativePeq.setHsfPoint(0, index, band.freq, band.gain, band.q)
                    else -> NativePeq.setPeqPoint(0, index, band.freq, band.gain, band.q)
                }
            }
            check(NativePeq.generateCofe(0) == 0) { "PEQ coefficient generation failed" }
            NativePeq.changeRescaleCofe(0, masterGain)
            val count = NativePeq.getCofeCount(0)
            val coefficients = NativePeq.getCofeParam(0)
                ?: error("PEQ coefficient buffer is null")
            check(count > 0 && coefficients.size >= count) { "Invalid PEQ coefficient count" }
            writeU16(out, id)
            writeU16(out, count)
            out.write(shortArrayToLeBytes(coefficients.copyOf(count)))
        }

        return out.toByteArray()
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
