// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

object Race {
    const val CHANNEL = 0x05
    const val CMD = 0x5A
    const val CMD_NO_RESPONSE = 0x5C
    const val RESPONSE = 0x5B
    const val INDICATION = 0x5D

    const val CHECK_AGENT = 3284
    const val GET_BATTERY = 3286
    const val GET_VERSION = 7175
    const val PEQ_REALTIME = 3587
    const val NVDM_READ = 2560
    const val NVDM_WRITE = 2561
    const val PEQ_GET_GROUP = 2305
    const val PEQ_SET_GROUP = 2304
    const val GET_RELAY_TARGET = 3328
    const val RELAY = 3329
    const val ROLE_SWITCH = 3287
}

data class RaceFrame(
    val type: Int,
    val id: Int,
    val payload: ByteArray,
) {
    val status: Int?
        get() = if (type == Race.RESPONSE || type == Race.INDICATION) {
            payload.firstOrNull()?.toInt()?.and(0xff)
        } else {
            null
        }

    val data: ByteArray
        get() = if (type == Race.RESPONSE || type == Race.INDICATION) {
            if (payload.size <= 1) ByteArray(0) else payload.copyOfRange(1, payload.size)
        } else {
            payload
        }
}

fun raceFrame(id: Int, payload: ByteArray = ByteArray(0), response: Boolean = true): ByteArray {
    val length = payload.size + 2
    return byteArrayOf(
        Race.CHANNEL.toByte(),
        (if (response) Race.CMD else Race.CMD_NO_RESPONSE).toByte(),
        (length and 0xff).toByte(),
        ((length ushr 8) and 0xff).toByte(),
        (id and 0xff).toByte(),
        ((id ushr 8) and 0xff).toByte(),
    ) + payload
}

class RaceParser {
    private val buffer = ArrayList<Byte>(4096)

    fun feed(bytes: ByteArray): List<RaceFrame> {
        bytes.forEach { buffer.add(it) }
        val frames = ArrayList<RaceFrame>()
        while (buffer.size >= 6) {
            val length = (buffer[2].toInt() and 0xff) or
                ((buffer[3].toInt() and 0xff) shl 8)
            if (length < 2) {
                buffer.clear()
                break
            }
            val total = length + 4
            if (buffer.size < total) break
            val frame = ByteArray(total) { buffer[it] }
            repeat(total) { buffer.removeAt(0) }
            val id = (frame[4].toInt() and 0xff) or
                ((frame[5].toInt() and 0xff) shl 8)
            val payload = frame.copyOfRange(6, total)
            frames.add(RaceFrame(frame[1].toInt() and 0xff, id, payload))
        }
        return frames
    }

    fun reset() = buffer.clear()
}

fun ByteArray.u16(offset: Int): Int =
    (this[offset].toInt() and 0xff) or ((this[offset + 1].toInt() and 0xff) shl 8)

fun ByteArray.i16(offset: Int): Short = u16(offset).toShort()

fun shortArrayToLeBytes(values: ShortArray): ByteArray {
    val out = ByteArray(values.size * 2)
    values.forEachIndexed { index, value ->
        out[index * 2] = (value.toInt() and 0xff).toByte()
        out[index * 2 + 1] = ((value.toInt() ushr 8) and 0xff).toByte()
    }
    return out
}
